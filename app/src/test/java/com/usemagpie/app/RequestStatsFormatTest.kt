package com.usemagpie.app

import com.usemagpie.app.core.RequestStats
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [RequestStats] 的纯格式化函数单测（companion object，无 Context / IO）。
 *
 * 这三个函数直接决定通知栏与卡片上的文案：
 *  - [RequestStats.fmtDur] 网关运行时长（3h12m / 12m / 45s / 2d3h）
 *  - [RequestStats.fmtMs]  单次请求耗时（820ms / 41.0s / 1m22s / 1h02m）
 *  - [RequestStats.fmtTok] token 数简写（1.2M / 340K / 1.0K）
 * 边界很容易写错（0、负值、59.95s 取整成 60s、跨天跨小时），所以钉死。
 */
class RequestStatsFormatTest {

    // ---------------- fmtDur ----------------

    @Test
    fun `fmtDur zero and negative fall back to 0m`() {
        assertEquals("0m", RequestStats.fmtDur(0L))
        assertEquals("0m", RequestStats.fmtDur(-1L))
        assertEquals("0m", RequestStats.fmtDur(-86_400_000L))
    }

    @Test
    fun `fmtDur below one minute shows seconds`() {
        assertEquals("1s", RequestStats.fmtDur(1_000L))
        assertEquals("45s", RequestStats.fmtDur(45_000L))
        assertEquals("59s", RequestStats.fmtDur(59_999L))
    }

    @Test
    fun `fmtDur minute granularity drops seconds`() {
        assertEquals("1m", RequestStats.fmtDur(60_000L))
        assertEquals("12m", RequestStats.fmtDur(12L * 60_000L))
        assertEquals("59m", RequestStats.fmtDur(59L * 60_000L + 59_000L))
    }

    @Test
    fun `fmtDur hour granularity keeps minutes`() {
        assertEquals("1h0m", RequestStats.fmtDur(3_600_000L))
        assertEquals("3h12m", RequestStats.fmtDur((3L * 3600L + 12L * 60L) * 1000L))
        assertEquals("23h59m", RequestStats.fmtDur((23L * 3600L + 59L * 60L) * 1000L))
    }

    @Test
    fun `fmtDur day granularity uses dNhh`() {
        assertEquals("1d0h", RequestStats.fmtDur(24L * 3600L * 1000L))
        assertEquals("2d3h", RequestStats.fmtDur((2L * 24L + 3L) * 3600L * 1000L))
        // 超过一天后只保留「天 + 小时」，分钟被丢弃
        assertEquals("2d3h", RequestStats.fmtDur((2L * 24L + 3L) * 3600L * 1000L + 59L * 60L * 1000L))
    }

    // ---------------- fmtMs ----------------

    @Test
    fun `fmtMs zero and sub-second`() {
        assertEquals("0ms", RequestStats.fmtMs(0L))
        assertEquals("0ms", RequestStats.fmtMs(-500L))
        assertEquals("500ms", RequestStats.fmtMs(500L))
        assertEquals("999ms", RequestStats.fmtMs(999L))
    }

    @Test
    fun `fmtMs second range with one decimal`() {
        assertEquals("1.0s", RequestStats.fmtMs(1_000L))
        assertEquals("41.0s", RequestStats.fmtMs(41_034L))
        assertEquals("59.9s", RequestStats.fmtMs(59_949L))
    }

    @Test
    fun `fmtMs avoids rounding 59950ms into 60s`() {
        // 关键边界：59.95s 以上不再带一位小数，避免四舍五入成 "60.0s"
        assertEquals("1m00s", RequestStats.fmtMs(59_950L))
        assertEquals("1m00s", RequestStats.fmtMs(60_000L))
    }

    @Test
    fun `fmtMs minute range pads seconds`() {
        assertEquals("1m22s", RequestStats.fmtMs(82_000L))
        assertEquals("2m05s", RequestStats.fmtMs(125_000L))
        assertEquals("59m59s", RequestStats.fmtMs(3_599_000L))
    }

    @Test
    fun `fmtMs hour range pads minutes`() {
        assertEquals("1h00m", RequestStats.fmtMs(3_600_000L))
        assertEquals("1h02m", RequestStats.fmtMs(3_720_000L))
        assertEquals("2h30m", RequestStats.fmtMs(9_000_000L))
    }

    // ---------------- fmtTok ----------------

    @Test
    fun `fmtTok small numbers stay raw`() {
        assertEquals("0", RequestStats.fmtTok(0L))
        assertEquals("1", RequestStats.fmtTok(1L))
        assertEquals("999", RequestStats.fmtTok(999L))
    }

    @Test
    fun `fmtTok thousands use K with one decimal`() {
        assertEquals("1.0K", RequestStats.fmtTok(1_000L))
        assertEquals("1.5K", RequestStats.fmtTok(1_500L))
        // >= 100000 后去掉小数
        assertEquals("100K", RequestStats.fmtTok(100_000L))
        assertEquals("123K", RequestStats.fmtTok(123_456L))
        assertEquals("340K", RequestStats.fmtTok(340_000L))
    }

    @Test
    fun `fmtTok millions use M`() {
        assertEquals("1.2M", RequestStats.fmtTok(1_234_567L))
        assertEquals("2.5M", RequestStats.fmtTok(2_500_000L))
        // 三位数以上去掉小数（bigTrim）
        assertEquals("100M", RequestStats.fmtTok(100_000_000L))
        assertEquals("250M", RequestStats.fmtTok(250_000_000L))
    }

    @Test
    fun `fmtTok billions use B`() {
        assertEquals("1.0B", RequestStats.fmtTok(1_000_000_000L))
        assertEquals("1.5B", RequestStats.fmtTok(1_500_000_000L))
    }
}
