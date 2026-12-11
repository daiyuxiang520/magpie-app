package com.usemagpie.app

import android.app.Application
import com.usemagpie.app.core.AlarmScheduler
import com.usemagpie.app.core.GatewayService
import com.usemagpie.app.core.KeepAlive
import com.usemagpie.app.core.LogBus
import com.usemagpie.app.core.Settings

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // 预初始化设置（触发 key 生成）
        Settings.get(this)
        if (Settings.get(this).state.value.autoStart) {
            // Android 12+ 后台启动前台服务可能被拒，兜底交给闹钟与 JobScheduler。
            // 这里必须记日志：静默吞掉过一次，表现就是「开机后网关没起来但没有任何线索」。
            try {
                GatewayService.start(this)
            } catch (e: Exception) {
                LogBus.emit("[app] 开机自启失败（前台服务被拒，交给兜底）: ${e.javaClass.simpleName}: ${e.message}")
            }
            try {
                AlarmScheduler.schedule(this)
            } catch (e: Exception) {
                LogBus.emit("[app] 开机闹钟排程失败（JobScheduler 兜底）: ${e.javaClass.simpleName}: ${e.message}")
            }
            KeepAlive.scheduleJob(this)
        }
    }
}
