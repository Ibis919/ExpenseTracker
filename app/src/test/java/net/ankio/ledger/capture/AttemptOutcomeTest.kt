package net.ankio.ledger.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttemptOutcomeTest {
    @Test fun shakeOnAPageWithoutTextLeavesNoCardBehind() {
        assertTrue(AttemptOutcome.discardEmptyAttempt(automatic = false, rawText = ""))
        assertTrue(AttemptOutcome.discardEmptyAttempt(automatic = false, rawText = "   \n  "))
    }

    @Test fun shakeThatReadTextStillStaysForReview() {
        assertFalse(AttemptOutcome.discardEmptyAttempt(automatic = false, rawText = "非账单"))
        assertFalse(AttemptOutcome.discardEmptyAttempt(automatic = false, rawText = "交易关闭"))
    }

    @Test fun automaticProbesAreNeverDiscardedAsShakes() {
        assertFalse(AttemptOutcome.discardEmptyAttempt(automatic = true, rawText = ""))
    }
}
