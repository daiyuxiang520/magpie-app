package com.usemagpie.app

import android.app.Application
import com.usemagpie.app.core.AlarmScheduler
import com.usemagpie.app.core.GatewayService
import com.usemagpie.app.core.KeepAlive
import com.usemagpie.app.core.Settings

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // 预初始化设置（触发 key 生成）
        Settings.get(this)
        if (Settings.get(this).state.value.autoStart) {
            // Android 12+ 后台启动前台服务可能被拒，兜底交给闹钟与 JobScheduler
            try { GatewayService.start(this) } catch (_: Exception) { }
            try { AlarmScheduler.schedule(this) } catch (_: Exception) { }
            KeepAlive.scheduleJob(this)
        }
    }
}
