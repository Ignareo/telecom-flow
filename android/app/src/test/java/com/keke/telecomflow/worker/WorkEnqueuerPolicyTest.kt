package com.keke.telecomflow.worker

import androidx.work.ExistingWorkPolicy
import com.keke.telecomflow.core.Consts
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Duration

/**
 * §5.6 的唯一 work 名与策略：名称只许来自 `Consts`，策略只许来自 [oncePolicy]。
 *
 * 未覆盖项（需 Android 运行时，归 instrumentation）：
 * `enqueueUniqueWork` / `enqueueUniquePeriodicWork` 的实际入队结果与 `ExistingPeriodicWorkPolicy.UPDATE` 生效。
 */
class WorkEnqueuerPolicyTest {

    @Test
    fun uniqueNames_areTheContractNames() {
        assertEquals("refresh-once", Consts.UNIQUE_WORK_ONCE)
        assertEquals("refresh-periodic", Consts.UNIQUE_WORK_PERIODIC)
        assertEquals("trigger", RefreshWorker.KEY_TRIGGER)
    }

    @Test
    fun oncePolicy_manualAppendsOthersKeep() {
        // 全枚举逐格断言：新增 Trigger 必须在这里补一格
        Trigger.entries.forEach { trigger ->
            val expected = if (trigger == Trigger.MANUAL) {
                ExistingWorkPolicy.APPEND_OR_REPLACE
            } else {
                ExistingWorkPolicy.KEEP
            }
            assertEquals("trigger=$trigger", expected, oncePolicy(trigger))
        }
        assertEquals(5, Trigger.entries.size)
    }

    @Test
    fun triggerRoundTripsThroughInputData() {
        Trigger.entries.forEach { trigger ->
            assertEquals(trigger, triggerFromInput(trigger.name))
        }
        assertEquals(Trigger.SCHEDULED, triggerFromInput(null))
        assertEquals(Trigger.SCHEDULED, triggerFromInput("NOT_A_TRIGGER"))
    }

    @Test
    fun periodicInterval_respectsWorkManagerFloor() {
        assertEquals(Duration.ofMinutes(15), periodicInterval(Duration.ofMinutes(15)))
        assertEquals(Duration.ofMinutes(30), periodicInterval(Duration.ofMinutes(30)))
        assertEquals(Duration.ofMinutes(60), periodicInterval(Duration.ofMinutes(60)))
        // 低于硬下限只抬高，不改写成 0
        assertEquals(Duration.ofMinutes(15), periodicInterval(Duration.ofMinutes(1)))
        assertEquals(Duration.ofMinutes(15), periodicInterval(Duration.ZERO))
    }
}
