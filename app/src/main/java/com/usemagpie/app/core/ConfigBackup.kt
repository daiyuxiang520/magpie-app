package com.usemagpie.app.core

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 配置导出 / 导入（重装、换机后不用手抄渠道 Key）。
 *
 * 覆盖三份数据：
 *  1. [Settings] 的 SharedPreferences 快照（端口/自启/局域网/面板 key/网关 key/更新源/省电档）
 *  2. magpie 的 `providers.json`（渠道配置，字段 id/name/preset/key/chat/responses/anthropic/catalog/website）
 *  3. magpie 的 `caller-keys.json`（网关密钥，字段 id/name/secret）
 *
 * 设计取舍（故意的，别"优化"掉）：
 *  - **导出的 key 一律明文**。渠道 key 和网关密钥如果脱敏，导回来就是一堆 `••••`，
 *    备份也就失去意义了。明文风险由 UI 侧的警示文案和用户自己保管文件来承担；
 *    JSON 里另写了 `"plaintextKeys": true`，让任何读文件的人都能一眼看出这是敏感文件。
 *  - providers.json / caller-keys.json 是 magpie 自己的数据文件，App 与 magpie 共用同一个 HOME
 *    （见 [GatewayManager.workDir]），所以导入时直接写文件；写的时候只改已知字段，
 *    provider 上其它未知字段原样保留，避免把 magpie 将来新增的配置洗掉。
 *  - provider 按 id **合并**：备份里有的 id 覆盖字段，本机独有的 provider 不删；
 *    caller key 按 secret 去重后追加（复用 [GatewayKeys.add]，它自带的去重/落盘逻辑）。
 *  - 面板 key（webKey）没有 [Settings] 的 setter（它由 App 生成），导入时直接写同一个
 *    SharedPreferences 文件；同一进程里 Settings 的 StateFlow 已是旧值，所以**要重启 App 生效**。
 *    面板 key 只在网关进程启动时通过 MAGPIE_WEB_KEY 注入，重启网关不会重读。
 */
object ConfigBackup {

    /** 备份格式版本。字段只增不改；不认识的 schema 直接拒绝，避免半套写入。 */
    const val SCHEMA = 1
    const val APP_ID = "com.usemagpie.app"
    const val MIME = "application/json"

    /** 与 core/Settings.kt 的 PREF / KEY_WEB 保持一致（那边是 private，这里只能镜像）。 */
    private const val PREF_NAME = "magpie_settings"
    private const val PREF_KEY_WEB = "web_key"

    private val PROVIDER_FIELDS = listOf(
        "name", "preset", "key", "chat", "responses", "anthropic", "catalog", "website",
    )

    enum class Fail { OK, UNSUPPORTED, PARSE, IO }

    data class ImportResult(
        val ok: Boolean,
        val fail: Fail = Fail.OK,
        val message: String = "",
        val settingsApplied: Int = 0,
        val providersAdded: Int = 0,
        val providersUpdated: Int = 0,
        val callerKeysAdded: Int = 0,
        val webKeyRestored: Boolean = false,
    ) {
        /** 导入成功后给用户的一句话。 */
        fun summary(): String =
            "已导入：设置 $settingsApplied 项 · 渠道 $providersAdded 新增/$providersUpdated 更新 · " +
                "网关密钥 $callerKeysAdded 条" + if (webKeyRestored) "；面板 key 重启 App 后生效" else ""
    }

    // ── 导出 ──

