package com.usemagpie.app

import com.usemagpie.app.core.QuotaHistory
import com.usemagpie.app.ui.panel.errorKey
import com.usemagpie.app.ui.panel.fmtNum
import com.usemagpie.app.ui.panel.isNoQuotaInfo
import com.usemagpie.app.ui.panel.isTransientError
import com.usemagpie.app.ui.panel.maskAccount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯函数单测。
 *
 * 只覆盖不依赖 Android framework 的逻辑（分类判定、错误归并、打码、数字格式化、账号指纹）。
 * 依赖 Context / WebView / Compose 的部分不在这里测 —— 引 Robolectric 的代价大于收益。
 *
 * 这些函数都是「读屏文案与顶部计数」的判定核心，改错了用户会看到
 * 「8 个没数据的账号被算成正常」这类问题，所以值得钉住。
 */
class QuotaLogicTest {

    // ---------------- isTransientError：临时态不能被当成读取失败 ----------------

    @Test
    fun `bun runtime not ready is transient`() {
        assertTrue(isTransientError("Bun runtime not ready yet"))
        assertTrue(isTransientError("Downloading Bun 1.4.2 ..."))
    }

    @Test
    fun `fork exec of cached bun is transient`() {
        // 轻量包剔除 libmagpiebun.so 后，magpie 会去 cache 里 fork/exec 并失败
        assertTrue(
            isTransientError(
                "fork/exec /data/user/0/com.usemagpie.app/files/gateway/.cache/magpie/bun/1.4.2/magpie-bun: no such file or directory"
            )
        )
        assertTrue(isTransientError("magpie-bun: not found"))
    }

    @Test
    fun `real failures are not transient`() {
        assertFalse(isTransientError("401 Unauthorized"))
        assertFalse(isTransientError("403 forbidden"))
        assertFalse(isTransientError(""))
        assertFalse(isTransientError("   "))
    }

    // ---------------- isNoQuotaInfo：不限量/中转不返回余额是配置提示 ----------------

    @Test
    fun `unlimited key reports no quota info`() {
        assertTrue(isNoQuotaInfo("this key has no quota of its own (unlimited), so the relay tells it no balance"))
        assertTrue(isNoQuotaInfo("relay tells it no balance"))
    }

    @Test
    fun `quota info does not swallow real errors`() {
        assertFalse(isNoQuotaInfo("401 unauthorized"))
    }

    // ---------------- errorKey：同类错误必须归并成一张卡 ----------------

    @Test
    fun `errorKey normalizes elapsed seconds`() {
        val a = "rate limited (10s so far)"
        val b = "rate limited (35s so far)"
        assertEquals(errorKey(a), errorKey(b))
    }

    @Test
    fun `errorKey normalizes durations`() {
        assertEquals(errorKey("timeout after 1200ms"), errorKey("timeout after 30s"))
        assertEquals(errorKey("FAILED After 2 min"), errorKey("failed after 5s"))
    }

    @Test
    fun `errorKey keeps genuinely different errors apart`() {
        assertNotEquals(errorKey("401 unauthorized"), errorKey("429 too many requests"))
    }

    // ---------------- maskAccount：账号打码 ----------------

    @Test
    fun `maskAccount masks email local part`() {
        assertEquals("ab***@gmail.com", maskAccount("abc@gmail.com"))
        // 本地部分不超 2 位时保留 1 位，避免整段抹光后无法区分
        assertEquals("a***@qq.com", maskAccount("a@qq.com"))
    }

    @Test
    fun `maskAccount masks short non-email`() {
        assertEquals("", maskAccount("   "))
        // 极短串不能崩，也不能原样暴露
        val short = maskAccount("ab")
        assertTrue(short.contains("***"))
    }

    @Test
    fun `maskAccount keeps a hint for long tokens`() {
        val masked = maskAccount("sk-abcdefghijklmnop")
        assertTrue(masked.contains("***"))
        assertFalse(masked.contains("abcdefghijklmnop"))
    }

    // ---------------- fmtNum：整数不带小数点，小数去尾零 ----------------

    @Test
    fun `fmtNum trims pointless decimals`() {
        assertEquals("6", fmtNum(6.0))
        assertEquals("0", fmtNum(0.0))
        assertEquals("1.5", fmtNum(1.5))
        assertEquals("1.25", fmtNum(1.25))
    }

    // ---------------- QuotaHistory.acctKey：本地不落明文账号 ----------------

    @Test
    fun `acctKey is stable and does not leak the account`() {
        val a = QuotaHistory.acctKey("someone@example.com")
        val b = QuotaHistory.acctKey("someone@example.com")
        assertEquals(a, b)
        assertFalse(a.contains("someone"))
        assertFalse(a.contains("@"))
        assertNotEquals(a, QuotaHistory.acctKey("other@example.com"))
    }

    @Test
    fun `acctKey of empty is empty`() {
        assertEquals("", QuotaHistory.acctKey(""))
    }
}
