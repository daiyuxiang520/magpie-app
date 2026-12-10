package com.usemagpie.app.core

import com.usemagpie.app.BuildConfig

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.URL

/**
 * App 自身版本检测。
 *
 * 请求更新源上的 version.json（结构与车机那套 update.json 同思路）：
 * {
 *   "versionCode": 3,
 *   "versionName": "0.1.6003",
 *   "apkUrl": "http://host:port/magpie-app.apk",
 *   "sha256": "…",
 *   "size": 90000000,
 *   "changelog": "- 修复…\n- 新增…",
 *   "publishedAt": "2026-12-09T14:00:00Z",
 *   "minSdk": 24
 * }
 *
 * 只负责“有没有新版”，下载安装交给系统包安装器。
 */
object UpdateChecker {

    /** 默认更新源；设置里可改。 */
    val DEFAULT_FEED: String = BuildConfig.FEED_URL.trim()

    @Serializable
    data class Feed(
        val versionCode: Int = 0,
        val versionName: String = "",
        val apkUrl: String = "",
        val sha256: String = "",
        val size: Long = 0,
        val changelog: String = "",
        val publishedAt: String = "",
        val minSdk: Int = 24,
        val force: Boolean = false,
    )

    data class Result(
        val ok: Boolean,
        val installedCode: Int = 0,
        val installedName: String = "",
        val feed: Feed? = null,
        val hasUpdate: Boolean = false,
        val error: String? = null,
        val checkedAt: Long = 0,
        val feedUrl: String = "",
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }

    suspend fun check(feedUrl: String, installedCode: Int, installedName: String): Result =
        withContext(Dispatchers.IO) {
            if (feedUrl.isBlank()) {
                return@withContext Result(
                    ok = false, error = "未配置更新源", installedCode = installedCode,
                    installedName = installedName, checkedAt = System.currentTimeMillis(),
                )
            }
            try {
                val url = URL(feedUrl)
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 12000
                    readTimeout = 20000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "magpie-app-android/${installedName}")
                    setRequestProperty("Accept", "application/json")
                    // 避免拿到代理/中间层的缓存旧版
                    setRequestProperty("Cache-Control", "no-cache")
                }
                val code = conn.responseCode
                if (code != 200) {
                    return@withContext Result(
                        ok = false, error = "HTTP $code", installedCode = installedCode,
                        installedName = installedName, checkedAt = System.currentTimeMillis(), feedUrl = feedUrl,
                    )
                }
                val text = conn.inputStream.bufferedReader().readText()
                conn.disconnect()
                val feed = json.decodeFromString<Feed>(text)
                Result(
                    ok = true,
                    installedCode = installedCode,
                    installedName = installedName,
                    feed = feed,
                    hasUpdate = feed.versionCode > installedCode,
                    checkedAt = System.currentTimeMillis(),
                    feedUrl = feedUrl,
                )
            } catch (e: Exception) {
                Result(
                    ok = false, error = e.message?.take(160), installedCode = installedCode,
                    installedName = installedName, checkedAt = System.currentTimeMillis(), feedUrl = feedUrl,
                )
            }
        }
}
