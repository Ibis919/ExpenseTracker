package com.ibis.expense.ui

import com.ibis.expense.data.ExpenseRecord
import com.ibis.expense.data.TransactionType
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Test

class MonthlyCashFlowTest {
    private val end = YearMonth.of(2025, 1)
    private fun record(day: String, cents: Long, type: String) = ExpenseRecord(
        amountCents = cents, epochDay = LocalDate.parse(day).toEpochDay(), createdAt = 0,
        category = "其他", note = "", type = type
    )

    private fun report(vararg records: ExpenseRecord) = monthlyCashFlow(end, records.groupBy {
        YearMonth.from(LocalDate.ofEpochDay(it.epochDay))
    })

    @Test fun ledgerActivityIsNotBudgetSpending() {
        val advance = record("2024-12-31", 900, TransactionType.EXPENSE).copy(id = 1, excluded = true)
        val refund = record("2025-01-01", 250, TransactionType.REFUND).copy(excluded = true, relatedRecordId = 1)
        val months = report(advance, refund, record("2025-01-31", 700, TransactionType.INCOME),
            record("2025-01-31", 100, TransactionType.EXPENSE),
            record("2025-01-31", 200, TransactionType.TRANSFER).copy(paymentMethod = "微信", transferTo = "支付宝"),
            record("2025-01-31", 500, TransactionType.INCOME).copy(deletedAt = 1))
        val jan = months.first()
        assertEquals(MonthlyCashFlow(end, 700, 100, 250), jan)
        assertEquals(950L, jan.inflowCents)
        assertEquals(-150L, jan.netExpenseCents)
        assertEquals(850L, jan.netInflowCents)
        assertEquals(-900L, months[1].netInflowCents)
    }

    @Test fun sixCalendarMonthsIncludeEmptyBucketsAndExcludeNeighbors() {
        val months = report(record("2024-08-01", 100, TransactionType.INCOME),
            record("2024-07-31", 200, TransactionType.INCOME), record("2025-02-01", 300, TransactionType.INCOME))
        assertEquals((0L..5L).map(end::minusMonths), months.map { it.month })
        assertEquals(listOf(0L, 0L, 0L, 0L, 0L, 100L), months.map { it.inflowCents })
    }
}
