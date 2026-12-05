package net.ankio.ledger.ui

// LegacyFormat can wrap parser exceptions containing entire field values. Only echo literals
// from its vocabulary and bounded, generated positions; never render an arbitrary suffix.
private val legacyPosition = Regex("^(CSV 第 [0-9]{1,5} 行|第 [0-9]{1,5} 条交易|旧 JSON(?:：(records|balances|categories|templates|recurring) 第 [0-9]{1,5} 项)?)：")
private val csvWarning = Regex("(?:CSV )?第 [0-9]{1,5} 行(?:超过九列|引号无效|字段过长|引号未闭合)")
private val legacyReasons = setOf(
    "文件为空或超过 4 MiB", "文件须为 UTF-8", "文件含无效空字符", "没有有效的九列交易", "须为 ExpenseTracker 固定九列表头",
    "列数不符或超过 20000 条", "金额格式无效", "代付标记无效", "类型无效", "记录 ID 无效或重复", "金额或日期超出支持范围",
    "分类或备注超出原生范围", "支付账户无效", "类型或代付标记无效", "转入账户无效", "缺少原支出", "退款与原支出不一致",
    "累计退款超过原支出", "非退款不能关联原支出", "须为整数", "仅支持 version 1", "仅支持 schema 9", "备份日期无效",
    "预算无效", "超过 20000 项", "字段重复或过多", "文本字段无效", "ID 无效或重复", "金额无效", "缺少代付标记",
    "记录时间或周期关联无效", "账户无效或重复", "余额基数超出范围", "分类无效或重复", "含未知字段", "备份字段缺失或尾部损坏"
)

internal fun legacyReadWarning(message: String?): String {
    val sample = message.orEmpty().take(128)
    val prefix = legacyPosition.find(sample)?.value.orEmpty()
    val reason = sample.removePrefix(prefix)
    return when {
        message == sample && (reason in legacyReasons || csvWarning.matches(reason)) -> prefix + reason
        prefix.isNotEmpty() -> prefix + "字段无效，请检查旧账文件"
        else -> "无法读取旧版账本，请选择 v0.13.0 完整 JSON 或九列原生 CSV"
    }
}

/** Owned by one native preview on the main thread; closing it discards its write action. */
internal class LegacyConfirmation(canImport: Boolean, apply: () -> Unit) {
    private var pending: (() -> Unit)? = if (canImport) apply else null

    fun cancel() { pending = null }

    fun confirm() {
        val write = pending ?: return
        pending = null
        write()
    }
}
