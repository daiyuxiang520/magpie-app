package com.usemagpie.app.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 开机 / 应用更新 / 解锁后自动拉起网关。
 *
 * 三类广播的代价差别很大，不能一视同仁（旧实现是三个入口都无条件 start + 双重重排）：
 *  - BOOT_COMPLETED / MY_PACKAGE_REPLACED：进程一定是新起的，闹钟与 Job 都需要重建 → 全量拉起。
 *  - USER_PRESENT：**每次解锁都会触发**（一天几十上百次）。进程活着才有广播，而进程活着时
 *    前台服务基本也在跑，此时 start + 重排完全是空转。所以只在「网关确实不在」时才动作，
 *    并加 10 分钟节流，避免反复解锁把闹钟周期不断往后推。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val settings = Settings.get(context)
        if (!settings.state.value.autoStart) return

        when (action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                GatewayService.start(context)
                AlarmScheduler.schedule(context)
                KeepAlive.ensureJob(context)
            }

            Intent.ACTION_USER_PRESENT -> {
                val gm = GatewayManager.get(context)
                if (gm.isProcessAlive()) return
                val now = System.currentTimeMillis()
                if (now - lastUnlockAt < UNLOCK_THROTTLE_MS) return
                lastUnlockAt = now
                // 端口在线但认不出本机 key = 外部实例占用，不当健康、也不盲目重启抢端口
                if (gm.probePanel(300)) {
                    if (gm.panelAcceptsOurKey(300)) return
                    LogBus.emit("[app] 解锁事件：面板端口被外部实例占用（不认本机 key），跳过拉起")
                    return
                }
                LogBus.emit("[app] 解锁事件：网关未运行，拉起")
                GatewayService.start(context)
                AlarmScheduler.schedule(context)
                KeepAlive.ensureJob(context)
            }
        }
    }

    companion object {
        /** 解锁触发的补拉最小间隔，防止长按唤醒/频繁亮屏把重排打满。 */
        private const val UNLOCK_THROTTLE_MS = 10 * 60 * 1000L

        @Volatile private var lastUnlockAt = 0L
    }
}
