package com.usemagpie.app.ui.panel

import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavController

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PanelScreen(nav: NavController) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val settings = com.usemagpie.app.core.Settings.get(ctx)
    var progress by remember { mutableIntStateOf(0) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }

    // 返回键：先让网页后退，退无可退才离开面板
    BackHandler(enabled = true) {
        val wv = webView
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            nav.popBackStack()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("magpie 面板") },
                navigationIcon = {
                    IconButton(onClick = {
                        val wv = webView
                        if (wv != null && wv.canGoBack()) wv.goBack() else nav.popBackStack()
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { webView?.reload() }) { Icon(Icons.Default.Refresh, "刷新") }
                },
            )
            if (progress in 1..99) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
        },
    ) { pad ->
        AndroidView(
            modifier = Modifier.padding(pad).fillMaxSize(),
            factory = { c ->
                WebView(c).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    val ws = this.settings
                    ws.javaScriptEnabled = true
                    ws.domStorageEnabled = true
                    ws.databaseEnabled = true
                    ws.loadWithOverviewMode = true
                    ws.useWideViewPort = true
                    ws.builtInZoomControls = true
                    ws.displayZoomControls = false
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(v: WebView?, url: String?, favicon: Bitmap?) { progress = 1 }
                        override fun onPageFinished(v: WebView?, url: String?) {
                            progress = 100
                            canGoBack = v?.canGoBack() == true
                        }
                        override fun doUpdateVisitedHistory(v: WebView?, url: String?, isReload: Boolean) {
                            canGoBack = v?.canGoBack() == true
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(v: WebView?, newProgress: Int) { progress = newProgress }
                    }
                    // 进入面板前先确保网关用的是当前 key（key 被重置过会自动重启）
                    com.usemagpie.app.core.GatewayManager.get(c).ensureWebKeyApplied()
                    loadUrl(settings.panelUrl)
                    webView = this
                }
            },
        )
    }
    // 面板 key 变化后自动重载，避免 WebView 停在旧 key 的登录页
    val currentKey = settings.state.collectAsState().value.webKey
    LaunchedEffect(currentKey) {
        webView?.loadUrl(settings.panelUrl)
    }
    DisposableEffect(Unit) { onDispose { webView?.destroy() } }
}
