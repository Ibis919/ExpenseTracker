package net.ankio.ledger.ui

import org.junit.Assert.*
import org.junit.Test

class LegacyConfirmationTest {
    @Test fun knownReadWarningsKeepTheirLocationAndReason() {
        for (warning in listOf("文件须为 UTF-8", "CSV 第 2 行：记账日期无效", "旧 JSON：records 第 12 项：缺少代付标记", "第 2 条交易：分类不能为空", "第 3 条交易：退款与原支出不一致")) {
            assertEquals(warning, legacyReadWarning(warning))
        }
    }

    @Test fun unknownFieldsAndParserMessagesNeverEchoFileContents() {
        val secret = "<b>私人账单</b>".repeat(50)
        assertEquals("CSV 第 2 行：字段无效，请检查旧账文件", legacyReadWarning("CSV 第 2 行：金额格式无效$secret"))
        assertEquals("旧 JSON：字段无效，请检查旧账文件", legacyReadWarning("旧 JSON：未知备份字段 $secret"))
        assertEquals(legacyReadWarning(null), legacyReadWarning(secret))
    }

    @Test fun previewDoesNotWriteAndDoubleConfirmWritesOnce() {
        val rows = mutableListOf<String>()
        val preview = LegacyConfirmation(true) { rows.add("合成账单 · 1.23") }
        assertTrue(rows.isEmpty())
        repeat(2) { preview.confirm() }
        assertEquals(listOf("合成账单 · 1.23"), rows)
    }

    @Test fun cancelledAndUnsupportedPreviewsNeverWrite() {
        val cancelled = LegacyConfirmation(true) { fail("cancelled") }
        cancelled.cancel()
        cancelled.confirm()
        LegacyConfirmation(false) { fail("unsupported") }.confirm()
    }

    @Test fun failurePropagatesWithoutRetryOnSecondClick() {
        var attempts = 0
        val preview = LegacyConfirmation(true) { attempts++; error("合成失败") }
        assertThrows(IllegalStateException::class.java) { preview.confirm() }
        preview.confirm()
        assertEquals(1, attempts)
    }
}
