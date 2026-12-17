package com.usemagpie.app.ui.usage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FailureAnalysisTest {

    private fun row(status: Int) = FailRow(
        t = "2026-12-15T03:00:00Z", model = "m", provider = "p", status = status, ms = 1000, ep = "/v1/chat/completions",
    )

    @Test fun empty_input_returns_empty() {
        assertTrue(analyzeFailures(emptyList()).isEmpty())
    }

    @Test fun single_502_grouped_as_5xx() {
        val r = analyzeFailures(listOf(row(502), row(503), row(504)))
        assertEquals(1, r.size)
        assertEquals(500, r[0].status)
        assertEquals(3, r[0].count)
    }

    @Test fun mixed_sorted_by_count_desc() {
        val r = analyzeFailures(listOf(row(499), row(499), row(499), row(400), row(502)))
        assertEquals(3, r.size)
        // 最大的一组必须排第一
        assertEquals(499, r[0].status)
        assertEquals(3, r[0].count)
        // 其余两组各 1 次，顺序不定，按集合比较
        val rest = r.drop(1).associate { it.status to it.count }
        assertEquals(mapOf(500 to 1, 400 to 1), rest)
    }

    @Test fun rate_limit_bucket() = assertEquals(429, failureBucket(429))

    @Test fun auth_bucket_merges_401_403() = assertEquals(401, failureBucket(403))

    @Test fun unknown_status_falls_to_zero_bucket() {
        assertEquals(0, failureBucket(418))
        val r = analyzeFailures(listOf(row(418)))
        assertEquals(1, r.size)
        assertEquals(0, r[0].status)
    }
}
