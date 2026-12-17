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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.usemagpie.app.R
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
    // stringResource 只能在 @Composable 内用；LaunchedEffect 里要显示文案时先取出 Context，
    // 块内用 ctx.getString(...)。放在组合作用域顶部，下方面板预热也复用同一个 ctx。
    val ctx = LocalContext.current

    // 「检查更新」点完要有反馈：没配更新源/已是最新/失败，都弹一句，
    // 否则 UpdateCard 因为 !hasUpdate 提前 return，用户会以为按钮坏了。
    LaunchedEffect(ui.checkingUpdate, ui.update) {
        if (!ui.checkingUpdate) {
            val r = ui.update
            val msg = when {
                r == null -> null
                r.hasUpdate -> ctx.getString(R.string.home_update_found, r.feed?.versionName ?: "")
                // 未配置更新源时按钮根本不会出现（见 hasFeed），这里不再弹提示
                // 注意：「未配置更新源」是与 UpdateChecker 产出的错误码做逻辑比较，不是界面文案，不能翻译。
                r.error == "未配置更新源" -> null
                r.error != null -> ctx.getString(R.string.home_update_check_failed, r.error)
                else -> ctx.getString(R.string.home_update_latest, r.installedName)
            }
            msg?.let { snackbar.showSnackbar(it) }
        }
    }

    // 只在页面 RESUMED 时轮询：切后台/息屏立即停，回前台先刷一次再续 2.5s 节奏。
    LifecycleResumeEffect(Unit) {
        vm.startPolling()
        onPauseOrDispose { vm.stopPolling() }
    }

    // 【内存修复 P0】取消首页自动预热 WebView。
    // 之前首页 RESUMED 且网关在跑就延迟 1.5s 建一个常驻 WebView（1.3MB JS SPA，约 100–200MB），
    // 离开面板只摘父容器不销毁，导致后台 RSS 飙到 250–370MB，被 ColorOS o-stop(40)/LMK 杀 →
    // 「挂后台过久就停」。改为：用户真正打开「完整面板」时才创建 WebView（PanelScreen 内按需构建，
    // 会话内仍可复用），后台不再常驻重型实例。

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name), fontWeight = FontWeight.Bold) },
                actions = {
                    // 没配更新源就不显示这个按钮：点了只会得到「未配置更新源」的提示
                    if (ui.hasFeed) {
                        IconButton(onClick = { vm.checkUpdate() }, enabled = !ui.checkingUpdate) {
                            if (ui.checkingUpdate) {
                                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.CloudSync, contentDescription = stringResource(R.string.home_check_update))
                            }
                        }
                    }
                    IconButton(onClick = { nav.navigate("settings") }) {
                        Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.home_settings))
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
