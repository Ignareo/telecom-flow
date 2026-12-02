package com.keke.telecomflow.worker

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.keke.telecomflow.TelecomFlowApp
import kotlinx.coroutines.CancellationException

/** Worker inputData 的 trigger 解码唯一出处（未知/缺失按 `SCHEDULED`，不猜其它语义）。 */
fun triggerFromInput(name: String?): Trigger =
    Trigger.entries.firstOrNull { it.name == name } ?: Trigger.SCHEDULED

/**
 * 薄壳：只读 input trigger，全部逻辑交 [RefreshCoordinator]。
 *
 * 一律 `Result.success()`，不返回 `Result.retry()`——否则系统退避会与本项目 `nextEligibleAt`
 * 叠加成双退避（PLAN §7.2）。`finally` 里再排一次 alarm 是链不断的最后一道保险（N9），
 * 与 Coordinator 正常路径的 `rescheduleAlarm()` 用同一 PendingIntent 覆盖，不产生重复条目。
 */
class RefreshWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? TelecomFlowApp
        if (app == null) {
            Log.e(TAG, "applicationContext 不是 TelecomFlowApp，跳过本次刷新")
            return Result.success()
        }
        val trigger = triggerFromInput(inputData.getString(KEY_TRIGGER))
        try {
            app.graph.refreshCoordinator.runOnce(trigger)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "刷新异常，退避由 nextEligibleAt 接管", e)
        } finally {
            app.graph.alarmScheduler.scheduleQuietly()
        }
        return Result.success()
    }

    companion object {
        const val KEY_TRIGGER = "trigger"
        private const val TAG = "RefreshWorker"
    }
}
