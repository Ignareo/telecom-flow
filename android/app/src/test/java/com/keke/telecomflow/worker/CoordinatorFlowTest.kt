package com.keke.telecomflow.worker

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.keke.telecomflow.core.AppClock
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.CredentialRepository
import com.keke.telecomflow.data.ScheduleStateRepository
import com.keke.telecomflow.data.ScheduleStateStore
import com.keke.telecomflow.data.model.AuthCredential
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.data.model.RequestConsts
import com.keke.telecomflow.data.model.ScheduleState
import com.keke.telecomflow.net.ApiOutcome
import com.keke.telecomflow.net.TelecomApi
import com.keke.telecomflow.notify.RefreshNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Duration
import java.time.Instant

/**
 * F1 收口的单测层：四类写序 + Skip 零写 + X201 语义。
 *
 * 用真实 `ScheduleStateStore`（临时目录上的 preferences_pb）+ fake api / notifier / enqueuer，
 * 断言因此落在**执行前后的真实状态**上，而不是被包装函数自己「报告成功」。
 */
class CoordinatorFlowTest {

    @get:Rule
    val folder = TemporaryFolder()

    private var scope: CoroutineScope? = null
    private lateinit var file: File

    /** 基准时刻 = 2026-03-01 14:05:06 CST（静默期外）。 */
    private val baseNow: Instant = Instant.parse("2026-03-01T06:05:06Z")

    @After
    fun tearDown() {
        scope?.let { active -> runBlocking { active.coroutineContext[Job]?.cancelAndJoin() } }
    }

    @Test
    fun run_recordsWriteOrder_attemptThenPost_thenSuccessThenSummary() = runBlocking {
        val h = harness()
        val report = h.coordinator.runOnce(Trigger.SCHEDULED)

        assertEquals(RunReport.Success, report)
        // 唯一写序：写 attempt → 出网 → 写 success → 写 UI 镜像 → 通知 → 重排 alarm
        assertEquals(
            listOf(
                "store.update", "api.query", "store.update", "flow.write",
                "notify.update", "widget.update", "alarm.schedule",
            ),
            h.events,
        )
        // ① Run 的第一次写入只有 lastAttemptAt（同一个 edit，一个事务）
        val attemptWrite = h.store.updates.first()
        assertEquals(baseNow, attemptWrite.lastAttemptAt)
        assertNull(attemptWrite.lastSuccessAt)
        assertEquals(0, attemptWrite.failStreak)

        // ② POST 发生时 lastAttemptAt 已落盘
        assertEquals(baseNow, h.stateAtPost.lastAttemptAt)

        // ③ 成功先写 lastSuccessAt，再写 FlowSummary.fetchedAt
        val successWrite = h.store.updates[1]
        assertEquals(baseNow, successWrite.lastSuccessAt)
        assertNull(successWrite.nextEligibleAt)
        assertEquals(0, successWrite.failStreak)
        assertEquals(baseNow, h.writtenSummary?.fetchedAt)
    }

    @Test
    fun run_writesSnapshotAfterSummary_andUpdatesWidgetsLast() = runBlocking {
        // 带 totalAmount 的响应才满足「快照必需字段齐全」（§3.6），否则 buildSnapshot 返回 null
        val h = harness(outcome = successOutcomeWithTotal())
        assertEquals(RunReport.Success, h.coordinator.runOnce(Trigger.SCHEDULED))

        val flowIndex = h.events.indexOf("flow.write")
        val snapshotIndex = h.events.indexOf("snapshot.write")
        val notifyIndex = h.events.indexOf("notify.update")
        val widgetIndex = h.events.indexOf("widget.update")
        // 写序：先 UI 镜像 → 再快照 → 再通知 → 最后组件（组件只读缓存）
        assertTrue(flowIndex in 0 until snapshotIndex)
        assertTrue(snapshotIndex < notifyIndex)
        assertTrue(notifyIndex < widgetIndex)
        assertEquals(1, h.widgetUpdates)
        val snapshot = h.recordedSnapshot!!
        assertEquals(baseNow, snapshot.at)
        assertEquals(2_097_152L, snapshot.commonBalanceKb)
        assertEquals(3_145_728L, snapshot.totalAmountUsedKb)
    }

