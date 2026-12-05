package com.keke.telecomflow.plan

import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.ui.gbText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.util.Locale

/**
 * 计算层判据：S9 / S12 / N5 / N10 / N13。
 *
 * 覆盖口径（PLAN §11 / §15.2）：`0` 与 `null` 两种输入都不得做除法、不得产出 `NaN`/`Infinity`；
 * `null` 的派生文案必须是「—」，`0` 的原值必须显示 `0`；`over > 0` 恒判已超量。
 */
class PlanCalculatorTest {

    private val now: Instant = Instant.parse("2026-12-17T04:00:00Z")   // 12-17 12:00 CST
    private val days = 31
    private val elapsed = PlanCalculator.elapsedDays(now, com.keke.telecomflow.core.CN_ZONE)

    private fun summary(
        used: Long?,
        balance: Long?,
        over: Long?,
        totalUsed: Long? = used,
    ): FlowSummary = FlowSummary(
        phone = "13800000000",
        balanceYuan = "0.00",
        voiceUsedMin = 0,
        voiceTotalMin = 0,
        voiceBalanceMin = 0,
        commonUsedKb = used,
        commonBalanceKb = balance,
        commonOverKb = over,
        totalAmountUsedKb = totalUsed,
        totalAmountBalanceKb = null,
        totalAmountOverKb = null,
        specialUsedKb = null,
        specialBalanceKb = null,
        smsLeft = null,
        items = emptyList(),
        fetchedAt = now,
    )

    private fun assertFinite(label: String, value: Double?) {
        if (value == null) return
        assertTrue("$label 不得为 NaN", !value.isNaN())
        assertTrue("$label 不得为 Infinity", !value.isInfinite())
    }

    // ---- N5 / S9：total 为 null 与 0 ----

    @Test
    fun totalNull_isNotApplicable_andDerivedAreDash() {
        val s = summary(used = 1_000_000L, balance = null, over = null)   // commonTotalKb == null
        val status = PlanStatus.evaluate(s, elapsed, days)
        assertEquals(PlanLevel.NOT_APPLICABLE, status.level)
        assertNull(status.usagePct)
        assertNull(status.deviation)
        assertEquals("—", PlanCalculator.usageLine(s, status))
        assertEquals("日均可用 —", PlanCalculator.allowanceLine(PlanCalculator.dailyAllowanceKb(s, elapsed, days)))
        assertEquals("数据不完整，暂不预测", PlanCalculator.forecastText(PlanCalculator.forecastState(s, emptyMap(), days, now)))
        assertEquals("不适用", PlanCalculator.statusLabel(status))
    }

    @Test
    fun totalZero_isNotApplicable_noDivision() {
        val s = summary(used = 0L, balance = 0L, over = 0L)               // total = 0，明确给 0
        val status = PlanStatus.evaluate(s, elapsed, days)
        assertEquals(PlanLevel.NOT_APPLICABLE, status.level)
        assertNull(status.usagePct)
        // 「接口明确给 0」与「缺失 null」的文案必须不同：0 → 按量计费；null → 数据不完整
        assertEquals("按量计费/不限量，无预测", PlanCalculator.forecastText(PlanCalculator.forecastState(s, emptyMap(), days, now)))
        assertEquals("0 GB", 0L.gbText())          // 接口明确给 0 → 显示 0GB
        assertEquals("—", (null as Long?).gbText())   // 缺失 → 显示「—」，两者可区分
    }

    @Test
    fun nullAndZero_produceDistinguishableTexts_andNoNonFinite() {
        val nulls = summary(used = null, balance = null, over = null)
        val zeros = summary(used = 0L, balance = 0L, over = 0L)
        listOf(nulls, zeros).forEach { s ->
            val status = PlanStatus.evaluate(s, elapsed, days)
            assertFinite("usagePct", status.usagePct)
            assertFinite("deviation", status.deviation)
            assertFinite("dailyAllowanceKb", PlanCalculator.dailyAllowanceKb(s, elapsed, days))
            val forecast = PlanCalculator.forecastState(s, emptyMap(), days, now)
            if (forecast is ForecastState.Value) {
                assertFinite("projectedUsed", forecast.projectedUsedKb)
                assertFinite("projectedBalance", forecast.projectedBalanceKb)
            }
        }
        assertEquals("—", nulls.commonTotalKb.gbText())
        assertEquals("0 GB", zeros.commonTotalKb.gbText())
    }

    // ---- N13：超量优先级 ----

