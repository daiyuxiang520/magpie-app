package com.usemagpie.app.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 定时探活。核心原则：**前台服务还活着时，这次唤醒就是纯浪费** —— 服务内的看门狗
 * （响应优先 15s / 省电 30s）已经在查子进程，闹钟再做 probe/重启是重复劳动，而且在 Doze 下
 * 把系统从 suspend 里拽起来一次。注意：本类的探活已改为 goAsync + 后台线程，不在主线程阻塞。
 *
 * 现在的分支（按优先级）：
 *  1) ACTION_QUICK（一次性补拉，onTaskRemoved / onDestroy 触发）：才真正做 revive。
 *  2) 服务活着（GatewayManager 里有活着的子进程句柄＝同进程的 GatewayService 在跑）：
 *     不 probe、不重启、不动 JobScheduler，只把下一次闹钟按档位续上。
 *  3) 进程被系统重建过（句柄为 null）但网关子进程还占着面板端口：只 refreshUptime + 续闹钟，
 *     不重复拉起（否则会 spawn 第二个网关抢端口）。
 *  4) 真死了：拉起服务 + 续闹钟；JobScheduler 由 ensureJob 幂等补齐，不再每轮重排。
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        // 用户主动停止后，残留的旧闹钟不应再拉起网关（跨进程持久化标记，见 KeepAlive）。
        // 这条守卫在 goAsync 之前快速判完，连后台线程都不用起。
        if (KeepAlive.isUserStopped(context)) {
            LogBus.emit("[app] 定时探活：用户已主动停止网关，跳过")
            return
        }
        val quick = intent?.action == ACTION_QUICK
        val app = context.applicationContext
        // 探活里有回环 socket / HTTP（最坏几秒）。全部丢到后台线程，主线程只负责
        // 拿 goAsync 的 PendingResult 就返回；无论哪个分支都必须 finish()，否则
        // 系统会判定广播未处理完（10s 内不 finish → ANR / 进程被回收）。
        val pending = goAsync()
        Thread({
            try {
                handleRevive(app, quick)
            } catch (e: Exception) {
                // 探活/拉起中的任何异常都不能让广播进程崩；留痕便于排查。
                LogBus.emit("[app] 定时探活异常: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                runCatching { pending.finish() }
            }
        }, "magpie-alarm-revive").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /** 真正的探活/拉起/续闹钟逻辑（后台线程执行）。语义与原主线程版本逐分支一致。 */
    private fun handleRevive(context: Context, quick: Boolean) {
        val gm = GatewayManager.get(context)

        if (quick) {
            if (gm.isProcessAlive()) {
                gm.refreshUptime()
                AlarmScheduler.schedule(context)
                return
            }
            // 端口在线且认我们的 key 才算健康；被外部 magpie 占用（不认本机 key）不当健康，
            // 避免每次开机新 key 的旧 URL 失效还被误判为「网关正常」。
            if (gm.probePanel(PROBE_MS) && gm.panelKeyStatus(PROBE_MS) != GatewayManager.KeyProbe.REJECTED) {
                gm.refreshUptime()
                AlarmScheduler.schedule(context)
                return
            }
            if (gm.probePanel(PROBE_MS)) {
                LogBus.emit("[app] 快速补拉：端口被外部实例占用（不认本机 key），无法接管")
            }
            LogBus.emit("[app] 快速补拉：网关未运行，重新拉起")
            GatewayService.start(context)
            AlarmScheduler.schedule(context)
            KeepAlive.ensureJob(context)
            return
        }

        // 2) 服务活着 —— 冗余唤醒，什么都不做，只续下一次。
        if (gm.isProcessAlive()) {
            AlarmScheduler.schedule(context)
            return
        }

        // 3) 句柄丢了但网关可能还在（App 进程被杀后子进程常继续持端口），先探一下。
        //    必须「端口在线 且 认本机 key」才算健康：外部 magpie 占端口时不认我们的 key，
        //    若在这里当作健康，就会掩盖「开机后 URL 变化」的根因（外部实例每次换新 key）。
        if (gm.probePanel(PROBE_MS)) {
            if (gm.panelKeyStatus(PROBE_MS) != GatewayManager.KeyProbe.REJECTED) {
                gm.refreshUptime()
                AlarmScheduler.schedule(context)
                return
            }
            // 端口被外来实例占用：抢不到端口，盲目 start 只会失败；明确告警交用户处理。
            LogBus.emit("[app] 定时探活：面板端口被外部 magpie 占用（不认本机 key），请关闭其自启后重启本 App")
            AlarmScheduler.schedule(context)
            return
        }

        // 4) 真死了。
        LogBus.emit("[app] 定时探活：网关未运行，重新拉起")
        GatewayService.start(context)
        AlarmScheduler.schedule(context)
        KeepAlive.ensureJob(context)
    }

    companion object {
        const val ACTION_QUICK = "com.usemagpie.app.QUICK_REVIVE"
        /** 回环 connect 到已监听端口是毫秒级；只有端口黑洞才会吃满超时。 */
        private const val PROBE_MS = 400
    }
}
