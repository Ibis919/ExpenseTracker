package net.ankio.ledger

import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import net.ankio.ledger.core.Capture
import net.ankio.ledger.core.Direction
import net.ankio.ledger.core.ParsedBill
import net.ankio.ledger.core.RecordState
import net.ankio.ledger.core.Source
import net.ankio.ledger.data.IngestResult
import net.ankio.ledger.ui.LedgerWebBridge
import net.ankio.ledger.ui.MainActivity
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Exercises the real JavaScript boundary and SQLite store without replacing the native bridge. */
@RunWith(AndroidJUnit4::class)
class LedgerWebBridgeTest {
    private val app get() = ApplicationProvider.getApplicationContext<LedgerApp>()

    @Test fun saveEditSnapshotAndDeleteKeepTheRealRecordIdentity() = withBridge { bridge ->
        var id = 0L
        try {
            val saved = JSONObject(bridge.save(input().toString()))
            assertTrue(saved.toString(), saved.getBoolean("ok"))
            id = saved.getLong("id")
            val original = app.store.get(id)!!
            assertEquals(1234L, original.bill.amountCents)
            assertEquals(Source.MANUAL, original.capture.source)
            val edited = JSONObject(bridge.save(input(id).put("amount", "1.01")
                .put("direction", "INCOME").put("note", "修改备注").toString()))
            assertTrue(edited.toString(), edited.getBoolean("ok"))
            val record = app.store.get(id)!!
            assertEquals(original.uid, record.uid)
            assertEquals(original.capture, record.capture)
            assertEquals(101L, record.bill.amountCents)
            assertEquals(Direction.INCOME, record.bill.direction)
            assertEquals("修改备注", record.note)
            val snapshot = JSONObject(bridge.snapshot())
            assertTrue(snapshot.toString(), snapshot.getBoolean("ok"))
            val array = snapshot.getJSONArray("records")
            val shown = (0 until array.length()).map { array.getJSONObject(it) }
                .single { it.getLong("id") == id }
            assertEquals(record.uid, shown.getString("uid"))
            assertEquals(101L, shown.getLong("amountCents"))
            assertEquals("POSTED", shown.getString("state"))
            assertEquals("", shown.getString("rawText"))
            assertTrue(shown.isNull("duplicateId"))
            val channels = snapshot.getJSONObject("channels")
            listOf("ocr", "sms", "notification").forEach { key ->
                assertTrue(channels.getJSONObject(key).get("enabled") is Boolean)
                assertTrue(channels.getJSONObject(key).get("permitted") is Boolean)
            }
            assertTrue(JSONObject(bridge.delete(id)).getBoolean("ok"))
            assertNull(app.store.get(id))
            assertFalse(JSONObject(bridge.delete(id)).getBoolean("ok"))
        } finally { if (id > 0) app.store.delete(id) }
    }

    @Test fun manualSaveKeepsEmptyCategoryPostedAndVisibleInUncategorizedView() = withBridge { bridge ->
        val data=input().put("merchant","项目名称测试").put("category","")
        val saved=JSONObject(bridge.save(data.toString()))
        assertTrue(saved.toString(),saved.getBoolean("ok"))
        val id=saved.getLong("id")
        try {
            val record=app.store.get(id)!!
            assertEquals("",record.bill.category)
            assertEquals(RecordState.POSTED,record.state)
            val month=java.text.SimpleDateFormat("yyyy-MM",java.util.Locale.ROOT).format(java.util.Date(record.bill.occurredAt))
            val listed=JSONObject(bridge.uncategorizedRecords(month,"EXPENSE",0))
            assertTrue(listed.toString(),listed.getBoolean("ok"))
            assertTrue((0 until listed.getJSONArray("records").length()).any { listed.getJSONArray("records").getJSONObject(it).getLong("id")==id })
            assertEquals("",app.store.get(id)!!.bill.category)
        } finally { app.store.delete(id) }
    }
    @Test fun categoryCompletionUndoPreservesLatestCoreFieldsAndRejectsReplay() = withBridge { bridge ->
        val data=input().put("category","")
        val id=JSONObject(bridge.save(data.toString())).getLong("id")
        try {
            val original=app.store.get(id)!!
            val edited=JSONObject(bridge.save(data.put("id",id).put("category","餐饮")
                .put("amount","56.78").put("merchant","补分类时更新项目").put("direction","INCOME")
                .put("occurredAt",original.bill.occurredAt-60_000).put("note","更新备注").toString()))
            assertTrue(edited.toString(),edited.getBoolean("ok"))
            val saved=app.store.get(id)!!
            val token=edited.getJSONObject("categoryUndo").getString("token")
            assertTrue(JSONObject(bridge.undoCategory(token)).getBoolean("ok"))
            assertEquals(saved.copy(bill=saved.bill.copy(category="")),app.store.get(id))
            assertEquals(original.uid,app.store.get(id)!!.uid)
            assertFalse(JSONObject(bridge.undoCategory(token)).getBoolean("ok"))
        } finally { app.store.delete(id) }
    }

