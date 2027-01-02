package com.usemagpie.app.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray

/**
 * 账号余额 / 额度客户端 —— GET /api/usage/quotas。
 *
 * 数据源与鉴权与 [PanelApi] 一致（cookie 会话，走 [PanelApi.getJson]）。
 * 响应结构见开源仓库 yetone/magpie 的 internal/provider/quotas.go：
 * 顶层是 `[]Quota`，每个 Quota 是一个账号 / key 套餐 / key 余额。
 *
 * 关键语义（务必分清）：
 *  - QuotaSpan.used / remaining 是**百分比(0-100)**，不是绝对数；
 *  - QuotaSpan.amount / limit / unit 才是绝对计数（如 410.54 / 780，unit="credits"）；
 *  - Quota.error 非空表示这条账号这次读失败（如 429 限流），是**单条**的，
 *    不应让整页失败，页面要把原文显示出来；
 *  - QuotaSpan.unlimited=true 表示不限量；
 *  - QuotaSpan.text=true / balance 非空 / notReadSince 非空 时，这一行没有
 *    「已用百分比」可言（是钱包余额或纯文本），页面不要画进度条；
 *  - asked=true 会触发 magpie 向各厂商账号重新读取（最慢 ~12s），asked=false 读缓存。
 *
 * 所有字段带默认值 + ignoreUnknownKeys + isLenient：magpie 升级加字段不炸。
 * 单条解析失败只丢这一条，不影响其它账号。
 */
object QuotaApi {

    /** 读额度接口 404（旧版 magpie 没有这个端点）。页面据此给友好空态。 */
    class QuotaUnavailable(message: String) : Exception(message)

    @Serializable
    data class Quota(
        val provider: String = "",
        val name: String = "",
        /** subscription / plan / balance。 */
        val kind: String = "",
        val plan: String = "",
        val user: String = "",
        val windows: List<QuotaSpan> = emptyList(),
        /** 账号整体余额（字符串，如 "$12.34"），可选。 */
        val balance: String = "",
        /** 余额的组成部分（如「积分 500/500」「额外积分 3500/4234」）。 */
        val balanceSplit: List<BalancePart> = emptyList(),
        val sharedBalance: String = "",
        /** 非空 = 这条账号读失败，页面显示原文。 */
        val error: String = "",
        /** 缓存读的时间（RFC3339 字符串），无则 null。 */
        val asOf: String? = null,
        /** 窗口 / 余额被读到的时间（RFC3339），无则 null。 */
        val readAt: String? = null,
        /** 套餐到期时间（RFC3339），无则 null。 */
        val until: String? = null,
        /** 到期后 auto / off / ""（未知）。 */
        val renew: String = "",
        val lastServedAt: String? = null,
        val last: Boolean = false,
        /** 来自哪台远程 magpie，""=本机。 */
        val from: String = "",
        /** 用户自定义的账号名 / 席位名，优先于 user 展示（仍需打码）。 */
        val alias: String = "",
        val seat: String = "",
        /** 读失败的补充说明（readError 是 AsOf 代替的那次失败原因）。 */
        val readError: String = "",
    )

    @Serializable
    data class QuotaSpan(
        /** true = 不限量。 */
        val unlimited: Boolean = false,
        val name: String = "",
        /** 已用百分比 0-100。 */
        val used: Double = 0.0,
        /** 剩余百分比 0-100。 */
        val remaining: Double = 100.0,
        /** 重置时间（RFC3339），无则 null。 */
        val resetsAt: String? = null,
        /** 该窗口的读数窗口自重置后还没读过（used 0/remaining 100 是路由用的，不是真读数）。 */
        val notReadSince: String? = null,
        /** 厂商自己的计数文本，如 "1.2k / 3k"。 */
        val display: String = "",
        /** true = 这个窗口就是 display 本身，没有百分比读数。 */
        val text: Boolean = false,
        val lane: String = "",
        /** 该窗口的绝对已用计数（如 410.54）。 */
        val amount: Double = 0.0,
        /** 该窗口的绝对上限（如 780）。 */
        val limit: Double = 0.0,
        val unit: String = "",
        /** 共享池名（如 "Gemini"）。 */
        val pool: String = "",
        /** 额度将耗尽的时间（早于重置），无则 null。 */
        val runsOutAt: String? = null,
        val runsOut: Double = 0.0,
        val outlasts: Double = 0.0,
        val free: Boolean = false,
        /** 钱包余额的读数（与 used/remaining 无关），无则 null。 */
        val balance: Double? = null,
        /** 插件对 balance 的原话。 */
        val balanceText: String = "",
        val marker: Double? = null,
        val spent: Double? = null,
        val spentSince: String? = null,
        val aside: Boolean = false,
        val credits: Boolean = false,
        val group: Boolean = false,
    )

    @Serializable
    data class BalancePart(
        val label: String = "",
        val text: String = "",
        /** 该部分的百分比读数，可选。 */
        val percent: Double? = null,
        /** 该部分到期时间（RFC3339），可选。 */
        val expires: String? = null,
        val error: String? = null,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * 拉额度列表。
     * @param asked true → "/api/usage/quotas?asked=1"（触发向厂商重读，慢）；
     *              false → "/api/usage/quotas"（读缓存，快）。
     *
     * 接口 404（旧版 magpie）→ 失败类型为 [QuotaUnavailable]，页面给友好空态；
     * 其它错误原样返回。单条 JSON 解析失败只丢该条，不整体失败。
     */
    suspend fun fetch(ctx: Context, asked: Boolean): Result<List<Quota>> =
        withContext(Dispatchers.IO) {
            // withContext(IO)：整个 fetch（含 JSON 解析）都挪到 IO 线程，不在 Main 上解析响应
            runCatching {
                val path = if (asked) "/api/usage/quotas?asked=1" else "/api/usage/quotas"
                // 用带 code 的接口精确判定 404；不再靠 body 字符串 contains("404")
                val (code, body) = PanelApi.getJsonWithCode(ctx, path).getOrElse { throw it }
                when {
                    code == 401 -> throw IllegalStateException("面板 key 不对（401）。设置里重置面板 key 后要重启网关。")
                    code == 404 -> throw QuotaUnavailable("当前 magpie 版本没有额度接口")
                    code !in 200..299 -> throw IllegalStateException(
                        body.lineSequence().firstOrNull()?.take(160)?.takeIf { it.isNotBlank() }
                            ?: "面板返回 HTTP $code",
                    )
                    body.isBlank() -> emptyList<Quota>()
                    else -> {
                        val root = json.parseToJsonElement(body)
                        val arr = root as? JsonArray
                            ?: throw IllegalStateException("额度接口返回了非数组（可能是旧版 magpie）")
                        val out = ArrayList<Quota>(arr.size)
                        for (el in arr) {
                            // decodeFromJsonElement 直接解 JsonElement，省掉 el.toString() 的整段序列化+再解析
                            runCatching { json.decodeFromJsonElement(Quota.serializer(), el) }
                                .getOrNull()
                                ?.let { out.add(it) }
                        }
                        out
                    }
                }
            }
        }

    /** RFC3339 → Instant，解析失败返回 null（绝不抛）。 */
    fun parseInstant(s: String?): java.time.Instant? {
        val t = s?.trim().orEmpty()
        if (t.isEmpty()) return null
        return runCatching { java.time.OffsetDateTime.parse(t).toInstant() }.getOrNull()
            ?: runCatching { java.time.Instant.parse(t) }.getOrNull()
    }
}
