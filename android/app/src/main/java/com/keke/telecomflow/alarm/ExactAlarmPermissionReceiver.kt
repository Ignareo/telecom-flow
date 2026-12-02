package com.keke.telecomflow.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.keke.telecomflow.TelecomFlowApp
import com.keke.telecomflow.core.Consts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 精确闹钟授权变化（授予或撤销）→ 立即按新通道重排下一次 alarm（PLAN §7.7）。
 *
 * 没有该权限时 `AlarmScheduler` 自动回落 `setAndAllowWhileIdle`，所以这里失败也不能让链断。
 */
class ExactAlarmPermissionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext as TelecomFlowApp
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val exact = runCatching { app.graph.alarmScheduler.canScheduleExactNow() }.getOrDefault(false)
                app.graph.scheduleStore.update { it.copy(exactAlarmEnabled = exact) }
                withTimeoutOrNull(Consts.RESCHEDULE_BUDGET_MS) { app.graph.alarmScheduler.scheduleQuietly() }
            } catch (e: Exception) {
                Log.w(TAG, "精确闹钟状态变化后重排失败", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_EXACT_ALARM_CHANGED =
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
        private const val TAG = "ExactAlarmPermissionReceiver"
    }
}
