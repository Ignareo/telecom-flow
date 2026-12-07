package com.keke.telecomflow.worker

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.keke.telecomflow.core.AppClock
import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.data.CredentialRepository
import com.keke.telecomflow.data.ScheduleStateRepository
import com.keke.telecomflow.data.ScheduleStateStore
import com.keke.telecomflow.data.SnapshotStore
import com.keke.telecomflow.data.TodayLocalGapStore
import com.keke.telecomflow.data.model.AuthCredential
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.data.model.LocalUsageSnapshot
import com.keke.telecomflow.data.model.LocalUsageStatus
import com.keke.telecomflow.data.model.RequestConsts
import com.keke.telecomflow.data.model.ScheduleState
import com.keke.telecomflow.local.LocalUsageSampler
import com.keke.telecomflow.local.LocalUsageWindow
import com.keke.telecomflow.local.TodayLocalUsage
import com.keke.telecomflow.local.recordTodayGapQuietly
import com.keke.telecomflow.net.ApiOutcome
import com.keke.telecomflow.net.TelecomApi
import com.keke.telecomflow.notify.RefreshNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * 写序④ 的补量段接线（design §10.1 `CoordinatorGapSamplingTest`）：N18 ④ 的「Skip / 失败分支不采样」
 * + D16「补量落盘抛异常不改 RunReport」+ 反向断言「同日第二次刷新不重复累加」。
 *
 * 用**真实** `ScheduleStateStore` / `SnapshotStore` / `TodayLocalGapStore`（临时目录两个 preferences_pb），
 * 采样器与网络是 fake：断言落在真实落盘状态与采样调用计数上，不落在日志文案上。
 */
class CoordinatorGapSamplingTest {

    @get:Rule
    val folder = TemporaryFolder()

    private var scope: CoroutineScope? = null

    /** 基准时刻 = 2026-03-01 14:05:06 CST（静默期外）。 */
    private val baseNow: Instant = Instant.parse("2026-03-01T06:05:06Z")

    /** 静默期内 = 2026-03-01 01:30 CST（00:00–07:00）。 */
    private val quietNow: Instant = Instant.parse("2026-02-28T17:30:00Z")

    @After
    fun tearDown() {
        scope?.let { active -> runBlocking { active.coroutineContext[Job]?.cancelAndJoin() } }
    }

    // ==== N18 ④：Skip / 失败 / X201 一律不采样 ====

    @Test
    fun skip_quietHours_neverSamplesGap_andCreatesNoDailyFile() = runBlocking {
        val h = harness(now = quietNow)

        assertEquals(RunReport.Skipped(Reason.QUIET_HOURS), h.coordinator.runOnce(Trigger.SCHEDULED))

        assertEquals("Skip 路径不得采样补量段", 0, h.sampler.todayCalls)
        assertNull(h.gapStore.read())
        assertTrue("Skip 零写：daily 文件不得被创建", !h.dailyFile.exists())
        h.sampler.assertNoBinder()
    }

    @Test
    fun httpError_neverSamplesGap() = runBlocking {
        val h = harness(outcome = ApiOutcome.HttpError(500, "HTTP 500"))

        assertTrue(h.coordinator.runOnce(Trigger.SCHEDULED) is RunReport.Failed)

        assertEquals(0, h.sampler.todayCalls)
        assertNull(h.gapStore.read())
        assertTrue("失败路径不得写 daily 文件", !h.dailyFile.exists())
    }

    @Test
    fun authX201_neverSamplesGap() = runBlocking {
        val h = harness(outcome = ApiOutcome.AuthX201)

        assertTrue(h.coordinator.runOnce(Trigger.SCHEDULED) is RunReport.Failed)

        assertEquals(0, h.sampler.todayCalls)
        assertNull(h.gapStore.read())
    }

    // ==== 主路径：首条快照写完后采一次，窗口末端 = 快照 at ====

