package com.ibis.expense.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BankMappingUiValidationTest {
    private val headers = listOf("日期", "金额", "金额", "摘要")

    @Test fun singleAmountNeedsDistinctInRangeColumnsAndNoteIsOptional() {
        val mapping = BankMapping(date = 0, amount = 1)
        assertTrue(mapping.validFor(headers))
        assertTrue(mapping.copy(note = 3).validFor(headers))
        assertFalse(mapping.copy(date = -1).validFor(headers))
        assertFalse(mapping.copy(amount = 0).validFor(headers))
        assertFalse(mapping.copy(note = 1).validFor(headers))
        assertFalse(mapping.copy(note = headers.size).validFor(headers))
    }

    @Test fun splitRequiresTwoDifferentColumnsEvenWhenHeadersHaveTheSameName() {
        val mapping = BankMapping(date = 0, amount = 1, split = true, outflow = 1, inflow = 2)
        assertTrue(mapping.validFor(headers))
        assertFalse(mapping.copy(outflow = -1).validFor(headers))
        assertFalse(mapping.copy(inflow = 1).validFor(headers))
        assertFalse(mapping.copy(note = 2).validFor(headers))
    }
}
