package com.usemagpie.app.ui.panel

import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavController

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PanelScreen(nav: NavController) {
    val ctx = LocalContext.current
    val settings = com.usemagpie.app.core.Settings.get(ctx)
    var progress by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var errorText by remember { mutableStateOf<String?>(null) }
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
                title = {
                    Column {
                        Text("magpie 面板", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(
                            settings.panelUrl.substringAfter("//").substringBefore("/?k="),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = {
                        val wv = webView
                        if (wv != null && wv.canGoBack()) wv.goBack() else nav.popBackStack()
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                actions = {
                    if (canGoBack) {
                        IconButton(onClick = { webView?.goBack() }) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "网页后退")
                        }
                    }
                    IconButton(onClick = { errorText = null; loading = true; webView?.reload() }) {
                        Icon(Icons.Default.Refresh, "刷新")
                    }
                },
            )
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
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
                            override fun onPageStarted(v: WebView?, url: String?, favicon: Bitmap?) {
                                progress = 1
                                loading = true
                                errorText = null
                            }

                            override fun onPageFinished(v: WebView?, url: String?) {
                                progress = 100
                                loading = false
                                canGoBack = v?.canGoBack() == true
                            }

                            override fun onReceivedError(v: WebView?, req: WebResourceRequest?, err: WebResourceError?) {
                                if (req?.isForMainFrame == true) {
                                    loading = false
                                    errorText = err?.description?.toString()?.ifBlank { "无法连接网关面板" }
                                        ?: "无法连接网关面板"
                                }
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

            // 进度条悬浮在内容之上，不再占据布局高度 —— 原来它塞在 topBar 里，
            // 加载中 topBar 高 4dp，加载完变矮，整个 WebView 会跳一下。
            if (loading && progress in 1..99) {
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    modifier = Modifier.fillMaxWidth().height(3.dp).align(Alignment.TopCenter),
                )
            }

            errorText?.let { msg ->
                Surface(
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                ) {
                    Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.ErrorOutline, null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(28.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "面板没有响应",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "确认网关在运行（首页状态卡），或到设置里改面板端口。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { nav.popBackStack() }) { Text("回首页") }
                            Button(onClick = { errorText = null; loading = true; webView?.reload() }) { Text("重试") }
                        }
                    }
                }
            }
        }
    }
    // 面板 key 变化后自动重载，避免 WebView 停在旧 key 的登录页
    val currentKey = settings.state.collectAsState().value.webKey
    LaunchedEffect(currentKey) {
        webView?.loadUrl(settings.panelUrl)
    }
    DisposableEffect(Unit) { onDispose { webView?.destroy() } }
}