    @Test
    fun skip_doesNotWriteSnapshotNorTouchWidgets() = runBlocking {
        val h = harness(online = false)
        h.coordinator.runOnce(Trigger.SCHEDULED)
        assertTrue(h.events.none { it == "snapshot.write" || it == "widget.update" })
        assertEquals(0, h.widgetUpdates)
    }

    @Test
    fun run_doesNotWriteFetchedAtBeforeScheduleState() = runBlocking {
        val h = harness()
        h.coordinator.runOnce(Trigger.SCHEDULED)
        val successWriteIndex = h.events.indexOfLast { it == "store.update" }
        val flowWriteIndex = h.events.indexOf("flow.write")
        assertTrue("lastSuccessAt 必须先于 fetchedAt", successWriteIndex < flowWriteIndex)
    }

    @Test
    fun skip_offline_writesNothing_andNeverPosts() = runBlocking {
        val initial = ScheduleState(
            lastAttemptAt = baseNow.minus(Duration.ofHours(3)),
            lastSuccessAt = baseNow.minus(Duration.ofHours(2)),
            failStreak = 2,
            nextEligibleAt = baseNow.plus(Duration.ofMinutes(30)),
        )
        val h = harness(initial = initial, online = false)

        assertEquals(RunReport.Skipped(Reason.OFFLINE), h.coordinator.runOnce(Trigger.SCHEDULED))

        // Skip 零写：没有任何 update，四字段与 POST 计数均不变（N3 / N9）
        assertEquals(0, h.store.updateCalls)
        assertTrue(h.store.updates.isEmpty())
        // F7：Skip 只允许「一次重排」这一个副作用事件（链不能断）
        assertEquals(listOf("alarm.schedule"), h.events)
        assertEquals(0, h.posts)
        val after = h.store.load()
        assertEquals(initial.lastAttemptAt, after.lastAttemptAt)
        assertEquals(initial.lastSuccessAt, after.lastSuccessAt)
        assertEquals(initial.failStreak, after.failStreak)
        assertEquals(initial.nextEligibleAt, after.nextEligibleAt)
    }

    @Test
    fun skip_debounced_insideThirtySeconds_writesNothing() = runBlocking {
        val initial = ScheduleState(
            lastAttemptAt = baseNow.minus(Duration.ofSeconds(10)),
            lastSuccessAt = baseNow.minus(Duration.ofHours(1)),
        )
        val h = harness(initial = initial)

        assertEquals(RunReport.Skipped(Reason.DEBOUNCED), h.coordinator.runOnce(Trigger.SCHEDULED))
        assertEquals(0, h.store.updateCalls)
        assertEquals(0, h.posts)
        assertEquals(initial.lastSuccessAt, h.store.load().lastSuccessAt)
        assertEquals("Skip 后仍必须恰好重排一次（F7 / N9）", 1, h.alarmSchedules())
    }

    @Test
    fun skip_quietHours_writesNothing_andNeverPosts() = runBlocking {
        // 00:30 CST：静默期内，定时类触发一律 Skip(QUIET_HOURS)（N1 / N9）
        val quietNow = Instant.parse("2026-02-28T16:30:00Z")
        val initial = ScheduleState(
            lastAttemptAt = baseNow.minus(Duration.ofHours(4)),
            lastSuccessAt = baseNow.minus(Duration.ofHours(3)),
            failStreak = 1,
            nextEligibleAt = null,
            quietHoursEnabled = true,
        )
        val h = harness(initial = initial, now = quietNow)

        assertEquals(RunReport.Skipped(Reason.QUIET_HOURS), h.coordinator.runOnce(Trigger.SCHEDULED))
        assertSkipWroteNothing(h, initial)
    }

    @Test
    fun skip_needsReimport_writesNothing_andNeverPosts() = runBlocking {
        // needsReimport 已在位（X201 之后）：Skip 既不推进 lastAttemptAt，也不重复落任何字段
        val initial = ScheduleState(
            lastAttemptAt = baseNow.minus(Duration.ofHours(5)),
            lastSuccessAt = baseNow.minus(Duration.ofHours(5)),
            failStreak = 2,
            needsReimport = true,
            reimportPrompted = true,
        )
        val h = harness(initial = initial)

        assertEquals(RunReport.Skipped(Reason.NEEDS_REIMPORT), h.coordinator.runOnce(Trigger.SCHEDULED))
        assertSkipWroteNothing(h, initial)
    }

