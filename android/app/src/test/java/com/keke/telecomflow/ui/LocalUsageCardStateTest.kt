package com.keke.telecomflow.ui

import com.keke.telecomflow.data.model.LocalUsageSnapshot
import com.keke.telecomflow.data.model.LocalUsageStatus
import com.keke.telecomflow.local.ReconcileLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * 首页「本机已用」卡片的状态映射（纯函数，不渲染；design §7.2–§7.4）。
 *
 * 覆盖矩阵格：M2（未授权不出 0）、M3（撤销后旧值 + 读数中断）、M7（真 0 可出）、
 * M11/M25（跨月不出本月值）、M20/M21（账单缺失不伪造差值）、M23（首次安装无值）。
 */
class LocalUsageCardStateTest {

    private val now = Instant.parse("2026-12-04T13:05:00+08:00")
    private val windowStart = Instant.parse("2026-12-01T00:00:00+08:00")
    private val lastMonthStart = Instant.parse("2026-11-01T00:00:00+08:00")

    private fun snapshot(
        status: LocalUsageStatus = LocalUsageStatus.OK,
        usedKb: Long? = 1_234L,
        coverageHours: Long = 85L,
        sampledAt: Instant = now.minusSeconds(12 * 60),
        window: Instant = windowStart,
    ): LocalUsageSnapshot = LocalUsageSnapshot(
        sampledAt = sampledAt,
        windowStart = window,
        windowEnd = sampledAt,
        usedKb = usedKb,
        coveredFrom = window,
        coverageHours = coverageHours,
        status = status,
    )

    private fun map(
        snapshot: LocalUsageSnapshot?,
        access: Boolean = true,
        billUsedKb: Long? = null,
    ): LocalUsageCardState = LocalUsageCardStateMapper.map(snapshot, now, access, billUsedKb)

    // ---- M2：未授权且无旧值 → 只出 Banner，不出现 0 GB ----

    @Test
    fun m2_noAccessWithoutStoredValue_showsBannerOnly() {
        assertEquals(LocalUsageCardState.NoAccess, map(snapshot = null, access = false))
        // 未授权 + 有旧值但旧值已不可作为本月读数（跨月）→ 同样只出 Banner（见下一格）
    }

    @Test
    fun m2_noAccessButOtherMonthValue_showsBannerOnly() {
        val lastMonth = snapshot(window = lastMonthStart, sampledAt = Instant.parse("2026-11-30T12:00:00+08:00"))
        assertEquals(LocalUsageCardState.NoAccess, map(lastMonth, access = false))
    }

    // ---- M3：撤销后旧值保留 + 「读数中断」 ----

    @Test
    fun m3_revokedWithFreshValue_keepsReadingAndMarksInterrupted() {
        val state = map(snapshot(), access = false)
        assertTrue(state is LocalUsageCardState.Reading)
        state as LocalUsageCardState.Reading
        assertTrue("撤销后必须标读数中断", state.interrupted)
        assertEquals(1_234L, state.usedKb)
        assertNull("撤销后不拿旧值参与对账", state.reconcile)
    }

    // ---- M23：已授权但还没采样 ----

    @Test
    fun m23_accessGrantedWithoutStoredValue_waitsForFirstSample() {
        val state = map(snapshot = null, access = true)
        assertTrue(state is LocalUsageCardState.Unavailable)
        assertEquals(LocalUsageUnavailableReason.PENDING, (state as LocalUsageCardState.Unavailable).reason)
        assertTrue(state.usageAccessGranted)
    }

    // ---- M11 / M25：跨月 ----

    @Test
    fun m11_lastMonthValue_isOtherMonth_notCurrent() {
        val lastMonth = snapshot(window = lastMonthStart, sampledAt = Instant.parse("2026-11-30T12:00:00+08:00"))
        val state = map(lastMonth)
        assertTrue(state is LocalUsageCardState.Unavailable)
        assertEquals(LocalUsageUnavailableReason.OTHER_MONTH, (state as LocalUsageCardState.Unavailable).reason)
    }

    // ---- M20 / M21 / M22：账单缺失不伪造差值，两边都有才出对账 ----

