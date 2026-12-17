package com.usemagpie.app.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/**
 * magpie 面板的 /api/state 客户端 ——「面板真原生化」阶段 1。
 *
 * 数据源与鉴权都来自开源仓库 yetone/magpie 的 internal/gui/api.go：
 *  - GET /api/state 返回整个面板状态（一次大 JSON），前端 app.js 也从这读；
 *  - 鉴权是 `?k=<webKey>`（与面板 URL 同一个 key），缺失/错误返回 401；
 *  - schema 侦察见 magpie_work/panel-state-schema.md。
 *
 * 所有字段带默认值 + ignoreUnknownKeys：magpie 升级加了字段不炸，缺字段走默认。
 * 这里只解析「概览页」需要的子集，settings/optionLists 等复杂对象阶段 2 再接。
 */
object PanelApi {

    /** /api/state 顶层（只取概览页用得到的字段）。 */
    @Serializable
    data class State(
        val agents: List<Agent> = emptyList(),
        val clients: List<Client> = emptyList(),
        /** 正在服务的模型数（不含分组）。 */
        val served: Int = 0,
        /** 网关监听地址，如 127.0.0.1:3425。 */
        val gateway: String? = null,
        /** 变更后的提示（如「重启 Codex 生效」），无则 null。 */
        val notice: String? = null,
        /** true = 这是服务端缓存的上一份状态（?last=1 语义），非新鲜读。 */
        val last: Boolean = false,
        /** 插件账号的模型列表还在刷新。 */
        val fetching: Boolean = false,
    )

    @Serializable
    data class Agent(
        val id: String = "",
        val name: String = "",
        val icon: String = "",
        /** magpie 已写进它的配置 = 「已接入」。 */
        val wired: Boolean = false,
        /** 未接入时它当前跑在什么上（如 "its own API key"）。 */
        val source: String? = null,
        /** 旧配置残留的进程数。 */
        val stale: Int = 0,
        /** 配置在、CLI 不在。 */
        @SerialName("cliMissing") val cliMissing: Boolean = false,
        /** 它的列表展示多少模型。 */
        val models: ModelCount? = null,
        /** 启动命令行（复制用）。 */
        val command: String? = null,
    )

    @Serializable
    data class ModelCount(
        /** 该 agent 列表实际展示的模型数。 */
        val shown: Int = 0,
        /** 名单上有多少（可能大于 shown）。 */
        val listed: Int = 0,
    )

    @Serializable
    data class Client(val id: String = "", val name: String = "", val icon: String = "")

    // ── 网关密钥（GET /api/caller-keys，阶段 3）──

    /** caller-keys 响应。 */
    @Serializable
    data class KeysResp(
        val keys: List<KeyRow> = emptyList(),
        /** 插件登录账号名，账号 id → 显示名（展示「账号数」时不用，留作阶段 4）。 */
        val accountNames: Map<String, String> = emptyMap(),
    )

    /** keyRow = access.Key + 用量（阶段 3 只展示 Key 本体字段）。 */
    @Serializable
    data class KeyRow(
        val id: String = "",
        val name: String = "",
        /** true = 已停用（off-key）。 */
        val off: Boolean = false,
        /** LAN 默认密钥。 */
        val lan: Boolean = false,
        /** 打码后的密钥（服务端只给 masked，明文 secret 只在 rotate 响应里）。 */
        val masked: String? = null,
        /** 允许的模型清单（空 = 不限）。 */
        val models: List<String> = emptyList(),
    )

    /** POST /api/caller-keys/{action} 的响应（含 rotate 后的新明文 secret）。 */
    @Serializable
    data class KeysChangeResp(
        val keys: List<KeyRow> = emptyList(),
        /** rotate-key 产生的新明文 secret，其它操作为空。 */
        val secret: String? = null,
    )

    // ── 供应商（GET /api/providers，阶段 4）──

    /** /api/providers 响应（只取列表页要的字段，presets 等大对象忽略）。 */
    @Serializable
    data class ProvidersResp(
        val providers: List<Provider> = emptyList(),
    )

