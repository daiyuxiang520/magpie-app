package com.usemagpie.app.core

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 只更新 magpie 网关二进制，不重装 App。
 *
 * 清单来自自有服务器（与 App 更新源同域），比 GitHub 快得多：
 *   { "version": "0.1.6031", "url": ".../gw/magpie", "sha256": "...", "size": 101777704 }
 * 若服务器清单拿不到，回退到 GitHub release（慢，但可用）。
 *
 * 下载到 filesDir/gateway-bin/magpie；该目录由 App 自己创建，
 * SELinux 标签是 app_data_file，带 x 位即可直接 exec（已实测）。
 */
object GatewayUpdater {

    private const val GH_API = "https://api.github.com/repos/yetone/magpie-releases/releases/latest"
    private const val GH_ASSET = "magpie-cli-android-arm64"

    data class Release(
        val version: String,
        val url: String,
        val sha256: String,
        val size: Long,
    )

    data class CheckResult(
        val ok: Boolean,
        val release: Release? = null,
        val current: String = "",
        val hasUpdate: Boolean = false,
        val source: String = "",
        val error: String? = null,
    )

    fun binDir(ctx: Context): File = File(ctx.filesDir, "gateway-bin").apply { mkdirs() }
    fun binFile(ctx: Context): File = File(binDir(ctx), "magpie")

    /** 当前正在跑的网关版本：从 magpie 自己写的 gateway.json 里读。 */
    fun currentVersion(ctx: Context): String = try {
        val f = File(ctx.filesDir, "gateway/.config/magpie/gateway.json")
        if (!f.exists()) "" else JSONObject(f.readText()).optString("version", "")
    } catch (_: Exception) { "" }

    /** 已下载但未启用的二进制版本（下载时写下的标记）。 */
    fun stagedVersion(ctx: Context): String = try {
        File(binDir(ctx), "version.txt").takeIf { it.exists() }?.readText()?.trim().orEmpty()
    } catch (_: Exception) { "" }

    private fun manifestUrls(ctx: Context): List<String> {
        val feeds = listOf(
            Settings.get(ctx).state.value.feedUrl,
            UpdateChecker.FALLBACK_FEED,
        ).map { it.trim() }.filter { it.isNotBlank() }.distinct()
        // feed 形如 .../magpie-app/version.json → 同级 gw/gw.json
        return feeds.mapNotNull { f ->
            val base = f.substringBeforeLast('/', "")
            if (base.isBlank()) null else "$base/gw/gw.json"
        }.distinct()
    }

    fun check(ctx: Context, timeoutMs: Int = 12000): CheckResult {
        val cur = stagedVersion(ctx).ifBlank { currentVersion(ctx) }

        // 1) 依次尝试主源 / 备用源的 gw.json
        for (mu in manifestUrls(ctx)) {
            var c: HttpURLConnection? = null
            try {
                c = (URL(mu).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"; connectTimeout = timeoutMs; readTimeout = timeoutMs
                    setRequestProperty("User-Agent", "magpie-app")
                }
                if (c.responseCode in 200..299) {
                    val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                    val ver = o.optString("version", "")
                    val url = o.optString("url", "")
                    if (ver.isNotBlank() && url.isNotBlank()) {
                        val rel = Release(ver, url, o.optString("sha256", ""), o.optLong("size", 0))
                        return CheckResult(true, rel, cur, cur.isBlank() || ver != cur, "服务器")
                    }
                }
            } catch (_: Exception) {
            } finally { c?.disconnect() }
        }

        // 2) 回退 GitHub
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(GH_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"; connectTimeout = timeoutMs; readTimeout = timeoutMs
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "magpie-app")
            }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) return CheckResult(false, current = cur, error = "HTTP $code")
            val o = JSONObject(body)
            val tag = o.optString("tag_name", "").removePrefix("v")
            val assets = o.optJSONArray("assets")
            var url = ""; var size = 0L
            if (assets != null) for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                if (a.optString("name") == GH_ASSET) {
                    url = a.optString("browser_download_url", ""); size = a.optLong("size", 0); break
                }
            }
            if (tag.isBlank() || url.isBlank()) return CheckResult(false, current = cur, error = "上游无资源")
            val rel = Release(tag, url, "", size)
            CheckResult(true, rel, cur, cur.isBlank() || tag != cur, "GitHub")
        } catch (e: Exception) {
            CheckResult(false, current = cur, error = e.message ?: e.javaClass.simpleName)
        } finally { conn?.disconnect() }
    }

    /** 下载并校验；成功返回 null，失败返回错误文本。支持国内镜像回退。 */
    fun download(ctx: Context, rel: Release, onProgress: (Int) -> Unit): String? {
        val tmp = File(binDir(ctx), "magpie.part")
        // GitHub release 资源（objects.githubusercontent.com）在国内/流量下经常卡住，
        // 依次尝试原地址与几个公共加速镜像；每个候选都有连接/读取超时，卡住会自动换下一个。
        val candidates = buildList {
            add(rel.url)
            if (rel.url.startsWith("https://github.com/")) {
                // 实测：gh-proxy.com 可用（其余多数被墙/超时），放前面少等。
                add("https://gh-proxy.com/" + rel.url)
                add("https://gh-proxy.net/" + rel.url)
                add("https://ghproxy.net/" + rel.url)
                add("https://ghfast.top/" + rel.url)
            }
        }.filter { it.startsWith("http") }.distinct()

        var lastErr = "下载失败"
        for (u in candidates) {
            var conn: HttpURLConnection? = null
            try {
                runCatching { tmp.delete() }
                onProgress(0)
                conn = (URL(u).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"; connectTimeout = 15000; readTimeout = 30000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "magpie-app")
                }
                val code = conn.responseCode
                if (code !in 200..299) { lastErr = "下载失败 HTTP $code"; continue }
                val total = conn.contentLengthLong.takeIf { it > 0 } ?: rel.size
                var done = 0L
                conn.inputStream.use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n); done += n
                            if (total > 0) onProgress(((done * 100) / total).toInt().coerceIn(0, 100))
                        }
                    }
                }
                if (total > 0 && done != total) { lastErr = "大小不符：$done / $total"; continue }
                if (done < 1024 * 1024) { lastErr = "文件过小（$done 字节）"; continue }
                if (rel.sha256.isNotBlank()) {
                    val got = sha256(tmp)
                    if (!got.equals(rel.sha256, ignoreCase = true)) { lastErr = "sha256 不匹配"; continue }
                }
                val target = binFile(ctx)
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) { lastErr = "写入失败"; continue }
                runCatching { target.setExecutable(true, false) }
                File(binDir(ctx), "version.txt").writeText(rel.version)
                return null
            } catch (e: Exception) {
                lastErr = e.message ?: e.javaClass.simpleName
            } finally { conn?.disconnect() }
        }
        runCatching { tmp.delete() }
        return lastErr
    }

    private fun sha256(f: File): String {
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

    /** 放弃已下载的二进制，回到 APK 内置版本。 */
    fun revert(ctx: Context) {
        runCatching { binFile(ctx).delete() }
        runCatching { File(binDir(ctx), "version.txt").delete() }
    }
}
