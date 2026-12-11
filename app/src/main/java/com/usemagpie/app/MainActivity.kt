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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.core.content.ContextCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.usemagpie.app.ui.home.HomeScreen
import com.usemagpie.app.ui.log.LogScreen
import com.usemagpie.app.ui.panel.PanelScreen
import com.usemagpie.app.ui.providers.ProvidersScreen
import com.usemagpie.app.ui.settings.SettingsScreen
import com.usemagpie.app.ui.theme.MagpieTheme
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
    }
}

@Composable
private fun AppRoot(navAsk: MutableState<NavAsk?>) {
    MagpieTheme {
        val nav = rememberNavController()
        val ask = navAsk.value
        LaunchedEffect(ask) {
            val target = ask?.page ?: return@LaunchedEffect
            // NavHost 首次组合完成后导航图才建好，等一帧再导航，避免 IllegalStateException
            withFrameNanos { }
            if (nav.currentDestination?.route == target) return@LaunchedEffect
            try {
                if (target == MainActivity.PAGE_HOME) {
                    // 回首页：把栈里 home 之上的页面弹掉，不重新压一个 home
                    nav.popBackStack(MainActivity.PAGE_HOME, inclusive = false)
                } else {
                    nav.navigate(target) {
                        // 只保留 home 在栈底，连点几次通知不会把返回栈堆爆
                        popUpTo(MainActivity.PAGE_HOME) { inclusive = false }
                        launchSingleTop = true
                    }
                }
            } catch (_: Exception) {
                // 导航图还没就绪等极端情况：忽略本次请求，保持当前页，不崩
            }
        }
        NavHost(navController = nav, startDestination = MainActivity.PAGE_HOME) {
            composable(MainActivity.PAGE_HOME) { HomeScreen(nav) }
            composable(MainActivity.PAGE_PANEL) { PanelScreen(nav) }
            composable("providers") { ProvidersScreen(nav) }
            composable("usage") { UsageScreen(nav) }
            composable(MainActivity.PAGE_LOG) { LogScreen(nav) }
            composable("settings") { SettingsScreen(nav) }
        }
    }
}
