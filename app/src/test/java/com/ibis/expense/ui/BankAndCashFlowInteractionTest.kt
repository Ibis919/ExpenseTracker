package com.ibis.expense.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import com.ibis.expense.ui.theme.ExpenseTheme
import java.time.Duration
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
// Compose caches its main dispatcher. Give this host a separate Robolectric sandbox
// from UiLayoutTest: resource qualifiers alone do not change the sandbox classloader.
@Config(sdk = [28], qualifiers = "w480dp-h1000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalCoroutinesApi::class)
class BankAndCashFlowInteractionTest {
    private lateinit var activity: ComponentActivity
    private fun dialog() = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }

    @Test
    fun cancelThenAppendOnlyCheckedRowsAndReadTheirMonthlyCashFlow() {
        Dispatchers.setMain(Handler(Looper.getMainLooper()).asCoroutineDispatcher())
        val controller = Robolectric.buildActivity(ComponentActivity::class.java)
        try {
            activity = controller.setup().visible().get()
            val vm = AppViewModel(activity.application)
            activity.viewModelStore.put("bank-ui", vm)
            activity.setContent { ExpenseTheme(darkTheme = false) { BankImportSection(vm) } }
            val date = LocalDate.now().withDayOfMonth(1)
            val csv = "date,amount\n$date,20.00\n$date,20.00\n$date,-3.25\n$date,invalid"
            fun openPreview() {
                click("导入银行流水")
                val request = shadowOf(activity).nextStartedActivityForResult
                assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.intent.action)
                val uri = Uri.parse("content://synthetic.bank/statements/test")
                shadowOf(activity.contentResolver).registerInputStream(uri, csv.byteInputStream())
                activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, Intent().setData(uri))
                click("生成只读预览")
                node("已选 2 / 4 条 · 未关联账户")
            }
            openPreview()
            click("取消")
            node("导入银行流水")
            assertNull(dialog())

            openPreview() // If cancel wrote the defaults, these rows would now be duplicates.
            assertEquals(ToggleableState.On, node("第 2 行").config[SemanticsProperties.ToggleableState])
            val duplicate = node("第 3 行")
            assertEquals(ToggleableState.Off, duplicate.config[SemanticsProperties.ToggleableState])
            assertTrue(duplicate.config[SemanticsProperties.Text].any { "疑似重复" in it.text })
            val bad = node("第 5 行")
            assertTrue(SemanticsProperties.Disabled in bad.config)
            assertEquals(ToggleableState.Off, bad.config[SemanticsProperties.ToggleableState])
            click("第 3 行") // Include the second income, omit the expense.
            click("第 4 行")
            click("确认追加 2 条")
            node("已追加 2 条流水")

            activity.setContent { ExpenseTheme(darkTheme = false) { StatsScreen(vm) } }
            click("现金流报告")
            node("近六个月现金流")
            node("${date.year}年${date.monthValue}月 · 查看月份")
            node("净流入 ¥40.00")
            node("实际流入 ¥40.00 · 实际流出 ¥0.00")
            click("关闭")
            node("现金流报告")
            assertNull(dialog())
        } finally {
            try { controller.pause().stop().destroy() } finally { Dispatchers.resetMain() }
        }
    }

    private fun click(text: String) {
        val target = node(text, enabled = true)
        assertTrue(text, target.config[SemanticsActions.OnClick].action!!.invoke())
    }

    // Like UiLayoutTest, advance the paused looper and lay out the active window before reading semantics.
    private fun node(text: String, enabled: Boolean = false): SemanticsNode {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        var visible = emptyList<String>()
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            val root = dialog()?.window?.decorView ?: activity.window.decorView
            val width = View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY)
            val height = View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY)
            root.measure(width, height)
            root.layout(0, 0, 480, 1000)
            findComposeView(root)?.let { view ->
                view.javaClass.getMethod("measureAndLayoutForTest").invoke(view)
                val owner = view.javaClass.getMethod("getSemanticsOwner").invoke(view) as SemanticsOwner
                val nodes = owner.getAllSemanticsNodes(mergingEnabled = true)
                fun labels(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
                nodes.firstOrNull { text in labels(it) && (!enabled || SemanticsProperties.Disabled !in it.config) }
                    ?.let { return it }
                visible = nodes.flatMap(::labels)
            }
            Thread.sleep(5) // The real import store uses Dispatchers.IO.
        }
        throw AssertionError("未找到 $text；当前窗口：$visible")
    }

    private fun findComposeView(view: View): View? {
        if (view.javaClass.name == "androidx.compose.ui.platform.AndroidComposeView") return view
        if (view is ViewGroup) for (i in 0 until view.childCount) findComposeView(view.getChildAt(i))?.let { return it }
        return null
    }
}
