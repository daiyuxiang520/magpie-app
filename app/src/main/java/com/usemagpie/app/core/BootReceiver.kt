package com.usemagpie.app.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 开机、应用更新、解锁后自动拉起网关。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == Intent.ACTION_USER_PRESENT
        ) {
            val settings = Settings.get(context)
            if (settings.state.value.autoStart) {
                GatewayService.start(context)
                AlarmScheduler.schedule(context)
                KeepAlive.scheduleJob(context)
            }
        }
    }
}
