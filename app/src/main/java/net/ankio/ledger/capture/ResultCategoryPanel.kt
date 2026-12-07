package net.ankio.ledger.capture

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import net.ankio.ledger.ui.MintScrollFrame

/** Category choices expand inside the successful result's existing window. */
internal class ResultCategoryPanel(private val context:Context) {
    private var root:LinearLayout?=null
    private var menu:View?=null
    private var onClose:(()->Unit)?=null
    val showing get()=menu!=null

    fun show(categories:List<String>,selected:String,bar:LinearLayout,choose:(String)->String?,closed:()->Unit):Boolean {
        close(false)
        val colors=ResultColors(context)
        val target=bar.findViewWithTag<LinearLayout>("category-menu-host")?:return false
        if(android.animation.ValueAnimator.areAnimatorsEnabled())android.transition.TransitionManager.beginDelayedTransition(bar.parent as android.view.ViewGroup,android.transition.AutoTransition().apply {duration=200})
        val options=LinearLayout(context).apply {orientation=LinearLayout.VERTICAL;background=colors.background(colors.surface,18)}
        categories.forEach { category ->
            val chosen=category==selected
            val button=LinearLayout(context).apply {
                orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;minimumHeight=colors.dp(40)
                isFocusable=true;isClickable=true;isSelected=chosen
                background=colors.ripple(if(chosen)android.graphics.drawable.InsetDrawable(colors.background(if(colors.dark)0xff36594f.toInt() else 0xffe4f6ef.toInt(),12),0,colors.dp(2),0,colors.dp(2)) else null)
                setPadding(colors.dp(8),0,colors.dp(8),0);tag="category-option:$category"
                contentDescription=category+if(chosen)"，当前分类" else ""
                setOnClickListener {
                    if(root!==bar)return@setOnClickListener
                    val problem=choose(category)
                    if(problem==null)close() else announceForAccessibility(problem)
                }
            }
            button.addView(colors.text(category,13,chosen),LinearLayout.LayoutParams(0,-2,1f))
            button.addView(View(context).apply {background=if(chosen)colors.symbol("check") else null;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},
                LinearLayout.LayoutParams(colors.dp(16),colors.dp(16)))
            options.addView(button,LinearLayout.LayoutParams(-1,-2))
        }
        val list=MintScrollFrame(context).apply {viewport.addView(options);viewport.tag="category-menu-scroll"}
        val maxHeight=(context.resources.displayMetrics.heightPixels-colors.dp(360)).coerceAtLeast(colors.dp(80)).coerceAtMost(colors.dp(124))
        options.measure(View.MeasureSpec.makeMeasureSpec((bar.width-bar.paddingLeft-bar.paddingRight).coerceAtLeast(colors.dp(180)),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
        target.addView(list,LinearLayout.LayoutParams(-1,options.measuredHeight.coerceAtMost(maxHeight)))
        root=bar;menu=list;onClose=closed
        return true
    }

    fun close(notify:Boolean=true) {
        val callback=onClose;onClose=null
        if(notify && android.animation.ValueAnimator.areAnimatorsEnabled())(root?.parent as? android.view.ViewGroup)?.let {android.transition.TransitionManager.beginDelayedTransition(it,android.transition.AutoTransition().apply {duration=200})}
        menu?.let {(it.parent as? android.view.ViewGroup)?.removeView(it)};menu=null;root=null
        if(notify)callback?.invoke()
    }
}
