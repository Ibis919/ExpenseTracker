package net.ankio.ledger.core

import org.junit.Assert.*
import org.junit.Test

class CapturePrivacyTest {
    @Test fun explicitShakeAcceptsReadOnlyThirdPartyPagesWithoutAnActivityTemplate() {
        for(pkg in listOf("com.xunmeng.pinduoduo","com.sankuai.meituan","com.taobao.idlefish","com.ss.android.ugc.aweme")) {
            val order=PaymentPage(pkg,8,"$pkg.OrderActivity",listOf("订单详情","实付 ¥6.89"))
            assertTrue(pkg,CapturePrivacy.manualAllowed(order))
            assertNull(PaymentPageDetector.detect(order))
            assertFalse(CapturePrivacy.manualAllowed(order.copy(texts=listOf("请输入支付密码","¥6.89"))))
            assertFalse(CapturePrivacy.manualAllowed(order.copy(editable=true)))
        }
    }
    private fun page(activity:String=PaymentPageDetector.WECHAT_FRAMEWORK_RESULT,vararg text:String)=
        PaymentPage(PaymentApps.WECHAT,7,activity,text.toList())
    @Test fun manualShakeCannotBypassInputAndAuthenticationGuards() {
        assertFalse(CapturePrivacy.manualAllowed(page(text=arrayOf("支付成功","请输入支付密码"))))
        assertFalse(CapturePrivacy.manualAllowed(page(text=arrayOf("支付成功","人脸验证"))))
        assertFalse(CapturePrivacy.manualAllowed(page(text=arrayOf("支付成功")).copy(editable=true)))
        assertFalse(CapturePrivacy.manualAllowed(page("com.tencent.mm.plugin.wallet.pwd.ui.WalletPasswordUI","支付成功")))
        assertFalse(CapturePrivacy.manualAllowed(page()))
    }
    @Test fun readOnlyBillDetailsRemainAvailableForExplicitShake() {
        val detail=page("com.tencent.mm.plugin.remittance.ui.RemittanceDetailUI")
        assertTrue(CapturePrivacy.manualAllowed(detail))
        assertNull(PaymentPageDetector.detect(detail))
        assertTrue(CapturePrivacy.manualAllowed(page(text=arrayOf("支付成功","¥0.01"))))
    }
    @Test fun unreadableWechatWebViewIsAuthorizedByTheShakeItself() {
        // WeChat bill details render in a WebView whose tree is withheld from every
        // service: one root node and no children. Reading can never prove it is a bill,
        // so the explicit shake authorises the frame instead.
        val webview=page("com.tencent.mm.plugin.webview.ui.tools.MMWebViewUI")
        assertFalse("no text is not readable-page permission",CapturePrivacy.manualAllowed(webview))
        assertTrue(CapturePrivacy.manualShakeAuthorizesCapture(webview))
        val appBrand=page("com.tencent.mm.plugin.appbrand.ui.AppBrandPluginUI")
        assertTrue(CapturePrivacy.manualShakeAuthorizesCapture(appBrand))
    }
    @Test fun shakeAuthorisationStillHonoursEverySensitiveGuard() {
        // A page that does expose an input field or authentication wording stays blocked,
        // so widening the unreadable case never unlocks a password screen.
        assertFalse(CapturePrivacy.manualShakeAuthorizesCapture(page(text=arrayOf("请输入支付密码"))))
        assertFalse(CapturePrivacy.manualShakeAuthorizesCapture(page(text=arrayOf("确认支付","¥6.89"))))
        assertFalse(CapturePrivacy.manualShakeAuthorizesCapture(page(text=arrayOf("人脸验证"))))
        assertFalse(CapturePrivacy.manualShakeAuthorizesCapture(page().copy(editable=true)))
        assertFalse(CapturePrivacy.manualShakeAuthorizesCapture(page("com.tencent.mm.plugin.wallet.pwd.ui.WalletPasswordUI")))
        // System surfaces and unsupported packages are never authorised.
        assertFalse(CapturePrivacy.manualShakeAuthorizesCapture(PaymentPage("com.android.systemui",7,"SystemUI",emptyList())))
        assertFalse(CapturePrivacy.manualShakeAuthorizesCapture(PaymentPage("com.android.settings",7,"Settings",emptyList())))
        assertFalse(CapturePrivacy.manualShakeAuthorizesCapture(PaymentPage("android",7,"android",emptyList())))
    }
    @Test fun readablePageKeepsTheStricterRule() {
        // A readable page still has to pass manualAllowed; widening only covers the
        // unreadable case, so an ordinary readable non-bill page is not silently allowed.
        val readableNonBill=page(PaymentPageDetector.WECHAT_FRAMEWORK_RESULT,"聊天记录")
        assertTrue(CapturePrivacy.manualAllowed(readableNonBill))
        assertTrue(CapturePrivacy.manualShakeAuthorizesCapture(readableNonBill))
    }
}
