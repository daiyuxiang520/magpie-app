package com.usemagpie.app.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.usemagpie.app.core.Settings
import com.usemagpie.app.ui.panel.PanelWebHolder
import kotlinx.coroutines.delay

/**
 * 首页入口。
 *
 * 原来这个文件 678 行，卡片/信息区/格式化函数都堆在一起；现在按职责拆到同 package 的
 * 其它文件（[StatusCard]、[ControlRow]、[UpdateCard]、[GatewayKeyCard]、[EntryList]、
 * [Footer]），这里只保留页面骨架。纯机械拆分，UI 与逻辑一行未改。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(nav: NavController, vm: HomeViewModel = viewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    // 「检查更新」点完要有反馈：没配更新源/已是最新/失败，都弹一句，
    // 否则 UpdateCard 因为 !hasUpdate 提前 return，用户会以为按钮坏了。
    LaunchedEffect(ui.checkingUpdate, ui.update) {
        if (!ui.checkingUpdate) {
            val r = ui.update
            val msg = when {
                r == null -> null
                r.hasUpdate -> "发现新版本 ${r.feed?.versionName ?: ""}"
                // 未配置更新源时按钮根本不会出现（见 hasFeed），这里不再弹提示
                r.error == "未配置更新源" -> null
                r.error != null -> "检查更新失败：${r.error}"
                else -> "已是最新版本（v${r.installedName}）"
            }
            msg?.let { snackbar.showSnackbar(it) }
        }
    }

    // 只在页面 RESUMED 时轮询：切后台/息屏立即停，回前台先刷一次再续 2.5s 节奏。
    LifecycleResumeEffect(Unit) {
        vm.startPolling()
        onPauseOrDispose { vm.stopPolling() }
    }

    // 面板预热：首页 RESUMED 且网关在跑时，延迟 ~1.5s 先把 WebView 建好并加载面板，
    // 用户点「完整面板」时直接复用这份已渲染的实例 = 秒开。preload 自身幂等，重复触发无副作用；
    // 用 applicationContext 建 WebView（避免持有 Activity 泄漏），全程不阻塞 UI。
    val ctx = LocalContext.current
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    // 背景色与面板页取同一个主题 surface（强制不透明），预热期的 WebView 底色才不会和面板页不一致
    val preloadBg = MaterialTheme.colorScheme.surface.toArgb() or 0xFF000000.toInt()
    LaunchedEffect(lifecycleState, ui.status.running) {
        if (lifecycleState.isAtLeast(Lifecycle.State.RESUMED) && ui.status.running) {
            delay(1500)
            PanelWebHolder.preload(
                ctx.applicationContext,
                Settings.get(ctx).panelUrl,
                preloadBg,
            )
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("magpie", fontWeight = FontWeight.Bold) },
                actions = {
                    // 没配更新源就不显示这个按钮：点了只会得到「未配置更新源」的提示
                    if (ui.hasFeed) {
                        IconButton(onClick = { vm.checkUpdate() }, enabled = !ui.checkingUpdate) {
                            if (ui.checkingUpdate) {
                                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.CloudSync, contentDescription = "检查更新")
                            }
                        }
                    }
                    IconButton(onClick = { nav.navigate("settings") }) {
                        Icon(Icons.Default.Settings, contentDescription = "设置")
                    }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Gap),
        ) {
            Spacer(Modifier.height(4.dp))
            StatusCard(ui, nav, onRetry = { vm.restart() })
            ControlRow(ui, vm)
            UpdateCard(ui = ui, vm = vm)
            GatewayKeyCard(ui)
            HomeNavCard(nav, ui)
            Footer(ui, vm)
            Spacer(Modifier.height(16.dp))
        }
    }
}
