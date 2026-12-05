package net.ankio.ledger.data

import android.database.sqlite.SQLiteDatabase
import net.ankio.ledger.core.*
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** One source ledger per destination. Old exports have no ledger UUID; overlapping files
 * (notably CSV vs JSON) cannot be merged unambiguously. Keep the exact confirmed source. */
object LegacyLedgerImport {
    class Document internal constructor(internal val source: ByteArray, internal val data: LegacyData)
    data class Preview(val summary: String, val canImport: Boolean, val count: Int)

    fun read(input: InputStream): Document = LegacyFormat.read(input).let { (source,data) -> Document(source,data) }

    fun preview(store: LedgerStore, doc: Document): Preview = synchronized(store) { plan(store, doc).preview }

    fun apply(store: LedgerStore, doc: Document): Int = synchronized(store) {
        val db = store.writableDatabase
        db.beginTransaction()
        try {
            val plan = plan(store, doc)
            require(plan.problem == null) { plan.preview.summary }
            if (!plan.already) {
                store.mergeRestored(plan.bills, plan.accounts, plan.categories.toList(), plan.transfers)
                saveSource(db, doc.source, doc.data)
            }
            db.setTransactionSuccessful()
            plan.preview.count
        } finally { db.endTransaction() }
    }

    /** Export verbatim, including BOM, CSV quoting, legacy IDs, budget and schedules. */
    fun exportOriginal(store: LedgerStore, output: OutputStream): Boolean = synchronized(store) {
        val bytes = original(store.readableDatabase) ?: return@synchronized false
        output.write(bytes); true
    }

