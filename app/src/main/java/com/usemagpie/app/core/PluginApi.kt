package com.usemagpie.app.core

import android.content.Context
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 插件中心（A1）——真实 list / add / remove / 启停。
 *
 * 接口真相来自上游 internal/gui/plugins.go：
 *  - GET  /api/plugins              → {plugins:[{spec,off,version,latest,providers,error,...}], bun, bunVersion, error}
 *  - POST /api/plugins/{op}         → op ∈ add|remove|update|upgrade|off|options|prefer|autoupdate|leftover
 *                                     body {Spec, Off}
 *  - 返回同样是 pluginsState（和 GET 同构）。
 *
 * 注意：装第一个插件要先下载 Bun，可能几分钟（服务端给 5 分钟）；轻量包没有 Bun，
 * 装了也不会生效——UI 上会明确提示。
 */
object PluginApi {

    @Serializable
    data class Resp(
        val plugins: List<Entry> = emptyList(),
        /** 本机是否已有 Bun（没 Bun 时装插件会先下载）。 */
        val bun: Boolean = false,
        @SerialName("bunVersion") val bunVersion: String? = null,
        val error: String? = null,
        val picker: Boolean = false,
        val mirror: Boolean = false,
    )

    @Serializable
    data class Entry(
        /** 安装时的 spec：npm 包名 / github:owner/repo / 本地路径。 */
        val spec: String = "",
        /** 用户手动关闭。 */
        val off: Boolean = false,
        val version: String? = null,
        val latest: String? = null,
        /** 它登录的供应商名。 */
        val providers: List<String> = emptyList(),
        /** 加载失败的原因。 */
        val error: String? = null,
        val icon: String? = null,
        /** 包自己声明的名字（magpie.name）。 */
        val ownName: String? = null,
        @SerialName("package") val pkg: String? = null,
        val auto: Boolean = false,
        val pinned: Boolean = false,
    ) {
        /** 展示名：包自带名 > spec。 */
        val title: String get() = ownName?.takeIf { it.isNotBlank() } ?: spec
    }

    private fun decode(code: Int, body: String, what: String): Resp {
        if (code == 401) throw IllegalStateException("面板 key 不对（401）。设置里重置面板 key 后要重启网关。")
        if (code !in 200..299) throw IllegalStateException(
            body.lineSequence().firstOrNull()?.take(200)?.takeIf { it.isNotBlank() } ?: "$what HTTP $code",
        )
        return PanelApi.json.decodeFromString(body)
    }

    /** 读已安装插件列表。 */
    suspend fun fetch(ctx: Context): Result<Resp> = runCatching {
        val (code, body) = PanelApi.getJsonWithCode(ctx, "/api/plugins").getOrThrow()
        decode(code, body, "读取插件")
    }

    /**
     * 执行一个插件操作。[op] ∈ add/remove/off/update/...；[off] 仅 off 用。
     * add 首次会下载 Bun，读超时放宽到 5 分钟。
     */
    suspend fun op(ctx: Context, op: String, spec: String, off: Boolean = false): Result<Resp> = runCatching {
        val body = buildJsonObject {
            put("Spec", spec)
            if (off) put("Off", true)
        }.toString()
        val readMs = if (op == "add" || op == "update" || op == "upgrade") 300_000 else 30_000
        val (code, text) = PanelApi.postJson(ctx, "/api/plugins/$op", body, readMs = readMs).getOrThrow()
        decode(code, text, "插件 $op")
    }
}
