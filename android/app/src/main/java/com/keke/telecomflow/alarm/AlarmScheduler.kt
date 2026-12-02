package com.keke.telecomflow.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.keke.telecomflow.core.AppClock
import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.core.isQuietHours
import com.keke.telecomflow.core.nextQuietEnd
import com.keke.telecomflow.data.ScheduleStateRepository
import com.keke.telecomflow.data.model.ScheduleState
import java.time.Instant
import java.time.ZoneId

/**
 * 候选时刻唯一口径（PLAN §7.2）：两个门槛（lastSuccessAt + baseInterval 与 nextEligibleAt）
 * 都存在时取更晚者，都不存在时兜底 now + baseInterval；静默期挪到下一 07:00 且不早于未来退避，
 * 末尾保证不早于 now + MIN_ALARM_LEAD。
 */
fun nextAlarmCandidate(now: Instant, state: ScheduleState, zone: ZoneId = CN_ZONE): Instant {
    val bySuccess = state.lastSuccessAt?.plus(state.baseInterval)
    val byBackoff = state.nextEligibleAt
    // 两个门槛都存在时取更晚者：effectiveInterval >= baseInterval，正常情况下 byBackoff 不会早于 bySuccess
    val earliest = listOfNotNull(bySuccess, byBackoff).filter { it.isAfter(now) }.maxOrNull()
        ?: now.plus(state.baseInterval)
    val quietAdjusted = if (isQuietHours(earliest, state.quietHoursEnabled, zone)) {
        nextQuietEnd(earliest, zone)
    } else {
        earliest
    }
    val notBeforeBackoff = if (byBackoff != null && byBackoff.isAfter(quietAdjusted)) byBackoff else quietAdjusted
    // 早触发 / 时钟回拨会让候选落在 now 附近；setAndAllowWhileIdle 对亚秒级重排会限流延后数分钟
    return maxOf(notBeforeBackoff, now.plus(Consts.MIN_ALARM_LEAD))
}

class AlarmScheduler(
    private val context: Context,
    private val store: ScheduleStateRepository,
    private val clock: AppClock,
) {

    /**
     * 所有 alarm 只从这里安排；用同一个 PendingIntent set*，系统自动覆盖旧 alarm，不会重复。
     * 精确通道仅在用户显式开启且系统授权可用时使用；否则一律回落 setAndAllowWhileIdle。
     */
    suspend fun schedule(now: Instant = clock.now()) {
        val state = store.load()
        val candidate = nextAlarmCandidate(now, state)
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val pendingIntent = alarmPendingIntent(context)

        if (state.exactAlarmEnabled && canScheduleExact(alarmManager)) {
            try {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    candidate.toEpochMilli(),
                    pendingIntent,
                )
            } catch (e: SecurityException) {
                Log.w(TAG, "精确闹钟授权被撤销，回落主通道", e)
                setInexact(alarmManager, candidate, pendingIntent)
            }
        } else {
            setInexact(alarmManager, candidate, pendingIntent)
        }

        store.update { it.copy(nextAlarmAt = candidate) }
    }

    /** 当前是否持有精确闹钟授权（供 receiver 与设置页同步开关状态）。 */
    fun canScheduleExactNow(): Boolean =
        context.getSystemService(AlarmManager::class.java)?.let { canScheduleExact(it) } ?: false

    suspend fun scheduleQuietly(now: Instant = clock.now()) {
        try {
            schedule(now)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e                                  // F2：取消要上抛，不能被 runCatching 吞掉
        } catch (e: Exception) {
            Log.w(TAG, "重排 alarm 失败", e)
        }
    }

    private fun setInexact(alarmManager: AlarmManager, candidate: Instant, pendingIntent: PendingIntent) {
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, candidate.toEpochMilli(), pendingIntent)
    }

    private fun canScheduleExact(alarmManager: AlarmManager): Boolean =
        runCatching { alarmManager.canScheduleExactAlarms() }.getOrDefault(false)

    companion object {
        const val ACTION_REFRESH_ALARM = "com.keke.telecomflow.action.REFRESH_ALARM"
        private const val TAG = "AlarmScheduler"

        /** 固定 requestCode + IMMUTABLE + UPDATE_CURRENT：set* 覆盖旧 alarm，不会堆出重复条目。 */
        fun alarmPendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context,
            Consts.ALARM_REQUEST_CODE,
            Intent(context, AlarmReceiver::class.java).setAction(ACTION_REFRESH_ALARM),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