    @Test
    fun skip_backoff_writesNothing_andNeverPosts() = runBlocking {
        val initial = ScheduleState(
            lastAttemptAt = baseNow.minus(Duration.ofHours(1)),
            lastSuccessAt = baseNow.minus(Duration.ofHours(1)),
            failStreak = 1,
            nextEligibleAt = baseNow.plus(Duration.ofMinutes(30)),
        )
        val h = harness(initial = initial)

        assertEquals(RunReport.Skipped(Reason.BACKOFF), h.coordinator.runOnce(Trigger.SCHEDULED))
        assertSkipWroteNothing(h, initial)
    }

    @Test
    fun skip_tooSoon_writesNothing_andNeverPosts() = runBlocking {
        val initial = ScheduleState(
            lastAttemptAt = baseNow.minus(Duration.ofMinutes(20)),
            lastSuccessAt = baseNow.minus(Duration.ofMinutes(2)),
            failStreak = 0,
        )
        val h = harness(initial = initial)

        assertEquals(RunReport.Skipped(Reason.TOO_SOON), h.coordinator.runOnce(Trigger.SCHEDULED))
        assertSkipWroteNothing(h, initial)
    }

    @Test
    fun x201_keepsFailStreak_exitsBackoff_promptsOnce_andDoesNotAdvanceAttempt() = runBlocking {
        val initial = ScheduleState(
            lastAttemptAt = baseNow.minus(Duration.ofHours(2)),
            lastSuccessAt = baseNow.minus(Duration.ofHours(2)),
            failStreak = 1,
            nextEligibleAt = baseNow.plus(Duration.ofHours(1)),
        )
        val h = harness(initial = initial, outcome = ApiOutcome.AuthX201)

        // 退避窗口内只有 MANUAL 过闸（PLAN §7.2 表）；X201 正是在这种「带着退避出网」时退出退避
        val report = h.coordinator.runOnce(Trigger.MANUAL)
        assertTrue(report is RunReport.Failed)

        val after = h.store.load()
        assertEquals(baseNow, after.lastAttemptAt)   // Gate 写入的这一次出网时刻，不回滚
        assertEquals(1, after.failStreak)            // 本次不 +1（不计数）
        assertNull(after.nextEligibleAt)             // 退出已有退避窗口
        assertTrue(after.needsReimport)
        assertTrue(after.reimportPrompted)
        assertEquals(1, h.notifier.reimportEntries)

        // 处理 X201 本身不再推进 lastAttemptAt：此后每次写入都保持 Gate 写入值
        assertTrue(h.store.updates.drop(1).all { it.lastAttemptAt == baseNow })

        val second = h.coordinator.runOnce(Trigger.SCHEDULED)
        assertEquals(RunReport.Skipped(Reason.NEEDS_REIMPORT), second)
        assertEquals(baseNow, h.store.load().lastAttemptAt)
        assertEquals(1, h.notifier.reimportEntries)  // 只提示一次
    }

    @Test
    fun request_manualInQuietHours_enqueues_butScheduledDoesNot() = runBlocking {
        // 00:30 CST：静默期内
        val quietNow = Instant.parse("2026-02-28T16:30:00Z")
        val h = harness(now = quietNow)

        assertEquals(RequestOutcome.Skipped(Reason.QUIET_HOURS), h.coordinator.request(Trigger.SCHEDULED))
        assertTrue(h.enqueuer.onceRequests.isEmpty())
        assertEquals(0, h.store.updateCalls)   // 静默期 Skip 零写（N1 / N9）

        assertEquals(RequestOutcome.Accepted, h.coordinator.request(Trigger.MANUAL))
        assertEquals(listOf(Trigger.MANUAL), h.enqueuer.onceRequests)
    }

    // ---- RequestOutcome 契约（冻结，UI 依赖）：每个 reason 都是一格 ----

    @Test
    fun request_accepted_returnsAccepted_andEnqueuesOnce() = runBlocking {
        val h = harness()
        assertEquals(RequestOutcome.Accepted, h.coordinator.request(Trigger.SCHEDULED))
        assertEquals(listOf(Trigger.SCHEDULED), h.enqueuer.onceRequests)
        assertEquals("request 只入队，不得直接出网", 0, h.posts)
        assertEquals("Accepted 也不得写调度状态（权威写点只在 runOnce）", 0, h.store.updateCalls)
    }