    @Serializable
    data class Provider(
        val id: String = "",
        val name: String = "",
        val icon: String = "",
        /** preset id（官方预设 / custom）。 */
        val preset: String = "",
        /** 主地址。 */
        val host: String = "",
        /** 计费方式（plan / payg / mixed）。 */
        @SerialName("billingKind") val billingKind: String? = null,
        /** 该供应商是否本地/局域网（不脱敏）。 */
        val unredacted: Boolean = false,
    )

    /** 拉供应商列表。 */
    suspend fun fetchProviders(ctx: Context): Result<ProvidersResp> =
        runCatching { exec(ctx, "/api/providers") }.run {
            runCatching {
                val (code, body) = getOrThrow()
                when {
                    code == 401 -> throw IllegalStateException("面板 key 不对（401）。设置里重置面板 key 后要重启网关。")
                    code !in 200..299 -> throw IllegalStateException(
                        body.lineSequence().firstOrNull()?.take(120) ?: "面板返回 HTTP $code",
                    )
                    else -> json.decodeFromString<ProvidersResp>(body)
                }
            }.onFailure { logPanelFailure(it) }
        }

    // ── 最近请求（读 usage.jsonl 尾部，不走面板 API）──

    /** 一条最近请求的摘要。 */
    @Serializable
    data class RecentReq(
        val t: String = "",
        /** 发起请求的客户端名（Claude Code / Codex / Cursor…），usage.jsonl 的 agent 字段。 */
        val agent: String = "",
        val model: String = "",
        val provider: String = "",
        val ms: Long = 0,
        val status: Int = 0,
    )

    /** 最近活跃的请求方：谁在什么时候用了多少次。 */
    data class ActiveClient(
        val name: String,
        val count: Int,
        /** 最近一次请求的毫秒时间戳，0 = 未知。 */
        val lastAtMs: Long,
    )

    /**
     * 从最近请求里聚合「活跃请求方」——谁真的在用这个网关。
     *
     * 与 `/api/state` 的 `clients` 的区别：那是 magpie 认识的全部历史 client（118 个，
     * 大多早就不用了）；这里只看最近 [window] 条请求，聚合出当前真在用的客户端。
     * 用户在用哪个 Agent，这里就会出现哪个，并且次数/时间会随使用变化。
     */
    suspend fun activeClients(ctx: Context, window: Int = 300, limit: Int = 8): List<ActiveClient> =
        withContext(Dispatchers.IO) {
            runCatching {
                val f = GatewayManager.get(ctx).usageFile()
                if (!f.exists()) return@runCatching emptyList()
                // 回看 256KB 覆盖数百条；再小可能截断当天
                val tail = 256L * 1024
                val len = f.length()
                val start = if (len > tail) len - tail else 0L
                val text = RandomAccessFile(f, "r").use { raf ->
                    raf.seek(start)
                    val buf = ByteArray((len - start).toInt())
                    raf.readFully(buf)
                    String(buf, Charsets.UTF_8)
                }
                val clean = if (start > 0) text.substringAfter('\n', "") else text
                val rows = ArrayList<RecentReq>(window)
                clean.lineSequence().forEach { line ->
                    if (rows.size >= window) return@forEach
                    if (line.isBlank()) return@forEach
                    runCatching { json.decodeFromString<RecentReq>(line) }.getOrNull()?.let { rows.add(it) }
                }
                // 按 agent 聚合（空名归到 provider，再不行归 unknown）
                val agg = LinkedHashMap<String, LongArray>(16) // count, lastAtMs
                rows.forEach { r ->
                    val key = r.agent.trim()
                        .ifBlank { r.provider.trim() }
                        .ifBlank { "未知客户端" }
                    val v = agg.getOrPut(key) { LongArray(2) }
                    v[0]++
                    val at = runCatching { java.time.Instant.parse(r.t).toEpochMilli() }.getOrDefault(0L)
                    if (at > v[1]) v[1] = at
                }
                agg.entries
                    .sortedWith(compareByDescending<Map.Entry<String, LongArray>> { it.value[1] }.thenByDescending { it.value[0] })
                    .take(limit)
                    .map { ActiveClient(it.key, it.value[0].toInt(), it.value[1]) }
            }.getOrDefault(emptyList())
        }

