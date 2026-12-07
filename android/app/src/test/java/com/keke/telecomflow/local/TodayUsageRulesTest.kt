package com.keke.telecomflow.local

import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.data.model.DailySnapshot
import com.keke.telecomflow.data.model.LocalUsageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/**
 * 「今天已用」纯本机口径的**四级降级链**（PLAN §9 / §11.1；Stage 3）。
 *
 * 判定顺序：`LOCAL_WINDOW` → `GAP_PLUS_BILL` → `BILL_DELTA` → `NONE`，先命中先返回。
 * 断言形态统一 `assertEquals(TodayUsage(...), compose(...))`：数值 + source + guard 三者同时锁定。
 *
 * 现场锚点：`M = 11_732_274`、`f.commonUsedKb = 11_628_584`、`d = 103_690`、`g = 224_130`、
 * 今天本机读数 `1_242_731 KiB`。
 */
class TodayUsageRulesTest {

    private companion object {
        const val MONTH_USED_KB: Long = 11_732_274L
        const val FIRST_MONTH_USED_KB: Long = 11_628_584L
        const val BILL_DELTA_KB: Long = MONTH_USED_KB - FIRST_MONTH_USED_KB   // 103_690
        const val GAP_KB: Long = 224_130L
        const val MONTH_BALANCE_KB: Long = 3_000_000L
        const val TOTAL_USED_KB: Long = 12_000_000L
        const val LOCAL_TODAY_KB: Long = 1_242_731L
    }

    private val firstAt: Instant = Instant.parse("2026-12-06T23:53:40.618Z")
    private val now: Instant = Instant.parse("2026-12-07T02:00:00Z")
    private val today: LocalDate = LocalDate.of(2026, 12, 7)
    private val dayStart: Instant = today.atStartOfDay(CN_ZONE).toInstant()

    private fun snapshot(
        at: Instant = firstAt,
        usedKb: Long = FIRST_MONTH_USED_KB,
        date: LocalDate = today,
    ): DailySnapshot = DailySnapshot(
        date = date,
        at = at,
        commonUsedKb = usedKb,
        commonBalanceKb = MONTH_BALANCE_KB,
        totalAmountUsedKb = TOTAL_USED_KB,
    )

    private fun gapOk(usedKb: Long = GAP_KB, end: Instant = firstAt, date: LocalDate = today): TodayLocalGap =
        TodayLocalGap(
            date = date,
            gapStart = date.atStartOfDay(CN_ZONE).toInstant(),
            gapEnd = end,
            usedKb = usedKb,
            status = LocalUsageStatus.OK,
            sampledAt = now,
        )

    private fun live(
        usedKb: Long? = LOCAL_TODAY_KB,
        complete: Boolean = true,
        status: LocalUsageStatus = LocalUsageStatus.OK,
    ): TodayLocalUsage = TodayLocalUsage(
        sampledAt = now,
        windowStart = dayStart,
        windowEnd = now,
        usedKb = usedKb,
        coveredFrom = if (complete) dayStart else now.minusSeconds(3_600),
        coverageHours = 2L,
        complete = complete,
        status = status,
    )

    private fun r(usedKb: Long?, source: TodayUsageSource, guard: TodayUsageGuard): TodayUsage =
        TodayUsage(usedKb, source, guard)

    private fun compose(
        currentUsedKb: Long? = MONTH_USED_KB,
        first: DailySnapshot? = snapshot(),
        gap: TodayLocalGap? = gapOk(),
        live: TodayLocalUsage? = null,
        at: Instant = now,
    ): TodayUsage = TodayUsageRules.compose(currentUsedKb, first, gap, live, at)

    // ================= 主路径：LOCAL_WINDOW（纯本机） =================

    @Test
    fun primary_usesLocalReading_whenEverythingAvailable() {
        assertEquals(
            r(LOCAL_TODAY_KB, TodayUsageSource.LOCAL_WINDOW, TodayUsageGuard.NONE),
            compose(live = live()),
        )
    }

    @Test
    fun primary_ignoresGapAndBillDelta_evenWhenExtreme() {
        // 反向断言：live 可用时，gap 与 billDelta 是极端值也不参与计算
        val normal = compose(live = live(), gap = gapOk(usedKb = 9_000_000L), currentUsedKb = MONTH_USED_KB)
        val other = compose(live = live(), gap = gapOk(usedKb = 1L), currentUsedKb = 1L)
        assertEquals(normal, other)
        assertEquals(LOCAL_TODAY_KB, normal.usedKb)
        assertEquals(TodayUsageSource.LOCAL_WINDOW, normal.source)
    }

