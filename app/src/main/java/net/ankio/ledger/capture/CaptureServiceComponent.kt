package net.ankio.ledger.capture

import android.content.ComponentName
import android.content.Context

/** Show and check the same ordinary, user-authorized service that this app declares. */
internal fun captureServiceComponent(context: Context)=
    ComponentName(context, ScreenCaptureService::class.java)
