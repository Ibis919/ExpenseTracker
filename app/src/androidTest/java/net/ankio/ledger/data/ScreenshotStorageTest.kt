package net.ankio.ledger.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import net.ankio.ledger.core.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ScreenshotStorageTest {
    private val context=ApplicationProvider.getApplicationContext<Context>()
    private val namespace="test-images-${UUID.randomUUID()}"
    private val images=ScreenshotStore(context,namespace)
    private val ledgerName="$namespace-ledger.db"
    private val taskName="$namespace-task.db"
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

    @Test fun queuedImagesSurviveBudgetAndEvictedHistoryKeepsBillsAndIcons() {
        val bytes=byteArrayOf(1,2,3)
        val icon=byteArrayOf(9,8,7)
        val record=bill(bytes,icon)
        images.put("failed",byteArrayOf(4),now-8*DAY,"FAILED")
        images.put("queued",bytes,now-50*DAY,"QUEUED")
        images.cleanup(now+31*DAY,0)
        assertNotNull(ledger.get(record.id));assertEquals(RecordState.POSTED,ledger.get(record.id)!!.state)
        assertArrayEquals(icon,ledger.merchantIcon(record.id));assertNull(images.image("failed"))
        assertArrayEquals(bytes,images.image("queued"))
        assertNull(ledger.screenshot(record.id)) // Active task ownership is not bill ownership.
        images.state("queued","FAILED");images.cleanup(now+31*DAY,0)
        assertNull(ledger.historyScreenshot(record.id,1))
        assertEquals(1,ledger.captureHistory(record.id).size)
        assertFalse(ledger.captureHistory(record.id).single().hasScreenshot)
        assertEquals(0,images.stats().getInt("count"))
        assertEquals(123L,ledger.get(record.id)!!.bill.amountCents)
        assertArrayEquals(icon,ledger.merchantIcon(record.id))
    }

    @Test fun noBillAndDuplicateDiscardOnlyTheirOwnReference() {
        images.setRetentionDays(1)
        val bytes=byteArrayOf(7,6,5)
        val record=bill(bytes)
        val id=tasks.create(Source.OCR,"shake:com.tencent.mm");tasks.prepared(id,bytes)
        tasks.update(id,"DUPLICATE","已有记录")
        assertNull(tasks.image(id));assertArrayEquals(bytes,ledger.screenshot(record.id))
        assertFalse(tasks.snapshot().getJSONObject(0).getBoolean("hasScreenshot"))
        val second=tasks.create(Source.OCR,"shake:com.tencent.mm");tasks.prepared(second,byteArrayOf(3))
        tasks.update(second,"NO_BILL","不是账单");assertNull(tasks.image(second))
        assertEquals(1,images.stats().getInt("count"))
    }

    @Test fun replacingReferenceReclaimsOnlyAnUnsharedPreviousImage() {
        images.setRetentionDays(1)
        val first=byteArrayOf(11,12);val second=byteArrayOf(21,22)
        val originalHash=images.put("first",first,now,"HISTORY")
        images.put("shared",first,now,"QUEUED")
        images.put("first",second,now,"HISTORY")
        assertEquals(2,images.stats().getInt("count"));assertArrayEquals(first,images.image("shared"))
        images.put("shared",second,now,"QUEUED")
        assertFalse(File(context.filesDir,"$namespace/$originalHash.jpg").exists())
        assertEquals(1,images.stats().getInt("count"));assertArrayEquals(second,images.image("first"))
        images.put("first",second,now,"HISTORY")
        images.release("absent");images.release("first")
        assertArrayEquals(second,images.image("shared"))
        images.release("shared");assertEquals(0,images.stats().getInt("count"))
    }

    @Test fun legacyBlobsMigrateIdempotentlyAndDeduplicateAcrossBothDatabases() {
        images.setRetentionDays(1)
        // Larger than CursorWindow: migration must use bounded chunk reads.
        val bytes=ByteArray(3*1024*1024) { (it%251).toByte() }
        val record=bill(byteArrayOf(1))
        ledger.writableDatabase.execSQL("UPDATE capture_images SET image=? WHERE record_id=?",arrayOf(bytes,record.id))
        ledger.close();LegacyLedgerSchemaFixture.project(context.getDatabasePath(ledgerName).path,5)
        val id=tasks.create(Source.OCR,"shake:com.tencent.mm")
        tasks.writableDatabase.execSQL("UPDATE tasks SET image=?,status='FAILED' WHERE id=?",arrayOf(bytes,id))
        tasks.writableDatabase.version=2;tasks.close()
        ledger=LedgerStore(context,ledgerName,images);tasks=RecognitionTasks(context,taskName,images)
        assertArrayEquals(bytes,ledger.screenshot(record.id));assertNull(tasks.image(id))
        assertEquals(14,ledger.readableDatabase.version);assertEquals(3,tasks.readableDatabase.version)
        assertEquals(0,ledger.readableDatabase.rawQuery("SELECT COUNT(*) FROM capture_images WHERE image IS NOT NULL",null).use { it.moveToFirst();it.getInt(0) })
        assertEquals(0,tasks.readableDatabase.rawQuery("SELECT COUNT(*) FROM tasks WHERE image IS NOT NULL",null).use { it.moveToFirst();it.getInt(0) })
        images.cleanup(now);assertEquals(1,images.stats().getInt("count"))
        ledger.close();ledger=LedgerStore(context,ledgerName,images)
        assertArrayEquals(bytes,ledger.screenshot(record.id));assertNotNull(ledger.get(record.id))
    }

    @Test fun interruptedPaymentResumesOnlyWithAuthorizableOriginAndImage() {
        val queued=tasks.create(Source.OCR,"payment_auto:com.tencent.mm");tasks.queued(queued,byteArrayOf(1))
        val running=tasks.create(Source.OCR,"shake:com.tencent.mm");tasks.prepared(running,byteArrayOf(2))
        val imported=tasks.create(Source.IMAGE,"导入截图");tasks.prepared(imported,byteArrayOf(3))
        val capturing=tasks.create(Source.OCR,"payment_auto:com.tencent.mm")
        tasks.recoverInterrupted()
        assertEquals("QUEUED",tasks.status(queued));assertEquals("QUEUED",tasks.status(running))
        assertEquals("FAILED",tasks.status(imported));assertEquals("FAILED",tasks.status(capturing))
        assertEquals(listOf(queued,running),tasks.pendingQueued().map { it.first })
        images.cleanup(now+365*DAY,0)
        assertNotNull(tasks.image(queued));assertNotNull(tasks.image(running))
    }

    @Test fun restartingTaskDatabaseRetainsQueuedImageAndCancelledEntryCannotBeRequeued() {
        val bytes=byteArrayOf(4,2,8)
        val id=tasks.create(Source.OCR,"payment_auto:com.eg.android.AlipayGphone")
        assertTrue(tasks.queued(id,bytes));tasks.close()
        tasks=RecognitionTasks(context,taskName,images);tasks.recoverInterrupted()
        assertEquals(listOf(id to "payment_auto:com.eg.android.AlipayGphone"),tasks.pendingQueued())
        assertArrayEquals(bytes,tasks.image(id))
        assertTrue(tasks.update(id,"CANCELLED","应用授权已撤销"))
        assertFalse(tasks.queued(id,bytes));assertNull(tasks.image(id))
        assertTrue(tasks.pendingQueued().isEmpty())
        assertEquals(0,images.stats().getInt("count"))
    }

    private fun png(color:Int):ByteArray {
        val bitmap=android.graphics.Bitmap.createBitmap(7,5,android.graphics.Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            java.io.ByteArrayOutputStream().use { out ->
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out));out.toByteArray()
            }
        } finally { bitmap.recycle() }
    }

    @Test fun immediatelyReleaseOnlyOwnedCopiesAndKeepLedger() {
        val input=File(context.cacheDir,"$namespace-picked.png")
        val other=File(context.filesDir,"$namespace/other.jpg")
        val image=png(android.graphics.Color.BLUE);val sentinel=png(android.graphics.Color.RED)
        input.writeBytes(image);other.writeBytes(sentinel)
        try {
            assertEquals(0,images.retentionDays())
            val first=tasks.create(Source.IMAGE,"synthetic");val second=tasks.create(Source.IMAGE,"synthetic")
            tasks.prepared(first,input.readBytes());tasks.queued(second,input.readBytes())
            val record=bill(image,sentinel)
            tasks.update(first,"SUCCEEDED","ok",record.id)
            assertNull(tasks.image(first));assertNull(ledger.historyScreenshot(record.id,1))
            assertArrayEquals(image,tasks.image(second));tasks.update(second,"FAILED","synthetic")
            assertEquals(0,images.stats().getInt("count"));assertEquals(record.bill,ledger.get(record.id)!!.bill)
            assertArrayEquals(sentinel,ledger.merchantIcon(record.id))
            assertArrayEquals(image,input.readBytes());assertArrayEquals(sentinel,other.readBytes())
        } finally {input.delete();other.delete()}
    }

    @Test fun midnightAndPolicySwitchReleaseHistoryAndUndoNotActiveOwners() {
        val midnight=java.time.ZonedDateTime.now().toLocalDate().plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        images.setRetentionDays(1)
        val image=png(android.graphics.Color.GREEN)
        for(state in listOf("HISTORY","UNDO","QUEUED")) images.put(state,image,now,state)
        images.cleanup(midnight-1);assertNotNull(images.image("UNDO"))
        images.cleanup(midnight);assertNull(images.image("UNDO"));assertNull(images.image("HISTORY"))
        images.put("bill",image,now,"HISTORY");images.setRetentionDays(0)
        assertNull(images.image("bill"));assertArrayEquals(image,images.image("QUEUED"))
        images.state("QUEUED","CANCELLED");assertEquals(0,images.stats().getInt("count"))
    }
    companion object { private const val DAY=86_400_000L }
}
