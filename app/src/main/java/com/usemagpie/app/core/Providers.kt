package com.usemagpie.app.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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
    )

    @Serializable
    private data class Root(val providers: List<Provider> = emptyList())

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }

    fun list(context: Context): List<Provider> {
        val f = GatewayManager.get(context).providersFile()
        if (!f.exists()) return emptyList()
        return try {
            json.decodeFromString<Root>(f.readText()).providers
        } catch (_: Exception) { emptyList() }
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
            if (code == 0) Result.success(out.trim()) else Result.failure(Exception(out.takeLast(400)))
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
            if (code == 0) Result.success(out.trim()) else Result.failure(Exception(out.takeLast(400)))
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
