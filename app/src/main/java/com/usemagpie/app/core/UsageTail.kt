package com.usemagpie.app.core

import java.io.File
import java.io.RandomAccessFile

/**
 * `usage.jsonl` 的增量读核心。
 *
 * 背景：三处调用方各自实现过一遍「记住已读字节 offset / 拼接半行 / 检测文件轮转 /
 * 限制单次读取量」，逻辑重复且容易走样：
 *  - [RequestStats]（通知栏，首轮只回看尾部 2MB）
 *  - [com.usemagpie.app.ui.home.TodayUsage]（首页，单次最多 1MB）
 *  - [UsageIndex]（用量页，首轮必须全量读以覆盖 N 天历史）
 *
 * 这里把机制收成一份，调用方只提供「解析一整行」的回调，各自保留聚合逻辑。
 * 差异通过构造参数表达，不再各写一套。
 *
 * 行为约定：
 *  - 首轮：[tailBytes] > 0 且文件更大时，从 `len - tailBytes` 开始（通知栏不需要历史）；
 *    [tailBytes] <= 0 则从 0 全量读。
 *  - 半行：末尾不完整的行留在 [pending]，下一轮拼回再回调。
 *  - 轮转：文件长度小于已读 offset（被清空/重写/轮转）→ 重置 offset 与 pending，
 *    并置 [consumeRotated] 为 true，让调用方决定是否清空自己的聚合。
 *  - 失败：读异常时不推进 offset、丢弃本轮 pending 变更，返回 -1，下一轮从原位置重试，
 *    避免「读了一半就把 offset 推过去」导致重复计数。
 */
internal class UsageTail(
    private val file: File,
    /** 首轮回看字节数；<= 0 表示从文件头全量读。 */
    private val tailBytes: Long,
    /** 单次最多读多少字节，避免一次分配几十 MB。 */
    private val maxChunk: Long,
) {

    private var inited = false
    private var offset = 0L
    private var pending = ByteArray(0)

    /** 上一轮 [poll] 是否检测到文件被轮转/截断（由 [consumeRotated] 读取并清除）。 */
    private var rotated = false

    /**
     * 读一轮新增内容，每解析出一整行回调一次。
     *
     * @return 本次读到的字节数；0 表示没有新数据；**-1 表示读失败**（offset 未推进）。
     */
    @Synchronized
    fun poll(onLine: (String) -> Unit): Long {
        if (!file.exists()) {
            inited = false
            offset = 0L
            pending = ByteArray(0)
            return 0L
        }

        val len = file.length()
        // 文件变短：轮转 / 清空 / 重写，旧 offset 和半行都失效
        if (inited && len < offset) {
            offset = 0L
            pending = ByteArray(0)
            inited = false
            rotated = true
        }
        if (!inited) {
            offset = if (tailBytes > 0L && len > tailBytes) len - tailBytes else 0L
            pending = ByteArray(0)
            inited = true
        }
        if (len <= offset) return 0L

        var pos = offset
        var read = 0L
        val chunk = maxChunk.coerceIn(4 * 1024L, 8L * 1024 * 1024).toInt()
        // 按本次实际可读的字节数申请缓冲：有新增时原实现一律 new ByteArray(chunk)（UsageIndex 的 chunk=4MB），
        // 哪怕只新增几十字节也先分配 4MB。改为 min(可读字节, chunk)，小增量不再白占 4MB。
        val buf = ByteArray(minOf(len - pos, chunk.toLong()).toInt())
        try {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(pos)          // 只 seek 一次，之后顺序 read 指针自然前移
                while (pos < len) {
                    val want = minOf(len - pos, chunk.toLong()).toInt()
                    if (want <= 0) break
                    val n = raf.read(buf, 0, want)
                    if (n <= 0) break
                    feed(buf, n, onLine)
                    pos += n
                    read += n
                }
            }
        } catch (_: Exception) {
            // 读失败：offset 不推进，下一轮从原位置重试
            return -1L
        }
        offset = pos
        return read
    }

    /** 清掉 offset 与半行，下次 [poll] 按首轮规则重新开始。 */
    @Synchronized
    fun reset() {
        inited = false
        offset = 0L
        pending = ByteArray(0)
        rotated = false
    }

    /** 取走「上一轮检测到轮转」的标志（取完自动清除）。 */
    @Synchronized
    fun consumeRotated(): Boolean {
        val r = rotated
        rotated = false
        return r
    }

    /** 把一批字节切成行喂给回调，不完整的尾巴留到下一轮。 */
    private fun feed(data: ByteArray, size: Int, onLine: (String) -> Unit) {
        if (pending.isEmpty()) {
            // 无半行残留：直接在读缓冲上切行，省掉 data.copyOf(size)（每块 4MB 的整块拷贝）
            val start = scanLines(data, 0, size, onLine)
            pending = if (start < size) data.copyOfRange(start, size) else ByteArray(0)
        } else {
            val all = pending + data.copyOf(size)
            val start = scanLines(all, 0, all.size, onLine)
            pending = if (start < all.size) all.copyOfRange(start, all.size) else ByteArray(0)
        }
        // 单行异常超长（日志被截断破坏）：直接丢弃，避免 pending 无限增长
        if (pending.size > MAX_PENDING_BYTES) pending = ByteArray(0)
    }

    /** 在 [buf] 的 [off]..[end) 上扫换行、回调完整行，返回最后一段未换行数据的起点。 */
    private fun scanLines(buf: ByteArray, off: Int, end: Int, onLine: (String) -> Unit): Int {
        var start = off
        var i = off
        while (i < end) {
            if (buf[i] == NEWLINE) {
                if (i > start) {
                    val line = String(buf, start, i - start, Charsets.UTF_8).trimEnd('\r')
                    if (line.isNotBlank()) onLine(line)
                }
                start = i + 1
            }
            i++
        }
        return start
    }

    private companion object {
        val NEWLINE: Byte = 10 // '\n'
        const val MAX_PENDING_BYTES = 8 * 1024 * 1024
    }
}
