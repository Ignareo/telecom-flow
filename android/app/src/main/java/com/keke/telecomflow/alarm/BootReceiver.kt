package com.keke.telecomflow.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.worker.Trigger
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 开机 / 应用被替换后重建调度链（PLAN §7.2）：
 * `load()` 幂等恢复 → 重建 alarm → 入队一次 BOOT 刷新，收尾无条件重排（F2）。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        runInGraph(context) { graph ->
            try {
                withTimeoutOrNull(Consts.RECEIVER_BUDGET_MS) {
                    graph.scheduleStore.load()
                    graph.refreshCoordinator.request(Trigger.BOOT)
                }
            } finally {
                graph.rescheduleAlarmWithBudget()
            }
        }
    }

    companion object {
        private val ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
        )
    }
}