    @Test
    fun overTakesPrecedence_evenWhenTotalMissing() {
        val s = summary(used = 1000L, balance = null, over = 500L)        // total 必为 null
        val status = PlanStatus.evaluate(s, elapsed, days)
        assertEquals(PlanLevel.OVER, status.level)
        assertEquals("已超量", PlanCalculator.statusLabel(status))
        assertNull(status.usagePct)
        assertNull(status.deviation)
    }

    @Test
    fun overZero_isNotOver() {
        val s = summary(used = 1_000L, balance = 9_000L, over = 0L)
        val status = PlanStatus.evaluate(s, elapsed, days)
        assertTrue(status.level != PlanLevel.OVER)
    }

    @Test
    fun overNull_isNotOver() {
        val s = summary(used = 1_000L, balance = 9_000L, over = null)
        assertTrue(PlanStatus.evaluate(s, elapsed, days).level != PlanLevel.OVER)
    }

    // ---- 分级档位与偏差 ----

    @Test
    fun deviationBands_mapToLevels() {
        // 时间进度 ≈ (17-1)/31 + 0.5/31 ≈ 0.5323
        val timePct = elapsed / days
        fun statusForUsage(usagePct: Double): PlanStatus {
            val total = 1_000_000L
            val used = (usagePct * total).toLong()
            return PlanStatus.evaluate(summary(used, total - used, over = 0L), elapsed, days)
        }
        assertEquals(PlanLevel.AMPLE, statusForUsage((timePct - 0.05).coerceAtLeast(0.01)).level)
        assertEquals(PlanLevel.SLIGHTLY_FAST, statusForUsage(timePct + 0.10).level)
        assertEquals(PlanLevel.FAST, statusForUsage(timePct + 0.20).level)
    }

    @Test
    fun deviationExactlyAtThreshold_isSlightlyFast() {
        // 边界（W2）：偏差 ≈ 0.15（浮点略小于阈值）→ 代码用 `<=`，必须判 SLIGHTLY_FAST 而不是 FAST。
        // 构造：daysInMonth=100 / elapsedDays=20.0 → timePct=0.2；used=350/total=1000 → usagePct=0.35
        val boundary = summary(used = 350L, balance = 650L, over = 0L)
        val status = PlanStatus.evaluate(boundary, elapsedDays = 20.0, daysInMonth = 100)
        val deviation = status.deviation!!
        assertTrue("偏差应≈0.15，实际 $deviation", Math.abs(deviation - 0.15) < 1e-9)
        assertEquals(PlanLevel.SLIGHTLY_FAST, status.level)

        // 越过阈值（≈0.16）必须落 FAST，避免边界判据过宽
        val beyond = summary(used = 360L, balance = 640L, over = 0L)
        val fast = PlanStatus.evaluate(beyond, elapsedDays = 20.0, daysInMonth = 100)
        assertEquals(PlanLevel.FAST, fast.level)
    }

    @Test
    fun elapsedDays_isFractional_andDaysInMonthFollowsCalendar() {
        val midday = Instant.parse("2026-12-17T04:00:00Z")   // 12:00 CST
        val early = Instant.parse("2026-12-17T00:00:00Z")    // 08:00 CST
        assertTrue(PlanCalculator.elapsedDays(midday) > PlanCalculator.elapsedDays(early))
        assertEquals(31, PlanCalculator.daysInMonth(midday))
        assertEquals(30, PlanCalculator.daysInMonth(Instant.parse("2026-11-10T04:00:00Z")))
        assertEquals(28, PlanCalculator.daysInMonth(Instant.parse("2026-02-10T04:00:00Z")))   // 2026 非闰年
    }

    // ---- 预测四态 + 月初/月末 ----

    @Test
    fun forecast_tooEarlyOnFirstDay() {
        val firstDay = Instant.parse("2026-12-01T02:00:00Z")
        val s = summary(used = 10_000L, balance = 990_000L, over = 0L)
        val state = PlanCalculator.forecastState(
            s,
            emptyMap(),   // 完整日 < 2 → TooEarly
            PlanCalculator.daysInMonth(firstDay),
            firstDay,
        )
        assertEquals(ForecastState.TooEarly, state)
        assertEquals("本月初，暂不预测", PlanCalculator.forecastText(state))
    }

    @Test
    fun forecast_monthAlmostOver() {
        val lastHours = Instant.parse("2026-12-31T12:00:00Z")   // 12-31 20:00 CST
        val s = summary(used = 500_000L, balance = 500_000L, over = 0L)
        val state = PlanCalculator.forecastState(
            s,
            emptyMap(),
            PlanCalculator.daysInMonth(lastHours),
            lastHours,
        )
        assertEquals(ForecastState.MonthAlmostOver, state)
    }

