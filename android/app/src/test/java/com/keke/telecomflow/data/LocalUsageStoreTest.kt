package com.keke.telecomflow.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.keke.telecomflow.data.model.LocalUsageSnapshot
import com.keke.telecomflow.data.model.LocalUsageStatus
import com.keke.telecomflow.local.LocalUsageWrite
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant

/**
 * 本机用量落盘（契约格 S1–S5；M1 / M2 / M3 / M23 / M24）。
 *
 * 用真实 `PreferenceDataStoreFactory`（临时目录上的 `daily.preferences_pb`）：
 * `Kept` 的断言落在**文件字节**上，`Recorded` 的断言落在 `read()` 的等值读回上。
 */
class LocalUsageStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private var scope: CoroutineScope? = null
    private lateinit var file: File
    private lateinit var dataStore: DataStore<Preferences>

    private val now = Instant.parse("2026-12-04T13:05:00+08:00")

    @After
    fun tearDown() {
        scope?.let { active -> runBlocking { active.coroutineContext[Job]?.cancelAndJoin() } }
    }

    private fun snapshot(
        status: LocalUsageStatus = LocalUsageStatus.OK,
        usedKb: Long? = 1_234L,
        sampledAt: Instant = now,
    ): LocalUsageSnapshot = LocalUsageSnapshot(
        sampledAt = sampledAt,
        windowStart = Instant.parse("2026-12-01T00:00:00+08:00"),
        windowEnd = sampledAt,
        usedKb = usedKb,
        coveredFrom = Instant.parse("2026-12-01T00:00:00+08:00"),
        coverageHours = 85L,
        status = status,
    )

    @Test
    fun s1_emptyStore_readsNull() = runBlocking {
        // M23：首次安装无文件 / 无键 → null（不崩、不当 0）
        val store = newStore()
        assertNull(store.read())
    }

    @Test
    fun s2_recordOk_readsBackEqual() = runBlocking {
        // M1：已授权采样成功 → 落盘可按值读回（含 Instant 精度）
        val store = newStore()
        val value = snapshot()
        assertEquals(LocalUsageWrite.Recorded, store.record(value))
        assertEquals(value, store.read())
    }

    @Test
    fun s2_recordOk_landsOnLocalUsageV1KeyInDailyFile() = runBlocking {
        // 存储布局：键 `local_usage_v1` 落在既有 daily 文件，不新增第 5 个 preferences_pb
        val store = newStore()
        store.record(snapshot())
        val prefs = dataStore.data.first()
        assertTrue(prefs.contains(stringPreferencesKey("local_usage_v1")))
        assertEquals(1, file.parentFile?.listFiles()?.count { it.name.endsWith(".preferences_pb") })
    }

    @Test
    fun s3_errorAfterOk_keepsOldValueByteForByte() = runBlocking {
        // M2 / M3 / S5：不可信读数零写 —— 文件字节与读回值都不得变化
        val store = newStore()
        val stored = snapshot(usedKb = 1_000L)
        store.record(stored)
        val bytesBefore = file.readBytes()

        val write = store.record(snapshot(LocalUsageStatus.ERROR, usedKb = null, sampledAt = now.plusSeconds(900)))

        assertEquals(LocalUsageWrite.Kept, write)
        assertArrayEquals("Kept 必须是零写（文件逐字节相同）", bytesBefore, file.readBytes())
        assertEquals(stored, store.read())
    }

    @Test
    fun s4_corruptedJson_readsNull_andOtherKeysSurvive() = runBlocking {
        // M24 / S11：损坏值按 null 处理，不清其它键、不崩
        val store = newStore()
        val snapshotsKey = stringPreferencesKey("snapshots")
        val snapshotsRaw = """[{"date":"2026-12-02","at":"2026-12-02T04:05:06Z","commonUsedKb":1,"commonBalanceKb":2,"totalAmountUsedKb":3}]"""
        dataStore.edit { prefs ->
            prefs[stringPreferencesKey("local_usage_v1")] = "{"
            prefs[snapshotsKey] = snapshotsRaw
        }

        assertNull("损坏 JSON 必须按 null 处理", store.read())
        assertEquals("损坏不得放大到其它键", snapshotsRaw, dataStore.data.first()[snapshotsKey])

        // 下一轮合法采样能覆盖损坏值
        assertEquals(LocalUsageWrite.Recorded, store.record(snapshot()))
        assertEquals(snapshot(), store.read())
    }

    @Test
    fun s5_twoStoreWrappersOnSameFile_lastWriteWins_withoutException() = runBlocking {
        val first = newStore()
        val second = LocalUsageStore(dataStore)
        val earlier = snapshot(usedKb = 1_000L, sampledAt = now.minusSeconds(60))
        val later = snapshot(usedKb = 5_000L, sampledAt = now)

        assertEquals(LocalUsageWrite.Recorded, first.record(earlier))
        assertEquals(LocalUsageWrite.Recorded, second.record(later))

        assertEquals(later, first.read())
        assertEquals(later, second.read())
    }

    @Test
    fun m6_growingReadings_overwriteInOrder() = runBlocking {
        // M6：同窗口读数单调增长 → 后写覆盖前写
        val store = newStore()
        store.record(snapshot(usedKb = 1_000L, sampledAt = now.minusSeconds(900)))
        store.record(snapshot(usedKb = 2_000L, sampledAt = now))
        assertEquals(2_000L, store.read()?.usedKb)
    }

    @Test
    fun emptyWindowWithRealZero_overwritesAndReadsZero() = runBlocking {
        // R4 的落盘面：EMPTY_WINDOW + 0（窗口被开机完整覆盖）是真 0，允许覆盖
        val store = newStore()
        store.record(snapshot(usedKb = 1_000L))
        assertEquals(
            LocalUsageWrite.Recorded,
            store.record(snapshot(LocalUsageStatus.EMPTY_WINDOW, usedKb = 0L, sampledAt = now.plusSeconds(900))),
        )
        assertEquals(0L, store.read()?.usedKb)
    }

    @Test
    fun stream_emitsStoredValue() = runBlocking {
        val store = newStore()
        val value = snapshot()
        store.record(value)
        assertEquals(value, store.stream().first())
    }

    private fun newStore(): LocalUsageStore {
        val active = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = active
        file = File(folder.newFolder(), "daily.preferences_pb")
        dataStore = PreferenceDataStoreFactory.create(scope = active, produceFile = { file })
        return LocalUsageStore(dataStore)
    }

}
