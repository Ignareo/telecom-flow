package com.keke.telecomflow.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.keke.telecomflow.TelecomFlowApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.keke.telecomflow.core.Consts

/**
 * 主通道：alarm 到点 → 过闸门 + 入队 + **无条件重排**（PLAN §7.2）。
 *
 * 用 `goAsync()` + `Dispatchers.IO`，任何网络/DB 逻辑都不在主线程；
 * `finally` 里重排保证 alarm 链不断（即使本次刷新抛异常）。
 * M2 的 `RefreshCoordinator` 块完成后，`requestRefresh()` 换成
 * `coordinator.request(Trigger.SCHEDULED)`；本文件保持「只入队、不直接出网」。
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext as TelecomFlowApp
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(Consts.RECEIVER_BUDGET_MS) {
                    app.graph.refreshOnce()
                }
            } catch (e: Exception) {
                Log.w(TAG, "alarm 刷新失败", e)
            } finally {
                withTimeoutOrNull(Consts.RESCHEDULE_BUDGET_MS) {
                    app.graph.alarmScheduler.scheduleQuietly()
                }
                pending.finish()
            }
        }
    }

    private companion object {
        const val TAG = "AlarmReceiver"
    }
}
