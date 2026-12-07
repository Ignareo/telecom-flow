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

    // ---- dayWindow：`[今天 00:00, endExclusive)`（「今天已用」补量段 / 静默期探针共用） ----

    @Test
    fun dayWindow_endExclusiveEqualsMidnight_isZeroLength() {
        // 00:00 整点：`[00:00, 00:00)` 是 0 长度窗口（既不是负窗口，也不是「整天」）
        val midnight = Instant.parse("2026-12-04T00:00:00+08:00")
        val window = LocalUsageWindow.dayWindow(now, endExclusive = midnight)
        assertEquals(midnight, window.start)
        assertEquals(midnight, window.end)
        assertEquals(0L, java.time.Duration.between(window.start, window.end).seconds)
    }

    @Test
    fun dayWindow_defaultEndExclusive_isNow() {
        val window = LocalUsageWindow.dayWindow(now)
        assertEquals(Instant.parse("2026-12-04T00:00:00+08:00"), window.start)
        assertEquals(now, window.end)
    }

    @Test
    fun dayWindow_acrossMonthBoundary_startsAtFirstMinuteOfThatDay() {
        // 跨月：5 月 1 日的窗口起点必须是 05-01 00:00 北京时间，不得吃到 4 月尾巴
        val mayFirst = Instant.parse("2026-05-01T09:00:00+08:00")
        val firstSnapshotAt = Instant.parse("2026-05-01T01:30:00+08:00")
        val window = LocalUsageWindow.dayWindow(mayFirst, endExclusive = firstSnapshotAt)
        assertEquals(Instant.parse("2026-05-01T00:00:00+08:00"), window.start)
        assertEquals(Instant.parse("2026-04-30T16:00:00Z"), window.start)   // 同一时刻的 UTC 表示
        assertEquals(firstSnapshotAt, window.end)
        assertEquals(5_400L, java.time.Duration.between(window.start, window.end).seconds)
    }

    @Test
    fun dayWindow_endExclusiveInFuture_keepsItWithoutClampingToNow() {
        // 未来端点（时钟漂移 / 跨日边界）：窗口按入参构造，不由 `now` 夹取——
        // 「不出未来读数」由调用方（`recordTodayGap` 的 f.at > now 守卫 / compose 的 SNAPSHOT_IN_FUTURE）负责
        val tomorrow = Instant.parse("2026-12-05T00:00:00+08:00")
        val window = LocalUsageWindow.dayWindow(now, endExclusive = tomorrow)
        assertEquals(Instant.parse("2026-12-04T00:00:00+08:00"), window.start)
        assertEquals(tomorrow, window.end)
    }

    @Test
    fun dayWindow_endExclusiveBeforeDayStart_clampsToZeroLength() {
        // 防御分支：入参端点早于当天起点（例如补量段拿到比 00:00 更早的 `f.at`）→ 塌成 0 长度窗口，
        // 采样器据此返回「真 0 / 未发 binder」，而不是构造负窗口去查 nsm
        val beforeMidnight = Instant.parse("2026-12-03T23:00:00+08:00")
        val window = LocalUsageWindow.dayWindow(now, endExclusive = beforeMidnight)
        assertEquals(Instant.parse("2026-12-04T00:00:00+08:00"), window.start)
        assertEquals(window.start, window.end)
    }
}
