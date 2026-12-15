package com.sureshot.paper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restarts trade notifications after the phone reboots, if they were on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val p = Net.prefs(ctx)
        if (p.getBoolean("notify", true) && !p.getString("key", "").isNullOrEmpty()) {
            try { MonitorService.start(ctx) } catch (_: Exception) {}
        }
    }
}
