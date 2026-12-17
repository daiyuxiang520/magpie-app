package com.usemagpie.app.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.usemagpie.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 快捷设置磁贴：下拉面板一键启停网关，并显示当前状态。
 *
 * 三态：
 *  - `magpie 运行中`：`status.running` 或子进程 isAlive，磁贴点亮；
 *  - `magpie 启动中`：点过启动、进程还没起来（[STARTING_WINDOW_MS] 内），仍然点亮以便再点一次取消；
 *  - `magpie 已停止`：进程不在，磁贴置灰。
 *
 * 副标题（Android 10 / API 29 起，低版本整段跳过）：
 *  - 运行中且有今日用量：`今日 128 次 · 12.3K tok`
 *  - 运行但今天还没有请求：`面板 3430 · 网关 3425`
 *  - 启动中：`正在拉起 · 3~8 秒`，超过 [SLOW_START_MS] 后换成 `启动较慢 · 仍在等`
 *
 * 只在面板展开（onStartListening → onStopListening）期间持有协程和 status 订阅；
 * 面板收起即释放。任何异常都在 onClick 里吃掉并落到日志，磁贴不会把 App 弄崩。
 */
class GatewayTileService : TileService() {

    private enum class Phase { RUNNING, STARTING, STOPPED }

    /** 面板展开期间的协程作用域；面板收起置 null。 */
    private var scope: CoroutineScope? = null
    private var statusJob: Job? = null

    /** 今日统计：增量读 usage.jsonl，只在磁贴可见时读一次，成本极低。 */
    private val stats: RequestStats by lazy { RequestStats(this) }

    @Volatile
    private var snap: RequestStats.Snapshot? = null

    override fun onTileAdded() {
        super.onTileAdded()
        runCatching { updateTile() }
    }

    override fun onStartListening() {
        super.onStartListening()
        runCatching {
            startScope()
            snap = stats.cached()
            updateTile()
            // 面板刚展开：后台补一次增量读，数字跟上最新一轮请求
            refreshStats()
        }
    }

    override fun onStopListening() {
        stopScope()
        super.onStopListening()
    }

    override fun onTileRemoved() {
        stopScope()
        super.onTileRemoved()
    }

    /**
     * 点击磁贴。整体包在 runCatching 里：磁贴可能是「App 从未启动 → 系统单独拉起本组件」
     * 的冷启动路径（Application.onCreate 刚跑完就进来），任何一处意外异常都不应该闪退。
     */
    override fun onClick() {
        super.onClick()
        runCatching {
            startScope()
            val now = SystemClock.elapsedRealtime()
            if (isRunning()) {
                startRequestedAt = 0L
                stopGateway()
            } else {
                // Application.onCreate 在冷启动时可能已经自己发起过一次启动（autoStart=true）。
                // 2 秒内不重复下发，避免一次点击打两发启动。
                if (now - startRequestedAt > START_DEDUP_MS) {
                    startRequestedAt = now
                    val ok = startGateway()
                    if (!ok) {
                        // 三条路都失败：立刻回到「已停止」，并告诉用户怎么办
                        startRequestedAt = 0L
                        toast(getString(R.string.tile_toast_start_failed))
                    }
                }
                // 启动窗口内重复点击不再改动时间戳：避免连点把「启动中」无限续期
            }
            updateTile()
            // 启停都要几秒：几个时间点各刷一次，磁贴跟着真实状态走
            scheduleChecks()
        }.onFailure { e ->
            LogBus.emit("[app] 磁贴点击失败: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    // ------------------------------------------------------------------
    // 启停
    // ------------------------------------------------------------------

    /**
     * 启动网关。目标服务是前台服务，Android 12+ 从后台调 startForegroundService 可能被
     * ForegroundServiceStartNotAllowedException 拦下；[GatewayService.start] 内部把异常吞掉了，
     * 磁贴这里拿不到结果，所以自己下发 intent，按 FGS → startService → 直起子进程 三级降级。
     */
    private fun startGateway(): Boolean {
        val i = Intent(this, GatewayService::class.java)
        val fgsOk = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
        }.isSuccess
        if (fgsOk) return true

        LogBus.emit("[app] 磁贴：startForegroundService 被拦，降级 startService")
        val svcOk = runCatching { startService(i) }.isSuccess
        if (svcOk) return true

        // 最后一档：直接把子进程拉起来（没有前台服务护着，可能被系统回收，但至少能用；
        // 闹钟与 JobScheduler 会在一轮内补上前台服务）。
        // ⚠️ 这里会 fork ~100MB 的网关二进制（ProcessBuilder.start），绝不能跑在磁贴点击的
        // 主线程上，否则一次点击就可能卡住甚至 ANR。丢到低优先级后台线程，结果回主线程处理。
        LogBus.emit("[app] 磁贴：前台服务起不来，后台线程直接拉起网关子进程")
        val app = applicationContext
        Thread({
            val ok = runCatching { GatewayManager.get(app).start() }.getOrDefault(false)
            if (!ok) {
                LogBus.emit("[app] 磁贴：后台直接拉起网关失败")
                Handler(Looper.getMainLooper()).post {
                    startRequestedAt = 0L
                    toast(getString(R.string.tile_toast_start_failed))
                    runCatching { updateTile() }
                }
            }
        }, "magpie-tile-start").apply { priority = Thread.MIN_PRIORITY }.start()
        // 已经发起「最后一档」尝试：返回 true，失败结果由上面的主线程回调呈现。
        return true
    }

    /**
     * 停止网关：`GatewayService.stop` 走 startService，后台被拦时退化到
     * startForegroundService(ACTION_STOP)（用户亲手点磁贴，属于允许的场景）。
     */
    private fun stopGateway() {
        val i = Intent(this, GatewayService::class.java).setAction(GatewayService.ACTION_STOP)
        val ok = runCatching { GatewayService.stop(this) }.isSuccess
        if (!ok) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
            }
        }
    }

