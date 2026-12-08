package net.ankio.ledger.capture

import net.ankio.ledger.core.Source
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttemptOutcomeTest {
    @Test fun shakeWithoutBillLikeTextLeavesNoCardBehind() {
        assertTrue(AttemptOutcome.discardUnrecognizedShake(Source.OCR, automatic = false, rawText = ""))
        assertTrue(AttemptOutcome.discardUnrecognizedShake(Source.OCR, automatic = false, rawText = "   \n  "))
        assertTrue(AttemptOutcome.discardUnrecognizedShake(Source.OCR, automatic = false, rawText = "聊天消息和联系人列表"))
    }

    @Test fun billLookingShakeStaysForReview() {
        assertFalse(AttemptOutcome.discardUnrecognizedShake(Source.OCR, automatic = false, rawText = "微信支付成功 金额 28.50元"))
        assertFalse(AttemptOutcome.discardUnrecognizedShake(Source.OCR, automatic = false, rawText = "交易关闭"))
    }

    @Test fun automaticAndImageAttemptsKeepTheirExistingHandling() {
        assertFalse(AttemptOutcome.discardUnrecognizedShake(Source.OCR, automatic = true, rawText = ""))
        assertFalse(AttemptOutcome.discardUnrecognizedShake(Source.OCR, automatic = true, rawText = "任意页面"))
        assertFalse(AttemptOutcome.discardUnrecognizedShake(Source.IMAGE, automatic = false, rawText = "聊天消息"))
    }
}