    /**
     * 读 usage.jsonl 尾部最近 [max] 条请求（新的在前）。
     * 只回看尾部 48KB，够覆盖几十条；半行丢弃（尾部残行本来就不完整）。
     * 全部 IO 在 Dispatchers.IO；读失败返回空列表，调用方按「暂无」展示。
     */
    suspend fun recentRequests(ctx: Context, max: Int = 15): List<RecentReq> =
        withContext(Dispatchers.IO) {
            runCatching {
                val f = GatewayManager.get(ctx).usageFile()
                if (!f.exists()) return@runCatching emptyList()
                val tail = 48L * 1024
                val len = f.length()
                val start = if (len > tail) len - tail else 0L
                val text = RandomAccessFile(f, "r").use { raf ->
                    raf.seek(start)
                    val buf = ByteArray((len - start).toInt())
                    raf.readFully(buf)
                    String(buf, Charsets.UTF_8)
                }
                // 首行可能是半行：从第一个换行后开始
                val clean = if (start > 0) text.substringAfter('\n', "") else text
                val rows = ArrayList<RecentReq>(max)
                clean.lineSequence().forEach { line ->
                    if (rows.size >= max) return@forEach
                    if (line.isBlank()) return@forEach
                    runCatching { json.decodeFromString<RecentReq>(line) }.getOrNull()?.let { rows.add(it) }
                }
                rows.asReversed() // 文件是追加写，行序旧→新；展示要新→旧
            }.getOrDefault(emptyList())
        }

    private fun Result<Pair<Int, String>>.mapBodyKeys(): Result<KeysResp> = runCatching {
        val (code, body) = getOrThrow()
        when {
            code == 401 -> throw IllegalStateException("面板 key 不对（401）。设置里重置面板 key 后要重启网关。")
            code !in 200..299 -> throw IllegalStateException(
                body.lineSequence().firstOrNull()?.take(120) ?: "面板返回 HTTP $code",
            )
            else -> json.decodeFromString<KeysResp>(body)
        }
    }.onFailure { logPanelFailure(it) }

    private fun Result<Pair<Int, String>>.mapBodyChange(): Result<KeysChangeResp> = runCatching {
        val (code, body) = getOrThrow()
        when {
            code == 401 -> throw IllegalStateException("面板 key 不对（401）。设置里重置面板 key 后要重启网关。")
            code !in 200..299 -> throw IllegalStateException(
                body.lineSequence().firstOrNull()?.take(120) ?: "面板返回 HTTP $code",
            )
            else -> json.decodeFromString<KeysChangeResp>(body)
        }
    }.onFailure { logPanelFailure(it) }

