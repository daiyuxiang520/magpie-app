package com.usemagpie.app.ui.panel

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavController
import com.usemagpie.app.core.GatewayKeys
import com.usemagpie.app.core.GatewayManager
import com.usemagpie.app.core.Settings
import org.json.JSONObject

/**
 * magpie 面板。
 *
 * 所有导航都留在 App 内：
 *  - 本机 origin（127.0.0.1 / localhost / 本机局域网 IP，任意端口）→ 交给 WebView 自己加载；
 *  - 其他 http(s) 外链 → 弹「留在 App 内打开 / 取消」，确认后仍由同一个 WebView 加载，
 *    任何情况下都不 startActivity、不跳系统浏览器；
 *  - mailto / tel / intent / market 等非 http(s) scheme → 直接拦掉并 Toast；
 *  - target=_blank / window.open 交给 [WebChromeClient.onCreateWindow] 截获，URL 回主 WebView。
 * 另外关掉 file:// 与 content:// 访问，面板只能走 http(s)。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PanelScreen(nav: NavController) {
    val ctx = LocalContext.current
    val settings = Settings.get(ctx)

    val progress = remember { mutableIntStateOf(0) }
    val loading = remember { mutableStateOf(true) }
    /**
     * 骨架屏只覆盖「首次打开」这一段。
     * 面板是 SPA，点里面的按钮切换页面也会走 onPageStarted/onPageFinished，
     * 若每次都画骨架屏再撤掉，就是用户说的「随便按按钮切换时一闪一闪」。
     */
    val firstLoad = remember { mutableStateOf(true) }
    val errorText = remember { mutableStateOf<String?>(null) }
    val webViewState = remember { mutableStateOf<WebView?>(null) }
    val canGoBack = remember { mutableStateOf(false) }
    /** 需要在 App 内打开的外链（等用户确认），null = 无弹窗 */
    val pendingExternal = remember { mutableStateOf<String?>(null) }

    val panelUrl = settings.panelUrl
    // 「本机」判定：面板固定监听 127.0.0.1；LAN 模式同一台手机的网卡 IP 也算本机。
    val localHosts = remember(panelUrl) {
        buildSet {
            add("127.0.0.1")
            add("localhost")
            add("::1")
            runCatching { GatewayKeys.localIPv4() }.getOrNull()?.let { add(it) }
        }
    }
    val navigator = remember(panelUrl) {
        PanelNavigator(ctx, localHosts, webViewState, pendingExternal)
    }

    // 返回键：先让网页后退，退无可退才离开面板（外链也进网页历史）
    BackHandler(enabled = true) {
        val wv = webViewState.value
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
                        // 原生化：不再暴露 127.0.0.1:3430 这种地址，改成 App 化文案
                        Text(
                            "本地服务",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = {
                        val wv = webViewState.value
                        if (wv != null && wv.canGoBack()) wv.goBack() else nav.popBackStack()
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                actions = {
                    if (canGoBack.value) {
                        IconButton(onClick = { webViewState.value?.goBack() }) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "网页后退")
                        }
                    }
                    IconButton(onClick = {
                        errorText.value = null
                        loading.value = true
                        firstLoad.value = true
                        webViewState.value?.reload()
                    }) {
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
                        // App 内嵌标识 UA：页面可据此收敛浏览器导向的入口
                        if (!ws.userAgentString.contains("MagpieApp/")) {
                            ws.userAgentString = "${ws.userAgentString} MagpieApp/1.0"
                        }
                        ws.javaScriptEnabled = true
                        ws.domStorageEnabled = true
                        ws.databaseEnabled = true
                        ws.loadWithOverviewMode = true
                        ws.useWideViewPort = true
                        ws.builtInZoomControls = true
                        ws.displayZoomControls = false
                        // 原生化：只吞掉「链接/图片链接」的长按菜单，其余一律放行。
                        // 关键教训：上一版无条件 `setOnLongClickListener { true }`，把 WebView
                        // 输入框长按弹「粘贴/全选」也吞了，导致面板里根本粘不进密钥。
                        // 现在只有点到 <a> 才拦，输入框/空白/未知类型全部交给 WebView 原生处理。
                        isLongClickable = true
                        setOnLongClickListener { v ->
                            val t = (v as? WebView)?.hitTestResult?.type
                                ?: WebView.HitTestResult.UNKNOWN_TYPE
                            t == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                                t == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
                        }
                        // 兜底：个别 ROM 上 hitTestResult 更新滞后，仍可能出现链接菜单，
                        // 这里再按类型清一次；输入框的菜单绝不清，保证粘贴可用。
                        setOnCreateContextMenuListener { menu, _, _ ->
                            val t = hitTestResult?.type ?: WebView.HitTestResult.UNKNOWN_TYPE
                            if (t == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                                t == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
                            ) {
                                menu.clear()
                            }
                        }
                        // 面板只需要 http(s)：关掉本地文件与 content:// 读取
                        ws.allowFileAccess = false
                        ws.allowContentAccess = false
                        // 新窗口（target=_blank / window.open）由 App 自己接住，不交给系统
                        ws.setSupportMultipleWindows(true)
                        ws.javaScriptCanOpenWindowsAutomatically = false

                        webViewClient = object : WebViewClient() {

                            /** 页面发起的导航；true = 我们自己接管（绝不外跳）。 */
                            override fun shouldOverrideUrlLoading(v: WebView?, req: WebResourceRequest?): Boolean {
                                val url = req?.url?.toString() ?: return false
                                val view = v ?: return false
                                return navigator.intercept(view, url)
                            }

                            @Deprecated("API < 24 才会走到，保留兜底")
                            override fun shouldOverrideUrlLoading(v: WebView?, url: String?): Boolean {
                                val u = url ?: return false
                                val view = v ?: return false
                                return navigator.intercept(view, u)
                            }

                            override fun onPageStarted(v: WebView?, url: String?, favicon: Bitmap?) {
                                progress.intValue = 1
                                // 只有首屏才把骨架屏拉起来；SPA 内部切换只走顶部细进度条
                                loading.value = firstLoad.value
                                errorText.value = null
                            }

                            override fun onPageFinished(v: WebView?, url: String?) {
                                progress.intValue = 100
                                loading.value = false
                                firstLoad.value = false
                                canGoBack.value = v?.canGoBack() == true
                                // 原生化：页面加载完成后注入保守 CSS，屏蔽网页感元素
                                v?.let { injectNativeCss(it) }
                            }

                            override fun onReceivedError(v: WebView?, req: WebResourceRequest?, err: WebResourceError?) {
                                if (req?.isForMainFrame == true) {
                                    loading.value = false
                                    errorText.value = err?.description?.toString()?.ifBlank { "无法连接网关面板" }
                                        ?: "无法连接网关面板"
                                }
                            }

                            override fun doUpdateVisitedHistory(v: WebView?, url: String?, isReload: Boolean) {
                                canGoBack.value = v?.canGoBack() == true
                            }
                        }

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(v: WebView?, newProgress: Int) {
                                progress.intValue = newProgress
                            }

                            /**
                             * target=_blank / window.open：
                             * 返回 false 等于「什么都不发生」，交给系统又会跳浏览器，
                             * 所以造一个临时 WebView 接住这次导航，拿到 URL 后转给主 WebView。
                             */
                            override fun onCreateWindow(
                                view: WebView?,
                                isDialog: Boolean,
                                isUserGesture: Boolean,
                                resultMsg: Message?,
                            ): Boolean {
                                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                                val host = view ?: return false
                                val temp = WebView(host.context)
                                temp.webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(v2: WebView?, r2: WebResourceRequest?): Boolean {
                                        r2?.url?.toString()?.let { navigator.captureWindow(it) }
                                        return true
                                    }

                                    @Deprecated("API < 24 兜底")
                                    override fun shouldOverrideUrlLoading(v2: WebView?, url2: String?): Boolean {
                                        url2?.let { navigator.captureWindow(it) }
                                        return true
                                    }
                                }
                                transport.webView = temp
                                resultMsg.sendToTarget()
                                // 等导航被接住再销毁，提前 destroy 会留下空白窗口
                                temp.postDelayed({ runCatching { temp.destroy() } }, 2_000L)
                                return true
                            }

                            override fun onCloseWindow(window: WebView?) {
                                runCatching { window?.destroy() }
                            }
                        }

                        // 进入面板前先确保网关用的是当前 key（key 被重置过会自动重启）
                        GatewayManager.get(c).ensureWebKeyApplied()
                        loadUrl(panelUrl)
                        webViewState.value = this
                    }
                },
            )

            // 加载期骨架屏：用灰色圆角块模拟原生页面结构，替代空白 + 细进度条
            if (loading.value && errorText.value == null) {
                PanelSkeleton()
            }

            errorText.value?.let { msg ->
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
                            Button(onClick = {
                                errorText.value = null
                                loading.value = true
                                webViewState.value?.reload()
                            }) { Text("重试") }
                        }
                    }
                }
            }

            pendingExternal.value?.let { url ->
                AlertDialog(
                    onDismissRequest = { pendingExternal.value = null },
                    title = { Text("外部链接") },
                    text = {
                        Text(
                            "${hostOf(url) ?: url}\n\n会留在 App 内打开（不跳浏览器）。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            val u = url
                            pendingExternal.value = null
                            webViewState.value?.loadUrl(u)
                        }) { Text("留在 App 内打开") }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingExternal.value = null }) { Text("取消") }
                    },
                )
            }
        }
    }

    // 面板 key 变化后自动重载，避免 WebView 停在旧 key 的登录页。
    // 首轮不载：factory 里已经 loadUrl 过一次，这里再载会白闪一下。
    val currentKey = settings.state.collectAsState().value.webKey
    var lastKey by remember { mutableStateOf(currentKey) }
    LaunchedEffect(currentKey) {
        if (currentKey != lastKey) {
            lastKey = currentKey
            firstLoad.value = true
            webViewState.value?.loadUrl(settings.panelUrl)
        }
    }
    DisposableEffect(Unit) { onDispose { webViewState.value?.destroy() } }
}