    @Test
    fun forecast_value_and_exhaustDate() {
        // 已用 9GB / 余 1GB，12-17：预计月底前用尽 → 给日期
        val used = 9L * 1024 * 1024
        val balance = 1L * 1024 * 1024
        val s = summary(used = used, balance = balance, over = 0L)
        val state = PlanCalculator.forecastState(s, twoFullDays(now, 1024L * 1024L), days, now)
        assertTrue(state is ForecastState.Value)
        state as ForecastState.Value
        assertTrue(state.exhaustDate != null)
        assertTrue(PlanCalculator.forecastText(state).startsWith("按当前速度，预计"))
    }

    @Test
    fun alertText_addsDaysEarlyOnlyForExhaustThisMonth() {
        val exhaustNow = Instant.parse("2026-12-03T04:00:00Z")   // 12-03 CST
        val value = ForecastState.Value(
            projectedUsedKb = 0.0,
            projectedBalanceKb = -1.0,
            exhaustDate = java.time.LocalDate.of(2026, 12, 28),
        )
        assertEquals(
            "按当前速度，预计 12 月 28 日用尽，比月底早 3 天",
            PlanCalculator.alertText(value, 31, exhaustNow),
        )
        // 跨月不追加「早 N 天」，回落 forecastText
        val crossMonth = value.copy(exhaustDate = java.time.LocalDate.of(2027, 1, 2))
        assertTrue(PlanCalculator.alertText(crossMonth, 31, exhaustNow).startsWith("按当前速度，预计"))
        assertEquals(false, PlanCalculator.alertText(crossMonth, 31, exhaustNow).contains("比月底早"))
    }

    @Test
    fun forecast_surplus_reportsRemainingGb() {
        val s = summary(used = 1L * 1024 * 1024, balance = 100L * 1024 * 1024, over = 0L)
        val state = PlanCalculator.forecastState(s, twoFullDays(now, 1024L), days, now)
        assertTrue(state is ForecastState.Value)
        state as ForecastState.Value
        assertNull(state.exhaustDate)
        assertTrue(PlanCalculator.forecastText(state).startsWith("按当前速度，月底剩余约"))
    }

    // ---- F11：已用尽优先于日期类预测（不能再说「预计明天用尽」） ----

    @Test
    fun forecast_balanceZero_isExhausted() {
        // total 正常、已用 > 0、剩余 0：本月通用流量已经用完
        val s = summary(used = 1_000_000L, balance = 0L, over = 0L)
        val state = PlanCalculator.forecastState(s, emptyMap(), days, now)
        assertEquals(ForecastState.Exhausted, state)
        assertEquals("本月通用流量已用尽", PlanCalculator.forecastText(state))
    }

    @Test
    fun forecast_overOneKb_isExhausted_evenWhenBalanceRemains() {
        // 已超量 1KB：OVER 优先于 Value（即使接口还给了剩余量）
        val s = summary(used = 9_000_000L, balance = 1_000L, over = 1L)
        val state = PlanCalculator.forecastState(s, emptyMap(), days, now)
        assertEquals(ForecastState.Exhausted, state)
        assertEquals("本月通用流量已用尽", PlanCalculator.forecastText(state))
    }

    @Test
    fun forecast_lastHours_balanceZero_staysExhausted() {
        // 月末不足半天本应是 MonthAlmostOver，但已用尽的信息优先级更高
        val lastHours = Instant.parse("2026-12-31T12:00:00Z")
        val s = summary(used = 1_000_000L, balance = 0L, over = 0L)
        val state = PlanCalculator.forecastState(
            s,
            emptyMap(),
            PlanCalculator.daysInMonth(lastHours),
            lastHours,
        )
        assertEquals(ForecastState.Exhausted, state)
    }

    @Test
    fun forecast_totalZero_isMetered_overExhausted() {
        // total == 0（接口明确给 0）优先于「剩余 0」：按量计费，不是「已用尽」
        val s = summary(used = 0L, balance = 0L, over = 0L)
        val state = PlanCalculator.forecastState(s, emptyMap(), days, now)
        assertEquals(ForecastState.Metered, state)
        assertEquals("按量计费/不限量，无预测", PlanCalculator.forecastText(state))
    }

