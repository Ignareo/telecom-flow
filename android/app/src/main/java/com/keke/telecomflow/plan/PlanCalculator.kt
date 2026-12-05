package com.keke.telecomflow.plan

import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.ui.flowText
import com.keke.telecomflow.ui.pctText
import com.keke.telecomflow.ui.signedPctText
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.roundToLong

enum class PlanLevel { OVER, NOT_APPLICABLE, AMPLE, SLIGHTLY_FAST, FAST }

data class PlanStatus(
    val level: PlanLevel,
    val usagePct: Double?,
    val deviation: Double?,
) {
    companion object {
        /**
         * 状态等级唯一判据（P4）：
         * ① `commonOverKb != null && > 0` → OVER（最高优先级，即使 total 缺失）
         * ② `total == null || total == 0 || used == null` → NOT_APPLICABLE
         * ③ 偏差 ≤ 0 充足 / ≤ 0.15 略快 / > 0.15 偏快
         */
        fun evaluate(summary: FlowSummary, elapsedDays: Double, daysInMonth: Int): PlanStatus {
            val over = summary.commonOverKb
            if (over != null && over > 0L) {
                // 已超量：usagePct / deviation 一律 null（P5 / PLAN §11.2），UI 只显示「已超量」标签
                return PlanStatus(PlanLevel.OVER, null, null)
            }

            val total = summary.commonTotalKb
            val used = summary.commonUsedKb
            if (total == null || total == 0L || used == null) {
                return PlanStatus(PlanLevel.NOT_APPLICABLE, null, null)
            }

            val usagePct = used.toDouble() / total.toDouble()
            val timePct = (elapsedDays / daysInMonth.toDouble()).coerceIn(0.0, 1.0)
            val deviation = usagePct - timePct
            val level = when {
                deviation <= 0.0 -> PlanLevel.AMPLE
                deviation <= PlanCalculator.SLIGHTLY_FAST_THRESHOLD -> PlanLevel.SLIGHTLY_FAST
                else -> PlanLevel.FAST
            }
            return PlanStatus(level, usagePct, deviation)
        }
    }
}

sealed interface ForecastState {
    data object NoTotal : ForecastState          // 「数据不完整，暂不预测」
    data object Metered : ForecastState          // 「按量计费/不限量，无预测」
    data object Exhausted : ForecastState        // 「本月通用流量已用尽」（已超量或剩余为 0）
    data object TooEarly : ForecastState         // 「本月初，暂不预测」
    data object MonthAlmostOver : ForecastState  // 「本月剩余不足半天」
    data class Value(
        val projectedUsedKb: Double,
        val projectedBalanceKb: Double,
        val exhaustDate: LocalDate?,
    ) : ForecastState
}

object PlanCalculator {

    /** 偏差分档阈值（PLAN §11.2）：≤0 充裕；≤0.15 略快；>0.15 偏快。 */
    const val SLIGHTLY_FAST_THRESHOLD: Double = 0.15

    const val MIN_REMAIN_DAYS: Double = 0.5

    fun daysInMonth(now: Instant, zone: ZoneId = CN_ZONE): Int =
        now.atZone(zone).toLocalDate().lengthOfMonth()

    /** `elapsedDays` 必须是分数：整数口径会让月末时间进度恒 100%（PLAN §11.1）。 */
    fun elapsedDays(now: Instant, zone: ZoneId = CN_ZONE): Double {
        val local = now.atZone(zone)
        return (local.dayOfMonth - 1).toDouble() + local.toLocalTime().toSecondOfDay().toDouble() / 86_400.0
    }

    fun remainDays(elapsedDays: Double, daysInMonth: Int): Double = daysInMonth.toDouble() - elapsedDays

    /** 时间进度（0–1）：流量轨道的「今天」竖线位置，UI 只消费，不自行相除。 */
    fun timeProgress(elapsedDays: Double, daysInMonth: Int): Float =
        (elapsedDays / daysInMonth.toDouble()).coerceIn(0.0, 1.0).toFloat()