    @Test
    fun m20_billMissing_noReconcileAndNoBillLine() {
        val state = map(snapshot(), billUsedKb = null) as LocalUsageCardState.Reading
        assertNull(state.billUsedKb)
        assertNull(state.reconcile)
        assertEquals(1_234L, state.usedKb)
    }

    @Test
    fun m21_billUsedUnavailable_noReconcile() {
        // billUsedKb 由 LocalUsageReconcile.billUsedKb 给出；这里模拟其返回 null（账单不可用）
        val state = map(snapshot(), billUsedKb = null) as LocalUsageCardState.Reading
        assertNull(state.reconcile)
    }

    @Test
    fun m22_bothPresent_reconcileUsesSingleSource() {
        val state = map(snapshot(usedKb = 1_051L), billUsedKb = 1_000L) as LocalUsageCardState.Reading
        assertEquals(1_000L, state.billUsedKb)
        val reconcile = state.reconcile!!
        assertEquals(51L, reconcile.deltaKb)
        assertEquals(ReconcileLevel.CONSISTENT, reconcile.level)
    }

    @Test
    fun m22_largeDelta_isDivergent() {
        val usedKb = 1_000L + 201L * 1024L * 1024L
        val state = map(snapshot(usedKb = usedKb), billUsedKb = 1_000L) as LocalUsageCardState.Reading
        assertEquals(ReconcileLevel.DIVERGENT, state.reconcile!!.level)
    }

    // ---- M7：真 0（窗口被开机完整覆盖）可以出数 ----

    @Test
    fun m7_zeroUsageEmptyWindow_isReadingWithZero() {
        val state = map(snapshot(status = LocalUsageStatus.EMPTY_WINDOW, usedKb = 0L)) as LocalUsageCardState.Reading
        assertEquals(0L, state.usedKb)
        assertEquals(85L, state.coverageHours)
    }

    // ---- 覆盖不足：partialCoverage 标记（N17） ----

    @Test
    fun partialCoverage_whenLostHoursExceedTolerance() {
        val state = map(snapshot(coverageHours = 24L)) as LocalUsageCardState.Reading
        assertEquals(61L, state.coverageLostHours)   // 本月已过 85h − 可读 24h
        assertTrue("覆盖不足必须可判定", state.coverageLostHours > 2L)
    }

    @Test
    fun fullCoverage_whenLossWithinTolerance() {
        val state = map(snapshot(coverageHours = 85L)) as LocalUsageCardState.Reading
        assertEquals(0L, state.coverageLostHours)
        assertEquals(85L, state.coverageHours)
    }

    // ---- 其余降级态 ----

    @Test
    fun staleSample_isStaleUnavailable() {
        val state = map(snapshot(sampledAt = now.minusSeconds(25 * 3600)))
        assertEquals(LocalUsageUnavailableReason.STALE, (state as LocalUsageCardState.Unavailable).reason)
    }

    @Test
    fun unsupportedStatus_isUnsupported() {
        val state = map(snapshot(status = LocalUsageStatus.UNSUPPORTED, usedKb = null))
        assertEquals(LocalUsageUnavailableReason.UNSUPPORTED, (state as LocalUsageCardState.Unavailable).reason)
    }

    @Test
    fun errorStatus_isError() {
        val state = map(snapshot(status = LocalUsageStatus.ERROR, usedKb = null))
        assertEquals(LocalUsageUnavailableReason.ERROR, (state as LocalUsageCardState.Unavailable).reason)
    }

    @Test
    fun emptyWindowWithoutValue_isNoWindowData() {
        val state = map(snapshot(status = LocalUsageStatus.EMPTY_WINDOW, usedKb = null, coverageHours = 0L))
        assertEquals(LocalUsageUnavailableReason.NO_WINDOW, (state as LocalUsageCardState.Unavailable).reason)
    }

    @Test
    fun noUsageAccessStatusWithStoredValue_isPendingNotZero() {
        val state = map(snapshot(status = LocalUsageStatus.NO_USAGE_ACCESS, usedKb = null))
        assertEquals(LocalUsageUnavailableReason.PENDING, (state as LocalUsageCardState.Unavailable).reason)
    }

    // ---- 差异说明文案（2026-12-04 实测：热点已计入，不再作为「本机偏低」的原因） ----

