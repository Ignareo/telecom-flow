package com.keke.telecomflow.worker

import java.time.Duration

/**
 * 出队口（Coordinator 与 WorkEnqueuer 之间唯一的缝）：
 * 单测用 fake 断言「Skip 不入队 / Run 入队一次」，实现类见 [WorkEnqueuer]。
 */
interface RefreshEnqueuer {

    fun enqueueOnce(trigger: Trigger)

    fun ensurePeriodic(interval: Duration)
}