/** 导航分类与接管：全部纯逻辑，不涉及 Compose，WebView 回调里直接调用。 */
private class PanelNavigator(
    private val ctx: Context,
    private val localHosts: Set<String>,
    private val webView: MutableState<WebView?>,
    private val pending: MutableState<String?>,
) {

    enum class Kind { LOCAL, EXTERNAL, INTERNAL, BLOCKED }

    fun classify(raw: String): Kind {
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return Kind.BLOCKED
        val scheme = uri.scheme?.lowercase() ?: return Kind.INTERNAL // 相对路径：WebView 自己解析
        return when {
            scheme == "http" || scheme == "https" -> {
                val host = uri.host?.lowercase()
                if (host != null && localHosts.contains(host)) Kind.LOCAL else Kind.EXTERNAL
            }
            scheme == "javascript" || scheme == "about" || scheme == "data" || scheme == "blob" -> Kind.INTERNAL
            else -> Kind.BLOCKED
        }
    }

    /**
     * 页面发起的导航。返回 true = 由我们处理（外链弹确认、非法 scheme 丢弃），
     * 返回 false = 交给 WebView 自己在原地加载（本机页面 / 内联 scheme）。
     */
    fun intercept(view: WebView, url: String): Boolean = when (classify(url)) {
        Kind.LOCAL, Kind.INTERNAL -> false
        Kind.EXTERNAL -> {
            pending.value = url
            true
        }
        Kind.BLOCKED -> {
            toast("App 内不支持该链接：${schemeOf(url) ?: "unknown"}")
            true
        }
    }

    /** 新窗口请求：必须由 App 自己加载，不能回落到系统浏览器。 */
    fun captureWindow(url: String) {
        when (classify(url)) {
            Kind.LOCAL, Kind.INTERNAL -> webView.value?.loadUrl(url)
            Kind.EXTERNAL -> pending.value = url
            Kind.BLOCKED -> toast("App 内不支持该链接：${schemeOf(url) ?: "unknown"}")
        }
    }

    private fun schemeOf(url: String): String? =
        runCatching { Uri.parse(url).scheme?.lowercase() }.getOrNull()

    private fun toast(msg: String) {
        runCatching { Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show() }
    }
}

