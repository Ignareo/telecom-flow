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
 * 通知「刷新」action 与小组件刷新键的入口（PLAN §7.2 MANUAL 触发）：不启动 App，直接刷新一次。
 *
 * MANUAL 在闸门里只受「token / 离线 / 30 秒防抖」约束，不受静默期与最小间隔限制；
 * 该判定在 Coordinator 块统一走 `shouldRun(Trigger.MANUAL)`，本 receiver 只负责入队与超时兜底。
 */
class ManualRefreshReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext as TelecomFlowApp
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(Consts.RECEIVER_BUDGET_MS) { app.graph.refreshOnce() }
            } catch (e: Exception) {
                Log.w(TAG, "MANUAL 刷新失败", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_MANUAL_REFRESH = "com.keke.telecomflow.action.MANUAL_REFRESH"
        private const val TAG = "ManualRefreshReceiver"
    }
}
