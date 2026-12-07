package com.keke.telecomflow.ui

import com.keke.telecomflow.data.model.LocalUsageStatus
import com.keke.telecomflow.local.TodayUsage
import com.keke.telecomflow.local.TodayUsageGuard
import com.keke.telecomflow.local.TodayUsageSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「今天已用」`ⓘ` 文案的唯一出处（PLAN §9，纯本机口径）：三套口径 + 降级诊断，单测直接断言这里。
 *
 * 回归点：
 * - 主路径文案必须讲清「本机口径含免流/定向与双卡合并、可能与电信计费有差异」；
 * - 降级文案必须讲清「这是估算 / 只有账单增量」，不能让用户以为仍是本机实时值；
 * - 未授权时**先看 `live.status` 再看 guard**（NIT-3），不能被 `LOCAL_PARTIAL` 吞掉。
 */
class TodayUsageCaptionTest {

    private fun usage(
        usedKb: Long?,
        source: TodayUsageSource,
        guard: TodayUsageGuard,
    ): TodayUsage = TodayUsage(usedKb, source, guard)

    // ---- 三套口径文案 ----

    @Test
    fun localWindow_isThePrimaryCaliber_andDisclosesDeviation() {
        val caption = todayUsageCaption(
            usage(1_242_731L, TodayUsageSource.LOCAL_WINDOW, TodayUsageGuard.NONE),
            liveStatus = LocalUsageStatus.OK,
        )
        assertEquals(TodayUsageCaptions.LOCAL_WINDOW, caption)
        assertTrue("必须说明是本机读数：$caption", caption.contains("本机读数"))
        assertTrue("必须披露免流/定向：$caption", caption.contains("免流"))
        assertTrue("必须披露双卡合并：$caption", caption.contains("双卡合并"))
        assertTrue("必须提示与计费有差异：$caption", caption.contains("差异"))
    }

    @Test
    fun gapPlusBill_saysItIsAnEstimate() {
        val caption = todayUsageCaption(
            usage(327_820L, TodayUsageSource.GAP_PLUS_BILL, TodayUsageGuard.NONE),
            liveStatus = null,
        )
        assertEquals(TodayUsageCaptions.GAP_PLUS_BILL, caption)
        assertTrue(caption.contains("估算"))
        assertTrue(caption.contains("首条快照"))
    }

    @Test
    fun billDelta_saysOnlyBillDelta() {
        val caption = todayUsageCaption(
            usage(103_690L, TodayUsageSource.BILL_DELTA, TodayUsageGuard.GAP_ABSENT),
            liveStatus = null,
        )
        assertEquals(TodayUsageCaptions.BILL_DELTA, caption)
        assertTrue(caption.contains("账单增量"))
    }

    @Test
    fun threeSourceCaptions_areMutuallyDistinct() {
        val local = todayUsageCaption(usage(1L, TodayUsageSource.LOCAL_WINDOW, TodayUsageGuard.NONE), null)
        val gap = todayUsageCaption(usage(1L, TodayUsageSource.GAP_PLUS_BILL, TodayUsageGuard.NONE), null)
        val bill = todayUsageCaption(usage(1L, TodayUsageSource.BILL_DELTA, TodayUsageGuard.GAP_STALE), null)
        assertNotEquals(local, gap)
        assertNotEquals(gap, bill)
        assertNotEquals(local, bill)
    }

    @Test
    fun localWindow_captionIsIndependentOfLiveStatus() {
        // 主路径一定有可用读数；liveStatus 只用于降级/无读数诊断
        val withStatus = todayUsageCaption(
            usage(1_000L, TodayUsageSource.LOCAL_WINDOW, TodayUsageGuard.NONE),
            LocalUsageStatus.OK,
        )
        val withoutStatus = todayUsageCaption(
            usage(1_000L, TodayUsageSource.LOCAL_WINDOW, TodayUsageGuard.NONE),
            null,
        )
        assertEquals(withStatus, withoutStatus)
    }

    // ---- 降级变体 ----

    @Test
    fun clampedGap_appendsClampNote() {
        val caption = todayUsageCaption(
            usage(11_732_274L, TodayUsageSource.GAP_PLUS_BILL, TodayUsageGuard.CLAMPED_TO_MONTH),
            liveStatus = null,
        )
        assertEquals(TodayUsageCaptions.GAP_PLUS_BILL_CLAMPED, caption)
        assertTrue(caption.contains("上限"))
    }

