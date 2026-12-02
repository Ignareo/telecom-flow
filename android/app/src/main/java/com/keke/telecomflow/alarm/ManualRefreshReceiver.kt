package com.keke.telecomflow.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.keke.telecomflow.core.Consts
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 通知「刷新」action 与小组件刷新键的入口（MANUAL）：不启动 App，只入队一次刷新。
 * MANUAL 的闸门例外（不过静默期/最小间隔，但受 30 秒防抖）由 Coordinator 判定。
 */
class ManualRefreshReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        runInGraph(context) { graph ->
            withTimeoutOrNull(Consts.RECEIVER_BUDGET_MS) { graph.refreshOnce() }
        }
    }

    companion object {
        const val ACTION_MANUAL_REFRESH = "com.keke.telecomflow.action.MANUAL_REFRESH"
    }
}
