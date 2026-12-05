package com.ibis.expense.ui

import com.ibis.expense.data.ExpenseRecord
import com.ibis.expense.data.TransactionType
import java.time.YearMonth

data class MonthlyCashFlow(
    val month: YearMonth,
    val incomeCents: Long,
    val expenseCents: Long,
    val refundCents: Long
) {
    val inflowCents get() = incomeCents + refundCents
    val netExpenseCents get() = expenseCents - refundCents
    val netInflowCents get() = inflowCents - expenseCents
}

/**
 * Period buckets and transfer exclusion adapted from Actual Budget v25.6.0:
 * https://github.com/actualbudget/actual/blob/09b12b82189886467bcab8bcbc1b760b2f400975/packages/desktop-client/src/components/reports/spreadsheets/cash-flow-spreadsheet.tsx
 * Local scope: all ledger activity, including advances and unassigned accounts; no starting balance.
 */
internal fun monthlyCashFlow(end: YearMonth, byMonth: Map<YearMonth, List<ExpenseRecord>>) =
    (0L..5L).map { offset ->
        val month = end.minusMonths(offset)
        var income = 0L
        var expense = 0L
        var refund = 0L
        for (record in byMonth[month].orEmpty()) {
            if (record.deletedAt != 0L) continue
            when (record.type) {
                TransactionType.INCOME -> income += record.amountCents
                TransactionType.EXPENSE -> expense += record.amountCents
                TransactionType.REFUND -> refund += record.amountCents
                TransactionType.TRANSFER -> continue
            }
        }
        MonthlyCashFlow(month, income, expense, refund)
    }