    internal fun original(db: SQLiteDatabase): ByteArray? {
        if (!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='legacy_ledger_source'", null).use { it.moveToFirst() }) return null
        // Individual rows must fit an Android CursorWindow.
        return db.rawQuery("SELECT payload FROM legacy_ledger_source ORDER BY part", null).use { c ->
            java.io.ByteArrayOutputStream().apply { while (c.moveToNext()) write(c.getBlob(0)) }.toByteArray()
        }
    }

    data class ArchivePage(val text: String, val hasNext: Boolean, val total: Int)
    private const val scope = "原生统计仅含已转原生的记录。迁入的账户金额含未删除旧交易的净影响，回收站不入账。"
    private const val maxNativeTime = 4_102_444_800_000L
    private val maxNativeBalance = BigInteger.valueOf(Money.MAX_CENTS)

    private class Balances(data: LegacyData) {
        private val net = data.bases.mapValues { 0L }.toMutableMap()
        val native = mutableMapOf<String, Long>()
        val archive = mutableListOf<String>()

        init {
            fun adjust(method: String, amount: Long) {
                if (method.isNotEmpty()) net[method] = (net[method] ?: 0L) + amount
            }
            for (row in data.rows) {
                if (row.deleted) continue
                adjust(row.method, effect(row))
                if (row.type == "transfer") adjust(row.to, row.amount)
            }
            for ((method, delta) in net) {
                val base = data.bases[method]
                if (base == null && data.format == "JSON") {
                    archive += "$method 未设置起始余额；旧交易净额 $delta 分"
                    continue
                }
                val final = BigInteger.valueOf(base ?: 0L) + BigInteger.valueOf(delta)
                if (final.abs() <= maxNativeBalance) native[method] = final.toLong()
                else archive += "$method 金额 $final 分超出原生账户范围，仅存档"
            }
        }
    }

    private fun effect(row: LegacyRow) = if (row.type == "income" || row.type == "refund") row.amount else -row.amount

    private fun nativeTime(row: LegacyRow, zone: ZoneId): Long? {
        if (row.day.year !in 1969..2100 || row.created > maxNativeTime) return null
        val noon = row.day.atTime(12, 0).atZone(zone)
        val time = noon.toInstant().toEpochMilli().coerceIn(1L, maxNativeTime)
        return time.takeIf { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() == row.day }
    }

    // Keep individual index rows small enough for CursorWindow and the archive dialog.
    private fun displayText(text: String): String {
        val limit = 4096
        if (text.length <= limit) return text
        val end = if (text[limit - 1].isHighSurrogate()) limit - 1 else limit
        return text.take(end) + "…（全文见导出的旧账原件）"
    }

    // seq -1: extension; seq 0: overview; positive keys: snapshot details in source order.
    private fun index(db: SQLiteDatabase, data: LegacyData) {
        db.execSQL("CREATE TABLE legacy_archive(seq INTEGER PRIMARY KEY, detail TEXT NOT NULL)")
        db.compileStatement("INSERT INTO legacy_archive VALUES(?,?)").use { insert ->
            fun add(seq: Long, text: String) { insert.bindLong(1,seq); insert.bindString(2,text); insert.executeInsert() }
            val balanceNotes = Balances(data).archive
            add(-1,data.format.lowercase())
            add(0,(listOf(data.description, scope) + balanceNotes).joinToString("\n"))
            val nativeIds = db.rawQuery("SELECT uid FROM records UNION ALL SELECT uid FROM account_transfers", null).use { c ->
                buildSet { while (c.moveToNext()) add(c.getString(0)) }
            }
            data.rows.forEachIndexed { i,r ->
                val status = when {
                    r.deleted -> "回收站·仅存档"
                    uid("${data.format}:${r.id}") in nativeIds -> "导入时已转原生"
                    else -> "仅旧账只读"
                }
                val type = when(r.type) { "expense" -> "支出"; "income" -> "收入"; "transfer" -> "互转"; else -> "退款" }
                val account = r.method.ifEmpty { "未指定" } + if(r.to.isEmpty()) "" else " → ${r.to}"
                add(i+1L,"[$status] ID ${r.id}｜${r.day}｜${if(r.excluded) "代付" else ""}$type ${java.math.BigDecimal.valueOf(r.amount,2).toPlainString()} 元｜${displayText(r.category)}｜账户：$account" +
                    (if(r.parent!=0L) "｜原支出 ID ${r.parent}" else "") + "｜预算豁免：${if(r.excluded) "是" else "否"}｜备注：${displayText(r.note)}")
            }
        }
    }

    // Older installs may already have the exact source but no page index. Backfill once.
    private fun indexed(db: SQLiteDatabase): Boolean {
        fun exists() = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='legacy_archive'",null).use { it.moveToFirst() }
        if (exists()) return true
        db.beginTransaction()
        try {
            if (!exists()) {
                val bytes = original(db) ?: return false
                index(db,LegacyFormat.read(bytes.inputStream()).second)
            }
            db.setTransactionSuccessful(); return true
        } finally { db.endTransaction() }
    }

    fun originalExtension(store: LedgerStore): String? = synchronized(store) {
        val db = store.writableDatabase
        if (!indexed(db)) null else db.rawQuery("SELECT detail FROM legacy_archive WHERE seq=-1",null).use { it.moveToFirst(); it.getString(0) }
    }

    /** Zero-based source offset; at most 100 transactions, overview extra on first page. */
    fun archive(store: LedgerStore, offset: Int, limit: Int): ArchivePage = synchronized(store) {
        val db = store.writableDatabase
        if (!indexed(db)) return@synchronized ArchivePage("尚未导入旧账本",false,0)
        val total = db.rawQuery("SELECT MAX(seq) FROM legacy_archive",null).use { it.moveToFirst(); it.getInt(0) }
        val start = offset.coerceIn(0,total); val end = minOf(total,start + limit.coerceIn(1,100))
        val text = db.rawQuery("SELECT detail FROM legacy_archive WHERE seq BETWEEN ? AND ? ORDER BY seq",
            arrayOf((if(offset<=0) 0 else start+1).toString(),end.toString())).use { c ->
            buildString { while(c.moveToNext()) { if(isNotEmpty()) append('\n'); append(c.getString(0)) } }
        }
        ArchivePage(text,end<total,total)
    }

    internal fun saveSource(db: SQLiteDatabase, bytes: ByteArray, data: LegacyData? = null) {
        check(db.inTransaction())
        original(db)?.let { require(it.contentEquals(bytes)) { "已有另一份旧账本，无法安全合并" }; return }
        db.execSQL("CREATE TABLE legacy_ledger_source(part INTEGER PRIMARY KEY,payload BLOB NOT NULL)")
        var start = 0
        while (start < bytes.size) {
            val end = minOf(start + 256 * 1024, bytes.size)
            db.execSQL("INSERT INTO legacy_ledger_source(part,payload) VALUES(?,?)", arrayOf(start, bytes.copyOfRange(start,end)))
            start = end
        }
        index(db,data ?: LegacyFormat.read(bytes.inputStream()).second)
    }

    private class Plan(val data: LegacyData, val balances: Balances) {
        val bills = mutableListOf<LedgerRecord>()
        val transfers = mutableListOf<AccountTransfer>()
        val accounts = mutableListOf<LedgerAccount>()
        val categories = mutableSetOf<CustomCategory>()
        var already = false
        var problem: String? = null
        val preview: Preview get() {
            val n = if (already || problem != null) 0 else bills.size + transfers.size
            val total = data.rows.size
            val status = when { problem != null -> "整份不导入：$problem"; already -> "同一原件已导入，不再添加。"; else -> "待转原生 $n 条，仅归档 ${total-n} 条（含回收站）。" }
            val details = balances.archive.joinToString("。", postfix = if (balances.archive.isEmpty()) "" else "。")
            return Preview("${data.description}；交易共 $total 条。$status$scope$details 完整原件可原样导出。", problem == null && !already, n)
        }
    }

    private fun uid(key: String) = UUID.nameUUIDFromBytes("ExpenseTracker-v0.13.0:$key".toByteArray()).toString()
    private fun plan(store: LedgerStore, doc: Document): Plan {
        val data = doc.data
        val p = Plan(data, Balances(data))
        original(store.readableDatabase)?.let {
            if (it.contentEquals(doc.source)) p.already = true else p.problem = "已迁移另一份文件；旧导出没有账本标识，不能安全追加重叠记录"
            return p
        }
        val balances = p.balances.native
        val zone = ZoneId.systemDefault()
        for (r in data.rows) {
            if (data.requiresArchive(r) || (r.type == "transfer" && (r.method !in balances || r.to !in balances))) continue
            val time = nativeTime(r, zone) ?: continue
            val key = uid("${data.format}:${r.id}")
            if (r.type == "transfer") {
                p.transfers += AccountTransfer(key,uid(r.method),uid(r.to),r.amount,time,r.note)
            } else {
                val direction = if (r.type == "income") Direction.INCOME else Direction.EXPENSE
                val accountUid = r.method.takeIf(balances::containsKey)?.let(::uid)
                p.categories += CustomCategory(r.category,direction)
                p.bills += LedgerRecord(uid=key,capture=Capture(Source.MANUAL,"ExpenseTracker","",r.created.takeIf { it>0 } ?: time),
                    bill=ParsedBill(r.amount,direction,"旧账本",r.category,time,null,true,"",true),state=RecordState.POSTED,note=r.note,
                    accountUid=accountUid,accountEffect=if(accountUid==null) 0L else effect(r))
            }
        }
        val existing = store.accounts()
        for ((name,amount) in balances) {
            val kind = if (name == "微信") "wechat" else "alipay"
            if (existing.any { it.uid == uid(name) || LedgerAccount.nameKey(it.name) == LedgerAccount.nameKey(name) || it.kind == kind }) {
                p.problem = "$name 已有原生账户，不能覆盖或重复计算余额"; return p
            }
            p.accounts += LedgerAccount(uid=uid(name),name=name,kind=kind,amountCents=amount)
        }
        val db = store.readableDatabase
        fun exists(table:String, key:String) = db.rawQuery("SELECT 1 FROM $table WHERE uid=?",arrayOf(key)).use { it.moveToFirst() }
        if (p.bills.any { exists("records",it.uid) } || p.transfers.any { exists("account_transfers",it.uid) })
            p.problem = "已有相同旧记录标识但缺少完整来源，无法安全合并"
        return p
    }
}
