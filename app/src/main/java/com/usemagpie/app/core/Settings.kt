package com.usemagpie.app.core

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom

/**
 * 应用设置。用 SharedPreferences 承担持久化（比 DataStore 少一个依赖、同步读取无坑），
 * 对外以 StateFlow 暴露，符合 MVVM + Flow 的用法。
 *
 * 注意：网关密钥（gateway key）不归本 App 生成 —— magpie 只认它自己
 * `.config/magpie/caller-keys.json` 里的密钥，本 App 伪造的 key 必然 401。
 * 这里只保存用户从面板复制来的 key（可为空）。
 */
class Settings private constructor(
    private val sp: SharedPreferences,
    private val app: Context? = null,
) {

    data class Snapshot(
        val panelPort: Int = 3430,
        val gatewayPort: Int = 3425,
        val autoStart: Boolean = true,
        val allowLan: Boolean = false,
        val webKey: String = "",
        val gatewayKey: String = "",
        val feedUrl: String = UpdateChecker.DEFAULT_FEED,
        /**
         * 省电档位：true＝省电优先（默认），false＝响应优先。
         * 新增字段一律「带默认值 + 只在 load() 里给默认」，旧版本写下的 prefs 缺这个 key 时
         * 走 getBoolean(KEY_SAVER, true)，不需要迁移代码，也不会改变任何已有 key 的名字。
         */
        val batterySaver: Boolean = true,
        /**
         * 每日请求数上限：0＝不启用（默认）。超过阈值时由 LimitWatcher 发一条独立提醒。
         * 与 batterySaver 同样「带默认值 + 只在 load() 里读 sp」，旧 prefs 缺 key 自然回落 0。
         */
        val dailyReqLimit: Int = 0,
        /** 每日失败数上限：0＝不启用（默认）。 */
        val dailyFailLimit: Int = 0,
    )

    private val _state = MutableStateFlow(load())
    val state: StateFlow<Snapshot> = _state.asStateFlow()

    private fun load(): Snapshot {
        var webKey = sp.getString(KEY_WEB, null) ?: ""
        if (webKey.isBlank()) { webKey = genKey(); sp.edit().putString(KEY_WEB, webKey).apply() }
        val gatewayKey = sp.getString(KEY_GATEWAY_KEY, null) ?: ""
        return Snapshot(
            panelPort = sp.getInt(KEY_PANEL_PORT, 3430),
            gatewayPort = sp.getInt(KEY_GW_PORT, 3425),
            autoStart = sp.getBoolean(KEY_AUTO, true),
            allowLan = sp.getBoolean(KEY_LAN, false),
            webKey = webKey,
            gatewayKey = gatewayKey,
            feedUrl = migrateFeed(sp.getString(KEY_FEED, null)),
            batterySaver = sp.getBoolean(KEY_SAVER, true),
            dailyReqLimit = sp.getInt(KEY_DAILY_REQ_LIMIT, 0).coerceAtLeast(0),
            dailyFailLimit = sp.getInt(KEY_DAILY_FAIL_LIMIT, 0).coerceAtLeast(0),
        )
    }

    /** 未配置时回落到构建期注入的默认值（可能为空＝不检查更新）。 */
    private fun migrateFeed(raw: String?): String {
        val v = raw?.trim().orEmpty()
        return v.ifBlank { UpdateChecker.DEFAULT_FEED }
    }

    fun setPanelPort(p: Int) { val v = p.coerceIn(1024, 65535); sp.edit().putInt(KEY_PANEL_PORT, v).apply(); _state.value = _state.value.copy(panelPort = v) }
    fun setGatewayPort(p: Int) { val v = p.coerceIn(1024, 65535); sp.edit().putInt(KEY_GW_PORT, v).apply(); _state.value = _state.value.copy(gatewayPort = v) }
    fun setAutoStart(b: Boolean) { sp.edit().putBoolean(KEY_AUTO, b).apply(); _state.value = _state.value.copy(autoStart = b) }
    fun setAllowLan(b: Boolean) { sp.edit().putBoolean(KEY_LAN, b).apply(); _state.value = _state.value.copy(allowLan = b) }
    fun setFeedUrl(u: String) { val v = u.trim(); sp.edit().putString(KEY_FEED, v).apply(); _state.value = _state.value.copy(feedUrl = v) }
    fun setGatewayKey(k: String) { val v = k.trim(); sp.edit().putString(KEY_GATEWAY_KEY, v).apply(); _state.value = _state.value.copy(gatewayKey = v) }
    /** 省电档位开关。切换后立即取消旧档位排的闹钟/Job 并按新档位重排（KeepAlive.applyPowerProfile）。 */
    fun setBatterySaver(b: Boolean) {
        sp.edit().putBoolean(KEY_SAVER, b).apply()
        _state.value = _state.value.copy(batterySaver = b)
        val ctx = app ?: return
        try { KeepAlive.applyPowerProfile(ctx) } catch (_: Exception) {}
    }

    /** 每日请求数上限。0＝关闭；coerceAtLeast(0) 防止负数。 */
    fun setDailyReqLimit(v: Int) {
        val n = v.coerceAtLeast(0)
        sp.edit().putInt(KEY_DAILY_REQ_LIMIT, n).apply()
        _state.value = _state.value.copy(dailyReqLimit = n)
    }
    /** 每日失败数上限。0＝关闭。 */
    fun setDailyFailLimit(v: Int) {
        val n = v.coerceAtLeast(0)
        sp.edit().putInt(KEY_DAILY_FAIL_LIMIT, n).apply()
        _state.value = _state.value.copy(dailyFailLimit = n)
    }

    fun regenerateWebKey(): String { val k = genKey(); sp.edit().putString(KEY_WEB, k).apply(); _state.value = _state.value.copy(webKey = k); return k }

    val panelHost: String get() = if (_state.value.allowLan) "0.0.0.0" else "127.0.0.1"
    val panelUrl: String get() = "http://127.0.0.1:${_state.value.panelPort}/?k=${_state.value.webKey}"

    companion object {
        private const val PREF = "magpie_settings"
        private const val KEY_PANEL_PORT = "panel_port"
        private const val KEY_GW_PORT = "gateway_port"
        private const val KEY_AUTO = "auto_start"
        private const val KEY_LAN = "allow_lan"
        private const val KEY_WEB = "web_key"
        private const val KEY_GATEWAY_KEY = "gateway_key"
        private const val KEY_FEED = "feed_url"
        private const val KEY_SAVER = "battery_saver"
        private const val KEY_DAILY_REQ_LIMIT = "daily_req_limit"
        private const val KEY_DAILY_FAIL_LIMIT = "daily_fail_limit"

        @Volatile private var INSTANCE: Settings? = null

        fun get(context: Context): Settings =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Settings(
                    context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE),
                    context.applicationContext,
                ).also { INSTANCE = it }
            }

        private val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
        fun genKey(): String {
            val r = SecureRandom()
            val sb = StringBuilder(32)
            repeat(32) { sb.append(alphabet[r.nextInt(alphabet.length)]) }
            return sb.toString()
        }
        fun genSecure(len: Int = 32): String {
            val r = SecureRandom(); val b = ByteArray(len)
            r.nextBytes(b); return b.joinToString("") { "%02x".format(it) }
        }
    }
}
