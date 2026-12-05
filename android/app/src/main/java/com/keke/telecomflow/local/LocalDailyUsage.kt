package com.keke.telecomflow.local

import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.core.Consts
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 每日用量的来源：账单差分（电信侧）优先，本机 netstats 仅在账单缺该天时兜底。 */
enum class DailyUsageSource { BILL, LOCAL }

/** 折线图的单日点：`usedKb` 是**当日**用量（不是月累计），`source` 供 UI 区分口径。 */
data class DailyUsageValue(val date: LocalDate, val usedKb: Long, val source: DailyUsageSource)

/**
 * 每日用量的纯函数口径（PLAN §9 折线图；**唯一实现**，HomeScreen 只消费结果）。
 *
 * 规则（Lead 已拍板）：
 * - 范围 = 「上月整月 + 本月 1 日到今天」（`Asia/Shanghai`），最多 `LOCAL_DAILY_KEEP_DAYS` 天；
 * - 本机日值只保留「日窗口完全在开机之后」（`dayStart >= bootAt`）的日子，更早/跨开机点 → `null`（不是 0）；
 * - 合并：同一天两者都有 → **账单**；账单缺 → 本机；都缺 → 不产点（不补 0）；
 * - 不写 `snapshotStore`：合成快照会踩 first-of-day / 跨月 Reset / 换套餐 Reset，并污染小组件「今日已用」。
 */
object LocalDailyUsage {

    /** 上月 1 日 → 今天（含）的日期序列，升序；跨年由 `minusMonths` 处理，最多 62 天。 */
    fun daysOf(now: Instant, zone: ZoneId = CN_ZONE): List<LocalDate> {
        val today = now.atZone(zone).toLocalDate()
        val lastMonthStart = today.withDayOfMonth(1).minusMonths(1)
        val days = ArrayList<LocalDate>(Consts.LOCAL_DAILY_KEEP_DAYS)
        var day = lastMonthStart
        while (!day.isAfter(today) && days.size < Consts.LOCAL_DAILY_KEEP_DAYS) {
            days += day
            day = day.plusDays(1)
        }
        return days
    }

    /**
     * 把「已按天取到的本机量」裁到本机实际可读的窗口内。
     *
     * `bucketsByDay` 由采样器逐日 `querySummaryForDevice` 得到；这里只负责覆盖判定：
     * `dayStart >= bootAt` 才有值，跨开机点或早于开机 → `null`（R3）。
     */
    fun aggregate(
        bucketsByDay: Map<LocalDate, Long?>,
        bootAt: Instant,
        now: Instant,
        zone: ZoneId = CN_ZONE,
    ): Map<LocalDate, Long?> = daysOf(now, zone).associateWith { day ->
        val dayStart = day.atStartOfDay(zone).toInstant()
        if (dayStart.isBefore(bootAt)) null else bucketsByDay[day]
    }

    /**
     * 合并两个来源（R1）：账单差分优先，本机兜底；两边都缺 / 为 `null` 的日子不产点。
     * 返回按日期升序的 map，UI 直接按序画点即可。
     */
    fun merge(
        billDaily: Map<LocalDate, Long?>,
        localDaily: Map<LocalDate, Long?>,
    ): Map<LocalDate, DailyUsageValue> {
        val result = LinkedHashMap<LocalDate, DailyUsageValue>()
        val dates = (billDaily.keys + localDaily.keys).sorted()
        for (date in dates) {
            val bill = billDaily[date]
            if (bill != null) {
                result[date] = DailyUsageValue(date, bill, DailyUsageSource.BILL)
                continue
            }
            val local = localDaily[date] ?: continue
            result[date] = DailyUsageValue(date, local, DailyUsageSource.LOCAL)
        }
        return result
    }

    /** 保留窗口裁剪（R4）：只保留 [daysOf] 内的日期，最多 `LOCAL_DAILY_KEEP_DAYS` 条，更早丢弃。 */
    fun trim(
        values: Map<LocalDate, Long?>,
        now: Instant,
        zone: ZoneId = CN_ZONE,
    ): Map<LocalDate, Long?> {
        val allowed = daysOf(now, zone).toSet()
        return values.entries
            .filter { it.key in allowed }
            .sortedBy { it.key }
            .takeLast(Consts.LOCAL_DAILY_KEEP_DAYS)
            .associate { it.key to it.value }
    }
}