    /** 生成备份 JSON 文本（含明文 key）。 */
    fun export(ctx: Context): String {
        val s = Settings.get(ctx).state.value
        val root = JSONObject()
        root.put("schema", SCHEMA)
        root.put("app", APP_ID)
        root.put("exportedAt", isoUtc(Date()))
        root.put("exportedAtLocal", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
        root.put("version", versionName(ctx))
        root.put("plaintextKeys", true)
        root.put(
            "settings",
            JSONObject().apply {
                put("panelPort", s.panelPort)
                put("gatewayPort", s.gatewayPort)
                put("autoStart", s.autoStart)
                put("allowLan", s.allowLan)
                put("webKey", s.webKey)
                put("gatewayKey", s.gatewayKey)
                put("feedUrl", s.feedUrl)
                put("batterySaver", s.batterySaver)
            },
        )
        root.put("providers", providersRaw(ctx))
        root.put(
            "callerKeys",
            JSONArray().apply {
                GatewayKeys.read(ctx).forEach { k ->
                    put(JSONObject().apply {
                        put("id", k.id)
                        put("name", k.name)
                        put("secret", k.secret) // 明文：导入要靠它恢复网关访问
                    })
                }
            },
        )
        return root.toString(2)
    }

    /** 导出到 SAF 选中的文件，返回给用户看的成功文案。 */
    fun exportTo(ctx: Context, uri: Uri): Result<String> = try {
        val json = export(ctx)
        val out = ctx.contentResolver.openOutputStream(uri, "wt")
            ?: return Result.failure(Exception("无法写入所选文件"))
        out.use { it.write(json.toByteArray(Charsets.UTF_8)) }
        val p = Providers.list(ctx).size
        val k = GatewayKeys.read(ctx).size
        Result.success("已导出：设置 8 项 · 渠道 $p 个 · 网关密钥 $k 条（含明文 key）")
    } catch (e: Exception) {
        Result.failure(Exception(e.message ?: e.javaClass.simpleName))
    }

    /** SAF 建文件时的默认文件名。 */
    fun suggestedFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        return "magpie-config-$stamp.json"
    }

    // ── 导入 ──

    /** 从 SAF 选中的文件导入。 */
    fun importFrom(ctx: Context, uri: Uri): ImportResult = try {
        val text = ctx.contentResolver.openInputStream(uri)?.use {
            it.readBytes().toString(Charsets.UTF_8)
        } ?: return ImportResult(false, Fail.IO, "无法读取所选文件")
        importJson(ctx, text)
    } catch (e: Exception) {
        ImportResult(false, Fail.IO, e.message ?: e.javaClass.simpleName)
    }

    /** 校验 schema 后写回三份数据。任何前置校验失败都不会动现有配置。 */
    fun importJson(ctx: Context, text: String): ImportResult {
        val root = try {
            JSONObject(text)
        } catch (e: Exception) {
            return ImportResult(false, Fail.PARSE, "不是合法 JSON：${e.message ?: ""}".trim())
        }
        val schema = if (root.has("schema")) root.optInt("schema", -1) else -1
        if (schema != SCHEMA) {
            return ImportResult(false, Fail.UNSUPPORTED, "备份 schema=$schema，当前只支持 $SCHEMA")
        }
        val app = root.optString("app", "")
        if (app != APP_ID) {
            return ImportResult(false, Fail.UNSUPPORTED, "不是 magpie 的备份（app=$app）")
        }

        // 1) 设置：先取值再落地，端口互斥校验不过就不写这对端口
        val st = Settings.get(ctx)
        val cur = st.state.value
        val js = root.optJSONObject("settings")
        var n = 0
        if (js != null) {
            if (js.has("panelPort")) { st.setPanelPort(js.optInt("panelPort", cur.panelPort)); n++ }
            if (js.has("gatewayPort")) { st.setGatewayPort(js.optInt("gatewayPort", cur.gatewayPort)); n++ }
            if (st.state.value.panelPort == st.state.value.gatewayPort) {
                // 备份里两个端口撞了：退回导入前的值，别让网关起不来
                st.setPanelPort(cur.panelPort)
                st.setGatewayPort(cur.gatewayPort)
            }
            if (js.has("autoStart")) { st.setAutoStart(js.optBoolean("autoStart", cur.autoStart)); n++ }
            if (js.has("allowLan")) { st.setAllowLan(js.optBoolean("allowLan", cur.allowLan)); n++ }
            if (js.has("feedUrl")) { st.setFeedUrl(js.optString("feedUrl", cur.feedUrl)); n++ }
            if (js.has("gatewayKey")) { st.setGatewayKey(js.optString("gatewayKey", "")); n++ }
            if (js.has("batterySaver")) { st.setBatterySaver(js.optBoolean("batterySaver", cur.batterySaver)); n++ }
        }

        // 2) 渠道：按 id 合并，本机独有的保留
        val (added, updated) = mergeProviders(ctx, root.optJSONArray("providers"))

        // 3) 网关密钥：按 secret 去重追加
        val keysAdded = importCallerKeys(ctx, root.optJSONArray("callerKeys"))

        // 4) 面板 key：直接写 prefs（Settings 没有 setter），重启 App 生效
        val webKeyRestored = js != null && restoreWebKey(ctx, js.optString("webKey", ""))

        return ImportResult(
            ok = true,
            settingsApplied = n,
            providersAdded = added,
            providersUpdated = updated,
            callerKeysAdded = keysAdded,
            webKeyRestored = webKeyRestored,
        )
    }

