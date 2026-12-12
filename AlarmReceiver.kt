package com.dummy.home

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

// An alarm time has come: show the reminder / ring / morning brief.
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getLongExtra("id", 0L)
        if (id == 0L) return
        val pending = goAsync()
        try { Powers.fire(ctx.applicationContext, id) } finally { pending.finish() }
    }
}