    @Test
    fun primary_worksWithoutAnySnapshotOrBillData() {
        // 主路径不依赖当月累计 / 首条快照（静默期正是这种状态）
        assertEquals(
            r(LOCAL_TODAY_KB, TodayUsageSource.LOCAL_WINDOW, TodayUsageGuard.NONE),
            compose(currentUsedKb = null, first = null, gap = null, live = live()),
        )
    }

    @Test
    fun primary_zeroReading_isRealZero_notFallback() {
        // 00:00 整点的空桶（窗口被开机完整覆盖）是真 0，不是「无数据」
        assertEquals(
            r(0L, TodayUsageSource.LOCAL_WINDOW, TodayUsageGuard.NONE),
            compose(live = live(usedKb = 0L, status = LocalUsageStatus.EMPTY_WINDOW)),
        )
    }

    @Test
    fun primary_isNotClamped_whenLocalExceedsBillMonth() {
        // L7：本机今天可能 > 账单当月累计（免流/定向/热点不计费），纯本机口径**不钳制**
        val localToday = MONTH_USED_KB + 500_000L
        val result = compose(live = live(usedKb = localToday))
        assertEquals(r(localToday, TodayUsageSource.LOCAL_WINDOW, TodayUsageGuard.NONE), result)
        assertTrue("不得被账单月累计钳制", result.usedKb!! > MONTH_USED_KB)
    }

    // ================= 降级①：GAP_PLUS_BILL =================

    @Test
    fun fallbackGap_addsGapAndBillDelta() {
        assertEquals(
            r(GAP_KB + BILL_DELTA_KB, TodayUsageSource.GAP_PLUS_BILL, TodayUsageGuard.NONE),
            compose(live = live(usedKb = null, status = LocalUsageStatus.NO_USAGE_ACCESS)),
        )
    }

    @Test
    fun fallbackGap_zeroBillDelta_keepsGapOnly() {
        assertEquals(
            r(GAP_KB, TodayUsageSource.GAP_PLUS_BILL, TodayUsageGuard.NONE),
            compose(
                currentUsedKb = MONTH_USED_KB,
                first = snapshot(usedKb = MONTH_USED_KB),
                live = live(usedKb = null, status = LocalUsageStatus.UNSUPPORTED),
            ),
        )
    }

    @Test
    fun fallbackGap_partialWindow_liveUnusable() {
        // 窗口跨开机点 ⇒ 本机读数不可信 ⇒ 走降级①
        assertEquals(
            r(GAP_KB + BILL_DELTA_KB, TodayUsageSource.GAP_PLUS_BILL, TodayUsageGuard.NONE),
            compose(live = live(complete = false)),
        )
    }

    @Test
    fun fallbackGap_errorReading_fallsBack() {
        assertEquals(
            r(GAP_KB + BILL_DELTA_KB, TodayUsageSource.GAP_PLUS_BILL, TodayUsageGuard.NONE),
            compose(live = live(usedKb = null, status = LocalUsageStatus.ERROR)),
        )
    }

    @Test
    fun fallbackGap_clampsOnlyWhenComposedExceedsMonth() {
        // 仅降级①钳制（L7）：g + d > M
        val monthUsed = 900_000L
        val first = snapshot(usedKb = 500_000L)          // d = 400_000
        val gap = gapOk(usedKb = 600_000L)               // g + d = 1_000_000 > 900_000
        val result = compose(
            currentUsedKb = monthUsed,
            first = first,
            gap = gap,
            live = live(usedKb = null, status = LocalUsageStatus.NO_USAGE_ACCESS),
        )
        assertEquals(
            r(monthUsed, TodayUsageSource.GAP_PLUS_BILL, TodayUsageGuard.CLAMPED_TO_MONTH),
            result,
        )
        assertNotNull(result.usedKb)
        assertTrue(result.usedKb!! <= monthUsed)
    }

    @Test
    fun fallbackGap_exactlyAtMonth_isNotClamped() {
        val monthUsed = 900_000L
        val result = compose(
            currentUsedKb = monthUsed,
            first = snapshot(usedKb = 500_000L),
            gap = gapOk(usedKb = 500_000L),               // g + d = 500_000 + 400_000 == M
            live = null,
        )
        assertEquals(r(monthUsed, TodayUsageSource.GAP_PLUS_BILL, TodayUsageGuard.NONE), result)
    }

