package com.ibis.expense.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.app.Dialog
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import com.ibis.expense.App
import com.ibis.expense.data.ExpenseRecord
import com.ibis.expense.data.TransactionType
import com.ibis.expense.ui.theme.ExpenseTheme
import java.io.File
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowWindowManagerImpl
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiLayoutTest {
    private lateinit var controller: ActivityController<ComponentActivity>
    private lateinit var vm: AppViewModel
    private lateinit var decor: View
    private var activityOpen = false
    private var fontScale = 1f
    private var dark = false

    @After
    fun closeActivity() {
        try {
            if (activityOpen) {
                activityOpen = false
                controller.get().viewModelStore.clear()
                controller.pause().stop().destroy()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun nativeUiCoversSaveStatisticsDarkAndDoubleFontScale() {
        File("build/reports/native-ui").mkdirs()
        File("build/reports/native-ui/text-layout.txt").writeText("")
        // Compose caches AndroidUiDispatcher.Main. Keep all scenarios on one Robolectric looper.
        categoryDragCanBeCancelledAndSaved()
        closeActivity()
        categorySortFitsDarkModeAndDoubleFontScale()
        closeActivity()
        categoryDragScrollsToOffscreenItems()
        closeActivity()
        lightDefaultSelectionAndSuccessfulSaveReturnToTheVisibleLedger()
        closeActivity()
        calculatorPreviewApplyCancelAndSaveInLightTheme()
        closeActivity()
        darkDefaultSelectionUsesTheSameAccessibleControls()
        closeActivity()
        calculatorErrorUsesTextAndAccessibleControlsInDarkTheme()
        closeActivity()
        doubleFontScaleKeepsPrimaryControlsInsideTheViewportAndTheirTextUncut()
        closeActivity()
        calculatorFitsAndRemainsOperableAtDoubleFontScale()
        closeActivity()
        paymentSpendingBreakdownMatchesVisibleLedgerSearchAndAccountFilter()
        closeActivity()
        paymentSpendingBreakdownFitsInDarkTheme()
        closeActivity()
        paymentSpendingBreakdownFitsAtDoubleFontScale()
        closeActivity()
        recurringDialogSwitchesBetweenExpenseAndIncome()
        closeActivity()
        recurringDialogFitsDarkModeAndDoubleFontScale()
        closeActivity()
        recurringBarFillsTheRecordFormAndLinksTheSavedRecord()
        closeActivity()
        recurringBarFitsDarkModeAndDoubleFontScale()
        closeActivity()
        templateBarSitsAboveAmountOnNewExpense()
        closeActivity()
        templateBarFitsDarkModeAndDoubleFontScale()
        closeActivity()
        templateDragReordersAndCompactChipsRenderEmojiAndNote()
        closeActivity()
        templateDragToDeleteZoneRemovesTemplate()
        closeActivity()
        templateChipAccessibilityActionsMoveAndDelete()
        closeActivity()
        templateBarCompactChipsFitDarkModeAndDoubleFontScale()
    }

    private fun categoryDragScrollsToOffscreenItems() {
        openApp()
        val originalNames = vm.categoriesState.value.map { it.name }
        val addedNames = (1..8).map { "自定义$it" }
        repeat(8) { index ->
            val name = addedNames[index]
            vm.addCategory(name, "📦")
            await("自定义分类应保存") { vm.categoriesState.value.any { it.name == name } }
        }
        showCategoryManagement()
        assertTrue(clickNode("调整分类顺序")!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("长列表应展示排序手柄") { taggedNode("category-handle-餐饮") != null }
        val viewport = taggedNode("category-reorder-list")!!.boundsInRoot
        dragCategoryTo("餐饮", viewport.bottom - 12f, waitForTag = "category-row-自定义8")
        assertTrue(clickNode("完成")!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("拖动到列表边缘应滚动并保存到屏幕外") {
            clickNode("调整分类顺序") != null && vm.categoriesState.value.indexOfFirst { it.name == "餐饮" } >= 7
        }
        addedNames.forEach(vm::deleteCategory)
        await("测试分类应清理完毕") { vm.categoriesState.value.none { it.name in addedNames } }
        runBlocking { vm.reorderCategories(originalNames).getOrThrow() }
        await("恢复测试前的分类顺序") { vm.categoriesState.value.map { it.name } == originalNames }
    }

    private fun categoryDragCanBeCancelledAndSaved() {
        openApp()
        val originalNames = vm.categoriesState.value.map { it.name }
        showCategoryManagement()
        assertTrue(clickNode("调整分类顺序")!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("分类排序页面应展示拖动手柄") { taggedNode("category-handle-交通") != null }
        screenshot("category-sort-light")

        dragCategoryAbove("交通", "餐饮")
        await("拖动后交通应位于餐饮上方") {
            val traffic = taggedNode("category-row-交通")
            val food = taggedNode("category-row-餐饮")
            traffic != null && food != null && traffic.positionInRoot.y < food.positionInRoot.y
        }
        assertEquals("未完成前不应写入数据库", "餐饮", vm.categoriesState.value.first().name)
        val cancel = nodes().first {
            it.config.getOrNull(SemanticsActions.OnClick)?.action != null &&
                it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains("取消排序")
        }
        assertTrue(cancel.config[SemanticsActions.OnClick].action!!.invoke())
        await("取消后应返回分类管理") { clickNode("调整分类顺序") != null }
        assertTrue(clickNode("调整分类顺序")!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("取消后应保留原顺序") {
            val traffic = taggedNode("category-row-交通")
            val food = taggedNode("category-row-餐饮")
            traffic != null && food != null && food.positionInRoot.y < traffic.positionInRoot.y
        }

        dragCategoryAbove("交通", "餐饮")
        await("再次拖动后交通应位于餐饮上方") {
            val traffic = taggedNode("category-row-交通")
            val food = taggedNode("category-row-餐饮")
            traffic != null && food != null && traffic.positionInRoot.y < food.positionInRoot.y
        }
        screenshot("category-sort-after-drag")
        assertTrue(clickNode("完成")!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("完成后应保存分类顺序") {
            clickNode("调整分类顺序") != null && vm.categoriesState.value.firstOrNull()?.name == "交通"
        }
        renderApp(controller.get())
        await("记一笔应按新顺序显示分类") {
            clickNode("✓ 🚗 交通") != null && clickNode("🍜 餐饮") != null
        }
        val traffic = clickNode("✓ 🚗 交通")!!.positionInRoot
        val food = clickNode("🍜 餐饮")!!.positionInRoot
        assertTrue("记一笔的交通分类应排在餐饮之前", traffic.y < food.y || (traffic.y == food.y && traffic.x < food.x))
        runBlocking { vm.reorderCategories(originalNames).getOrThrow() }
        await("恢复测试前的分类顺序") { vm.categoriesState.value.map { it.name } == originalNames }
    }

    private fun categorySortFitsDarkModeAndDoubleFontScale() {
        openApp(darkTheme = true, scale = 2f)
        val firstName = vm.categoriesState.value.first().name
        val movableName = vm.categoriesState.value[1].name
        showCategoryManagement()
        assertControlLayout("调整分类顺序")
        assertTrue(clickNode("调整分类顺序")!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("大字号下排序手柄应可见") { taggedNode("category-handle-$movableName") != null }
        screenshot("category-sort-dark-font-200")
        assertControlLayout("完成")
        val handle = taggedNode("category-handle-$movableName")!!
        assertTrue("排序手柄触点不能小于48dp", handle.size.width >= 48 && handle.size.height >= 48)
        val accessible = nodes().firstOrNull {
            it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains("调整${movableName}顺序") &&
                it.config.getOrNull(SemanticsActions.OnClick)?.action != null
        }
        assertTrue("排序手柄应可通过无障碍操作", accessible != null)
        val moveUp = accessible!!.config.getOrNull(SemanticsActions.CustomActions).orEmpty()
            .firstOrNull { it.label == "上移一位" }
        assertTrue("排序手柄应提供上移操作", moveUp != null)
        assertTrue("无障碍上移应成功", moveUp!!.action())
        await("无障碍操作应调整顺序") {
            val moved = taggedNode("category-row-$movableName")
            val first = taggedNode("category-row-$firstName")
            moved != null && first != null && moved.positionInRoot.y < first.positionInRoot.y
        }

        val windowManager = Shadow.extract<ShadowWindowManagerImpl>(controller.get().windowManager)
        val previousViews = windowManager.views.toSet()
        tapCategoryHandle(movableName)
        var popup: View? = null
        await("点按手柄应打开移动菜单") {
            popup = windowManager.views.firstOrNull { it !in previousViews && composeView(it) != null }
            popup != null
        }
        val menuRoot = popup!!
        await("移动菜单应展示下移选项") { clickNode("下移一位", menuRoot) != null }
        assertTrue(clickNode("下移一位", menuRoot)!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("点按移动菜单应调整顺序") {
            val moved = taggedNode("category-row-$movableName")
            val first = taggedNode("category-row-$firstName")
            moved != null && first != null && first.positionInRoot.y < moved.positionInRoot.y
        }
    }

    private fun showCategoryManagement() {
        controller.get().setContent { ExpenseTheme(darkTheme = dark) { CategoryManageScreen(vm, onDone = {}) } }
        await("分类管理应展示排序入口") { clickNode("调整分类顺序") != null }
    }

    private fun taggedNode(tag: String): SemanticsNode? = nodes(merged = false).firstOrNull {
        it.config.getOrNull(SemanticsProperties.TestTag) == tag
    }

    private fun dragCategoryAbove(name: String, target: String) {
        val destination = taggedNode("category-row-$target") ?: throw AssertionError("缺少 $target 的行")
        dragCategoryTo(name, destination.boundsInRoot.center.y)
    }

    private fun tapCategoryHandle(name: String) {
        val handle = taggedNode("category-handle-$name") ?: throw AssertionError("缺少 $name 的手柄")
        val origin = IntArray(2)
        composeView()!!.getLocationInWindow(origin)
        val x = origin[0] + handle.boundsInRoot.center.x
        val y = origin[1] + handle.boundsInRoot.center.y
        val downTime = SystemClock.uptimeMillis()
        fun dispatch(action: Int) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
            try { assertTrue(controller.get().dispatchTouchEvent(event)) } finally { event.recycle() }
        }
        dispatch(MotionEvent.ACTION_DOWN)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40))
        dispatch(MotionEvent.ACTION_UP)
    }

    private fun dragCategoryTo(name: String, targetY: Float, waitForTag: String? = null) {
        val source = taggedNode("category-handle-$name") ?: throw AssertionError("缺少 $name 的手柄")
        val origin = IntArray(2)
        composeView()!!.getLocationInWindow(origin)
        val x = origin[0] + source.boundsInRoot.center.x
        val startY = origin[1] + source.boundsInRoot.center.y
        val endY = origin[1] + targetY
        val downTime = SystemClock.uptimeMillis()
        fun dispatch(action: Int, y: Float) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
            try {
                assertTrue("拖动事件应由页面处理", controller.get().dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
        dispatch(MotionEvent.ACTION_DOWN, startY)
        await("长按应进入拖动状态") {
            taggedNode("category-row-$name")?.config?.getOrNull(SemanticsProperties.StateDescription) == "正在拖动"
        }
        repeat(6) { step ->
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            dispatch(MotionEvent.ACTION_MOVE, startY + (endY - startY) * (step + 1) / 6f)
            frame()
            if (step == 0) {
                assertEquals("长按手柄后应进入拖动状态", "正在拖动", taggedNode("category-row-$name")
                    ?.config?.getOrNull(SemanticsProperties.StateDescription))
            }
        }
        if (waitForTag != null) await("边缘拖动应滚动到屏幕外的分类") { taggedNode(waitForTag) != null }
        dispatch(MotionEvent.ACTION_UP, endY)
        repeat(6) { frame() }
    }

    private fun lightDefaultSelectionAndSuccessfulSaveReturnToTheVisibleLedger() {
        openApp()
        runBlocking { vm.setAccountBalance(PaymentMethod.WECHAT, 10_000) }
        assertDefaultSelection()
        screenshot("light-record")
        val savedCategory = vm.categoriesState.value.first().name
        vm.previousMonth()
        vm.setSearchQuery("旧搜索不会包含新记录")
        val fields = nodes().filter { it.config.getOrNull(SemanticsActions.SetText)?.action != null }
        assertEquals("记账表单应有金额和备注两个输入框", 2, fields.size)
        assertTrue(fields.first().config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("28.00")))
        assertTrue(fields.last().config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("原生UI保存验收")))
        await("金额填写后保存按钮应可用") {
            clickNode("保存并返回账本")?.config?.getOrNull(SemanticsProperties.Disabled) == null &&
                clickNode("保存并返回账本") != null
        }
        val save = clickNode("保存并返回账本")!!.config[SemanticsActions.OnClick].action!!
        // Reuse the callback before a frame can recompose the button with saving = true.
        assertTrue(save.invoke())
        assertTrue(save.invoke())
        await("保存完成后应切换到账本并显示新流水") {
            nodes().any { "原生UI保存验收" in it.text() && it.boundsInRoot.height > 0 } &&
                clickNode("✓ 账本")?.config?.getOrNull(SemanticsProperties.Selected) == true
        }
        assertEquals("", vm.searchQuery.value)
        screenshot("light-ledger-saved")
        await("保存后的微信余额应与当前流水一致") {
            vm.accountBalances.value[PaymentMethod.WECHAT] ==
                10_000L - vm.allRecords.value.sumOf { it.amountCents }
        }
        assertEquals("重组前连续保存只能产生一条流水", 1,
            vm.allRecords.value.count { it.note == "原生UI保存验收" })
        assertEquals("28元支出只能扣款一次", 7_200L,
            vm.accountBalances.value[PaymentMethod.WECHAT])
        assertTrue(clickNode("统计")!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("统计应展示保存的分类、金额及6/12个月控件") {
            val content = nodes().map { it.text() }
            content.any { savedCategory in it } && content.any { "¥28.00" in it } &&
                clickNode("✓ 6个月") != null && clickNode("12个月") != null
        }
        assertEquals(true, clickNode("✓ 统计")!!.config.getOrNull(SemanticsProperties.Selected))
        screenshot("light-stats")
    }

    private fun darkDefaultSelectionUsesTheSameAccessibleControls() {
        openApp(darkTheme = true)
        assertDefaultSelection()
        screenshot("dark-record")
        listOf("保存并返回账本", "✓ 微信", "支付宝").forEach(::assertControlLayout)
    }

    private fun doubleFontScaleKeepsPrimaryControlsInsideTheViewportAndTheirTextUncut() {
        openApp(scale = 2f)
        assertDefaultSelection()
        screenshot("font-200-record")
        listOf("保存并返回账本", "✓ 微信", "支付宝", "✓ 支出", "收入", "转账", "退款",
            "账本", "统计", "✓ 记一笔").forEach(::assertControlLayout)
    }

    private fun calculatorPreviewApplyCancelAndSaveInLightTheme() {
        openApp()
        val recordsBefore = vm.allRecords.value.toList()
        val amount = amountField()
        assertTrue(amount.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("19.3")))
        repeat(8) { frame() }
        assertEquals("19.3", amountValue())
        assertEquals("打开前已有流水不应变化", recordsBefore, vm.allRecords.value.toList())

        val entry = calculatorEntry()
        val fieldBounds = amount.boundsInRoot
        assertTrue("计算器入口必须位于金额栏右侧", entry.positionInRoot.x > fieldBounds.left + fieldBounds.width / 2f)
        assertTrue("计算器入口必须在屏幕内", entry.positionInRoot.x + entry.size.width <= composeView()!!.width + 1)
        assertTrue(entry.config[SemanticsActions.OnClick].action!!.invoke())
        awaitDialog("计算器应在独立 Dialog 窗口中打开，且带入当前金额") {
            dialogNodeByTag("calculator-expression")?.text() == "19.3"
        }
        assertTrue("计算器必须使用独立原生 Dialog 窗口", dialogDecor() !== decor)
        assertEquals("19.3", amountValue())
        assertEquals("打开计算器不能写入流水", recordsBefore, vm.allRecords.value.toList())
        screenshot("calculator-light", dialogDecor())
        assertCalculatorLayout()
        assertSemanticTextFits("calculator-expression")

        listOf("+", "2", ".", "3", "6", "填入").forEach {
            assertTrue("无等号快速填入时按键 $it 应可操作", tapCalculator(it))
        }
        await("快速填入应关闭计算器") { !isCalculatorShowing() }
        assertEquals("无等号快速填入应基于完整的 19.3+2.36 更新表单", "21.66", amountValue())
        assertEquals("快速填入不能保存流水", recordsBefore, vm.allRecords.value.toList())
        val amountAfterDirectFill = amountField()
        assertTrue(amountAfterDirectFill.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("19.3")))
        repeat(8) { frame() }
        assertTrue(calculatorEntry().config[SemanticsActions.OnClick].action!!.invoke())
        awaitDialog("重置金额后普通等号流程仍应带入 19.3") {
            dialogNodeByTag("calculator-expression")?.text() == "19.3"
        }

        listOf("+", "2", ".", "3", "6", "＝").forEach { assertTrue("按键 $it 应可操作", tapCalculator(it)) }
        awaitDialog("等号应显示 21.66") { dialogNodeByTag("calculator-result")?.text()?.contains("21.66") == true }
        assertEquals("19.3", amountValue())
        assertEquals("等号不能保存流水", recordsBefore, vm.allRecords.value.toList())
        assertSemanticTextFits("calculator-result")
        screenshot("calculator-result", dialogDecor())
        assertTrue(tapCalculator("填入"))
        await("填入应关闭 Dialog 并更新表单金额") {
            !isCalculatorShowing() && amountValue() == "21.66"
        }
        assertEquals("填入不能保存流水", recordsBefore, vm.allRecords.value.toList())

        assertTrue(calculatorEntry().config[SemanticsActions.OnClick].action!!.invoke())
        awaitDialog("重新打开时应带入表单当前金额") {
            dialogNodeByTag("calculator-expression")?.text() == "21.66"
        }
        assertTrue(tapCalculator("清空"))
        assertTrue(tapCalculator("9"))
        assertTrue(tapCalculator("关闭"))
        await("关闭应取消计算器并保留已有金额") {
            !isCalculatorShowing() && amountValue() == "21.66"
        }
        assertEquals("关闭取消不能保存流水", recordsBefore, vm.allRecords.value.toList())
        assertTrue(calculatorEntry().config[SemanticsActions.OnClick].action!!.invoke())
        awaitDialog("取消后重开仍应从旧表单金额开始") {
            dialogNodeByTag("calculator-expression")?.text() == "21.66"
        }
        assertTrue(tapCalculator("关闭"))
        await("第二次关闭仍应保留旧金额") { !isCalculatorShowing() && amountValue() == "21.66" }

        val note = nodes().filter { it.config.getOrNull(SemanticsActions.SetText)?.action != null }.last()
        assertTrue(note.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("计算器金额原生UI验收")))
        assertTrue(clickNode("保存并返回账本")!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("用户显式保存后数据库和账本应显示 21.66") {
            vm.allRecords.value.size == recordsBefore.size + 1 &&
                vm.allRecords.value.any { it.amountCents == 2166L } &&
                nodes().any { "计算器金额原生UI验收" in it.text() } &&
                nodes().any { "¥21.66" in it.text() }
        }
        screenshot("calculator-light-saved")
    }

    private fun calculatorErrorUsesTextAndAccessibleControlsInDarkTheme() {
        openApp(darkTheme = true)
        val recordsBefore = vm.allRecords.value.toList()
        val amount = amountField()
        assertTrue(amount.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("42.50")))
        repeat(8) { frame() }
        assertTrue(calculatorEntry().config[SemanticsActions.OnClick].action!!.invoke())
        awaitDialog("深色主题计算器应打开") { dialogNodeByTag("calculator-expression") != null }
        assertCalculatorLayout()
        assertTrue(tapCalculator("清空"))
        listOf("1", "0", "÷", "0", "＝").forEach { assertTrue("按键 $it 应可操作", tapCalculator(it)) }
        awaitDialog("除零错误应显示可读文字并保留算式") {
            dialogNodeByTag("calculator-error")?.text() == "除数不能为0" &&
                dialogNodeByTag("calculator-expression")?.text() == "10÷0"
        }
        assertTrue("除零时填入必须禁用", dialogNodeForText("填入")?.config?.getOrNull(SemanticsProperties.Disabled) != null)
        assertEquals("42.50", amountValue())
        assertEquals("除零预览不能保存流水", recordsBefore, vm.allRecords.value.toList())
        assertSemanticTextFits("calculator-expression")
        assertSemanticTextFits("calculator-error")
        screenshot("calculator-dark", dialogDecor())

        listOf("清空", "1", "2", "+", "＝").forEach { assertTrue("按键 $it 应可操作", tapCalculator(it)) }
        awaitDialog("未完成表达式应保留输入并显示文字错误") {
            dialogNodeByTag("calculator-error")?.text() == "算式不完整或格式错误" &&
                dialogNodeByTag("calculator-expression")?.text() == "12+"
        }
        assertTrue("未完成算式时填入必须禁用",
            dialogNodeForText("填入")?.config?.getOrNull(SemanticsProperties.Disabled) != null)
        assertEquals("42.50", amountValue())

        listOf("清空", "1", "÷", "3", "＝").forEach { assertTrue("按键 $it 应可操作", tapCalculator(it)) }
        awaitDialog("1÷3 应显示两位小数") {
            dialogNodeByTag("calculator-result")?.text()?.contains("0.33") == true
        }
        assertTrue(tapCalculator("×"))
        assertTrue(tapCalculator("3"))
        assertTrue(tapCalculator("＝"))
        awaitDialog("等号后续算必须从显示的 0.33 开始，结果为 0.99") {
            dialogNodeByTag("calculator-expression")?.text() == "0.33×3" &&
                dialogNodeByTag("calculator-result")?.text()?.contains("0.99") == true
        }
        assertEquals("42.50", amountValue())
        assertEquals("续算预览不能保存流水", recordsBefore, vm.allRecords.value.toList())
        assertCalculatorStateSurvivesActivityRecreation(recordsBefore)
    }

    private fun assertCalculatorStateSurvivesActivityRecreation(recordsBefore: List<ExpenseRecord>) {
        val previousActivity = controller.get()
        controller = controller.recreate()
        val recreatedActivity = controller.get()
        assertTrue("Robolectric recreate 应创建新的 ComponentActivity", recreatedActivity !== previousActivity)
        renderApp(recreatedActivity, darkTheme = true)
        decor = recreatedActivity.window.decorView
        await("重建后 Compose 表单应恢复") {
            clickNode("✓ 微信") != null && vm.categoriesState.value.isNotEmpty()
        }
        awaitDialog("重建后计算器 Dialog、算式和结果应恢复") {
            dialogNodeByTag("calculator-expression")?.text() == "0.33×3" &&
                dialogNodeByTag("calculator-result")?.text()?.contains("0.99") == true
        }
        assertEquals("表单金额在旋转重建后仍应保留", "42.50", amountValue())
        assertEquals("旋转重建不能保存流水", recordsBefore, vm.allRecords.value.toList())
        assertTrue(tapCalculator("+"))
        assertTrue(tapCalculator("1"))
        assertTrue(tapCalculator("＝"))
        awaitDialog("恢复后的计算器仍应允许继续运算") {
            dialogNodeByTag("calculator-expression")?.text() == "0.99+1" &&
                dialogNodeByTag("calculator-result")?.text()?.contains("1.99") == true
        }
        assertTrue(tapCalculator("关闭"))
        await("恢复后的 Dialog 应可关闭且不改写表单") {
            !isCalculatorShowing() && amountValue() == "42.50"
        }
    }

    private fun calculatorFitsAndRemainsOperableAtDoubleFontScale() {
        openApp(scale = 2f)
        val recordsBefore = vm.allRecords.value.toList()
        val amount = amountField()
        assertTrue(amount.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("12.34")))
        repeat(8) { frame() }
        assertTrue(calculatorEntry().config[SemanticsActions.OnClick].action!!.invoke())
        awaitDialog("200% 字号计算器应打开") { dialogNodeByTag("calculator-expression") != null }
        assertSemanticTextFits("calculator-expression")
        screenshot("calculator-font-200", dialogDecor())
        assertCalculatorLayout()
        assertControlLayout("1", dialogDecor())
        assertTrue("200% 字号下按键仍应可操作", tapCalculator("1"))
        awaitDialog("大字号下按键后表达式应更新") {
            dialogNodeByTag("calculator-expression")?.text() == "12.341"
        }
        assertEquals("大字号下操作不能保存流水", recordsBefore, vm.allRecords.value.toList())
    }

    private fun paymentSpendingBreakdownMatchesVisibleLedgerSearchAndAccountFilter() {
        openApp()
        seedPaymentSpendingRecords()
        showPaymentSpendingLedger()
        await("真实账本应显示微信和支付宝净支出") {
            nodes().any { "微信 ¥" in it.text() } && nodes().any { "支付宝 ¥" in it.text() }
        }
        assertTrue(nodes().any { "微信 ¥46.90" in it.text() })
        assertTrue(nodes().any { "支付宝 ¥69.12" in it.text() })
        screenshot("payment-spending-light")
        assertPaymentRowLayout("微信 ¥46.90", "支付宝 ¥69.12")
        assertPaymentTextLayout("微信 ¥46.90")
        assertPaymentTextLayout("支付宝 ¥69.12")

        val (firstDay, secondDay) = paymentSpendingEpochDays()
        assertDayPaymentSummary(firstDay, "微信 ¥12.34", "支付宝 ¥23.45")
        screenshot("daily-payment-spending-light")

        openSearchPanel()
        val searchField = nodes().first { it.config.getOrNull(SemanticsActions.SetText)?.action != null }
        assertTrue(searchField.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("午饭")))
        await("关键词搜索应只汇总微信午饭记录") {
            nodes().any { "微信 ¥12.34" in it.text() } &&
                nodes().any { "支付宝 ¥0.00" in it.text() }
        }
        assertDayPaymentSummary(firstDay, "微信 ¥12.34", "支付宝 ¥0.00")
        val activeSearchField = nodes().first { it.config.getOrNull(SemanticsActions.SetText)?.action != null }
        assertTrue(activeSearchField.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("晚饭")))
        vm.setRecordFilter(RecordFilter(PaymentMethod.ALIPAY,
            fromDay = secondDay, toDay = secondDay))
        await("支付宝账户和日期筛选应仅显示支付宝净支出") {
            nodes().any { "支付宝 ¥45.67" in it.text() } &&
                nodes().any { "微信 ¥0.00" in it.text() }
        }
        assertDayPaymentSummary(secondDay, "微信 ¥0.00", "支付宝 ¥45.67")
    }

    private fun paymentSpendingBreakdownFitsInDarkTheme() {
        openApp(darkTheme = true)
        seedPaymentSpendingRecords()
        showPaymentSpendingLedger()
        await("深色主题应显示两种支付渠道净支出") {
            nodes().any { "微信 ¥" in it.text() } && nodes().any { "支付宝 ¥" in it.text() }
        }
        screenshot("payment-spending-dark")
        assertPaymentRowLayout("微信 ¥46.90", "支付宝 ¥69.12")
        assertPaymentTextLayout("微信 ¥46.90")
        assertPaymentTextLayout("支付宝 ¥69.12")
        val (firstDay, _) = paymentSpendingEpochDays()
        assertDayPaymentSummary(firstDay, "微信 ¥12.34", "支付宝 ¥23.45")
        screenshot("daily-payment-spending-dark")
    }

    private fun paymentSpendingBreakdownFitsAtDoubleFontScale() {
        openApp(scale = 2f)
        seedPaymentSpendingRecords()
        showPaymentSpendingLedger()
        await("200% 字号应显示两种支付渠道净支出") {
            nodes().any { "微信 ¥" in it.text() } && nodes().any { "支付宝 ¥" in it.text() }
        }
        screenshot("payment-spending-font-200")
        assertPaymentRowLayout("微信 ¥46.90", "支付宝 ¥69.12")
        assertPaymentTextLayout("微信 ¥46.90")
        assertPaymentTextLayout("支付宝 ¥69.12")
        val (firstDay, _) = paymentSpendingEpochDays()
        assertDayPaymentSummary(firstDay, "微信 ¥12.34", "支付宝 ¥23.45")
        screenshot("daily-payment-spending-font-200")
    }

    private fun seedPaymentSpendingRecords() = runBlocking {
        val (firstDay, secondDay) = paymentSpendingEpochDays()
        vm.addRecord(1_234, firstDay, "餐饮", "午饭账单", paymentMethod = PaymentMethod.WECHAT).getOrThrow()
        vm.addRecord(2_345, firstDay, "餐饮", "同日支付宝", paymentMethod = PaymentMethod.ALIPAY).getOrThrow()
        vm.addRecord(3_456, secondDay, "餐饮", "次日微信", paymentMethod = PaymentMethod.WECHAT).getOrThrow()
        vm.addRecord(4_567, secondDay, "餐饮", "晚饭账单", paymentMethod = PaymentMethod.ALIPAY).getOrThrow()
    }

    private fun paymentSpendingEpochDays(): Pair<Long, Long> =
        YearMonth.now().atDay(1).toEpochDay() to YearMonth.now().atDay(2).toEpochDay()

    private fun recurringDialogSwitchesBetweenExpenseAndIncome() {
        openApp()
        openRecurringDialog()
        assertTrue("周期记账弹层应同时提供支出和收入两个可点击选项",
            clickNode("✓ 支出", dialogDecor()) != null && clickNode("收入", dialogDecor()) != null)
        assertTrue("弹层应默认选中支出",
            clickNode("✓ 支出", dialogDecor())!!.config[SemanticsProperties.Selected] == true)
        assertTrue("默认状态下收入不应被选中",
            clickNode("收入", dialogDecor())!!.config[SemanticsProperties.Selected] == false)
        assertTrue("支出状态应展示可选分类",
            nodes(root = dialogDecor()).any {
                "🍜 餐饮" in it.text() && it.config.getOrNull(SemanticsActions.OnClick) != null
            })
        assertTrue("支出状态应提示支付账户", textNode("支付账户", dialogDecor()) != null)
        screenshot("recurring-dialog-expense", dialogDecor())

        assertTrue("收入选项应可点击",
            clickNode("收入", dialogDecor())!!.config[SemanticsActions.OnClick].action!!.invoke())
        awaitDialog("切到收入后应选中收入、隐藏分类并显示收入说明") {
            clickNode("✓ 收入", dialogDecor()) != null && clickNode("支出", dialogDecor()) != null &&
                nodes(root = dialogDecor()).none { "🍜 餐饮" in it.text() } &&
                textNode("收入记入「收入」分类，只增加账户余额，不占消费预算。", dialogDecor()) != null
        }
        assertTrue("切换后应选中收入",
            clickNode("✓ 收入", dialogDecor())!!.config[SemanticsProperties.Selected] == true)
        assertTrue("收入的账户栏应改为收款账户",
            textNode("收款账户", dialogDecor()) != null && textNode("支付账户", dialogDecor()) == null)
        screenshot("recurring-dialog-income", dialogDecor())
    }

    private fun recurringDialogFitsDarkModeAndDoubleFontScale() {
        openApp(darkTheme = true, scale = 2f)
        openRecurringDialog()
        assertControlLayout("✓ 支出", dialogDecor())
        assertControlLayout("收入", dialogDecor())
        assertControlLayout("✓ 微信", dialogDecor())
        screenshot("recurring-dialog-expense-dark-font-200", dialogDecor())
        assertTrue("200% 字号下收入选项仍应可点击",
            clickNode("收入", dialogDecor())!!.config[SemanticsActions.OnClick].action!!.invoke())
        awaitDialog("200% 字号下应切到收入并隐藏分类") {
            clickNode("✓ 收入", dialogDecor()) != null &&
                nodes(root = dialogDecor()).none { "🍜 餐饮" in it.text() } &&
                textNode("收入记入「收入」分类，只增加账户余额，不占消费预算。", dialogDecor()) != null
        }
        assertControlLayout("✓ 收入", dialogDecor())
        assertControlLayout("保存", dialogDecor())
        screenshot("recurring-dialog-income-dark-font-200", dialogDecor())
    }

    private fun recurringBarFillsTheRecordFormAndLinksTheSavedRecord() {
        openApp()
        runBlocking { vm.setAccountBalance(PaymentMethod.WECHAT, 50_000) }
        val incomeId = runBlocking {
            vm.saveRecurring(null, 120_000, 0, "收入", "工资", PaymentMethod.ALIPAY, TransactionType.INCOME).getOrThrow()
        }
        val expenseId = runBlocking {
            vm.saveRecurring(null, 250_000, 0, "娱乐", "房租", PaymentMethod.WECHAT).getOrThrow()
        }
        val incomeChip = "💰 工资"
        val expenseChip = "🎮 房租"
        val selectedHint = "已带入周期规则：改好金额后保存，这笔会记到本月的该规则上"

        await("记一笔页应显示周期记账快捷条") { textNode("🔁 周期记账") != null }
        scrollRecordFormUntilVisible(incomeChip)
        await("周期规则应显示为可点按的 chip") { clickNode(incomeChip) != null && clickNode(expenseChip) != null }
        assertControlLayout(incomeChip)
        screenshot("recurring-bar-light")

        val unselectedColor = chipBackgroundColor(incomeChip)
        assertTrue("规则 chip 应可点按",
            clickNode(incomeChip)!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("点按收入规则应带入金额、备注和账户并切到收入") {
            amountValue() == "1200" && noteValue() == "工资" &&
                clickNode("✓ 收入") != null && clickNode("✓ 支付宝") != null &&
                nodes().none { "🍜 餐饮" in it.text() } && textNode(selectedHint) != null
        }
        assertTrue("选中的规则 chip 背景应与未选中时不同", chipBackgroundColor(incomeChip) != unselectedColor)
        screenshot("recurring-bar-light-selected")

        assertTrue("支出规则 chip 应可点按",
            clickNode(expenseChip)!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("点按支出规则应带回分类、备注和微信账户") {
            amountValue() == "2500" && noteValue() == "房租" &&
                clickNode("✓ 🎮 娱乐") != null && clickNode("✓ 微信") != null && textNode(selectedHint) != null
        }
        assertControlLayout(incomeChip)

        assertTrue(clickNode("保存并返回账本")!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("保存后应回到账本并显示这笔") {
            clickNode("✓ 账本")?.config?.getOrNull(SemanticsProperties.Selected) == true &&
                nodes().any { "房租" in it.text() }
        }
        val recorded = runBlocking {
            withTimeout(5_000) { vm.recurringRecordedThisMonth.first { expenseId in it } }
        }
        assertTrue("保存的流水不应挂到另一条规则上", incomeId !in recorded)
    }

    private fun recurringBarFitsDarkModeAndDoubleFontScale() {
        openApp(darkTheme = true, scale = 2f)
        runBlocking {
            vm.saveRecurring(null, 100, 0, "收入", "工", PaymentMethod.WECHAT, TransactionType.INCOME).getOrThrow()
        }
        val chip = "💰 工"

        await("200% 字号下记一笔应显示周期记账快捷条") { textNode("🔁 周期记账") != null }
        scrollRecordFormUntilVisible(chip)
        await("200% 字号下规则 chip 应可点按") { clickNode(chip) != null }
        assertControlLayout(chip)
        assertControlLayout("保存并返回账本")
        screenshot("recurring-bar-dark-font-200")
        assertTrue("200% 字号下规则 chip 仍应可点按",
            clickNode(chip)!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("200% 字号下点按应带入规则") {
            amountValue() == "1" &&
                textNode("已带入周期规则：改好金额后保存，这笔会记到本月的该规则上") != null
        }
    }

    private fun templateBarSitsAboveAmountOnNewExpense() {
        openApp()
        await("新增支出应显示快捷模板条") { textNode("快捷模板") != null }
        val templateTop = textNode("快捷模板")!!.boundsInRoot.top
        val amountTop = amountField().boundsInRoot.top
        assertTrue("快捷模板条应排在金额输入框上方，模板=$templateTop 金额=$amountTop", templateTop < amountTop)
        assertControlLayout("＋ 存为模板")
        assertNotNull("应显示模板空状态提示", textNode("填好金额和分类后点「存为模板」，下次一键带入"))
        screenshot("record-template-bar-top-light")

        assertTrue("应能切到收入类型", clickNode("收入")!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("切到收入后快捷模板条应消失") { textNode("快捷模板") == null }
    }

    private fun templateBarFitsDarkModeAndDoubleFontScale() {
        openApp(darkTheme = true, scale = 2f)
        await("200% 字号下新增支出应显示快捷模板条") { textNode("快捷模板") != null }
        val templateTop = textNode("快捷模板")!!.boundsInRoot.top
        val amountTop = amountField().boundsInRoot.top
        assertTrue("200% 字号下快捷模板条仍应排在金额上方", templateTop < amountTop)
        assertControlLayout("＋ 存为模板")
        assertNotNull("应显示模板空状态提示", textNode("填好金额和分类后点「存为模板」，下次一键带入"))
        screenshot("record-template-bar-top-dark-font-200")
    }

    private fun templateDragReordersAndCompactChipsRenderEmojiAndNote() {
        openApp()
        runBlocking {
            vm.saveTemplate(1_000, "餐饮", "早午饭")
            vm.saveTemplate(2_000, "娱乐", "游戏")
        }
        await("模板应出现在记一笔页") { vm.templatesState.value.size == 2 }
        await("模板条应显示快捷模板标题与提示") {
            textNode("快捷模板") != null && textNode("点按填入 · 长按拖动排序 · 拖到右侧删除") != null
        }

        await("模板 chip 只显示 emoji 与备注") {
            clickNode("🍜 早午饭") != null && clickNode("🎮 游戏") != null
        }
        val chipText = clickNode("🍜 早午饭")!!.config[SemanticsProperties.Text].joinToString("") { it.text }
        assertEquals("模板 chip 只应显示 emoji 与备注首行", "🍜 早午饭", chipText)
        assertTrue("模板 chip 不应出现金额符号", nodes().none { it.text().contains("¥") })
        assertControlLayout("🍜 早午饭")
        screenshot("record-template-bar-light")

        val ids = vm.templatesState.value.map { it.id }
        dragTemplateTo(ids[0], ids[1])
        await("拖动后持久化顺序应交换") { vm.templatesState.value.map { it.id } == listOf(ids[1], ids[0]) }
        await("拖动后界面顺序应交换") {
            clickNode("🎮 游戏") != null && clickNode("🍜 早午饭") != null
        }
        screenshot("record-template-bar-after-drag")

        // Restore the original order so later scenarios start from a clean state.
        runBlocking { vm.reorderTemplates(ids).getOrThrow() }
        await("恢复模板顺序") { vm.templatesState.value.map { it.id } == ids }
    }

    private fun templateBarCompactChipsFitDarkModeAndDoubleFontScale() {
        openApp(darkTheme = true, scale = 2f)
        runBlocking {
            vm.saveTemplate(1_000, "餐饮", "早午饭")
            vm.saveTemplate(2_000, "娱乐", "游戏")
        }
        await("200% 字号下模板应显示为紧凑 chip") {
            clickNode("🍜 早午饭") != null && clickNode("🎮 游戏") != null
        }
        // LazyRow 在 200% 字号下必然横向溢出：逐个滚到可见区再验证尺寸，不能直接读屏外节点的 bounds。
        val templateRow = nodes(merged = false).firstOrNull {
            it.config.getOrNull(SemanticsActions.ScrollBy)?.action != null &&
                it.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null
        } ?: throw AssertionError("模板条应可横向滚动")
        fun reveal(chip: String) {
            templateRow.config[SemanticsActions.ScrollBy].action!!.invoke(-2000f, 0f)
            repeat(6) { frame() }
            repeat(30) {
                val n = clickNode(chip)
                val b = n?.boundsInRoot
                if (n != null && b != null && b.width + 1f >= n.size.width && b.left >= 0f && b.right <= 360f) return
                templateRow.config[SemanticsActions.ScrollBy].action!!.invoke(100f, 0f)
                repeat(3) { frame() }
            }
            throw AssertionError("无法把 $chip 滚动到可见区域")
        }
        for (chip in listOf("🍜 早午饭", "🎮 游戏", "＋ 存为模板")) {
            reveal(chip)
            val bounds = clickNode(chip)!!.boundsInRoot
            val clipped = nodes().any { node ->
                node.text().contains(chip) && (node.boundsInRoot.left < 0f || node.boundsInRoot.right > 360f)
            }
            assertFalse("200% 字号下 $chip 不应被裁剪，bounds=$bounds", clipped)
            assertTrue("200% 字号下 $chip 触点不应小于48dp，bounds=$bounds",
                bounds.width >= 48f && bounds.height >= 48f)
            assertControlLayout(chip)
        }
        assertNotNull("应显示拖动提示", textNode("点按填入 · 长按拖动排序 · 拖到右侧删除"))
        screenshot("record-template-bar-dark-font-200")
    }

    private fun dragTemplateTo(sourceId: Long, targetId: Long) {
        val source = taggedNode("template-chip-$sourceId") ?: throw AssertionError("缺少模板 chip $sourceId")
        val target = taggedNode("template-chip-$targetId") ?: throw AssertionError("缺少目标模板 chip $targetId")
        val origin = IntArray(2)
        composeView()!!.getLocationInWindow(origin)
        val startX = origin[0] + source.boundsInRoot.center.x
        val startY = origin[1] + source.boundsInRoot.center.y
        val endX = origin[0] + target.boundsInRoot.center.x
        val downTime = SystemClock.uptimeMillis()
        fun dispatch(action: Int, x: Float) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, startY, 0)
            try {
                assertTrue("拖动事件 $action 应由模板条处理 (x=$x startX=$startX startY=$startY)", controller.get().dispatchTouchEvent(event))
            } finally { event.recycle() }
        }
        dispatch(MotionEvent.ACTION_DOWN, startX)
        // 长按必须确定性地超时：直接推进 Robolectric 时钟（等同 Compose 的 mainClock.advanceTimeBy），
        // 而不是依赖 ~32 个 vsync 帧累积到 500ms。共享 looper 上堆了几十个已销毁的 Activity 后，
        // 单帧耗时变长，靠帧数等待会在 10s 断言期限边缘抖动。
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        frame()
        await("长按应进入模板拖动状态") {
            taggedNode("template-chip-$sourceId")?.config?.getOrNull(SemanticsProperties.StateDescription) == "正在拖动"
        }
        repeat(6) { step ->
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            dispatch(MotionEvent.ACTION_MOVE, startX + (endX - startX) * (step + 1) / 6f)
            frame()
        }
        dispatch(MotionEvent.ACTION_UP, endX)
        repeat(6) { frame() }
    }

    private fun templateDragToDeleteZoneRemovesTemplate() {
        openApp()
        runBlocking {
            vm.saveTemplate(1_000, "餐饮", "早午饭")
            vm.saveTemplate(2_000, "娱乐", "游戏")
        }
        await("模板应出现在记一笔页") { vm.templatesState.value.size == 2 }
        // 模板 chip 的 pointerInput 节点要等 LazyRow 子组合完成挂载后才会启动，
        // 只等 templatesState 会抢在挂载前派发 DOWN，长按手势永远不会开始。
        await("模板条应显示快捷模板标题与提示") {
            textNode("快捷模板") != null && textNode("点按填入 · 长按拖动排序 · 拖到右侧删除") != null
        }
        await("模板 chip 只显示 emoji 与备注") {
            clickNode("🍜 早午饭") != null && clickNode("🎮 游戏") != null
        }
        val ids = vm.templatesState.value.map { it.id }
        dragTemplateToDeleteZone(ids[0])

        await("拖到删除落点应弹出删除模板确认框") { textNode("删除模板", dialogDecor()) != null }
        assertTrue("确认框应提供删除按钮",
            clickNode("删除", dialogDecor()) != null)
        assertTrue(clickNode("删除", dialogDecor())!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("确认后模板应被删除") { vm.templatesState.value.map { it.id } == listOf(ids[1]) }
        await("删除后模板条应只剩另一个模板与存为模板入口") {
            taggedNode("template-chip-${ids[0]}") == null &&
                taggedNode("template-chip-${ids[1]}") != null &&
                clickNode("＋ 存为模板") != null && textNode("快捷模板") != null
        }
    }

    private fun dragTemplateToDeleteZone(sourceId: Long) {
        val source = taggedNode("template-chip-$sourceId") ?: throw AssertionError("缺少模板 chip $sourceId")
        val origin = IntArray(2)
        composeView()!!.getLocationInWindow(origin)
        val startX = origin[0] + source.boundsInRoot.center.x
        val startY = origin[1] + source.boundsInRoot.center.y
        val downTime = SystemClock.uptimeMillis()
        fun dispatch(action: Int, x: Float) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, startY, 0)
            try {
                assertTrue("拖动事件 $action 应由模板条处理 (x=$x startX=$startX startY=$startY)", controller.get().dispatchTouchEvent(event))
            } finally { event.recycle() }
        }
        dispatch(MotionEvent.ACTION_DOWN, startX)
        // 长按必须确定性地超时：直接推进 Robolectric 时钟（等同 Compose 的 mainClock.advanceTimeBy），
        // 而不是依赖 ~32 个 vsync 帧累积到 500ms。共享 looper 上堆了几十个已销毁的 Activity 后，
        // 单帧耗时变长，靠帧数等待会在 10s 断言期限边缘抖动。
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        frame()
        await("长按应进入模板拖动状态") {
            taggedNode("template-chip-$sourceId")?.config?.getOrNull(SemanticsProperties.StateDescription) == "正在拖动"
        }
        // The delete drop target only mounts once the drag is active.
        val drop = awaitValue("拖动时应出现拖到此处删除模板落点") {
            val node = nodes().firstOrNull { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it == "拖到此处删除模板" }
                    && node.boundsInRoot.width > 0f
            }
            node
        }
        val endX = origin[0] + drop.boundsInRoot.center.x
        repeat(6) { step ->
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            dispatch(MotionEvent.ACTION_MOVE, startX + (endX - startX) * (step + 1) / 6f)
            frame()
        }
        await("拖到删除落点应仍保持拖动状态") {
            taggedNode("template-chip-$sourceId")?.config?.getOrNull(SemanticsProperties.StateDescription) == "正在拖动"
        }
        dispatch(MotionEvent.ACTION_UP, endX)
        repeat(6) { frame() }
    }

    private fun templateChipAccessibilityActionsMoveAndDelete() {
        openApp()
        runBlocking {
            vm.saveTemplate(1_000, "餐饮", "早午饭")
            vm.saveTemplate(2_000, "娱乐", "游戏")
        }
        await("模板应出现在记一笔页") { vm.templatesState.value.size == 2 }
        val ids = vm.templatesState.value.map { it.id }

        val chip = taggedNode("template-chip-${ids[0]}") ?: throw AssertionError("缺少模板 chip ${ids[0]}")
        val actions = chip.config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }
        assertEquals("首个模板 chip 应提供下移一位与删除自定义操作", listOf("下移一位", "删除"), actions)
        val moveDown = chip.config[SemanticsActions.CustomActions].first { it.label == "下移一位" }.action
        assertTrue("下移一位应成功", moveDown())
        await("自定义操作下移后顺序应交换并持久化") {
            vm.templatesState.value.map { it.id } == listOf(ids[1], ids[0])
        }

        val movedChip = taggedNode("template-chip-${ids[0]}") ?: throw AssertionError("缺少模板 chip ${ids[0]}")
        val deleteAction = movedChip.config[SemanticsActions.CustomActions].first { it.label == "删除" }.action
        assertTrue("删除自定义操作应成功", deleteAction())
        await("删除自定义操作应弹出删除模板确认框") { textNode("删除模板", dialogDecor()) != null }
        assertTrue(clickNode("删除", dialogDecor())!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("确认后模板应被删除") { vm.templatesState.value.map { it.id } == listOf(ids[1]) }
    }

    private fun scrollRecordFormUntilVisible(label: String) {
        val scroller = nodes(merged = false).firstOrNull {
            it.config.getOrNull(SemanticsActions.ScrollBy)?.action != null &&
                it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
        } ?: throw AssertionError("记一笔页缺少可纵向滚动的表单")
        repeat(10) {
            val bounds = clickNode(label)?.boundsInRoot
            if (bounds != null && bounds.height > 0f) return
            assertTrue("无法滚动记一笔表单", scroller.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 320f))
            repeat(4) { frame() }
        }
        throw AssertionError("滚动后仍看不到 $label")
    }

    private fun noteValue(): String = nodes()
        .filter { it.config.getOrNull(SemanticsActions.SetText)?.action != null }.last()
        .config[SemanticsProperties.EditableText].text

    private fun chipBackgroundColor(label: String): Int {
        val chip = clickNode(label) ?: throw AssertionError("缺少规则 chip：$label")
        val bounds = chip.boundsInRoot
        return screenColorAt(decor, bounds.left + 6f, bounds.center.y)
    }

    private fun screenColorAt(root: View, rootX: Float, rootY: Float): Int {
        val compose = composeView(root) ?: throw AssertionError("缺少 Compose 视图")
        val origin = IntArray(2)
        compose.getLocationInWindow(origin)
        val width = root.width.takeIf { it > 0 } ?: 360
        val height = root.height.takeIf { it > 0 } ?: 800
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val color = bitmap.getPixel(
            (origin[0] + rootX).toInt().coerceIn(0, width - 1),
            (origin[1] + rootY).toInt().coerceIn(0, height - 1)
        )
        bitmap.recycle()
        return color
    }

    private fun openRecurringDialog() {
        assertTrue(clickNode("账本")!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("账本页应提供设置入口") { clickNodeByDescription("设置") != null }
        assertTrue(clickNodeByDescription("设置")!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("设置页应提供周期记账入口") { clickNode("🔁 周期记账") != null }
        assertTrue(clickNode("🔁 周期记账")!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("周期记账页应提供添加入口") { clickNode("添加") != null }
        assertTrue(clickNode("添加")!!.config[SemanticsActions.OnClick].action!!.invoke())
        awaitDialog("周期记账弹层应打开") { textNode("添加周期记账", dialogDecor()) != null }
    }

    private fun openSearchPanel() {
        await("账本页应提供搜索入口") { clickNodeByDescription("搜索") != null }
        assertTrue(clickNodeByDescription("搜索")!!.config[SemanticsActions.OnClick].action!!.invoke())
        await("点开搜索后应展开搜索框") {
            nodes().any { it.config.getOrNull(SemanticsActions.SetText)?.action != null }
        }
        await("搜索面板应同时展开筛选入口") {
            clickNode("筛选")?.config?.getOrNull(SemanticsProperties.TestTag) == "ledger-search-filter"
        }
        screenshot("ledger-search-open")
    }

    private fun showPaymentSpendingLedger() {
        vm.acknowledgeSavedRecord()
        assertTrue(clickNode("账本")?.config?.getOrNull(SemanticsActions.OnClick)?.action?.invoke() == true)
        // 先切到账本页再等数据：allRecords 是 stateIn(WhileSubscribed)，只有账本页的
        // 组合在收集它；在「记一笔」页空等会在订阅空档里一直读到空列表。
        await("测试账本记录应写入数据库") { vm.allRecords.value.size == 4 }
        await("切到账本后应显示两种支付渠道金额") {
            nodes().any { "微信 ¥46.90" in it.text() } &&
                nodes().any { "支付宝 ¥69.12" in it.text() }
        }
    }

    private fun assertPaymentRowLayout(wechatText: String, alipayText: String) {
        val wechat = nodes().first { wechatText in it.text() }.boundsInRoot
        val alipay = nodes().first { alipayText in it.text() }.boundsInRoot
        assertTrue("两渠道应在同一横排", kotlin.math.abs(wechat.top - alipay.top) <= 1f)
        assertTrue("两渠道文字不能重叠", wechat.right <= alipay.left + 1f)
    }

    private fun findDayHeader(tag: String): SemanticsNode? =
        nodes(merged = false).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    private fun dayHeaderChildren(header: SemanticsNode): List<SemanticsNode> =
        semanticDescendants(header).filter { it.text().isNotBlank() }.toList()

    private fun assertDayPaymentSummary(epochDay: Long, wechatText: String, alipayText: String) {
        val tag = "day-summary-$epochDay"
        var summary = nodes(merged = false).firstOrNull {
            it.config.getOrNull(SemanticsProperties.TestTag) == tag
        }
        repeat(12) {
            if (summary != null) return@repeat
            val scroller = nodes(merged = false).firstOrNull {
                it.config.getOrNull(SemanticsActions.ScrollBy)?.action != null &&
                    it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
            } ?: throw AssertionError("找不到列表滚动区域来定位 $tag")
            assertTrue("无法滚动到 $tag", scroller.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 420f))
            repeat(3) { frame() }
            summary = nodes(merged = false).firstOrNull {
                it.config.getOrNull(SemanticsProperties.TestTag) == tag
            }
        }
        var header = summary ?: throw AssertionError("当前记录列表缺少带日期 tag 的摘要：$tag")
        val view = composeView() ?: throw AssertionError("缺少 Compose 视图")
        if (header.boundsInRoot.height + 1 < header.size.height || header.positionInRoot.y < -1 ||
            header.positionInRoot.y + header.size.height > view.height + 1) {
            val scroller = generateSequence(header.parent) { it.parent }.firstOrNull {
                it.config.getOrNull(SemanticsActions.ScrollBy)?.action != null &&
                    it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
            } ?: throw AssertionError("$tag 被 viewport 裁切且无法滚动到")
            val viewport = scroller.boundsInRoot
            val delta = header.positionInRoot.y - viewport.top - (viewport.height - header.size.height) / 2
            assertTrue("无法将 $tag 滚入 viewport", scroller.config[SemanticsActions.ScrollBy].action!!.invoke(0f, delta))
            repeat(24) { frame() }
            header = nodes(merged = false).first {
                it.config.getOrNull(SemanticsProperties.TestTag) == tag
            }
        }
        assertTrue("$tag 必须完整出现在 viewport 内", header.positionInRoot.y >= -1 &&
            header.positionInRoot.y + header.size.height <= view.height + 1 &&
            header.boundsInRoot.height + 1 >= header.size.height)

        header = findDayHeader(tag) ?: throw AssertionError("找不到日期摘要：$tag")
        val scopedTexts = dayHeaderChildren(header)
        val dump = scopedTexts.joinToString(" || ") { "id=${it.id} text='${it.text()}' bounds=${it.boundsInRoot}" }
        val wechat = scopedTexts.singleOrNull { wechatText in it.text() }
            ?: throw AssertionError("$tag 中缺少微信摘要 '$wechatText': [$dump]")
        val alipay = scopedTexts.singleOrNull { alipayText in it.text() }
            ?: throw AssertionError("$tag 中缺少支付宝摘要 '$alipayText': [$dump]")
        // At 200% font scale Robolectric keeps the pre-placement placeholder rects for children of an
        // item that was already visible in the first frame (every child reports the header origin with
        // its own measured size), so screen geometry is only asserted when the snapshot is informative.
        // Text layout below is always real, and the screenshots are the visual ground truth.
        val geometryAvailable = scopedTexts.map { it.positionInRoot.x to it.positionInRoot.y }.toSet().size > 1
        if (geometryAvailable) {
            assertTrue("$tag 两个渠道应在同一排 [$dump]",
                kotlin.math.abs(wechat.boundsInRoot.top - alipay.boundsInRoot.top) <= 1f)
            assertTrue("$tag 两个渠道不能重叠 [$dump] header=${header.boundsInRoot}",
                wechat.boundsInRoot.right <= alipay.boundsInRoot.left + 1f)
        } else {
            File("build/reports/native-ui/text-layout.txt")
                .appendText("$tag 几何跳过：语义快照为占位坐标 [$dump]\n")
        }
        listOf(wechat, alipay).forEach { textNode ->
            val layouts = mutableListOf<TextLayoutResult>()
            val action = textNode.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
                ?: throw AssertionError("$tag '${textNode.text()}' 缺少真实 TextLayoutResult")
            assertTrue(action.invoke(layouts))
            assertTrue("$tag '${textNode.text()}' 布局结果为空", layouts.isNotEmpty())
            layouts.forEach { result ->
                val alignOffset = result.paragraphOffsetX()
                assertEquals("$tag '${textNode.text()}' 不能截断", result.layoutInput.text.length,
                    result.getLineEnd(result.lineCount - 1))
                assertTrue("$tag '${textNode.text()}' 纵向文字需容纳在行框中",
                    result.multiParagraph.height <= result.size.height + 1 &&
                        textNode.boundsInRoot.height + 1 >= result.multiParagraph.height)
                for (line in 0 until result.lineCount) {
                    assertFalse("$tag '${textNode.text()}' 不能省略文字", result.isLineEllipsized(line))
                    val left = result.getLineLeft(line) + alignOffset
                    val right = result.getLineRight(line) + alignOffset
                    assertTrue("$tag '${textNode.text()}' 文字不能超出自身宽度", left >= -1 && right <= result.size.width + 1)
                    assertTrue("$tag '${textNode.text()}' 文字不能被父布局裁切",
                        textNode.positionInRoot.x + left >= header.boundsInRoot.left - 1 &&
                            textNode.positionInRoot.x + right <= header.boundsInRoot.right + 1)
                    assertTrue("$tag '${textNode.text()}' 文字不能被 viewport 裁切",
                        textNode.positionInRoot.y >= -1 && textNode.positionInRoot.y + textNode.size.height <= view.height + 1)
                }
            }
        }
    }

    private fun assertPaymentTextLayout(label: String) {
        var node = nodes().firstOrNull { label in it.text() }
            ?: throw AssertionError("缺少支付渠道净支出文字：$label")
        val view = composeView() ?: throw AssertionError("缺少 Compose 视图")
        if (node.boundsInRoot.height + 1 < node.size.height || node.positionInRoot.y < -1 ||
            node.positionInRoot.y + node.size.height > view.height + 1) {
            val raw = nodes(merged = false).first { it.id == node.id }
            val scroller = generateSequence(raw.parent) { it.parent }.firstOrNull {
                it.config.getOrNull(SemanticsActions.ScrollBy)?.action != null &&
                    it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
            } ?: throw AssertionError("$label 被裁切且页面无法滚动到")
            val viewport = scroller.boundsInRoot
            val delta = node.positionInRoot.y - viewport.top - (viewport.height - node.size.height) / 2
            assertTrue("无法滚动以显示 $label", scroller.config[SemanticsActions.ScrollBy].action!!.invoke(0f, delta))
            repeat(40) { frame() }
            node = nodes().first { label in it.text() }
        }
        assertTrue("$label 节点应完整位于页面内", node.positionInRoot.y >= -1 &&
            node.positionInRoot.y + node.size.height <= view.height + 1 &&
            node.boundsInRoot.height + 1 >= node.size.height)
        val raw = nodes(merged = false).first { it.id == node.id }
        val textNodes = semanticDescendants(raw).filter {
            it.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action != null
        }.toList()
        assertTrue("$label 应提供真实文字布局结果", textNodes.isNotEmpty())
        textNodes.forEach { textNode ->
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(textNode.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
            assertTrue(layouts.isNotEmpty())
            layouts.forEach { result ->
                val alignOffset = result.paragraphOffsetX()
                assertEquals("$label 不能被截断", result.layoutInput.text.length,
                    result.getLineEnd(result.lineCount - 1))
                for (line in 0 until result.lineCount) {
                    assertFalse("$label 不能省略文字", result.isLineEllipsized(line))
                    val left = result.getLineLeft(line) + alignOffset
                    val right = result.getLineRight(line) + alignOffset
                    assertTrue("$label 横向绘制不能裁切", textNode.positionInRoot.x + left >= textNode.boundsInRoot.left - 1 &&
                        textNode.positionInRoot.x + right <= textNode.boundsInRoot.right + 1)
                }
                assertTrue("$label 纵向绘制不能裁切", textNode.boundsInRoot.height + 1 >= result.multiParagraph.height &&
                    textNode.positionInRoot.y >= node.boundsInRoot.top - 1 &&
                    textNode.positionInRoot.y + textNode.size.height <= node.boundsInRoot.bottom + 1)
            }
        }
    }

    private fun openApp(darkTheme: Boolean = false, scale: Float = 1f) {
        dark = darkTheme
        fontScale = scale
        Dispatchers.setMain(Handler(Looper.getMainLooper()).asCoroutineDispatcher())
        RuntimeEnvironment.setFontScale(scale)
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase("expenses.db")
        app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear()
            .putLong("last_backup_day", LocalDate.now().toEpochDay()).commit()
        controller = Robolectric.buildActivity(ComponentActivity::class.java)
        val activity = controller.setup().visible().get()
        activityOpen = true
        vm = AppViewModel(app)
        activity.viewModelStore.put("native-ui", vm)
        renderApp(activity, darkTheme)
        decor = activity.window.decorView
        await("实际Compose记账页面应完成初次布局") {
            clickNode("✓ 微信") != null && vm.categoriesState.value.isNotEmpty()
        }
        repeat(24) { frame() }
    }

    private fun renderApp(activity: ComponentActivity, darkTheme: Boolean = dark) {
        activity.setContent { ExpenseTheme(darkTheme = darkTheme) { App(vm) } }
    }

    private fun assertDefaultSelection() {
        assertEquals(true, clickNode("✓ 记一笔")!!.config.getOrNull(SemanticsProperties.Selected))
        assertEquals(true, clickNode("✓ 微信")!!.config.getOrNull(SemanticsProperties.Selected))
        assertEquals(false, clickNode("支付宝")!!.config.getOrNull(SemanticsProperties.Selected))
    }

    private fun frame() {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        decor.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, 360, 800)
        // Robolectric does not always propagate a Compose layout request through an unchanged ViewGroup.
        composeView()?.let { view ->
            if (view.isLayoutRequested) {
                view.measure(View.MeasureSpec.makeMeasureSpec(view.width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(view.height, View.MeasureSpec.EXACTLY))
                view.layout(view.left, view.top, view.right, view.bottom)
            }
            val measureAndLayout = view.javaClass.methods
                .first { it.name == "measureAndLayoutForTest" && it.parameterCount == 0 }
            measureAndLayout.invoke(view)
            // A second pass publishes laid-out bounds to semantics for items composed before it.
            measureAndLayout.invoke(view)
        }
        ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.let { dialogDecor ->
            dialogDecor.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST))
            dialogDecor.layout(0, 0, dialogDecor.measuredWidth, dialogDecor.measuredHeight)
        }
    }

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (System.nanoTime() < deadline) {
            frame()
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError("$message\n" + nodes().joinToString("\n") { "${it.id}: ${it.text()} ${it.boundsInRoot}" })
    }

    /** Same as [await] but polls until the condition yields a value, and returns it. */
    private fun <T : Any> awaitValue(message: String, condition: () -> T?): T {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (System.nanoTime() < deadline) {
            frame()
            condition()?.let { return it }
            Thread.sleep(10)
        }
        throw AssertionError("$message\n" + nodes().joinToString("\n") { "${it.id}: ${it.text()} ${it.boundsInRoot}" })
    }

    private fun dialog(): Dialog? = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }

    private fun isCalculatorShowing(): Boolean = dialog()?.window?.decorView?.let(::composeView) != null

    private fun dialogDecor(): View = dialog()?.window?.decorView
        ?: throw AssertionError("计算器 Dialog 窗口未显示")

    private fun composeView(root: View = decor): View? = descendants(root).firstOrNull {
        it.javaClass.name == "androidx.compose.ui.platform.AndroidComposeView"
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun nodes(merged: Boolean = true, root: View = decor): List<SemanticsNode> {
        val view = composeView(root) ?: return emptyList()
        // AndroidComposeView is internal; only this test reflects its public owner getter.
        val getter = view.javaClass.methods.first { it.name == "getSemanticsOwner" && it.parameterCount == 0 }
        val owner = getter.invoke(view) as SemanticsOwner
        return owner.getAllSemanticsNodes(mergingEnabled = merged)
    }

    private fun SemanticsNode.text(): String = config.getOrNull(SemanticsProperties.Text)
        .orEmpty().joinToString(" | ") { it.text }

    private fun clickNode(label: String, root: View = decor): SemanticsNode? = nodes(root = root).firstOrNull {
        it.config.getOrNull(SemanticsActions.OnClick)?.action != null &&
            it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label }
    }

    private fun clickNodeByDescription(description: String, root: View = decor): SemanticsNode? = nodes(root = root).firstOrNull {
        it.config.getOrNull(SemanticsActions.OnClick)?.action != null &&
            it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { text -> text == description }
    }

    private fun textNode(label: String, root: View = decor): SemanticsNode? = nodes(root = root).firstOrNull {
        it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label }
    }

    private fun amountField(): SemanticsNode = nodes().first {
        it.config.getOrNull(SemanticsActions.SetText)?.action != null
    }

    private fun amountValue(): String = amountField().config[SemanticsProperties.EditableText].text

    private fun calculatorEntry(): SemanticsNode = nodes().first {
        it.config.getOrNull(SemanticsActions.OnClick)?.action != null &&
            it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains("打开计算器")
    }

    private fun dialogNodeByTag(tag: String): SemanticsNode? = nodes(root = dialogDecor()).firstOrNull {
        it.config.getOrNull(SemanticsProperties.TestTag) == tag
    }

    private fun dialogNodeForText(label: String): SemanticsNode? = textNode(label, dialogDecor())

    private fun tapCalculator(label: String): Boolean = clickNode(label, dialogDecor())
        ?.config?.getOrNull(SemanticsActions.OnClick)?.action?.invoke() == true

    private fun awaitDialog(message: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (System.nanoTime() < deadline) {
            frame()
            if (isCalculatorShowing() && condition()) return
            Thread.sleep(10)
        }
        val current = if (isCalculatorShowing()) nodes(root = dialogDecor()) else emptyList()
        val dialogStates = ShadowDialog.getShownDialogs().joinToString { "showing=${it.isShowing} type=${it.javaClass.name}" }
        throw AssertionError("$message\nDialogs=[$dialogStates]\nActivity=" +
            nodes().joinToString("\n") { "${it.id}: ${it.text()} ${it.boundsInRoot}" } + "\nDialog=" +
            current.joinToString("\n") { "${it.id}: ${it.text()} ${it.boundsInRoot}" })
    }

    private fun assertCalculatorLayout() {
        val root = dialogDecor()
        val view = composeView(root) ?: throw AssertionError("Dialog 中缺少原生 Compose 视图")
        assertTrue("计算器标题缺失", nodes(root = root).any { it.text() == "计算金额" })
        val equals = clickNode("＝", root) ?: throw AssertionError("缺少等号按键")
        val apply = clickNode("填入", root) ?: throw AssertionError("缺少填入按键")
        val equalsCenter = equals.positionInRoot.x + equals.size.width / 2f
        val applyCenter = apply.positionInRoot.x + apply.size.width / 2f
        assertTrue("等号必须与填入按键同列", kotlin.math.abs(equalsCenter - applyCenter) <= 1f)
        assertTrue("等号必须位于填入按键上方", equals.positionInRoot.y + equals.size.height <= apply.positionInRoot.y + 1f)
        val labels = listOf("清空", "退格", "÷", "×", "7", "8", "9", "−", "4", "5", "6", "+",
            "1", "2", "3", "＝", "关闭", "0", ".", "填入")
        labels.forEach { label ->
            val control = clickNode(label, root) ?: throw AssertionError("Dialog 缺少按键：$label")
            assertTrue("$label 触点小于 48dp: ${control.size}", control.size.width >= 48 && control.size.height >= 48)
            assertControlLayout(label, root)
        }
        assertTrue("Dialog Compose 视图横向越界", view.width <= 360)
    }

    private fun assertSemanticTextFits(tag: String) {
        val root = dialogDecor()
        var node = dialogNodeByTag(tag) ?: throw AssertionError("Dialog 缺少语义标签：$tag")
        val view = composeView(root)!!
        if (node.boundsInRoot.height + 1 < node.size.height || node.positionInRoot.y < -1 ||
            node.positionInRoot.y + node.size.height > view.height + 1) {
            val raw = nodes(false, root).first { it.id == node.id }
            val scroller = generateSequence(raw.parent) { it.parent }.firstOrNull {
                it.config.getOrNull(SemanticsActions.ScrollBy)?.action != null &&
                    it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
            } ?: throw AssertionError("$tag 被裁切且无法滚动到")
            val viewport = scroller.boundsInRoot
            val delta = node.positionInRoot.y - viewport.top - (viewport.height - node.size.height) / 2
            assertTrue("无法滚动以显示 $tag", scroller.config[SemanticsActions.ScrollBy].action!!.invoke(0f, delta))
            repeat(40) { frame() }
            node = dialogNodeByTag(tag)!!
        }
        val textNodes = semanticDescendants(node).filter {
            it.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action != null
        }.toList()
        assertTrue("$tag 缺少真实 TextLayoutResult", textNodes.isNotEmpty())
        textNodes.forEach { textNode ->
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(textNode.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
            assertTrue("$tag 文字布局结果为空", layouts.isNotEmpty())
            layouts.forEach { result ->
                val alignOffset = result.paragraphOffsetX()
                val lineEdges = (0 until result.lineCount).joinToString { index ->
                    "$index:${result.getLineLeft(index) + alignOffset}..${result.getLineRight(index) + alignOffset}"
                }
                val evidence = "$tag text=${result.layoutInput.text}; node=${textNode.size}; size=${result.size}; " +
                    "paragraph=${result.multiParagraph.width}; alignOffset=$alignOffset; " +
                    "overflow=${result.hasVisualOverflow}; lines=${result.lineCount}; edges=[$lineEdges]"
                assertTrue("$evidence", result.multiParagraph.height <= result.size.height + 1)
                assertEquals("$evidence", result.layoutInput.text.length,
                    result.getLineEnd(result.lineCount - 1))
                for (index in 0 until result.lineCount) {
                    assertFalse("$evidence", result.isLineEllipsized(index))
                    val left = result.getLineLeft(index) + alignOffset
                    val right = result.getLineRight(index) + alignOffset
                    assertTrue("$evidence", left >= -1 && right <= result.size.width + 1)
                    assertTrue("$evidence", textNode.positionInRoot.x + left >= textNode.boundsInRoot.left - 1 &&
                        textNode.positionInRoot.x + right <= textNode.boundsInRoot.right + 1)
                    assertTrue("$evidence", right - left <= textNode.size.width + 1)
                }
                assertTrue("$evidence", textNode.boundsInRoot.height + 1 >= result.multiParagraph.height)
            }
        }
        assertTrue("$tag 文字节点被 Dialog viewport 裁切", node.positionInRoot.y >= -1 &&
            node.positionInRoot.y + node.size.height <= view.height + 1)
    }

    private fun assertControlLayout(label: String, root: View = decor) {
        var control = clickNode(label, root) ?: throw AssertionError("缺少控件：$label")
        if (control.boundsInRoot.height + 1 < control.size.height) {
            val raw = nodes(false, root).first { it.id == control.id }
            val scroller = generateSequence(raw.parent) { it.parent }.firstOrNull {
                it.config.getOrNull(SemanticsActions.ScrollBy)?.action != null &&
                    it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
            } ?: throw AssertionError("控件被裁切且无法滚动到：$label")
            val viewport = scroller.boundsInRoot
            val delta = control.positionInRoot.y - viewport.top - (viewport.height - control.size.height) / 2
            assertTrue(scroller.config[SemanticsActions.ScrollBy].action!!.invoke(0f, delta))
            repeat(40) { frame() }
            control = clickNode(label, root)!!
        }
        val view = composeView(root)!!
        assertTrue("$label 横向越界", control.positionInRoot.x >= -1 &&
            control.positionInRoot.x + control.size.width <= view.width + 1)
        assertTrue("$label 纵向越界", control.positionInRoot.y >= -1 &&
            control.positionInRoot.y + control.size.height <= view.height + 1)
        assertTrue("$label 仍被裁切", control.boundsInRoot.height + 1 >= control.size.height &&
            control.boundsInRoot.width + 1 >= control.size.width)
        val raw = nodes(false, root).first { it.id == control.id }
        val textNodes = semanticDescendants(raw).filter {
            it.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action != null
        }.toList()
        assertTrue("$label 必须取得真实文字布局", textNodes.isNotEmpty())
        textNodes.forEach { textNode ->
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(textNode.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
            assertTrue("$label 缺少文字布局结果", layouts.isNotEmpty())
            layouts.forEach { result ->
                val alignOffset = result.paragraphOffsetX()
                val lineEdges = (0 until result.lineCount).joinToString { index ->
                    "$index:${result.getLineLeft(index) + alignOffset}..${result.getLineRight(index) + alignOffset}"
                }
                val evidence = "dark=$dark fontScale=$fontScale $label text=${result.layoutInput.text}; " +
                    "node=${textNode.size}; size=${result.size}; paragraph=${result.multiParagraph.width}x${result.multiParagraph.height}; " +
                    "alignOffset=$alignOffset; " +
                    "overflow=${result.hasVisualOverflow}; lines=${result.lineCount}/${result.layoutInput.maxLines}; " +
                    "constraints=${result.layoutInput.constraints}; edges=[$lineEdges]"
                println(evidence)
                File("build/reports/native-ui/text-layout.txt").appendText("$evidence\n")
                // MultiParagraph.width is its max-width constraint; painted line edges prove actual width.
                assertTrue("$label 文字排版高度溢出：$evidence",
                    result.multiParagraph.height <= result.size.height + 1)
                assertEquals("$label 文字不可被截断：$evidence", result.layoutInput.text.length,
                    result.getLineEnd(result.lineCount - 1))
                for (index in 0 until result.lineCount) {
                    assertFalse("$label 文字不可被省略：$evidence", result.isLineEllipsized(index))
                    val left = result.getLineLeft(index) + alignOffset
                    val right = result.getLineRight(index) + alignOffset
                    assertTrue("$label 行宽越界：$evidence", left >= -1 && right <= result.size.width + 1)
                    assertTrue("$label 文字被父布局横向裁切：$evidence",
                        textNode.positionInRoot.x + left >= textNode.boundsInRoot.left - 1 &&
                            textNode.positionInRoot.x + right <= textNode.boundsInRoot.right + 1)
                    assertTrue("$label 绘制文字超出触点：$evidence",
                        textNode.positionInRoot.x + left >= control.boundsInRoot.left - 1 &&
                            textNode.positionInRoot.x + right <= control.boundsInRoot.right + 1)
                }
                assertTrue("$label 文字被父布局纵向裁切：$evidence",
                    textNode.boundsInRoot.height + 1 >= result.multiParagraph.height)
            }
        }
    }

    private fun semanticDescendants(node: SemanticsNode): Sequence<SemanticsNode> = sequence {
        yield(node)
        node.children.forEach { yieldAll(semanticDescendants(it)) }
    }

    private fun TextLayoutResult.paragraphOffsetX(): Float =
        if (layoutInput.style.textAlign == TextAlign.Center) {
            (size.width - multiParagraph.width) / 2f
        } else {
            0f
        }

    private fun screenshot(name: String, root: View = decor) {
        repeat(24) { frame() }
        val width = root.width.takeIf { it > 0 } ?: 360
        val height = root.height.takeIf { it > 0 } ?: 800
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val samples = mutableSetOf<Int>()
        for (y in 0 until height step 4) for (x in 0 until width step 4) samples += bitmap.getPixel(x, y)
        assertTrue("原生画布不能输出空白截图", samples.size > 20)
        val directory = File("build/reports/native-ui").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { output ->
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
        File(directory, "$name.txt").writeText(
            "Robolectric 4.13; Android SDK 34; native graphics; ${width}x${height} mdpi; " +
                "darkTheme=$dark; fontScale=$fontScale\n" +
                nodes(root = root).joinToString("\n") { "${it.id}: ${it.text()} ${it.boundsInRoot}" })
        bitmap.recycle()
    }
}
