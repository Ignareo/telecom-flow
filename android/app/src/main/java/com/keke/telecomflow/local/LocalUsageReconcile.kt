package com.keke.telecomflow.local

import com.keke.telecomflow.core.Consts
import kotlin.math.abs

/** 差值档位：`CONSISTENT` = 「与账单基本一致」，`DIVERGENT` = 「差异 ±x（±y%）」。 */
enum class ReconcileLevel { CONSISTENT, DIVERGENT }

/** 本机 vs 账单的差值：`deltaKb = localKb − billUsedKb`（负数代表本机偏低），`pct = delta / bill`。 */
data class Reconcile(val deltaKb: Long, val pct: Double, val level: ReconcileLevel)

/**
 * 本机读数与账单已用的对账（**唯一实现**，首页只消费结果，不自己算差值/百分比）。
 *
 * 分档唯一判据：`|deltaKb| <= equalKb`（设置项，默认 [Consts.RECONCILE_EQUAL_KB] = 50MB）
 * → `CONSISTENT`，否则 `DIVERGENT`。阈值不随账单量级缩放（原 5% 规则已删除），
 * 由设置页在 30/50/100MB 三档中选择；「一致」时首页卡片整卡不展示（采信账单）。
 *
 * 任一为 null → 不判定（返回 null）：**禁止**拿 0 参与对账（S2/S7）。
 */
object LocalUsageReconcile {

    fun reconcile(
        localKb: Long?,
        billUsedKb: Long?,
        equalKb: Long = Consts.RECONCILE_EQUAL_KB,
    ): Reconcile? {
        if (localKb == null || billUsedKb == null) return null
        val delta = localKb - billUsedKb
        // pct 仅作展示（差值百分比文案），不参与分档；账单为 0 时无定义取 0，避免除零
        val pct = if (billUsedKb == 0L) 0.0 else delta.toDouble() / billUsedKb.toDouble()
        val level = if (abs(delta) <= equalKb) ReconcileLevel.CONSISTENT else ReconcileLevel.DIVERGENT
        return Reconcile(delta, pct, level)
    }

    /**
     * 账单已用（KB）：`commonUsedKb` 优先；缺失时用 `commonTotalKb − commonBalanceKb`；
     * 两者都不可得 → null（不写 0，S2/S7）。
     */
    fun billUsedKb(commonUsedKb: Long?, commonTotalKb: Long?, commonBalanceKb: Long?): Long? {
        if (commonUsedKb != null) return commonUsedKb
        if (commonTotalKb != null && commonBalanceKb != null) return commonTotalKb - commonBalanceKb
        return null
    }
}