    @Test
    fun forecast_missingFields_isNoTotal_overExhausted() {
        // 字段缺失（balance null）优先于「已用尽」；over > 0 也不改 NoTotal
        val s = summary(used = 1_000L, balance = null, over = 500L)
        assertEquals(ForecastState.NoTotal, PlanCalculator.forecastState(s, emptyMap(), days, now))
        // total 缺失同理
        val noTotal = summary(used = null, balance = 1_000L, over = null)
        assertEquals(ForecastState.NoTotal, PlanCalculator.forecastState(noTotal, emptyMap(), days, now))
    }

    // ---- v1.6 显示口径（PLAN §9：GB/MB 自适应、单位前留空格；唯一实现 ui/Format.kt#flowText） ----

    @Test
    fun allowanceLine_usesV16FlowText() {
        assertEquals("日均可用 1 GB", PlanCalculator.allowanceLine(1024.0 * 1024.0))
        assertEquals("日均可用 512 MB", PlanCalculator.allowanceLine(512.0 * 1024.0))
        assertEquals("日均可用 —", PlanCalculator.allowanceLine(null))   // 缺失仍是「—」，不是 0MB
    }

    // ---- v2.3：完整日近 7 日速度（不含今天，缺口跳过，跨月不进入窗口） ----

    private fun twoFullDays(now: Instant, perDayKb: Long): Map<LocalDate, Long> {
        val today = now.atZone(com.keke.telecomflow.core.CN_ZONE).toLocalDate()
        return mapOf(today.minusDays(2) to perDayKb, today.minusDays(1) to perDayKb)
    }

    @Test
    fun rollingDaily_threeFullDays_is277GbPerDay() {
        val today = LocalDate.of(2026, 12, 4)
        // 用户实测日用量 6.49 / 0.76 / 1.07 GB（1 GB = 1048576 KB）
        val daily = mapOf(
            LocalDate.of(2026, 12, 1) to 6_805_258L,
            LocalDate.of(2026, 12, 2) to 796_918L,
            LocalDate.of(2026, 12, 3) to 1_122_022L,
        )
        val rateKb = PlanCalculator.rollingDailyKb(daily, today)!!
        val rateGb = rateKb.toDouble() / 1024.0 / 1024.0
        assertEquals("≈2.77 GB/天（完整日口径，不是被小数天摊薄的 2.33）", 2.77, rateGb, 0.01)
    }

    @Test
    fun rollingDaily_gapDaysAreSkipped() {
        val today = LocalDate.of(2026, 12, 4)
        val daily = mapOf(
            LocalDate.of(2026, 12, 1) to 1_000L,
            // 12-02 缺失（缺口）
            LocalDate.of(2026, 12, 3) to 3_000L,
        )
        assertEquals(2_000L, PlanCalculator.rollingDailyKb(daily, today))
    }

    @Test
    fun rollingDaily_singleFullDay_returnsNull() {
        val today = LocalDate.of(2026, 12, 4)
        val daily = mapOf(LocalDate.of(2026, 12, 3) to 9_999L)
        assertNull("完整日 < 2 → 不预测", PlanCalculator.rollingDailyKb(daily, today))
    }

    @Test
    fun rollingDaily_excludesTodayAndPreviousMonth() {
        val today = LocalDate.of(2026, 12, 3)
        val daily = mapOf(
            LocalDate.of(2026, 11, 29) to 5_000_000L,   // 上月：不得进入窗口
            LocalDate.of(2026, 11, 30) to 5_000_000L,
            LocalDate.of(2026, 12, 1) to 1_000L,
            LocalDate.of(2026, 12, 2) to 3_000L,
            LocalDate.of(2026, 12, 3) to 9_000_000L,    // 今天：不得进入窗口
        )
        assertEquals(2_000L, PlanCalculator.rollingDailyKb(daily, today))
    }

    @Test
    fun forecast_todayUsageIsNotCountedTwice() {
        val today = Instant.parse("2026-12-17T04:00:00Z")   // 12-17 12:00 CST
        val used = 17L * 1024L * 1024L                        // 已含今天已用
        val balance = 100L * 1024L * 1024L
        val s = summary(used = used, balance = balance, over = 0L)
        val perDay = 1024L * 1024L                             // 1GB/完整日
        val state = PlanCalculator.forecastState(s, twoFullDays(today, perDay), 31, today)
        state as ForecastState.Value
        // afterToday = 31 − 17 = 14 天；今天已用已在 used 里，不再乘
        assertEquals(used + 14.0 * perDay, state.projectedUsedKb, 0.001)
        assertEquals(balance - 14.0 * perDay, state.projectedBalanceKb, 0.001)
    }

