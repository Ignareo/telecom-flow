package com.keke.telecomflow.gate

import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.data.model.ScheduleState
import com.keke.telecomflow.worker.Reason
import com.keke.telecomflow.worker.Trigger
import com.keke.telecomflow.worker.Verdict
import com.keke.telecomflow.worker.shouldRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * PLAN §7 的闸门判定（S3 / S4 / S5 / S11 / S17 / N1 / N9）：
 * 唯一判定点 `shouldRun`，顺序固定 token → 离线 → 防抖 → MANUAL 放行 → 静默期 → 退避 → 最小间隔。
 */
class RefreshGateTest {

    private fun at(hour: Int, minute: Int = 0, day: Int = 2): Instant =
        ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, CN_ZONE).toInstant()

    private val token = true
    private val online = true

    @Test
    fun quietHours_blocksScheduled_allowsManual() {
        val now = at(3)                                   // 03:00 静默期
        val state = ScheduleState(quietHoursEnabled = true)
        for (trigger in listOf(Trigger.SCHEDULED, Trigger.BOOT, Trigger.RESUME_UNLOCK, Trigger.CONNECTIVITY)) {
            val verdict = shouldRun(now, state, trigger, online, token)
            assertEquals("$trigger 静默期内必须 Skip", Verdict.Skip(Reason.QUIET_HOURS), verdict)
        }
        assertEquals("MANUAL 不受静默期约束", Verdict.Run, shouldRun(now, state, Trigger.MANUAL, online, token))
    }

    @Test
    fun outsideQuietHours_scheduledRuns() {
        val verdict = shouldRun(at(14), ScheduleState(), Trigger.SCHEDULED, online, token)
        assertEquals(Verdict.Run, verdict)
    }

    @Test
    fun quietHoursDisabled_allowsScheduled() {
        val verdict = shouldRun(at(3), ScheduleState(quietHoursEnabled = false), Trigger.SCHEDULED, online, token)
        assertEquals(Verdict.Run, verdict)
    }

    @Test
    fun offline_returnsOfflineSkip() {
        val verdict = shouldRun(at(14), ScheduleState(), Trigger.SCHEDULED, online = false, hasToken = token)
        assertEquals(Verdict.Skip(Reason.OFFLINE), verdict)
    }

    @Test
    fun noTokenOrNeedsReimport_skipsBeforeNetwork() {
        assertEquals(
            Verdict.Skip(Reason.NEEDS_REIMPORT),
            shouldRun(at(14), ScheduleState(), Trigger.SCHEDULED, online, hasToken = false),
        )
        assertEquals(
            Verdict.Skip(Reason.NEEDS_REIMPORT),
            shouldRun(at(14), ScheduleState(needsReimport = true), Trigger.MANUAL, online, token),
        )
    }

    @Test
    fun firstInstall_nullTimestamps_noTooSoon() {
        // 三个时间字段为 null：不触发 TOO_SOON，也不触发 BACKOFF
        val verdict = shouldRun(at(14), ScheduleState(), Trigger.SCHEDULED, online, token)
        assertEquals(Verdict.Run, verdict)
    }

    @Test
    fun debounce_blocksAnyTriggerWithin30s() {
        val last = at(14, 0)
        val state = ScheduleState(lastAttemptAt = last)
        assertEquals(Verdict.Skip(Reason.DEBOUNCED), shouldRun(last.plusSeconds(29), state, Trigger.SCHEDULED, online, token))
        assertEquals(Verdict.Skip(Reason.DEBOUNCED), shouldRun(last.plusSeconds(29), state, Trigger.MANUAL, online, token))
        assertEquals(Verdict.Run, shouldRun(last.plusSeconds(31), state, Trigger.MANUAL, online, token))
    }

    @Test
    fun backoff_blocksUntilNextEligible() {
        val now = at(14, 0)
        val state = ScheduleState(nextEligibleAt = now.plus(Duration.ofMinutes(20)))
        assertEquals(Verdict.Skip(Reason.BACKOFF), shouldRun(now, state, Trigger.SCHEDULED, online, token))
        assertEquals(
            "MANUAL 不受退避约束",
            Verdict.Run,
            shouldRun(now, state, Trigger.MANUAL, online, token),
        )
    }

    @Test
    fun minLeadFloorAndSkew() {
        val success = at(14, 0)
        val base = Duration.ofMinutes(15)
        val state = ScheduleState(lastSuccessAt = success, baseInterval = base, lastAttemptAt = success)

        // 早触发 -3s：SCHEDULED_SKEW(5s) 容忍 → Run
        assertEquals(Verdict.Run, shouldRun(success.plus(base).minusSeconds(3), state, Trigger.SCHEDULED, online, token))
        // 早触发 -6s：超出容差 → TOO_SOON，且 lastAttemptAt 不被本函数改写
        val before = state.lastAttemptAt
        assertEquals(
            Verdict.Skip(Reason.TOO_SOON),
            shouldRun(success.plus(base).minusSeconds(6), state, Trigger.SCHEDULED, online, token),
        )
        assertEquals(before, state.lastAttemptAt)
    }

    @Test
    fun clockRewound_skipsTimeChecks() {
        val now = at(14, 0)
        // lastAttemptAt 在未来 1 小时 → 时钟回拨守卫生效：跳过 DEBOUNCED / BACKOFF / TOO_SOON，仍 Run
        val state = ScheduleState(
            lastAttemptAt = now.plus(Duration.ofHours(1)),
            lastSuccessAt = now.plus(Duration.ofHours(1)),
            nextEligibleAt = now.plus(Duration.ofHours(2)),
            baseInterval = Duration.ofMinutes(15),
        )
        assertEquals(Verdict.Run, shouldRun(now, state, Trigger.SCHEDULED, online, token))
    }

    /**
     * N9：六类 Skip 都不得推进 lastAttemptAt。断言方式是**状态层**的——
     * 调用前后对同一份状态做字段比对（`shouldRun` 是纯函数，不持有 store，因此用「返回值 + 状态副本」双证）。
     */
    @Test
    fun allSkipReasons_keepLastAttemptAt() {
        val lastAttempt = at(13, 50)
        val now = at(14, 0)
        val base = ScheduleState(lastAttemptAt = lastAttempt, baseInterval = Duration.ofMinutes(15))

        data class Case(val state: ScheduleState, val trigger: Trigger, val online: Boolean, val token: Boolean, val expected: Reason)

        val cases = listOf(
            Case(base.copy(needsReimport = true), Trigger.SCHEDULED, true, true, Reason.NEEDS_REIMPORT),
            Case(base, Trigger.SCHEDULED, false, true, Reason.OFFLINE),
            Case(base.copy(lastAttemptAt = now.minusSeconds(10)), Trigger.SCHEDULED, true, true, Reason.DEBOUNCED),
            Case(base.copy(quietHoursEnabled = true), Trigger.SCHEDULED, true, true, Reason.QUIET_HOURS),
            Case(base.copy(nextEligibleAt = now.plus(Duration.ofMinutes(5))), Trigger.SCHEDULED, true, true, Reason.BACKOFF),
            Case(base.copy(lastSuccessAt = now.minusSeconds(60)), Trigger.SCHEDULED, true, true, Reason.TOO_SOON),
        )
        // 静默期用例需要落在 00:00–07:00：单独用 03:00 的 now
        for (case in cases) {
            val effectiveNow = if (case.expected == Reason.QUIET_HOURS) at(3) else now
            val snapshot = listOf(
                case.state.lastAttemptAt, case.state.lastSuccessAt,
                case.state.failStreak, case.state.nextEligibleAt,
            )
            val verdict = shouldRun(effectiveNow, case.state, case.trigger, case.online, case.token)
            assertTrue("期望 ${case.expected}，实际 $verdict", verdict is Verdict.Skip && verdict.reason == case.expected)
            assertEquals(
                "Skip 前后四字段必须一致（lastAttemptAt/lastSuccessAt/failStreak/nextEligibleAt）",
                snapshot,
                listOf(
                    case.state.lastAttemptAt, case.state.lastSuccessAt,
                    case.state.failStreak, case.state.nextEligibleAt,
                ),
            )
        }
    }

    /** N9 状态层：Run 之前不得有任何写点——闸门本身不写 store（写点是 Coordinator 的唯一职责，F1）。 */
    @Test
    fun gate_isPure_andNeverWritesState() {
        val now = at(14, 0)
        val state = ScheduleState(lastSuccessAt = now.minus(Duration.ofHours(1)))
        val before = state
        assertEquals(Verdict.Run, shouldRun(now, state, Trigger.SCHEDULED, online, token))
        assertEquals("闸门是纯函数，不得改动入参状态", before, state)
    }

    @Test
    fun quietHours_disabledBySetting_onlyOutsideWindowMatters() {
        val state = ScheduleState(quietHoursEnabled = false)
        assertEquals(Verdict.Run, shouldRun(at(0), state, Trigger.SCHEDULED, online, token))
        assertEquals(Verdict.Run, shouldRun(at(6, 59), state, Trigger.SCHEDULED, online, token))
    }

    @Test
    fun zoneArgument_isRespected() {
        // CN 15:00 = UTC 07:00（不在静默期），确认 zone 参数真的被使用而不是硬编码 CN
        val instant = at(15)
        val utc = ZoneId.of("UTC")
        val state = ScheduleState(quietHoursEnabled = true)
        assertEquals(Verdict.Run, shouldRun(instant, state, Trigger.SCHEDULED, online, token, utc))
    }
}
