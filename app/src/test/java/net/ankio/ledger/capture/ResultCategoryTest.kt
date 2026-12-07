package net.ankio.ledger.capture

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.cancel
import net.ankio.ledger.LedgerApp
import net.ankio.ledger.core.Capture
import net.ankio.ledger.core.Direction
import net.ankio.ledger.core.ParsedBill
import net.ankio.ledger.core.Source
import net.ankio.ledger.data.CustomCategory
import net.ankio.ledger.data.IngestResult
import net.ankio.ledger.data.LedgerRecord
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],manifest=Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ResultCategoryTest {
    @Test fun rowsAndChoice() {
        val base=RuntimeEnvironment.getApplication()
        // Attach a real LedgerApp without starting background recovery/OCR jobs.
        val app=LedgerApp()
        ReflectionHelpers.callInstanceMethod<Void>(app,"attach",ClassParameter.from(Context::class.java,base))
        val context=object:ContextThemeWrapper(app,android.R.style.Theme_Material_Light) {
            override fun getApplicationContext():Context=app
        }
        val banner=RecognitionBanner(context)
        val now=1_796_630_400_000L
        val saved=app.store.ingest(Capture(Source.OCR,"shake:com.tencent.mm","synthetic",now),
            ParsedBill(1280L,Direction.EXPENSE,"合成商户","其他",now,"SYNTH-CAT",true,"")) as IngestResult.Saved
        val original=app.store.setNote(saved.record.id,saved.record.uid,"原备注")
        app.store.addCategory(CustomCategory("宠物",Direction.EXPENSE))
        app.store.addCategory(CustomCategory("闲置出售",Direction.INCOME))
        fun field(name:String)=RecognitionBanner::class.java.getDeclaredField(name).apply {isAccessible=true}
        try {
            val method=RecognitionBanner::class.java.getDeclaredMethod("resultBar",LedgerRecord::class.java,Int::class.javaPrimitiveType).apply {isAccessible=true}
            val card=method.invoke(banner,original,0) as LinearLayout
            val root=object:FrameLayout(context) {override fun isAttachedToWindow()=true}
            root.isFocusableInTouchMode=true
            root.addView(card)
            field("view").set(banner,root)
            field("cardView").set(banner,card)
            field("resultIdentity").set(banner,original.id to original.uid)
            field("resultDeadline").setLong(banner,Long.MAX_VALUE)
            val account=card.findViewWithTag<TextView>("result-account")
            val category=card.findViewWithTag<TextView>("result-category")
            val note=card.findViewWithTag<EditText>("result-note")
            val density=context.resources.displayMetrics.density
            fun layout(width:Int) {
                root.measure(View.MeasureSpec.makeMeasureSpec((width*density).toInt(),View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
                root.layout(0,0,root.measuredWidth,root.measuredHeight)
            }
            for(width in listOf(320,393)) {
                layout(width)
                assertSame(account.parent,category.parent)
                assertSame(category.parent,note.parent)
                assertTrue("Category must have usable full width",category.width>=200*density)
                assertEquals(account.width,category.width)
                assertEquals(category.width,note.width)
                assertTrue(category.height>=48*density)
                assertTrue(category.top>=account.bottom)
                assertTrue(note.top>=category.bottom)
            }
            assertEquals("原备注",note.text.toString())
            assertTrue(category.performClick())
            val host=card.findViewWithTag<LinearLayout>("category-menu-host")
            assertTrue(host.childCount>0)
            assertNull(field("hide").get(banner))
            assertEquals(Long.MAX_VALUE,field("resultDeadline").getLong(banner))
            assertNull(card.findViewWithTag<View>("category-option:闲置出售"))
            val selected=card.findViewWithTag<View>("category-option:其他")
            assertTrue(selected.isSelected)
            assertTrue(card.findViewWithTag<View>("category-option:宠物").performClick())
            val updated=requireNotNull(app.store.get(original.id))
            assertEquals("宠物",updated.bill.category)
            assertEquals(original.bill.copy(category="宠物"),updated.bill)
            assertEquals(original.note,updated.note)
            assertEquals(original.accountUid,updated.accountUid)
            assertEquals(0,host.childCount)
            assertEquals("分类：宠物",category.text.toString())
            assertNotNull(field("hide").get(banner))
            note.setText("新备注")
            assertEquals("新备注",app.store.get(original.id)?.note)
            assertEquals("宠物",app.store.get(original.id)?.bill?.category)
            note.setText("")
            assertEquals("",app.store.get(original.id)?.note)
        } finally {
            banner.removeNow()
            app.scope.cancel()
            app.store.close()
            base.deleteDatabase("ledger.db")
        }
    }
}