    // ------------------------------------------------------------------
    // 状态
    // ------------------------------------------------------------------

    private fun isRunning(): Boolean {
        val gm = GatewayManager.get(this)
        return gm.status.value.running || runCatching { gm.isProcessAlive() }.getOrDefault(false)
    }

    private fun startingElapsedMs(): Long =
        if (startRequestedAt == 0L) Long.MAX_VALUE else SystemClock.elapsedRealtime() - startRequestedAt

    private fun currentPhase(): Phase = when {
        isRunning() -> Phase.RUNNING
        startingElapsedMs() < STARTING_WINDOW_MS -> Phase.STARTING
        else -> Phase.STOPPED
    }

    /** 面板开着时，在几个时间点刷新一次，让 label/subtitle 追上真实状态。 */
    private fun scheduleChecks() {
        val s = scope ?: return
        s.launch {
            for (at in CHECK_POINTS_MS) {
                delay(at)
                updateTile()
                if (currentPhase() != Phase.STARTING) break
            }
            refreshStats()
        }
    }

    private fun refreshStats() {
        val s = scope ?: return
        s.launch {
            val fresh = runCatching { stats.read() }.getOrNull()
            if (fresh != null) snap = fresh
            updateTile()
        }
    }

    // ------------------------------------------------------------------
    // 渲染
    // ------------------------------------------------------------------

    private fun updateTile() {
        val tile = qsTile ?: return
        val phase = currentPhase()
        val st = Settings.get(this).state.value

        tile.label = when (phase) {
            Phase.RUNNING -> getString(R.string.tile_label_running)
            Phase.STARTING -> getString(R.string.tile_label_starting)
            Phase.STOPPED -> getString(R.string.tile_label_stopped)
        }
        tile.state = when (phase) {
            // 启动中也点亮：用户可能想再点一次把它停掉
            Phase.RUNNING, Phase.STARTING -> Tile.STATE_ACTIVE
            Phase.STOPPED -> Tile.STATE_INACTIVE
        }
        // Tile.setSubtitle 仅 API 29+：低版本整段跳过（不是 no-op 调用，避免 NoSuchMethodError）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { tile.subtitle = subtitleFor(phase, st) }
        }
        runCatching { tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_magpie) }
        runCatching { tile.updateTile() }
    }

    private fun subtitleFor(phase: Phase, s: Settings.Snapshot): String {
        val ports = getString(R.string.tile_sub_ports, s.panelPort, s.gatewayPort)
        val today = snap
        return when {
            phase == Phase.STARTING ->
                if (startingElapsedMs() >= SLOW_START_MS) getString(R.string.tile_sub_starting_slow)
                else getString(R.string.tile_sub_starting)
            phase == Phase.RUNNING && today != null && today.req > 0L -> getString(
                R.string.tile_sub_today,
                today.req,
                RequestStats.fmtTok(today.inTok + today.outTok),
            )
            else -> ports
        }
    }

    private fun toast(msg: String) {
        runCatching { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
    }

    // ------------------------------------------------------------------
    // 生命周期
    // ------------------------------------------------------------------

    private fun startScope() {
        if (scope != null) return
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = s
        // 同进程内状态一变（看门狗重启、用户在 App 里停掉）磁贴立刻跟上
        statusJob = s.launch {
            GatewayManager.get(this@GatewayTileService).status.collect { updateTile() }
        }
    }

    private fun stopScope() {
        statusJob = null
        scope?.cancel()
        scope = null
    }

    companion object {
        /** 点过启动后多久内算「启动中」。冷启动要 exec 101MB 网关二进制，放宽到 25s。 */
        private const val STARTING_WINDOW_MS = 25_000L

        /** 超过这个时间还没起来，副标题换成「启动较慢」，避免和正常 3~8 秒混淆。 */
        private const val SLOW_START_MS = 8_000L

        /** 冷启动时 Application.onCreate 可能已发起启动，2 秒内不重复下发。 */
        private const val START_DEDUP_MS = 2_000L

        /** 面板展开期间的状态复核时间点（ms）。 */
        private val CHECK_POINTS_MS = longArrayOf(1_500L, 3_000L, 6_000L, 10_000L, 16_000L, 23_000L)

        /** 最近一次从磁贴点「启动」的时刻（elapsedRealtime），用来判「启动中」。 */
        @Volatile
        var startRequestedAt: Long = 0L

        /**
         * 让系统重新绑定磁贴、触发一次 onStartListening（即刷新 label/subtitle）。
         * 供「App 内启停网关」的调用方使用：`GatewayTileService.requestRefresh(context)`。
         * API 24+ 可用，个别 ROM 上是 no-op，调用失败也不影响业务。
         */
        fun requestRefresh(context: Context) {
            runCatching {
                TileService.requestListeningState(
                    context,
                    ComponentName(context, GatewayTileService::class.java),
                )
            }
        }
    }
}
