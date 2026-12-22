package net.ankio.ledger.data

import android.database.sqlite.SQLiteDatabase
import net.ankio.ledger.core.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class CategoryCompletionHostTest {
    private val context=RuntimeEnvironment.getApplication()
    private val name="c-${UUID.randomUUID().toString().take(8)}.db"
    init { context.getDatabasePath(name).parentFile!!.mkdirs() }
    private var store=LedgerStore(context,name)
    private val month="2025-06"
    private val at=LedgerReadView(store).window(month).start+86_400_000L

    @After fun close() { store.close();context.deleteDatabase(name) }

    private fun record(category:String="",direction:Direction=Direction.EXPENSE,time:Long=at):LedgerRecord =
        store.saveEdited(LedgerRecord(capture=Capture(Source.MANUAL,"manual","",time),
            bill=ParsedBill(1234L,direction,"午餐项目",category,time,null,true,"",true),
            state=RecordState.POSTED,note="保留备注",tags=listOf("生活")))

    private fun complete(record:LedgerRecord):LedgerStore.CategoryUndo {
        store.saveEdited(record.copy(bill=record.bill.copy(category="餐饮")))
        return requireNotNull(store.pendingCategoryUndo())
    }

    @Test fun undoChangesOnlyCategoryOnce() {
        val original=record()
        val saved=store.saveEdited(original.copy(bill=original.bill.copy(category="餐饮",amountCents=5678L,
            merchant="更新项目",occurredAt=at+60_000,direction=Direction.INCOME),note="更新备注"))
        val undo=store.pendingCategoryUndo()!!
        assertEquals("",undo.originalCategory)
        assertEquals("餐饮",undo.expectedCategory)
        assertTrue(store.undoRecordCategory(undo.token))
        assertEquals(saved.copy(bill=saved.bill.copy(category="")),store.get(original.id))
        assertFalse(store.undoRecordCategory(undo.token))
        assertEquals(1,store.all().size)
    }

    @Test fun concurrentEditsInvalidateUndo() {
        val mutations:List<(LedgerRecord)->Unit> = listOf(
            { current -> store.saveEdited(current.copy(bill=current.bill.copy(amountCents=9876L,merchant="新项目",
                occurredAt=at+120_000,direction=Direction.INCOME))) },
            { current -> store.setNote(current.id,current.uid,"并发备注") },
            { current -> store.setTag(current.id,current.uid,"新增标签",true) },
            { current -> store.setRecordCategory(current.id,current.uid,"购物") },
            { current ->
                store.setRecordCategory(current.id,current.uid,"购物")
                store.setRecordCategory(current.id,current.uid,"餐饮")
            },
            { current ->
                store.setNote(current.id,current.uid,"临时备注")
                store.setNote(current.id,current.uid,current.note)
            },
            { current ->
                assertTrue(store.softDelete(current.id))
                assertTrue(store.undoDelete(current.id))
            }
        )
        mutations.forEach { mutate ->
            val original=record()
            val receipt=complete(original)
            mutate(store.get(original.id)!!)
            val live=store.get(original.id)!!
            assertFalse(store.undoRecordCategory(receipt.token))
            assertEquals(live,store.get(original.id))
            store.delete(original.id)
        }
    }

    @Test fun invalidReceiptsFailSafely() {
        val first=record()
        val old=complete(first)
        val second=record()
        val current=complete(second)
        assertFalse(store.undoRecordCategory(old.token))
        assertFalse(store.undoRecordCategory(UUID.randomUUID().toString()))
        assertNotNull(store.pendingCategoryUndo())
        assertFalse(store.undoRecordCategory(current.token,current.expiresAt))
        assertEquals("餐饮",store.get(second.id)!!.bill.category)
        store.saveEdited(store.get(second.id)!!.let { it.copy(bill=it.bill.copy(category="")) })
        val deleted=complete(store.get(second.id)!!)
        assertTrue(store.softDelete(second.id))
        assertFalse(store.undoRecordCategory(deleted.token))
        assertTrue(store.undoDelete(second.id))
        assertEquals("餐饮",store.get(second.id)!!.bill.category)
    }

    @Test fun restartDropsReceipt() {
        val original=record()
        val receipt=complete(original)
        store.close();store=LedgerStore(context,name)
        assertNull(store.pendingCategoryUndo())
        assertFalse(store.undoRecordCategory(receipt.token))
        assertEquals("餐饮",store.get(original.id)!!.bill.category)
    }

    @Test fun summaryUsesUncategorizedBucket() {
        val empty=record()
        record("其他")
        record("餐饮",Direction.INCOME)
        val deleted=record();store.softDelete(deleted.id)
        val read=LedgerReadView(store)
        val summary=read.summary(month)
        val rows=summary.getJSONArray("categories")
        val bucket=(0 until rows.length()).map { rows.getJSONObject(it) }.single { it.getString("category")=="" }
        assertEquals("未分类",bucket.getString("name"))
        assertEquals(1234L,bucket.getLong("amount"))
        assertEquals(1,bucket.getInt("count"))
        val detail=read.records(month,direction="EXPENSE",category=bucket.getString("category"),statistical=true).getJSONArray("records")
        assertEquals(1,detail.length())
        assertEquals(empty.id,detail.getJSONObject(0).getLong("id"))
        assertEquals(2468L,summary.getJSONObject("totals").getLong("expense"))
    }

    @Test fun literalCategoryNamesDoNotCollideWithEmptyOrEachOther() {
        val categories=listOf("","未分类","__UNCATEGORIZED__","null","[\"\"]","分类 \" & < >")
        val expected=categories.associateWith { record(it).id }
        val read=LedgerReadView(store)
        val rows=read.summary(month).getJSONArray("categories")
        assertEquals(categories.size,rows.length())
        for(index in 0 until rows.length()) {
            val bucket=rows.getJSONObject(index)
            val category=bucket.getString("category")
            assertEquals(category.ifEmpty { "未分类" },bucket.getString("name"))
            assertEquals(1234L,bucket.getLong("amount"))
            assertEquals(1,bucket.getInt("count"))
            val detail=read.records(month,direction="EXPENSE",category=category,statistical=true).getJSONArray("records")
            assertEquals(1,detail.length())
            assertEquals(expected[category],detail.getJSONObject(0).getLong("id"))
            assertEquals(category,detail.getJSONObject(0).getString("category"))
        }
        assertEquals(categories.size,read.records(month).getJSONArray("records").length())
    }

    @Test fun uncategorizedPagingKeepsScope() {
        val ids=(1..205).map { record().id }.sortedDescending()
        record("餐饮");record("",Direction.INCOME)
        record(time=LedgerReadView(store).window("2025-07").start)
        val read=LedgerReadView(store)
        val first=read.records(month,direction="EXPENSE",category="")
        assertEquals(200,first.getJSONArray("records").length())
        assertTrue(first.getBoolean("hasMore"))
        val cursor=first.getJSONObject("nextCursor")
        val next=read.records(month,direction="EXPENSE",category="",
            beforeAt=cursor.getLong("occurredAt"),beforeId=cursor.getLong("id"))
        assertFalse(next.getBoolean("hasMore"))
        val actual=listOf(first,next).flatMap { page -> page.getJSONArray("records").let { rows ->
            (0 until rows.length()).map { rows.getJSONObject(it).getLong("id") }
        } }
        assertEquals(ids,actual)
    }

    private fun manualDraft():LedgerRecord = LedgerRecord(capture=Capture(Source.MANUAL,"manual","",at),
        bill=ParsedBill(1234L,Direction.EXPENSE,"午餐项目","",at,null,true,"",true),
        state=RecordState.POSTED,note="保留备注",tags=listOf("生活"))

    @Test fun committedDraftSurvivesLostResponseRestartAndChangedRetry() {
        val uid=UUID.randomUUID().toString()
        val draft=manualDraft()
        val account=store.saveAccount(LedgerAccount(name="草稿账户",amountCents=10000))
        var saved:LedgerRecord?=null
        try {
            // The write really commits before the simulated bridge loses its response.
            saved=store.saveManualDraft(uid,draft,account.uid,true)
            throw IllegalStateException("bridge response lost")
        } catch(error:IllegalStateException) { assertEquals("bridge response lost",error.message) }
        val original=requireNotNull(saved)
        assertEquals(1,store.all().size)
        store.close();store=LedgerStore(context,name)
        val retry=store.saveManualDraft(uid,draft.copy(bill=draft.bill.copy(amountCents=9999,merchant="已修改",
            category="餐饮",direction=Direction.INCOME,occurredAt=at+60000),note="不应覆盖",tags=emptyList()),null,true)
        assertEquals(original,retry)
        assertEquals(uid,retry.uid)
        assertEquals(1,store.all().size)
        assertEquals(1,store.captureHistory(retry.id).size)
        assertEquals(8766L,store.getAccount(account.id)!!.amountCents)
        assertNull(store.pendingCategoryUndo())
    }

    @Test fun independentDraftsWithIdenticalFieldsBothSave() {
        val draft=manualDraft()
        val first=store.saveManualDraft(UUID.randomUUID().toString(),draft)
        val second=store.saveManualDraft(UUID.randomUUID().toString(),draft)
        assertNotEquals(first.id,second.id)
        assertNotEquals(first.uid,second.uid)
        assertEquals(first.bill,second.bill)
        assertEquals(2,store.all().size)
    }

    @Test fun independentDatabaseHelpersAtomicallyClaimOneDraft() {
        val uid=UUID.randomUUID().toString()
        val draft=manualDraft()
        val account=store.saveAccount(LedgerAccount(name="并发账户",amountCents=10000))
        val helpers=List(4) { LedgerStore(context,name).also { it.writableDatabase } }
        val executor=java.util.concurrent.Executors.newFixedThreadPool(helpers.size)
        val start=java.util.concurrent.CountDownLatch(1)
        try {
            val results=helpers.map { helper -> executor.submit<LedgerRecord> {
                check(start.await(10,java.util.concurrent.TimeUnit.SECONDS))
                helper.saveManualDraft(uid,draft,account.uid,true)
            } }
            start.countDown()
            val saved=results.map { it.get(30,java.util.concurrent.TimeUnit.SECONDS) }
            assertEquals(1,saved.map { it.id }.distinct().size)
            assertTrue(saved.all { it==saved.first() })
            assertEquals(1,store.all().size)
            assertEquals(1,store.captureHistory(saved.first().id).size)
            assertEquals(8766L,store.getAccount(account.id)!!.amountCents)
        } finally { start.countDown();executor.shutdownNow();helpers.forEach { it.close() } }
    }

    @Test fun failedDraftTransactionDoesNotConsumeReceipt() {
        val uid=UUID.randomUUID().toString()
        val draft=manualDraft()
        try {
            store.saveManualDraft(uid,draft,"missing-account",true)
            fail("Invalid account must roll back the entire draft save")
        } catch(_:IllegalArgumentException) { }
        assertFalse(store.hasCaptureEvent("manual-draft:$uid"))
        assertTrue(store.all().isEmpty())
        val saved=store.saveManualDraft(uid,draft)
        assertEquals(saved,store.saveManualDraft(uid,draft))
        assertEquals(1,store.all().size)
    }

    @Test fun draftReplayDoesNotUndoLaterCategoryUndoOrResurrectDeletion() {
        val uid=UUID.randomUUID().toString()
        val draft=manualDraft()
        val saved=store.saveManualDraft(uid,draft)
        val undo=complete(saved)
        assertTrue(store.undoRecordCategory(undo.token))
        assertEquals("",store.saveManualDraft(uid,draft.copy(bill=draft.bill.copy(category="餐饮"))).bill.category)
        assertFalse(store.undoRecordCategory(undo.token))
        assertTrue(store.softDelete(saved.id))
        fun rejected() {
            try { store.saveManualDraft(uid,draft);fail("Deleted draft must not be recreated") }
            catch(error:IllegalArgumentException) { assertTrue(error.message!!.contains("已删除")) }
            assertNull(store.get(saved.id))
        }
        rejected()
        assertTrue(store.undoDelete(saved.id))
        assertEquals(saved,store.saveManualDraft(uid,draft))
        assertTrue(store.softDelete(saved.id))
        store.purgeExpiredDeletes(System.currentTimeMillis()+LedgerStore.UNDO_WINDOW_MS+1)
        // Exercise the real capture-event expiry path far beyond its seven-day window.
        val future=System.currentTimeMillis()+30*86_400_000L
        store.ingest(Capture(Source.MANUAL,"receipt-test","独立捕获",future),
            draft.bill.copy(amountCents=5678,occurredAt=future),"capture-${UUID.randomUUID()}")
        assertTrue(store.hasCaptureEvent("manual-draft:$uid"))
        store.close();store=LedgerStore(context,name)
        rejected()
        val replacement=store.saveManualDraft(UUID.randomUUID().toString(),draft)
        assertNotEquals(saved.id,replacement.id)
        store.delete(replacement.id)
        try { store.saveManualDraft(replacement.uid,draft);fail("Hard deletion must retain the receipt") }
        catch(_:IllegalArgumentException) { }
    }

    @Test fun v15UpgradePreservesData() {
        val original=record()
        store.close()
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path,null,SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("DROP TRIGGER records_edit_revision")
            db.execSQL("DROP TRIGGER deletion_edit_revision")
            // Android's bundled SQLite predates DROP COLUMN; rebuild the exact v15 table instead.
            val schema=db.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='records'",null).use {
                check(it.moveToFirst());it.getString(0)
            }
            val oldSchema=schema.replace(Regex(",\\s*edit_revision INTEGER NOT NULL DEFAULT 0"),"")
            check(oldSchema!=schema && !oldSchema.contains("edit_revision"))
            val columns=db.rawQuery("PRAGMA table_info(records)",null).use { c -> buildList {
                while(c.moveToNext())if(c.getString(1)!="edit_revision")add(c.getString(1))
            } }.joinToString(",")
            val indexes=db.rawQuery("SELECT sql FROM sqlite_master WHERE type='index' AND tbl_name='records' AND sql IS NOT NULL",null).use { c ->
                buildList { while(c.moveToNext())add(c.getString(0)) }
            }
            db.execSQL("ALTER TABLE records RENAME TO records_v16_fixture")
            db.execSQL(oldSchema)
            db.execSQL("INSERT INTO records($columns) SELECT $columns FROM records_v16_fixture")
            db.execSQL("DROP TABLE records_v16_fixture")
            indexes.forEach { db.execSQL(it) }
            db.version=15
        }
        store=LedgerStore(context,name)
        assertEquals(original,store.get(original.id))
        val undo=complete(original)
        store.setNote(original.id,original.uid,"升级后备注")
        assertFalse(store.undoRecordCategory(undo.token))
        assertEquals("升级后备注",store.get(original.id)!!.note)
        assertEquals("餐饮",store.get(original.id)!!.bill.category)
    }
}
