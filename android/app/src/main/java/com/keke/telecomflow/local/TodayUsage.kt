package com.keke.telecomflow.local

import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.data.model.DailySnapshot
import com.keke.telecomflow.data.model.LocalUsageStatus
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** 今日已用的数值来源：UI 只按它切换口径文案，不做数值判断。 */
enum class TodayUsageSource {
    /** 本机 `[00:00, now)`（**主路径**，纯本机口径）。 */
    LOCAL_WINDOW,

    /** 本机现查不可用时的降级①：本机 `[00:00, f.at)` + 账单增量。 */
    GAP_PLUS_BILL,

    /** 降级②：只有账单增量（无补量 / 补量失效）。 */
    BILL_DELTA,

    /** 不出数。 */
    NONE,
}

/** 命中哪条守卫；`NONE` = 无降级。判定顺序固定，先命中先返回。 */
enum class TodayUsageGuard {
    NONE,
    CLAMPED_TO_MONTH,
    NO_CURRENT,
    BILL_DELTA_NEGATIVE,
    SNAPSHOT_IN_FUTURE,
    GAP_ABSENT,
    GAP_STALE,
    LOCAL_ABSENT,
    LOCAL_PARTIAL,
    LOCAL_NO_ACCESS,
    LOCAL_UNSUPPORTED,
    LOCAL_UNREADABLE,
}

/** 「今天已用」的唯一结果类型：`usedKb == null` ⇒ UI `—`（禁止 0 兜底）。 */
data class TodayUsage(
    val usedKb: Long?,
    val source: TodayUsageSource,
    val guard: TodayUsageGuard,
)

/**
 * 「今天已用」口径的**唯一实现**（PLAN §9 / §11.1）。纯函数：`now` 注入，不读系统时钟、不读设备时区。
 *
 * **纯本机口径**，四级降级（顺序固定，先命中先返回）：
 * 1. **主路径**：本机 `[今天 00:00, now)`（探针读数可用）→ `LOCAL_WINDOW`；
 * 2. **降级①**：本机现查不可用但当天补量段匹配 → `gap.usedKb + (currentUsedKb − first.commonUsedKb)`
 *    → `GAP_PLUS_BILL`；
 * 3. **降级②**：只用账单增量 `currentUsedKb − first.commonUsedKb` → `BILL_DELTA`；
 * 4. **全不可得** → `usedKb = null` + `NONE`。
 *
 * 钳制策略（PLAN 已知限制 L7）：**主路径不钳制** —— 本机含免流 / 定向 / 热点，月初「今天」可能大于
 * 账单「当月累计」，钳制会显示错误的偏小数；只有降级①的组合值（本机段 + 账单增量）> 当月累计时才钳到
 * 当月累计并标 `CLAMPED_TO_MONTH`。
 *
 * 主路径**完全不读** `currentUsedKb` / `gap`：这两个输入为极端值时结果不变（Stage 3 反向断言）。
 */
object TodayUsageRules {

    /**
     * @param currentUsedKb 当前月累计 `FlowSummary.commonUsedKb`（仅降级路径使用，可 null）
     * @param firstSnapshot 当天首条快照（`date == today`，first-of-day 不可变；无则 null）
     * @param gap 已落盘的补量段 `local_today_gap_v1`（无则 null）
     * @param live UI 现查的 `[00:00, now)` 本机读数
     */
    fun compose(
        currentUsedKb: Long?,
        firstSnapshot: DailySnapshot?,
        gap: TodayLocalGap?,
        live: TodayLocalUsage?,
        now: Instant,
        zone: ZoneId = CN_ZONE,
    ): TodayUsage {
        val usable = usableLiveReading(live)
        if (usable != null) {
            // 主路径：纯本机读数，gap / billDelta 即使为极端值也不参与
            return TodayUsage(usable.usedKb, TodayUsageSource.LOCAL_WINDOW, TodayUsageGuard.NONE)
        }
        return fallback(currentUsedKb, firstSnapshot, gap, now, zone)
    }

    /** 探针读数能否走主路径：权限 OK / 空桶真 0、窗口被开机完整覆盖、读数非 null。 */
    private fun usableLiveReading(live: TodayLocalUsage?): TodayLocalUsage? {
        if (live == null) return null
        if (!live.complete) return null
        if (live.usedKb == null) return null
        val trusted = live.status == LocalUsageStatus.OK || live.status == LocalUsageStatus.EMPTY_WINDOW
        return if (trusted) live else null
    }

    private fun fallback(
        currentUsedKb: Long?,
        first: DailySnapshot?,
        gap: TodayLocalGap?,
        now: Instant,
        zone: ZoneId,
    ): TodayUsage {
        if (currentUsedKb == null) {
            return TodayUsage(null, TodayUsageSource.NONE, TodayUsageGuard.NO_CURRENT)
        }
        if (first == null) {
            // 没有当天首条快照 ⇒ 既无账单增量，也没有补量段的基线
            return TodayUsage(null, TodayUsageSource.NONE, TodayUsageGuard.LOCAL_ABSENT)
        }
        val delta = currentUsedKb - first.commonUsedKb
        if (delta < 0L) {
            return TodayUsage(null, TodayUsageSource.NONE, TodayUsageGuard.BILL_DELTA_NEGATIVE)
        }
        if (first.at.isAfter(now)) {
            return TodayUsage(delta, TodayUsageSource.BILL_DELTA, TodayUsageGuard.SNAPSHOT_IN_FUTURE)
        }
        if (gap == null) {
            return TodayUsage(delta, TodayUsageSource.BILL_DELTA, TodayUsageGuard.GAP_ABSENT)
        }
        if (!TodayLocalGapRules.matchesDay(first, gap, zone)) {
            return TodayUsage(delta, TodayUsageSource.BILL_DELTA, TodayUsageGuard.GAP_STALE)
        }
        val composed = gap.usedKb + delta
        if (composed > currentUsedKb) {
            // 仅降级①的组合值钳制；主路径（纯本机）不钳
            return TodayUsage(currentUsedKb, TodayUsageSource.GAP_PLUS_BILL, TodayUsageGuard.CLAMPED_TO_MONTH)
        }
        return TodayUsage(composed, TodayUsageSource.GAP_PLUS_BILL, TodayUsageGuard.NONE)
    }
}

/** 毫秒截断统一入口：落盘序列化会截到毫秒，比较必须在同一精度上做（否则 `gapEnd` 永远不匹配）。 */
internal fun Instant.truncateToMillis(): Instant = truncatedTo(ChronoUnit.MILLIS)
