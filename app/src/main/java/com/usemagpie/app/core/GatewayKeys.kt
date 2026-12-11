package com.usemagpie.app.core

import android.content.Context
import android.os.SystemClock
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL

/**
 * magpie 网关密钥的读取与自检。
 *
 * magpie 只认它自己数据目录里的 `.config/magpie/caller-keys.json`
 * （结构：[{id,name,secret}]），由 magpie 面板的 Gateway 页创建。
 * 本 App 与 magpie 共用同一个 HOME，所以可以直接读出来展示/复制，
 * 但不能伪造——伪造的 key 一定 401。
 */
object GatewayKeys {

    data class Key(val id: String, val name: String, val secret: String)

    fun file(ctx: Context): File =
        File(ctx.filesDir, "gateway/.config/magpie/caller-keys.json")

    // ── mtime 缓存 ─────────────────────────────────────────────────────────────
    // 首页每 2.5s 调一次 read()，而 caller-keys.json 只会在面板里建 key 时变。
    // 命中时只做一次 stat，不读文件、不解析。

    /** 文件指纹；文件不存在时用 (-1, -1)，「还没生成」这个状态也能被缓存。 */
    private data class Stamp(val mtime: Long, val size: Long)

    private class Cached(val path: String, val stamp: Stamp, val value: List<Key>)

    private val cacheLock = Any()

    @Volatile
    private var cache: Cached? = null

    private fun stampOf(f: File): Stamp {
        val mtime = f.lastModified() // 不存在或读不到时返回 0
        return if (mtime == 0L) Stamp(-1L, -1L) else Stamp(mtime, f.length())
    }

    /** 丢弃缓存；add() 成功（以及外部直接改过文件）后调用。 */
    fun invalidateCache() {
        synchronized(cacheLock) { cache = null }
    }

    /** 读取全部可用网关密钥；文件不存在或格式异常时返回空列表。 */
    fun read(ctx: Context): List<Key> {
        val f = file(ctx)
        // 先取指纹再读内容：取完指纹文件若又变了，下一轮必然失配重建，不会钉住旧内容。
        val stamp = stampOf(f)
        val path = f.path
        synchronized(cacheLock) {
            val hit = cache
            if (hit != null && hit.path == path && hit.stamp == stamp) return hit.value
        }
        val value = parse(f)
        synchronized(cacheLock) { cache = Cached(path, stamp, value) }
        return value
    }

    /** 真正读盘+解析，只在缓存未命中时跑。 */
    private fun parse(f: File): List<Key> {
        if (!f.exists()) return emptyList()
        return try {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val secret = o.optString("secret", "")
                if (secret.isBlank()) null
                else Key(o.optString("id", ""), o.optString("name", "未命名"), secret)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** 把密钥写回 caller-keys.json（App 代用户添加时用，保留原有条目）。 */
    fun add(ctx: Context, name: String, secret: String): Boolean {
        val f = file(ctx)
        val arr = try { if (f.exists()) JSONArray(f.readText()) else JSONArray() } catch (_: Exception) { JSONArray() }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("secret") == secret) return true
        }
        val id = (1..24).joinToString("") { "0123456789abcdef".random().toString() }
        arr.put(org.json.JSONObject().apply {
            put("id", id)
            put("name", name)
            put("secret", secret)
        })
        return try {
            f.parentFile?.mkdirs()
            f.writeText(arr.toString(2))
            invalidateCache() // 刚写过文件，首页/设置页下一轮必须看到新 key
            true
        } catch (_: Exception) { false }
    }

    data class TestResult(val ok: Boolean, val message: String, val modelCount: Int = 0)

    /** 用给定 key 请求 /v1/models，验证网关是否认可。 */
    fun test(port: Int, key: String, timeoutMs: Int = 8000): TestResult {
        if (key.isBlank()) return TestResult(false, "密钥为空")
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("http://127.0.0.1:$port/v1/models").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("Authorization", "Bearer $key")
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code in 200..299) {
                val n = try {
                    org.json.JSONObject(body).optJSONArray("data")?.length() ?: 0
                } catch (_: Exception) { 0 }
                TestResult(true, "连接成功，可用模型 $n 个", n)
            } else {
                val msg = try {
                    org.json.JSONObject(body).optJSONObject("error")?.optString("message") ?: "HTTP $code"
                } catch (_: Exception) { "HTTP $code" }
                TestResult(false, msg)
            }
        } catch (e: Exception) {
            TestResult(false, e.message ?: e.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * 本机对局域网可见的 IPv4（给「其他设备接入」提示用）。
     *
     * 枚举全部网卡 + 解析地址不算便宜，而首页每 2.5 秒就要一次，IP 却几乎不变
     * （换 Wi-Fi 才会变）。这里加 10 秒缓存，既不会显示陈旧地址太久，
     * 又把枚举频率从每分钟 24 次降到 6 次。
     */
    fun localIPv4(): String? {
        val now = SystemClock.elapsedRealtime()
        val cached = ipv4Cache
        if (cached != null && now - cached.at < IPV4_TTL_MS) return cached.value
        val v = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress }
                ?.hostAddress
        } catch (_: Exception) { null }
        ipv4Cache = IpCache(v, now)
        return v
    }

    private class IpCache(val value: String?, val at: Long)

    @Volatile
    private var ipv4Cache: IpCache? = null

    private const val IPV4_TTL_MS = 10_000L
}
