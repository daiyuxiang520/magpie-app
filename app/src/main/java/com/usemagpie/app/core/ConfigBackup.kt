package com.usemagpie.app.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 配置导出 / 导入（重装、换机后不用手抄渠道 Key）。
 *
 * 覆盖三份数据：
 *  1. [Settings] 的 SharedPreferences 快照（端口/自启/局域网/面板 key/网关 key/更新源/省电档）
 *  2. magpie 的 `providers.json`（渠道配置，字段 id/name/preset/key/chat/responses/anthropic/catalog/website）
 *  3. magpie 的 `caller-keys.json`（网关密钥，字段 id/name/secret）
 *
 * 设计取舍（故意的，别"优化"掉）：
 *  - **明文导出仍保留**。渠道 key 和网关密钥如果脱敏，导回来就是一堆 `••••`，
 *    备份也就失去意义了。明文风险由 UI 侧的警示文案和用户自己保管文件来承担；
 *    JSON 里另写了 `"plaintextKeys": true`，让任何读文件的人都能一眼看出这是敏感文件。
 *  - 需要更安全时走 [exportEncrypted]：AES-256-GCM + PBKDF2-HMAC-SHA256（10 万次迭代），
 *    产物是 `MAGPIE1:` + Base64(salt16 ‖ iv12 ‖ 密文+tag)，导入端 [importJson] 按前缀
 *    自动识别。明文 [export] / 旧备份文件的行为完全不变（向后兼容）。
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
        /** 有改动落到磁盘、需要网关重启才会生效（端口/渠道/webKey/行为开关）。 */
        val restartNeeded: Boolean = false,
    ) {
        /** 导入成功后给用户的一句话。 */
        fun summary(): String =
            "已导入：设置 $settingsApplied 项 · 渠道 $providersAdded 新增/$providersUpdated 更新 · " +
                "网关密钥 $callerKeysAdded 条"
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
                // 空值一律不写字段：导入端是「缺字段就跳过」，写个空串会在导入时把
                // 用户后来填的 key / 更新源洗成空（备份比现在旧时尤其明显）。
                if (s.webKey.isNotBlank()) put("webKey", s.webKey)
                if (s.gatewayKey.isNotBlank()) put("gatewayKey", s.gatewayKey)
                if (s.feedUrl.isNotBlank()) put("feedUrl", s.feedUrl)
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

    // ── 加密（AES-256-GCM + PBKDF2-HMAC-SHA256） ──

    /**
     * 加密备份前缀。
     *
     * 文件格式（全部在一行里，没有换行，方便直接当文本粘贴/发出去）：
     * `MAGPIE1:` + Base64(salt(16B) ‖ iv(12B) ‖ AES-256-GCM 密文 ‖ GCM tag(16B))
     *
     * 版本号写在前缀里：将来换 KDF/参数就出 MAGPIE2:，导入端按前缀分派，旧文件永远读得回来。
     */
    const val ENC_PREFIX = "MAGPIE1:"

    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val GCM_TAG_BITS = 128
    private const val PBKDF2_ITER = 100_000
    private const val KEY_BITS = 256
    private const val CIPHER = "AES/GCM/NoPadding"

    /** 这段文本是不是加密备份（看前缀）。容忍 BOM 和前导空白：网盘/编辑器常会加。 */
    fun isEncrypted(text: String): Boolean =
        stripBom(text).trimStart().startsWith(ENC_PREFIX)

    /**
     * 加密导出。
     *
     * password 为空 → 直接返回明文 [export]（与旧行为一致，UI 会提示风险）；
     * 非空 → 返回 `MAGPIE1:` 开头的加密文本。每次导出都用新的随机 salt/iv。
     */
    fun exportEncrypted(ctx: Context, password: String): String {
        val plain = export(ctx)
        // 只把"完全空"当没设密码：全是空格的密码也照样加密，避免用户以为加了密其实是明文。
        if (password.isEmpty()) return plain
        return encryptText(plain, password)
    }

    private fun encryptText(plain: String, password: String): String {
        val rnd = SecureRandom()
        val salt = ByteArray(SALT_LEN).also(rnd::nextBytes)
        val iv = ByteArray(IV_LEN).also(rnd::nextBytes)
        val key = deriveKey(password, salt)
        try {
            val c = Cipher.getInstance(CIPHER)
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
            val blob = ByteArray(salt.size + iv.size + ct.size)
            System.arraycopy(salt, 0, blob, 0, salt.size)
            System.arraycopy(iv, 0, blob, salt.size, iv.size)
            System.arraycopy(ct, 0, blob, salt.size + iv.size, ct.size)
            return ENC_PREFIX + Base64.encodeToString(blob, Base64.NO_WRAP)
        } finally {
            key.fill(0)
        }
    }

    /**
     * 加密导出到 SAF 选中的文件（给 UI 的便利方法，不是契约的一部分）。
     * password 为空时写的就是明文 [export]，与 [exportTo] 等价。
     * 注意：PBKDF2 10 万次在手机上约 100–400ms，**必须在 IO 线程调用**。
     */
    fun exportEncryptedTo(ctx: Context, uri: Uri, password: String): Result<String> = try {
        val text = exportEncrypted(ctx, password)
        val out = ctx.contentResolver.openOutputStream(uri, "wt")
            ?: return Result.failure(Exception("无法写入所选文件"))
        out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        val p = Providers.list(ctx).size
        val k = GatewayKeys.read(ctx).size
        val tail = if (isEncrypted(text)) "已加密，导入时需要密码" else "含明文 key"
        Result.success("设置 8 项 · 渠道 $p 个 · 网关密钥 $k 条（$tail）")
    } catch (e: Exception) {
        Result.failure(Exception(e.message ?: e.javaClass.simpleName))
    }

    /** 解密失败（密码错 / 文件被改 / 截断）一律返回 null，由调用方翻成人话，绝不抛异常。 */
    private fun decryptText(text: String, password: String): String? {
        return try {
            val body = stripBom(text).trim()
            if (!body.startsWith(ENC_PREFIX)) return null
            // 有些编辑器会在长行里插换行，Base64 解码前把空白全部丢掉
            val b64 = body.substring(ENC_PREFIX.length).filterNot { it.isWhitespace() }
            val blob = Base64.decode(b64, Base64.DEFAULT)
            // 至少要装得下 salt + iv + 空明文的 tag，短于这个就是坏文件
            if (blob.size <= SALT_LEN + IV_LEN + GCM_TAG_BITS / 8) return null
            val salt = blob.copyOfRange(0, SALT_LEN)
            val iv = blob.copyOfRange(SALT_LEN, SALT_LEN + IV_LEN)
            val ct = blob.copyOfRange(SALT_LEN + IV_LEN, blob.size)
            val key = deriveKey(password, salt)
            try {
                val c = Cipher.getInstance(CIPHER)
                c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
                String(c.doFinal(ct), Charsets.UTF_8)
            } finally {
                key.fill(0)
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * PBKDF2-HMAC-SHA256 → 32 字节 AES key（10 万次迭代）。
     *
     * 这里用 [Mac] 自己跑 PBKDF2，而不是 `SecretKeyFactory("PBKDF2WithHmacSHA256")`，两个原因：
     *  1. 那个算法名 **API 26 才有**，minSdk=24 的机器上直接 NoSuchAlgorithmException；
     *  2. 各实现对「口令字符 → 字节」的编码并不保证一致（UTF-8 / UTF-16 都出现过），
     *     一旦两台手机编码不同，同一个密码会派生出不同 key，备份就跨机打不开 ——
     *     对备份功能来说这是最致命的失败模式。
     * 所以按 RFC 8018 + UTF-8 固定下来。输出与 JVM 的 PBKDF2WithHmacSHA256 逐字节相同
     * （用 password / "0123456789abcdef" / 10 万次 / 256 位 的向量核对过：
     *  a75190a792cd59d6d9c8c3a63b11c276ad449972b7886e1c2d819c286053366f），
     * 也就意味着将来桌面端用 JCA 写的解密工具能直接解这份备份。
     */
    private fun deriveKey(password: String, salt: ByteArray): ByteArray {
        require(password.isNotEmpty()) { "password is empty" } // 两个入口都已拦掉空密码，这里只是兜底
        val pw = password.toByteArray(Charsets.UTF_8)
        return try {
            pbkdf2HmacSha256(pw, salt, PBKDF2_ITER, KEY_BITS / 8)
        } finally {
            // 口令副本用完就擦，别留在堆里
            pw.fill(0)
        }
    }

    /** RFC 8018 PBKDF2-HMAC-SHA256（256 位 key 正好一块，不需要拼多块）。 */
    private fun pbkdf2HmacSha256(
        password: ByteArray,
        salt: ByteArray,
        iterations: Int,
        keyLen: Int,
    ): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(password, "HmacSHA256"))
        val hLen = 32
        val blocks = (keyLen + hLen - 1) / hLen
        val out = ByteArray(blocks * hLen)
        val idx = ByteArray(4)
        for (b in 1..blocks) {
            idx[0] = (b ushr 24).toByte()
            idx[1] = (b ushr 16).toByte()
            idx[2] = (b ushr 8).toByte()
            idx[3] = b.toByte()
            mac.update(salt)
            mac.update(idx)
            var u = mac.doFinal()          // U1 = PRF(P, S ‖ INT(i))
            val t = u.copyOf()             // T = U1
            var i = 1
            while (i < iterations) {       // T ^= U2 … ^= Uc
                u = mac.doFinal(u)
                for (j in t.indices) t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
                i++
            }
            System.arraycopy(t, 0, out, (b - 1) * hLen, hLen)
            u.fill(0)
            t.fill(0)
        }
        return if (keyLen == out.size) out else out.copyOf(keyLen)
    }

    /** 去掉 UTF-8 BOM：有些编辑器/网盘会在文件头加，JSON 解析和前缀判断都会被它坑。 */
    private fun stripBom(s: String): String =
        if (s.isNotEmpty() && s[0] == '\uFEFF') s.substring(1) else s

    // ── 导入 ──

    /**
     * 从 SAF 选中的文件导入。
     * password 只对加密备份有意义；明文备份传 null 即可（默认参数保持旧调用点不变）。
     */
    fun importFrom(ctx: Context, uri: Uri, password: String? = null): ImportResult = try {
        val text = ctx.contentResolver.openInputStream(uri)?.use {
            it.readBytes().toString(Charsets.UTF_8)
        } ?: return ImportResult(false, Fail.IO, "无法读取所选文件")
        importJson(ctx, text, password)
    } catch (e: Exception) {
        ImportResult(false, Fail.IO, e.message ?: e.javaClass.simpleName)
    }

    /**
     * 校验 schema 后写回三份数据。任何前置校验失败都不会动现有配置。
     *
     * 文本以 `MAGPIE1:` 开头时按加密备份处理：必须给 password，解密失败返回
     * `Fail.IO + "密码不正确或文件已损坏"`（不抛异常、不动配置）。
     * 明文 JSON 完全走旧逻辑，password 被忽略 —— 旧备份文件继续能导入。
     */
    fun importJson(ctx: Context, text: String, password: String? = null): ImportResult {
        val plain = if (isEncrypted(text)) {
            // 用 == null / isEmpty 显式判断（而不是依赖 isNullOrEmpty 的 contract），保证 password 在这里被智能转换成 String
            if (password == null || password.isEmpty()) {
                return ImportResult(false, Fail.IO, "这是加密备份，请输入导出时设置的密码")
            }
            decryptText(text, password)
                ?: return ImportResult(false, Fail.IO, "密码不正确或文件已损坏")
        } else {
            stripBom(text)
        }
        val root = try {
            JSONObject(plain)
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
            // 端口：整体校验，撞了就这对端口一个都不落地 —— 保持导入前的原值（不是默认值）
            if (js.has("panelPort") || js.has("gatewayPort")) {
                val pp = if (js.has("panelPort")) js.optInt("panelPort", cur.panelPort) else cur.panelPort
                val gp = if (js.has("gatewayPort")) js.optInt("gatewayPort", cur.gatewayPort) else cur.gatewayPort
                if (pp == gp) {
                    LogBus.emit("[backup] 备份里 panelPort == gatewayPort ($pp)，端口保持原值")
                } else {
                    if (pp != cur.panelPort) { st.setPanelPort(pp); n++ }
                    if (gp != cur.gatewayPort) { st.setGatewayPort(gp); n++ }
                }
            }
            if (js.has("autoStart")) { val v = js.optBoolean("autoStart", cur.autoStart); if (v != cur.autoStart) { st.setAutoStart(v); n++ } }
            if (js.has("allowLan")) { val v = js.optBoolean("allowLan", cur.allowLan); if (v != cur.allowLan) { st.setAllowLan(v); n++ } }
            if (js.has("batterySaver")) { val v = js.optBoolean("batterySaver", cur.batterySaver); if (v != cur.batterySaver) { st.setBatterySaver(v); n++ } }
            // 字符串字段：空串等同于「备份里没有」，绝不拿空串覆盖本机有效值
            val gwKey = js.optString("gatewayKey", "").trim()
            if (gwKey.isNotBlank() && gwKey != cur.gatewayKey) { st.setGatewayKey(gwKey); n++ }
            val feed = js.optString("feedUrl", "").trim()
            if (feed.isNotBlank() && feed != cur.feedUrl) { st.setFeedUrl(feed); n++ }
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
            restartNeeded = n > 0 || added + updated > 0 || keysAdded > 0 || webKeyRestored,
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
                // 只覆盖「备份里真的有值」的字段：备份里 key 是空串/JSON null 时，
                // 本机已经填好的有效 key 必须保留，否则一次导入就把渠道打废。
                val wrote = PROVIDER_FIELDS.count { k -> copyField(p, exist, k) }
                if (wrote > 0) updated++
            }
        }
        return try {
            f.parentFile?.mkdirs()
            root.put("providers", arr)
            // 原子写：网关同时在跑时，先写 .tmp 再 rename，避免读到半个文件把它当成空配置
            val tmp = File(f.parentFile, "${f.name}.import.tmp")
            tmp.writeText(root.toString(2))
            if (!tmp.renameTo(f)) { f.writeText(root.toString(2)); tmp.delete() }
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

    /**
     * 把字段从备份拷到本机 provider 上；空值/JSON null 直接跳过（返回 false）。
     * 这也是「备份里渠道 key 为空不许覆盖本机 key」的唯一实现点。
     */
    private fun copyField(src: JSONObject, dst: JSONObject, key: String): Boolean {
        if (!src.has(key)) return false
        val v = src.opt(key)
        if (v == null || v == JSONObject.NULL) return false
        if (v is String && v.isBlank()) return false
        dst.put(key, v)
        return true
    }

    /**
     * 导入后让网关按磁盘上的新配置重启。
     *
     * 为什么需要：providers.json / caller-keys.json 只在网关进程启动时读进内存，
     * MAGPIE_WEB_KEY 也是启动时注入的。只提示「重启 App」的话，用户下一次打开面板
     * 会拿到旧 key（面板 401），而网关内存里还是旧的渠道表 —— 再点一下保存就把我们
     * 刚导入的 providers.json 覆盖回去。
     * 走 ACTION_RESTART（与通知栏「重启」同一个动作），未运行则什么都不做。
     */
    fun restartGatewayIfRunning(ctx: Context): Boolean {
        val running = try {
            val gm = GatewayManager.get(ctx)
            // status 由看门狗刷新，可能滞后；进程句柄活着也算在跑
            gm.status.value.running || gm.isProcessAlive()
        } catch (_: Exception) {
            false
        }
        if (!running) return false
        return try {
            ctx.startService(Intent(ctx, GatewayService::class.java).setAction(GatewayService.ACTION_RESTART))
            true
        } catch (_: Exception) {
            false
        }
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
