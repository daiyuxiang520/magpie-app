package com.usemagpie.app.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File

/** 读写 magpie 的 providers.json（App 直接读文件，增删则调用 CLI 走 stdin）。 */
object Providers {

    @Serializable
    data class Provider(
        val id: String,
        val name: String = id,
        val preset: String? = null,
        val key: String? = null,
        val chat: String? = null,
        val responses: String? = null,
        val anthropic: String? = null,
        val catalog: String? = null,
        val website: String? = null,
        /** 该供应商是否已有登录账号（来自 plugin-auth.json） */
        val loggedIn: Boolean = false,
        /** 已登录账号数 */
        val accounts: Int = 0,
    )

    @Serializable
    private data class Root(val providers: List<Provider> = emptyList())

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }

    // ── mtime 缓存 ─────────────────────────────────────────────────────────────
    // 首页每 2.5s 调一次 list()，而这几个文件几小时才变一次。命中时只做 3 次 stat，
    // 不读文件、不解析。进程内有效，不落盘。

    /** 单个数据文件的指纹；文件不存在时用 (-1, -1)，这样「还没生成」也能被正确缓存。 */
    private data class Stamp(val mtime: Long, val size: Long)

    private class Cached(val dir: String, val stamps: List<Stamp>, val value: List<Provider>)

    private val cacheLock = Any()

    @Volatile
    private var cache: Cached? = null

    private fun stampOf(f: File): Stamp {
        val mtime = f.lastModified() // 不存在或读不到时返回 0
        return if (mtime == 0L) Stamp(-1L, -1L) else Stamp(mtime, f.length())
    }

    /** 三个数据源文件，顺序固定（缓存键按这个顺序比对）。 */
    private fun sourceFiles(context: Context): List<File> {
        val gm = GatewayManager.get(context)
        val dir = gm.configDir()
        return listOf(
            File(dir, "plugin-providers.json"),
            File(dir, "plugin-auth.json"),
            gm.providersFile(),
        )
    }

    /**
     * 丢弃缓存。add()/remove() 成功后必须调用，否则加完供应商首页要等文件 mtime
     * 自己变（或根本不变）才刷新；配置导入这类外部直接改文件的路径也应调用。
     */
    fun invalidateCache() {
        synchronized(cacheLock) { cache = null }
    }

    /** magpie 面板里注册的插件供应商目录：id → 显示名。 */
    private fun pluginNames(f: File): Map<String, String> {
        if (!f.exists()) return emptyMap()
        return try {
            val arr = json.parseToJsonElement(f.readText()).jsonArray
            arr.mapNotNull { e ->
                val o = e.jsonObject
                val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val name = o["name"]?.jsonPrimitive?.contentOrNull ?: id
                id to name
            }.toMap()
        } catch (_: Exception) { emptyMap() }
    }

    /** 已登录的供应商（plugin-auth.json 的顶层键）。 */
    private fun authedIds(f: File): Set<String> {
        if (!f.exists()) return emptySet()
        return try {
            json.parseToJsonElement(f.readText()).jsonObject.keys
        } catch (_: Exception) { emptySet() }
    }

    /**
     * 合并两个数据源：
     *  - providers.json：CLI 里手工添加的 API key 供应商
     *  - plugin-auth.json：面板里 OAuth 登录的插件供应商（WorkBuddy / Trae / Qoder 等）
     * 面板才是账号的真实来源，只读 providers.json 会显示成一堆空 key。
     *
     * 带 mtime+length 缓存：三个源文件的指纹都没变就直接返回上次的结果。
     */
    fun list(context: Context): List<Provider> {
        // 取路径会碰 GatewayManager 伴生对象的锁，先做完再进自己的锁，避免锁嵌套。
        val files = sourceFiles(context)
        // 先取指纹、再读内容：如果取完指纹文件又变了，下一轮必然失配重建。
        // 最坏情况是多解析一次，不会把旧内容永久钉在缓存里。
        val stamps = files.map(::stampOf)
        val dir = files[0].parent.orEmpty()
        synchronized(cacheLock) {
            val hit = cache
            if (hit != null && hit.dir == dir && hit.stamps == stamps) return hit.value
        }
        val value = build(files)
        synchronized(cacheLock) { cache = Cached(dir, stamps, value) }
        return value
    }

    /** 真正读盘+解析的那一段，只在缓存未命中时跑。 */
    private fun build(files: List<File>): List<Provider> {
        val names = pluginNames(files[0])
        val authed = authedIds(files[1])
        val out = LinkedHashMap<String, Provider>()
        // 先按主 id 聚合账号数：workbuddy 与 workbuddy#xxxx 属于同一供应商
        val counts = LinkedHashMap<String, Int>()
        authed.forEach { id ->
            val base = id.substringBefore('#')
            counts[base] = (counts[base] ?: 0) + 1
        }
        counts.forEach { (id, n) ->
            out[id] = Provider(id = id, name = names[id] ?: id, key = null, loggedIn = true, accounts = n)
        }
        val f = files[2]
        if (f.exists()) {
            val cli = try { json.decodeFromString<Root>(f.readText()).providers } catch (_: Exception) { emptyList() }
            cli.forEach { p ->
                // providers.json 里 workbuddy#xxxx 这类是同一供应商的分账号条目，
                // 已由 plugin-auth 覆盖，避免列表重复
                if (p.id.contains('#')) return@forEach
                val fixed = p.copy(
                    name = p.name.ifBlank { names[p.id] ?: p.id },
                    loggedIn = p.loggedIn || authed.contains(p.id),
                    // 保留前面按分账号聚合出来的数量，不要被 CLI 条目重置为 1
                    accounts = out[p.id]?.accounts ?: p.accounts,
                )
                out[fixed.id] = fixed
            }
        }
        return out.values.toList()
    }

    fun maskedKey(k: String?): String {
        if (k.isNullOrBlank()) return "—"
        return if (k.length <= 8) "••••" else k.take(4) + "••••" + k.takeLast(4)
    }

    /** 调 `magpie provider add <preset> -` 由 stdin 喂 key（不落命令历史）。 */
    suspend fun add(context: Context, preset: String, key: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val gm = GatewayManager.get(context)
            val bin = File(context.applicationInfo.nativeLibraryDir, "libmagpie.so")
            val cmd = if (bin.canExecute()) listOf(bin.absolutePath) else listOf("/system/bin/linker64", bin.absolutePath)
            val pb = ProcessBuilder(cmd + listOf("provider", "add", preset, "-"))
            pb.directory(gm.workDir)
            pb.redirectErrorStream(true)
            val env = pb.environment()
            env["HOME"] = gm.workDir.absolutePath
            env["TMPDIR"] = context.cacheDir.absolutePath
            env["TZ"] = java.util.TimeZone.getDefault().id
            val p = pb.start()
            p.outputStream.use { it.write((key.trim() + "\n").toByteArray()) }
            val out = p.inputStream.bufferedReader().readText()
            val code = p.waitFor()
            if (code == 0) {
                invalidateCache() // CLI 刚写过 providers.json，别让首页继续吃旧缓存
                Result.success(out.trim())
            } else Result.failure(Exception(out.takeLast(400)))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun remove(context: Context, id: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val gm = GatewayManager.get(context)
            val bin = File(context.applicationInfo.nativeLibraryDir, "libmagpie.so")
            val cmd = if (bin.canExecute()) listOf(bin.absolutePath) else listOf("/system/bin/linker64", bin.absolutePath)
            val pb = ProcessBuilder(cmd + listOf("provider", "rm", id))
            pb.directory(gm.workDir)
            pb.redirectErrorStream(true)
            pb.environment()["HOME"] = gm.workDir.absolutePath
            val p = pb.start()
            val out = p.inputStream.bufferedReader().readText()
            val code = p.waitFor()
            if (code == 0) {
                invalidateCache()
                Result.success(out.trim())
            } else Result.failure(Exception(out.takeLast(400)))
        } catch (e: Exception) { Result.failure(e) }
    }

    /** 常见预设，给添加界面做下拉。 */
    val presets: List<Pair<String, String>> = listOf(
        "deepseek" to "DeepSeek", "moonshot-cn" to "Kimi(中国)", "moonshot" to "Kimi",
        "zhipu" to "智谱 GLM", "minimax-cn" to "MiniMax(中国)", "minimax" to "MiniMax",
        "google" to "Google Gemini", "anthropic" to "Anthropic", "openai" to "OpenAI",
        "xai" to "xAI", "qwen" to "通义千问", "stepfun-cn" to "阶跃星辰",
    )
}
