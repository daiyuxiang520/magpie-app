package com.usemagpie.app.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 定时探活：网关没在跑就拉起，然后安排下一次。 */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val gm = GatewayManager.get(context)
        val running = gm.isProcessAlive() || gm.probePanel(800)
        if (!running) {
            val quick = intent?.action == ACTION_QUICK
            LogBus.emit(if (quick) "[app] 快速补拉：网关未运行，重新拉起" else "[app] 定时探活：网关未运行，重新拉起")
            GatewayService.start(context)
        } else {
            gm.refreshUptime()
        }
        // 无论哪条路径都续上两种兜底
        AlarmScheduler.schedule(context)
        KeepAlive.scheduleJob(context)
    }

    companion object {
        const val ACTION_QUICK = "com.usemagpie.app.QUICK_REVIVE"
    }
}
