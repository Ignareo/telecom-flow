package com.keke.telecomflow.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.worker.Trigger
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 主通道：alarm 到点 → 过闸门 + 入队 + **无条件重排**（PLAN §7.2）。
 *
 * 只入队、不直接出网；闸门与落盘顺序由 `RefreshCoordinator` 统一负责（F1）。
 * 重排在 `finally` 里执行，且超出预算走无预算兜底（F2）。
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        runInGraph(context) { graph ->
            try {
                withTimeoutOrNull(Consts.RECEIVER_BUDGET_MS) {
                    graph.refreshCoordinator.request(Trigger.SCHEDULED)
                }
            } finally {
                graph.rescheduleAlarmWithBudget()
            }
        }
    }
}
