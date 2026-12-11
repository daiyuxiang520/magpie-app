package com.usemagpie.app.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 请求 URL 的公共拼法：带 k。 */
    private fun stateUrl(s: Settings.Snapshot, path: String) =
        URL("http://127.0.0.1:${s.panelPort}${path}${if (path.contains('?')) "&" else "?"}k=${s.webKey}")

    /** 拉一次 state（GET /api/state）。 */
    suspend fun fetchState(ctx: Context): Result<State> = withContext(Dispatchers.IO) {
        runCatching { httpGet(ctx, "/api/state") }.mapBody()
    }

    /**
     * 对某个 agent 执行操作（POST /api/agents/{action}/{id}）。
     * action ∈ connect / disconnect / reapply / keep，无请求体，返回操作后的新 state。
     */
    suspend fun agentAction(ctx: Context, action: String, id: String): Result<State> =
        withContext(Dispatchers.IO) {
            runCatching { httpGet(ctx, "/api/agents/$action/$id", post = true) }.mapBody()
        }

    private fun httpGet(ctx: Context, path: String, post: Boolean = false): Pair<Int, String> {
        val s = Settings.get(ctx).state.value
        val conn = (stateUrl(s, path).openConnection() as HttpURLConnection).apply {
            connectTimeout = 6000
            readTimeout = 6000
            requestMethod = if (post) "POST" else "GET"
            setRequestProperty("Accept", "application/json")
            if (post) setRequestProperty("Content-Type", "application/json")
        }
        try {
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            return code to body
        } finally {
            conn.disconnect()
        }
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
    }.onFailure { e ->
        if (e !is IllegalStateException) {
            LogBus.emit("[app] 面板请求失败: ${e.javaClass.simpleName}: ${e.message}")
        }
    }
}
