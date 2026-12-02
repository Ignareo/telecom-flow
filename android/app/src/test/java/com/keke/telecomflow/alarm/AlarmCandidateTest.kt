package com.keke.telecomflow.alarm

import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.ScheduleState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime

/**
 * N11 的排程侧（PLAN §7.2）：候选时刻取「lastSuccessAt + baseInterval」与「nextEligibleAt」中更晚者，
 * 静默期挪到 07:00，末尾保证 `candidate >= now + MIN_ALARM_LEAD`（§9.1 的 `minLeadFloorAndSkew`）。
 */
class AlarmCandidateTest {

    private fun at(hour: Int, minute: Int = 0): Instant =
        ZonedDateTime.of(2026, 12, 2, hour, minute, 0, 0, CN_ZONE).toInstant()

    private val base = Duration.ofMinutes(15)

    @Test
    fun candidate_isLastSuccessPlusInterval() {
        val now = at(14, 0)
        val state = ScheduleState(lastSuccessAt = at(13, 50), baseInterval = base)
        assertEquals(at(14, 5), nextAlarmCandidate(now, state))
    }

    @Test
    fun candidate_takesLaterOfBackoffAndSuccess() {
        val now = at(14, 0)
        val state = ScheduleState(
            lastSuccessAt = at(13, 50),
            baseInterval = base,
            nextEligibleAt = at(14, 20),
        )
        assertEquals("退避窗口更晚 → 取退避", at(14, 20), nextAlarmCandidate(now, state))
    }

    @Test
    fun candidate_withoutTimestamps_isNowPlusBase() {
        val now = at(14, 0)
        assertEquals(at(14, 15), nextAlarmCandidate(now, ScheduleState(baseInterval = base)))
    }

    @Test
    fun minLeadFloor_neverInThePast() {
        val now = at(14, 0)
        // 退避窗口只差 10 秒（亚秒级重排会被系统限流）→ 必须被抬到 now + MIN_ALARM_LEAD(30s)
        val state = ScheduleState(nextEligibleAt = now.plusSeconds(10), baseInterval = base)
        assertEquals(now.plus(Consts.MIN_ALARM_LEAD), nextAlarmCandidate(now, state))
    }

    @Test
    fun quietHours_pushesCandidateToNextSeven() {
        val now = at(3, 0)
        val state = ScheduleState(lastSuccessAt = at(2, 50), baseInterval = base)
        val candidate = nextAlarmCandidate(now, state)
        val local = ZonedDateTime.ofInstant(candidate, CN_ZONE)
        assertEquals(7, local.hour)
        assertEquals(0, local.minute)
    }

    @Test
    fun quietHoursDisabled_keepsCandidateInWindow() {
        val now = at(3, 0)
        val state = ScheduleState(lastSuccessAt = at(2, 50), baseInterval = base, quietHoursEnabled = false)
        assertEquals(at(3, 5), nextAlarmCandidate(now, state))
    }

    @Test
    fun quietHours_respectsLaterBackoff() {
        val now = at(3, 0)
        val state = ScheduleState(
            lastSuccessAt = at(2, 50),
            baseInterval = base,
            nextEligibleAt = at(9, 0),      // 退避到 09:00，晚于 07:00 静默结束
        )
        assertEquals(at(9, 0), nextAlarmCandidate(now, state))
    }

    @Test
    fun candidate_isAlwaysAtLeastMinLead() {
        val now = at(23, 59)
        val state = ScheduleState(lastSuccessAt = now, baseInterval = base, quietHoursEnabled = false)
        assertTrue(nextAlarmCandidate(now, state).isAfter(now))
        assertTrue(!nextAlarmCandidate(now, state).isBefore(now.plus(Consts.MIN_ALARM_LEAD)))
    }
}