    @Test
    fun request_offline_returnsSkippedOffline_zeroWrite() = runBlocking {
        val h = harness(online = false)
        assertEquals(RequestOutcome.Skipped(Reason.OFFLINE), h.coordinator.request(Trigger.CONNECTIVITY))
        assertTrue(h.enqueuer.onceRequests.isEmpty())
        assertTrue(h.store.updates.isEmpty())
        assertEquals(0, h.posts)
    }

    @Test
    fun request_debounced_returnsSkippedDebounced_zeroWrite() = runBlocking {
        val initial = ScheduleState(lastAttemptAt = baseNow.minus(Duration.ofSeconds(10)))
        val h = harness(initial = initial)
        assertEquals(RequestOutcome.Skipped(Reason.DEBOUNCED), h.coordinator.request(Trigger.SCHEDULED))
        assertTrue(h.enqueuer.onceRequests.isEmpty())
        assertEquals(0, h.store.updateCalls)
        assertEquals(initial.lastAttemptAt, h.store.load().lastAttemptAt)
    }

    @Test
    fun request_needsReimport_returnsSkippedNeedsReimport_andPersistsFlag() = runBlocking {
        val h = harness(hasCredential = false)
        assertEquals(RequestOutcome.Skipped(Reason.NEEDS_REIMPORT), h.coordinator.request(Trigger.RESUME_UNLOCK))
        assertTrue(h.enqueuer.onceRequests.isEmpty())
        assertTrue("无 token 的 Skip 唯一允许的落盘：needsReimport", h.store.load().needsReimport)
        assertNull(h.store.load().lastAttemptAt)
        assertEquals(0, h.posts)
    }

    @Test
    fun request_backoff_returnsSkippedBackoff_zeroWrite() = runBlocking {
        val initial = ScheduleState(nextEligibleAt = baseNow.plus(Duration.ofMinutes(30)))
        val h = harness(initial = initial)
        assertEquals(RequestOutcome.Skipped(Reason.BACKOFF), h.coordinator.request(Trigger.SCHEDULED))
        assertTrue(h.enqueuer.onceRequests.isEmpty())
        assertEquals(0, h.store.updateCalls)
        assertEquals(initial.nextEligibleAt, h.store.load().nextEligibleAt)
    }

    @Test
    fun request_tooSoon_returnsSkippedTooSoon_zeroWrite() = runBlocking {
        val initial = ScheduleState(lastSuccessAt = baseNow.minus(Duration.ofMinutes(2)))
        val h = harness(initial = initial)
        assertEquals(RequestOutcome.Skipped(Reason.TOO_SOON), h.coordinator.request(Trigger.SCHEDULED))
        assertTrue(h.enqueuer.onceRequests.isEmpty())
        assertEquals(0, h.store.updateCalls)
        assertEquals(initial.lastSuccessAt, h.store.load().lastSuccessAt)
    }

    @Test
    fun request_neverPostsDirectly_onlyEnqueues() = runBlocking {
        val h = harness()
        h.coordinator.request(Trigger.SCHEDULED)
        assertEquals(0, h.posts)
        assertEquals(listOf(Trigger.SCHEDULED), h.enqueuer.onceRequests)
    }

    @Test
    fun request_connectivityWithoutCredential_doesNotEnqueue_andMarksReimport() = runBlocking {
        // 首装 / 凭据损坏：CONNECTIVITY 与其它触发源一样走闸门，不因回连就出网（S14 前提，N9）
        val h = harness(hasCredential = false)
        h.coordinator.request(Trigger.CONNECTIVITY)

        assertTrue(h.enqueuer.onceRequests.isEmpty())
        assertEquals(0, h.posts)
        assertTrue(h.store.load().needsReimport)   // 只有 needsReimport 落盘，调度四字段不动
        assertEquals(0, h.store.load().failStreak)
        assertNull(h.store.load().lastAttemptAt)
    }

