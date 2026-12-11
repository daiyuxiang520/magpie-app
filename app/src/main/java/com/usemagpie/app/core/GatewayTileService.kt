package com.usemagpie.app.core

import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.SystemClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.usemagpie.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 快捷设置磁贴：下拉通知栏的快捷面板里一键启停网关，并显示当前状态。
 *
 * 三态文案（都由磁贴 label 承载，用户不用打开 App 就知道网关在不在）：
 *  - `magpie 运行中`：进程活着（status.running 或 Process.isAlive），磁贴高亮；
 *  - `magpie 启动中`：刚点过启动、进程还没起来（默认 12 秒内），磁贴仍高亮以便再点一次取消；
 *  - `magpie 已停止`：进程不在，磁贴置灰。
 *
 * 副标题（Android 10 / API 29 起支持）：有今日用量时 `今日 128 次 · 12.3K tok`，
 * 没有数据时退化成端口 `面板 3430 · 网关 3425`，任何情况下都能显示出网关端点。
 *
 * 只在「面板被展开」（onStartListening → onStopListening）期间持有协程与状态订阅，
 * 面板收起立刻释放，不额外常驻。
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
        updateTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        startScope()
        snap = stats.cached()
        updateTile()
        // 面板刚展开：后台补一次增量读，数字跟上最新一轮请求
        refreshStats()
    }

    override fun onStopListening() {
        stopScope()
        super.onStopListening()
    }

    override fun onTileRemoved() {
        stopScope()
        super.onTileRemoved()
    }

    override fun onClick() {
        super.onClick()
        startScope()
        if (isRunning()) {
            startRequestedAt = 0L
            stopGateway()
        } else {
            startRequestedAt = SystemClock.elapsedRealtime()
            runCatching { GatewayService.start(this) }
        }
        updateTile()
        // 拉起/停止都要几秒：1.5 秒后刷一次，让磁贴尽快落到真实状态
        refreshStats(afterMs = 1500)
    }

    // ------------------------------------------------------------------
    // 状态
    // ------------------------------------------------------------------

    private fun isRunning(): Boolean {
        val gm = GatewayManager.get(this)
        return gm.status.value.running || runCatching { gm.isProcessAlive() }.getOrDefault(false)
    }

    private fun currentPhase(): Phase = when {
        isRunning() -> Phase.RUNNING
        // 刚点过启动、进程还在拉起：算「启动中」而不是「已停止」
        SystemClock.elapsedRealtime() - startRequestedAt < STARTING_WINDOW_MS -> Phase.STARTING
        else -> Phase.STOPPED
    }

    /**
     * 停止网关。GatewayService.stop 走 startService，后台调用在少数机型上会被
     * 后台服务限制拦下（抛异常）；这里退化到 startForegroundService(ACTION_STOP) ——
     * 用户是「亲手点了磁贴」，属于用户交互，允许起前台服务。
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

    private fun refreshStats(afterMs: Long = 0L) {
        val s = scope ?: return
        s.launch {
            if (afterMs > 0L) delay(afterMs)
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = subtitleFor(phase, st)
        }
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_magpie)
        runCatching { tile.updateTile() }
    }

    private fun subtitleFor(phase: Phase, s: Settings.Snapshot): String {
        val ports = getString(R.string.tile_sub_ports, s.panelPort, s.gatewayPort)
        val today = snap
        return when {
            phase == Phase.STARTING -> getString(R.string.tile_sub_starting)
            phase == Phase.RUNNING && today != null && today.req > 0L -> getString(
                R.string.tile_sub_today,
                today.req,
                RequestStats.fmtTok(today.inTok + today.outTok),
            )
            else -> ports
        }
    }

    // ------------------------------------------------------------------
    // 生命周期
    // ------------------------------------------------------------------

    private fun startScope() {
        if (scope != null) return
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = s
        // 服务端状态一变（看门狗重启、用户从 App 里停掉）磁贴立刻跟上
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
        /** 刚点过启动后，多久内算「启动中」。网关通常 3~8 秒起来。 */
        private const val STARTING_WINDOW_MS = 12_000L

        /** 最近一次从磁贴点「启动」的时刻（elapsedRealtime），用来判「启动中」。 */
        @Volatile
        var startRequestedAt: Long = 0L
    }
}