    /** 预计用尽日在当月轨道上的位置（0–1）；跨月或无法定位时 null，界面不画线。 */
    fun exhaustProgress(exhaustDate: LocalDate?, daysInMonth: Int): Float? {
        if (exhaustDate == null) return null
        val day = exhaustDate.dayOfMonth
        if (day < 1 || day > daysInMonth) return null
        return ((day - 1).toFloat() / daysInMonth.toFloat()).coerceIn(0f, 1f)
    }

    /** 日均可用：只在 `remainDays >= 0.5` 且 `common*` 齐全时有值。 */
    fun dailyAllowanceKb(summary: FlowSummary, elapsedDays: Double, daysInMonth: Int): Double? {
        val balance = summary.commonBalanceKb ?: return null
        if (summary.commonUsedKb == null) return null
        val remain = remainDays(elapsedDays, daysInMonth)
        if (remain < MIN_REMAIN_DAYS) return null
        return balance.toDouble() / remain
    }

    /**
     * 近 [maxDays] 个「完整日」（严格早于 `today`）的日均 KB；缺口日子跳过，不做插值。
     * 可用完整日少于 [Consts.FORECAST_MIN_FULL_DAYS] → `null`（调用方判 TooEarly）。
     *
     * 为什么是完整日：`elapsedDays` 含今天已过的小数小时，会把睡眠/未使用时段算进分母，
     * 速度被摊薄、预测偏乐观（用户实测：早上 8 点前没用流量，按小数天算会失真）。
     */
    fun rollingDailyKb(
        daily: Map<LocalDate, Long>,
        today: LocalDate,
        maxDays: Int = Consts.FORECAST_ROLLING_DAYS,
    ): Long? {
        val fullDays = daily.entries
            .filter { it.key.isBefore(today) }                       // 完整日：不含今天
            .filter { it.key.year == today.year && it.key.month == today.month }   // 跨月：上月尾巴不进入窗口
            .sortedByDescending { it.key }
            .take(maxDays)
        if (fullDays.size < Consts.FORECAST_MIN_FULL_DAYS) return null
        return fullDays.sumOf { it.value } / fullDays.size
    }

    /**
     * 月底剩余预测：速度 = [rollingDailyKb]（完整日近 7 日），只把速度乘到「今天之后的整天」，
     * 今天的已用已在 `used` 里、不重复计入。
     *
     * 判序（不可重排）：NoTotal → Metered（total==0）→ Exhausted → MonthAlmostOver（今天已是月末）
     * → TooEarly（完整日不足）→ Value。
     */
    fun forecastState(
        summary: FlowSummary,
        dailyUsedKb: Map<LocalDate, Long>,
        daysInMonth: Int,
        now: Instant,
        zone: ZoneId = CN_ZONE,
    ): ForecastState {
        val used = summary.commonUsedKb
        val balance = summary.commonBalanceKb
        val total = summary.commonTotalKb
        if (used == null || balance == null) return ForecastState.NoTotal
        if (total == null) return ForecastState.NoTotal        // 缺字段 ≠ 0：不预测，不说「按量」
        if (total == 0L) return ForecastState.Metered          // 接口明确给 0 才走「按量/不限量」
        // 已用尽优先于所有日期类预测（F11）：已超量，或剩余为 0/负 → 不能说「预计明天用尽」
        if (summary.commonOverKb != null && summary.commonOverKb > 0L) return ForecastState.Exhausted
        if (balance <= 0L) return ForecastState.Exhausted

        val today = now.atZone(zone).toLocalDate()
        if (today.dayOfMonth >= daysInMonth) return ForecastState.MonthAlmostOver
        val ratePerDay = rollingDailyKb(dailyUsedKb, today) ?: return ForecastState.TooEarly

        val afterTodayDays = (daysInMonth - today.dayOfMonth).coerceAtLeast(0)
        val projectedUsed = used + ratePerDay.toDouble() * afterTodayDays
        val projectedBalance = balance - ratePerDay.toDouble() * afterTodayDays
        val exhaustDate = if (projectedBalance < 0.0 && ratePerDay > 0L) {
            today.plusDays(max(1L, (balance / ratePerDay.toDouble()).toLong()))
        } else {
            null
        }
        return ForecastState.Value(projectedUsed, projectedBalance, exhaustDate)
    }

    // ---- 文案（UI 与小组件共用；不参与计算，禁止在这里二次算偏差） ----

