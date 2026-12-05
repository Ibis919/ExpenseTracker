package com.ibis.expense.ui

import com.ibis.expense.data.ExpenseRecord
import com.ibis.expense.data.TransactionType
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.time.DateTimeException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.abs

// Adapted from Actual Budget v25.6.0; attribution and local differences: docs/bank-csv.md.
internal data class BankTable(val headers: List<String>, val rows: List<List<String>>)
internal enum class BankDateOrder { YMD, DMY, MDY }
internal data class BankMapping(
    val date: Int = -1, val amount: Int = -1, val outflow: Int = -1, val inflow: Int = -1,
    val note: Int = -1, val split: Boolean = false, val order: BankDateOrder = BankDateOrder.YMD
)
internal data class BankRow(val number: Int, val record: ExpenseRecord?, val problem: String? = null)

internal fun readBankTable(input: InputStream): BankTable {
    val buffer = ByteArray(8192)
    val output = ByteArrayOutputStream()
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        require(output.size() + count <= 2 * 1024 * 1024) { "CSV 文件不能超过 2 MiB" }
        output.write(buffer, 0, count)
    }
    val bytes = output.toByteArray()
    // A new decoder reports malformed and unmappable input by default (no replacement characters).
    fun decode(charset: Charset) = charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    val text = try {
        decode(Charsets.UTF_8)
    } catch (e: CharacterCodingException) {
        require(!(bytes.size >= 3 && bytes[0] == 0xef.toByte() && bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte())) {
            "带 BOM 的 UTF-8 CSV 编码无效，请重新导出"
        }
        try { decode(Charset.forName("GB18030")) } catch (e: CharacterCodingException) {
            throw IllegalArgumentException("CSV 编码无效，请使用 UTF-8 或 GB18030", e)
        }
    }
    require('\u0000' !in text) { "CSV 包含空字符，请使用 UTF-8 或 GB18030 文本" }
    val rows = parseRecordCsv(text, maxRows = 5001, maxColumns = 64, maxFieldLength = 8192)
    val headers = rows.firstOrNull()?.map { it.trim() }
    require(headers != null && headers.any { it.isNotEmpty() }) { "CSV 缺少表头" }
    // Older app exports also store expenses as POSITIVE amounts. Never interpret those as bank income.
    val nativeColumns = RECORD_CSV_HEADER.split(',')
    val legacyLedger = headers.size in 3..6 && headers == nativeColumns.take(headers.size)
    require(!legacyLedger && !headers.containsAll(nativeColumns)) {
        "这是本 App 的交易 CSV，请使用原始 CSV 导入以保留收支方向和退款关联"
    }
    require(rows.size > 1) { "CSV 只有表头，没有可预览的流水" }
    return BankTable(headers, rows.drop(1))
}

internal fun guessBankMapping(table: BankTable): BankMapping {
    val names = table.headers.map { it.trim().lowercase() }
    fun unique(vararg aliases: String) = names.indices.singleOrNull { names[it] in aliases } ?: -1
    val outflow = unique("debit", "debit amount", "outflow", "withdrawal", "支出", "支出金额", "借方", "借方金额")
    val inflow = unique("credit", "credit amount", "inflow", "deposit", "收入", "收入金额", "贷方", "贷方金额")
    return BankMapping(
        date = unique("date", "transaction date", "posting date", "日期", "交易日期", "交易时间", "记账日期"),
        amount = unique("amount", "transaction amount", "net amount", "金额", "交易金额", "净额"),
        outflow = outflow, inflow = inflow, split = outflow >= 0 && inflow >= 0,
        note = unique("note", "notes", "memo", "description", "摘要", "备注", "说明", "交易摘要")
    )
}

private val monthNames = "january february march april may june july august september october november december".split(' ')
private val monthNumbers = monthNames.flatMapIndexed { index, name ->
    listOf(name to (index + 1), name.take(3) to (index + 1))
}.toMap()
private val monthWord = Regex("""\b[a-zA-Z]+\b""")
private val dateParts = Regex("""(\d{1,4})[\s./,\-]+(\d{1,2})[\s./,\-]+(\d{1,4})""")
private val compactDate = Regex("""\d{6}|\d{8}""")

