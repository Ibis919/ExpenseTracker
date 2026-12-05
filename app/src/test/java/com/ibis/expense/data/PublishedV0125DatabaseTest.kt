package com.ibis.expense.data

import android.app.Application
import android.content.Context
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class PublishedV0125DatabaseTest {
    // v0.12.5:apk/latest.apk (SHA-256 6a71811169af5519b12b5fb1101fa51124305c388c3deaac6a382dc72a389c15).
    // These six CREATE strings and Room's id=42 INSERT are literals in its classes2.dex.
    // user_version comes from @Database(version = 9) in ExpenseDb.kt at that tag.
    // Freeze the released schema here: do not regenerate it from the current Room model.
    private fun createPublishedDatabase(context: Context) {
        context.openOrCreateDatabase("expenses.db", Context.MODE_PRIVATE, null).use { old ->
            old.execSQL("CREATE TABLE IF NOT EXISTS `expenses` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `amountCents` INTEGER NOT NULL, `epochDay` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `category` TEXT NOT NULL, `note` TEXT NOT NULL, `excluded` INTEGER NOT NULL, `deletedAt` INTEGER NOT NULL, `recurringId` INTEGER NOT NULL, `paymentMethod` TEXT NOT NULL, `type` TEXT NOT NULL, `transferTo` TEXT NOT NULL, `relatedRecordId` INTEGER NOT NULL)")
            old.execSQL("CREATE TABLE IF NOT EXISTS `recurring_expenses` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `amountCents` INTEGER NOT NULL, `dayOfMonth` INTEGER NOT NULL, `category` TEXT NOT NULL, `note` TEXT NOT NULL, `paymentMethod` TEXT NOT NULL, `lastGeneratedMonth` TEXT NOT NULL, `type` TEXT NOT NULL)")
            old.execSQL("CREATE TABLE IF NOT EXISTS `categories` (`name` TEXT NOT NULL, `emoji` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL, PRIMARY KEY(`name`))")
            old.execSQL("CREATE TABLE IF NOT EXISTS `templates` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `amountCents` INTEGER NOT NULL, `category` TEXT NOT NULL, `note` TEXT NOT NULL, `paymentMethod` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL)")
            old.execSQL("CREATE TABLE IF NOT EXISTS `account_balances` (`method` TEXT NOT NULL, `baseCents` INTEGER NOT NULL, PRIMARY KEY(`method`))")
            old.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
            old.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '58c11a77983c8c7e276132a73ee7ca89')")
            old.version = 9

            old.execSQL("INSERT INTO categories VALUES ('测试', 'A', 6)")
            old.execSQL("INSERT INTO account_balances VALUES ('微信', 8765)")
            old.execSQL("INSERT INTO templates VALUES (21, 450, '测试', '模板', '微信', 3)")
            old.execSQL("INSERT INTO recurring_expenses VALUES (31, 450, 4, '测试', '周期', '微信', '2024-10', 'expense')")
            old.execSQL("INSERT INTO expenses VALUES (41, 450, 20000, 1728000000000, '测试', '周期', 0, 0, 31, '微信', 'expense', '', 0)")
            old.execSQL("INSERT INTO expenses VALUES (42, 120, 20001, 1728086400000, '测试', '部分退款', 0, 0, 0, '微信', 'refund', '', 41)")
        }
    }

    @Test
    fun productionBuildReadsPublishedDatabaseAndPersistsAnotherRecord() = runBlocking {
        val app: Application = RuntimeEnvironment.getApplication()
        check(!app.getDatabasePath("expenses.db").exists())
        createPublishedDatabase(app)
        val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
        check(prefs.edit().putLong("budget_cents", 12345L).commit())

        val parent = ExpenseRecord(41, 450, 20000, 1728000000000L, "测试", "周期", recurringId = 31, paymentMethod = "微信")
        val refund = ExpenseRecord(42, 120, 20001, 1728086400000L, "测试", "部分退款", paymentMethod = "微信", type = "refund", relatedRecordId = parent.id)
        val additional = ExpenseRecord(amountCents = 99, epochDay = 20002, createdAt = 1728172800000L, category = "测试", note = "新记录")
        val db = ExpenseDatabase.build(app)
        val savedId = try {
            val old = BackupManager.capture(app, db)
            assertEquals(listOf(parent, refund), old.records)
            assertEquals(listOf(RecurringExpense(parent.recurringId, 450, 4, "测试", "周期", "微信", "2024-10", "expense")), old.recurring)
            assertEquals(listOf(Category("测试", "A", 6)), old.categories)
            assertEquals(listOf(AccountBalance("微信", 8765)), old.balances)
            assertEquals(listOf(RecordTemplate(21, 450, "测试", "模板", "微信", 3)), old.templates)
            assertEquals(12345L, old.budgetCents)
            db.dao().insert(additional)
        } finally {
            db.close()
        }
        assertTrue(savedId > refund.id)
        val reopened = ExpenseDatabase.build(app)
        try {
            assertEquals(listOf(parent, refund, additional.copy(id = savedId)), reopened.dao().getAllStoredOnce())
        } finally {
            reopened.close()
        }
    }
}
