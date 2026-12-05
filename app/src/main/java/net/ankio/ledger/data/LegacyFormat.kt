package net.ankio.ledger.data

import android.util.JsonReader
import android.util.JsonToken
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.time.LocalDate
import java.time.YearMonth

internal data class LegacyRow(val id:Long,val amount:Long,val day:LocalDate,val category:String,val note:String,
    val method:String,val type:String,val to:String,val parent:Long,val excluded:Boolean,val deleted:Boolean=false,val created:Long=0)
internal data class LegacyData(val format:String,val rows:List<LegacyRow>,val bases:Map<String,Long>,val metadata:String) {
    private val refundedParents = rows.filter { !it.deleted && it.type == "refund" }.mapTo(HashSet()) { it.parent }
    fun requiresArchive(row: LegacyRow) = row.deleted || row.excluded || row.type == "refund" || row.id in refundedParents ||
        row.category.length > 40 || row.category != row.category.trim() || row.category.startsWith('\uFEFF') || row.note.length > 500 ||
        row.note.startsWith('\uFEFF')
    val description get() = "$format；支出 ${rows.count { it.type=="expense" }}、收入 ${rows.count { it.type=="income" }}、转账 ${rows.count { it.type=="transfer" }}、退款 ${rows.count { it.type=="refund" }}；代付 ${rows.count { it.excluded }}；回收站 ${rows.count { it.deleted }}（仅保留原文，不入账）；$metadata"
}
internal object LegacyFormat {
    const val MAX_BYTES = 4*1024*1024
    private const val MAX_ITEMS = 20000
    private const val MAX_AMOUNT = 999999999L
    private val methods = setOf("微信","支付宝")
    private val types = mapOf("支出" to "expense","收入" to "income","转账" to "transfer","退款" to "refund")
    private val header = "日期,金额,分类,备注,代付,支付方式,类型,转入账户,原记录序号".split(',')
    private val decimal = Regex("[0-9]{1,8}(?:\\.[0-9]{1,2})?")

    fun read(input:InputStream):Pair<ByteArray,LegacyData> {
        val sink=ByteArrayOutputStream();val buf=ByteArray(8192)
        while(true) {
            val n=input.read(buf);if(n<0)break
            require(n>0 && sink.size()+n<=MAX_BYTES) { "文件为空或超过 4 MiB" };sink.write(buf,0,n)
        }
        val bytes=sink.toByteArray()
        val text=try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF") }
            catch(e:java.nio.charset.CharacterCodingException) { throw IllegalArgumentException("文件须为 UTF-8",e) }
        require('\u0000' !in text) { "文件含无效空字符" }
        val data=if(text.trimStart().startsWith('{')) json(text) else csv(text)
        val parents=data.rows.associateBy { it.id };val refunded=mutableMapOf<Long,Long>()
        val ids=mutableSetOf<Long>()
        data.rows.forEachIndexed { i,r -> checked("第 ${i+1} 条交易") {
            require(r.id>0 && ids.add(r.id)) { "记录 ID 无效或重复" }
            require(r.amount in 1..MAX_AMOUNT) { "金额无效" }
            require(r.category.isNotBlank()) { "分类不能为空" }
            require(r.method.isEmpty() || r.method in methods) { "支付账户无效" }
            require(r.type in types.values && (!r.excluded || r.type in setOf("expense","refund"))) { "类型或代付标记无效" }
            require(if(r.type=="transfer") r.method in methods && r.to in methods && r.to!=r.method else r.to.isEmpty()) { "转入账户无效" }
            if(r.type=="refund") {
                val parent=requireNotNull(parents[r.parent]) { "缺少原支出" }
                require(parent.type=="expense" && r.day>=parent.day && (r.deleted || !parent.deleted) && r.category==parent.category && r.method==parent.method && r.excluded==parent.excluded) { "退款与原支出不一致" }
                if(!r.deleted) { val sum=(refunded[r.parent]?:0)+r.amount;require(sum<=parent.amount) { "累计退款超过原支出" };refunded[r.parent]=sum }
            } else require(r.parent==0L) { "非退款不能关联原支出" }
        } }
        return bytes to data
    }
    private inline fun <T> checked(label:String,f:()->T):T = try { f() } catch(e:Exception) { throw IllegalArgumentException("$label：${e.message ?: "字段无效"}",e) }

    private fun csv(text:String):LegacyData {
        val rows=mutableListOf<LegacyRow>();val fields=mutableListOf<String>();val cell=StringBuilder()
        var i=0;var line=1;var quoted=false;var closed=false
        fun cellEnd() { require(fields.size<9) { "第 $line 行超过九列" };fields+=cell.toString();cell.clear();closed=false }
        fun rowEnd() = checked("CSV 第 $line 行") {
            cellEnd();if(line==1) require(fields==header) { "须为 ExpenseTracker 固定九列表头" }
            else {
                require(fields.size==9 && rows.size<MAX_ITEMS) { "列数不符或超过 $MAX_ITEMS 条" }
                require(decimal.matches(fields[1])) { "金额格式无效" };require(fields[4] in setOf("是","否")) { "代付标记无效" }
                val day=try { LocalDate.parse(fields[0]) } catch(e: java.time.DateTimeException) { throw IllegalArgumentException("记账日期无效",e) }
                rows+=LegacyRow(line-1L,fields[1].toBigDecimal().movePointRight(2).longValueExact(),day,fields[2],fields[3],fields[5],
                    requireNotNull(types[fields[6]]) { "类型无效" },fields[7],if(fields[8].isEmpty()) 0 else fields[8].toLong(),fields[4]=="是")
            };fields.clear();line++
        }
        while(i<text.length) {
            val c=text[i++]
            when {
                quoted && c=='"' -> if(i<text.length && text[i]=='"') { cell.append('"');i++ } else { quoted=false;closed=true }
                quoted -> cell.append(c)
                c==',' -> cellEnd()
                c=='\r' || c=='\n' -> { if(c=='\r' && i<text.length && text[i]=='\n') i++;rowEnd() }
                c=='"' && cell.isEmpty() && !closed -> quoted=true
                else -> { require(c!='"' && !closed) { "CSV 第 $line 行引号无效" };cell.append(c) }
            }
        }
        require(!quoted) { "CSV 第 $line 行引号未闭合" };if(cell.isNotEmpty() || closed || fields.isNotEmpty()) rowEnd()
        require(rows.isNotEmpty()) { "没有有效的九列交易" }
        return LegacyData("CSV",rows,emptyMap(),"CSV 不含余额基数；新账户显示文件内交易净额（以零为计算起点）；不含预算、模板或周期设置")
    }

