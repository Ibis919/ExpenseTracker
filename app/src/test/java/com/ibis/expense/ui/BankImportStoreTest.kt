package com.ibis.expense.ui

import android.app.Application
import android.net.Uri
import androidx.room.Room
import com.ibis.expense.data.*
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class BankImportStoreTest {
    private lateinit var app: Application
    private lateinit var db: ExpenseDatabase
    private lateinit var store: BankImportStore
    private val original = ExpenseRecord(11, 125, LocalDate.parse("2025-01-01").toEpochDay(), 12345, "旧分类", " 咖啡 ", paymentMethod = "微信")
    private fun open() {
        db = Room.databaseBuilder(app, ExpenseDatabase::class.java, "bank-test.db").build()
        store = BankImportStore(db, app.contentResolver)
    }

    @Before fun setup() = runBlocking {
        app = RuntimeEnvironment.getApplication()
        app.deleteDatabase("bank-test.db")
        open()
        val dao = db.dao()
        dao.insertCategory(Category("旧分类", "🍵", 1))
        dao.insertRecurring(RecurringExpense(4, 125, 1, "旧分类", "每月", "微信"))
        dao.insertTemplate(RecordTemplate(5, 125, "旧分类", "模板", "微信"))
        dao.upsertAccountBalance(AccountBalance("微信", 98765))
        dao.insertAll(listOf(original.copy(recurringId = 4), original.copy(id = 12, amountCents = 25, type = TransactionType.REFUND, relatedRecordId = 11),
            original.copy(id = 13, note = "已删", deletedAt = 67890)))
        app.getSharedPreferences("settings", 0).edit().putLong("budget_cents", 123456).commit()
        Unit
    }

    @After fun close() { db.close(); app.deleteDatabase("bank-test.db") }

    private suspend fun snapshot() = BackupManager.capture(app, db).copy(createdAt = 12345)
    private suspend fun preview(vararg rows: String): BankPreview {
        val file = File(app.cacheDir, "statement.csv")
        file.writeText("date,amount,note\n" + rows.joinToString("\n"))
        val table = store.readBankFile(Uri.fromFile(file)).getOrThrow()
        return store.previewBankImport(table, guessBankMapping(table), "微信").getOrThrow()
    }

    @Test fun selectionPreservesOldLedgerAcrossReopenAndBackupRoundTrip() = runBlocking {
        val old = snapshot()
        db.close(); open()
        val p = preview("2025-01-01,-1.25,咖啡", "2025-01-01,-1.25,已删", "2025-01-01,-1.25,新",
            "2025-01-01,-1.25, 新 ", "2025-01-01,1.25,咖啡", "2025-01-01,-1.26,咖啡", "2025-01-02,-1.25,咖啡", "bad,-1.25,咖啡")
        assertEquals(listOf(true,true,false,true,false,false,false,false), p.rows.map { it.possibleDuplicate })
        assertNotNull(p.rows.last().problem)
        assertEquals(old, snapshot())
        assertEquals(0, store.appendBankImport(p, emptySet()).getOrThrow())
        assertTrue(store.appendBankImport(p, setOf(4,9)).isFailure)
        assertEquals(old, snapshot())
        assertEquals(4, store.appendBankImport(p, setOf(2,4,5,6)).getOrThrow())
        assertTrue(store.appendBankImport(p, setOf(2,4,5,6)).isFailure)
        db.close(); open()
        val after = snapshot()
        val inserted = after.records.drop(old.records.size)
        assertEquals(old, after.copy(records = after.records.take(old.records.size)))
        assertEquals(listOf("咖啡", "新", " 新 ", "咖啡"), inserted.map { it.note })
        assertTrue(inserted.all { it.id > 13 && it.createdAt > 0 && it.relatedRecordId == 0L })
        assertEquals(TransactionType.INCOME, inserted.last().type)
        assertEquals(after, BackupManager.decode(BackupManager.encode(after)))
    }

    @Test fun parallelConfirmationsOnlyCommitOnce() = runBlocking {
        val p = preview("2025-01-01,-2,new")
        val before = snapshot()
        val results = List(2) { async { store.appendBankImport(p, setOf(2)) } }.awaitAll()
        assertEquals(1, results.count { it.getOrNull() == 1 })
        val after = snapshot()
        assertEquals(before, after.copy(records = after.records.dropLast(1)))
    }

    @Test fun rejectsRelevantDeleteEditAndInsertButNotUnrelatedChanges() = runBlocking {
        val dao = db.dao()
        suspend fun review() = preview("2025-01-01,-1.25,已删", "2025-01-01,-2,new")
        suspend fun rejected(p: BankPreview) {
            val before = snapshot()
            assertTrue(store.appendBankImport(p, setOf(3)).isFailure)
            assertEquals(before, snapshot())
        }
        var p = review(); dao.deleteById(13); rejected(p)
        p = review(); dao.insert(original.copy(id = 13, note = "已删")); rejected(p)
        p = review(); dao.updateRecordEntity(original.copy(id = 13, note = "unrelated")); rejected(p)
        p = review(); dao.insert(original.copy(id = 14, note = "new", amountCents = 200, paymentMethod = "支付宝"))
        assertEquals(1, store.appendBankImport(p, setOf(3)).getOrThrow())
    }

    @Test fun secondInsertFailureRollsBackFirstInsert() = runBlocking {
        val before = snapshot()
        val p = preview("2025-01-01,-2,ok", "2025-01-02,-3,fail")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_test BEFORE INSERT ON expenses WHEN NEW.note='fail' BEGIN SELECT RAISE(ABORT,'injected failure'); END")
        assertTrue(store.appendBankImport(p, setOf(2,3)).isFailure)
        assertEquals(before, snapshot())
    }
}
