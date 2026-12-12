package com.usemagpie.app.core

import android.app.Application
import android.content.Context
import android.os.Build
import com.usemagpie.app.BuildConfig
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 全局崩溃兜底：未捕获异常发生时先把现场落盘，下次启动时由 [consumeNotice] 取走并转成日志。
 *
 * 为什么不用 logcat 兜底：本机的 logcat 常被刷爆/被系统回收，用户报"闪退"时往往什么都查不到；
 * 而 filesDir 里的文件是进程死了也还在的，覆盖安装（同签名）也不丢。
 *
 * 三条硬约束：
 * 1. 落盘失败绝不能二次崩溃——整个写入包在 try/catch 里，且只用同步 IO（进程马上要死，异步没意义）。
 * 2. 先写 `last.txt.tmp` 再 rename——进程若在写一半时被杀，留下的是完整旧文件而不是半截新文件。
 * 3. 不吞异常——写完一律交回原 handler；原 handler 为 null 时不主动 kill，保持系统默认处理。
 */
object CrashCatcher {
    private const val DIR = "crash"
    private const val LAST = "last.txt"
    private const val TMP = "last.txt.tmp"
    private const val MAX_REPORTS = 5
    private const val SEP = "----- stack -----"
    private const val TIME_FMT = "yyyy-MM-dd'T'HH:mm:ss.SSSZ"

    /** 一条崩溃记录的描述（诊断页列表用，不含全文）。 */
    data class Report(
        val name: String,
        val time: Date?,
        /** `异常类名: message` 的单行摘要；解析不出来时为空串。 */
        val summary: String,
        val size: Long,
    )

    /** 防止重复 install 把 handler 套娃成一条链（每次崩都要多穿一层）。 */
    @Volatile
    private var installed = false

    /** 安装全局 handler。越早调用越好：之后任何初始化崩溃都能落到 [LAST]。 */
    fun install(app: Application) {
        synchronized(this) {
            if (installed) return
            installed = true
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // 先把现场写下来；这一步失败只能放弃，不能再抛。
            try {
                write(app, thread, error)
            } catch (t: Throwable) {
                // 崩溃路径上二次崩溃会顶掉原异常，什么都不做才是对的。
            }
            // 交回原 handler。为 null 时不主动 kill：让系统按默认行为处理。
            if (previous != null) {
                try {
                    previous.uncaughtException(thread, error)
                } catch (t: Throwable) {
                    // 原 handler 自己炸了也不接管。
                }
            }
        }
    }

    /** 存在未消费的崩溃现场时返回全文，否则 null。只读，不删文件。 */
    fun lastCrash(ctx: Context): String? =
        try {
            val f = File(crashDir(ctx), LAST)
            if (f.isFile) f.readText(Charsets.UTF_8) else null
        } catch (t: Throwable) {
            null
        }

    /**
     * 启动时调用：把上次的崩溃现场归档成 `reported-<ts>.txt`（最多留 [MAX_REPORTS] 份），
     * 删掉 last.txt，返回一行摘要给调用方写进日志。没有崩溃返回 null。
     *
     * 归档失败或写空时保留 last.txt：宁可下次启动重复提示一次，也绝不丢掉现场。
     * 整段 synchronized，避免多进程/并发调用同时读同一份 last.txt 写出重复归档。
     */
    @Synchronized
    fun consumeNotice(ctx: Context): String? {
        val text = lastCrash(ctx)
        if (text.isNullOrBlank()) {
            // 空文件没有可保留的现场，直接清掉，避免反复触发空提示。
            try {
                File(crashDir(ctx), LAST).delete()
            } catch (t: Throwable) {
                // 忽略
            }
            return null
        }
        return try {
            val dir = crashDir(ctx).apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
            val backup = File(dir, "reported-$stamp.txt")
            var archived = false
            try {
                backup.writeText(text, Charsets.UTF_8)
                pruneReports(dir)
                // 确认真的落了内容；写空/裁剪时被删都不算归档成功。
                archived = backup.exists() && backup.length() > 0L
            } catch (t: Throwable) {
                archived = false
            }
            if (archived) {
                // 归档成功后才删原件；否则保留 last.txt 等下次重试，绝不丢现场。
                File(dir, LAST).delete()
            } else {
                LogBus.emit("[app] 崩溃归档失败，已保留 last.txt 等待下次重试")
            }
            val h = parseHeader(text)
            val msg = if (h.second.isBlank()) "(无消息)" else h.second
            "上次异常退出：${h.first}: $msg（${h.third}）"
        } catch (t: Throwable) {
            null
        }
    }

    // ---------------------------------------------------------------- 读取 API（诊断页用）

    /**
     * 扫描 filesDir/crash 下的 last.txt 与 reported-*.txt，按时间倒序返回（最新在前）。
     *
     * 只读文件头（到 [SEP] 为止），不把整份堆栈读进内存；单个文件读失败直接跳过，
     * 没权限/文件被清掉都不抛异常。
     */
    fun listReports(ctx: Context): List<Report> {
        val files = try {
            crashDir(ctx).listFiles { f ->
                f.isFile && (f.name == LAST || (f.name.startsWith("reported-") && f.name.endsWith(".txt")))
            }
        } catch (t: Throwable) {
            null
        } ?: return emptyList()

        val out = ArrayList<Report>(files.size)
        for (f in files) {
            try {
                out.add(reportOf(f))
            } catch (t: Throwable) {
                // 单个文件坏了/被删了，跳过就好。
            }
        }
        return out.sortedWith(
            compareByDescending<Report> { it.time?.time ?: 0L }.thenByDescending { it.name },
        )
    }

