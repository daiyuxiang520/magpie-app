package com.usemagpie.app.core

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * 网关组（GatewayService / GatewayManager / GatewayUpdater / GatewayState）的公共常量、工具与纯逻辑。
 *
 * 这里只放本组共用的东西；纯函数不依赖 Android framework，可直接跑 JVM 单测。
 * 拆分时行为与原实现逐字一致，只搬运不改逻辑。
 */
object GatewayCommon {
    /** 面板 / 网关绑定地址：允许局域网时对外，否则仅本机。 */
    fun bindHost(allowLan: Boolean): String = if (allowLan) "0.0.0.0" else "127.0.0.1"

    /** 自愈退避时长（第 2 次及以后的连续失败）：1→30s，2→60s，≥3→120s 封顶。 */
    fun backoffMs(failures: Int, watchdogMs: Long = 30_000L, maxBackoffMs: Long = 120_000L): Long = when {
        failures <= 1 -> watchdogMs
        failures == 2 -> 60_000L
        else -> maxBackoffMs
    }

    /** 看门狗周期：省电档 30s；响应优先档 15s。 */
    fun watchdogIntervalMs(batterySaver: Boolean, slowMs: Long = 30_000L, fastMs: Long = 15_000L): Long =
        if (batterySaver) slowMs else fastMs

    /** 通知文案签名；任一参与字段变化才触发推送。 */
    fun notifSignature(phase: String, c: GatewayNotifyContent): String =
        "$phase|${c.title}|${c.text}|${c.sub}|${c.big}"

    /** 通知阶段文案。 */
    fun phaseLabel(phase: GatewayPhase): String = when (phase) {
        GatewayPhase.RUNNING -> "运行中"
        GatewayPhase.STARTING -> "启动中"
        GatewayPhase.ERROR -> "异常"
        GatewayPhase.STOPPED -> "已停止"
    }

    /** 通知阶段色调（ARGB）。 */
    fun phaseColor(phase: GatewayPhase): Int = when (phase) {
        GatewayPhase.RUNNING -> 0xFF2E9E5B.toInt()
        GatewayPhase.STARTING -> 0xFFE8A33D.toInt()
        GatewayPhase.ERROR -> 0xFFE5484D.toInt()
        GatewayPhase.STOPPED -> 0xFF7A8794.toInt()
    }

    /** 截断长文本到 [max] 个字符，超出用省略号。 */
    fun shorten(raw: String, max: Int): String {
        val t = raw.trim()
        return if (t.length <= max) t else t.take(max - 1) + "…"
    }

    /** 把进程退出码翻译成人话，便于排查「后台挂久了就停」。 */
    fun exitReason(code: Int): String = when (code) {
        0 -> "正常退出"
        137, 9 -> "被系统杀死（SIGKILL，常见于内存回收/后台冻结）"
        143, 15 -> "收到 SIGTERM"
        else -> "异常退出 code=$code"
    }

    /** 状态判定：给定 running / portUp / userStopped / 启动宽限期，得出通知阶段与原因。 */
    fun decidePhase(
        running: Boolean,
        portUp: Boolean,
        userStopped: Boolean,
        lastError: String?,
        sinceStartMs: Long,
        startingGraceMs: Long = 30_000L,
    ): Pair<GatewayPhase, String?> = when {
        userStopped -> GatewayPhase.STOPPED to null
        !running -> if (lastError != null) GatewayPhase.ERROR to lastError else GatewayPhase.STARTING to null
        portUp -> GatewayPhase.RUNNING to null
        sinceStartMs < startingGraceMs -> GatewayPhase.STARTING to null
        else -> GatewayPhase.ERROR to "面板端口未响应"
    }

    /** 计算折叠态通知正文。 */
    fun notifBody(phase: GatewayPhase, req: Long, fail: Long, reason: String?): String = when (phase) {
        GatewayPhase.RUNNING -> if (fail > 0) "今日 $req 次 · 失败 $fail" else "今日 $req 次"
        GatewayPhase.STARTING -> "正在启动"
        GatewayPhase.ERROR -> "已中断：${shorten(reason ?: "未知原因", 32)}"
        GatewayPhase.STOPPED -> "已停止"
    }

