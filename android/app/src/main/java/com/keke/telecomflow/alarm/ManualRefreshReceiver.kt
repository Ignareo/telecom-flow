package com.keke.telecomflow.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.worker.Trigger
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 通知「刷新」action 与小组件刷新键的入口（MANUAL）：不启动 App，只入队一次刷新。
 * MANUAL 的闸门例外（过静默期/最小间隔/退避，仍受 30 秒防抖）由 Coordinator 判定。
 * 手动刷新不重排既有 alarm（PLAN §7.2 第 5 条：不许把定时器越推越远）。
 */
class ManualRefreshReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        runInGraph(context) { graph ->
            withTimeoutOrNull(Consts.RECEIVER_BUDGET_MS) {
                graph.refreshCoordinator.request(Trigger.MANUAL)
            }
        }
    }

    companion object {
        const val ACTION_MANUAL_REFRESH = "com.keke.telecomflow.action.MANUAL_REFRESH"
    }
}
