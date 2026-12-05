package com.ibis.expense.ui

import com.ibis.expense.data.TransactionType
import java.nio.charset.Charset
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class BankCsvTest {
    private fun table(csv: String) = readBankTable(csv.byteInputStream())
    private fun invalid(row: BankRow) {
        assertNull(row.record)
        assertFalse(row.problem.isNullOrBlank())
    }

    // Literal cases from Actual Budget utils.test.ts, grouped by the three local orders.
    @Test fun upstreamDateExamples() {
        val cases = mapOf(
            BankDateOrder.YMD to listOf("2020 Dec 24", "2020 Dec. 24", "20 December 24", "20201224", "201224", " 2020 / 12 / 24", "20 12-24 "),
            BankDateOrder.DMY to listOf("24 Dec. 2020", "24 December 20", "24122020", "241220", "24-12 2020"),
            BankDateOrder.MDY to listOf("Dec 24, 2020", "December 24, 20", "12242020", "122420", " 12/24/2020", "12 24-20 ")
        )
        for ((order, dates) in cases) for (date in dates) {
            val t = BankTable(listOf("date", "amount"), listOf(listOf(date, "1")))
            assertEquals(date, LocalDate.of(2020, 12, 24).toEpochDay(), mapBankRows(t, guessBankMapping(t).copy(order = order), "").single().record?.epochDay)
        }
    }

    @Test fun isoKeepsWrittenDateAndInvalidDatesNeverRollOver() {
        val dates = listOf("2023-01-19T02:36:52", "2023-01-19T00:00:00+14:00", "2023-02-29", "04 31 2020", "Decimal 24 2020", "24 aDec 2020", "2023-01-19T24:99:99", "2024-02-31T00:00:00Z")
        val t = BankTable(listOf("date", "amount"), dates.map { listOf(it, "1") })
        for (order in BankDateOrder.values()) {
            val rows = mapBankRows(t, guessBankMapping(t).copy(order = order), "")
            rows.take(2).forEach { assertEquals(LocalDate.of(2023, 1, 19).toEpochDay(), it.record!!.epochDay) }
            rows.drop(2).forEach(::invalid)
        }
    }

    @Test fun quotedNotesNumberingAndSignedCents() {
        val t = table("\uFEFF摘要,交易金额,交易日期\r\n\"早,餐\"\"AA\"\"\r\n咖啡\",\"-1,231.01\",2024-02-29\r\n薪资,+0.29,2024-03-01")
        val rows = mapBankRows(t, guessBankMapping(t), "微信")
        assertEquals(listOf(2, 3), rows.map { it.number })
        val expense = rows.first().record!!
        assertEquals(listOf(123101L, 29L), rows.map { it.record!!.amountCents })
        assertEquals("早,餐\"AA\"\r\n咖啡", expense.note)
        assertEquals(listOf(TransactionType.EXPENSE, TransactionType.INCOME), rows.map { it.record!!.type })
        assertEquals(listOf("其他", "收入"), rows.map { it.record!!.category })
        assertTrue(rows.all { it.problem == null && it.record!!.let { r -> r.id == 0L && r.createdAt == 0L && r.paymentMethod == "微信" } })
    }

    @Test fun splitChecksBothCellsBeforeChoosingDirection() {
        val t = table("date,debit,credit\n" + listOf("0,-3.12", "1,0", ",-2", "-1,", "3,2", "2,bad", "bad,2", "0,", ",").joinToString("\n") { "2024-01-01,$it" })
        val rows = mapBankRows(t, guessBankMapping(t), "支付宝")
        assertEquals(listOf(312L, 100L, 200L, 100L), rows.take(4).map { it.record!!.amountCents })
        assertEquals(listOf("income", "expense", "income", "expense"), rows.take(4).map { it.record!!.type })
        rows.drop(4).forEach(::invalid)
    }

    @Test fun rejectsBadPrecisionGroupingZeroAndExcess() {
        val amounts = listOf("9,999,999.99", "10,000,000", "-10000000.00", "1.001", "0", "", "1,23", "NaN", "1e2", "--1")
        val t = BankTable(listOf("date", "amount"), amounts.map { listOf("2024-01-01", it) })
        val rows = mapBankRows(t, guessBankMapping(t), "")
        assertEquals(999999999L, rows.first().record!!.amountCents)
        rows.drop(1).forEach(::invalid)
    }

    @Test fun mappingIsExplicitUniqueAndBounded() {
        val t = table("amount,x,Amount\n1,2024-01-01,-2\n1,2024-01-01")
        assertEquals(-1, guessBankMapping(t).amount)
        val m = BankMapping(date = 1, amount = 2)
        val rows = mapBankRows(t, m, "")
        assertEquals(200L, rows.first().record!!.amountCents)
        assertEquals("", rows.first().record!!.paymentMethod)
        invalid(rows.last())
        for (bad in listOf(guessBankMapping(t), m.copy(date = 2), m.copy(note = 3), m.copy(date = -1), m.copy(amount = -1), m.copy(note = -2), m.copy(split = true, inflow = 0))) {
            mapBankRows(t, bad, "").forEach(::invalid)
        }
        mapBankRows(t, m, "银行").forEach(::invalid)
    }

    @Test fun strictEncodingAndNativeHeaderGuard() {
        val csv = "日期,金额,摘要\n2024-01-01,1,𠀀"
        assertEquals(table(csv), readBankTable(csv.toByteArray(Charset.forName("GB18030")).inputStream()))
        for (bytes in listOf(byteArrayOf(0x81.toByte()), byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte(), 0x81.toByte()))) {
            val e = assertThrows(IllegalArgumentException::class.java) { readBankTable(bytes.inputStream()) }
            assertTrue(e.message!!.contains("编码"))
        }
        for (size in listOf(3, 4, 5, 6, 9)) {
            val header = RECORD_CSV_HEADER.split(',').take(size).joinToString(",")
            assertTrue(assertThrows(IllegalArgumentException::class.java) { table(header) }.message!!.contains("原始"))
        }
        assertTrue(assertThrows(IllegalArgumentException::class.java) { table("date,amount") }.message!!.contains("只有表头"))
        assertThrows(IllegalArgumentException::class.java) { table("date,amount\n\"2024-02-01,123") }
    }

    @Test fun boundsDuringParsing() {
        val maxRows = "date,amount\n" + "2024-01-01,1\n".repeat(5000)
        assertEquals(5000, table(maxRows).rows.size)
        for (bad in listOf(maxRows + "x,1", "date\n" + ",".repeat(200000), "date\n" + "x".repeat(8193))) {
            assertThrows(IllegalArgumentException::class.java) { table(bad) }
        }
        val e = assertThrows(IllegalArgumentException::class.java) { readBankTable(ByteArray(2 * 1024 * 1024 + 1).inputStream()) }
        assertTrue(e.message!!.contains("2 MiB"))
    }
}
