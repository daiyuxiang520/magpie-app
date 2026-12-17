package com.usemagpie.app

import com.usemagpie.app.core.QuotaApi
import com.usemagpie.app.ui.panel.buildQuotaCsv
import com.usemagpie.app.ui.panel.csvField
import com.usemagpie.app.ui.panel.displayName
import com.usemagpie.app.ui.panel.kindLabel
import com.usemagpie.app.ui.panel.pct
import com.usemagpie.app.ui.panel.resetText
import com.usemagpie.app.ui.panel.walletText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * [com.usemagpie.app.ui.panel.QuotaFormat] 里其余纯函数的单测（补充 QuotaLogicTest 未覆盖的部分）。
 *
 * 覆盖：百分比格式、CSV 字段转义 / 整表生成、重置倒计时文案、计费方式标签、钱包余额文案、
 * 账号展示名。这些函数不碰 Context / Compose，纯字符串与数学，适合钉边界。
 */
class QuotaFormatExtraTest {

    // ---------------- pct ----------------

    @Test
    fun `pct rounds to one decimal and drops trailing zero`() {
        assertEquals("0%", pct(0.0))
        assertEquals("100%", pct(100.0))
        assertEquals("12.3%", pct(12.34))
        assertEquals("1.3%", pct(1.25))
        // 99.99 四舍五入到 100%
        assertEquals("100%", pct(99.99))
    }

    // ---------------- csvField ----------------

    @Test
    fun `csvField leaves plain text untouched`() {
        assertEquals("abc", csvField("abc"))
        assertEquals("", csvField(""))
        assertEquals("a b", csvField("a b"))
    }

    @Test
    fun `csvField quotes commas quotes and newlines`() {
        assertEquals("\"a,b\"", csvField("a,b"))
        assertEquals("\"a\"\"b\"", csvField("a\"b"))
        assertEquals("\"a\nb\"", csvField("a\nb"))
        assertEquals("\"a\rb\"", csvField("a\rb"))
    }

    // ---------------- resetText ----------------

    @Test
    fun `resetText minutes hours days`() {
        val now = Instant.parse("2026-12-13T00:00:00Z")
        assertTrue(resetText(now.plusSeconds(5 * 60), now).startsWith("5 分钟后重置"))
        assertTrue(resetText(now.plusSeconds(3 * 3600), now).startsWith("3 小时后重置"))
        assertTrue(resetText(now.plusSeconds(2 * 24 * 3600), now).startsWith("2 天后重置"))
    }

    @Test
    fun `resetText past or zero says imminent`() {
        val now = Instant.parse("2026-12-13T00:00:00Z")
        assertTrue(resetText(now, now).startsWith("即将重置"))
        assertTrue(resetText(now.minusSeconds(60), now).startsWith("即将重置"))
    }

    // ---------------- kindLabel ----------------

    @Test
    fun `kindLabel translates known kinds and trims`() {
        assertEquals("订阅", kindLabel("subscription"))
        assertEquals("套餐", kindLabel("plan"))
        assertEquals("余额", kindLabel("balance"))
        // 前后空白被 trim 后仍命中
        assertEquals("套餐", kindLabel(" plan "))
        // 未知原样返回（已 trim）
        assertEquals("foo", kindLabel(" foo "))
    }

    // ---------------- walletText ----------------

    @Test
    fun `walletText prefers explicit balanceText`() {
        assertEquals("1,234 pts", walletText(QuotaApi.QuotaSpan(balanceText = "1,234 pts")))
    }

    @Test
    fun `walletText formats numeric balance with unit`() {
        assertEquals(
            "12.5 credits 剩余",
            walletText(QuotaApi.QuotaSpan(balance = 12.5, unit = "credits")),
        )
        // 没有 unit 时不带多余空格
        assertEquals("12.5 剩余", walletText(QuotaApi.QuotaSpan(balance = 12.5)))
    }

    @Test
    fun `walletText falls back to display`() {
        assertEquals("N/A", walletText(QuotaApi.QuotaSpan(display = "N/A")))
    }

    // ---------------- displayName ----------------

    @Test
    fun `displayName appends masked account to provider`() {
        val q = QuotaApi.Quota(provider = "openai", name = "OpenAI", user = "abc@gmail.com")
        assertEquals("OpenAI ab***@gmail.com", displayName(q))
    }

    @Test
    fun `displayName uses alias and masks it`() {
        val q = QuotaApi.Quota(provider = "p", name = "", alias = "Robert", user = "bob@x.com")
        assertEquals("p Ro***t", displayName(q))
    }

    @Test
    fun `displayName falls back when no account info`() {
        assertEquals("p", displayName(QuotaApi.Quota(provider = "p")))
        assertEquals("未知账号", displayName(QuotaApi.Quota()))
    }

    // ---------------- buildQuotaCsv ----------------

    @Test
    fun `buildQuotaCsv writes one row per account without windows`() {
        val q = QuotaApi.Quota(
            provider = "openai", name = "Acc", user = "abc@gmail.com",
            kind = "plan", plan = "pro", error = "429 too many requests",
        )
        val (csv, rows) = buildQuotaCsv(listOf(q))
        assertEquals(1, rows)
        // UTF-8 BOM 开头 + 表头
        assertTrue(csv.startsWith("\uFEFF"))
        assertTrue(csv.contains("provider,name,user,kind,plan,window"))
        // user 已打码，绝不落明文
        assertTrue(csv.contains("ab***@gmail.com"))
        assertFalse(csv.contains("abc@gmail.com"))
        assertTrue(csv.contains("429 too many requests"))
    }

    @Test
    fun `buildQuotaCsv writes one row per window and quotes fields`() {
        val span = QuotaApi.QuotaSpan(
            name = "5h", used = 20.0, remaining = 80.0,
            amount = 410.54, limit = 780.0, unit = "credits",
            resetsAt = "2026-12-13T00:00:00Z",
        )
        val q = QuotaApi.Quota(
            provider = "p", name = "n", user = "u@x.com",
            kind = "balance", plan = "", windows = listOf(span),
        )
        val (csv, rows) = buildQuotaCsv(listOf(q))
        assertEquals(1, rows)
        // 百分比 / 绝对计数按 fmtNum 归一（20.0→20，780.0→780）
        assertTrue(csv.contains("20,80,410.54,780,credits"))
    }

    @Test
    fun `buildQuotaCsv accumulates rows across accounts and windows`() {
        val a = QuotaApi.Quota(provider = "p1", name = "a", user = "a@x.com")
        val b = QuotaApi.Quota(
            provider = "p2", name = "b", user = "b@x.com",
            windows = listOf(
                QuotaApi.QuotaSpan(name = "day", used = 10.0, remaining = 90.0),
                QuotaApi.QuotaSpan(name = "week", used = 50.0, remaining = 50.0),
            ),
        )
        val (_, rows) = buildQuotaCsv(listOf(a, b))
        // a 无窗口 = 1 行；b 两个窗口 = 2 行
        assertEquals(3, rows)
    }
}
