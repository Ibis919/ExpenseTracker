package net.ankio.ledger.data

import org.junit.Assert.*
import org.junit.Test

class LegacyFormatTest {
    private val header="日期,金额,分类,备注,代付,支付方式,类型,转入账户,原记录序号"
    private val expense="2025-01-31,1.23,餐饮,\"逗号,\"\"引号\"\"\r\n第二行\",否,微信,支出,,"
    private fun csv(vararg rows:String)=LegacyFormat.read(("\uFEFF"+header+"\r\n"+rows.joinToString("\r\n")).byteInputStream()).second
    @Test fun equalTransactionsRemainSeparateAndTextIsExact() {
        val data=csv(expense,expense)
        assertEquals(listOf(1L,2L),data.rows.map { it.id });assertEquals(123L,data.rows.first().amount)
        assertEquals("逗号,\"引号\"\r\n第二行",data.rows.first().note)
    }
    @Test fun crossMonthRefundMustReferenceSameExpenseWithinLimit() {
        val refund="2025-02-01,1.23,餐饮,,否,微信,退款,,1"
        assertEquals(1L,csv(expense,refund).rows.last().parent)
        for(bad in listOf(refund.replace("1.23","1.24"),refund.replace("微信","支付宝"),refund.dropLast(1)+"3")) {
            assertTrue(runCatching { csv(expense,bad) }.exceptionOrNull()?.message.orEmpty().contains("第 2 条"))
        }
    }
    @Test fun rejectsInvalidHeaderAmountsQuotesEncodingAndLimit() {
        for(bytes in listOf("日期,金额\n$expense".toByteArray(),"$header\n${expense.replace("1.23","1.234")}".toByteArray(),
            "$header\n\"unterminated".toByteArray(),byteArrayOf(-1),ByteArray(LegacyFormat.MAX_BYTES+1)))
            assertTrue(runCatching { LegacyFormat.read(bytes.inputStream()) }.isFailure)
    }
}
