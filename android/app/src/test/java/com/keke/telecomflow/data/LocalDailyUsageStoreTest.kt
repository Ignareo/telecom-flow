package com.keke.telecomflow.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.LocalDate

/**
 * 本机每日用量落盘（`local_usage_daily_v1`，复用 `dailyDataStore`）：
 * 空 → 空 map、损坏 → 空 map 且不放大、覆盖写、`null` 不擦旧值、越窗日期被裁掉。
 */
class LocalDailyUsageStoreTest {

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

    private fun day(text: String): LocalDate = LocalDate.parse(text)

    @Test
    fun emptyStore_readsEmptyMap() = runBlocking {
        val store = newStore()
        assertTrue(store.read().isEmpty())
    }

    @Test
    fun recordThenRead_returnsSameValues() = runBlocking {
        val store = newStore()
        val daily = mapOf(day("2026-12-01") to 6_801_234L, day("2026-12-02") to 0L)
        assertEquals(daily, store.record(daily, now))
        assertEquals(daily, store.read())
    }

    @Test
    fun record_landsOnLocalUsageDailyV1Key() = runBlocking {
        val store = newStore()
        store.record(mapOf(day("2026-12-01") to 1L), now)
        val prefs = dataStore.data.first()
        assertTrue(prefs.contains(stringPreferencesKey("local_usage_daily_v1")))
        assertEquals(1, file.parentFile?.listFiles()?.count { it.name.endsWith(".preferences_pb") })
    }

    @Test
    fun corruptJson_readsEmpty_andOtherKeysSurvive() = runBlocking {
        val store = newStore()
        val snapshotsKey = stringPreferencesKey("snapshots")
        val snapshotsRaw = """[{"date":"2026-12-02"}]"""
        dataStore.edit { prefs ->
            prefs[stringPreferencesKey("local_usage_daily_v1")] = "{"
            prefs[snapshotsKey] = snapshotsRaw
        }
        assertTrue("损坏按空 map 处理", store.read().isEmpty())
        assertEquals("损坏不得放大到其它键", snapshotsRaw, dataStore.data.first()[snapshotsKey])

        // 下轮合法采样可覆盖损坏值
        assertEquals(
            mapOf(day("2026-12-03") to 321L),
            store.record(mapOf(day("2026-12-03") to 321L), now),
        )
    }

    @Test
    fun record_nullValue_doesNotEraseStoredDay() = runBlocking {
        val store = newStore()
        store.record(mapOf(day("2026-12-02") to 500L), now)
        // 次日采样时该日无覆盖（null）：保留旧值，不把已存历史擦掉
        val applied = store.record(mapOf(day("2026-12-02") to null), now)
        assertEquals(500L, applied[day("2026-12-02")])
        assertEquals(mapOf(day("2026-12-02") to 500L), store.read())
    }

    @Test
    fun record_dropsDatesOutsideRetentionWindow() = runBlocking {
        val store = newStore()
        val applied = store.record(
            mapOf(
                day("2026-10-31") to 999L,   // 早于上月 → 丢弃
                day("2026-11-30") to 100L,   // 上月 → 保留
                day("2026-12-04") to 200L,   // 本月 → 保留
            ),
            now,
        )
        assertEquals(setOf(day("2026-11-30"), day("2026-12-04")), applied.keys)
    }

    @Test
    fun record_secondWriteMergesNewDays() = runBlocking {
        val store = newStore()
        store.record(mapOf(day("2026-12-01") to 100L), now)
        store.record(mapOf(day("2026-12-02") to 200L), now)
        assertEquals(
            mapOf(day("2026-12-01") to 100L, day("2026-12-02") to 200L),
            store.read(),
        )
    }

    @Test
    fun stream_emitsStoredValues() = runBlocking {
        val store = newStore()
        store.record(mapOf(day("2026-12-01") to 100L), now)
        assertEquals(mapOf(day("2026-12-01") to 100L), store.stream().first())
    }

    private fun newStore(): LocalDailyUsageStore {
        val active = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = active
        file = File(folder.newFolder(), "daily.preferences_pb")
        dataStore = PreferenceDataStoreFactory.create(scope = active, produceFile = { file })
        return LocalDailyUsageStore(dataStore)
    }
}
