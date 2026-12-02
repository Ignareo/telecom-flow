package com.keke.telecomflow.worker

import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.core.isQuietHours
import com.keke.telecomflow.data.model.ScheduleState
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

enum class Trigger { SCHEDULED, MANUAL, RESUME_UNLOCK, CONNECTIVITY, BOOT }

enum class Reason { NEEDS_REIMPORT, OFFLINE, DEBOUNCED, QUIET_HOURS, BACKOFF, TOO_SOON }

sealed interface Verdict {
    data object Run : Verdict
    data class Skip(val reason: Reason) : Verdict
}

/**
 * `request` 的结果契约（冻结，UI 依赖）：UI 必须能区分「已入队」与「被跳过、为什么跳过」。
 * 与 [RunReport] 的区别：这里只反映入口初判，权威判定仍在 `runOnce`。
 */
sealed interface RequestOutcome {
    data object Accepted : RequestOutcome
    data class Skipped(val reason: Reason) : RequestOutcome
}

/** 时钟回拨/早触发守卫：now 早于任一已记录时刻，时间类判据全部不可信。 */
fun clockRewound(now: Instant, state: ScheduleState): Boolean {
    val attemptRewound = state.lastAttemptAt?.let { now.isBefore(it) } == true
    val successRewound = state.lastSuccessAt?.let { now.isBefore(it) } == true
    return attemptRewound || successRewound
}

/**
 * 唯一判定点：alarm / Worker / receiver / 手动全部调这一个函数（PLAN §7.2）。
 * 顺序固定：token → 离线 → 防抖 → MANUAL 放行 → 静默期 → 退避 → 最小间隔。
 */
fun shouldRun(
    now: Instant,
    state: ScheduleState,
    trigger: Trigger,
    online: Boolean,
    hasToken: Boolean,
    zone: ZoneId = CN_ZONE,
): Verdict {
    if (state.needsReimport || !hasToken) return Verdict.Skip(Reason.NEEDS_REIMPORT)
    if (!online) return Verdict.Skip(Reason.OFFLINE)

    val rewound = clockRewound(now, state)

    // 30 秒防抖：所有触发源一致
    if (!rewound) {
        state.lastAttemptAt?.let { lastAttempt ->
            if (Duration.between(lastAttempt, now) < Consts.DEBOUNCE) return Verdict.Skip(Reason.DEBOUNCED)
        }
    }

    // MANUAL 只跳过静默期 / 退避 / 最小间隔
    if (trigger == Trigger.MANUAL) return Verdict.Run

    if (isQuietHours(now, state.quietHoursEnabled, zone)) return Verdict.Skip(Reason.QUIET_HOURS)

    if (!rewound) {
        // 失败退避：只由在线失败写入
        state.nextEligibleAt?.let { eligibleAt ->
            if (now.isBefore(eligibleAt)) return Verdict.Skip(Reason.BACKOFF)
        }
        // 正常最小间隔：lastSuccessAt + baseInterval，容忍 5 秒提前投递
        state.lastSuccessAt?.let { lastSuccess ->
            val threshold = lastSuccess.plus(state.baseInterval).minus(Consts.SCHEDULED_SKEW)
            if (now.isBefore(threshold)) return Verdict.Skip(Reason.TOO_SOON)
        }
    }

    return Verdict.Run
}
