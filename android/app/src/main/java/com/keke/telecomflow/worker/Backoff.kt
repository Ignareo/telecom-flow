package com.keke.telecomflow.worker

import com.keke.telecomflow.data.model.ScheduleState
import java.time.Duration
import java.time.Instant

/** 唯一退避口径：第 1 次 1×、第 2 次 2×、第 3 次及以后 4×（上限 4×）。 */
fun effectiveInterval(base: Duration, failStreak: Int): Duration = when {
    failStreak <= 1 -> base
    failStreak == 2 -> base.multipliedBy(2)
    else -> base.multipliedBy(4)
}

/** 在线失败：只加计数与退避窗口，不动 lastSuccessAt / lastAttemptAt。 */
fun onOnlineFailure(now: Instant, state: ScheduleState): ScheduleState {
    val streak = state.failStreak + 1
    val interval = effectiveInterval(state.baseInterval, streak)
    return state.copy(failStreak = streak, nextEligibleAt = now.plus(interval))
}

/** 成功：清零计数、清空退避、复位重导入提示去重位。 */
fun onSuccess(now: Instant, state: ScheduleState): ScheduleState =
    state.copy(
        lastSuccessAt = now,
        failStreak = 0,
        nextEligibleAt = null,
        needsReimport = false,
        reimportPrompted = false,
    )
