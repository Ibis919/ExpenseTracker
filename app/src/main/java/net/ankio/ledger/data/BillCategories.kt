package net.ankio.ledger.data

import net.ankio.ledger.core.Direction

internal object BillCategories {
    private const val OTHER_EXPENSE = "其他"
    private const val OTHER_INCOME = "其他收入"

    fun builtIn(direction: Direction): List<Pair<String, String>> = when (direction) {
        Direction.EXPENSE -> expense
        Direction.INCOME -> income
    }

    private val expense = listOf(
        "餐饮" to "utensils", "交通" to "bus", "购物" to "bag-shopping", "娱乐" to "gamepad",
        "居住" to "house", "医疗" to "plus", "教育" to "graduation-cap", "服饰" to "shirt",
        "日用" to "basket-shopping", "通讯" to "phone", "人情" to "gift", OTHER_EXPENSE to "ellipsis",
    )
    private val income = listOf(
        "工资" to "briefcase", "奖金" to "trophy", "礼物" to "gift", "退款" to "rotate-left",
        "理财收益" to "chart-line", "报销入账" to "file-invoice", "兼职外快" to "laptop", OTHER_INCOME to "ellipsis",
    )
    private val expenseAliases = mapOf(
        "交通出行" to "交通", "餐饮美食" to "餐饮", "日用购物" to "日用",
        "购物消费" to "购物", "医疗健康" to "医疗",
    )

    fun forRecognition(suggestion: String, direction: Direction?, custom: List<CustomCategory>): String {
        if (direction == null) return OTHER_EXPENSE // Undirected drafts open as expenses in the editor.
        val fallback = if (direction == Direction.INCOME) OTHER_INCOME else OTHER_EXPENSE
        val name = suggestion.trim()
        val builtIn = builtIn(direction)
        if (builtIn.any { it.first == name } || custom.any { it.direction == direction && it.name == name }) return name
        return expenseAliases[name]?.takeIf { alias -> builtIn.any { it.first == alias } } ?: fallback
    }
}
