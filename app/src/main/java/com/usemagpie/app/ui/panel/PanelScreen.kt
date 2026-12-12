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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavController
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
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

    // 面板深浅跟随：统一用 App 主题的 surface 做 WebView 背景 / 兜底底色 / setBackgroundColor，
    // 不再硬编码 0xFF12151B（浅色主题下会「浅面板配深底」不协调）。
    // surfaceArgb 强制不透明（alpha=255），避免半透明 surface 让底下的白/深色透出来。
    val surface = MaterialTheme.colorScheme.surface
    // 本机编译用的 android.jar 是裁剪版（没有 android.graphics.ColorUtils），
    // 直接按位把 alpha 置 255：ARGB 高 8 位清掉再或上 0xFF000000。
    val surfaceArgb = remember(surface) { surface.toArgb() or 0xFF000000.toInt() }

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
        Box(
            Modifier.padding(pad).fillMaxSize()
                // 兜底底色：与 WebView 背景（主题 surface）一致，任何一帧都不露系统白
                .background(surface),
        ) {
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
                        // 不开多窗口：target=_blank / window.open 直接在同一个 WebView 里解析，
                        // 由 shouldOverrideUrlLoading 接住。开 true 时每个新窗口都要 new 一个
                        // WebView 再 destroy，面板频繁 window.open 就持续创建/销毁 —— 卡顿主因。
                        ws.setSupportMultipleWindows(false)
                        ws.javaScriptCanOpenWindowsAutomatically = false
                        // 管理页不需要双指缩放，关掉省一层手势识别
                        ws.builtInZoomControls = false
                        ws.setSupportZoom(false)
                        // 硬件层渲染，软件层在长列表 SPA 上滚动明显更慢
                        setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
                        // 深浅跟随：让 WebView 按 App 主题自动暗化。
                        // 优先 algorithmic darkening（API 33+ 官方方式，经 webkit 兼容层）；
                        // 旧内核回落到已废弃的 FORCE_DARK。全部 feature 守卫 + runCatching，
                        // 老设备/不支持的情况就当没设，绝不崩。
                        runCatching {
                            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                                WebSettingsCompat.setAlgorithmicDarkeningAllowed(ws, true)
                            } else if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                                WebSettingsCompat.setForceDark(ws, WebSettingsCompat.FORCE_DARK_ON)
                            }
                        }
                        // WebView 默认白底：SPA 切页重绘那一瞬会把白底露出来；设成 App 主题 surface 后不可见。
                        setBackgroundColor(surfaceArgb)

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
                                // 只有首屏才把骨架屏拉起来；SPA 内部切换只走顶部细进度条
                                loading.value = firstLoad.value
                                errorText.value = null
                            }

                            override fun onPageFinished(v: WebView?, url: String?) {
                                canGoBack.value = v?.canGoBack() == true
                                if (firstLoad.value) firstLoad.value = false
                                // 原生化：页面加载完成后注入保守 CSS。只在真实面板页注入
                                // （幂等 style id，已存在则更新内容），跳过 about:blank，
                                // 减少一次无谓的 JS 执行。
                                if (v != null && !url.isNullOrBlank() && url != "about:blank") {
                                    injectNativeCss(v)
                                }
                                // 骨架屏延迟一帧再撤：WebView 的完成帧是异步绘制的，若和
                                // onPageFinished 同帧撤掉骨架遮罩，会出现「骨架已撤、内容首帧
                                // 未画」的空白一帧闪烁。post 到下一帧再撤可消除这一帧。
                                if (v != null) v.post { loading.value = false } else loading.value = false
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

                        // 多窗口已关闭，target=_blank 现在走 shouldOverrideUrlLoading。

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
 * 原生化 CSS 注入（面板移动端弹层修复）。
 *
 * 全部规则都靠 !important 压过 app.css，且作用域固定在 .modal / .pop 内，不动正文与普通交互。
 * 真实样式表 /tmp/app.css（= 上游 internal/gui/assets/app.css）核对到的位置：
 *   .modal                 5412   fixed 遮罩，padding:max(28px,grip) 24px，background:rgba(0,0,0,.28)+backdrop blur(8px)
 *   .modal .dialog         5442   width:min(600px,100%)，display:flex column
 *   .modal .dialog.roomy   5452   供应商编辑用的宽弹层 width:min(max(600px,56vw),880px,100%)
 *   .editor                4273   两列 grid：fit-content(132px) minmax(0,1fr)
 *   .editor .segs / .opt   4488 / 4485 · 4490   协议/选项条（.segs 容器 + .opt 选项）
 *   .editor .bar           4577   底部按钮行
 *   .ebody                 5457   .modal .editor.framed > .ebody，弹层滚动主体
 *   .pop                   2861   浮层固定 width:320px，background:var(--pop-bg)+blur(24px)
 *   --pop-bg               53(亮 rgba(255,255,255,.94)) / 96,110(深 rgba(38,38,43,.96))
 * 关键事实：上游所有手机适配都写在 body.web 下（@media 418/451 与 5650 的 body.web .editor 单列等），
 * 而本 WebView 加载的 body 没有 .web 类，那些规则整段不生效 —— 所以这里不依赖 body 类，直接对 .modal/.pop 收敛。
 */
private fun injectNativeCss(view: WebView) {
    val css = """
        /* (1) --pop-bg 覆盖为不透明：全局禁 backdrop-filter 后，.pop(2861) 的半透明白底
           会透出下层列表 = 用户看到的「纯白空块」。保留禁模糊做性能优化，但底色改纯色，去模糊后不再露底。
           亮色 #fff / 深色 #26262b，并同时覆盖 :root 默认、data-theme 显式与系统深色三种情形。 */
        :root{--pop-bg:#ffffff!important}
        :root[data-theme="light"]{--pop-bg:#ffffff!important}
        @media (prefers-color-scheme:dark){:root:not([data-theme="light"]){--pop-bg:#26262b!important}}
        :root[data-theme="dark"]{--pop-bg:#26262b!important}

        /* (2) 性能：仍关掉全部 backdrop-filter（原规则保留）。只去掉模糊，不改布局；
           半透明底已在 (1) 改纯色，所以不会再出现白块露底。 */
        *{-webkit-backdrop-filter:none!important;backdrop-filter:none!important}

        /* (3) 窄屏弹层自适应：手机宽度或触屏指针。上游 body.web 的移动端规则在本 WebView 不生效，这里补齐。 */
        @media (max-width:820px), (pointer:coarse){
          /* .modal(5412) 原 padding 24px 在手机上把 dialog 挤得更窄：收到 12px */
          .modal{padding:12px!important}
          /* .modal .dialog(5442)/.dialog.roomy(5452)：锁到视口宽 -16px，不再超出被横向裁切 */
          .modal .dialog, .modal .dialog.roomy{width:calc(100vw - 16px)!important;max-width:calc(100vw - 16px)!important;min-width:0!important}
          /* 弹层内子项一律允许收缩：.editor(4273) 的 fit-content(132px) 列 / 固定宽控件不再撑破 dialog */
          .modal .dialog *{min-width:0!important}
          /* 编辑弹层主体：上游只在 body.web 下才单列(5650)，这里强制单列，杜绝横向裁切 */
          .modal .dialog .editor, .modal .dialog .editor.framed > .ebody{grid-template-columns:minmax(0,1fr)!important}
          /* .ebody(5457) 的 overflow-y:auto 会连带把 overflow-x 算成 auto，内容略宽就横向可滚=被裁观感：禁横向 */
          .modal .dialog .ebody{overflow-x:hidden!important}
          /* 协议条/选项条/按钮行允许换行：真实类名 .segs(4485)/.opt(4490)、.bar(4577)、.acts */
          .modal .dialog :is(.segs, .bar, .acts){flex-wrap:wrap!important;max-width:100%!important}
          .modal .dialog .segs{overflow-x:visible!important}
        }

        /* (4) 浮层限宽：.pop(2861) 固定 width:320px，手机视口更窄时会超出屏幕 */
        .pop{max-width:calc(100vw - 16px)!important}

        /* (6) 开关弹窗卡顿：面板的 openModal/closeModal 用 Web Animations 做 clip-path 形变
           (morphFrom -> inset(...round ..)) + 大范围 box-shadow，Android WebView 上每帧都要
           重新光栅化整块 dialog，就是点供应商开关要等一两秒的原因。
           这里做两件事：
           a) 把 dialog 的超大投影换成几乎为 0 代价的单像素描边 + 小投影；
           b) 让弹层自成合成层，滚动/淡入时不再连带重绘底下整页。 */
        .modal .dialog, .modal .dialog.roomy{
            box-shadow:0 0 0 1px var(--line), 0 2px 8px rgba(0,0,0,.18)!important;
            /* 不要加 will-change:opacity —— 大弹窗会生成一张超过 WebView 纹理上限的图层，
               反而退化成软件光栅化，表现为闪。这里只做绘制隔离。 */
            contain:layout paint style;
        }
        /* 注意：这里不能加 !important。app.js 的 openModal/closeModal 用 Web Animations
           对 .modal 的 background-color 做 VEIL_OFF 渐隐（正好是本页要治的「关闭时闪」），
           而 !important 作者声明的优先级高于动画来源，会把渐隐压掉、遮罩一直黑着直到
           hidden 才突消失。静止态靠「注入样式在 app.css 之后 + 同特异性」照样是 .34。 */
        .modal{background:rgba(0,0,0,.34);contain:layout paint style}
        /* .pop 浮层同理：菜单弹出时不再靠大阴影撑层次 */
        .pop{box-shadow:0 0 0 1px var(--line), 0 4px 14px rgba(0,0,0,.16)!important}

        /* (5) 原样保留：滚动条隐藏 + 隐藏 footer/页脚里指向 http(s) 的外链 */
        ::-webkit-scrollbar{display:none!important;width:0!important;height:0!important}
        html,body{scrollbar-width:none!important;-ms-overflow-style:none!important}
        footer a[href^="http"],.footer a[href^="http"],
        [class*="footer"] a[href^="http"],[id*="footer"] a[href^="http"],
        [class*="powered"] a[href^="http"],[id*="powered"] a[href^="http"]{
            display:none!important
        }
    """.trimIndent()
    val js = buildString {
        // 整体包进 IIFE：面板是个大 SPA，裸 var 会落到全局作用域（原来 var s 就可能撞上
        // 页面自己的变量），这里不给它留任何全局名。
        append("(function(){")
        // 幂等：SPA 每次切页都会走到 onPageFinished，重复注入会让 <style> 越堆越多，
        // 每个都带 !important，累积后样式重算 + 重绘就是肉眼可见的闪。
        // 这里用一个固定 id 的 style 元素，已存在就只更新内容。
        append("try{var id='magpie-native-css';var el=document.getElementById(id);")
        append("if(!el){el=document.createElement('style');el.id=id;el.type='text/css';")
        append("(document.head||document.documentElement).appendChild(el);}")
        // 只有内容真的变了才写：SPA 每次切页都会走 onPageFinished，无条件重写 textContent
        // 会让浏览器重算全部样式并重绘一帧 —— 那就是肉眼看到的「闪」。
        append("var css=").append(JSONObject.quote(css)).append(";")
        append("if(el.textContent!==css){el.textContent=css;}")
        append("}catch(e){}")
        // 关键一步：面板的 calm() 是
        //   dataset.motion === "reduce" || matchMedia("(prefers-reduced-motion: reduce)").matches
        // 而 dataset.motion 会被面板自己的设置回写（app.js applyPrefs 里
        //   if (s.reduceMotion !== ...) window.holdStill(...)），只设它会被改回去。
        // 所以这里包装 matchMedia：只拦截 reduced-motion 这一个查询，其它查询原样转发。
        // 面板无法覆盖它，calm() 就恒为真，弹窗只做 160ms 淡入、跳过 clip-path 形变。
        append("try{if(!window.__magpieFastMotion){window.__magpieFastMotion=1;")
        append("var _mm=window.matchMedia?window.matchMedia.bind(window):null;")
        append("if(_mm){window.matchMedia=function(q){try{")
        append("if(/prefers-reduced-motion\\s*:\\s*reduce/i.test(String(q))){")
        append("return{matches:true,media:String(q),onchange:null,")
        append("addListener:function(){},removeListener:function(){},")
        append("addEventListener:function(){},removeEventListener:function(){},")
        append("dispatchEvent:function(){return false}};}}catch(e){}")
        append("return _mm(q);};}}}catch(e){}")
        // 顺手也设一次（双保险，且在 matchMedia 补丁之后的页面也能用）
        append("try{if(document.documentElement.dataset.motion!=='reduce'){")
        append("document.documentElement.dataset.motion='reduce';}}catch(e){}")
        append("})();")
    }
    view.evaluateJavascript(js, null)
}

private fun hostOf(url: String?): String? {
    if (url.isNullOrBlank()) return null
    return runCatching { Uri.parse(url).host?.lowercase() }.getOrNull()
}
