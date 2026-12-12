package com.dummy.home

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

// After a restart or an app update the phone forgets alarms: put every reminder back.
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Powers.rearm(ctx.applicationContext)
        if (Powers.flag(ctx, "keepAwake", true) && OverlayService.canDraw(ctx)) {
            try { OverlayService.start(ctx.applicationContext) } catch (e: Exception) { }
        }
    }
}
