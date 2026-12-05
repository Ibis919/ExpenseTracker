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
import java.time.LocalDate
import java.util.TimeZone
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
    private val source="""{"version":1,"schemaVersion":9,"createdAt":3000,"budgetCents":60000,"records":[${row(1)},${row(2)},${row(3,"transfer","支付宝")},${row(4,deleted=1)},${row(5,"income")}],"balances":[{"method":"微信","baseCents":1000},{"method":"支付宝","baseCents":0}],"categories":[{"name":"餐饮","emoji":"餐","sortOrder":1}],"recurring":[],"templates":[{"id":1,"amountCents":125,"category":"餐饮","note":"合成","paymentMethod":"","sortOrder":0}]}"""
    @Test fun nativeBalancesTransfersAndReadOnlyFieldsSurviveBackup() {
        val target=store();val doc=importer.read(source.byteInputStream());val preview=importer.preview(target,doc)
        assertTrue(preview.summary,preview.canImport);assertEquals(4,preview.count);assertEquals(4,importer.apply(target,doc))
        assertEquals(3,target.all().size);assertEquals(125L,AccountTransfers(target).list().single().amountCents)
        assertEquals(mapOf("微信" to 750L,"支付宝" to 125L),target.accounts().associate { it.name to it.amountCents })
        assertEquals(0,importer.apply(target,doc));assertFalse(importer.preview(target,doc).canImport)
        val restored=store();LedgerBackup.restore(restored,LedgerBackup.decode(LedgerBackup.encode(target,ChannelSettings(context)).byteInputStream()))
        val out=ByteArrayOutputStream();assertTrue(importer.exportOriginal(restored,out));assertArrayEquals(source.toByteArray(),out.toByteArray())
        assertEquals(0,importer.apply(restored,doc));assertEquals(750L,restored.accounts().single { it.name=="微信" }.amountCents)
        val archive = importer.archive(restored,0,20).text
        assertTrue(archive.contains("[导入时已转原生] ID 1"))
        assertTrue(archive.contains("[导入时已转原生] ID 3"))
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

    @Test fun validLegacyTextOutsideNativeLimitsIsArchivedWithoutLosingBalance() {
        val longNote="注".repeat(501)
        val oversizedNote="长".repeat(33_000) + "尾部原文"
        val longCategory="类".repeat(41)
        val json=source.replace(row(1),row(1).replace("合成",longNote))
            .replace(row(2),row(2).replace("餐饮",longCategory))
            .replace(row(3,"transfer","支付宝"),row(3,"transfer","支付宝").replace("合成",oversizedNote))
        val csv="\uFEFF日期,金额,分类,备注,代付,支付方式,类型,转入账户,原记录序号\n" +
            listOf("餐饮\",\"$longNote\",\"否\",\"微信\",\"支出\",\"\",\"",
                "$longCategory\",\"\",\"否\",\"微信\",\"支出\",\"\",\"",
                "餐饮\",\"$oversizedNote\",\"否\",\"微信\",\"转账\",\"支付宝\",\"",
                "餐饮\",\"合成\",\"否\",\"微信\",\"收入\",\"\",\"")
                .joinToString("") { "\"2024-10-04\",\"1.25\",\"$it\"\n" }
        for ((text,wechat) in listOf(json to 750L,csv to -250L)) {
            val target=store();val doc=importer.read(text.byteInputStream());val preview=importer.preview(target,doc)
            assertTrue(preview.summary,preview.canImport);assertEquals(1,preview.count)
            assertEquals(1,importer.apply(target,doc));assertEquals(0,importer.apply(target,doc))
            assertEquals("合成",target.all().single().note);assertTrue(AccountTransfers(target).list().isEmpty())
            assertEquals(mapOf("微信" to wechat,"支付宝" to 125L),target.accounts().associate { it.name to it.amountCents })
            val archive=importer.archive(target,0,20).text
            assertEquals(3,archive.lineSequence().count { it.startsWith("[仅旧账只读]") })
            assertTrue(archive.contains(longNote));assertTrue(archive.contains(longCategory))
            assertTrue(archive.contains("全文见导出的旧账原件"))
            val out=ByteArrayOutputStream();assertTrue(importer.exportOriginal(target,out));assertArrayEquals(text.toByteArray(),out.toByteArray())
        }
    }

    @Test fun missingJsonBaseKeepsTransferInArchiveAndKnownBalanceIntact() {
        val text = source.replace(",{\"method\":\"支付宝\",\"baseCents\":0}", "")
            .replace(row(2),row(2).replace("微信","支付宝").replace("合成","未设置余额的账户"))
        val target = store()
        val doc = importer.read(text.byteInputStream())
        assertTrue(importer.preview(target, doc).summary.contains("支付宝 未设置起始余额；旧交易净额 0 分"))
        assertEquals(3, importer.apply(target, doc))
        val history = target.all().single { it.note == "未设置余额的账户" }
        assertNull(history.accountUid)
        assertEquals(0L, history.accountEffect)
        assertEquals(mapOf("微信" to 875L), target.accounts().associate { it.name to it.amountCents })
        assertTrue(AccountTransfers(target).list().isEmpty())
        val archive = importer.archive(target, 0, 20).text
        assertTrue(archive.contains("[仅旧账只读] ID 3"))
        assertTrue(archive.contains("微信 → 支付宝"))
        assertTrue(archive.contains("支付宝 未设置起始余额；旧交易净额 0 分"))
        assertTrue(archive.lineSequence().any { it.startsWith("[导入时已转原生] ID 2") && it.contains("账户：支付宝") })
    }

    @Test fun outOfRangeFinalBalanceKeepsBothTransferSides() {
        val text = source.replace("\"baseCents\":0", "\"baseCents\":99999999999")
        val target = store()
        assertEquals(3, importer.apply(target, importer.read(text.byteInputStream())))
        assertEquals(mapOf("微信" to 750L), target.accounts().associate { it.name to it.amountCents })
        assertTrue(AccountTransfers(target).list().isEmpty())
        val archive = importer.archive(target, 0, 20).text
        assertTrue(archive.contains("支付宝 金额 100000000124 分超出原生账户范围"))
        assertTrue(archive.contains("微信 → 支付宝"))
    }

    @Test fun dateLimitsAndSkippedLocalDayOnlyArchiveAffectedRows() {
        val previous = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Apia"))
            fun dated(record: String, day: LocalDate) = record.replace("\"epochDay\":20000", "\"epochDay\":${day.toEpochDay()}")
            val text = source.replace(row(1), dated(row(1), LocalDate.of(1970, 1, 2)))
                .replace(row(2), dated(row(2), LocalDate.of(2011, 12, 30)))
                .replace(row(4, deleted = 1), dated(row(4, deleted = 1), LocalDate.MIN))
                .replace(row(5, "income"), dated(row(5, "income"), LocalDate.MAX))
                .replace(row(3, "transfer", "支付宝"), row(3, "transfer", "支付宝").replace("\"createdAt\":1000", "\"createdAt\":4102444800001"))
            val target = store()
            assertEquals(1, importer.apply(target, importer.read(text.byteInputStream())))
            val archive = importer.archive(target, 0, 20).text
            for (id in listOf(2, 3, 5)) assertTrue(archive.contains("[仅旧账只读] ID $id"))
            assertTrue(archive.contains("[回收站·仅存档] ID 4"))
            assertTrue(archive.contains("2011-12-30"))
            assertTrue(archive.contains(LocalDate.MIN.toString()))
            assertTrue(archive.contains(LocalDate.MAX.toString()))
            assertEquals(mapOf("微信" to 750L, "支付宝" to 125L), target.accounts().associate { it.name to it.amountCents })
        } finally {
            TimeZone.setDefault(previous)
        }
    }

    @Test fun deletedRefundsRemainLinkedWithoutAffectingBalancesOrActiveRefundLimit() {
        val refund = row(6, "refund", deleted = 9).replace("\"relatedRecordId\":0", "\"relatedRecordId\":4")
            .replace("\"amountCents\":125", "\"amountCents\":126")
        val text = source.replace(row(4, deleted = 1), "${row(4, deleted = 9)},$refund")
        val target = store()
        assertEquals(4, importer.apply(target, importer.read(text.byteInputStream())))
        assertEquals(750L, target.accounts().single { it.name == "微信" }.amountCents)
        val archive = importer.archive(target, 0, 20).text
        assertTrue(archive.contains("[回收站·仅存档] ID 4"))
        assertTrue(archive.lineSequence().any { it.startsWith("[回收站·仅存档] ID 6") && it.contains("原支出 ID 4") })
        val activeRefund = text.replace(refund, refund.replace("\"deletedAt\":9", "\"deletedAt\":0"))
        assertTrue(runCatching { importer.read(activeRefund.byteInputStream()) }.exceptionOrNull()?.message.orEmpty().contains("退款与原支出不一致"))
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
