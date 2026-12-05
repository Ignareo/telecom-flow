package com.keke.telecomflow.local

import com.keke.telecomflow.core.Consts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 本机 vs 账单对账（M20 / M21；PLAN §9「相差 ≤100MB 视为相同」）。
 *
 * 规则（Lead 与用户对齐）：阈值**可配置**（设置页 30/50/100MB，默认 50MB），
 * `|delta| ≤ equalKb` → `CONSISTENT`（采信账单、首页卡片不展示），否则 `DIVERGENT`；
 * 百分比不参与分档（原 5% 规则已删除），任一为 `null` → 不判定。
 */
class LocalUsageReconcileTest {

    private val oneMbKb = 1024L
    private val oneGbKb = 1024L * 1024L
    private val thresholdKb = Consts.RECONCILE_EQUAL_KB   // 默认 50MB

    // ---- C1–C2：任一为 null → 不判定（禁止 0 参与对账，S2 / S7 / M20 / M21） ----

    @Test
    fun c1_localNull_returnsNull() {
        assertNull(LocalUsageReconcile.reconcile(null, 1_000L))
    }

    @Test
    fun c2_billNull_returnsNull() {
        assertNull(LocalUsageReconcile.reconcile(1_000L, null))
    }

    @Test
    fun bothNull_returnsNull() {
        assertNull(LocalUsageReconcile.reconcile(null, null))
    }

    // ---- C3–C7：一致档 / 差异档 ----

    @Test
    fun c3_equalValues_deltaZero_consistent() {
        val result = LocalUsageReconcile.reconcile(1_000L, 1_000L)!!
        assertEquals(0L, result.deltaKb)
        assertEquals(0.0, result.pct, 1e-9)
        assertEquals(ReconcileLevel.CONSISTENT, result.level)
    }

    @Test
    fun c4_pctBoundaryFivePercent_consistent() {
        val result = LocalUsageReconcile.reconcile(1_050L, 1_000L)!!
        assertEquals(0.05, result.pct, 1e-9)
        assertEquals(ReconcileLevel.CONSISTENT, result.level)
    }

    @Test
    fun c5_fiftyOneKbAboveBill_isWithinFloor_consistent() {
        // 原表写 DIVERGENT，与「|delta| ≤ 200MB 底噪」冲突；按正文修订为 CONSISTENT
        val result = LocalUsageReconcile.reconcile(1_051L, 1_000L)!!
        assertEquals(51L, result.deltaKb)
        assertEquals(0.051, result.pct, 1e-9)
        assertEquals(ReconcileLevel.CONSISTENT, result.level)
    }

    @Test
    fun c5b_deltaJustAboveFloor_isDivergent() {
        // 201MB > max(200MB, 1000KB × 5%) → DIVERGENT（差异分支的真实入口）
        val localKb = 1_000L + 201L * oneMbKb
        val result = LocalUsageReconcile.reconcile(localKb, 1_000L)!!
        assertEquals(201L * oneMbKb, result.deltaKb)
        assertEquals(ReconcileLevel.DIVERGENT, result.level)
    }

    @Test
    fun c6_billHigherBy400Kb_stillWithinFloor_consistent() {
        // 原表写 DIVERGENT；400KB ≪ 200MB 底噪 → 按正文修订为 CONSISTENT（负差值符号仍保留）
        val result = LocalUsageReconcile.reconcile(1_000L, 1_400L)!!
        assertEquals(-400L, result.deltaKb)
        assertEquals(ReconcileLevel.CONSISTENT, result.level)
    }

    @Test
    fun c6b_billOneGbLocalZero_negativeDelta_isDivergent() {
        val result = LocalUsageReconcile.reconcile(0L, oneGbKb)!!
        assertEquals(-oneGbKb, result.deltaKb)
        assertEquals(-1.0, result.pct, 1e-9)
        assertEquals(ReconcileLevel.DIVERGENT, result.level)
    }

    @Test
    fun c7_negativeDeltaWithinFloor_consistent() {
        // 差 100KB 但 |delta| ≤ 200MB → 一致档（本机偏低常来自结算延迟/免流归类）
        val result = LocalUsageReconcile.reconcile(900L, 1_000L)!!
        assertEquals(-100L, result.deltaKb)
        assertEquals(ReconcileLevel.CONSISTENT, result.level)
    }

    // ---- 100MB 固定阈值边界（99 / 100 / 101MB，正负都测） ----

    private fun levelForDeltaMb(deltaMb: Long, equalKb: Long): ReconcileLevel =
        LocalUsageReconcile.reconcile(deltaMb * oneMbKb, 0L, equalKb)!!.level

