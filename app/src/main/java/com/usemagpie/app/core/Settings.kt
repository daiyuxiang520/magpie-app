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
         * 省电档位：true＝省电优先，false＝响应优先（默认，与上游一致）。
         * 新增字段一律「带默认值 + 只在 load() 里给默认」，旧版本写下的 prefs 缺这个 key 时
         * 走 getBoolean(KEY_SAVER, true)，不需要迁移代码，也不会改变任何已有 key 的名字。
         */
        val batterySaver: Boolean = false,
        /**
         * 每日请求数上限：0＝不启用（默认）。超过阈值时由 LimitWatcher 发一条独立提醒。
         * 与 batterySaver 同样「带默认值 + 只在 load() 里读 sp」，旧 prefs 缺 key 自然回落 0。
         */
        val dailyReqLimit: Int = 0,
        /** 每日失败数上限：0＝不启用（默认）。 */
        val dailyFailLimit: Int = 0,
        /** 额度预警开关：默认开。关掉后 QuotaWatcher 是空操作。 */
        val quotaAlertOn: Boolean = true,
        /** 额度预警阈值百分比：窗口剩余低于该值时提醒；0＝关闭。默认 10。 */
        val quotaAlertPct: Int = 10,
    )

    private val _state = MutableStateFlow(load())
    val state: StateFlow<Snapshot> = _state.asStateFlow()

    private fun load(): Snapshot {
        var webKey = sp.getString(KEY_WEB, null) ?: ""
        if (webKey.isBlank()) { webKey = genKey(); sp.edit().putString(KEY_WEB, webKey).commit() }
        val gatewayKey = sp.getString(KEY_GATEWAY_KEY, null) ?: ""
        return Snapshot(
            panelPort = sp.getInt(KEY_PANEL_PORT, 3430),
            gatewayPort = sp.getInt(KEY_GW_PORT, 3425),
            autoStart = sp.getBoolean(KEY_AUTO, true),
            allowLan = sp.getBoolean(KEY_LAN, false),
            webKey = webKey,
            gatewayKey = gatewayKey,
            feedUrl = migrateFeed(sp.getString(KEY_FEED, null)),
            batterySaver = sp.getBoolean(KEY_SAVER, false),
            dailyReqLimit = sp.getInt(KEY_DAILY_REQ_LIMIT, 0).coerceAtLeast(0),
            dailyFailLimit = sp.getInt(KEY_DAILY_FAIL_LIMIT, 0).coerceAtLeast(0),
            quotaAlertOn = sp.getBoolean(KEY_QUOTA_ALERT_ON, true),
            quotaAlertPct = sp.getInt(KEY_QUOTA_ALERT_PCT, 10).let { v ->
                when {
                    v == 0 -> 0            // 0 = 关闭
                    v in 5..50 -> v        // 正常阈值
                    else -> 10             // 坏值回落默认
                }
            },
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

    /**
     * 设置面板 webKey：trim 后校验长度 >=16 且只含 [A-Za-z0-9-._~]；
     * 用 commit() 同步落盘（webKey 低频写，避免进程被杀时丢写），并同步更新内存 StateFlow。
     * 返回 true = 真的改了；非法或与当前值相同返回 false。
     */
    fun setWebKey(k: String): Boolean {
        val v = k.trim()
        if (v.length < 16) return false
        val allowed = v.all { c ->
            c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '.' || c == '_' || c == '~'
        }
        if (!allowed) return false
        if (_state.value.webKey == v) return false
        val ok = sp.edit().putString(KEY_WEB, v).commit()
        if (ok) _state.value = _state.value.copy(webKey = v)
        return ok
    }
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

    /** 额度预警开关。 */
    fun setQuotaAlertOn(b: Boolean) {
        sp.edit().putBoolean(KEY_QUOTA_ALERT_ON, b).apply()
        _state.value = _state.value.copy(quotaAlertOn = b)
    }

    /** 额度预警阈值：0＝关闭；否则 coerceIn(5, 50)。 */
    fun setQuotaAlertPct(v: Int) {
        val n = if (v <= 0) 0 else v.coerceIn(5, 50)
        sp.edit().putInt(KEY_QUOTA_ALERT_PCT, n).apply()
        _state.value = _state.value.copy(quotaAlertPct = n)
    }

    fun regenerateWebKey(): String { val k = genKey(); sp.edit().putString(KEY_WEB, k).commit(); _state.value = _state.value.copy(webKey = k); return k }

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
        private const val KEY_QUOTA_ALERT_ON = "quota_alert_on"
        private const val KEY_QUOTA_ALERT_PCT = "quota_alert_pct"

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