    @Test fun categoryUndoRejectsConcurrentNoteEditWithoutOverwritingIt() = withBridge { bridge ->
        val data=input().put("category","")
        val id=JSONObject(bridge.save(data.toString())).getLong("id")
        try {
            val completed=JSONObject(bridge.save(data.put("id",id).put("category","餐饮").toString()))
            val token=completed.getJSONObject("categoryUndo").getString("token")
            val current=app.store.get(id)!!
            app.store.setNote(id,current.uid,"并发保存的备注")
            val beforeUndo=app.store.get(id)!!
            assertFalse(JSONObject(bridge.undoCategory(token)).getBoolean("ok"))
            assertEquals(beforeUndo,app.store.get(id))
            assertEquals("餐饮",app.store.get(id)!!.bill.category)
        } finally { app.store.delete(id) }
    }

    @Test fun uncategorizedSnapshotsKeepScopeKeysCountsAndRevisionReset() = withBridge { bridge ->
        val ids=mutableListOf<Long>()
        try {
            val read=net.ankio.ledger.data.LedgerReadView(app.store)
            val june=read.window("2025-06").start+86_400_000
            val july=read.window("2025-07").start+86_400_000
            fun save(at:Long,category:String,direction:String="EXPENSE"):Long {
                val id=JSONObject(bridge.save(input().put("occurredAt",at).put("category",category)
                    .put("direction",direction).toString())).getLong("id")
                ids+=id;return id
            }
            val empty=save(june,"")
            val namedUncategorized=save(june,"未分类")
            val namedSentinel=save(june,"__UNCATEGORIZED__")
            val categorized=save(june,"其他")
            val nextMonth=save(july,"")
            val income=save(june,"","INCOME")
            val normal=JSONObject(bridge.snapshotFirst("2025-06","","EXPENSE",""))
            val pending=JSONObject(bridge.snapshotUncategorizedFirst("2025-06","EXPENSE",normal.getString("viewKey")))
            assertTrue(pending.toString(),pending.getBoolean("ok"))
            assertFalse(pending.optBoolean("unchanged"))
            fun shown(result:JSONObject)=result.getJSONArray("records").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it).getLong("id") }.toSet()
            }
            assertTrue(empty in shown(pending))
            assertFalse(categorized in shown(pending))
            assertFalse(namedUncategorized in shown(pending))
            assertFalse(namedSentinel in shown(pending))
            assertFalse(nextMonth in shown(pending))
            assertFalse(income in shown(pending))
            assertTrue(JSONObject(bridge.snapshotUncategorizedFirst("2025-06","EXPENSE",pending.getString("viewKey"))).getBoolean("unchanged"))
            assertTrue(nextMonth in shown(JSONObject(bridge.snapshotUncategorizedFirst("2025-07","EXPENSE",pending.getString("viewKey")))))
            assertTrue(income in shown(JSONObject(bridge.snapshotUncategorizedFirst("2025-06","INCOME",pending.getString("viewKey")))))
            val count=JSONObject(bridge.uncategorizedCount("2025-06","EXPENSE")).getInt("count")
            val saved=JSONObject(bridge.save(input(empty).put("occurredAt",june).toString()))
            assertEquals(count-1,JSONObject(bridge.uncategorizedCount("2025-06","EXPENSE")).getInt("count"))
            val stale=JSONObject(bridge.uncategorizedPage("2025-06","EXPENSE",june,empty,pending.getString("dataRevision")))
            assertTrue(stale.getBoolean("reset"))
            assertTrue(JSONObject(bridge.undoCategory(saved.getJSONObject("categoryUndo").getString("token"))).getBoolean("ok"))
            assertEquals(count,JSONObject(bridge.uncategorizedCount("2025-06","EXPENSE")).getInt("count"))
            val bucket=JSONObject(bridge.statistics("2025-06")).getJSONObject("summary").getJSONArray("categories").let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it) }.single {
                    it.getString("direction")=="EXPENSE" && it.getString("category")==""
                }
            }
            assertEquals("未分类",bucket.getString("name"))
            assertTrue(empty in shown(JSONObject(bridge.statisticsRecords("2025-06",bucket.getString("category"),"EXPENSE",0))))
            for((category,id) in listOf("" to empty,"未分类" to namedUncategorized,"__UNCATEGORIZED__" to namedSentinel)) {
                val detail=shown(JSONObject(bridge.statisticsRecords("2025-06",category,"EXPENSE",0)))
                assertTrue(id in detail)
                assertEquals(setOf(id),detail.intersect(setOf(empty,namedUncategorized,namedSentinel)))
                val edited=JSONObject(bridge.save(input(id).put("occurredAt",june).put("category",category).toString()))
                assertTrue(edited.toString(),edited.getBoolean("ok"))
                assertEquals(category,app.store.get(id)!!.bill.category)
            }
        } finally { ids.forEach(app.store::delete) }
    }

    @Test fun malformedNumbersTypesEnumsLengthsAndMissingRecordsAreRejected() = withBridge { bridge ->
        val invalid = listOf(
            input().apply { remove("draftUid") },
            input().put("draftUid",JSONObject.NULL),
            input().put("draftUid","not-a-uuid"),
            input().put("draftUid",42),
            input().put("id", 0.5),
            input().put("id", "0"),
            input().put("id", -1),
            input().put("id", 9_007_199_254_740_992L),
            input().put("occurredAt", 1.5),
            input().put("occurredAt", "1760000000000"),
            input().put("occurredAt", 0),
            input().put("occurredAt", 4_102_444_800_001L),
            input().put("amount", 12.34),
            input().put("amount", "1e2"),
            input().put("amount", "0.001"),
            input().put("amount", "0"),
            input().put("amount", "1000000000"),
            input().put("direction", "expense"),
            input().put("merchant", "商".repeat(1025)),
            input().put("note", "注".repeat(501)),
            input().put("confirmDuplicate", "true"),
            input(9_007_199_254_740_991L),
        )
        val before = app.store.all().map { it.uid }.toSet()
        invalid.forEach { data ->
            val result = JSONObject(bridge.save(data.toString()))
            assertFalse("Unexpectedly accepted $data: $result", result.getBoolean("ok"))
            assertTrue(result.getString("error").isNotBlank())
        }
        assertFalse(JSONObject(bridge.save("not JSON")).getBoolean("ok"))
        assertFalse(JSONObject(bridge.delete(0)).getBoolean("ok"))
        assertFalse(JSONObject(bridge.delete(-1)).getBoolean("ok"))
        assertEquals(before, app.store.all().map { it.uid }.toSet())
    }

    @Test fun possibleDuplicateRequiresExplicitConfirmationAndPreservesCapturedSource() = withBridge { bridge ->
        val createdIds = mutableListOf<Long>()
        try {
            val now = System.currentTimeMillis()
            val merchant = "桥接重复测试-${UUID.randomUUID()}"
            val capture = Capture(Source.SMS, "95588", "合成测试 $merchant 18.50元", now)
            val bill = ParsedBill(1850, Direction.EXPENSE, merchant, "其他", now, null, true, "", true)
            val first = (app.store.ingest(capture, bill) as IngestResult.Saved).record
            createdIds += first.id
            val review = (app.store.ingest(capture, bill) as IngestResult.Saved).record
            createdIds += review.id
            assertEquals(RecordState.REVIEW, review.state)
            assertEquals(first.id, review.duplicateId)
            val blocked = JSONObject(bridge.save(input(review.id).toString()))
            assertFalse(blocked.getBoolean("ok"))
            assertTrue(blocked.getBoolean("duplicateRequired"))
            assertEquals(review, app.store.get(review.id))
            val accepted = JSONObject(bridge.save(input(review.id).put("confirmDuplicate", true).toString()))
            assertTrue(accepted.toString(), accepted.getBoolean("ok"))
            val posted = app.store.get(review.id)!!
            assertEquals(review.uid, posted.uid)
            assertEquals(review.capture, posted.capture)
            assertEquals(RecordState.POSTED, posted.state)
            assertNull(posted.duplicateId)
            assertEquals("", posted.reason)
        } finally { createdIds.forEach(app.store::delete) }
    }

    @Test fun incompleteCaptureRemainsVisibleAsNullableReviewInSnapshot() = withBridge { bridge ->
        val now = System.currentTimeMillis()
        val capture = Capture(Source.IMAGE, "image", "合成未完整截图 ${UUID.randomUUID()}", now)
        val bill = ParsedBill(null, null, "", "其他", now, null, false, "请核对金额和方向")
        val record = (app.store.ingest(capture, bill) as IngestResult.Saved).record
        try {
            val array = JSONObject(bridge.snapshot()).getJSONArray("records")
            val shown = (0 until array.length()).map { array.getJSONObject(it) }
                .single { it.getLong("id") == record.id }
            assertTrue(shown.isNull("amountCents"))
            assertTrue(shown.isNull("direction"))
            assertEquals("REVIEW", shown.getString("state"))
            assertEquals("IMAGE", shown.getString("source"))
            assertEquals(capture.text, shown.getString("rawText"))
            assertEquals(bill.reason, shown.getString("reason"))
        } finally { app.store.delete(record.id) }
    }

    /** The capture card's note field writes through this; nothing else may change. */
    @Test fun captureCardNoteIsSavedWithoutTouchingTheBill() = withBridge {
        val now = System.currentTimeMillis()
        val capture = Capture(Source.OCR, "shake:com.tencent.mm", "合成摇一摇备注 ${UUID.randomUUID()}", now)
        val bill = ParsedBill(1234L, Direction.EXPENSE, "合成备注商户", "餐饮", now, null, true, "")
        val record = (app.store.ingest(capture, bill) as IngestResult.Saved).record
        try {
            val saved = app.store.setNote(record.id, record.uid, "  午饭请同事  ")
            assertEquals("午饭请同事", saved.note)
            assertEquals(1234L, saved.bill.amountCents)
            assertEquals(Direction.EXPENSE, saved.bill.direction)
            assertEquals(record.bill.merchant, saved.bill.merchant)
            assertEquals(capture, saved.capture)
            assertEquals(RecordState.POSTED, saved.state)

            // A stale identity must not edit someone else's bill.
            runCatching { app.store.setNote(record.id, "other-uid", "不应写入") }.also {
                assertTrue("$it", it.isFailure)
            }
            assertEquals("午饭请同事", app.store.get(record.id)!!.note)

            // Repeating the same text is a no-op, and clearing is allowed.
            assertEquals("午饭请同事", app.store.setNote(record.id, record.uid, "午饭请同事").note)
            assertEquals("", app.store.setNote(record.id, record.uid, "").note)
        } finally { app.store.delete(record.id) }
    }

    @Test fun lostCreateResponseReturnsOriginalIdWithoutReplayingChangedFieldsOrDeletion() = withBridge { bridge ->
        val data=input().put("category","")
        val uid=data.getString("draftUid")
        var id=0L
        try {
            fun losingBridgeCall() {
                val committed=JSONObject(bridge.save(data.toString()))
                assertTrue(committed.toString(),committed.getBoolean("ok"))
                id=committed.getLong("id")
                throw IllegalStateException("response lost after native commit")
            }
            try { losingBridgeCall();fail("Expected the injected response failure") }
            catch(error:IllegalStateException) { assertEquals("response lost after native commit",error.message) }
            val original=app.store.get(id)!!
            val retry=JSONObject(bridge.save(data.put("merchant","重试修改，不应覆盖").put("amount","56.78")
                .put("category","餐饮").toString()))
            assertTrue(retry.toString(),retry.getBoolean("ok"))
            assertEquals(id,retry.getLong("id"))
            assertEquals(original,app.store.get(id))
            assertEquals(1,app.store.all().count { it.uid==uid })
            assertTrue(app.store.softDelete(id))
            assertFalse(JSONObject(bridge.save(data.toString())).getBoolean("ok"))
            assertTrue(app.store.undoDelete(id))
            assertEquals(id,JSONObject(bridge.save(data.toString())).getLong("id"))
            app.store.delete(id)
            assertFalse(JSONObject(bridge.save(data.toString())).getBoolean("ok"))
            assertFalse(app.store.all().any { it.uid==uid })
        } finally { if(id>0)app.store.delete(id) }
    }

    private fun input(id: Long = 0) = JSONObject().put("id", id).put("draftUid",java.util.UUID.randomUUID().toString()).put("amount", "12.34")
        .put("direction", "EXPENSE").put("merchant", "桥接合成测试商户")
        .put("category", "餐饮").put("occurredAt", System.currentTimeMillis())
        .put("note", "测试备注").put("confirmDuplicate", false)

    private fun withBridge(test: (LedgerWebBridge) -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var bridge: LedgerWebBridge
            scenario.onActivity { bridge = LedgerWebBridge(it) }
            // JavascriptInterface calls normally run on WebView's background bridge thread.
            test(bridge)
        }
    }
}
