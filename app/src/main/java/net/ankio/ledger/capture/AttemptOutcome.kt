package net.ankio.ledger.capture

/**
 * What to do with a recognition attempt that produced no bill.
 *
 * An automatic payment probe is silent by design; it must never leave a card
 * behind. An explicit shake that read no text at all carries nothing the user
 * could review, so the attempt is discarded too. Only a shake that did read
 * text but still found no single bill stays visible, because the user may want
 * to retry on a different page.
 */
internal object AttemptOutcome {
    fun discardEmptyAttempt(automatic: Boolean, rawText: String): Boolean =
        !automatic && rawText.isBlank()
}