    // Strict, shallow schema: no recursive JSON tree allocation, duplicate keys or numeric coercion.
    private fun json(text:String):LegacyData = checked("旧 JSON") {
        val rows=mutableListOf<LegacyRow>();val bases=mutableMapOf<String,Long>();val counts=mutableMapOf<String,Int>()
        var budget=0L;var items=0
        JsonReader(text.reader()).use { reader ->
            fun integer():Long { require(reader.peek()==JsonToken.NUMBER) { "须为整数" };return reader.nextString().toLong() }
            val root=mutableSetOf<String>();reader.beginObject()
            while(reader.hasNext()) {
                val k=reader.nextName();require(root.add(k)) { "$k 重复" }
                when(k) {
                    "version" -> require(integer()==1L) { "仅支持 version 1" }
                    "schemaVersion" -> require(integer()==9L) { "仅支持 schema 9" }
                    "createdAt" -> require(integer()>=0) { "备份日期无效" }
                    "budgetCents" -> { budget=integer();require(budget in 0..MAX_AMOUNT) { "预算无效" } }
                    "records","balances","categories","templates","recurring" -> {
                        var n=0;val keys=mutableSetOf<Any>();reader.beginArray()
                        while(reader.hasNext()) checked("$k 第 ${++n} 项") {
                            require(++items<=MAX_ITEMS) { "超过 $MAX_ITEMS 项" }
                            val f=mutableMapOf<String,Any>();reader.beginObject()
                            while(reader.hasNext()) {
                                val key=reader.nextName();require(key !in f && f.size<16) { "字段重复或过多" }
                                f[key]=when(reader.peek()) {
                                    JsonToken.STRING -> reader.nextString().also { require('\u0000' !in it) { "文本字段无效" } }
                                    JsonToken.NUMBER -> integer();JsonToken.BOOLEAN -> reader.nextBoolean()
                                    else -> throw IllegalArgumentException("字段 $key 类型不符")
                                }
                            };reader.endObject()
                            fun s(key:String)=f.remove(key) as? String ?: throw IllegalArgumentException("缺少文本 $key")
                            fun l(key:String)=f.remove(key) as? Long ?: throw IllegalArgumentException("缺少整数 $key")
                            fun method()=s("paymentMethod").also { require(it.isEmpty() || it in methods) { "支付账户无效" } }
                            fun id()=l("id").also { require(it>0 && keys.add(it)) { "ID 无效或重复" } }
                            fun amount()=l("amountCents").also { require(it in 1..MAX_AMOUNT) { "金额无效" } }
                            when(k) {
                                "records" -> {
                                    val excluded=f.remove("excluded") as? Boolean ?: throw IllegalArgumentException("缺少代付标记")
                                    val deleted=l("deletedAt");val created=l("createdAt");require(deleted>=0 && created>=0 && l("recurringId")>=0) { "记录时间或周期关联无效" }
                                    val epochDay=l("epochDay");require(epochDay in LocalDate.MIN.toEpochDay()..LocalDate.MAX.toEpochDay()) { "记账日期无效" }
                                    rows+=LegacyRow(id(),amount(),LocalDate.ofEpochDay(epochDay),s("category"),s("note"),method(),s("type"),s("transferTo"),l("relatedRecordId"),excluded,deleted>0,created)
                                }
                                "balances" -> { val m=s("method");require(m in methods && keys.add(m)) { "账户无效或重复" };bases[m]=l("baseCents") }
                                "categories" -> { val name=s("name");require(name.isNotBlank() && keys.add(name) && s("emoji").isNotBlank()) { "分类无效或重复" };Math.toIntExact(l("sortOrder")) }
                                else -> { id();amount();require(s("category").isNotBlank());method();s("note")
                                    if(k=="templates") Math.toIntExact(l("sortOrder")) else {
                                        require(l("dayOfMonth") in 0..31 && s("type") in setOf("expense","income"));s("lastGeneratedMonth").takeIf { it.isNotEmpty() }?.let(YearMonth::parse)
                                    }
                                }
                            };require(f.isEmpty()) { "含未知字段" }
                        };reader.endArray();counts[k]=n
                    }
                    else -> throw IllegalArgumentException("未知备份字段 $k")
                }
            };reader.endObject();require(root.size==9 && reader.peek()==JsonToken.END_DOCUMENT) { "备份字段缺失或尾部损坏" }
        }
        LegacyData("JSON",rows,bases,"余额基数 ${bases.size} 个；只读保留：全局预算 $budget 分、分类图标/顺序 ${counts["categories"]} 项、模板 ${counts["templates"]} 项、周期 ${counts["recurring"]} 项（不自动执行）")
    }
}