    @Test
    fun successWithTodayFirstSnapshot_samplesGapEndingAtSnapshotAt() = runBlocking {
        val h = harness()

        assertEquals(RunReport.Success, h.coordinator.runOnce(Trigger.SCHEDULED))

        val snapshot = h.snapshotStore.read().singleOrNull { it.date == todayOf(baseNow) }
        assertNotNull("写序必须先落当天首条快照", snapshot)
        assertEquals(1, h.sampler.todayCalls)
        assertEquals("补量窗口末端必须等于首条快照 at（毫秒截断）", snapshot!!.at.truncatedTo(ChronoUnit.MILLIS), h.sampler.lastEnd)
        assertEquals("采样 must 用注入的 now", baseNow, h.sampler.lastNow)

        val gap = h.gapStore.read()
        assertNotNull("补量段必须落盘", gap)
        assertEquals(todayOf(baseNow), gap!!.date)
        assertEquals(dayStartOf(baseNow), gap.gapStart)
        assertEquals(snapshot.at.truncatedTo(ChronoUnit.MILLIS), gap.gapEnd)
        assertEquals(42_000L, gap.usedKb)
        assertEquals(LocalUsageStatus.OK, gap.status)
    }

    // ==== 反向断言 1：同日第二次刷新不重复累加、不重采、字节不变 ====

    @Test
    fun secondSuccessSameDay_doesNotResample_andGapBytesUnchanged() = runBlocking {
        val h = harness()
        assertEquals(RunReport.Success, h.coordinator.runOnce(Trigger.SCHEDULED))
        val gapAfterFirst = h.gapStore.read()
        val bytesAfterFirst = h.dailyFile.readBytes()
        assertEquals(1, h.sampler.todayCalls)

        // 20 分钟后同日再刷新一次（越过 15 分钟最小间隔与 30 秒防抖）
        h.clock.value = baseNow.plus(Duration.ofMinutes(20))
        assertEquals(RunReport.Success, h.coordinator.runOnce(Trigger.SCHEDULED))

        assertEquals("同日已有补量段 ⇒ 不得再采（零 binder）", 1, h.sampler.todayCalls)
        assertEquals("补量值不得被重复累加", gapAfterFirst, h.gapStore.read())
        assertArrayEquals(
            "同日第二次刷新必须零写（daily.preferences_pb 逐字节相同）",
            bytesAfterFirst,
            h.dailyFile.readBytes(),
        )
    }

    // ==== D16：补量落盘抛异常 → RunReport 仍是 Success，写序不受影响 ====

    @Test
    fun gapRecordThrows_runReportStillSuccess_writeOrderIntact() = runBlocking {
        val h = harness(failGapWrite = true)

        assertEquals("补量落盘失败不得把网络成功改成失败（N15）", RunReport.Success, h.coordinator.runOnce(Trigger.SCHEDULED))

        assertEquals("采样已发生（异常发生在落盘）", 1, h.sampler.todayCalls)
        assertNull("落盘失败不得留下半条值", h.gapStore.read())
        assertNotNull("flow 已写", h.writtenSummary)
        assertEquals("lastSuccessAt 已推进", baseNow, h.scheduleStore.load().lastSuccessAt)
        assertNotNull("快照已写", h.snapshotStore.read().singleOrNull { it.date == todayOf(baseNow) })
    }

    // ==== 支架 ====

    private class MutableClock(var value: Instant) : AppClock {
        override fun now(): Instant = value
    }

    /** 只记录「今天窗口」采样：月度 / 逐日采样在补量链上不应被调用。 */
    private class FakeSampler(
        private val usedKb: Long? = 42_000L,
        private val status: LocalUsageStatus = LocalUsageStatus.OK,
        private val complete: Boolean = true,
    ) : LocalUsageSampler {
        var todayCalls = 0
        var lastNow: Instant? = null
        var lastEnd: Instant? = null
        var otherCalls = 0

        override suspend fun sample(now: Instant): LocalUsageSnapshot {
            otherCalls += 1
            error("补量链不得调用月度采样")
        }

        override suspend fun sampleDaily(now: Instant): Map<LocalDate, Long?> {
            otherCalls += 1
            return emptyMap()
        }

        override suspend fun sampleToday(now: Instant, endExclusive: Instant): TodayLocalUsage {
            todayCalls += 1
            lastNow = now
            lastEnd = endExclusive
            val window = LocalUsageWindow.dayWindow(now, endExclusive)
            return TodayLocalUsage(
                sampledAt = now,
                windowStart = window.start,
                windowEnd = window.end,
                usedKb = usedKb,
                coveredFrom = window.start,
                coverageHours = 6L,
                complete = complete,
                status = status,
            )
        }

        fun assertNoBinder() = assertEquals(0, todayCalls + otherCalls)
    }