    @Test
    fun success_clearsBackoffAndFailStreak() = runBlocking {
        val initial = ScheduleState(
            lastAttemptAt = baseNow.minus(Duration.ofHours(2)),
            lastSuccessAt = baseNow.minus(Duration.ofHours(2)),
            failStreak = 3,
            nextEligibleAt = baseNow.minus(Duration.ofMinutes(1)),
        )
        val h = harness(initial = initial)

        assertEquals(RunReport.Success, h.coordinator.runOnce(Trigger.SCHEDULED))
        val after = h.store.load()
        assertEquals(0, after.failStreak)
        assertNull(after.nextEligibleAt)
        assertEquals(baseNow, after.lastSuccessAt)
        assertFalse(after.needsReimport)
    }

    @Test
    fun failure_incrementsStreak_andKeepsLastSuccess() = runBlocking {
        val initial = ScheduleState(
            lastAttemptAt = baseNow.minus(Duration.ofHours(2)),
            lastSuccessAt = baseNow.minus(Duration.ofHours(2)),
        )
        val h = harness(initial = initial, outcome = ApiOutcome.HttpError(500, "HTTP 500"))

        assertTrue(h.coordinator.runOnce(Trigger.SCHEDULED) is RunReport.Failed)
        val after = h.store.load()
        assertEquals(1, after.failStreak)
        assertEquals(baseNow.plus(Duration.ofMinutes(15)), after.nextEligibleAt)
        assertEquals(initial.lastSuccessAt, after.lastSuccessAt)   // 失败不覆盖上次成功
        assertNull(h.writtenSummary)                               // 不写 UI 镜像
    }

    // ---- F7 / F8：重排单点 + 接收器预算 ----

    @Test
    fun runOnce_success_reschedulesExactlyOnce() = runBlocking {
        val h = harness()
        assertEquals(RunReport.Success, h.coordinator.runOnce(Trigger.SCHEDULED))
        // 一次 runOnce = 一次 Work 的唯一调用：全链路只允许 1 次重排（Worker 已不再额外调）
        assertEquals(1, h.alarmSchedules())
    }

    @Test
    fun runOnce_apiThrows_stillReschedulesExactlyOnce_andRethrows() = runBlocking {
        val h = harness(queryFailure = RuntimeException("fake api 抛错"))

        val error = runCatching { h.coordinator.runOnce(Trigger.SCHEDULED) }.exceptionOrNull()

        assertTrue("异常照旧上抛给 Worker 记日志", error is RuntimeException)
        assertEquals("异常路径也必须重排，且只重排一次（F7 / N9）", 1, h.alarmSchedules())
        assertEquals(listOf("api.query"), h.events.filter { it != "store.update" && it != "alarm.schedule" })
    }

    @Test
    fun receiverBudget_leavesRoomForRescheduleUnderGoAsyncDeadline() {
        // F8：request 阶段 7 s + finally 重排 2 s ≤ goAsync 的 ~10 s 广播 ANR 边界
        assertEquals(7_000L, Consts.RECEIVER_BUDGET_MS)
        assertEquals(2_000L, Consts.RESCHEDULE_BUDGET_MS)
        assertTrue(
            "request 预算 + 重排预算必须给 goAsync 留余量",
            Consts.RECEIVER_BUDGET_MS + Consts.RESCHEDULE_BUDGET_MS <= 10_000L,
        )
    }

    // ---- R2：并发串行 / 重导入原子化 / 成功路径无额外读 ----

    @Test
    fun concurrentRunOnce_fromTwoWorkChains_postsOnlyOnce() = runBlocking {
        // 两条 Work 链（ONCE / PERIODIC）同时到点：同一时刻只允许一个事务出网
        val h = harness()
        val results = coroutineScope {
            val a = async { h.coordinator.runOnce(Trigger.SCHEDULED) }
            val b = async { h.coordinator.runOnce(Trigger.SCHEDULED) }
            listOf(a, b).awaitAll()
        }

        assertEquals("两条链并发时只能出网一次", 1, h.posts)
        assertEquals(1, results.count { it == RunReport.Success })
        assertEquals(1, results.count { it == RunReport.Skipped(Reason.DEBOUNCED) })
        // 两轮 runOnce 各自重排一次：成功轮 1 次 + Skip 轮 1 次（Skip 不得 0 次）
        assertEquals(2, h.alarmSchedules())
        // 写入次数 = 成功路径的 attempt + success 两次；后到的那个 Skip 必须零写
        assertEquals(2, h.store.updateCalls)
    }

