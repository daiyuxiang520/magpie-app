package com.usemagpie.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.core.content.ContextCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.usemagpie.app.ui.home.HomeScreen
import com.usemagpie.app.ui.log.LogScreen
import com.usemagpie.app.ui.panel.PanelAccountsScreen
import com.usemagpie.app.ui.panel.PanelForecastScreen
import com.usemagpie.app.ui.panel.PanelKeysScreen
import com.usemagpie.app.ui.panel.PanelOverviewScreen
import com.usemagpie.app.ui.panel.PanelProvidersScreen
import com.usemagpie.app.ui.panel.PanelScreen
import com.usemagpie.app.ui.providers.ProvidersScreen
import com.usemagpie.app.ui.settings.DiagnosticsScreen
import com.usemagpie.app.ui.settings.SettingsScreen
import com.usemagpie.app.ui.theme.MagpieTheme
import com.usemagpie.app.ui.usage.CompareScreen
import com.usemagpie.app.ui.usage.FailuresScreen
import com.usemagpie.app.ui.usage.UsageScreen
import java.util.Locale

/**
 * 一次「打开某页」请求。
 * 带 [at] 是为了让「同一页连点两次通知」也算新值，否则 `LaunchedEffect` 不会重跑。
 */
private data class NavAsk(val page: String, val at: Long)

class MainActivity : ComponentActivity() {

    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    /** 外部 intent 请求打开的页面（通知栏 action / 深链），null = 按默认 home 进。 */
    private val navAsk = mutableStateOf<NavAsk?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        maybeAskNotif()
        consumePage(intent) // 冷启动：通知点进来直接落到目标页
        setContent { AppRoot(navAsk) }
    }

    /** App 已在前台/后台时点通知不会重建 Activity，只能走这里。 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumePage(intent)
    }

    /**
     * intent 协议：`page` extra，取值 `log` / `panel` / `home`（大小写不敏感，兼容中文别名）。
     * 取完立刻把 extra 移除，这样旋转屏幕/进程重建不会重复导航一次。
     */
    private fun consumePage(intent: Intent?) {
        val raw = intent?.getStringExtra(EXTRA_PAGE)?.trim()?.lowercase(Locale.ROOT) ?: return
        val route = when (raw) {
            PAGE_LOG, "logs", "日志" -> PAGE_LOG
            PAGE_PANEL, "面板" -> PAGE_PANEL
            PAGE_HOME, "main", "首页" -> PAGE_HOME
            // 通知/深链直达数据页（额度预警通知点开走 accounts）
            PAGE_ACCOUNTS, "额度", "quota", "quotas" -> ROUTE_ACCOUNTS
            PAGE_FORECAST, "预测", "forecast" -> ROUTE_FORECAST
            PAGE_COMPARE, "对比", "compare" -> ROUTE_COMPARE
            PAGE_DIAGNOSTICS, "诊断", "崩溃", "crash" -> ROUTE_DIAGNOSTICS
            PAGE_PLUGINS, "插件", "plugin", "plugins" -> PAGE_PLUGINS
            else -> return
        }
        intent.removeExtra(EXTRA_PAGE)
        navAsk.value = NavAsk(route, SystemClock.elapsedRealtime())
    }

    private fun maybeAskNotif() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    companion object {
        /** 通知栏 action 用来指定目标页的 extra 名。 */
        const val EXTRA_PAGE = "page"
        const val PAGE_LOG = "log"
        const val PAGE_PANEL = "panel"
        const val PAGE_HOME = "home"
        /** 通知/深链用的页面别名（与导航 rout 名分开，避免两套字符串漂移）。 */
        const val PAGE_ACCOUNTS = "accounts"
        const val PAGE_FORECAST = "forecast"
        const val PAGE_COMPARE = "compare"
        const val PAGE_DIAGNOSTICS = "diagnostics"
        const val PAGE_PLUGINS = "plugins"

        /** 导航路由名（NavHost 里注册的）。 */
        const val ROUTE_ACCOUNTS = "panelAccounts"
        const val ROUTE_FORECAST = "panelForecast"
        const val ROUTE_COMPARE = "compare"
        const val ROUTE_DIAGNOSTICS = "diagnostics"
    }
}

@Composable
private fun AppRoot(navAsk: MutableState<NavAsk?>) {
    MagpieTheme {
        val nav = rememberNavController()
        val ask = navAsk.value
        // 冷启动带 page 时先不画内容（alpha=0 一两帧），等导航落地再显示，
        // 否则用户会看到「先闪一下首页再跳到日志页」。
        var navReady by remember { mutableStateOf(ask == null) }
        LaunchedEffect(ask) {
            val target = ask?.page
            if (target == null) {
                navReady = true
                return@LaunchedEffect
            }
            try {
                // 目标页已在返回栈里（连点 / 已经在该页）→ 直接退回到它，绝不新建一层
                val inStack = nav.currentBackStack.value.any { it.destination.route == target }
                if (inStack) {
                    nav.popBackStack(target, inclusive = false)
                } else {
                    // 不在栈里才新建；不 popUpTo，保留「从哪来回哪去」的返回路径
                    nav.navigate(target) { launchSingleTop = true }
                }
            } catch (_: Exception) {
                // 导航图尚未就绪等极端情况：保持当前页，不崩
            }
            navReady = true
        }
        Box(Modifier.fillMaxSize().alpha(if (navReady) 1f else 0f)) {
            NavHost(navController = nav, startDestination = MainActivity.PAGE_HOME) {
                composable(MainActivity.PAGE_HOME) { HomeScreen(nav) }
                composable(MainActivity.PAGE_PANEL) { PanelScreen(nav) }
                composable("panelNative") { PanelOverviewScreen(nav) }
                composable("panelKeys") { PanelKeysScreen(nav) }
                composable("panelProviders") { PanelProvidersScreen(nav) }
                // 账号余额/额度原生页（GET /api/usage/quotas）
                composable(MainActivity.ROUTE_ACCOUNTS) { PanelAccountsScreen(nav) }
                // 用量预测（本机 usage.jsonl 外推）
                composable(MainActivity.ROUTE_FORECAST) { PanelForecastScreen(nav) }
                // 模型 × 上游对比（usage.jsonl 交叉聚合）
                composable(MainActivity.ROUTE_COMPARE) { CompareScreen(nav) }
                // 崩溃诊断（设置 → 诊断进入）
                composable(MainActivity.ROUTE_DIAGNOSTICS) { DiagnosticsScreen(nav) }
                composable("providers") { ProvidersScreen(nav) }
                composable("usage") { UsageScreen(nav) }
                composable("failures") { FailuresScreen(nav) }
                composable(MainActivity.PAGE_LOG) { LogScreen(nav) }
                composable(MainActivity.PAGE_PLUGINS) { com.usemagpie.app.ui.plugin.PluginStoreScreen(nav) }
                composable("settings") { SettingsScreen(nav) }
            }
        }
    }
}
