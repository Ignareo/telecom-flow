package com.keke.telecomflow.local

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone

/**
 * 时间窗口与覆盖度（契约格 W1–W8 / M13 / M14）：窗口只按 `Asia/Shanghai` 自然月推导，
 * 不读设备默认时区；覆盖度三档（FULL / PARTIAL / NONE）必须显式可判定。
 *
 * 基准：`now = 2026-12-01T00:00:30+08:00`（= `2026-11-30T16:00:30Z`），本月起点
 * `2026-12-01T00:00+08:00`（= `2026-11-30T16:00:00Z`），开机时刻 `2026-11-27T00:00+08:00`。
 */
class LocalUsageWindowTest {

    private val decStart = Instant.parse("2026-12-01T00:00:00+08:00")
    private val bootAt = Instant.parse("2026-11-27T00:00:00+08:00")
    private val now = Instant.parse("2026-12-04T13:05:00+08:00")

    // ---- W1–W5：monthStart 的月份边界 + 不受设备默认时区影响 ----

    @Test
    fun w1_monthStart_atFirstMinuteOfMonth() {
        val at = Instant.parse("2026-12-01T00:00:30+08:00")
        assertEquals(decStart, LocalUsageWindow.monthStart(at))
    }

    @Test
    fun w2_monthStart_atLastSecondOfMonth() {
        val at = Instant.parse("2026-12-31T23:59:59+08:00")
        assertEquals(decStart, LocalUsageWindow.monthStart(at))
    }

    @Test
    fun w3_monthStart_acrossNewYear() {
        val at = Instant.parse("2027-01-01T00:00:00+08:00")
        assertEquals(Instant.parse("2027-01-01T00:00:00+08:00"), LocalUsageWindow.monthStart(at))
    }

    @Test
    fun w4_deviceDefaultZoneUtc_doesNotAffectMonthStart() {
        assertMonthStartIndependentOfDeviceZone("Etc/UTC")
    }

    @Test
    fun w5_deviceDefaultZoneNewYork_doesNotAffectMonthStart() {
        assertMonthStartIndependentOfDeviceZone("America/New_York")
    }

    private fun assertMonthStartIndependentOfDeviceZone(zone: String) {
        val original = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        try {
            val at = Instant.parse("2026-12-01T00:00:30+08:00")
            assertEquals("设备时区 $zone 不得改变 billing 窗口起点", decStart, LocalUsageWindow.monthStart(at))
        } finally {
            TimeZone.setDefault(original)
        }
    }

    @Test
    fun w1_windowOf_usesMonthStartAndNow() {
        val at = Instant.parse("2026-12-01T00:00:30+08:00")
        val window = LocalUsageWindow.windowOf(at)
        assertEquals(decStart, window.start)
        assertEquals(at, window.end)
    }

    @Test
    fun w1_windowOf_explicitZoneParameterIsHonouredForTests() {
        // zone 参数只供单测替换口径：默认必须传 CN_ZONE（生产调用点不传第二参）
        val at = Instant.parse("2026-12-01T00:00:30+08:00")
        assertEquals(
            Instant.parse("2026-11-01T00:00:00Z"),
            LocalUsageWindow.monthStart(at, ZoneId.of("Etc/UTC")),
        )
    }

    // ---- W6–W8：覆盖度三档 ----

    @Test
    fun w6_windowFullyInsideUptime_isFullCoverageWithoutLoss() {
        val coverage = LocalUsageWindow.coverage(
            windowStart = decStart,
            coveredFrom = decStart,
            bootAt = bootAt,
            now = now,
        )
        assertEquals(0L, coverage.lostHours)
        assertEquals(LocalUsageWindow.CoverageTier.FULL, coverage.tier)
        assertEquals(85L, coverage.coverageHours)   // 12-01T00:00 → 12-04T13:05 = 3 天 13 小时
    }

    @Test
    fun w7_bucketsStartLaterThanWindow_isPartialCoverage() {
        val coveredFrom = Instant.parse("2026-12-03T06:00:00+08:00")
        val coverage = LocalUsageWindow.coverage(decStart, coveredFrom, bootAt, now)
        assertEquals(54L, coverage.lostHours)       // 12-01T00:00 → 12-03T06:00
        assertEquals(LocalUsageWindow.CoverageTier.PARTIAL, coverage.tier)
        assertEquals(31L, coverage.coverageHours)   // 12-03T06:00 → 12-04T13:05
    }

    @Test
    fun w8_noBucketAtAll_isNoCoverage() {
        val coverage = LocalUsageWindow.coverage(decStart, coveredFrom = null, bootAt = bootAt, now = now)
        assertEquals(0L, coverage.coverageHours)
        assertEquals(LocalUsageWindow.CoverageTier.NONE, coverage.tier)
    }

    @Test
    fun rebootMidMonth_coversOnlySinceBoot() {
        // 设备在 12-02 重启：DB 最早桶 = 重启时刻 → 覆盖起点被 bootAt 夹住，丢失 1 天
        val rebootAt = Instant.parse("2026-12-02T00:00:00+08:00")
        val coverage = LocalUsageWindow.coverage(decStart, rebootAt, rebootAt, now)
        assertEquals(24L, coverage.lostHours)
        assertEquals(LocalUsageWindow.CoverageTier.PARTIAL, coverage.tier)
    }

    @Test
    fun coverageTolerantWithinTwoHours_isStillFull() {
        // 桶边界误差 ≤ 2h：不因为少两小时就宣称「部分覆盖」
        val coveredFrom = Instant.parse("2026-12-01T02:00:00+08:00")
        val coverage = LocalUsageWindow.coverage(decStart, coveredFrom, bootAt, now)
        assertEquals(2L, coverage.lostHours)
        assertEquals(LocalUsageWindow.CoverageTier.FULL, coverage.tier)
    }

    @Test
    fun futureNow_beforeWindowStart_clampsToZero() {
        // 时钟异常防御：hoursBetween 负数按 0，不产生负时长
        assertEquals(0L, LocalUsageWindow.hoursBetween(now, decStart))
    }
}