    @Test
    fun authInvalid_concurrentRunOnce_promptsOnlyOnce_andWritesAtomically() = runBlocking {
        val h = harness(outcome = ApiOutcome.AuthX201)
        coroutineScope {
            val a = async { h.coordinator.runOnce(Trigger.MANUAL) }
            val b = async { h.coordinator.runOnce(Trigger.MANUAL) }
            awaitAll(a, b)
        }

        assertEquals("并发下也只能出网一次", 1, h.posts)
        assertEquals("重导入入口只提示一次", 1, h.notifier.reimportEntries)
        // 原子化：attempt + 「重导入三字段」各一次 update，不存在中间态 load-write-load
        assertEquals(2, h.store.updateCalls)
        val authWrite = h.store.updates[1]
        assertTrue(authWrite.needsReimport)
        assertNull(authWrite.nextEligibleAt)
        assertTrue("无论通知开关都必须置位，避免重复提示", authWrite.reimportPrompted)
        assertEquals("X201 不计数", 0, authWrite.failStreak)
    }

    @Test
    fun authInvalid_notificationsDisabled_marksPromptedWithoutNotifying() = runBlocking {
        // 通知关 / 权限被拒的降级面：不发通知，但 reimportPrompted 必须置位（避免每次刷新都重试提示）
        val h = harness(initial = ScheduleState(notificationsEnabled = false), outcome = ApiOutcome.AuthX201)
        assertTrue(h.coordinator.runOnce(Trigger.SCHEDULED) is RunReport.Failed)

        assertEquals(0, h.notifier.reimportEntries)
        val after = h.store.load()
        assertTrue(after.needsReimport)
        assertTrue(after.reimportPrompted)
    }

    @Test
    fun success_notifierGetsEnabledFromUpdateResult() = runBlocking {
        // notificationsEnabled=false 的账户：通知层必须收到 false，而不是默认 true
        val h = harness(initial = ScheduleState(notificationsEnabled = false))
        assertEquals(RunReport.Success, h.coordinator.runOnce(Trigger.SCHEDULED))

        assertEquals(false, h.notifier.lastEnabled)
        assertEquals(
            "notifier 拿到的开关必须来自成功写返回的新状态",
            h.store.updates[1].notificationsEnabled,
            h.notifier.lastEnabled,
        )
        // 成功路径不再为取开关多读一次：load = runOnce 入口 1 次 + fake api 记录入参 1 次
        assertEquals(2, h.store.loadCalls)
    }

    // ---- X1–X4：本机用量采样（写序第 ④ 步；失败不改 RunReport，Skip / 失败路径不采样） ----

    @Test
    fun x1_localSamplerThrows_stillSuccess_flowWritten_noLocalWrite() = runBlocking {
        val h = harness(recordLocalUsage = { throw IllegalStateException("nsm boom") })

        assertEquals("采样失败不得把网络成功改成失败（N15）", RunReport.Success, h.coordinator.runOnce(Trigger.SCHEDULED))
        assertNotNull("flow 已写", h.writtenSummary)
        assertEquals(1, h.localSamples)
        assertEquals("采样抛异常时不得产生本机写入", 0, h.localWrites)
        assertTrue(h.events.none { it == "local.write" })
    }

    @Test
    fun x2_localSample_runsAfterSnapshotBeforeNotify_andGetsInjectedNow() = runBlocking {
        val h = harness(outcome = successOutcomeWithTotal(), recordLocalUsage = { })
        assertEquals(RunReport.Success, h.coordinator.runOnce(Trigger.SCHEDULED))

        assertEquals("采样已写", 1, h.localWrites)
        assertEquals("sampledAt 必须是注入的 now", baseNow, h.lastLocalNow)
        val flowIndex = h.events.indexOf("flow.write")
        val snapshotIndex = h.events.indexOf("snapshot.write")
        val localIndex = h.events.indexOf("local.write")
        val notifyIndex = h.events.indexOf("notify.update")
        assertTrue("写序：flow → snapshot → local → notify", flowIndex in 0 until snapshotIndex)
        assertTrue(snapshotIndex < localIndex)
        assertTrue(localIndex < notifyIndex)
    }

