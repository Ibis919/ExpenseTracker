package net.ankio.ledger.capture

import net.ankio.ledger.core.Source

/**
 * What to do with a recognition attempt that produced no bill.
 *
 * An automatic payment probe is silent by design; it must never leave a card
 * behind. An explicit shake without bill-like text is discarded, while a
 * bill-looking page stays visible so the user can retry it.
 */
internal object AttemptOutcome {
    private val billEvidence = Regex(
        "支付成功|付款成功|转账成功|交易成功|扣款成功|成功扣款|已支付|已付款|收款成功|收款到账|已收款|" +
            "支付失败|付款失败|交易失败|交易关闭|账单详情|交易详情|订单编号|订单单号|付款金额|支付金额|转账金额|实付款|交易金额|退款"
    )

    fun discardUnrecognizedShake(source: Source, automatic: Boolean, rawText: String): Boolean =
        source == Source.OCR && !automatic && !billEvidence.containsMatchIn(rawText)
}
