package com.usemagpie.app

import android.app.Application
import com.usemagpie.app.core.AlarmScheduler
import com.usemagpie.app.core.AppStrings
import com.usemagpie.app.core.CrashCatcher
import com.usemagpie.app.core.GatewayService
import com.usemagpie.app.core.KeepAlive
import com.usemagpie.app.core.LogBus
import com.usemagpie.app.core.Settings

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // 先装崩溃兜底：越早越好，后面任何初始化崩了都能在 filesDir/crash/last.txt 留下现场。
        CrashCatcher.install(this)
        // 日志落盘（外部私有目录）：进程被杀后仍能从文件里看到现场，便于排查后台失效。
        runCatching {
            LogBus.initFileSink(java.io.File(getExternalFilesDir(null) ?: filesDir, "magpie-app.log"))
        }
        // i18n 兜底：非 @Composable 作用域（回调/纯函数/VM）取串用 AppStrings.g(...)
        AppStrings.init(this)
        // 上次异常退出的现场：归档成 crash/reported-*.txt，并记一行到日志屏。
        CrashCatcher.consumeNotice(this)?.let { LogBus.emit("[app] $it") }
        // 预初始化设置（触发 key 生成）
        Settings.get(this)
        // 若已授权 WRITE_SECURE_SETTINGS：每次启动自动关掉 ColorOS 冻结器（系统会时不时改回去）。
        KeepAlive.autoFreezerOff(this)
        if (Settings.get(this).state.value.autoStart) {
            // 网关启动里要 ProcessBuilder.start() fork 那个近 100MB 的二进制，是同步的重活；
            // 放在 onCreate 主线程上会直接拖慢冷启动首帧。这里丢到低优先级的后台线程，
            // 界面先出来，网关随后拉起（首页轮询会发现它已在跑）。
            Thread({
                try {
                    GatewayService.start(this)
                } catch (e: Exception) {
                    // 静默吞掉过一次，表现就是「开机后网关没起来但没有任何线索」，必须留痕。
                    LogBus.emit("[app] 开机自启失败（前台服务被拒，交给兜底）: ${e.javaClass.simpleName}: ${e.message}")
                }
            }, "magpie-autostart").apply { priority = Thread.MIN_PRIORITY }.start()
            try {
                AlarmScheduler.schedule(this)
            } catch (e: Exception) {
                LogBus.emit("[app] 开机闹钟排程失败（JobScheduler 兜底）: ${e.javaClass.simpleName}: ${e.message}")
            }
            KeepAlive.scheduleJob(this)
        }
    }

    // 【内存修复 P0】内存压力回调：UI 隐藏/后台/内存紧张时主动销毁常驻 WebView（约 100–200MB）。
    // 避免被动等 ColorOS o-stop/LMK 把整进程杀；destroyNow 内部会切主线程执行，安全。
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            try { com.usemagpie.app.ui.panel.PanelWebHolder.destroyNow() } catch (_: Throwable) {}
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        try { com.usemagpie.app.ui.panel.PanelWebHolder.destroyNow() } catch (_: Throwable) {}
    }
}