    @Test
    fun x3_debouncedSkip_neverSamples_scheduleUntouched() = runBlocking {
        val initial = ScheduleState(
            lastAttemptAt = baseNow.minus(Duration.ofSeconds(10)),
            lastSuccessAt = baseNow.minus(Duration.ofHours(1)),
        )
        val h = harness(initial = initial, recordLocalUsage = { })

        assertEquals(RunReport.Skipped(Reason.DEBOUNCED), h.coordinator.runOnce(Trigger.SCHEDULED))
        assertEquals("Skip 路径不得采样", 0, h.localSamples)
        assertEquals(0, h.localWrites)
        assertSkipWroteNothing(h, initial)
    }

    @Test
    fun x4_httpError_neverSamples_andNoLocalWrite() = runBlocking {
        val h = harness(outcome = ApiOutcome.HttpError(500, "HTTP 500"), recordLocalUsage = { })

        assertTrue(h.coordinator.runOnce(Trigger.SCHEDULED) is RunReport.Failed)
        assertEquals("失败路径不得采样", 0, h.localSamples)
        assertEquals(0, h.localWrites)
    }

    // ---- 支架 ----

    private class Harness(
        val coordinator: RefreshCoordinator,
        val store: RecordingStore,
        val enqueuer: RecordingEnqueuer,
        val notifier: RecordingNotifier,
        val events: MutableList<String>,
        var posts: Int = 0,
        var stateAtPost: ScheduleState = ScheduleState(),
        var writtenSummary: FlowSummary? = null,
        var recordedSnapshot: com.keke.telecomflow.data.model.DailySnapshot? = null,
        var widgetUpdates: Int = 0,
        var localSamples: Int = 0,
        var localWrites: Int = 0,
        var lastLocalNow: Instant? = null,
    ) {
        /** F7：每轮 runOnce 的重排次数，Run / Skip / 异常都必须恰好 1 次。 */
        fun alarmSchedules(): Int = events.count { it == "alarm.schedule" }
    }

    private class FakeClock(private val fixed: Instant) : AppClock {
        override fun now(): Instant = fixed
    }

    private class FakeCredentials(private val credential: AuthCredential?) : CredentialRepository {
        override suspend fun read(): AuthCredential? = credential
        override suspend fun write(credential: AuthCredential) = Unit
        override suspend fun clear() = Unit
    }

    private class RecordingApi(
        private val events: MutableList<String>,
        private val outcome: ApiOutcome,
        private val failure: Throwable?,
        private val onQuery: suspend () -> Unit,
    ) : TelecomApi {
        override suspend fun query(credential: AuthCredential, now: Instant): ApiOutcome {
            events += "api.query"
            onQuery()
            failure?.let { throw it }
            return outcome
        }
    }

    private class RecordingStore(
        private val inner: ScheduleStateRepository,
        private val events: MutableList<String>,
    ) : ScheduleStateRepository {
        val updates = mutableListOf<ScheduleState>()
        var updateCalls = 0
        var loadCalls = 0

        override suspend fun load(): ScheduleState {
            loadCalls += 1
            return inner.load()
        }

        override suspend fun update(transform: (ScheduleState) -> ScheduleState): ScheduleState {
            events += "store.update"
            updateCalls += 1
            val next = inner.update(transform)
            updates += next
            return next
        }

        override suspend fun recoverIfNeeded(): ScheduleState = inner.recoverIfNeeded()

        override suspend fun markAuthCorrupted(): ScheduleState = inner.markAuthCorrupted()
    }

    private class RecordingEnqueuer : RefreshEnqueuer {
        val onceRequests = mutableListOf<Trigger>()
        val periodicRequests = mutableListOf<Duration>()

        override fun enqueueOnce(trigger: Trigger) {
            onceRequests += trigger
        }

        override fun ensurePeriodic(interval: Duration) {
            periodicRequests += interval
        }
    }

    private class RecordingNotifier(private val events: MutableList<String>) : RefreshNotifier {
        var reimportEntries = 0
        var updates = 0
        var cancels = 0
        var lastEnabled: Boolean? = null

        override fun update(summary: FlowSummary, enabled: Boolean, now: Instant) {
            events += "notify.update"
            updates += 1
            lastEnabled = enabled
        }

        override fun showReimportEntry() {
            events += "notify.reimport"
            reimportEntries += 1
        }

        override fun cancel() {
            cancels += 1
        }

        override fun onPermissionDenied() {
            cancels += 1
        }
    }

