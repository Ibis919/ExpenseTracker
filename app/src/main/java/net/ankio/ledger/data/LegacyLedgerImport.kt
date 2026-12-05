package net.ankio.ledger.data

import android.database.sqlite.SQLiteDatabase
import net.ankio.ledger.core.*
import java.io.InputStream
import java.io.OutputStream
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
    private const val scope = "花有谱原生统计不含只读支出、代付和关联退款；账户余额含未删除旧交易的净影响。回收站不入账。"

    // seq -1: extension; seq 0: overview; positive keys: snapshot details in source order.
    private fun index(db: SQLiteDatabase, data: LegacyData) {
        db.execSQL("CREATE TABLE legacy_archive(seq INTEGER PRIMARY KEY, detail TEXT NOT NULL)")
        db.compileStatement("INSERT INTO legacy_archive VALUES(?,?)").use { insert ->
            fun add(seq: Long, text: String) { insert.bindLong(1,seq); insert.bindString(2,text); insert.executeInsert() }
            add(-1,data.format.lowercase()); add(0,"${data.description}\n$scope")
            data.rows.forEachIndexed { i,r ->
                val status = when { r.deleted -> "回收站·仅存档"; data.archiveOnly(r) -> "仅旧账只读"; else -> "导入时已转原生" }
                val type = when(r.type) { "expense" -> "支出"; "income" -> "收入"; "transfer" -> "互转"; else -> "退款" }
                val account = r.method.ifEmpty { "未指定" } + if(r.to.isEmpty()) "" else " → ${r.to}"
                add(i+1L,"[$status] ID ${r.id}｜${r.day}｜${if(r.excluded) "代付" else ""}$type ${java.math.BigDecimal.valueOf(r.amount,2).toPlainString()} 元｜${r.category}｜账户：$account" +
                    (if(r.parent!=0L) "｜原支出 ID ${r.parent}" else "") + "｜预算豁免：${if(r.excluded) "是" else "否"}｜备注：${r.note}")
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

    private class Plan(val data: LegacyData) {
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
            return Preview("${data.description}；交易共 $total 条。$status$scope 完整原件可原样导出。", problem == null && !already, n)
        }
    }

    private fun uid(key: String) = UUID.nameUUIDFromBytes("ExpenseTracker-v0.13.0:$key".toByteArray()).toString()
    private fun plan(store: LedgerStore, doc: Document): Plan {
        val data = doc.data
        val p = Plan(data)
        original(store.readableDatabase)?.let {
            if (it.contentEquals(doc.source)) p.already = true else p.problem = "已迁移另一份文件；旧导出没有账本标识，不能安全追加重叠记录"
            return p
        }
        val balances = data.bases.toMutableMap()
        val zone = ZoneId.systemDefault()
        for ((i,r) in data.rows.withIndex()) {
            if (r.deleted) continue
            val effect = if (r.type == "income" || r.type == "refund") r.amount else -r.amount
            fun adjust(method: String, delta: Long) { if (method.isNotEmpty()) balances[method] = Math.addExact(balances[method] ?: 0L, delta) }
            adjust(r.method,effect)
            if (data.archiveOnly(r)) continue
            val at = r.day.atTime(12,0).atZone(zone)
            if (at.toLocalDate() != r.day) { p.problem = "第 ${i+1} 条日期在本机时区不存在"; return p }
            val time = at.toInstant().toEpochMilli()
            val key = uid("${data.format}:${r.id}")
            if (r.type == "transfer") {
                adjust(r.to,r.amount)
                p.transfers += AccountTransfer(key,uid(r.method),uid(r.to),r.amount,time,r.note)
            } else {
                val direction = if (r.type == "income") Direction.INCOME else Direction.EXPENSE
                p.categories += CustomCategory(r.category,direction)
                p.bills += LedgerRecord(uid=key,capture=Capture(Source.MANUAL,"ExpenseTracker","",r.created.takeIf { it>0 } ?: time),
                    bill=ParsedBill(r.amount,direction,"旧账本",r.category,time,null,true,"",true),state=RecordState.POSTED,note=r.note,
                    accountUid=r.method.takeIf { it.isNotEmpty() }?.let(::uid),accountEffect=if(r.method.isEmpty()) 0L else effect)
            }
        }
        val existing = store.accounts()
        for ((name,amount) in balances) {
            val kind = if (name == "微信") "wechat" else "alipay"
            if (existing.any { it.uid == uid(name) || LedgerAccount.nameKey(it.name) == LedgerAccount.nameKey(name) || it.kind == kind }) {
                p.problem = "$name 已有原生账户，不能覆盖或重复计算余额"; return p
            }
            if (amount !in -Money.MAX_CENTS..Money.MAX_CENTS) { p.problem = "$name 最终余额超出范围"; return p }
            p.accounts += LedgerAccount(uid=uid(name),name=name,kind=kind,amountCents=amount)
        }
        val db = store.readableDatabase
        fun exists(table:String, key:String) = db.rawQuery("SELECT 1 FROM $table WHERE uid=?",arrayOf(key)).use { it.moveToFirst() }
        if (p.bills.any { exists("records",it.uid) } || p.transfers.any { exists("account_transfers",it.uid) })
            p.problem = "已有相同旧记录标识但缺少完整来源，无法安全合并"
        return p
    }
}
