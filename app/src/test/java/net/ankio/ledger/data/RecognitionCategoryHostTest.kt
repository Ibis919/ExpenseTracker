package net.ankio.ledger.data

import net.ankio.ledger.core.Capture
import net.ankio.ledger.core.Direction
import net.ankio.ledger.core.LocalOcrBillParser
import net.ankio.ledger.core.LocalOcrLine
import net.ankio.ledger.core.ParsedBill
import net.ankio.ledger.core.Source
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.time.Instant
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RecognitionCategoryHostTest {
    private val context = RuntimeEnvironment.getApplication()
    private val database = "recognition-categories-${UUID.randomUUID()}.db"
    private val store = LedgerStore(context, database)
    private val now = Instant.parse("2026-10-15T12:00:00Z").toEpochMilli()
    private var index = 0

    @After fun cleanup() {
        store.close()
        context.deleteDatabase(database)
    }

    @Test fun pinduoduoUsesShoppingForShakeScreenshotAndAutomaticSaves() {
        val lines = listOf("商户名称：拼多多", "先用后付 实付: ¥6.89(免运费)").map(::LocalOcrLine)
        val parsed = requireNotNull(LocalOcrBillParser.parse(lines, 0, 0, now))
        assertTrue(parsed.reliable)
        assertEquals("购物消费", parsed.category)

        val shake = save(parsed, Source.OCR)
        val screenshot = save(parsed, Source.IMAGE)
        val automatic = save(parsed, Source.OCR, eventKey = "automatic-payment")
        for (record in listOf(shake, screenshot, automatic)) {
            assertEquals("购物", store.get(record.id)?.bill?.category)
        }
        assertTrue(store.customCategories().isEmpty())

        save(bill("购物", Direction.EXPENSE), Source.MANUAL)
        val categories = LedgerReadView(store).summary("2026-10").getJSONArray("categories")
        assertEquals(1, categories.length())
        val shopping = categories.getJSONObject(0)
        assertEquals("购物", shopping.getString("name"))
        assertEquals(4, shopping.getInt("count"))
        assertEquals(2_756L, shopping.getLong("amount"))
    }

    @Test fun postedCategoryEditPersistsOnlyCategoryAndMovesItsStatistics() {
        val record=save(bill("餐饮",Direction.EXPENSE),Source.MANUAL)
        val custom=CustomCategory("宠物",Direction.EXPENSE)
        assertTrue(store.addCategory(custom))
        val updated=store.setRecordCategory(record.id,record.uid,custom.name)

        assertEquals(custom.name,updated.bill.category)
        assertEquals(updated,store.get(record.id))
        assertEquals(record.bill.copy(category=custom.name),updated.bill)
        assertEquals(record.capture,updated.capture)
        assertEquals(record.accountUid,updated.accountUid)
        assertEquals(record.accountEffect,updated.accountEffect)
        val categories=LedgerReadView(store).summary("2026-10").getJSONArray("categories")
        assertEquals(1,categories.length())
        assertEquals(custom.name,categories.getJSONObject(0).getString("name"))
        assertEquals(1,categories.getJSONObject(0).getInt("count"))
        assertEquals(689L,categories.getJSONObject(0).getLong("amount"))

        store.deleteCategory(custom)
        assertEquals(custom.name,store.get(record.id)?.bill?.category)
        assertTrue(runCatching {store.setRecordCategory(record.id,record.uid,custom.name)}.isFailure)
        assertTrue(runCatching {store.setRecordCategory(record.id,"stale-uid","购物")}.isFailure)
        assertEquals(custom.name,store.get(record.id)?.bill?.category)
        assertTrue(runCatching {store.setRecordCategory(record.id,record.uid,"工资")}.isFailure)
        assertTrue(runCatching {store.setRecordCategory(Long.MAX_VALUE,record.uid,"购物")}.isFailure)
        val income=save(bill("工资",Direction.INCOME),Source.MANUAL)
        assertTrue(runCatching {store.setRecordCategory(income.id,income.uid,"购物")}.isFailure)
        assertEquals("奖金",store.setRecordCategory(income.id,income.uid,"奖金").bill.category)
    }

    @Test fun exactCategoriesMustStillBeConfiguredForTheBillsDirection() {
        val alias = CustomCategory("购物消费", Direction.EXPENSE)
        val income = CustomCategory("闲置出售", Direction.INCOME)
        assertTrue(store.addCategory(alias))
        assertTrue(store.addCategory(income))

        val original = save(bill(alias.name, Direction.EXPENSE))
        assertEquals(alias.name, original.bill.category)
        assertEquals(income.name, save(bill(income.name, Direction.INCOME)).bill.category)
        assertEquals("其他", save(bill(income.name, Direction.EXPENSE)).bill.category)
        assertEquals("其他收入", save(bill("购物", Direction.INCOME)).bill.category)
        assertEquals("其他收入", save(bill("未知分类", Direction.INCOME)).bill.category)
        assertEquals("其他", save(bill("未知分类", Direction.EXPENSE), Source.IMAGE, requireReview = true).bill.category)
        assertEquals("未知分类", save(bill("未知分类", Direction.EXPENSE), Source.MANUAL).bill.category)

        store.deleteCategory(alias)
        store.deleteCategory(income)
        assertEquals("购物", save(bill(alias.name, Direction.EXPENSE)).bill.category)
        assertEquals("其他收入", save(bill(income.name, Direction.INCOME)).bill.category)
        assertEquals(alias.name, store.get(original.id)?.bill?.category)
        assertTrue(store.customCategories().isEmpty())
    }

    private fun bill(category: String, direction: Direction) =
        ParsedBill(689L, direction, "合成商户", category, now, null, true, "")

    private fun save(bill: ParsedBill, source: Source = Source.OCR, eventKey: String? = null,
                     requireReview: Boolean = false): LedgerRecord {
        val at = now + ++index * 86_400_000L
        val capture = Capture(source, if (source == Source.IMAGE) "image" else "com.tencent.mm", "合成账单 $index", at)
        val result = store.ingest(capture, bill.copy(occurredAt = at), eventKey = eventKey, requireReview = requireReview)
        return (result as IngestResult.Saved).record
    }
}
