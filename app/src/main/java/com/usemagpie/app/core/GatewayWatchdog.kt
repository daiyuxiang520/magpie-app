package com.usemagpie.app.core

import android.os.Handler
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * GatewayService 的看门狗 / 状态采样 / 启动后 key 校验自愈职责。
 *
 * 从 GatewayService 拆出，所有状态与阈值逐字保留；通过 [Host] 访问宿主的服务与通知器，
 * 保持行为不变（延迟 tick、退避、去抖、IO 线程 fork 全部一致）。
 */
class GatewayWatchdog(
    private val handler: Handler,
    private val host: Host,
) {
    interface Host {
        fun gm(): GatewayManager
        fun stats(): RequestStats
        fun limitWatcher(): LimitWatcher
        fun notifier(): GatewayNotifier
        fun isUserStopped(): Boolean
        fun isDestroyed(): Boolean
        fun isStarting(): AtomicBoolean
        fun ioLaunch(block: suspend () -> Unit)
        fun appContext(): android.content.Context
        fun onSampleReady(st: GatewayStatus, portUp: Boolean, snap: RequestStats.Snapshot?)
        fun watchdogIntervalMs(): Long
        fun startedAtMs(): Long
        fun setStartedAtMs(v: Long)
        fun postDelayedWatchdog(delayMs: Long)
        fun removeWatchdogCallbacks()
        fun requestRefresh()
        fun ensureOverlay()
    }

    /** 是否正有一次「fork 网关进程」在路上：start() 是同步重活，统一丢 IO 线程并去重。 */
    private val starting: AtomicBoolean = host.isStarting()
    private var lastPortOkAt = 0L
    /** 上次因「长时间无响应」记录提示的时刻，做 10 分钟去抖。 */
    private var lastUnresponsiveRestartAt = 0L

    // ---- 自愈退避状态（都在主线程读写）----
    /** 连续启动失败次数；0 = 当前无连续失败。 */
    private var consecutiveFailures = 0
    /** 最近一次发现进程退出 / 启动失败的时刻（elapsedRealtime），用于计算退避窗口。 */
    private var lastDeadAt = 0L

    // ---- 启动后 webKey 校验/一次性自愈 ----
    /** 本轮启动是否已确认「面板认当前 key」。 */
    @Volatile private var keyCheckDone = false
    /** 本轮启动已尝试重启让 MAGPIE_WEB_KEY 生效的次数。 */
    private var keyHealAttempts = 0
    /** 上次触发 key 自愈重启的时刻（wall clock），做间隔去抖。 */
    private var lastKeyHealAt = 0L
    /** 已放弃自愈时只提示一次，避免刷屏。 */
    private var keyHealGaveUp = false

    /** 上次「外来 magpie 占端口」告警时刻（elapsedRealtime），10 分钟去抖防刷屏。 */
    private var lastForeignWarnAt = 0L

    private val refreshing = AtomicBoolean(false)

    fun resetBackoff() {
        consecutiveFailures = 0
        lastDeadAt = 0L
    }

    fun resetKeyVerification() {
        keyCheckDone = false
        keyHealAttempts = 0
        lastKeyHealAt = 0L
        keyHealGaveUp = false
    }

    fun markStarted() {
        host.setStartedAtMs(System.currentTimeMillis())
        lastPortOkAt = SystemClock.elapsedRealtime()
    }

    fun markPortOk() { lastPortOkAt = SystemClock.elapsedRealtime() }
    fun portOkAt(): Long = lastPortOkAt
    fun failures(): Int = consecutiveFailures

    private fun watchdogIntervalMs(): Long = host.watchdogIntervalMs()

    val watchdog = object : Runnable {
        override fun run() {
            if (host.isUserStopped() || host.isDestroyed()) return
            // 常驻悬浮图标：让进程被系统判为「可见」，不会被后台冻结。
            host.ensureOverlay()
            // 周期自愈：ColorOS 会时不时把 cached_apps_freezer 改回 device_default；
            // 已授权 WRITE_SECURE_SETTINGS 时自动关掉，否则静默跳过。
            KeepAlive.autoFreezerOff(host.appContext())
            val now = SystemClock.elapsedRealtime()
            val alive = host.gm().isProcessAlive()

            if (alive) {
                // 进程活着：稳定跑满 STABLE_MS 就把之前的连续失败计数清零。
                if (lastDeadAt > 0L && now - lastDeadAt >= STABLE_MS) {
                    if (consecutiveFailures > 0) {
                        LogBus.emit("[app] 自愈重置：连续稳定运行 ${STABLE_MS / 1000}s，清除失败计数（原 $consecutiveFailures 次）")
                    }
                    consecutiveFailures = 0
                    lastDeadAt = 0L
                    host.notifier().setPhase(host.notifier().currentPhase(), null)
                }
                if (host.gm().webKeyChanged()) {
                    // 面板 key 被重置过：进程还活着但认的是旧 key，重启使新 key 生效
                    host.gm().ensureWebKeyApplied()
                } else {
                    host.gm().refreshUptime()
                }
                // 【稳定性修复】不再因「探测不到」自动重启网关。
                // 这里仅低频留痕便于诊断，绝不动作。
                val nowU = SystemClock.elapsedRealtime()
                if (lastPortOkAt == 0L) lastPortOkAt = nowU
                val ranFor = if (host.startedAtMs() > 0L) System.currentTimeMillis() - host.startedAtMs() else Long.MAX_VALUE
                if (nowU - lastPortOkAt > UNRESPONSIVE_MS &&
                    ranFor > UNRESPONSIVE_MS &&
                    nowU - lastUnresponsiveRestartAt > UNRESPONSIVE_RESTART_GAP
                ) {
                    LogBus.emit("[app] 提示：面板已 ${(nowU - lastPortOkAt) / 1000}s 未探活（不再自动重启，避免误杀健康网关）")
                    lastUnresponsiveRestartAt = nowU
                    lastPortOkAt = nowU
                }
                handler.postDelayed(this, watchdogIntervalMs())
                host.requestRefresh()
                return
            }

            // 进程死了：首次发现立即尝试恢复；之后按退避窗口节流，避免崩溃循环风暴。
            val firstDetection = lastDeadAt == 0L
            if (firstDetection) lastDeadAt = now
            val delay = if (firstDetection) 0L else GatewayCommon.backoffMs(consecutiveFailures, WATCHDOG_MS, MAX_BACKOFF_MS)
            val waited = now - lastDeadAt
            if (waited < delay) {
                val reason = host.gm().status.value.lastError ?: "网关进程已退出"
                val left = (delay - waited) / 1000
                LogBus.emit("[app] 看门狗：进程已退出（连续失败 $consecutiveFailures 次，$reason），退避中还需 ${left}s")
                host.notifier().setPhase(GatewayPhase.ERROR, "$reason · ${left}s 后重试")
            } else {
                val reason = host.gm().status.value.lastError ?: "网关进程已退出"
                consecutiveFailures++
                lastDeadAt = now // 重启失败后从本轮重新起算退避窗口
                // 真正的 start() 会 fork ~100MB 的 native 进程，是同步重活：放 IO 线程，
                // 别卡主线程（卡主线程易被判 ANR、也更可能被 ROM 直接杀）。
                if (starting.compareAndSet(false, true)) {
                    host.notifier().setPhase(GatewayPhase.STARTING, null)
                    host.ioLaunch {
                        val ok = runCatching { host.gm().start() }.getOrDefault(false)
                        handler.post {
                            starting.set(false)
                            // 启动期间用户按了停止 / 服务已销毁：立刻收掉刚 fork 出来的进程，
                            // 否则会留下一个没有前台通知、也没人管理的「孤儿网关」。
                            if (host.isUserStopped() || host.isDestroyed()) {
                                LogBus.emit("[app] 启动完成时服务已停止，回收本次拉起的网关进程")
                                runCatching { host.gm().stop() }
                            } else if (ok) {
                                markStarted()
                                resetKeyVerification()
                                LogBus.emit("[app] 看门狗：网关已重启（第 $consecutiveFailures 次自愈，原因：$reason）")
                                host.notifier().setPhase(GatewayPhase.STARTING, null)
                            } else {
                                val err = host.gm().status.value.lastError ?: reason
                                LogBus.emit("[app] 看门狗：重启失败（第 $consecutiveFailures 次，原因：$err）")
                                host.notifier().setPhase(GatewayPhase.ERROR, err)
                            }
                            host.requestRefresh()
                        }
                    }
                }
            }
            host.requestRefresh()
            handler.postDelayed(this, watchdogIntervalMs())
        }
    }

    /**
     * 进程异常退出回调（GatewayManager 在 IO 线程调用）：把下一次看门狗 tick 提前到 ~1s 后。
     * userStopped 时忽略；主动 stop/restart 不会触发此回调。
     */
    val onGatewayExit: (Int) -> Unit = { code ->
        handler.post {
            if (!host.isUserStopped() && !host.isDestroyed()) {
                LogBus.emit("[app] 收到进程退出事件（code=$code），提前触发看门狗恢复")
                host.removeWatchdogCallbacks()
                host.postDelayedWatchdog(FAST_REVIVE_DELAY_MS)
            }
        }
    }

    /** 状态采样：探测端口 + 增量读 usage，全部在 IO 线程。 */
    fun requestRefresh() {
        if (host.isUserStopped()) return
        if (!refreshing.compareAndSet(false, true)) return
        host.ioLaunch {
            try {
                val gm = host.gm()
                val st = gm.status.value
                val panel = if (st.running) gm.probePanel(PROBE_MS) else false
                val gw = if (st.running && !panel) gm.probeGateway(PROBE_MS) else false
                var keyProbe: GatewayManager.KeyProbe? = null
                if (st.running && panel && !keyCheckDone) {
                    keyProbe = gm.panelKeyStatus(PROBE_MS)
                }
                val snap = runCatching { host.stats().read() }.getOrNull()
                runCatching { host.limitWatcher().check(snap) }
                runCatching { QuotaWatcher.get(host.appContext()).check() }
                // 外来实例检测：端口有人监听、但不是我们的子进程、且不认本机面板 key
                if (!gm.isProcessAlive() && gm.probePanel(PROBE_MS) &&
                    gm.panelKeyStatus(PROBE_MS) == GatewayManager.KeyProbe.REJECTED
                ) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastForeignWarnAt > FOREIGN_WARN_GAP_MS) {
                        lastForeignWarnAt = now
                        LogBus.emit("[app] 面板端口被外部 magpie 占用且不认本机 key：旧 URL 每次开机会失效。关闭 Termux:Boot 等自启 magpie，或在设置里重置面板 key")
                    }
                }
                handler.post { host.onSampleReady(st, panel || gw, snap) }
                keyProbe?.let { p -> handler.post { onKeyProbeResult(p) } }
            } catch (e: Exception) {
                // 采样失败不能静默：通知栏会一直停在旧数据，没有这条日志就无从判断。
                LogBus.emit("[app] 状态采样失败: ${e.javaClass.simpleName}: ${e.message}")
                refreshing.set(false)
            }
        }
    }

    /** 释放 refreshing 标志（applyState 结束时调用）。 */
    fun finishSample() { refreshing.set(false) }

    /**
     * 启动后一次性 key 校验（主线程决策，探测结果由 IO 线程传入）。
     */
    private fun onKeyProbeResult(probe: GatewayManager.KeyProbe) {
        if (keyCheckDone || host.isDestroyed() || host.isUserStopped()) return
        if (host.startedAtMs() <= 0L) return
        val wall = System.currentTimeMillis()
        if (wall - host.startedAtMs() < KEY_VERIFY_GRACE_MS) return
        if (!host.gm().isProcessAlive()) return
        when (probe) {
            GatewayManager.KeyProbe.ACCEPTED -> { keyCheckDone = true; return }
            GatewayManager.KeyProbe.UNKNOWN -> return
            GatewayManager.KeyProbe.REJECTED -> { /* 继续自愈流程 */ }
        }
        if (host.gm().webKeyChanged()) return
        if (keyHealAttempts >= KEY_HEAL_MAX) {
            if (!keyHealGaveUp) {
                keyHealGaveUp = true
                LogBus.emit("[app] 启动后校验：重启 $KEY_HEAL_MAX 次后面板仍不认当前 key，停止自愈（请查看日志或在设置里重置 key）")
            }
            keyCheckDone = true
            return
        }
        if (wall - lastKeyHealAt < KEY_HEAL_GAP_MS) return
        keyHealAttempts++
        lastKeyHealAt = wall
        LogBus.emit("[app] 启动后校验：进程活着但面板不认当前 key，重启一次使 MAGPIE_WEB_KEY 生效（第 $keyHealAttempts 次）")
        host.gm().restartAsync()
    }

    /** 通知阶段判定（纯函数包装，便于统一来自 GatewayCommon）。 */
    fun decidePhase(
        st: GatewayStatus,
        portUp: Boolean,
        userStopped: Boolean,
        sinceStartMs: Long,
    ): Pair<GatewayPhase, String?> = GatewayCommon.decidePhase(
        running = st.running,
        portUp = portUp,
        userStopped = userStopped,
        lastError = st.lastError,
        sinceStartMs = sinceStartMs,
        startingGraceMs = STARTING_GRACE_MS,
    )

    companion object {
        const val WATCHDOG_MS = 30_000L
        const val WATCHDOG_RESPONSIVE_MS = 15_000L
        const val FAST_REVIVE_DELAY_MS = 1_000L
        const val KEY_VERIFY_GRACE_MS = 8_000L
        const val KEY_HEAL_GAP_MS = 20_000L
        const val KEY_HEAL_MAX = 2
        const val PROBE_MS = 700
        const val STARTING_GRACE_MS = 30_000L
        const val STABLE_MS = 2 * 60_000L
        const val MAX_BACKOFF_MS = 120_000L
        const val FOREIGN_WARN_GAP_MS = 10 * 60_000L
        const val UNRESPONSIVE_MS = 5 * 60_000L
        const val UNRESPONSIVE_RESTART_GAP = 10 * 60_000L
    }
}
