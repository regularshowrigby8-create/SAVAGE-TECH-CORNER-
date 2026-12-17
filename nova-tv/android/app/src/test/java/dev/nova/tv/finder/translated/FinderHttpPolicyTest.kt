package dev.nova.tv.finder.translated

import dev.nova.tv.finder.FinderBlockClassifier
import dev.nova.tv.finder.FinderBlockReason
import dev.nova.tv.finder.retryAfterDelayMillis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class FinderHttpPolicyTest {

    @Test
    fun `numeric Retry-After is parsed and capped`() {
        assertEquals(2_000L, retryAfterDelayMillis("2", nowMillis = 0))
        assertEquals(30_000L, retryAfterDelayMillis("300", nowMillis = 0))
    }

    @Test
    fun `HTTP date Retry-After is parsed`() {
        val now = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
        assertEquals(5_000L, retryAfterDelayMillis("Thu, 01 Jan 2026 00:00:05 GMT", now))
        assertEquals(0L, retryAfterDelayMillis("Wed, 31 Dec 2025 23:59:59 GMT", now))
    }

    @Test
    fun `invalid Retry-After is ignored`() {
        assertNull(retryAfterDelayMillis("later", nowMillis = 0))
        assertNull(retryAfterDelayMillis(null, nowMillis = 0))
    }

    @Test
    fun `challenge and CAPTCHA responses are classified for reporting`() {
        assertEquals(
            FinderBlockReason.BROWSER_CHALLENGE,
            FinderBlockClassifier.classify(403, mapOf("cf-mitigated" to "challenge"), "")
        )
        assertEquals(
            FinderBlockReason.CAPTCHA_REQUIRED,
            FinderBlockClassifier.classify(403, emptyMap(), "Please complete the h-captcha")
        )
        assertEquals(
            FinderBlockReason.BROWSER_CHALLENGE,
            FinderBlockClassifier.classify(503, emptyMap(), "Just a moment... challenge-platform")
        )
        assertEquals(
            FinderBlockReason.BROWSER_CHALLENGE,
            FinderBlockClassifier.classify(200, emptyMap(), "challenge-platform")
        )
        assertEquals(
            FinderBlockReason.CAPTCHA_REQUIRED,
            FinderBlockClassifier.classify(200, emptyMap(), "Please complete the h-captcha to continue")
        )
        assertNull(FinderBlockClassifier.classify(200, emptyMap(), "<div class='h-captcha'></div>"))
    }

    @Test
    fun `ordinary rate limits and access denials stay distinct`() {
        assertEquals(FinderBlockReason.RATE_LIMITED, FinderBlockClassifier.classify(429, emptyMap(), "slow down"))
        assertEquals(FinderBlockReason.ACCESS_DENIED, FinderBlockClassifier.classify(403, emptyMap(), "Forbidden"))
        assertNull(FinderBlockClassifier.classify(200, emptyMap(), "This page mentions CAPTCHA in its help text"))
    }

    @Test
    fun `fingerprint does not claim a spoofed client IP`() {
        val fingerprint = FinderFingerprint()
        val documentHeaders = fingerprint.headersDocument("https://example.test/page", null)
        val corsHeaders = fingerprint.headersCors("https://example.test/manifest.json", null)
        assertTrue(documentHeaders.keys.none { it.equals("X-Forwarded-For", ignoreCase = true) })
        assertTrue(documentHeaders.keys.none { it.equals("X-Real-IP", ignoreCase = true) })
        assertTrue(corsHeaders.keys.none { it.equals("X-Forwarded-For", ignoreCase = true) })
        assertTrue(corsHeaders.keys.none { it.equals("X-Real-IP", ignoreCase = true) })
    }
}
