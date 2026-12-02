package com.keke.telecomflow.worker

import com.keke.telecomflow.data.model.ScheduleState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
import java.time.Instant

/**
 * PLAN §7.4 / §5.5 的退避口径：1× / 2× / 4×（上限 4×），成功清零，
 * `X201` 不进入退避表（由调用方保持 failStreak 且 nextEligibleAt=null）。
 */
class BackoffTest {

    private val now: Instant = Instant.parse("2026-12-02T06:00:00Z")
    private val base: Duration = Duration.ofMinutes(15)

    @Test
    fun effectiveInterval_capsAtFourTimes() {
        assertEquals(base, effectiveInterval(base, 0))
        assertEquals(base, effectiveInterval(base, 1))
        assertEquals(Duration.ofMinutes(30), effectiveInterval(base, 2))
        assertEquals(Duration.ofMinutes(60), effectiveInterval(base, 3))
        assertEquals(Duration.ofMinutes(60), effectiveInterval(base, 9))
    }

    @Test
    fun onOnlineFailure_incrementsAndSchedulesWindow() {
        val first = onOnlineFailure(now, ScheduleState(baseInterval = base))
        assertEquals(1, first.failStreak)
        assertEquals(now.plus(Duration.ofMinutes(15)), first.nextEligibleAt)
        assertNull("失败不写 lastSuccessAt", first.lastSuccessAt)

        val second = onOnlineFailure(now, first)
        assertEquals(2, second.failStreak)
        assertEquals(now.plus(Duration.ofMinutes(30)), second.nextEligibleAt)

        val third = onOnlineFailure(now, second)
        assertEquals(3, third.failStreak)
        assertEquals(now.plus(Duration.ofMinutes(60)), third.nextEligibleAt)
    }

    @Test
    fun onSuccess_clearsBackoffAndReimportFlag() {
        val failed = ScheduleState(
            failStreak = 3,
            nextEligibleAt = now.plus(Duration.ofMinutes(30)),
            needsReimport = true,
            reimportPrompted = true,
            baseInterval = base,
        )
        val ok = onSuccess(now, failed)
        assertEquals(now, ok.lastSuccessAt)
        assertEquals(0, ok.failStreak)
        assertNull(ok.nextEligibleAt)
        assertEquals(false, ok.needsReimport)
        assertEquals(false, ok.reimportPrompted)
    }

    /** X201 退出退避：failStreak 保持、nextEligibleAt 变 null、lastAttemptAt 不回滚（S6 / N4 口径）。 */
    @Test
    fun x201_exitsBackoffWithoutCounting() {
        val attempted = ScheduleState(
            lastAttemptAt = now,
            lastSuccessAt = now.minus(Duration.ofHours(1)),
            failStreak = 1,
            nextEligibleAt = now.plus(Duration.ofMinutes(15)),
            baseInterval = base,
        )
        // 调用方按 §7.4 的口径写：needsReimport=true、nextEligibleAt=null、failStreak 不变、lastAttemptAt 保持
        val afterX201 = attempted.copy(needsReimport = true, reimportPrompted = true, nextEligibleAt = null)
        assertEquals(1, afterX201.failStreak)
        assertNull(afterX201.nextEligibleAt)
        assertEquals(now, afterX201.lastAttemptAt)
        // 重导入后清零
        val reimported = afterX201.copy(needsReimport = false, reimportPrompted = false, failStreak = 0, nextEligibleAt = null)
        assertEquals(0, reimported.failStreak)
    }
}
