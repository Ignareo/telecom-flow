package com.keke.telecomflow.core

import com.keke.telecomflow.net.RequestBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * PLAN §5.1 / 施工文档 §4.1：`timestamp` 固定按 `Asia/Shanghai` 生成，
 * 与设备（或构造 Instant 时所用）时区无关；格式 `yyyyMMddHHmm00`，秒位恒为 `00`。
 *
 * 关键用例都用**非 CN 时区**构造 Instant，断言输出仍是 `+08:00` 的 14 位时间串。
 */
class TimestampTest {

    @Test
    fun instantBuiltInLosAngeles_formatsInCnZone() {
        // 2026-03-01 08:30 PST（DST 前，UTC-8）= 16:30Z → Asia/Shanghai 次日 00:30
        val instant = ZonedDateTime.of(2026, 3, 1, 8, 30, 0, 0, ZoneId.of("America/Los_Angeles")).toInstant()
        assertEquals("20260302003000", RequestBuilder.timestamp(instant))
    }

    @Test
    fun instantBuiltInUtcPlusFourteen_formatsInCnZone() {
        // 2026-06-01 10:00 +14:00 = 2026-05-31T20:00Z → Asia/Shanghai 2026-06-01 04:00
        val instant = ZonedDateTime.of(2026, 6, 1, 10, 0, 0, 0, ZoneId.of("Pacific/Kiritimati")).toInstant()
        assertEquals("20260601040000", RequestBuilder.timestamp(instant))
    }

    @Test
    fun utcMidnight_isEightAmInCnZone() {
        assertEquals("20260101080000", RequestBuilder.timestamp(Instant.parse("2026-01-01T00:00:00Z")))
    }

    @Test
    fun secondsAreAlwaysZero() {
        // 23:59:59 Asia/Shanghai 的秒位必须被格式固定成 00
        assertEquals("20261231235900", RequestBuilder.timestamp(Instant.parse("2026-12-31T15:59:59Z")))
    }

    @Test
    fun outputIsFourteenDigitsEndingWithTwoZeros() {
        val out = RequestBuilder.timestamp(Instant.parse("2026-07-15T03:07:41Z"))
        assertEquals(14, out.length)
        assertTrue("输出必须全是数字：$out", out.all { it.isDigit() })
        assertTrue("秒位固定 00：$out", out.endsWith("00"))
        assertEquals("20260715110700", out)
    }

    @Test
    fun cnZoneRulesAreFixedPlusEight() {
        val instant = Instant.parse("2026-03-15T12:00:00Z")
        assertEquals(ZoneOffset.ofHours(8), CN_ZONE.rules.getOffset(instant))
        assertEquals(ZoneOffset.ofHours(8), CN_ZONE.rules.getStandardOffset(instant))
    }
}
