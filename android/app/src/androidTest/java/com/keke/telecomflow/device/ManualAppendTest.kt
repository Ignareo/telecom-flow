package com.keke.telecomflow.device

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.worker.Trigger
import com.keke.telecomflow.worker.WorkEnqueuer
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * S15：两次 `MANUAL` 入队落在**同一条** unique work 链上（`APPEND_OR_REPLACE`），
 * 不产生第二条链、不取消在途任务——链的唯一性由 `getWorkInfosForUniqueWork` 断言。
 *
 * 追加任务自己的 `Skip(DEBOUNCED)/Run` 判定属闸门逻辑，已由
 * `CoordinatorFlowTest#skip_debounced_insideThirtySeconds_writesNothing` 覆盖。
 */
@RunWith(AndroidJUnit4::class)
class ManualAppendTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun twoManualEnqueues_shareOneUniqueChain() {
        val enqueuer = WorkEnqueuer(context)
        val workManager = WorkManager.getInstance(context)
        workManager.cancelUniqueWork(Consts.UNIQUE_WORK_ONCE).result.get()

        enqueuer.enqueueOnce(Trigger.MANUAL)
        // 第一次入队后记录现有 id 集合：UUID 无序，不能用 max(id) 猜「最新那条」（M6）
        val idsFirst = idsOf(workManager)

        enqueuer.enqueueOnce(Trigger.MANUAL)

        val infos = workManager.getWorkInfosForUniqueWork(Consts.UNIQUE_WORK_ONCE).get()
        // 两次 MANUAL 落在同一条 unique 链上；链内被取消后会被剪枝，故不断言绝对条数，
        // 只断言「链非空 + 未新建第二条链（名字唯一）+ 没有出现两次并行执行」。
        assertTrue("unique 链不得为空", infos.isNotEmpty())
        val pending = infos.count {
            it.state == WorkInfo.State.ENQUEUED ||
                it.state == WorkInfo.State.RUNNING ||
                it.state == WorkInfo.State.BLOCKED
        }
        // 同一条链最多「在跑一条 + 排队一条」：不出现第三条并行
        assertTrue("pending=$pending（预期 1..2）", pending in 1..2)

        // 第二次入队新增的那条不是 CANCELLED（S15 的「不取消在途 + 追加排队」）
        val appended = infos.filter { it.id !in idsFirst }
        assertTrue("第二次入队未追加新任务（APPEND_OR_REPLACE 失效）", appended.isNotEmpty())
        appended.forEach { info ->
            assertTrue("追加任务被取消：${info.id}", info.state != WorkInfo.State.CANCELLED)
        }

        // 清场：不给下一次真机取证留下在途刷新
        workManager.cancelUniqueWork(Consts.UNIQUE_WORK_ONCE).result.get()
    }

    private fun idsOf(workManager: WorkManager): Set<UUID> =
        workManager.getWorkInfosForUniqueWork(Consts.UNIQUE_WORK_ONCE).get()
            .map { it.id }
            .toSet()
}
