package com.usemagpie.app

import android.app.Application
import com.usemagpie.app.core.AlarmScheduler
import com.usemagpie.app.core.GatewayService
import com.usemagpie.app.core.KeepAlive
import com.usemagpie.app.core.Settings

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // 只做最轻的事：读一次设置（SharedPreferences 有内存缓存）
        Settings.get(this)

        // 启动网关 + 排闹钟 + 注册 Job 都是 binder / 磁盘操作，放到后台线程，
        // 不要堵住主线程首帧（冷启动 TotalTime 主要花在这里）。
        Thread({
            if (Settings.get(this).state.value.autoStart) {
                // Android 12+ 后台启动前台服务可能被拒，兜底交给闹钟与 JobScheduler
                try { GatewayService.start(this) } catch (_: Exception) { }
                try { AlarmScheduler.schedule(this) } catch (_: Exception) { }
                KeepAlive.scheduleJob(this)
            }
        }, "magpie-boot").start()
    }
}
