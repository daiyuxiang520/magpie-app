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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import android.net.Uri
import android.provider.Settings as SysSettings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.core.content.ContextCompat
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.usemagpie.app.core.GatewayManager
import com.usemagpie.app.core.GatewayService
import com.usemagpie.app.core.KeepAlive
import com.usemagpie.app.ui.panel.PanelWebHolder
import com.usemagpie.app.ui.settings.issueIntents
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
        consumePage(intent) // 冷启动：通知点进来直接落到目标页
        // 冷启动才处理深链；savedInstanceState != null 说明是重建，别再重复导航一次。
        if (savedInstanceState == null) consumeDeepLink(intent)
        setContent { AppRoot(navAsk) }
        // 权限弹窗等首帧之后再弹，别挡冷启动
        window.decorView.post { maybeAskNotif() }
    }

    /**
     * 【恢复修复 P1】回到前台自愈：进程/服务被 ColorOS o-stop 或 LMK 干掉后，
     * 用户重新打开 App 时若网关没在跑就自动拉起（主线程调用可绕过 Android 12+ 后台起 FGS 限制，
     * 且会经 GatewayService.start 的 userStopped 语义：用户主动停止过则不自动拉起）。
     */
    override fun onStop() {
        super.onStop()
        // 退到后台立刻销毁面板 WebView（Chromium）：常驻内存从 ~200MB 降到几十 MB。
        // 否则 ColorOS 会按「大内存后台应用」把进程杀掉（实测 o-kill 4013，rss 213MB）。
        if (!isChangingConfigurations) runCatching { PanelWebHolder.destroyNow() }
    }

    override fun onResume() {
        super.onResume()
        try {
            val app = applicationContext
            if (!KeepAlive.isUserStopped(app) && !GatewayManager.get(app).isProcessAlive()) {
                GatewayService.start(app)
            }
        } catch (_: Throwable) {}
    }

    /** App 已在前台/后台时点通知不会重建 Activity，只能走这里。 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumePage(intent)
        consumeDeepLink(intent)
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

    /**
     * 深链协议：`magpie://` 的 VIEW intent（与 [consumePage] 并存，互不冲突）。
     *  - `magpie://panel` 或 `magpie://panel?k=xxx`        → 面板页 [PAGE_PANEL]
     *  - `magpie://plugin` / `magpie://plugin/install?spec=xxx`（host=plugin，任意 path） → 插件页 [PAGE_PLUGINS]
     *
     * 安全：深链里的 `k` 一律忽略 —— **绝不**据此改写/持久化 Settings 的 webKey；
     * 面板页用的是本机 Settings 里已有的 key，外部传入值不参与。
     * `spec` 暂不使用（插件页目前不吃参数），只为保证能跳到插件页。
     *
     * 解析后清掉 action/data，避免 Activity 重建 / 二次分发时重复导航。
     */
    private fun consumeDeepLink(intent: Intent?) {
        if (intent == null) return
        if (intent.action != Intent.ACTION_VIEW) return
        val data = intent.data ?: return
        if (!"magpie".equals(data.scheme, ignoreCase = true)) return

        val route = when (data.host?.lowercase(Locale.ROOT)) {
            HOST_PANEL -> PAGE_PANEL
            HOST_PLUGIN -> PAGE_PLUGINS
            else -> return
        }

        // k / spec 读取后即弃，不进入任何持久化路径。
        intent.action = null
        intent.data = null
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

        /** `magpie://` 深链的 host（与 manifest 的 <data android:host> 一一对应）。 */
        const val HOST_PANEL = "panel"
        const val HOST_PLUGIN = "plugin"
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
        Box(
            Modifier
                .fillMaxSize()
                // edge-to-edge：systemBars 由各页 Scaffold 自行消费，这里只补「横屏刘海/挖孔」的水平安全区，
                // 避免内容被屏幕圆角或挖孔裁掉；用 displayCutout（而非 safeDrawing）以免和导航栏内边距重复叠加。
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                .imePadding()
                .alpha(if (navReady) 1f else 0f),
        ) {
            // 首启体检：缺保活项就弹一次，指向系统设置（不让用户自己翻）。
            var issues by remember { mutableStateOf<List<String>?>(null) }
            val ctx0 = LocalContext.current
            LaunchedEffect(Unit) {
                val sp = ctx0.getSharedPreferences("magpie_ui", 0)
                val shown = sp.getBoolean("keep_prompt_v1", false)
                val list = runCatching { KeepAlive.pendingKeepIssues(ctx0) }.getOrDefault(emptyList())
                if (!shown && list.isNotEmpty()) {
                    issues = list
                    runCatching { sp.edit().putBoolean("keep_prompt_v1", true).apply() }
                }
            }
            issues?.takeIf { it.isNotEmpty() }?.let { list ->
                AlertDialog(
                    onDismissRequest = { issues = emptyList() },
                    title = { Text(stringResource(R.string.settings_keep_prompt_title)) },
                    text = { Text(list.joinToString("\n") { "• $it" } + "\n\n" + stringResource(R.string.settings_keep_prompt_body)) },
                    confirmButton = {
                        val jumps = remember { runCatching { issueIntents(ctx0) }.getOrDefault(emptyList()) }
                        Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                            jumps.forEach { (label, it) ->
                                TextButton(onClick = {
                                    issues = emptyList()
                                    runCatching { ctx0.startActivity(it) }
                                }) { Text(label) }
                            }
                            if (jumps.isEmpty()) {
                                TextButton(onClick = {
                                    issues = emptyList()
                                    runCatching {
                                        ctx0.startActivity(
                                            Intent(SysSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx0.packageName))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                }) { Text(stringResource(R.string.settings_keep_prompt_go_settings)) }
                            }
                        }
                    },
                    dismissButton = { TextButton(onClick = { issues = emptyList() }) { Text(stringResource(R.string.settings_keep_prompt_dismiss)) } },
                )
            }
            NavHost(navController = nav, startDestination = MainActivity.PAGE_HOME) {
                composable(MainActivity.PAGE_HOME) { HomeScreen(nav) }
                composable(MainActivity.PAGE_PANEL) { PanelScreen(nav) }
                composable("panelNative") { PanelOverviewScreen(nav) }
                composable("panelKeys") { PanelKeysScreen(nav) }
                composable("panelProviders") { PanelProvidersScreen(nav) }
                // 供应商单条管理（A2）：启用/停用、连通性测试、删除
                composable(
                    "providerEdit?providerId={providerId}",
                    arguments = listOf(navArgument("providerId") {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    }),
                ) { back ->
                    com.usemagpie.app.ui.panel.PanelProviderEditScreen(nav, back.arguments?.getString("providerId"))
                }
                // 路由策略（A4）：上游顺序 = 尝试优先级
                composable("routePolicy") { com.usemagpie.app.ui.panel.RoutePolicyScreen(nav) }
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
