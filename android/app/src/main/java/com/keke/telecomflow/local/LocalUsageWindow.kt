package com.keke.telecomflow.local

import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.core.Consts
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * 本机用量的时间窗口与覆盖度（PLAN §9 显示口径；**唯一实现**，UI 与设置页只消费）。
 *
 * 全部为纯函数：`now` 由调用方（`AppClock`）注入，不读设备默认时区、不直读系统时钟。
 */
object LocalUsageWindow {

    /** 采样窗口：`[start, end)` 语义按 `Instant` 两端口径使用（nsm 入参为毫秒）。 */
    data class Window(val start: Instant, val end: Instant)

    enum class CoverageTier { FULL, PARTIAL, NONE }

    /** `coverageHours` 是「本机实际可读到的时长」，`lostHours` 是窗口起点到可读起点之间丢失的时长。 */
    data class Coverage(val coverageHours: Long, val lostHours: Long, val tier: CoverageTier)

    /**
     * 计费自然月起点（`Asia/Shanghai` 当月 1 日 00:00:00）。
     *
     * 电信账单的「已用/总量/剩余」本身就是当月自然月累计，故本地窗口与账单同起点，
     * 不需要用户配置账单起始日；中国自 1991 年起无夏令时，结论全年稳定。
     */
    fun monthStart(now: Instant, zone: ZoneId = CN_ZONE): Instant =
        ZonedDateTime.ofInstant(now, zone)
            .with(TemporalAdjusters.firstDayOfMonth())
            .truncatedTo(ChronoUnit.DAYS)
            .toInstant()

    /**
     * 采样窗口：`end = now`、`start = 当月起点`。
     *
     * 时钟回拨到「本月起点之前」属防御分支（纯函数由 `now` 推导时不可达）：窗口退化为
     * `[now − 1h, now]`，让调用方按 `windowStart != monthStart(now)` 走 `OtherMonth` 文案，
     * 不写 0、不冒充本月读数。
     */
    fun windowOf(now: Instant, zone: ZoneId = CN_ZONE): Window {
        val monthStart = monthStart(now, zone)
        val start = if (monthStart.isAfter(now)) now.minus(Duration.ofHours(1)) else monthStart
        return Window(start, end = now)
    }

    /**
     * 当天窗口：`[今天 00:00, endExclusive)`（「今天已用」补量段与静默期探针共用）。
     *
     * 防御：`endExclusive` 早于当天起点（时钟回拨）时退化为 0 长度窗口，
     * 让调用方按「空桶 + 被开机完整覆盖」出真 0，不回退到上一天、不写负数窗口。
     */
    fun dayWindow(now: Instant, endExclusive: Instant = now, zone: ZoneId = CN_ZONE): Window {
        val dayStart = now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant()
        val end = if (endExclusive.isBefore(dayStart)) dayStart else endExclusive
        return Window(dayStart, end)
    }

    /**
     * 覆盖度：平台不承诺保留窗口（目标机实测 ≈ since-boot，不是 30 天），必须显式声明。
     *
     * - `coverageStart = max(windowStart, coveredFrom, bootAt)`：`coveredFrom` 来自 nsm 最早桶，
     *   `bootAt` 是下限（重启后 DB 最早桶就是开机时刻，不允许把「重启前」算成可读）；
     * - `coveredFrom == null` → `coverageHours = 0` + `NONE`（无任何可用桶，不出主数值）；
     * - 三档阈值 `LOST_TOLERANT_HOURS`：丢失 ≤ 2h 视为整月可读（桶边界误差），否则为部分覆盖。
     */
    fun coverage(windowStart: Instant, coveredFrom: Instant?, bootAt: Instant, now: Instant): Coverage {
        val bootBound = if (bootAt.isAfter(windowStart)) bootAt else windowStart
        val readableFrom = coveredFrom ?: return Coverage(
            coverageHours = 0L,
            lostHours = hoursBetween(windowStart, bootBound),
            tier = CoverageTier.NONE,
        )
        val coverageStart = if (readableFrom.isAfter(bootBound)) readableFrom else bootBound
        val coverageHours = hoursBetween(coverageStart, now)
        val lostHours = hoursBetween(windowStart, coverageStart)
        val tier = when {
            coverageHours <= 0L -> CoverageTier.NONE
            lostHours <= Consts.LOST_TOLERANT_HOURS -> CoverageTier.FULL
            else -> CoverageTier.PARTIAL
        }
        return Coverage(coverageHours, lostHours, tier)
    }

    /** 整小时数，负数按 0 处理（时钟异常防御，不产生负时长文案）。 */
    fun hoursBetween(from: Instant, to: Instant): Long {
        val hours = Duration.between(from, to).toHours()
        return if (hours < 0L) 0L else hours
    }
}
