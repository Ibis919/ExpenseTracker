package com.ibis.expense.ui

import android.content.ContentResolver
import android.net.Uri
import androidx.room.withTransaction
import com.ibis.expense.data.ExpenseDatabase
import com.ibis.expense.data.ExpenseRecord
import com.ibis.expense.data.validateTransactions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class BankReviewRow(
    val number: Int, val record: ExpenseRecord?, val problem: String?, val possibleDuplicate: Boolean
)

internal data class BankFingerprint(val day: Long, val type: String, val cents: Long, val account: String, val note: String)
private fun ExpenseRecord.fingerprint() = BankFingerprint(epochDay, type, amountCents, paymentMethod, note.trim())

internal class BankPreview(val rows: List<BankReviewRow>, internal val counts: Map<BankFingerprint, Int>)

internal class BankImportStore(private val db: ExpenseDatabase, private val resolver: ContentResolver) {
    private suspend fun <T> onIO(action: suspend () -> T): Result<T> = withContext(Dispatchers.IO) {
        try { Result.success(action()) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }

    suspend fun readBankFile(uri: Uri) = onIO {
        resolver.openInputStream(uri)?.use(::readBankTable) ?: error("无法读取文件")
    }

    // Include trash: restoring a trashed transaction must not silently create a duplicate.
    private suspend fun counts(keys: Set<BankFingerprint>): Map<BankFingerprint, Int> =
        db.dao().getAllStoredOnce().asSequence().map { it.fingerprint() }
            .filter { it in keys }.groupingBy { it }.eachCount()

    suspend fun previewBankImport(table: BankTable, mapping: BankMapping, paymentMethod: String) = onIO {
        val mapped = mapBankRows(table, mapping, paymentMethod)
        val counts = counts(mapped.mapNotNull { it.record?.fingerprint() }.toHashSet())
        val seen = HashSet(counts.keys)
        BankPreview(mapped.map { row ->
            val duplicate = row.record?.let { !seen.add(it.fingerprint()) } ?: false
            BankReviewRow(row.number, row.record, row.problem, duplicate)
        }, counts)
    }

    suspend fun appendBankImport(preview: BankPreview, selected: Set<Int>) = onIO {
        val now = System.currentTimeMillis()
        val records = preview.rows.filter { it.number in selected }.mapNotNull { it.record?.copy(id = 0, createdAt = now) }
        require(records.size == selected.size) { "所选行无效，请重新预览" }
        if (records.isEmpty()) return@onIO 0
        val keys = preview.rows.mapNotNull { it.record?.fingerprint() }.toHashSet()
        db.withTransaction {
            check(counts(keys) == preview.counts) { "相关流水已改变，请重新预览" }
            validateTransactions(records)
            db.dao().insertAll(records).size
        }
    }
}
