package com.usemagpie.app.core

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * 供应商管理（A2）+ 路由策略（A4）——直接对接上游 /api/providers 一系。
 *
 * 接口真相来自上游 internal/gui/providers.go：
 *  - GET  /api/providers               → {providers:[...], presets:[...], gateway:{...}}
 *       providers 数组的顺序就是「请求尝试顺序」（源码注释 #499）。
 *  - POST /api/providers/arrange       body {order:[id,...]}  —— 改的就是上面那个顺序
 *  - POST /api/providers/delete        body {ids:[id,...]}
 *  - POST /api/provider/{on|off}       body {id}
 *  - POST /api/provider/test           body {id}  → {results:[...]}（连通性测试）
 *
 * 刻意不做的：原生「新增供应商 / 改字段（名称·Key·URL）」——那需要完整 provider 表单
 * （几百个字段 + 预设合并语义），猜错会破坏用户现有供应商配置。这几项在完整面板里做。
 */
object ProviderApi {

    @Serializable
    data class Resp(val providers: List<P> = emptyList())

    @Serializable
    data class P(
        val id: String = "",
        val name: String = "",
        val host: String = "",
        val preset: String = "",
        val billingKind: String? = null,
        /** 已被用户停用：保留配置但不向 Agents 提供模型。 */
        val off: Boolean = false,
        val ready: Boolean = false,
        val error: String? = null,
        val icon: String? = null,
        /** 本机/局域网，未脱敏。 */
        val unredacted: Boolean = false,
    ) {
        val title: String get() = name.ifBlank { id }
    }

    private fun decode(code: Int, body: String, what: String): Resp {
        if (code == 401) throw IllegalStateException("面板 key 不对（401）。设置里重置面板 key 后要重启网关。")
        if (code !in 200..299) throw IllegalStateException(
            body.lineSequence().firstOrNull()?.take(200)?.takeIf { it.isNotBlank() } ?: "$what HTTP $code",
        )
        return PanelApi.json.decodeFromString(body)
    }

    /** 读供应商列表（顺序即尝试优先级）。 */
    suspend fun fetch(ctx: Context): Result<Resp> = runCatching {
        val (code, body) = PanelApi.getJsonWithCode(ctx, "/api/providers").getOrThrow()
        decode(code, body, "读取供应商")
    }

    /** 启用 / 停用一个供应商。 */
    suspend fun setOn(ctx: Context, id: String, on: Boolean): Result<Unit> = runCatching {
        val body = buildJsonObject { put("id", id) }.toString()
        val (code, text) = PanelApi.postJson(ctx, "/api/provider/${if (on) "on" else "off"}", body).getOrThrow()
        if (code !in 200..299) throw IllegalStateException(
            text.lineSequence().firstOrNull()?.take(200)?.takeIf { it.isNotBlank() } ?: "面板返回 HTTP $code",
        )
    }

    /** 删除一个供应商。 */
    suspend fun delete(ctx: Context, id: String): Result<Unit> = runCatching {
        val body = buildJsonObject { put("ids", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(id)) }) }.toString()
        val (code, text) = PanelApi.postJson(ctx, "/api/providers/delete", body).getOrThrow()
        if (code !in 200..299) throw IllegalStateException(
            text.lineSequence().firstOrNull()?.take(200)?.takeIf { it.isNotBlank() } ?: "面板返回 HTTP $code",
        )
    }

    /** 保存新的上游顺序（= 路由优先级）。 */
    suspend fun arrange(ctx: Context, order: List<String>): Result<Resp> = runCatching {
        val body = buildJsonObject {
            put("order", buildJsonArray { order.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
        }.toString()
        val (code, text) = PanelApi.postJson(ctx, "/api/providers/arrange", body).getOrThrow()
        decode(code, text, "保存顺序")
    }

    /** 连通性测试（POST /api/provider/test {id}）。返回原始 JSON，results 数组里是各端点/模型的结果。 */
    suspend fun test(ctx: Context, id: String): Result<JsonObject> = runCatching {
        val body = buildJsonObject { put("id", id) }.toString()
        val (code, text) = PanelApi.postJson(ctx, "/api/provider/test", body, readMs = 120_000).getOrThrow()
        if (code !in 200..299) throw IllegalStateException(
            text.lineSequence().firstOrNull()?.take(240)?.takeIf { it.isNotBlank() } ?: "测试 HTTP $code",
        )
        PanelApi.json.parseToJsonElement(text).jsonObject
    }
}
