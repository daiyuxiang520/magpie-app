package com.usemagpie.app.ui.panel

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

/**
 * 面板 WebView 预热池（单例）。
 *
 * 为什么需要它：面板前端是约 1.3MB 的 app.js + 6500 行 app.css，而 Compose 的 AndroidView factory
 * 每次进入面板页都会 new 一个新 WebView 从头下载、解析、执行这些资源，用户点开就是一段明显白等。
 * 这里在首页可见时提前用 applicationContext 建好 WebView 并把面板加载完，进面板时直接把这份
 * 已经渲染好的实例交回去，做到「点开即见」。
 *
 * 设计取舍：
 *  - 只用 applicationContext 建 WebView，绝不用 Activity context —— 后者被单例长期持有必然泄漏整个 Activity；
 *  - [release] 只把实例从父容器摘掉、保留引用（已渲染内容还在内存里，才能复用）；[destroyNow] 才真销毁；
 *  - 全程 runCatching：预热只是优化，任何一步失败都静默放弃，回落到 PanelScreen 原来的新建 WebView 路径，
 *    绝不让预热失败变成白屏或崩溃。
 *
 * 线程：WebView 只能在主线程创建/销毁，对外方法都在主线程执行（非主线程调用会自动 post 回主线程）。
 */
object PanelWebHolder {

    /** 预热 WebView 的兜底背景色（深色 surface）。PanelScreen 新建/复用时会用主题真值覆盖它。 */
    private val DEFAULT_BG = 0xFF101318.toInt()

    /** 可复用实例。null = 当前没有可复用的（从未预热 / 已销毁）。 */
    private var cached: WebView? = null

    /** 是否已经 destroy 过。WebView 没有「是否已销毁」的公开 API，只能自己记。 */
    private var destroyed = true

    /**
     * 页面是否真正加载完成（onPageFinished 过、且主框架没报错）。
     * 只看 url != about:blank 不够：网关没起 / 端口错时 url 仍是面板地址，但页面是错误页，
     * 复用它会「打开面板白屏且不显示错误态」——比新建还糟。所以必须等真加载完才算可用。
     */
    private var ready = false

    /**
     * 是否已被 PanelScreen 借走。
     * 同一个 WebView 同时挂到两处父容器必崩，所以借出期间 obtain 一律返回 null（调用方新建）。
     * release() 归还后才可再次复用。
     */
    private var leased = false

    private val mainHandler = Handler(Looper.getMainLooper())