    // ── 内部 ──

    /** providers.json 原样读出 "providers" 数组：文件里本来就是明文 key，直接搬最不容易丢字段。 */
    private fun providersRaw(ctx: Context): JSONArray {
        val f = GatewayManager.get(ctx).providersFile()
        if (!f.exists()) return JSONArray()
        return try {
            JSONObject(f.readText()).optJSONArray("providers") ?: JSONArray()
        } catch (_: Exception) {
            JSONArray()
        }
    }

    private fun mergeProviders(ctx: Context, incoming: JSONArray?): Pair<Int, Int> {
        if (incoming == null || incoming.length() == 0) return 0 to 0
        val f = GatewayManager.get(ctx).providersFile()
        val root = try {
            if (f.exists()) JSONObject(f.readText()) else JSONObject()
        } catch (_: Exception) {
            JSONObject()
        }
        val arr = root.optJSONArray("providers") ?: JSONArray()
        val byId = HashMap<String, JSONObject>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "").trim()
            if (id.isNotBlank()) byId[id] = o
        }
        var added = 0
        var updated = 0
        for (i in 0 until incoming.length()) {
            val p = incoming.optJSONObject(i) ?: continue
            val id = p.optString("id", "").trim()
            if (id.isBlank()) continue
            val exist = byId[id]
            if (exist == null) {
                arr.put(JSONObject(p.toString()))
                byId[id] = arr.getJSONObject(arr.length() - 1)
                added++
            } else {
                PROVIDER_FIELDS.forEach { k -> if (p.has(k)) exist.put(k, p.get(k)) }
                updated++
            }
        }
        return try {
            f.parentFile?.mkdirs()
            root.put("providers", arr)
            f.writeText(root.toString(2))
            added to updated
        } catch (_: Exception) {
            0 to 0
        }
    }

    /** 复用 GatewayKeys.add：它自己按 secret 去重、保留原条目、写 2 空格缩进。 */
    private fun importCallerKeys(ctx: Context, arr: JSONArray?): Int {
        if (arr == null) return 0
        val seen = GatewayKeys.read(ctx).map { it.secret }.toHashSet()
        var n = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val secret = o.optString("secret", "").trim()
            if (secret.isBlank() || secret in seen) continue
            val name = o.optString("name", "").trim().ifBlank { "导入密钥" }
            if (GatewayKeys.add(ctx, name, secret)) {
                seen.add(secret)
                n++
            }
        }
        return n
    }

    /** 直接写 SharedPreferences；返回是否真的改了值。 */
    private fun restoreWebKey(ctx: Context, key: String): Boolean {
        val v = key.trim()
        if (v.isBlank()) return false
        val sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (sp.getString(PREF_KEY_WEB, null) == v) return false
        return sp.edit().putString(PREF_KEY_WEB, v).commit()
    }

    private fun versionName(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
    } catch (_: Exception) {
        ""
    }

    private fun isoUtc(d: Date): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(d)
}