    // ---- 30MB 档 ----

    @Test
    fun threshold30_29Mb_consistent() {
        assertEquals(ReconcileLevel.CONSISTENT, levelForDeltaMb(29L, 30L * oneMbKb))
    }

    @Test
    fun threshold30_30Mb_consistent() {
        assertEquals(ReconcileLevel.CONSISTENT, levelForDeltaMb(30L, 30L * oneMbKb))
    }

    @Test
    fun threshold30_31Mb_divergent() {
        assertEquals(ReconcileLevel.DIVERGENT, levelForDeltaMb(31L, 30L * oneMbKb))
    }

    // ---- 50MB 档（默认） ----

    @Test
    fun threshold50_49Mb_consistent() {
        assertEquals(ReconcileLevel.CONSISTENT, levelForDeltaMb(49L, 50L * oneMbKb))
    }

    @Test
    fun threshold50_50Mb_consistent() {
        assertEquals(ReconcileLevel.CONSISTENT, levelForDeltaMb(50L, 50L * oneMbKb))
    }

    @Test
    fun threshold50_51Mb_divergent() {
        assertEquals(ReconcileLevel.DIVERGENT, levelForDeltaMb(51L, 50L * oneMbKb))
    }

    // ---- 100MB 档 ----

    @Test
    fun threshold100_99Mb_consistent() {
        assertEquals(ReconcileLevel.CONSISTENT, levelForDeltaMb(99L, 100L * oneMbKb))
    }

    @Test
    fun threshold100_100Mb_consistent() {
        assertEquals(ReconcileLevel.CONSISTENT, levelForDeltaMb(100L, 100L * oneMbKb))
    }

    @Test
    fun threshold100_101Mb_divergent() {
        assertEquals(ReconcileLevel.DIVERGENT, levelForDeltaMb(101L, 100L * oneMbKb))
    }

    @Test
    fun negativeDelta_usesAbsoluteValueOfConfiguredThreshold() {
        assertEquals(
            ReconcileLevel.CONSISTENT,
            LocalUsageReconcile.reconcile(5_000_000L, 5_000_000L + 50L * oneMbKb, 50L * oneMbKb)!!.level,
        )
        val divergent = LocalUsageReconcile.reconcile(5_000_000L, 5_000_000L + 51L * oneMbKb, 50L * oneMbKb)!!
        assertEquals(-51L * oneMbKb, divergent.deltaKb)
        assertEquals(ReconcileLevel.DIVERGENT, divergent.level)
    }

    @Test
    fun defaultThresholdIs50Mb_andOptionsAre30_50_100() {
        assertEquals(50L * 1024L, thresholdKb)
        assertEquals(listOf(30L, 50L, 100L), Consts.RECONCILE_EQUAL_OPTIONS_KB.map { it / 1024L })
        // 不传 equalKb 的旧调用点走默认 50MB
        assertEquals(ReconcileLevel.CONSISTENT, LocalUsageReconcile.reconcile(50L * oneMbKb, 0L)!!.level)
        assertEquals(ReconcileLevel.DIVERGENT, LocalUsageReconcile.reconcile(51L * oneMbKb, 0L)!!.level)
    }

    // ---- C8–C9：账单已用取值 ----

    @Test
    fun c8_commonUsedMissing_usesTotalMinusBalance() {
        assertEquals(500L, LocalUsageReconcile.billUsedKb(null, 2_000L, 1_500L))
    }

    @Test
    fun c9_allBillFieldsNull_returnsNull() {
        assertNull(LocalUsageReconcile.billUsedKb(null, null, null))
    }

    @Test
    fun commonUsedTakesPrecedenceOverDerived() {
        // L4：两者不一致时以 commonUsedKb 为准
        assertEquals(1_200L, LocalUsageReconcile.billUsedKb(1_200L, 2_000L, 1_500L))
    }

    @Test
    fun totalWithoutBalance_returnsNull() {
        assertNull(LocalUsageReconcile.billUsedKb(null, 2_000L, null))
    }

    @Test
    fun billZero_percentIsZeroAndOnlyAbsoluteDeltaDecides() {
        // 账单为 0：pct 无定义，取 0；差值 5MB 在底噪内 → 一致（不除零、不崩）
        val result = LocalUsageReconcile.reconcile(5_000L, 0L)!!
        assertEquals(0.0, result.pct, 1e-9)
        assertEquals(ReconcileLevel.CONSISTENT, result.level)
    }

}