private fun bankDate(raw: String, order: BankDateOrder): LocalDate? {
    val text = raw.trim()
    if (text.length !in 1..64) return null
    try {
        if ('T' in text) return LocalDate.from(DateTimeFormatter.ISO_DATE_TIME.parse(text)).takeIf { it.year in 1..9999 }
        val parts = if (compactDate.matches(text)) {
            val first = if (order == BankDateOrder.YMD && text.length == 8) 4 else 2
            listOf(text.take(first), text.substring(first, first + 2), text.substring(first + 2))
        } else {
            val numeric = monthWord.replace(text) { monthNumbers[it.value.lowercase()]?.toString() ?: it.value }
            dateParts.matchEntire(numeric)?.groupValues?.drop(1) ?: return null
        }
        val (year, month, day) = when (order) {
            BankDateOrder.YMD -> parts
            BankDateOrder.DMY -> listOf(parts[2], parts[1], parts[0])
            BankDateOrder.MDY -> listOf(parts[2], parts[0], parts[1])
        }
        if (month.length > 2 || day.length > 2 || year.length !in listOf(2, 4)) return null
        val y = year.toInt() + if (year.length == 2) 2000 else 0
        return if (y == 0) null else LocalDate.of(y, month.toInt(), day.toInt())
    } catch (_: DateTimeException) { return null }
}

private val bankAmount = Regex("""[+-]?(?:\d{1,7}|\d{1,3}(?:,\d{3}){1,2})(?:\.\d{1,2})?""")
private fun cents(value: String): Long {
    val s = value.trim()
    if (s.isEmpty()) return 0
    require(bankAmount.matches(s)) { "金额格式无效或超限，最多保留两位小数" }
    val absolute = parseAmountToCents(s.trimStart('+', '-').replace(",", ""), allowZero = true)
        ?: throw IllegalArgumentException("金额超过 9,999,999.99")
    return if (s.startsWith('-')) -absolute else absolute
}

internal fun mapBankRows(table: BankTable, mapping: BankMapping, paymentMethod: String): List<BankRow> {
    val columns = buildList {
        add(mapping.date)
        if (mapping.split) { add(mapping.outflow); add(mapping.inflow) } else add(mapping.amount)
        if (mapping.note != -1) add(mapping.note)
    }
    val mappingProblem = when {
        paymentMethod !in PaymentMethod.ALL_WITH_LEGACY -> "不支持的支付账户"
        columns.any { it !in table.headers.indices } -> "列未映射或超出表头范围"
        columns.distinct().size != columns.size -> "多个字段不能映射到同一列"
        else -> null
    }
    return table.rows.mapIndexed { i, fields ->
        val number = i + 2
        if (mappingProblem != null) return@mapIndexed BankRow(number, null, mappingProblem)
        try {
            require(fields.size == table.headers.size) { "列数与表头不符" }
            val date = bankDate(fields[mapping.date], mapping.order) ?: throw IllegalArgumentException("日期无效，请检查日期顺序")
            val net = if (mapping.split) {
                val out = cents(fields[mapping.outflow]); val incoming = cents(fields[mapping.inflow])
                require(out == 0L || incoming == 0L) { "借贷两列均非零，无法确定收支" }
                if (out != 0L) -abs(out) else abs(incoming)
            } else cents(fields[mapping.amount])
            require(net != 0L) { "金额为空或为零" }
            BankRow(number, ExpenseRecord(
                id = 0, createdAt = 0, amountCents = abs(net), epochDay = date.toEpochDay(),
                category = if (net < 0) "其他" else "收入", note = fields.getOrNull(mapping.note).orEmpty(),
                paymentMethod = paymentMethod, type = if (net < 0) TransactionType.EXPENSE else TransactionType.INCOME
            ))
        } catch (e: IllegalArgumentException) { BankRow(number, null, e.message) }
    }
}