    /** N9 的统一断言：Skip 必须零写（store.update 调用 0 次）、零出网，且调度四字段与执行前逐字段相等。 */
    private suspend fun assertSkipWroteNothing(h: Harness, initial: ScheduleState) {
        assertEquals("Skip 不得调用 store.update", 0, h.store.updateCalls)
        assertTrue("Skip 不得有写入", h.store.updates.isEmpty())
        assertEquals("Skip 的唯一副作用是重排 alarm，且恰好一次", listOf("alarm.schedule"), h.events)
        assertEquals("Skip 不得出网", 0, h.posts)
        val after = h.store.load()
        assertEquals(initial.lastAttemptAt, after.lastAttemptAt)
        assertEquals(initial.lastSuccessAt, after.lastSuccessAt)
        assertEquals(initial.failStreak, after.failStreak)
        assertEquals(initial.nextEligibleAt, after.nextEligibleAt)
    }

    private suspend fun harness(
        initial: ScheduleState = ScheduleState(),
        now: Instant = baseNow,
        online: Boolean = true,
        outcome: ApiOutcome = successOutcome(),
        hasCredential: Boolean = true,
        queryFailure: Throwable? = null,
        recordSnapshot: (suspend (com.keke.telecomflow.data.model.DailySnapshot) -> Unit)? = null,
        updateWidgets: (suspend () -> Unit)? = null,
        recordLocalUsage: (suspend (Instant) -> Unit)? = null,
    ): Harness {
        val active = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = active
        file = File(folder.newFolder(), "schedule.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = active, produceFile = { file })
        val realStore = ScheduleStateStore(dataStore = dataStore, credentialImportId = { IMPORT_ID })
        realStore.update { initial }   // 落初始状态；业务写点计数在建完 RecordingStore 后从 0 开始

        val events = mutableListOf<String>()
        val store = RecordingStore(realStore, events)
        val enqueuer = RecordingEnqueuer()
        val notifier = RecordingNotifier(events)
        lateinit var harness: Harness

        val api = RecordingApi(events, outcome, queryFailure) {
            harness.posts += 1
            harness.stateAtPost = store.load()
        }
        val coordinator = RefreshCoordinator(
            credentials = FakeCredentials(if (hasCredential) credential(now) else null),
            scheduleStore = store,
            api = api,
            enqueuer = enqueuer,
            notifier = notifier,
            writeSummary = { summary ->
                events += "flow.write"
                harness.writtenSummary = summary
            },
            recordSnapshot = { snapshot ->
                events += "snapshot.write"
                harness.recordedSnapshot = snapshot
            },
            updateWidgets = {
                events += "widget.update"
                harness.widgetUpdates += 1
            },
            rescheduleAlarm = { events += "alarm.schedule" },
            online = { online },
            clock = FakeClock(now),
            recordLocalUsage = recordLocalUsage?.let { callback ->
                { now ->
                    events += "local.sample"
                    harness.localSamples += 1
                    harness.lastLocalNow = now
                    callback(now)
                    harness.localWrites += 1
                    events += "local.write"
                }
            },
        )
        harness = Harness(coordinator, store, enqueuer, notifier, events)
        return harness
    }

    private fun credential(now: Instant): AuthCredential = AuthCredential(
        phone = "13800000000",
        token = "test-token",
        provinceCode = "100",
        cityCode = "100",
        clientType = "test-client",
        userAgent = "test-agent",
        consts = RequestConsts(source = "s", sourcePassword = "p", shopId = "1"),
        at = now,
        importedAt = now,
        importId = IMPORT_ID,
    )

    private fun successOutcomeWithTotal(): ApiOutcome.Success {
        val payload = """
            {"responseData":{"resultCode":"0000","data":{
              "flowInfo":{
                "commonFlow":{"used":"1048576","balance":"2097152"},
                "totalAmount":{"used":"3145728","balance":"4194304"}
              }
            }}}
        """.trimIndent()
        return ApiOutcome.Success(Json.parseToJsonElement(payload) as JsonObject)
    }

    private fun successOutcome(): ApiOutcome.Success {
        val payload = """
            {"responseData":{"resultCode":"0000","data":{
              "flowInfo":{"commonFlow":{"used":"1GB","balance":"2GB"}}
            }}}
        """.trimIndent()
        return ApiOutcome.Success(Json.parseToJsonElement(payload) as JsonObject)
    }

    private companion object {
        const val IMPORT_ID = "import-1"
    }
}
