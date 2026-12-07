package com.keke.telecomflow.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.data.model.LocalUsageStatus
import com.keke.telecomflow.local.LocalUsageWrite
import com.keke.telecomflow.local.TodayLocalGap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.LocalDate

/**
 * 补量段落盘（design §5 表 D 的落盘面 + N18）：用**真实** `PreferenceDataStoreFactory`
 * （临时目录上的 `daily.preferences_pb`），零写断言落在**文件字节**上，不落在返回值或日志上。
 *
 * `Kept` = `assertArrayEquals(bytesBefore, file.readBytes())`；
 * `Recorded` = `assertEquals(incoming, store.read())`（含 Instant 毫秒精度）。
 */
class TodayLocalGapStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private var scope: CoroutineScope? = null
    private lateinit var file: File
    private lateinit var dataStore: DataStore<Preferences>

    private val today: LocalDate = LocalDate.of(2026, 12, 7)
    private val dayStart: Instant = today.atStartOfDay(CN_ZONE).toInstant()
    private val firstAt: Instant = Instant.parse("2026-12-06T23:53:40.618Z")
    private val now: Instant = Instant.parse("2026-12-07T00:37:07Z")

    @After
    fun tearDown() {
        scope?.let { active -> runBlocking { active.coroutineContext[Job]?.cancelAndJoin() } }
    }

    private fun gap(
        date: LocalDate = today,
        start: Instant = date.atStartOfDay(CN_ZONE).toInstant(),
        end: Instant = firstAt,
        usedKb: Long = 224_130L,
        status: LocalUsageStatus = LocalUsageStatus.OK,
        sampledAt: Instant = end.plusSeconds(1),
    ): TodayLocalGap = TodayLocalGap(
        date = date,
        gapStart = start,
        gapEnd = end,
        usedKb = usedKb,
        status = status,
        sampledAt = sampledAt,
    )

    // ---- Recorded：等值读回 ----

    @Test
    fun d1_recordThenReadBackEqual() = runBlocking {
        val store = newStore()
        val incoming = gap()
        assertEquals(LocalUsageWrite.Recorded, store.record(incoming))
        assertEquals(incoming, store.read())
    }

    @Test
    fun d2_emptyWindowRealZero_isRecordedNotSkipped() = runBlocking {
        // D2 / D15：0 是实测值（窗口被开机完整覆盖），不是兜底
        val store = newStore()
        val zero = gap(usedKb = 0L, status = LocalUsageStatus.EMPTY_WINDOW)
        assertEquals(LocalUsageWrite.Recorded, store.record(zero))
        assertEquals(0L, store.read()?.usedKb)
    }

    @Test
    fun d11_crossDayStored_isOverwrittenWithToday() = runBlocking {
        val store = newStore()
        store.record(gap(date = today.minusDays(1), start = today.minusDays(1).atStartOfDay(CN_ZONE).toInstant()))
        val repaired = gap()
        assertEquals(LocalUsageWrite.Recorded, store.record(repaired))
        assertEquals(today, store.read()?.date)
        assertEquals(repaired, store.read())
    }

    @Test
    fun d12_sameDayStaleEndpoint_isRepairedToFirstAt() = runBlocking {
        val store = newStore()
        store.record(gap(end = firstAt.minusSeconds(120)))
        val repaired = gap(end = firstAt)
        assertEquals(LocalUsageWrite.Recorded, store.record(repaired))
        assertEquals(firstAt, store.read()?.gapEnd)
    }

    // ---- Kept：文件字节逐字节不变（状态断言，不是日志断言） ----

    @Test
    fun d10_sameDaySameEndpoint_keptAndBytesUnchanged() = runBlocking {
        // N18 ③ + 反向断言 1：同日第二次刷新零写、零累加
        val store = newStore()
        val stored = gap()
        store.record(stored)
        val bytesBefore = file.readBytes()

        val write = store.record(gap(usedKb = stored.usedKb + 1_000_000L))

        assertEquals(LocalUsageWrite.Kept, write)
        assertArrayEquals("同日已落盘 ⇒ 必须零写（文件逐字节相同）", bytesBefore, file.readBytes())
        assertEquals("旧值不得被改动", stored, store.read())
        assertEquals(stored.usedKb, store.read()?.usedKb)
    }

    @Test
    fun n18_untrustedStatus_keptAndBytesUnchanged() = runBlocking {
        // N18 ①：不可信读数零写、不擦除
        val store = newStore()
        val stored = gap()
        store.record(stored)
        val bytesBefore = file.readBytes()

        for (status in listOf(
            LocalUsageStatus.ERROR,
            LocalUsageStatus.NO_USAGE_ACCESS,
            LocalUsageStatus.UNSUPPORTED,
        )) {
            val write = store.record(gap(usedKb = 1L, status = status))
            assertEquals("status=$status 必须 Kept", LocalUsageWrite.Kept, write)
            assertArrayEquals("status=$status 不得改字节", bytesBefore, file.readBytes())
        }
        assertEquals(stored, store.read())
    }

    @Test
    fun n18_emptyStore_untrustedReading_writesNothing() = runBlocking {
        // N18 ①②：无旧值时也不得为不可信读数建键（不擦除、不写 0）
        val store = newStore()
        assertEquals(
            LocalUsageWrite.Kept,
            store.record(gap(status = LocalUsageStatus.ERROR)),
        )
        assertNull(store.read())
        assertFalse(
            "不得为一次不可信读数落键",
            dataStore.data.first().contains(stringPreferencesKey("local_today_gap_v1")),
        )
    }

    // ---- 布局与容错 ----

    @Test
    fun record_landsOnTodayGapV1KeyInExistingDailyFile() = runBlocking {
        // 不新增第 5 个 preferences_pb；键 `local_today_gap_v1` 落在既有 daily 文件
        val store = newStore()
        store.record(gap())
        val prefs = dataStore.data.first()
        assertTrue(prefs.contains(stringPreferencesKey("local_today_gap_v1")))
        assertEquals(1, file.parentFile?.listFiles()?.count { it.name.endsWith(".preferences_pb") })
        assertEquals("daily.preferences_pb", file.name)
    }

    @Test
    fun json_keepsSchemaAndTruncatesToMillis() = runBlocking {
        // 落盘 schema：date / gapStart / gapEnd / usedKb / status / sampledAt / schemaVersion
        val store = newStore()
        val withNanos = gap(
            end = Instant.parse("2026-12-06T23:53:40.618987654Z"),
            sampledAt = Instant.parse("2026-12-07T00:37:07.918273645Z"),
        )
        store.record(withNanos)
        val raw = dataStore.data.first()[stringPreferencesKey("local_today_gap_v1")]!!
        assertTrue(raw, raw.contains("\"date\":\"2026-12-07\""))
        assertTrue(raw, raw.contains("\"gapStart\":\"2026-12-06T16:00:00Z\""))
        assertTrue("gapEnd 必须截到毫秒：$raw", raw.contains("\"gapEnd\":\"2026-12-06T23:53:40.618Z\""))
        assertTrue("sampledAt 必须截到毫秒：$raw", raw.contains("\"sampledAt\":\"2026-12-07T00:37:07.918Z\""))
        assertTrue(raw, raw.contains("\"usedKb\":224130"))
        assertTrue(raw, raw.contains("\"status\":\"OK\""))
        assertTrue(raw, raw.contains("\"schemaVersion\":1"))
    }

    @Test
    fun corruptedJson_readsNull_andOtherKeysSurvive() = runBlocking {
        val store = newStore()
        val snapshotsKey = stringPreferencesKey("snapshots")
        val snapshotsRaw = """[{"date":"2026-12-02","at":"2026-12-02T04:05:06Z","commonUsedKb":1,"commonBalanceKb":2,"totalAmountUsedKb":3}]"""
        dataStore.edit { prefs ->
            prefs[stringPreferencesKey("local_today_gap_v1")] = "{"
            prefs[snapshotsKey] = snapshotsRaw
        }

        assertNull("损坏 JSON 按 null 处理", store.read())
        assertEquals("损坏不得放大到其它键", snapshotsRaw, dataStore.data.first()[snapshotsKey])

        // 下一次合法读数能覆盖损坏值
        assertEquals(LocalUsageWrite.Recorded, store.record(gap()))
        assertEquals(gap(), store.read())
    }

    @Test
    fun stream_emitsStoredValue() = runBlocking {
        val store = newStore()
        store.record(gap())
        assertEquals(gap(), store.stream().first())
    }

    private fun newStore(): TodayLocalGapStore {
        val active = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = active
        file = File(folder.newFolder(), "daily.preferences_pb")
        dataStore = PreferenceDataStoreFactory.create(scope = active, produceFile = { file })
        return TodayLocalGapStore(dataStore)
    }
}