    // ================= 降级②：BILL_DELTA =================

    @Test
    fun fallbackBill_noGap_usesDeltaOnly() {
        assertEquals(
            r(BILL_DELTA_KB, TodayUsageSource.BILL_DELTA, TodayUsageGuard.GAP_ABSENT),
            compose(gap = null, live = null),
        )
    }

    @Test
    fun fallbackBill_staleGap_usesDeltaOnly() {
        assertEquals(
            r(BILL_DELTA_KB, TodayUsageSource.BILL_DELTA, TodayUsageGuard.GAP_STALE),
            compose(gap = gapOk(date = today.minusDays(1)), live = null),
        )
    }

    @Test
    fun fallbackBill_snapshotInFuture_usesDeltaOnly() {
        val future = now.plusSeconds(60)
        assertEquals(
            r(BILL_DELTA_KB, TodayUsageSource.BILL_DELTA, TodayUsageGuard.SNAPSHOT_IN_FUTURE),
            compose(first = snapshot(at = future), gap = gapOk(end = future), live = null),
        )
    }

    @Test
    fun fallbackBill_zeroDelta_isZeroNotAbsent() {
        assertEquals(
            r(0L, TodayUsageSource.BILL_DELTA, TodayUsageGuard.GAP_ABSENT),
            compose(
                currentUsedKb = MONTH_USED_KB,
                first = snapshot(usedKb = MONTH_USED_KB),
                gap = null,
                live = null,
            ),
        )
    }

    // ================= 全不可得：NONE =================

    @Test
    fun none_currentMissing_noCurrent() {
        assertEquals(
            r(null, TodayUsageSource.NONE, TodayUsageGuard.NO_CURRENT),
            compose(currentUsedKb = null, live = null),
        )
    }

    @Test
    fun none_negativeDelta_billDeltaNegative() {
        assertEquals(
            r(null, TodayUsageSource.NONE, TodayUsageGuard.BILL_DELTA_NEGATIVE),
            compose(currentUsedKb = 8_000_000L, first = snapshot(usedKb = 9_000_000L), live = null),
        )
    }

    @Test
    fun none_noFirstSnapshot_localAbsent() {
        // 无当天首条快照 ⇒ 既无账单增量也无补量基线
        assertEquals(
            r(null, TodayUsageSource.NONE, TodayUsageGuard.LOCAL_ABSENT),
            compose(first = null, live = null),
        )
    }

    @Test
    fun none_liveNullAndNoBaseline_stillNull_notZero() {
        val result = compose(currentUsedKb = MONTH_USED_KB, first = null, gap = null, live = null)
        assertEquals(null, result.usedKb)
        assertEquals(TodayUsageSource.NONE, result.source)
    }

    // ================= 降级链顺序（顺序固定，不得重排） =================

    @Test
    fun chainOrder_liveBeatsGap_evenWithPerfectGap() {
        val withLive = compose(live = live())
        val withoutLive = compose(live = null)
        assertEquals(TodayUsageSource.LOCAL_WINDOW, withLive.source)
        assertEquals(TodayUsageSource.GAP_PLUS_BILL, withoutLive.source)
        assertNotEquals(withLive, withoutLive)
    }

    @Test
    fun chainOrder_gapBeatsBill_whenGapMatches() {
        assertEquals(TodayUsageSource.GAP_PLUS_BILL, compose(live = null).source)
        assertEquals(TodayUsageSource.BILL_DELTA, compose(gap = null, live = null).source)
    }

    @Test
    fun chainOrder_unusableLiveStillAllowsGapFallback_forPermissionDenied() {
        // 未授权（NO_USAGE_ACCESS）+ gap 已落盘 → 降级①，不是「—」
        val result = compose(live = live(usedKb = null, status = LocalUsageStatus.NO_USAGE_ACCESS))
        assertEquals(GAP_KB + BILL_DELTA_KB, result.usedKb)
        assertEquals(TodayUsageSource.GAP_PLUS_BILL, result.source)
    }

    @Test
    fun emptyWindowWithoutValue_isNotUsableLive() {
        // 防御：EMPTY_WINDOW 但 usedKb == null（采样器不应产出）不得当主路径
        val result = compose(live = live(usedKb = null, status = LocalUsageStatus.EMPTY_WINDOW))
        assertEquals(TodayUsageSource.GAP_PLUS_BILL, result.source)
    }
}