    @Test
    fun forecast_tooEarly_withFewerThanTwoFullDays() {
        val s = summary(used = 10_000L, balance = 990_000L, over = 0L)
        val today = Instant.parse("2026-12-04T04:00:00Z")
        assertEquals(
            ForecastState.TooEarly,
            PlanCalculator.forecastState(s, mapOf(LocalDate.of(2026, 12, 3) to 1_000L), 31, today),
        )
    }

    @Test
    fun forecastText_surplus_usesV16FlowText() {
        val value = ForecastState.Value(
            projectedUsedKb = 2_097_152.0,
            projectedBalanceKb = 1_572_864.0,
            exhaustDate = null,
        )
        assertEquals("按当前速度，月底剩余约 1.5 GB", PlanCalculator.forecastText(value))
    }

    @Test
    fun dailyAllowance_scalesWithRemainingDays() {
        val s = summary(used = 1_000_000L, balance = 3_100_000L, over = 0L)   // 100KB/天
        val allowance = PlanCalculator.dailyAllowanceKb(s, elapsed, days)
        assertTrue(allowance != null && allowance > 100_000.0)
        // 月末不足半天 → null（不做除法）
        val lastHours = PlanCalculator.elapsedDays(Instant.parse("2026-12-31T12:00:00Z"))
        assertNull(PlanCalculator.dailyAllowanceKb(s, lastHours, 31))
    }

    @Test
    fun missingUsedOrBalance_blocksAllowance() {
        assertNull(PlanCalculator.dailyAllowanceKb(summary(null, 1_000L, null), elapsed, days))
        assertNull(PlanCalculator.dailyAllowanceKb(summary(1_000L, null, null), elapsed, days))
    }

    // ---- S12 / N10：未知字段不写 0 ----

    @Test
    fun usageLine_needsBothTotalAndStatus() {
        val s = summary(used = 1_000L, balance = 9_000L, over = 0L)
        val status = PlanStatus.evaluate(s, elapsed, days)
        val line = PlanCalculator.usageLine(s, status)
        assertTrue(line.startsWith("已用 "))
        assertTrue(line.contains("偏差 "))
        assertEquals("—", PlanCalculator.usageLine(null, null))
        assertEquals("—", PlanCalculator.usageLine(summary(null, null, null), null))
    }

    @Test
    fun usageLine_usesDotDecimalUnderGermanLocale() {
        val original = Locale.getDefault()
        Locale.setDefault(Locale.GERMANY)   // 默认区域用逗号做小数点：不得渗进文案
        try {
            val s = summary(used = 350L, balance = 650L, over = 0L)
            val status = PlanStatus.evaluate(s, elapsedDays = 20.0, daysInMonth = 100)
            val line = PlanCalculator.usageLine(s, status)
            assertEquals("已用 35% · 偏差 +15.0%", line)
        } finally {
            Locale.setDefault(original)
        }
    }

    // ---- F10：百分比口径统一走 ui/Format.kt ----

    @Test
    fun usageLine_percentagesFollowFormatSpec() {
        val s = summary(used = 1_000L, balance = 9_000L, over = 0L)
        // 0.085 → 一位小数去尾零 8.5%；带符号一位小数 +8.5%
        val status = PlanStatus(PlanLevel.AMPLE, 0.085, 0.085)
        assertEquals("已用 8.5% · 偏差 +8.5%", PlanCalculator.usageLine(s, status))
        val negative = PlanStatus(PlanLevel.AMPLE, 0.085, -0.02)
        assertEquals("已用 8.5% · 偏差 -2.0%", PlanCalculator.usageLine(s, negative))
    }

    @Test
    fun usageLine_nullPercentages_areDash() {
        // OVER：usagePct / deviation 按契约置 null（P5），文案仍要给「—」而不是崩掉或显示 null
        val s = summary(used = 1_000L, balance = 9_000L, over = 100L)
        val over = PlanStatus.evaluate(s, elapsed, days)
        assertEquals(PlanLevel.OVER, over.level)
        assertEquals("已用 — · 偏差 —", PlanCalculator.usageLine(s, over))
    }

    @Test
    fun trendText_neverClaimsHighWithoutData() {
        assertEquals("快照不足，暂不评估趋势", PlanCalculator.trendText(com.keke.telecomflow.data.TrendLevel.INSUFFICIENT))
        assertTrue(PlanCalculator.trendText(com.keke.telecomflow.data.TrendLevel.HIGH).contains("偏高"))
    }

    @Test
    fun statusColor_alwaysDefined() {
        assertEquals(0xFFC62828, PlanCalculator.statusColorArgb(PlanStatus(PlanLevel.OVER, null, null)))
        assertEquals(0xFF757575, PlanCalculator.statusColorArgb(null))
    }
}
