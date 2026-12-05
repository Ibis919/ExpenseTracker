package net.ankio.ledger

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import net.ankio.ledger.capture.ScreenCaptureService
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** This check never grants permissions, changes secure settings or reads another app's UI. */
@RunWith(AndroidJUnit4::class)
class CaptureComponentTest {
    @Test fun onlyThePersonalLedgersOwnServiceIsRegistered() {
        val app = ApplicationProvider.getApplicationContext<LedgerApp>()
        val declared = app.packageManager.queryIntentServices(
            Intent(AccessibilityService.SERVICE_INTERFACE).setPackage(app.packageName), 0
        ).single()
        assertEquals(app.packageName, declared.serviceInfo.packageName)
        assertEquals(ScreenCaptureService::class.java.name, declared.serviceInfo.name)
        assertEquals("android.permission.BIND_ACCESSIBILITY_SERVICE", declared.serviceInfo.permission)
        assertEquals("ExpenseTracker · 页面识别", declared.loadLabel(app.packageManager).toString())
    }
}