    @Test
    fun hotspotNote_statesTetheringIsCounted_notALowerBiasCause() {
        assertTrue("必须明确写出热点已计入", LocalUsageHotspotNote.contains("已计入"))
        assertFalse("不得再把热点写成「本机偏低」", LocalUsageHotspotNote.contains("偏低"))
        assertTrue("差异原因里不得再出现热点", LocalUsageDiffReasons.none { it.contains("热点") })
        assertFalse(LocalUsageDiffReasons.joinToString().contains("热点共享"))
    }

    @Test
    fun diffReasons_keepFourMeasurableCauses() {
        assertEquals(4, LocalUsageDiffReasons.size)
        assertTrue(LocalUsageDiffReasons.any { it.contains("免流") || it.contains("定向") })
        assertTrue(LocalUsageDiffReasons.any { it.contains("结算延迟") })
        assertTrue(LocalUsageDiffReasons.any { it.contains("双卡合并") })
        assertTrue(LocalUsageDiffReasons.any { it.contains("保留窗口") || it.contains("开机") })
    }

    @Test
    fun diffReasons_doNotHardcodeFormattedUnits() {
        // 文案只描述原因，不出现自拼的 GB/MB/% 数值（显示口径仍只走 ui/Format.kt）
        val joined = LocalUsageDiffReasons.joinToString()
        assertFalse(joined.contains("GB"))
        assertFalse(joined.contains("MB"))
        assertFalse(joined.contains("%"))
    }

    // ---- 首页可见性：相差 ≤100MB → 整卡不渲染；差异 / 账单不可用 → 卡片；其余 → 一行提示 ----

    private val oneMbKb = 1024L

    @Test
    fun visibility_49MbUnderDefault50_hidesCardEntirely() {
        // 默认阈值 50MB：49MB 差视为相同 → 整卡不渲染
        val state = map(snapshot(usedKb = 1_000L), billUsedKb = 1_000L + 49L * oneMbKb)
        assertEquals(LocalUsageCardVisibility.Hidden, localUsageCardVisibility(state))
    }

    @Test
    fun visibility_consistentAtConfiguredHundredMb_hidesCardEntirely() {
        // 设置页选 100MB 时：100MB 差也视为相同
        val state = LocalUsageCardStateMapper.map(
            snapshot = snapshot(usedKb = 1_000L),
            now = now,
            usageAccessGranted = true,
            billUsedKb = 1_000L + 100L * oneMbKb,
            equalKb = 100L * 1024L,
        )
        assertEquals(LocalUsageCardVisibility.Hidden, localUsageCardVisibility(state))
    }

    @Test
    fun visibility_51MbOverDefault50_rendersDiffCard() {
        val state = map(snapshot(usedKb = 1_000L + 51L * oneMbKb), billUsedKb = 1_000L)
        assertEquals(LocalUsageCardVisibility.Card, localUsageCardVisibility(state))
    }

    @Test
    fun visibility_billUnavailable_stillShowsCard() {
        // 账单不可用：没有「相同」可采信，本机读数仍有信息量
        val state = map(snapshot(), billUsedKb = null)
        assertEquals(LocalUsageCardVisibility.Card, localUsageCardVisibility(state))
    }

    @Test
    fun visibility_noAccess_isInlineHintNotCard() {
        assertEquals(LocalUsageCardVisibility.InlineHint, localUsageCardVisibility(map(null, access = false)))
    }

    @Test
    fun visibility_noWindowData_isInlineHintNotCard() {
        val state = map(snapshot(status = LocalUsageStatus.EMPTY_WINDOW, usedKb = null, coverageHours = 0L))
        assertEquals(LocalUsageCardVisibility.InlineHint, localUsageCardVisibility(state))
    }

    @Test
    fun visibility_interruptedReading_isInlineHintNotCard() {
        val state = map(snapshot(), access = false)
        assertEquals(LocalUsageCardVisibility.InlineHint, localUsageCardVisibility(state))
    }

    @Test
    fun visibility_otherMonth_isInlineHintNotCard() {
        val lastMonth = snapshot(window = lastMonthStart, sampledAt = Instant.parse("2026-11-30T12:00:00+08:00"))
        assertEquals(LocalUsageCardVisibility.InlineHint, localUsageCardVisibility(map(lastMonth)))
    }
}