    @Test
    fun snapshotInFuture_usesBillCaptionWithDiagnostic() {
        val caption = todayUsageCaption(
            usage(103_690L, TodayUsageSource.BILL_DELTA, TodayUsageGuard.SNAPSHOT_IN_FUTURE),
            liveStatus = null,
        )
        assertEquals(TodayUsageCaptions.BILL_DELTA_FUTURE, caption)
    }

    @Test
    fun gapFallbackWithNoAccess_tellsUserToGrantPermission() {
        // 未授权时降级到①，文案必须指向权限，不能只说「估算」
        val caption = todayUsageCaption(
            usage(327_820L, TodayUsageSource.GAP_PLUS_BILL, TodayUsageGuard.NONE),
            liveStatus = LocalUsageStatus.NO_USAGE_ACCESS,
        )
        assertEquals(TodayUsageCaptions.GAP_PLUS_BILL_NO_ACCESS, caption)
        assertTrue(caption.contains("使用情况访问"))
    }

    @Test
    fun billFallbackWithNoAccess_tellsUserToGrantPermission() {
        val caption = todayUsageCaption(
            usage(103_690L, TodayUsageSource.BILL_DELTA, TodayUsageGuard.GAP_ABSENT),
            liveStatus = LocalUsageStatus.NO_USAGE_ACCESS,
        )
        assertEquals(TodayUsageCaptions.BILL_DELTA_NO_ACCESS, caption)
        assertTrue(caption.contains("使用情况访问"))
    }

    // ---- 无读数诊断（NIT-3：live.status 优先于 guard） ----

    @Test
    fun noAccessButWindowPartial_stillTellsUserToGrantPermission() {
        // compose 先判 complete → guard = LOCAL_PARTIAL，但 live.status = NO_USAGE_ACCESS
        val caption = todayUsageCaption(
            usage(null, TodayUsageSource.NONE, TodayUsageGuard.LOCAL_PARTIAL),
            liveStatus = LocalUsageStatus.NO_USAGE_ACCESS,
        )
        assertEquals(TodayUsageCaptions.LOCAL_NO_ACCESS, caption)
        assertNotEquals(TodayUsageCaptions.LOCAL_PARTIAL, caption)
    }

    @Test
    fun noAccessWithoutLiveReading_stillTellsUserToGrantPermission() {
        val caption = todayUsageCaption(
            usage(null, TodayUsageSource.NONE, TodayUsageGuard.LOCAL_NO_ACCESS),
            liveStatus = null,
        )
        assertEquals(TodayUsageCaptions.LOCAL_NO_ACCESS, caption)
    }

    @Test
    fun unsupportedLive_usesUnsupportedCaption() {
        val caption = todayUsageCaption(
            usage(null, TodayUsageSource.NONE, TodayUsageGuard.LOCAL_PARTIAL),
            liveStatus = LocalUsageStatus.UNSUPPORTED,
        )
        assertEquals(TodayUsageCaptions.LOCAL_UNSUPPORTED, caption)
    }

    @Test
    fun partialWithoutPermissionProblem_usesPartialCaption() {
        val caption = todayUsageCaption(
            usage(null, TodayUsageSource.NONE, TodayUsageGuard.LOCAL_PARTIAL),
            liveStatus = LocalUsageStatus.OK,
        )
        assertEquals(TodayUsageCaptions.LOCAL_PARTIAL, caption)
    }

    @Test
    fun unreadable_usesUnreadableCaption() {
        val caption = todayUsageCaption(
            usage(null, TodayUsageSource.NONE, TodayUsageGuard.LOCAL_UNREADABLE),
            liveStatus = LocalUsageStatus.ERROR,
        )
        assertEquals(TodayUsageCaptions.LOCAL_UNREADABLE, caption)
    }

    @Test
    fun probeNotRunYet_saysWaitingForSample() {
        val caption = todayUsageCaption(
            usage(null, TodayUsageSource.NONE, TodayUsageGuard.LOCAL_ABSENT),
            liveStatus = null,
        )
        assertEquals(TodayUsageCaptions.LOCAL_ABSENT, caption)
    }

    @Test
    fun missingCurrentMonthValue_hasItsOwnCaption() {
        val caption = todayUsageCaption(
            usage(null, TodayUsageSource.NONE, TodayUsageGuard.NO_CURRENT),
            liveStatus = null,
        )
        assertEquals(TodayUsageCaptions.NO_CURRENT, caption)
    }

    @Test
    fun negativeBillDelta_hasItsOwnCaption() {
        val caption = todayUsageCaption(
            usage(null, TodayUsageSource.NONE, TodayUsageGuard.BILL_DELTA_NEGATIVE),
            liveStatus = null,
        )
        assertEquals(TodayUsageCaptions.BILL_DELTA_NEGATIVE, caption)
    }
}