    /** 计算展开态通知正文。 */
    fun notifBig(
        panelAddr: String,
        gwAddr: String,
        uptimeText: String,
        req: Long,
        fail: Long,
        lastErrorModel: String?,
        lastErrorStatus: Int,
        phase: GatewayPhase,
        reason: String?,
    ): String = StringBuilder(96).apply {
        append("面板 ").append(panelAddr).append(" · 网关 ").append(gwAddr)
        append('\n').append("已运行 ").append(uptimeText)
            .append(" · 今日 ").append(req).append(" 次")
        if (fail > 0) append(" · 失败 ").append(fail)
        if (fail > 0 && lastErrorModel != null) {
            append('\n').append("最近错误 ").append(shorten(lastErrorModel, 18))
                .append(' ').append(lastErrorStatus)
        }
        if (phase == GatewayPhase.ERROR) {
            append('\n').append("原因 ").append(shorten(reason ?: "未知", 40))
        }
    }.toString()

    /** 文件 SHA-256 小写十六进制。 */
    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(f).use { ins ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = ins.read(buf); if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** 由主/备用 feed 推导 gw.json 清单地址（去重、过滤空值）。 */
    fun manifestUrls(feeds: List<String>, fallback: String): List<String> =
        listOf(feeds, listOf(fallback)).flatten()
            .map { it.trim() }.filter { it.isNotBlank() }.distinct()
            .mapNotNull { f ->
                val base = f.substringBeforeLast('/', "")
                if (base.isBlank()) null else "$base/gw/gw.json"
            }.distinct()

    /** 镜像候选列表：GitHub release 资源加常用加速镜像。 */
    fun downloadCandidates(url: String): List<String> = buildList {
        add(url)
        if (url.startsWith("https://github.com/")) {
            add("https://gh-proxy.com/" + url)
            add("https://gh-proxy.net/" + url)
            add("https://ghproxy.net/" + url)
            add("https://ghfast.top/" + url)
        }
    }.filter { it.startsWith("http") }.distinct()

    /** 从 /proc 里筛出属于本 App 的 libmagpie 进程 pid。 */
    fun gatewayPids(nativeDir: String, filesDir: String, myPid: Int): List<Int> = try {
        File("/proc").listFiles()?.mapNotNull { d ->
            val pid = d.name.toIntOrNull() ?: return@mapNotNull null
            if (pid == myPid) return@mapNotNull null
            val cmd = runCatching { File(d, "cmdline").readBytes().toString(Charsets.UTF_8).trim('\u0000', ' ') }.getOrNull()
                ?: return@mapNotNull null
            if (cmd.contains("libmagpie.so") && (cmd.contains(nativeDir) || cmd.contains(filesDir))) pid else null
        }.orEmpty()
    } catch (_: Exception) {
        emptyList()
    }

    /** 解析网关启动横幅里的面板 key（不足 16 位不接受）。 */
    private val webKeyInLine = Regex("[?&]k=([A-Za-z0-9._~-]{16,})")

    fun bannerWebKey(line: String): String? {
        val isBanner = line.contains("magpie web on") ||
            (line.contains("magpie web") && line.contains("http"))
        return if (isBanner && line.contains("?k=")) webKeyInLine.find(line)?.groupValues?.getOrNull(1) else null
    }

    /** 从网关 HTTP 根响应中提取版本号。 */
    private val versionInJson = Regex("\"version\"[ ]*:[ ]*\"([^\"]+)\"")

    fun versionFromBody(body: String): String? = versionInJson.find(body)?.groupValues?.getOrNull(1)

    /** 启动前台服务的兼容调用：API26+ 用 startForegroundService，否则 startService。 */
    fun startForegroundService(context: Context, intent: android.content.Intent) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }

    /** 统一的小写（Locale.ROOT），避免土耳其语 i 问题。 */
    fun lower(s: String): String = s.lowercase(Locale.ROOT)
}
