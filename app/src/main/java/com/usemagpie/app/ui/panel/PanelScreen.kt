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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import com.usemagpie.app.R
import com.usemagpie.app.core.AppStrings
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
    /**
     * 重建代次。key / 端口变更时自增，用作 AndroidView 的 key，强制 Compose 丢掉旧 WebView 重建。
     * （普通重组不该重建 WebView，只有会话/地址失效才需要。）
     */
    var webGeneration by remember { mutableStateOf(0) }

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

    // 页面生命周期：用于给 WebView 做 onPause/onResume（见下方 DisposableEffect）。
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    /**
     * 把「一份 WebView」装成本面板需要的样子。
     * 新建与复用走同一段代码，避免两条路径行为漂移；差别只在最后要不要 loadUrl：
     *  - loadPanel = true（新建）：确保网关用的是当前 key，然后加载面板；
     *  - loadPanel = false（复用预热实例）：页面已渲染完，直接收掉加载态，绝不重载（重载就失去秒开意义）。
     * 长按规则 / WebViewClient / 返回键 / 错误态 / 骨架屏等原有行为全部保留在这里。
     */
    val mount: (WebView, Boolean) -> Unit = { view, loadPanel ->
        view.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        // 基础设置（JS/DOM/多窗口/硬件层/暗化/背景色等）与预热完全共用一份实现，避免两处配置漂移
        PanelWebHolder.applyBaseSettings(view, surfaceArgb)

        // 复用的实例可能在上次离开面板时被 onPause() 过（见下方 DisposableEffect）：
        // 重新挂载时先 onResume()，把页面 JS 定时器/动画续上。
        runCatching { view.onResume() }

        // 原生化：只吞掉「链接/图片链接」的长按菜单，其余一律放行。
        // 关键教训：上一版无条件 `setOnLongClickListener { true }`，把 WebView
        // 输入框长按弹「粘贴/全选」也吞了，导致面板里根本粘不进密钥。
        // 现在只有点到 <a> 才拦，输入框/空白/未知类型全部交给 WebView 原生处理。
        view.isLongClickable = true
        view.setOnLongClickListener { v ->
            val t = (v as? WebView)?.hitTestResult?.type
                ?: WebView.HitTestResult.UNKNOWN_TYPE
            t == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                t == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
        }
        // 兜底：个别 ROM 上 hitTestResult 更新滞后，仍可能出现链接菜单，
        // 这里再按类型清一次；输入框的菜单绝不清，保证粘贴可用。
        view.setOnCreateContextMenuListener { menu, _, _ ->
            val t = view.hitTestResult?.type ?: WebView.HitTestResult.UNKNOWN_TYPE
            if (t == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                t == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
            ) {
                menu.clear()
            }
        }

        view.webViewClient = object : WebViewClient() {

            /** 页面发起的导航；true = 我们自己接管（绝不外跳）。 */
            override fun shouldOverrideUrlLoading(v: WebView?, req: WebResourceRequest?): Boolean {
                val url = req?.url?.toString() ?: return false
                val vv = v ?: return false
                return navigator.intercept(vv, url)
            }

            @Deprecated("API < 24 才会走到，保留兜底")
            override fun shouldOverrideUrlLoading(v: WebView?, url: String?): Boolean {
                val u = url ?: return false
                val vv = v ?: return false
                return navigator.intercept(vv, u)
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
                // （幂等 style id，已存在则更新内容），跳过 about:blank，减少一次无谓的 JS 执行。
                if (v != null && !url.isNullOrBlank() && url != "about:blank") {
                    injectNativeCss(v)
                }
                // 骨架屏延迟一帧再撤：WebView 的完成帧是异步绘制的，若和
                // onPageFinished 同帧撤掉骨架遮罩，会出现「骨架已撤、内容首帧未画」的空白一帧闪烁。
                if (v != null) v.post { loading.value = false } else loading.value = false
            }

            override fun onReceivedError(v: WebView?, req: WebResourceRequest?, err: WebResourceError?) {
                if (req?.isForMainFrame == true) {
                    loading.value = false
                    errorText.value = err?.description?.toString()?.ifBlank { AppStrings.g(R.string.panel_webview_connect_failed) }
                        ?: AppStrings.g(R.string.panel_webview_connect_failed)
                }
            }

            override fun doUpdateVisitedHistory(v: WebView?, url: String?, isReload: Boolean) {
                canGoBack.value = v?.canGoBack() == true
            }
        }

        if (loadPanel) {
            // 进入面板前先确保网关用的是当前 key（key 被重置过会自动重启）
            GatewayManager.get(ctx).ensureWebKeyApplied()
            view.loadUrl(panelUrl)
        } else {
            // 复用：页面已预热完成，onPageFinished 不会再触发，这里直接把加载态收掉，
            // 否则骨架屏会一直盖在已渲染的面板上。
            loading.value = false
            firstLoad.value = false
            errorText.value = null
        }
        webViewState.value = view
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

    // 生命周期 ↔ WebView 的暂停/恢复：切后台（ON_PAUSE）调 WebView.onPause() 会暂停本页的
    // JS 定时器与动画（app.js 里有 2s / 10s / 30s 多个 setInterval，切后台不该继续跑），
    // 回前台 ON_RESUME 再 onResume() 续上。只影响定时器/动画，不丢已加载内容。
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> runCatching { webViewState.value?.onPause() }
                Lifecycle.Event.ON_RESUME -> runCatching { webViewState.value?.onResume() }
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.panel_webview_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        // 原生化：不再暴露 127.0.0.1:3430 这种地址，改成 App 化文案
                        Text(
                            stringResource(R.string.panel_webview_subtitle),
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
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.panel_cd_back))
                    }
                },
                actions = {
                    if (canGoBack.value) {
                        IconButton(onClick = { webViewState.value?.goBack() }) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.panel_webview_back))
                        }
                    }
                    IconButton(onClick = {
                        errorText.value = null
                        loading.value = true
                        firstLoad.value = true
                        webViewState.value?.reload()
                    }) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.panel_cd_refresh))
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
            // 预热复用：webGeneration 变化（key/端口变更需重建）时用 key() 强制 AndroidView 重建。
            key(webGeneration) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { c ->
                        // ① 先尝试复用 PanelWebHolder 预热好的实例。整段包 runCatching：
                        //    预热只是优化，任何一步出问题都当作「没有可复用实例」，回落到新建，绝不白屏/崩。
                        val reused: WebView? = runCatching {
                            val v = PanelWebHolder.obtain(c) ?: return@runCatching null
                            // key 变更会让网关重启（ensureWebKeyApplied 返回 true）：旧 WebView 里是旧 key
                            // 的会话，必须连同预热实例一起销毁重建，不能拿着过期会话去请求。
                            if (GatewayManager.get(c).ensureWebKeyApplied()) {
                                PanelWebHolder.destroyNow()
                                null
                            } else {
                                v
                            }
                        }.getOrNull()

                        // ② 复用：补上本 composition 专属的回调与长按规则，不重载（页面已渲染）。
                        //    复用失败则销毁这份实例，退回 ③ 新建。
                        if (reused != null) {
                            try {
                                mount(reused, false)
                                reused
                            } catch (t: Throwable) {
                                runCatching { PanelWebHolder.destroyNow() }
                                WebView(c).also { mount(it, true) }
                            }
                        } else {
                            // ③ 新建：首次进入、预热未命中、复用失败都走这里（原有路径）。
                            WebView(c).also { mount(it, true) }
                        }
                    },
                )
            }

            // 离开面板 / 重建时：停掉定时器后交给池 release；本轮再补一次 destroy。
            // 注意：第十一轮「去首页预热」后 PanelWebHolder.preload 已无调用者 → cached 恒为 null，
            // release() 是空操作、也不会 destroy；若不在这里 destroy，离开面板后 WebView 的
            // native 资源（渲染进程/纹理）没人释放，来回进出会累积内存泄漏。
            DisposableEffect(webGeneration) {
                onDispose {
                    val wv = webViewState.value
                    // 离开页面先 onPause() 停掉本 WebView 的 JS 定时器/动画（app.js 有
                    // 2s/10s/30s 的 setInterval），再交回池里，避免它在后台空转耗电。
                    runCatching { wv?.onPause() }
                    PanelWebHolder.release()
                    runCatching { wv?.destroy() }
                    webViewState.value = null
                }
            }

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
                            stringResource(R.string.panel_webview_no_response),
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
                            stringResource(R.string.panel_webview_no_response_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { nav.popBackStack() }) { Text(stringResource(R.string.panel_webview_home)) }
                            Button(onClick = {
                                errorText.value = null
                                loading.value = true
                                webViewState.value?.reload()
                            }) { Text(stringResource(R.string.panel_retry)) }
                        }
                    }
                }
            }

            pendingExternal.value?.let { url ->
                AlertDialog(
                    onDismissRequest = { pendingExternal.value = null },
                    title = { Text(stringResource(R.string.panel_webview_external_title)) },
                    text = {
                        Text(
                            stringResource(R.string.panel_webview_external_msg, hostOf(url) ?: url),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            val u = url
                            pendingExternal.value = null
                            navigator.openInApp(u)
                        }) { Text(stringResource(R.string.panel_webview_external_ok)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingExternal.value = null }) { Text(stringResource(R.string.panel_cancel)) }
                    },
                )
            }
        }
    }

    // 面板 key 或端口变更后必须重建 WebView：旧实例里带着旧 key 的会话 / 旧端口地址，
    // 继续用只会一直 401 或连到已失效的端口。这里 destroyNow() 连同预热池一起清掉，再让
    // webGeneration 自增触发 AndroidView 用新地址重建，避免拿着过期会话去请求。
    // 首轮不触发：lastKey/lastPort 以当前值为初值，只有真的变了才重建。
    val snap = settings.state.collectAsState().value
    var lastKey by remember { mutableStateOf(snap.webKey) }
    var lastPort by remember { mutableStateOf(snap.panelPort) }
    LaunchedEffect(snap.webKey, snap.panelPort) {
        if (snap.webKey != lastKey || snap.panelPort != lastPort) {
            lastKey = snap.webKey
            lastPort = snap.panelPort
            PanelWebHolder.destroyNow()
            firstLoad.value = true
            loading.value = true
            errorText.value = null
            webGeneration++
        }
    }
}


