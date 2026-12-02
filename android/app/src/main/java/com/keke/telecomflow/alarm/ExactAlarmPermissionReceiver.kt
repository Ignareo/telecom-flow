package com.keke.telecomflow.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.keke.telecomflow.core.Consts
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 精确闹钟授权变化（授予或撤销）→ 同步开关并立即重排（PLAN §7.7）。
 * 未授权时 `AlarmScheduler` 自动回落 `setAndAllowWhileIdle`。
 */
class ExactAlarmPermissionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        runInGraph(context) { graph ->
            val exact = runCatching { graph.alarmScheduler.canScheduleExactNow() }.getOrDefault(false)
            withTimeoutOrNull(Consts.RESCHEDULE_BUDGET_MS) {
                graph.scheduleStore.update { it.copy(exactAlarmEnabled = exact) }
            }
            graph.rescheduleAlarmWithBudget()
        }
    }

    companion object {
        const val ACTION_EXACT_ALARM_CHANGED =
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
    }
}
