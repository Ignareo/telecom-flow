package com.keke.telecomflow.worker

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.keke.telecomflow.core.Consts
import java.time.Duration

/** WorkManager 周期任务硬下限（官方 15 分钟）；间隔低于它一律按它排，不做 0 兜底。 */
val MIN_PERIODIC_INTERVAL: Duration = Duration.ofMinutes(15)

/**
 * 一次性刷新入队口（唯一策略定义）：`MANUAL` 用 `APPEND_OR_REPLACE` 排队，
 * 其余来源用 `KEEP` 与在途任务合并（PLAN §7.2 表）。
 */
fun oncePolicy(trigger: Trigger): ExistingWorkPolicy =
    if (trigger == Trigger.MANUAL) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP

/** 周期恢复入口的间隔归一：只抬高到硬下限，不改用户选定值。 */
fun periodicInterval(interval: Duration): Duration =
    if (interval < MIN_PERIODIC_INTERVAL) MIN_PERIODIC_INTERVAL else interval

/**
 * unique work 名与策略的唯一出队实现。两份 unique 名来自 `Consts`：
 * `refresh-once`（全部一次性刷新共用一条链）与 `refresh-periodic`（自恢复）。
 */
class WorkEnqueuer(private val context: Context) : RefreshEnqueuer {

    private val workManager: WorkManager get() = WorkManager.getInstance(context)

    override fun enqueueOnce(trigger: Trigger) {
        val request = OneTimeWorkRequestBuilder<RefreshWorker>()
            .setInputData(workDataOf(RefreshWorker.KEY_TRIGGER to trigger.name))
            .build()
        workManager.enqueueUniqueWork(Consts.UNIQUE_WORK_ONCE, oncePolicy(trigger), request)
    }

    /** 周期恢复：`UPDATE` 重排既有链，不重建（改间隔时也不丢任务）。 */
    override fun ensurePeriodic(interval: Duration) {
        val request = PeriodicWorkRequestBuilder<RefreshWorker>(periodicInterval(interval))
            .setInputData(workDataOf(RefreshWorker.KEY_TRIGGER to Trigger.SCHEDULED.name))
            .build()
        workManager.enqueueUniquePeriodicWork(
            Consts.UNIQUE_WORK_PERIODIC,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }
}
