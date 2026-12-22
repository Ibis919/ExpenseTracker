package net.ankio.ledger.data

import android.content.Context
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.SQLiteMode
import org.robolectric.annotation.Config
import net.ankio.ledger.core.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ScreenshotStorageHostTest {
    private val context=RuntimeEnvironment.getApplication()
    private val namespace="ti-${UUID.randomUUID().toString().take(8)}"
    private val ledgerName="$namespace-l.db"
    private val taskName="$namespace-t.db"

    init {
        // Robolectric's sandbox can lack the databases folder; SQLite refuses to create it itself.
        // This must run before any helper opens a database.
        listOf(ledgerName,taskName,"$namespace.db").forEach { name ->
            context.getDatabasePath(name).parentFile?.let { dir ->
                if (!dir.isDirectory) dir.mkdirs()
            }
        }
    }

    private val images=ScreenshotStore(context,namespace)
    private var ledger=LedgerStore(context,ledgerName,images)
    private var tasks=RecognitionTasks(context,taskName,images)
    private val now=System.currentTimeMillis()

    @After fun close() {
        ledger.close();tasks.close();images.close()
        context.deleteDatabase(ledgerName);context.deleteDatabase(taskName);context.deleteDatabase("$namespace.db")
        File(context.filesDir,namespace).deleteRecursively()
        context.getSharedPreferences("${namespace}_policy",Context.MODE_PRIVATE).edit().clear().commit()
    }
    private fun bill(image:ByteArray,icon:ByteArray?=null):LedgerRecord = (ledger.ingest(
        Capture(Source.OCR,"shake:com.tencent.mm","synthetic payment",now),
        ParsedBill(123,Direction.EXPENSE,"测试商户","购物",now,"synthetic-${UUID.randomUUID()}",true,"",true),
        screenshot=image,merchantIcon=icon) as IngestResult.Saved).record

    @Test fun taskAndBillShareOneFileAndDeletingOneReferencePreservesTheOther() {
        images.setRetentionDays(1)
        val bytes=byteArrayOf(1,2,3,4)
        val id=tasks.create(Source.OCR,"shake:com.tencent.mm")
        assertTrue(tasks.queued(id,bytes))
        val record=bill(bytes)
        tasks.update(id,"SUCCEEDED","已入账",record.id)
        assertEquals(1,images.stats().getInt("count"));assertEquals(4L,images.stats().getLong("bytes"))
        assertEquals(1,File(context.filesDir,namespace).listFiles()!!.count { it.extension=="jpg" })
        tasks.delete(id);assertArrayEquals(bytes,ledger.screenshot(record.id))
        ledger.delete(record.id);assertEquals(0,images.stats().getInt("count"))
    }

    @Test fun immediatelyReleaseOnlyOwnedCopiesAndKeepLedger() {
        val input=File(requireNotNull(context.getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES)),"$namespace-picked.png")
        val other=File(context.filesDir,"$namespace/other.jpg")
        val image=byteArrayOf(4,5,6);val sentinel=byteArrayOf(1,2,3)
        input.writeBytes(image);other.writeBytes(sentinel)
        try {
            assertEquals(0,images.retentionDays())
            val first=tasks.create(Source.IMAGE,"synthetic");val second=tasks.create(Source.IMAGE,"synthetic")
            tasks.prepared(first,input.readBytes());tasks.queued(second,input.readBytes())
            val stored=File(context.filesDir,namespace).listFiles()!!.single { it != other }
            assertArrayEquals(image,stored.readBytes())
            val record=bill(image,sentinel)
            tasks.update(first,"SUCCEEDED","ok",record.id)
            assertNull(tasks.image(first));assertNull(ledger.historyScreenshot(record.id,1))
            assertArrayEquals(image,tasks.image(second));tasks.update(second,"FAILED","synthetic")
            assertFalse(stored.exists());assertEquals(0,images.stats().getInt("count"));assertEquals(record.bill,ledger.get(record.id)!!.bill)
            assertArrayEquals(sentinel,ledger.merchantIcon(record.id))
            assertArrayEquals(image,input.readBytes());assertArrayEquals(sentinel,other.readBytes())
        } finally {input.delete();other.delete()}
    }

    @Test fun reenqueuingSamePaymentDoesNotAddHistoryAfterTheOnlyImageWasDeleted() {
        val payment = bill(byteArrayOf(4,2,6))
        val imageDirectory = File(context.filesDir,namespace)
        assertTrue(imageDirectory.listFiles()!!.isEmpty())
        ledger.close()
        // Robolectric wipes the sandbox data dir after some cases; SQLite will not recreate it.
        val databaseDir = context.getDatabasePath(ledgerName).parentFile
        if (databaseDir != null && !databaseDir.isDirectory) {
            assertTrue("cannot prepare test database dir", databaseDir.mkdirs() || databaseDir.isDirectory)
        }
        ledger=LedgerStore(context,ledgerName,images)
        assertEquals(IngestResult.DuplicateSkipped,ledger.ingest(payment.capture,payment.bill,screenshot=byteArrayOf(4,2,6)))
        assertEquals(1,ledger.captureHistory(payment.id).size)
        assertEquals(1,ledger.all().size)
        assertEquals(123L,ledger.get(payment.id)!!.bill.amountCents)
        assertTrue(imageDirectory.listFiles()!!.isEmpty())
    }

    @Test fun refundedHistoryRestoreKeepsFrameHashesSoEvidenceCountStaysStable() {
        ledger.all().forEach { ledger.delete(it.id) }
        val paymentBytes=byteArrayOf(2,4,6)
        val original=bill(paymentBytes)
        val refund=original.capture.let { it.copy(text="synthetic refund",receivedAt=now+1_000) }
        ledger.ingest(refund,original.bill.copy(amountCents=70,refund=RefundInfo("wechat",123,53)),screenshot=byteArrayOf(3,5,7))
        val evidence=ledger.ingest(refund.copy(text="synthetic original receipt"),original.bill.copy(),
            screenshot=byteArrayOf(8,9,1)) as IngestResult.Saved
        assertTrue(evidence.supplemented)
        val entries=ledger.captureHistory(original.id)
        assertEquals(listOf("payment","partial_refund","payment_supplement"),entries.map { it.kind })
        val hashes=ledger.historyFrameHashes()
        val carried=entries.map { RestoredCaptureHistory(it,null,hashes[original.id to it.sequence]) }
        assertTrue(carried.all { it.frameHash!=null })
        ledger.delete(original.id);ledger.merge(listOf(evidence.record))
        val restored=ledger.all().single();ledger.restoreHistory(restored.id,carried)
        assertEquals(3,ledger.captureHistory(restored.id).size)
        assertEquals(70L,ledger.get(restored.id)!!.bill.amountCents)
        val replay=ledger.ingest(original.capture,original.bill,screenshot=byteArrayOf(8,9,1))
        assertEquals(70L,ledger.all().single().bill.amountCents)
        assertEquals(3,ledger.captureHistory(restored.id).size)
        assertEquals(IngestResult.DuplicateSkipped,replay)
    }

    @Test fun monthlyTotalsSplitExpenseByPaymentChannel() {
        ledger.all().forEach { ledger.delete(it.id) }
        val month=java.text.SimpleDateFormat("yyyy-MM",java.util.Locale.US).format(java.util.Date(now))
        fun spend(origin:String,text:String,cents:Long,at:Long) {
            ledger.ingest(Capture(Source.OCR,origin,text,at),
                ParsedBill(cents,Direction.EXPENSE,"测试商户","购物",at,"t-${UUID.randomUUID()}",true,"",true),
                screenshot=byteArrayOf((cents%250).toByte()))
        }
        spend("wechat:com.tencent.mm","synthetic wechat",1_200,now)
        spend("wechat:com.tencent.mm","synthetic wechat",300,now)
        spend("alipay:com.eg.android.AlipayGphone","synthetic alipay",900,now)
        val total=LedgerReadView(ledger).summary(month).getJSONObject("totals")
        assertEquals(2_400L,total.getLong("expense"))
        assertEquals(1_500L,total.getLong("wechatExpense"))
        assertEquals(900L,total.getLong("alipayExpense"))
        // Leave the shared fixture empty; sibling tests assume a single bill.
        ledger.all().forEach { ledger.delete(it.id) }
        assertEquals(0,ledger.all().size)
    }

    @Test fun dailyChannelsSplitExpenseByPaymentChannelPerDay() {
        ledger.all().forEach { ledger.delete(it.id) }
        val calendar=java.util.Calendar.getInstance().apply { timeInMillis=now }
        val todayDay=calendar.get(java.util.Calendar.DAY_OF_MONTH)
        calendar.add(java.util.Calendar.DAY_OF_MONTH,-1)
        val yesterday=calendar.timeInMillis
        val month=java.text.SimpleDateFormat("yyyy-MM",java.util.Locale.US).format(java.util.Date(now))
        fun spend(origin:String,text:String,cents:Long,at:Long):Long =
            (ledger.ingest(Capture(Source.OCR,origin,text,at),
                ParsedBill(cents,Direction.EXPENSE,"测试商户","购物",at,"t-${UUID.randomUUID()}",true,"",true),
                screenshot=byteArrayOf(1)) as IngestResult.Saved).record.id
        val ids=longArrayOf(
            spend("wechat:com.tencent.mm","synthetic wechat",1_234,now),
            spend("alipay:com.eg.android.AlipayGphone","synthetic alipay",500,now),
            spend("wechat:com.tencent.mm","synthetic wechat",7_700,yesterday))
        val summary=LedgerReadView(ledger).summary(month)
        val channels=summary.getJSONArray("dayChannels")
        fun amountFor(day:Int,channel:String):Long {
            for(i in 0 until channels.length()){
                val row=channels.getJSONObject(i)
                if(row.getInt("day")==day&&row.getString("channel")==channel)return row.getLong("amount")
            }
            return 0L
        }
        assertEquals(1_234L,amountFor(todayDay,"wechat"))
        assertEquals(500L,amountFor(todayDay,"alipay"))
        assertEquals(7_700L,amountFor(todayDay-1,"wechat"))
        // Days without a channel entry must not fabricate one.
        assertEquals(0L,amountFor(todayDay-1,"alipay"))
        // Income never leaks into the expense split.
        val income=ledger.ingest(Capture(Source.OCR,"wechat:com.tencent.mm","synthetic income",now),
            ParsedBill(9_900L,Direction.INCOME,"测试商户","收入",now,"t-${UUID.randomUUID()}",true,"",true),
            screenshot=byteArrayOf(1)) as IngestResult.Saved
        assertEquals(1_234L,amountFor(todayDay,"wechat"))
        ids.forEach { ledger.delete(it) }
        ledger.delete(income.record.id)
        assertEquals(0,ledger.all().size)
    }

    @Test fun anAccountOnTheBillDecidesTheChannelEvenForManualEntries() {
        ledger.all().forEach { ledger.delete(it.id) }
        val wechat=ledger.saveAccount(LedgerAccount(name="微信钱包",amountCents=0,kind="wechat"))
        val alipay=ledger.saveAccount(LedgerAccount(name="支付宝钱包",amountCents=0,kind="alipay"))
        val cash=ledger.saveAccount(LedgerAccount(name="现金",amountCents=0,kind="cash"))
        val month=java.text.SimpleDateFormat("yyyy-MM",java.util.Locale.US).format(java.util.Date(now))
        // Keyed in by hand, so the capture origin names no payment app at all.
        fun manual(cents:Long,account:LedgerAccount):Long {
            val saved=ledger.ingest(Capture(Source.MANUAL,"manual",""), 
                ParsedBill(cents,Direction.EXPENSE,"手工商户","购物",now,"m-${UUID.randomUUID()}",true,"",true),
                screenshot=byteArrayOf(1)) as IngestResult.Saved
            ledger.setRecordAccount(saved.record.id,saved.record.uid,account.uid)
            return saved.record.id
        }
        manual(1_000,wechat);manual(500,alipay);manual(300,cash)
        val totals=LedgerReadView(ledger).summary(month).getJSONObject("totals")
        // Every bill is spending, but only the two wallet accounts are split by channel.
        assertEquals(1_800L,totals.getLong("expense"))
        assertEquals(1_000L,totals.getLong("wechatExpense"))
        assertEquals(500L,totals.getLong("alipayExpense"))
        ledger.accounts().forEach { ledger.deleteAccount(it.id) }
        ledger.all().forEach { ledger.delete(it.id) }
    }

    @Test fun aCapturedBillLandsOnItsOwnChannelDefaultAccount() {
        ledger.all().forEach { ledger.delete(it.id) }
        val wechat=ledger.saveAccount(LedgerAccount(name="微信钱包",amountCents=0,kind="wechat"))
        val alipay=ledger.saveAccount(LedgerAccount(name="支付宝钱包",amountCents=0,kind="alipay"))
        // The generic default is deliberately a third account, so a lost channel shows up.
        val cash=ledger.saveAccount(LedgerAccount(name="现金",amountCents=0,kind="cash"))
        ledger.setDefaultAccount(cash.uid)
        ledger.setChannelDefaultAccount("wechat",wechat.uid)
        ledger.setChannelDefaultAccount("alipay",alipay.uid)
        // Captured origins carry a task prefix, never a bare package name.
        fun captured(origin:String,cents:Long):Long =
            (ledger.ingest(Capture(Source.OCR,origin,"synthetic",now),
                ParsedBill(cents,Direction.EXPENSE,"测试商户","购物",now,"t-${UUID.randomUUID()}",true,"",true),
                screenshot=byteArrayOf(1)) as IngestResult.Saved).record.id
        val wechatRecord=captured("shake:${PaymentApps.WECHAT}",1_200)
        val alipayRecord=captured("shake:${PaymentApps.ALIPAY}",900)
        val autoRecord=captured("payment_auto:${PaymentApps.ALIPAY}",300)
        assertEquals(wechat.uid,ledger.get(wechatRecord)!!.accountUid)
        assertEquals(alipay.uid,ledger.get(alipayRecord)!!.accountUid)
        assertEquals(alipay.uid,ledger.get(autoRecord)!!.accountUid)
        // Balances follow the account, so a misattributed row would also corrupt them.
        val balances=ledger.accounts().associate { it.uid to it.amountCents }
        assertEquals(-1_200L,balances[wechat.uid])
        assertEquals(-1_200L,balances[alipay.uid])
        assertEquals(0L,balances[cash.uid])
        ledger.accounts().forEach { ledger.deleteAccount(it.id) }
        ledger.all().forEach { ledger.delete(it.id) }
    }

    @Test fun backupsRestoreDedupWithoutPixels() {
        val bytes = byteArrayOf(9,3,7)
        val payment = bill(bytes)
        val channels = net.ankio.ledger.capture.ChannelSettings(context)
        val json = LedgerBackup.encode(ledger,channels)
        val output = java.io.ByteArrayOutputStream()
        LedgerArchive.write(ledger,channels,output)
        val jsonHistory = org.json.JSONObject(json).getJSONObject("histories").getJSONArray(payment.uid).getJSONObject(0)
        assertTrue(jsonHistory.isNull("image"))
        assertEquals(ScreenshotStore.digest(bytes),jsonHistory.getString("frameHash"))
        jsonHistory.put("frameHash","malformed")
        val original = org.json.JSONObject(json)
        original.getJSONObject("histories").getJSONArray(payment.uid).put(0,jsonHistory)
        assertTrue(runCatching { LedgerBackup.decode(original.toString().byteInputStream()) }.isFailure)

        fun verifyRestoredPayment() {
            val restored = ledger.all().single()
            assertEquals(payment.uid,restored.uid)
            assertEquals(IngestResult.DuplicateSkipped,ledger.ingest(payment.capture,payment.bill,screenshot=bytes))
            assertEquals(1,ledger.captureHistory(restored.id).size)
            assertEquals(0,images.stats().getInt("count"))
            ledger.delete(restored.id)
        }
        ledger.delete(payment.id)
        assertEquals(1,LedgerBackup.restore(ledger,LedgerBackup.decode(json.byteInputStream())))
        verifyRestoredPayment()
        LedgerArchive.read(output.toByteArray().inputStream(),context.cacheDir).use {
            assertEquals(1,LedgerArchive.restore(ledger,it))
        }
        verifyRestoredPayment()
    }

    @Test fun upgradesV14AndKeepsFrameDigest() {
        images.setRetentionDays(1)
        val bytes = byteArrayOf(9,8,7)
        val payment = bill(bytes)
        val db = ledger.writableDatabase
        db.execSQL("ALTER TABLE capture_history RENAME TO fixture_history")
        db.execSQL("""CREATE TABLE capture_history(record_id INTEGER NOT NULL,sequence INTEGER NOT NULL,
            at INTEGER NOT NULL,kind TEXT NOT NULL,amount INTEGER,refunded INTEGER NOT NULL,
            raw_text TEXT NOT NULL,refund_mode TEXT NOT NULL,refund_id TEXT,refund_amount INTEGER,
            PRIMARY KEY(record_id,sequence))""")
        db.execSQL("""INSERT INTO capture_history SELECT record_id,sequence,at,kind,amount,refunded,
            raw_text,refund_mode,refund_id,refund_amount FROM fixture_history""")
        db.execSQL("DROP TABLE fixture_history")
        db.version=14
        ledger.close()
        ledger=LedgerStore(context,ledgerName,images)
        assertEquals(16,ledger.readableDatabase.version)
        assertArrayEquals(bytes,ledger.screenshot(payment.id))
        images.setRetentionDays(0)
        assertNull(ledger.screenshot(payment.id))
        assertEquals(IngestResult.DuplicateSkipped,ledger.ingest(payment.capture,payment.bill,screenshot=bytes))
        assertEquals(1,ledger.captureHistory(payment.id).size)
        assertEquals(0,images.stats().getInt("count"))
    }

    @Test fun midnightAndPolicySwitchReleaseHistoryAndUndoNotActiveOwners() {
        val midnight=java.time.ZonedDateTime.now().toLocalDate().plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        images.setRetentionDays(1)
        val image=byteArrayOf(7,8,9)
        for(state in listOf("HISTORY","UNDO","QUEUED")) images.put(state,image,now,state)
        images.cleanup(midnight-1);assertNotNull(images.image("UNDO"))
        images.cleanup(midnight);assertNull(images.image("UNDO"));assertNull(images.image("HISTORY"))
        images.put("bill",image,now,"HISTORY");images.setRetentionDays(0)
        assertNull(images.image("bill"));assertArrayEquals(image,images.image("QUEUED"))
        images.state("QUEUED","CANCELLED");assertEquals(0,images.stats().getInt("count"))
    }
}