    private class H(
        val coordinator: RefreshCoordinator,
        val scheduleStore: ScheduleStateStore,
        val snapshotStore: SnapshotStore,
        val gapStore: TodayLocalGapStore,
        val sampler: FakeSampler,
        val clock: MutableClock,
        val dailyFile: File,
        var writtenSummary: FlowSummary? = null,
    )

    private class FakeCredentials(private val credential: AuthCredential?) : CredentialRepository {
        override suspend fun read(): AuthCredential? = credential
        override suspend fun write(credential: AuthCredential) = Unit
        override suspend fun clear() = Unit
    }

    private class FakeApi(private val outcome: ApiOutcome) : TelecomApi {
        override suspend fun query(credential: AuthCredential, now: Instant): ApiOutcome = outcome
    }

    private class FakeEnqueuer : RefreshEnqueuer {
        override fun enqueueOnce(trigger: Trigger) = Unit
        override fun ensurePeriodic(interval: Duration) = Unit
    }

    private class FakeNotifier : RefreshNotifier {
        override fun update(summary: FlowSummary, enabled: Boolean, now: Instant) = Unit
        override fun showReimportEntry() = Unit
        override fun cancel() = Unit
        override fun onPermissionDenied() = Unit
    }

    private suspend fun harness(
        now: Instant = baseNow,
        initial: ScheduleState = ScheduleState(),
        outcome: ApiOutcome = successOutcome(),
        failGapWrite: Boolean = false,
    ): H {
        val active = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = active
        val scheduleFile = File(folder.newFolder(), "schedule.preferences_pb")
        val dailyFile = File(folder.newFolder(), "daily.preferences_pb")
        val scheduleDataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = active, produceFile = { scheduleFile })
        val dailyDataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = active, produceFile = { dailyFile })

        val scheduleStore = ScheduleStateStore(dataStore = scheduleDataStore, credentialImportId = { IMPORT_ID })
        scheduleStore.update { initial }
        val snapshotStore = SnapshotStore(dailyDataStore)
        val gapStore = TodayLocalGapStore(dailyDataStore)
        val sampler = FakeSampler()
        val clock = MutableClock(now)
        lateinit var harness: H

        val coordinator = RefreshCoordinator(
            credentials = FakeCredentials(credential(now)),
            scheduleStore = scheduleStore,
            api = FakeApi(outcome),
            enqueuer = FakeEnqueuer(),
            notifier = FakeNotifier(),
            writeSummary = { summary -> harness.writtenSummary = summary },
            recordSnapshot = { snapshot -> snapshotStore.record(snapshot) },
            updateWidgets = {},
            rescheduleAlarm = {},
            online = { true },
            clock = clock,
            recordLocalUsage = { at ->
                // 与 AppGraph 的接线同构：读 snapshots / gap → 采 → 落盘，异常边界在 recordTodayGapQuietly 内部
                recordTodayGapQuietly(
                    now = at,
                    readSnapshots = { snapshotStore.read() },
                    readStored = { gapStore.read() },
                    sampleToday = { endExclusive -> sampler.sampleToday(at, endExclusive) },
                    record = { gap ->
                        if (failGapWrite) throw IllegalStateException("datastore boom")
                        gapStore.record(gap)
                    },
                )
            },
        )
        harness = H(coordinator, scheduleStore, snapshotStore, gapStore, sampler, clock, dailyFile)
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

    private fun successOutcome(): ApiOutcome.Success {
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

    private fun todayOf(at: Instant): LocalDate = at.atZone(CN_ZONE).toLocalDate()

    private fun dayStartOf(at: Instant): Instant =
        todayOf(at).atStartOfDay(CN_ZONE).toInstant()

    private companion object {
        const val IMPORT_ID = "import-1"
    }
}
