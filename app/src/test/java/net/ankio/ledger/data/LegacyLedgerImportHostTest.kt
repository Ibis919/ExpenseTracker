package net.ankio.ledger.data

import android.content.Context
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.SQLiteMode
import org.robolectric.annotation.Config
import net.ankio.ledger.capture.ChannelSettings
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class LegacyLedgerImportHostTest {
    private val context=RuntimeEnvironment.getApplication()
    private val stores=mutableListOf<Pair<String,LedgerStore>>()
    private fun store():LedgerStore { val name="legacy-${UUID.randomUUID()}.db";return LedgerStore(context,name).also { stores+=name to it } }
    @After fun cleanup() { stores.forEach { (name,s)->s.close();context.deleteDatabase(name) } }
    private val importer=LegacyLedgerImport
    private fun row(id:Int,type:String="expense",to:String="",deleted:Int=0)=
        """{"id":$id,"amountCents":125,"epochDay":20000,"createdAt":1000,"category":"餐饮","note":"合成","excluded":false,"deletedAt":$deleted,"recurringId":0,"paymentMethod":"微信","type":"$type","transferTo":"$to","relatedRecordId":0}"""
    private val source="""{"version":1,"schemaVersion":9,"createdAt":3000,"budgetCents":60000,"records":[${row(1)},${row(2)},${row(3,"transfer","支付宝")},${row(4,deleted=1)},${row(5,"income")}],"balances":[{"method":"微信","baseCents":1000}],"categories":[{"name":"餐饮","emoji":"餐","sortOrder":1}],"recurring":[],"templates":[{"id":1,"amountCents":125,"category":"餐饮","note":"合成","paymentMethod":"","sortOrder":0}]}"""
    @Test fun nativeBalancesTransfersAndReadOnlyFieldsSurviveBackup() {
        val target=store();val doc=importer.read(source.byteInputStream());val preview=importer.preview(target,doc)
        assertTrue(preview.summary,preview.canImport);assertEquals(4,preview.count);assertEquals(4,importer.apply(target,doc))
        assertEquals(3,target.all().size);assertEquals(125L,AccountTransfers(target).list().single().amountCents)
        assertEquals(mapOf("微信" to 750L,"支付宝" to 125L),target.accounts().associate { it.name to it.amountCents })
        assertEquals(0,importer.apply(target,doc));assertFalse(importer.preview(target,doc).canImport)
        val restored=store();LedgerBackup.restore(restored,LedgerBackup.decode(LedgerBackup.encode(target,ChannelSettings(context)).byteInputStream()))
        val out=ByteArrayOutputStream();assertTrue(importer.exportOriginal(restored,out));assertArrayEquals(source.toByteArray(),out.toByteArray())
        assertEquals(0,importer.apply(restored,doc));assertEquals(750L,restored.accounts().single { it.name=="微信" }.amountCents)
    }
    @Test fun accountAddedAfterPreviewRejectsEntireBatch() {
        val target=store();val doc=importer.read(source.byteInputStream());assertTrue(importer.preview(target,doc).canImport)
        target.saveAccount(LedgerAccount(name="微信",amountCents=41));assertTrue(runCatching { importer.apply(target,doc) }.isFailure)
        assertFalse(importer.preview(target,doc).canImport);assertEquals(41L,target.accounts().single().amountCents)
        assertTrue(target.all().isEmpty());assertTrue(AccountTransfers(target).list().isEmpty());assertFalse(importer.exportOriginal(target,ByteArrayOutputStream()))
    }
    @Test fun lateSqliteFailureRollsBackNativeEntriesAndProvenance() {
        val target=store();val doc=importer.read(source.byteInputStream())
        target.writableDatabase.execSQL("CREATE TRIGGER reject_test_transfer BEFORE INSERT ON account_transfers BEGIN SELECT RAISE(ABORT,'test'); END")
        assertTrue(runCatching { importer.apply(target,doc) }.isFailure);assertTrue(target.all().isEmpty());assertTrue(target.accounts().isEmpty())
        assertFalse(importer.exportOriginal(target,ByteArrayOutputStream()))
    }
    @Test fun mixedJsonRetainsGroupsWithoutNativePostings() {
        fun refund(id:Int,parent:Int) = row(id,"refund").replace("\"relatedRecordId\":0","\"relatedRecordId\":$parent")
            .replace("20000","20100").replace("125","25")
        fun proxy(json:String) = json.replace("\"excluded\":false","\"excluded\":true")
        val mixed=source.replace(row(2),listOf(row(2),refund(6,2),proxy(row(7)),proxy(refund(8,7))).joinToString(",") { it.replace("合成","仅归档") })
        val target=store();val doc=importer.read(mixed.byteInputStream());val preview=importer.preview(target,doc)
        assertTrue(preview.summary,preview.canImport);assertEquals(3,importer.apply(target,doc))
        assertEquals(0,importer.apply(target,doc));assertEquals(2,target.all().size);assertTrue(target.all().none { it.note=="仅归档" })
        assertEquals(125L,AccountTransfers(target).list().single().amountCents)
        // 1000 -125 -100(refunded group) -100(proxy group) -125(transfer) +125(income)
        assertEquals(mapOf("微信" to 675L,"支付宝" to 125L),target.accounts().associate { it.name to it.amountCents })
        val first=importer.archive(target,0,2);assertEquals(8,first.total);assertTrue(first.hasNext)
        assertTrue(first.text.contains("全局预算 60000 分"));assertTrue(first.text.contains("模板 1 项"));assertTrue(first.text.contains("[仅旧账只读] ID 2"))
        val rest=importer.archive(target,2,100);assertFalse(rest.hasNext);assertFalse(rest.text.contains("[仅旧账只读] ID 2"))
        assertTrue(rest.text.contains("原支出 ID 2"));assertTrue(rest.text.contains("代付退款 0.25 元"));assertTrue(rest.text.contains("原支出 ID 7｜预算豁免：是"))
        assertTrue(rest.text.contains("[回收站·仅存档] ID 4"));assertEquals("json",importer.originalExtension(target))
        val out=ByteArrayOutputStream();assertTrue(importer.exportOriginal(target,out));assertArrayEquals(mixed.toByteArray(),out.toByteArray())
    }

    @Test fun archiveOnlyCsvIsImportableAndPagesAreBounded() {
        val target=store();assertNull(importer.originalExtension(target))
        val csv="日期,金额,分类,备注,代付,支付方式,类型,转入账户,原记录序号\n" +
            (1..101).joinToString("\n") { "2025-01-31,1.00,餐饮,,是,微信,支出,," }
        val doc=importer.read(csv.byteInputStream());assertTrue(importer.preview(target,doc).canImport);importer.apply(target,doc)
        assertTrue(target.all().isEmpty());assertEquals(-10100L,target.accounts().single().amountCents)
        assertEquals("csv",importer.originalExtension(target));val page=importer.archive(target,0,Int.MAX_VALUE)
        assertTrue(page.hasNext);assertFalse(page.text.contains("ID 101"));assertTrue(importer.archive(target,100,1).text.contains("ID 101"))
        assertEquals("",importer.archive(target,Int.MAX_VALUE,1).text)
    }
}