/** 导航分类与接管：全部纯逻辑，不涉及 Compose，WebView 回调里直接调用。 */
private class PanelNavigator(
    private val ctx: Context,
    private val localHosts: Set<String>,
    private val webView: MutableState<WebView?>,
    private val pending: MutableState<String?>,
) {

    enum class Kind { LOCAL, EXTERNAL, INTERNAL, BLOCKED }

    /**
     * 用户点「留在 App 内打开」后的短暂放行窗口（毫秒）。期间所有外链直接原地加载、不再弹确认。
     * 为什么需要：确认后我们 loadUrl(url)，但目标页常有跳转/302，会再次触发 shouldOverrideUrlLoading
     * 被 intercept 判为 EXTERNAL → 又弹一次窗、加载被拦 = 点了像没反应。窗口期让整段导航走完。
     */
    private var allowExternalUntil = 0L

    /** 确认在 App 内打开：开窗口后加载（期间跳过 EXTERNAL 拦截）。 */
    fun openInApp(url: String) {
        allowExternalUntil = android.os.SystemClock.elapsedRealtime() + 4000
        webView.value?.loadUrl(url)
    }

    fun intercept(view: WebView, url: String): Boolean {
        if (android.os.SystemClock.elapsedRealtime() < allowExternalUntil) return false
        return when (classify(url)) {
            Kind.LOCAL, Kind.INTERNAL -> false
            Kind.EXTERNAL -> {
                pending.value = url
                true
            }
            Kind.BLOCKED -> {
                toast(AppStrings.g(R.string.panel_webview_unsupported, schemeOf(url) ?: "unknown"))
                true
            }
        }
    }

    /** 新窗口请求：必须由 App 自己加载，不能回落到系统浏览器。 */
    fun captureWindow(url: String) {
        if (android.os.SystemClock.elapsedRealtime() < allowExternalUntil) {
            webView.value?.loadUrl(url); return
        }
        when (classify(url)) {
            Kind.LOCAL, Kind.INTERNAL -> webView.value?.loadUrl(url)
            Kind.EXTERNAL -> pending.value = url
            Kind.BLOCKED -> toast(AppStrings.g(R.string.panel_webview_unsupported, schemeOf(url) ?: "unknown"))
        }
    }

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
// 注入的 CSS / JS 文本只在首次 onPageFinished 组装一次（原实现每次调用都 trimIndent +
// JSONObject.quote 重算 ~8KB）。只在主线程（WebViewClient 回调）访问，无需同步。
private var nativeCssCache: String? = null
private var nativeCssJsCache: String? = null

private fun injectNativeCss(view: WebView) {
    val css = nativeCssCache ?: """
        /* (1) --pop-bg 覆盖为不透明：全局禁 backdrop-filter 后，.pop(2861) 的半透明白底
           会透出下层列表 = 用户看到的「纯白空块」。保留禁模糊做性能优化，但底色改纯色，去模糊后不再露底。
           亮色 #fff / 深色 #26262b，并同时覆盖 :root 默认、data-theme 显式与系统深色三种情形。 */
        :root{--pop-bg:#ffffff!important}
        :root[data-theme="light"]{--pop-bg:#ffffff!important}
        @media (prefers-color-scheme:dark){:root:not([data-theme="light"]){--pop-bg:#26262b!important}}
        :root[data-theme="dark"]{--pop-bg:#26262b!important}

        /* (2) 性能：关掉全部 backdrop-filter（只去模糊，不改布局；半透明底已在 (1) 改纯色）。
           早期这里用的是通配符 `*`，但那等于让浏览器在**每次 DOM 变动时对全部元素重算样式** ——
           面板是个 1.3MB JS 的大 SPA，列表/弹层频繁重绘，这条规则本身就是一部分卡顿来源。
           下面按 app.css 里**实际出现 backdrop-filter 的位置**逐一列举（已核对上游 12 处）：
             .modal(5417) .pop(2499/2866) .view-ends(2848) .set-hint(5192)
             .action-confirm::backdrop(5406) #nav(430) #addSheet>.row-head::before(4264)
             #view-settings .set-head::before(4895)
           漏写任何一个，那个元素就会重新带一次 16~24px 模糊（正是之前「卡+闪」的头号原因），
           所以宁可多列几个选择器。 */
        .modal,.pop,.view-ends,.set-hint,
        .action-confirm::backdrop,
        #nav,.top #nav,
        #addSheet > .row-head::before,
        #view-settings .set-head::before,
        .profiles.open{-webkit-backdrop-filter:none!important;backdrop-filter:none!important}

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

        /* (7) 进一步降卡（性能，不改变交互语义）—— 本轮把通配符改成精确选择器：
           `*, *::before, *::after{transition-duration…}` 这样的通配符 + !important 同样会让浏览器
           在每次 DOM 变动时对全部元素重算样式（和上一轮修掉的 backdrop-filter 通配符同一个坑）。
           这里改为把 app.css 里**真正声明了 transition 的 266 个选择器**逐条列出（全量扫描 app.css
           得到，已去掉含 `*` 的通用项）：只有这些元素需要压 transition，其余元素本来就没有 transition。
           a) transition 时长压到 0.01s —— 刻意不用 transition:none：仍是有限时长，
              transitionend/transitioncancel 照常触发，依赖「过渡结束再做后续」的
              开关/折叠/收起逻辑不受影响，只是视觉上几乎即时、更跟手。
           b) 刻意【不】整体压 animation-duration：app.css 里有大量 infinite 循环动画
              （.icon.spin / .skeleton 的 skeleton-shift / .sk-bird 的 sk-flap 等），
              压短会变成每秒上百圈/上百次位移，反而更卡；这些已由 app.css 自带的
              prefers-reduced-motion 规则（本页 matchMedia 已强制为真）降级为短淡入。
           c) will-change:auto 也改为只命中 app.css 里 6 处声明 will-change:transform 的选择器
              （原通配符全量重置同样要重算全部元素样式）；撤销常驻 will-change 的图层膨胀，
              避免超过 WebView 纹理上限被回退软件光栅化。
           d) html scroll-behavior:auto：关掉平滑滚动插值，长列表滚到底不再每帧插值重绘。 */
        #agents > .row .ag-handle::before,
        #agents > .row.dragging,
        #agents.sorting > .row,
        #nav > button[data-plugin-page].dragging,
        #nav.sorting > button[data-plugin-page],
        #providers > .row .pv-handle::before,
        #providers > .row.dragging,
        #providers.sorting > .row,
        #searchList .search-unit.dragging,
        #searchList.sorting .search-unit,
        #view-gateway .find,
        #view-providers .after-list,
        #view-providers .after-list.away,
        #view-providers .pv-ggrip,
        #view-providers .pv-ghead .fold svg,
        #view-providers .pv-gmore,
        #view-settings .row.pref.lan-address-row,
        #view-usage .row-head .us-sort,
        .acc .acap,
        .acc .acc-more,
        .acc .alane,
        .acc .amodels,
        .acc .dot.tick,
        .acc .kf input,
        .acc .proto,
        .acc .proto svg,
        .acc .text.quiet,
        .acc :is(.aspend, .abal),
        .acc input.rename-in,
        .accent-pick .swatch,
        .accts.sorting > .dragging,
        .accts.sorting > [data-account-id],
        .achip,
        .achip .ic,
        .adv-fold > summary,
        .adv-fold > summary::after,
        .ag-acc,
        .ag-body,
        .ag-fix,
        .ag-handle,
        .ag-handle > .ic,
        .ag-install-head,
        .ag-install-head .chev,
        .ag-install-plugins,
        .ag-link,
        .ag-link .chev,
        .ag-manage-button,
        .ag-models,
        .ag-models .chev,
        .ag-open,
        .ag-quiet,
        .ag-quiet .chev,
        .ag-show,
        .ag-sum .chev,
        .ag-sum .mi,
        .ag-sum .mi-in,
        .ag-up,
        .agent-fold,
        .agent-fold .agent-fold-cap,
        .agent-fold .row,
        .agent-fold.open,
        .agent-fold.open .agent-fold-cap,
        .agent-fold.open .row,
        .agent-hid-fold,
        .agent-hid-fold.open,
        .agent-hid-line .chev,
        .agent-more,
        .agent-more .chev,
        .am-all,
        .am-by button,
        .am-fold .tw svg,
        .am-mr,
        .am-mr .n,
        .am-or .grip,
        .am-order .am-or.dragging,
        .am-order.sorting .am-or,
        .am-ri,
        .am-rk::before,
        .am-seg button,
        .auto-backup-fold .chev,
        .badge.risk,
        .call-chev,
        .chip,
        .chip .x,
        .chips .chip,
        .color-pop .swatch,
        .copy,
        .crumb > .crumb-up,
        .cxpick,
        .drag-slot,
        .editor .extra-body textarea.json,
        .editor .headers textarea.json,
        .editor .mname .msys textarea,
        .editor input[type="number"],
        .editor input[type="password"],
        .editor input[type="text"],
        .editor input[type="url"],
        .effort-control input[type="range"]::-webkit-slider-thumb,
        .effort-ticks i,
        .eslide .fill,
        .eslide .knob,
        .eslide.drag .fill,
        .eslide.drag .knob,
        .field,
        .fold,
        .fold svg,
        .guide-agent,
        .gw-keys > .acc > .grip,
        .gw-keys.sorting > .acc,
        .gw-keys.sorting > .acc.dragging,
        .icon,
        .icon.pin .pin-body,
        .jt-fold svg,
        .key-edit,
        .kpi .kpi-pick,
        .kpi small .kpi-unpriced,
        .kpi.stale,
        .lan-address-controls .lan-address-text,
        .lan-address-controls .segs,
        .lan-copy,
        .led-chart g.ln,
        .led-chart line.stem,
        .led-chart rect.col,
        .led-rail i,
        .led-sum,
        .led-vias,
        .link,
        .mask-try-in,
        .mchip,
        .nav-fold,
        .nav-gl-chev,
        .nav-gl-fold[aria-expanded="false"] > .nav-gl-chev,
        .nav-hl,
        .nav-hl.still,
        .nav-morph #nav button[data-view="agents"],
        .nav-morph #nav button[data-view="artifacts"],
        .nav-morph #nav button[data-view="gateway"],
        .nav-morph #nav button[data-view="groups"],
        .nav-morph #nav button[data-view="library"],
        .nav-morph #nav button[data-view="masking"],
        .nav-morph #nav button[data-view="plugins"],
        .nav-morph #nav button[data-view="providers"],
        .nav-morph #nav button[data-view="routing"],
        .nav-morph #nav button[data-view="sessions"],
        .nav-morph #nav button[data-view="usage"],
        .nav-morph #side,
        .nav-morph #sideToggle,
        .nav-morph .brand,
        .nav-morph .top .actions,
        .nav-morph .view:not([hidden]),
        .nav-pages-list.sorting > .pm-item,
        .nav-pages-list.sorting > .pm-item.dragging,
        .nav-pages-menu .grip,
        .nav-sub > button,
        .nav-sub > button > :is(svg, .nav-s-ic),
        .opt,
        .panel-usage :is(.pu-tot, .pu-card),
        .pc-field,
        .pc-field > svg,
        .pc-x,
        .pm-partners .sponsor-me,
        .pop li.fold .chev,
        .pq-alist > .pq-arow.dragging,
        .pq-alist.sorting > .pq-arow,
        .pq-arow .pq-ahandle::before,
        .pq-fix,
        .pq-mode,
        .pq-more,
        .pq-opts-fold,
        .pq-opts-fold svg,
        .pq-pick,
        .pq-use,
        .prefs .val .discord,
        .prefs .val .github,
        .provider .chev,
        .proxy-member .grip,
        .proxy-members .proxy-member.dragging,
        .proxy-members.sorting .proxy-member,
        .proxy-segs input.proxy,
        .proxy-segs input.proxy-credential,
        .ptabs button,
        .pv-glist > .row .pv-handle::before,
        .pv-glist > .row.dragging,
        .pv-glist.sorting > .row,
        .quota-acct-fold,
        .quota-acct-fold svg,
        .quota-curve .qc-plot,
        .quota-refresh,
        .rail-item,
        .rail-item .ic,
        .rail-thumb,
        .rail-tip,
        .rail-tip.on,
        .range-menu .rm-pin,
        .row.agent.open .ag-body,
        .row.agent.open .ag-open,
        .row.agent.open .ag-sum .chev,
        .row.agent:hover .ag-sum .mi,
        .row.agent:hover .ag-sum .mi-in,
        .row.pref .proto.pick,
        .row.pref .proto.pick svg,
        .row.pref .proto.pick.lan-interface,
        .row.pref .sub .sub-more,
        .row.pref.lan-address-row,
        .row.provider,
        .row.stat .us-more,
        .row.stat.us-other .us-other-chev svg,
        .search-key-list > .acc > .grip,
        .search-key-list.sorting > .acc,
        .search-key-list.sorting > .acc.dragging,
        .search-unit > .grip,
        .seg button,
        .sess-card.stale .sess-shape,
        .sess-card.stale .sess-skills,
        .sess-card.stale .sess-tools-cols,
        .sess-card.stale .sess-tops,
        .sess-indexing.known .si-bar i,
        .sess-pick svg,
        .sess-shape .plot i,
        .set-hint,
        .sheet .find,
        .sheet .sponsor-me,
        .side-bar,
        .side-bar > i,
        .side-bar.drag,
        .side-bar.on,
        .side-toggle .st-pane,
        .status,
        .sub-menu svg,
        .subscription-head .us-more,
        .subscription-remote > .subscription-bound.dragging,
        .subscription-remote.sorting > .subscription-bound,
        .subscription-usage > .subscription-card.dragging,
        .subscription-usage.sorting > .subscription-card,
        .text,
        .thumb,
        .thumb.still,
        .tile,
        .update,
        .update-hide,
        .us-handle::before,
        .us-hid .us-hidline svg,
        .usage-cost,
        .usage-cost .unpriced.pick,
        .usage-range-menu svg,
        .use,
        .view-ends,
        .view-ends.on,
        .view-ends:focus-within,
        .warm-at input.at,
        .warm-tabs button,
        .wincap button,
        .window-rm,
        :is(.nav-s, #nav button, #prefs) > :is(svg, .nav-ic, .nav-s-ic).lit,
        :root[data-motion="reduce"] .set-hint,
        body.panel .row.agent,
        body.side-nav #nav .nav-gl-fold,
        body.side-nav #nav > button[data-plugin-page]::before,
        body.side-nav #nav.hl-on button[data-view],
        body.side-nav #nav.hl-on button[data-view] .nav-ic,
        body.side-nav :is(#nav button, #prefs).can-fold > .nav-fold,
        body.web .sub-menu svg,
        body:not(.side-nav) #addSheet > .row-head::before,
        body:not(.side-nav) #view-settings .set-head::before,
        html.theming,
        input.words{
          transition-duration:0.01s!important;
          transition-delay:0s!important;
        }
        body.side-nav #nav > .nav-top-hl:not([hidden]),
        .nav-hl, .rail-thumb,
        .gw-keys.sorting > .acc.dragging,
        .nav-pages-list.sorting > .pm-item.dragging,
        .accts.sorting > .dragging{will-change:auto!important}
        html{scroll-behavior:auto!important}

        /* (5) 原样保留：滚动条隐藏 + 隐藏 footer/页脚里指向 http(s) 的外链 */
        ::-webkit-scrollbar{display:none!important;width:0!important;height:0!important}
        html,body{scrollbar-width:none!important;-ms-overflow-style:none!important}
        footer a[href^="http"],.footer a[href^="http"],
        [class*="footer"] a[href^="http"],[id*="footer"] a[href^="http"],
        [class*="powered"] a[href^="http"],[id*="powered"] a[href^="http"]{
            display:none!important
        }
    """.trimIndent().also { nativeCssCache = it }
    val js = nativeCssJsCache ?: buildString {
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
    }.also { nativeCssJsCache = it }
    view.evaluateJavascript(js, null)
}

private fun hostOf(url: String?): String? {
    if (url.isNullOrBlank()) return null
    return runCatching { Uri.parse(url).host?.lowercase() }.getOrNull()
}
