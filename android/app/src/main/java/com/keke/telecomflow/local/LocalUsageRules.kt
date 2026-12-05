package com.keke.telecomflow.local

import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.LocalUsageSnapshot
import com.keke.telecomflow.data.model.LocalUsageStatus
import java.time.Duration
import java.time.Instant

/** 写入判定结果（与 `SnapshotUpdate` 同风格）：`Kept` 的语义是「该键零写」，不是「写了同样的值」。 */
sealed interface LocalUsageWrite {
    /** 覆盖写：本次读数可信（`OK` / 已被开机完整覆盖的 `EMPTY_WINDOW`）。 */
    data object Recorded : LocalUsageWrite

    /** 零写：本次读数不可信，保留旧值（不擦除、不写 0）。 */
    data object Kept : LocalUsageWrite
}

/** `displayable` 的四值（PLAN §9 / M11 / M25）：`Current` 才允许出主数值。 */
enum class Displayability { Current, OtherMonth, Stale, NoData }

/**
 * 本机用量的「写不写 / 显示不显示」判据（**唯一实现**，UI 与 Store 都只调这里）。
 *
 * `null ≠ 0`：`usedKb == null` 一律 `Kept`；0 只在 nsm 明确给出 0 且窗口被开机完整覆盖时出现。
 * 跨月时旧值**不删除**：`displayable` 判 `OtherMonth` 让它不出数即可，删掉反而丢失诊断信息。
 */
object LocalUsageRules {

    private val STALE_AGE: Duration = Duration.ofHours(Consts.LOCAL_USAGE_STALE_HOURS)

    /**
     * 是否覆盖写。
     *
     * - `OK` / `EMPTY_WINDOW` 且 `usedKb != null` → `Recorded`（`EMPTY_WINDOW + 0` 是真 0，允许覆盖）；
     * - 其余（`NO_USAGE_ACCESS` / `UNSUPPORTED` / `ERROR` / 任何 `usedKb == null`）→ `Kept`。
     *
     * `stored` / `now` 保留在签名里以便未来加「跨月更严格」规则：当前口径是「旧值属其他月份时
     * 同样 Kept、不删除旧 key」，跨月展示由 `displayable` 判死，因此本判定对时间是单调的
     * ——不可信读数永远不会擦除已存读数。
     */
    @Suppress("UNUSED_PARAMETER")
    fun decide(stored: LocalUsageSnapshot?, incoming: LocalUsageSnapshot, now: Instant): LocalUsageWrite {
        if (incoming.usedKb == null) return LocalUsageWrite.Kept
        val trusted = incoming.status == LocalUsageStatus.OK || incoming.status == LocalUsageStatus.EMPTY_WINDOW
        return if (trusted) LocalUsageWrite.Recorded else LocalUsageWrite.Kept
    }

    /**
     * 能否作为「本月读数」展示。
     *
     * - 无存值 → `NoData`；
     * - `windowStart != monthStart(now)` → `OtherMonth`（跨月首分钟 / 时钟回拨，M11 / M25）；
     * - `sampledAt` 距今超过 `LOCAL_USAGE_STALE_HOURS`（含未来时刻，时钟异常）→ `Stale`（M3 读数中断）；
     * - 其余 → `Current`。
     */
    fun displayable(stored: LocalUsageSnapshot?, now: Instant): Displayability {
        if (stored == null) return Displayability.NoData
        if (stored.windowStart != LocalUsageWindow.monthStart(now)) return Displayability.OtherMonth
        val age = Duration.between(stored.sampledAt, now).abs()
        return if (age > STALE_AGE) Displayability.Stale else Displayability.Current
    }
}