    /** 统一在主线程执行；已经在主线程就直接跑，否则 post 过去（并吞掉异常，预热失败不影响主流程）。 */
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post { runCatching(block) }
        }
    }

    /**
     * 取一份可复用的 WebView。返回 null 表示「没有可用实例」，调用方应走新建流程。
     *
     * 可用 = 未被 destroy + 已从父容器摘除 + 已经真正加载出内容（不是 about:blank）。
     * 复用一个还没加载出内容的空页，比新建还糟（会白屏），所以这里一并排除。
     */
    @Suppress("UNUSED_PARAMETER")
    fun obtain(ctx: Context): WebView? {
        // 只能在主线程用，非主线程直接判定不可用（调用方在主线程的 AndroidView factory 里）
        if (Looper.myLooper() != Looper.getMainLooper()) return null
        val wv = cached ?: return null
        if (destroyed || leased || !ready) return null
        // 仍挂在别的父容器上时先尝试摘掉；摘不干净就不算可用（宁可新建，也不冒「同一 View 双亲」的崩）
        if (wv.parent != null) {
            runCatching { (wv.parent as? ViewGroup)?.removeView(wv) }
            if (wv.parent != null) return null
        }
        // 还没真正加载出内容（about:blank / 空）不算可用
        val u = runCatching { wv.url }.getOrNull()
        if (u.isNullOrBlank() || u == "about:blank") return null
        leased = true
        return wv
    }

    /**
     * 预热：若当前没有可复用实例，用 applicationContext 建一个 WebView、做与 PanelScreen factory
     * 一致的基础设置，然后 loadUrl(url)。已经有可用实例时是空操作（幂等）。
     *
     * @param bgArgb 背景色，调用方传当前主题的 surface（不透明），保证复用/预热与面板页观感一致。
     */
    fun preload(ctx: Context, url: String, bgArgb: Int = DEFAULT_BG) {
        // applicationContext：单例长期持有，绝不用 Activity context
        val appCtx = ctx.applicationContext
        onMain { preloadOnMain(appCtx, url, bgArgb) }
    }

    private fun preloadOnMain(appCtx: Context, url: String, bgArgb: Int) {
        runCatching {
            val existing = cached
            if (existing != null && !destroyed) {
                if (existing.parent == null) {
                    // 已经预热就绪，无需重复
                    return
                }
                // 残留在别的容器里：摘掉并丢弃，重建一份干净的
                runCatching { (existing.parent as? ViewGroup)?.removeView(existing) }
                cached = null
            }
            destroyed = true // 先进入「无可用实例」，直到新实例配置完成
            ready = false
            val wv = WebView(appCtx)
            // 先挂进池再配置：万一 applyBaseSettings 抛异常，onFailure 能把这份半成品清掉，不泄漏
            cached = wv
            destroyed = false
            applyBaseSettings(wv, bgArgb)
            // 只用来记录「是否真加载完」的探针；进面板时 PanelScreen 会换成自己的 client
            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(v: WebView?, u: String?) { ready = true }
                // 本机编译用的 android.jar 是裁剪版（没有 WebResourceRequest.isMainFrame），
                // 所以不做「主框架」判断：任何错误都按「未就绪」处理 —— 宁可退回新建，
                // 也不复用一个可能加载失败的面板页（那会白屏且不显示错误态）。
                override fun onReceivedError(v: WebView?, r: WebResourceRequest?, e: WebResourceError?) {
                    ready = false
                }
            }
            wv.loadUrl(url)
        }.onFailure {
            // 预热失败：清掉半成品，保证 obtain 一定返回 null，回落到新建路径
            runCatching { cached?.destroy() }
            cached = null
            destroyed = true
        }
    }

    /**
     * 释放：把实例从父容器摘掉，保留引用以便下次复用。不 destroy（destroy 会丢已加载内容）。
     * 用于 PanelScreen 生命周期结束（离开面板页）时调用。
     */
    fun release() {
        onMain {
            leased = false
            val wv = cached ?: return@onMain
            runCatching { (wv.parent as? ViewGroup)?.removeView(wv) }
        }
    }

    /**
     * 真正销毁并清空。用于 App 退出、或面板 key / 端口变更（旧会话作废）时调用。
     * 与 [release] 的区别：destroy 之后这份实例不可再复用。
     */
    fun destroyNow() {
        onMain {
            val wv = cached
            cached = null
            destroyed = true
            ready = false
            leased = false
            if (wv != null) {
                runCatching { (wv.parent as? ViewGroup)?.removeView(wv) }
                runCatching { wv.stopLoading() }
                runCatching { wv.destroy() }
            }
        }
    }

    /**
     * 基础设置：预热与 PanelScreen 新建/复用共用同一份实现，杜绝两条路径配置漂移。
     *
     * 与原 factory 里的设置逐项对齐：
     *  js / domStorage / database、overview 与 wide viewport、关多窗口与缩放、关 file:// 与 content://、
     *  硬件层渲染、algorithmic darkening（旧内核回落 FORCE_DARK）、背景色。
     * 长按规则与 WebViewClient 属于「每个 composition 专属」，不放在这里，由 PanelScreen 挂载时设置。
     */
    internal fun applyBaseSettings(view: WebView, bgArgb: Int) {
        val ws = view.settings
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
        // 面板只需要 http(s)：关掉本地文件与 content:// 读取
        ws.allowFileAccess = false
        ws.allowContentAccess = false
        // 不开多窗口：target=_blank / window.open 直接在同一个 WebView 里解析，由 shouldOverrideUrlLoading 接住。
        // 开 true 时每个新窗口都要 new 一个 WebView 再 destroy，面板频繁 window.open 就持续创建/销毁 —— 卡顿主因。
        ws.setSupportMultipleWindows(false)
        ws.javaScriptCanOpenWindowsAutomatically = false
        // 管理页不需要双指缩放，关掉省一层手势识别
        ws.builtInZoomControls = false
        ws.setSupportZoom(false)
        // 硬件层渲染，软件层在长列表 SPA 上滚动明显更慢
        view.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        // 【内存修复 P0】不再强制 IMPORTANT：让 WebView 使用系统默认渲染优先级（BOUND），
        // 系统在内存紧张/不可见时可回收渲染进程，降低被 ColorOS o-stop/LMK 整进程杀的概率。
        // （原 RENDERER_PRIORITY_IMPORTANT 会主动对抗系统回收，是后台高内存被杀的因素之一。）
        // 关掉滚动到边界时的拉伸/发光（overScroll）效果：那层反光要额外绘制一帧，长列表快速
        // 滚到底/顶时更费；关掉后滚动更稳，不影响正常滚动与惯性。
        view.overScrollMode = View.OVER_SCROLL_NEVER
        // 不预光栅化离屏内容：省内存与 GPU 纹理，滚动时再按需光栅化，避免一次性铺满大位图。
        // 个别老内核可能没有该设置，runCatching 兜底，失败就当没设，绝不崩。
        runCatching { ws.setOffscreenPreRaster(false) }
        // 深浅跟随：优先 algorithmic darkening（API 33+ 官方方式，经 webkit 兼容层）；
        // 旧内核回落到已废弃的 FORCE_DARK。全部 feature 守卫 + runCatching，老设备/不支持就当没设，绝不崩。
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(ws, true)
            } else if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                WebSettingsCompat.setForceDark(ws, WebSettingsCompat.FORCE_DARK_ON)
            }
        }
        // WebView 默认白底：SPA 切页重绘那一瞬会把白底露出来；设成 App 主题 surface 后不可见。
        view.setBackgroundColor(bgArgb)
    }
}