    /** 读某份记录的全文。只接受 crash 目录下的无路径文件名（防 `../` 穿越）。 */
    fun readReport(ctx: Context, name: String): String? {
        if (!isSafeName(name)) return null
        return try {
            val f = File(crashDir(ctx), name)
            if (f.isFile) f.readText(Charsets.UTF_8) else null
        } catch (t: Throwable) {
            null
        }
    }

    /** 删掉 last.txt（含写一半的 tmp）与所有 reported-*；返回成功删除的文件数，不抛。 */
    fun clearAll(ctx: Context): Int {
        var n = 0
        try {
            val files = crashDir(ctx).listFiles() ?: return 0
            for (f in files) {
                val name = f.name
                if (!f.isFile) continue
                if (name != LAST && name != TMP &&
                    !(name.startsWith("reported-") && name.endsWith(".txt"))) continue
                if (f.delete()) n++
            }
        } catch (t: Throwable) {
            // 认不出来的异常就算了，返回已经删掉的个数。
        }
        return n
    }

    // ---------------------------------------------------------------- 内部

    /** 只看文件头：最多读 [SEP] 之前的 12 行，避免把整份堆栈读进来。 */
    private fun readHeaderLines(f: File): List<String> {
        val out = ArrayList<String>(8)
        f.bufferedReader(Charsets.UTF_8).use { r ->
            while (out.size < 12) {
                val line = r.readLine() ?: break
                if (line == SEP) break
                out.add(line)
            }
        }
        return out
    }

    private fun reportOf(f: File): Report {
        val h = parseHeader(readHeaderLines(f).joinToString("\n"))
        val summary = when {
            h.first == "未知异常" && h.second.isBlank() -> ""
            h.second.isBlank() -> h.first
            else -> "${h.first}: ${h.second}"
        }
        return Report(
            name = f.name,
            // 头里时间解析失败就退回文件 mtime，至少排序不乱。
            time = parseIso(h.third) ?: Date(f.lastModified()),
            summary = summary,
            size = f.length(),
        )
    }

    private fun parseIso(s: String): Date? =
        try {
            if (s.isBlank()) null else SimpleDateFormat(TIME_FMT, Locale.US).parse(s)
        } catch (t: Throwable) {
            null
        }

    /** 防路径穿越：无任何分隔符、不以点开头、以 .txt 结尾。 */
    private fun isSafeName(name: String): Boolean =
        name.isNotEmpty() &&
            name.endsWith(".txt") &&
            !name.startsWith(".") &&
            !name.contains('/') &&
            !name.contains('\\') &&
            !name.contains("..")

    private fun crashDir(ctx: Context): File = File(ctx.filesDir, DIR)

    private fun write(app: Application, thread: Thread, error: Throwable) {
        val dir = crashDir(app).apply { mkdirs() }
        val text = buildReport(app, thread, error)
        val tmp = File(dir, TMP)
        val last = File(dir, LAST)
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(last)) {
            // rename 在 app 私有目录里正常可用；万一失败就退回直接覆盖，宁可少一层保护也别丢现场。
            last.writeText(text, Charsets.UTF_8)
            tmp.delete()
            // 兜底写也要确认真的落了内容，否则在日志里留个线索（崩溃路径只记日志，不抛）。
            if (!last.exists() || last.length() <= 0L) {
                LogBus.emit("[app] 崩溃落盘校验失败：last.txt 为空或不存在")
            }
        }
        LogBus.emit("[app] 崩溃已记录: ${error.javaClass.simpleName}: ${oneLine(error.message)}")
    }

    private fun buildReport(app: Application, thread: Thread, error: Throwable): String {
        val sw = StringWriter()
        PrintWriter(sw).use { error.printStackTrace(it) }
        return buildString {
            append("time: ").append(isoTime()).append('\n')
            append("version: ").append(BuildConfig.VERSION_NAME)
                .append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
            append("process: ").append(processName(app)).append('\n')
            append("thread: ").append(thread.name).append('\n')
            append("exception: ").append(error.javaClass.name).append(": ")
                .append(oneLine(error.message)).append('\n')
            append(SEP).append('\n')
            append(sw.toString())
        }
    }

    /** 头部是 `key: value` 行，遇 [SEP] 结束。message 里的换行已在写入时压平。 */
    private fun parseHeader(text: String): Triple<String, String, String> {
        var cls = "未知异常"
        var msg = ""
        var time = ""
        for (line in text.lineSequence()) {
            if (line == SEP) break
            when {
                line.startsWith("exception: ") -> {
                    val body = line.removePrefix("exception: ")
                    val i = body.indexOf(": ")
                    if (i > 0) {
                        cls = body.substring(0, i)
                        msg = body.substring(i + 2)
                    } else {
                        cls = body
                    }
                }
                line.startsWith("time: ") -> time = line.removePrefix("time: ")
            }
        }
        return Triple(cls, msg, time)
    }

    /** 只保留最新的 [MAX_REPORTS] 份备份；文件名里带可排序的时间戳。 */
    private fun pruneReports(dir: File) {
        val reports = dir.listFiles { f -> f.isFile && f.name.startsWith("reported-") && f.name.endsWith(".txt") }
            ?: return
        reports.sortedByDescending { it.name }
            .drop(MAX_REPORTS)
            .forEach { it.delete() }
    }

    private fun isoTime(): String =
        SimpleDateFormat(TIME_FMT, Locale.US).format(Date())

    private fun processName(app: Application): String =
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                Application.getProcessName() ?: app.packageName
            } else {
                app.packageName
            }
        } catch (t: Throwable) {
            app.packageName
        }

    /** 单行化：message 里带换行会把头部格式拆坏。 */
    private fun oneLine(s: String?): String =
        s?.replace('\r', ' ')?.replace('\n', ' ') ?: ""
}