    private fun logPanelFailure(e: Throwable) {
        if (e !is IllegalStateException) {
            LogBus.emit("[app] 面板请求失败: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    internal val json = Json { ignoreUnknownKeys = true; isLenient = true }

    // ── 面板会话（cookie）─────────────────────────────────────────
    //
    // 面板 /api/* 的鉴权走 cookie，不走 ?k=：官方文档（docs/subsystems/gui-shell.md
    // Browser mode 一节）写明「browser signs in with a run key in a link」，页面带
    // ?k= 打开时服务端回 303 并下发 magpie_web_* cookie（SameSite=Lax），之后
    // /api/* 只认这个 cookie（webOwnPage answers /api for the page's own origin）。
    // WebView 能用是因为浏览器持着 cookie；HttpURLConnection 必须自己走一遍登录。

    /** 会话 cookie（magpie_web_*），进程内缓存；key 变了自动重登。 */
    @Volatile
    private var session: Pair<String, String>? = null // (webKey, cookie)

    /**
     * 用 webKey 登录面板，抓 Set-Cookie。
     * 页面 GET /?k=<key> 回 303 + Set-Cookie；instanceFollowRedirects=false 才能看到。
     */
    private fun login(s: Settings.Snapshot): String? {
        val conn = (URL("http://127.0.0.1:${s.panelPort}/?k=${s.webKey}").openConnection() as HttpURLConnection).apply {
            connectTimeout = 6000
            readTimeout = 6000
            instanceFollowRedirects = false
        }
        try {
            // 303/302 都可能有 Set-Cookie；200（无 key 也可能直接 200？不会，401 拦着）也兜一把
            val cookies = conn.headerFields?.get("Set-Cookie").orEmpty()
            return cookies.firstOrNull { it.startsWith("magpie_web_") }
                ?.substringBefore(';')
        } finally {
            conn.disconnect()
        }
    }

    /** 拿有效 cookie；没有或 key 变了就重新登录。失败返回 null（调用方按 401 处理）。 */
    @Synchronized
    private fun ensureSession(s: Settings.Snapshot): String? {
        val cur = session
        if (cur != null && cur.first == s.webKey) return cur.second
        val cookie = login(s) ?: return null
        session = s.webKey to cookie
        return cookie
    }

    /** 会话失效（401）时清掉，下一次调用重登。 */
    @Synchronized
    private fun dropSession() { session = null }

    private fun open(
        s: Settings.Snapshot,
        path: String,
        post: Boolean,
        postBody: String? = null,
        readMs: Int = 6000,
    ): Pair<Int, String> {
        val cookie = ensureSession(s)
        val conn = (URL("http://127.0.0.1:${s.panelPort}$path").openConnection() as HttpURLConnection).apply {
            connectTimeout = 6000
            // 额度接口的 ?asked=1 会让 magpie 现场向各厂商账号重读（服务端自己上限 12s），
            // 6s 的默认读超时会把「慢但成功」的读取判成失败，所以允许调用方放宽。
            readTimeout = readMs
            requestMethod = if (post) "POST" else "GET"
            setRequestProperty("Accept", "application/json")
            if (post) setRequestProperty("Content-Type", "application/json")
            if (cookie != null) setRequestProperty("Cookie", cookie)
            if (postBody != null) doOutput = true
        }
        try {
            if (postBody != null) {
                conn.outputStream.use { it.write(postBody.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            var body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            // 面板可能又发新 cookie（轮换会话），顺手更新
            conn.headerFields?.get("Set-Cookie").orEmpty()
                .firstOrNull { it.startsWith("magpie_web_") }?.let { session = s.webKey to it.substringBefore(';') }
            return code to body
        } finally {
            conn.disconnect()
        }
    }

    /** 带 401 重登重试的公共执行器。 */
    private suspend fun exec(
        ctx: Context,
        path: String,
        post: Boolean = false,
        postBody: String? = null,
        readMs: Int = 6000,
    ): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            val s = Settings.get(ctx).state.value
            var r = open(s, path, post, postBody, readMs)
            if (r.first == 401) {
                // 会话过期/key 被重置：清缓存重登一次
                dropSession()
                r = open(s, path, post, postBody, readMs)
            }
            r
        }

    /** 统一把 (code, body) 变成 State 或带可读信息的失败。 */
    private fun Result<Pair<Int, String>>.mapBody(): Result<State> = runCatching {
        val (code, body) = getOrThrow()
        when {
            code == 401 -> throw IllegalStateException("面板 key 不对（401）。设置里重置面板 key 后要重启网关。")
            code == 404 -> throw IllegalStateException("面板没有这个接口（404），可能是 magpie 版本较旧。")
            code !in 200..299 -> throw IllegalStateException(
                body.lineSequence().firstOrNull()?.take(120) ?: "面板返回 HTTP $code",
            )
            else -> json.decodeFromString<State>(body)
        }
    }.onFailure { logPanelFailure(it) }

    /** 拉一次 state（GET /api/state）。 */
    suspend fun fetchState(ctx: Context): Result<State> =
        runCatching { exec(ctx, "/api/state") }.mapBody()


    /**
     * 通用 POST：body 是 JSON 字符串，返回 (code, body)，非 2xx 不抛异常。
     * 给供应商编辑、路由策略、插件安装这些写操作复用，避免每个页面各写一套 HttpURLConnection。
     */
    suspend fun postJson(ctx: Context, path: String, body: String = "{}", readMs: Int = 25_000): Result<Pair<Int, String>> =
        runCatching { exec(ctx, path, post = true, postBody = body, readMs = readMs) }

    /** 把 (code, body) 变成可读错误或解析成 [T]。写操作统一用它。 */
    internal suspend inline fun <reified T> postAs(ctx: Context, path: String, body: String = "{}"): Result<T> =
        postJson(ctx, path, body).mapCatching { (code, text) ->
            when {
                code == 401 -> throw IllegalStateException("面板 key 不对（401）。设置里重置面板 key 后要重启网关。")
                code !in 200..299 -> throw IllegalStateException(
                    text.lineSequence().firstOrNull()?.take(160)?.takeIf { it.isNotBlank() } ?: "面板返回 HTTP $code",
                )
                text.isBlank() -> throw IllegalStateException("面板返回空响应")
                else -> json.decodeFromString<T>(text)
            }
        }

    /** 通用 GET：返回 (code, body)，非 2xx 不抛异常（业务层如额度接口据此精确判 404）。同样 25s 读超时。 */
    suspend fun getJsonWithCode(ctx: Context, path: String): Result<Pair<Int, String>> = runCatching {
        exec(ctx, path, readMs = 25_000)
    }

    /** 非 2xx 的可读错误文案：取 body 首行（非空白）+截断，空则回退 HTTP code。 */
    private fun panelErrMsg(code: Int, body: String): String =
        body.lineSequence().firstOrNull()?.take(160)?.takeIf { it.isNotBlank() } ?: "面板返回 HTTP $code"

    /**
     * 对某个 agent 执行操作（POST /api/agents/{action}/{id}）。
     * action ∈ connect / disconnect / reapply / keep，无请求体，返回操作后的新 state。
     */
    suspend fun agentAction(ctx: Context, action: String, id: String): Result<State> =
        runCatching { exec(ctx, "/api/agents/$action/$id", post = true) }.mapBody()

    /** 拉网关密钥列表。 */
    suspend fun fetchKeys(ctx: Context): Result<KeysResp> =
        runCatching { exec(ctx, "/api/caller-keys") }.mapBodyKeys()

    /**
     * 对密钥执行操作。action ∈ rename-key / on-key / off-key / rotate-key …
     * 请求体是 access.Change 的子集（key 必填，name 按需）。
     * rotate-key 成功时响应带新明文 secret。
     */
    suspend fun keyAction(ctx: Context, action: String, keyId: String, newName: String? = null): Result<KeysChangeResp> =
        runCatching {
            val body = buildString {
                append("{\"key\":").append(json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(keyId)))
                if (!newName.isNullOrBlank()) {
                    append(",\"name\":").append(json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(newName)))
                }
                append("}")
            }
            exec(ctx, "/api/caller-keys/$action", post = true, postBody = body)
        }.mapBodyChange()

    /**
     * 新增一把密钥（POST /api/caller-keys/add-key，body 只要 name）。
     * 成功时响应里带新生成的明文 secret，只在这次返回，务必让用户当场复制。
     */
    suspend fun addKey(ctx: Context, name: String): Result<KeysChangeResp> = runCatching {
        val body = buildJsonObject { put("name", name.trim()) }.toString()
        val (code, text) = postJson(ctx, "/api/caller-keys/add-key", body).getOrThrow()
        when {
            code == 401 -> throw IllegalStateException("面板 key 不对（401）。设置里重置面板 key 后要重启网关。")
            code !in 200..299 -> throw IllegalStateException(
                text.lineSequence().firstOrNull()?.take(160)?.takeIf { it.isNotBlank() } ?: "面板返回 HTTP $code",
            )
            else -> json.decodeFromString<KeysChangeResp>(text)
        }
    }.onFailure { logPanelFailure(it) }

    /** 删除一把密钥（POST /api/caller-keys/remove-key，body 是 {key: id}）。 */
    suspend fun removeKey(ctx: Context, keyId: String): Result<KeysChangeResp> =
        keyAction(ctx, "remove-key", keyId)
}
