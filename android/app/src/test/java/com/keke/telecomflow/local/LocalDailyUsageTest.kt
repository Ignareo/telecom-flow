package com.keke.telecomflow.local

import com.keke.telecomflow.core.Consts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/**
 * 每日用量的日期窗口、覆盖判定、双源合并与保留裁剪（Stage A；PLAN §9 折线图）。
 *
 * 断言全部落在返回的日期/数值/来源上，不落在文案上。
 */
class LocalDailyUsageTest {

    private val now = Instant.parse("2026-12-04T13:05:00+08:00")
    private val bootAt = Instant.parse("2026-11-27T00:00:00+08:00")

    private fun day(text: String): LocalDate = LocalDate.parse(text)

    // ---- daysOf：上月 + 本月（到今天），跨月 / 跨年 ----

    @Test
    fun daysOf_coversLastMonthAndCurrentMonthThroughToday() {
        val days = LocalDailyUsage.daysOf(now)
        assertEquals(day("2026-11-01"), days.first())
        assertEquals(day("2026-12-04"), days.last())
        assertEquals(34, days.size)   // 11 月 30 天 + 12 月 1–4
        assertEquals(days.sorted(), days)
    }

    @Test
    fun daysOf_acrossNewYear_keepsPreviousDecemberAndJanuary() {
        val days = LocalDailyUsage.daysOf(Instant.parse("2027-01-02T09:00:00+08:00"))
        assertEquals(day("2026-12-01"), days.first())
        assertEquals(day("2027-01-02"), days.last())
        assertEquals(33, days.size)
    }

    @Test
    fun daysOf_neverExceedsKeepDays() {
        val days = LocalDailyUsage.daysOf(Instant.parse("2026-01-31T12:00:00+08:00"))
        assertEquals(day("2025-12-01"), days.first())
        assertEquals(day("2026-01-31"), days.last())
        assertEquals(62, days.size)
        assertTrue(days.size <= Consts.LOCAL_DAILY_KEEP_DAYS)
    }

    @Test
    fun daysOf_usesChinaZoneRegardlessOfDeviceDefault() {
        // 同一 Instant：设备时区不同不改变切日口径（这里显式传 CN_ZONE 等价于生产调用）
        assertEquals(
            LocalDailyUsage.daysOf(now, java.time.ZoneId.of("Asia/Shanghai")),
            LocalDailyUsage.daysOf(now),
        )
    }

    // ---- aggregate：覆盖三态（有覆盖 / 跨开机点 / 早于开机） ----

    @Test
    fun aggregate_daysFullyAfterBoot_keepSampledValue() {
        val sampled = mapOf(day("2026-12-01") to 6_801_234L, day("2026-12-02") to 0L)
        val result = LocalDailyUsage.aggregate(sampled, bootAt, now)
        assertEquals(6_801_234L, result[day("2026-12-01")])
        assertEquals("覆盖且真 0 的日子保留 0，不写 null", 0L, result[day("2026-12-02")])
    }

    @Test
    fun aggregate_daysBeforeBoot_areNull_notZero() {
        val sampled = mapOf(day("2026-11-01") to 111L, day("2026-11-26") to 222L)
        val result = LocalDailyUsage.aggregate(sampled, bootAt, now)
        assertNull("早于开机：本机不可读", result[day("2026-11-01")])
        assertNull("跨开机点前一天：本机不可读", result[day("2026-11-26")])
    }

    @Test
    fun aggregate_bootDayItself_isCovered() {
        val sampled = mapOf(day("2026-11-27") to 123L)
        val result = LocalDailyUsage.aggregate(sampled, bootAt, now)
        assertEquals(123L, result[day("2026-11-27")])
    }

    @Test
    fun aggregate_missingSampleForCoveredDay_staysNull() {
        val result = LocalDailyUsage.aggregate(emptyMap(), bootAt, now)
        assertNull(result[day("2026-12-03")])
    }

    // ---- merge：账单优先、本机兜底、都缺不产点 ----

    @Test
    fun merge_bothPresent_billWins() {
        val merged = LocalDailyUsage.merge(
            billDaily = mapOf(day("2026-12-02") to 900L),
            localDaily = mapOf(day("2026-12-02") to 1_000L),
        )
        assertEquals(DailyUsageSource.BILL, merged.getValue(day("2026-12-02")).source)
        assertEquals(900L, merged.getValue(day("2026-12-02")).usedKb)
    }

    @Test
    fun merge_billMissing_usesLocal() {
        val merged = LocalDailyUsage.merge(
            billDaily = mapOf(day("2026-12-02") to null),
            localDaily = mapOf(day("2026-12-02") to 1_000L),
        )
        assertEquals(DailyUsageSource.LOCAL, merged.getValue(day("2026-12-02")).source)
        assertEquals(1_000L, merged.getValue(day("2026-12-02")).usedKb)
    }

    @Test
    fun merge_bothMissing_noPoint() {
        val merged = LocalDailyUsage.merge(
            billDaily = mapOf(day("2026-12-02") to null),
            localDaily = mapOf(day("2026-12-02") to null),
        )
        assertTrue("都缺的日子不产点（不补 0）", merged.isEmpty())
    }

    @Test
    fun merge_mixedDays_areSortedAscending() {
        val merged = LocalDailyUsage.merge(
            billDaily = mapOf(day("2026-12-03") to 300L),
            localDaily = mapOf(day("2026-12-01") to 100L, day("2026-12-02") to 200L),
        )
        assertEquals(
            listOf(day("2026-12-01"), day("2026-12-02"), day("2026-12-03")),
            merged.keys.toList(),
        )
        assertEquals(DailyUsageSource.LOCAL, merged.getValue(day("2026-12-01")).source)
        assertEquals(DailyUsageSource.BILL, merged.getValue(day("2026-12-03")).source)
    }

    // ---- trim：保留上月 + 本月，更早丢弃 ----

    @Test
    fun trim_dropsDaysOlderThanLastMonth() {
        val values = mapOf(
            day("2026-10-31") to 999L,
            day("2026-11-01") to 100L,
            day("2026-12-04") to 400L,
        )
        val trimmed = LocalDailyUsage.trim(values, now)
        assertEquals(setOf(day("2026-11-01"), day("2026-12-04")), trimmed.keys)
    }

    @Test
    fun trim_dropsFutureDays() {
        val values = mapOf(day("2026-12-05") to 500L, day("2026-12-04") to 400L)
        val trimmed = LocalDailyUsage.trim(values, now)
        assertEquals(setOf(day("2026-12-04")), trimmed.keys)
    }

    @Test
    fun trim_keepsAtMostKeepDays() {
        val values = LocalDailyUsage.daysOf(now).associateWith { 1L } +
            mapOf(day("2026-10-01") to 1L)
        val trimmed = LocalDailyUsage.trim(values, now)
        assertTrue(trimmed.size <= Consts.LOCAL_DAILY_KEEP_DAYS)
        assertEquals(34, trimmed.size)
    }
}