    fun statusLabel(status: PlanStatus?): String = when (status?.level) {
        PlanLevel.OVER -> "已超量"
        PlanLevel.NOT_APPLICABLE -> "不适用"
        PlanLevel.AMPLE -> "充裕"
        PlanLevel.SLIGHTLY_FAST -> "略快"
        PlanLevel.FAST -> "偏快"
        null -> "—"
    }

    /** 0x AARRGGBB：绿 / 黄 / 橙 / 红 / 灰。颜色只是辅助，必须同时有文字标签。 */
    fun statusColorArgb(status: PlanStatus?): Long = when (status?.level) {
        PlanLevel.AMPLE -> 0xFF2E7D32
        PlanLevel.SLIGHTLY_FAST -> 0xFFF9A825
        PlanLevel.FAST -> 0xFFEF6C00
        PlanLevel.OVER -> 0xFFC62828
        else -> 0xFF757575
    }

    fun usageLine(summary: FlowSummary?, status: PlanStatus?): String {
        if (summary == null || status == null) return "—"
        val total = summary.commonTotalKb
        if (total == null || total == 0L) return "—"
        // 口径唯一实现在 ui/Format.kt：整数百分比 / 带符号一位小数，本函数只做拼接
        return "已用 ${status.usagePct.pctText()} · 偏差 ${status.deviation.signedPctText()}"
    }

    /** 显示口径唯一实现见 `ui/Format.kt#flowText`（PLAN §9 v1.5：GB/MB 自适应、无空格）。 */
    fun allowanceLine(dailyAllowanceKb: Double?): String {
        val kb = dailyAllowanceKb ?: return "日均可用 —"
        return "日均可用 " + kb.roundToLong().flowText()
    }

    fun forecastText(forecast: ForecastState?): String = when (forecast) {
        null, ForecastState.NoTotal -> "数据不完整，暂不预测"
        ForecastState.Metered -> "按量计费/不限量，无预测"
        ForecastState.Exhausted -> "本月通用流量已用尽"
        ForecastState.TooEarly -> "本月初，暂不预测"
        ForecastState.MonthAlmostOver -> "本月剩余不足半天"
        is ForecastState.Value -> forecast.exhaustDate?.let { date ->
            "按当前速度，预计 ${date.monthValue} 月 ${date.dayOfMonth} 日左右用尽"
        } ?: "按当前速度，月底剩余约 " + forecast.projectedBalanceKb.roundToLong().flowText()
    }

    /**
     * 首页告警文案（原型口径）：预计用尽日 + 比月底早几天。
     * 「早 N 天」= 当月天数 − 预计用尽日；仅当用尽日落在本月且早于月底时追加，
     * 否则回落到 [forecastText]，不做跨月猜测。
     */
    fun alertText(forecast: ForecastState?, daysInMonth: Int, now: Instant, zone: ZoneId = CN_ZONE): String {
        val base = forecastText(forecast)
        val exhaust = (forecast as? ForecastState.Value)?.exhaustDate ?: return base
        val localNow = now.atZone(zone).toLocalDate()
        // 只在本月内、且确实早于月底时说「早 N 天」；跨月 / 月末当天不追加
        if (exhaust.monthValue != localNow.monthValue || exhaust.year != localNow.year) return base
        val early = daysInMonth - exhaust.dayOfMonth
        if (early <= 0) return base
        return "按当前速度，预计 ${exhaust.monthValue} 月 ${exhaust.dayOfMonth} 日用尽，比月底早 $early 天"
    }

    /** 趋势提示文案（§3.6）：只用 `TrendView.level`，不在这里重算用量。 */
    fun trendText(level: com.keke.telecomflow.data.TrendLevel): String = when (level) {
        com.keke.telecomflow.data.TrendLevel.HIGH -> "最近 3 天用量偏高（均高于日均可用 1.5 倍）"
        com.keke.telecomflow.data.TrendLevel.NORMAL -> "最近 3 天用量正常"
        com.keke.telecomflow.data.TrendLevel.UNKNOWN -> "最近 3 天用量正常（日均可用未知，无法比较）"
        com.keke.telecomflow.data.TrendLevel.INSUFFICIENT -> "快照不足，暂不评估趋势"
    }
}
