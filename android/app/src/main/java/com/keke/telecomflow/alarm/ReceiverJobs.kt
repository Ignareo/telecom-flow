package com.keke.telecomflow.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.util.Log
import com.keke.telecomflow.AppGraph
import com.keke.telecomflow.TelecomFlowApp
import com.keke.telecomflow.core.Consts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "ReceiverJobs"

/**
 * receiver 的统一执行骨架（F2/F3）：
 * - 命中 `AppGraph.scope`，不再每次 onReceive 新建 CoroutineScope；
 * - `applicationContext as? TelecomFlowApp` 失败时立刻 `pending.finish()` 返回；
 * - 业务异常只记日志，`CancellationException` 继续上抛（不吞取消）；
 * - `pending.finish()` 在 finally 里**无条件**执行。
 */
internal fun BroadcastReceiver.runInGraph(
    context: Context,
    block: suspend (AppGraph) -> Unit,
) {
    val pending = goAsync()
    val app = context.applicationContext as? TelecomFlowApp
    if (app == null) {
        Log.e(TAG, "applicationContext 不是 TelecomFlowApp，放弃本次 ${this::class.simpleName}")
        pending.finish()
        return
    }
    app.graph.scope.launch {
        try {
            block(app.graph)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "${this@runInGraph::class.simpleName} 任务失败", e)
        } finally {
            pending.finish()
        }
    }
}

/**
 * 重排 alarm（F2）：预算超时**不静默**——先 Log.e，再用无预算路径兜底 set 一次，
 * 保证 alarm 链不会因为一次超时被掐断。
 */
internal suspend fun AppGraph.rescheduleAlarmWithBudget() {
    val withinBudget = withTimeoutOrNull(Consts.RESCHEDULE_BUDGET_MS) { alarmScheduler.scheduleQuietly() }
    if (withinBudget == null) {
        Log.e(TAG, "alarm 重排超出 ${Consts.RESCHEDULE_BUDGET_MS}ms 预算，走无预算兜底")
        alarmScheduler.scheduleQuietly()
    }
}