/**
 * 原生风格骨架屏：加载期用灰色圆角块占位，避免白屏 + 细进度条的网页观感。
 */
@Composable
private fun PanelSkeleton() {
    val block = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.fillMaxWidth(0.55f).height(22.dp).clip(RoundedCornerShape(6.dp)).background(block))
        repeat(4) { i ->
            Box(
                Modifier
                    .fillMaxWidth(if (i % 2 == 0) 1f else 0.82f)
                    .height(14.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(block)
            )
        }
        Spacer(Modifier.height(8.dp))
        repeat(2) {
            Box(Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(12.dp)).background(block))
        }
    }
}

/**
 * 原生化 CSS 注入。
 *
 * 拿不到线上 magpie 面板的真实 DOM，因此只用「通用兜底」选择器：
 * 仅隐藏明显暴露浏览器/网址感的元素，不动正常正文与交互。
 *  - 各类滚动条（Webkit / Firefox / IE）；
 *  - 页脚里指向 http(s) 的外链（常见的 footer / powered-by 区域），保留相对链接与正文。
 * 若后续拿到真实面板结构，可在此按类名精确收敛。
 */
private fun injectNativeCss(view: WebView) {
    val css = """
        ::-webkit-scrollbar{display:none!important;width:0!important;height:0!important}
        html,body{scrollbar-width:none!important;-ms-overflow-style:none!important}
        footer a[href^="http"],.footer a[href^="http"],
        [class*="footer"] a[href^="http"],[id*="footer"] a[href^="http"],
        [class*="powered"] a[href^="http"],[id*="powered"] a[href^="http"]{
            display:none!important
        }
    """.trimIndent()
    val js = buildString {
        // 幂等：SPA 每次切页都会走到 onPageFinished，重复注入会让 <style> 越堆越多，
        // 每个都带 !important，累积后样式重算 + 重绘就是肉眼可见的闪。
        // 这里用一个固定 id 的 style 元素，已存在就只更新内容。
        append("try{var id='magpie-native-css';var s=document.getElementById(id);")
        append("if(!s){s=document.createElement('style');s.id=id;s.type='text/css';")
        append("(document.head||document.documentElement).appendChild(s);}")
        append("s.textContent=").append(JSONObject.quote(css)).append(";}catch(e){}")
    }
    view.evaluateJavascript(js, null)
}

private fun hostOf(url: String?): String? {
    if (url.isNullOrBlank()) return null
    return runCatching { Uri.parse(url).host?.lowercase() }.getOrNull()
}
