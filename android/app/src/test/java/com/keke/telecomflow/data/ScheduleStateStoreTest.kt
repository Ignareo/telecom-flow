package com.keke.telecomflow.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.keke.telecomflow.data.model.ScheduleState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * §3.5 启动恢复（N12 的单测层覆盖：不启动任何 Activity，`load()` 内部完成恢复）。
 *
 * 跨进程语义用「同一个 preferences_pb 文件 + 新 ScheduleStateStore 实例」模拟：
 * 第一个实例只负责把 `needsReimport=true` 写进文件，随后取消它的 scope，
 * 第二个实例（模拟下次进程启动）`load()` 时恢复生效。
 */
class ScheduleStateStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()
    private val importIdCalls = AtomicInteger(0)
    private var currentImportId: String? = null
    private lateinit var file: File

    private fun <R> withStore(importId: String?, block: suspend (ScheduleStateStore) -> R): R = runBlocking {
        currentImportId = importId
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scopes += scope
        val dataStore = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
        val store = ScheduleStateStore(
            dataStore = dataStore,
            credentialImportId = {
                importIdCalls.incrementAndGet()
                currentImportId
            },
        )
        val result = block(store)
        // 关掉本实例，模拟进程退出，才能在同一文件上开下一个实例
        scope.coroutineContext[Job]?.cancelAndJoin()
        scopes.remove(scope)
        result
    }

    @After
    fun tearDown() = runBlocking {
        scopes.forEach { it.coroutineContext[Job]?.cancelAndJoin() }
    }

    private fun newFile(): File {
        file = File(folder.root, "schedule-${System.nanoTime()}.preferences_pb")
        return file
    }

    @Test
    fun load_runsRecoveryWithoutActivity() {
        newFile()
        // 上一个「进程」留下的状态：待重导入、有退避窗口、没有 ack 过任何 importId
        withStore(importId = null) { store ->
            store.update {
                it.copy(
                    needsReimport = true,
                    reimportPrompted = true,
                    failStreak = 2,
                    nextEligibleAt = Instant.parse("2026-12-02T10:00:00Z"),
                    acknowledgedImportId = null,
                )
            }
        }
        // 新进程：同名文件 + 有有效凭据（import-1）
        val recovered = withStore(importId = "import-1") { it.load() }
        assertEquals(false, recovered.needsReimport)
        assertEquals(false, recovered.reimportPrompted)
        assertEquals(0, recovered.failStreak)
        assertNull(recovered.nextEligibleAt)
        assertEquals("import-1", recovered.acknowledgedImportId)
    }

    @Test
    fun recovery_isIdempotent_andCached() {
        newFile()
        withStore(importId = "import-1") { store ->
            store.recoverIfNeeded()
            val callsAfterFirst = importIdCalls.get()
            store.recoverIfNeeded()
            store.recoverIfNeeded()
            assertEquals("恢复只做一次（进程内标志短路）", callsAfterFirst, importIdCalls.get())
        }
    }

    @Test
    fun sameImportId_isNotResetAgain() {
        newFile()
        withStore(importId = "import-1") { it.load() }             // 首次恢复：ack import-1
        withStore(importId = "import-1") { store ->
            store.update { it.copy(needsReimport = true) }          // 同进程内重新标记（如 X201）
        }
        // 下一次进程启动，importId 没变 → 不得再被恢复复位
        val after = withStore(importId = "import-1") { it.load() }
        assertTrue("同一 importId 不应清除 needsReimport", after.needsReimport)
    }

    @Test
    fun newImportId_resetsAgain() {
        newFile()
        withStore(importId = "import-1") { it.load() }
        withStore(importId = "import-1") { store ->
            store.update { it.copy(needsReimport = true, failStreak = 2) }
        }
        val after = withStore(importId = "import-2") { it.load() }
        assertEquals(false, after.needsReimport)
        assertEquals(0, after.failStreak)
        assertEquals("import-2", after.acknowledgedImportId)
    }

    @Test
    fun update_roundTripsAllFields() {
        newFile()
        val now = Instant.parse("2026-12-02T06:00:00Z")
        withStore(importId = "import-1") { store ->
            store.update {
                it.copy(
                    lastAttemptAt = now,
                    lastSuccessAt = now.minusSeconds(60),
                    failStreak = 3,
                    baseInterval = Duration.ofMinutes(30),
                    nextEligibleAt = now.plusSeconds(900),
                    nextAlarmAt = now.plusSeconds(1800),
                    quietHoursEnabled = false,
                    notificationsEnabled = false,
                    exactAlarmEnabled = true,
                    notificationPermissionAsked = true,
                    widgetOpacityPct = 40,
                    widgetShowToday = false,
                    widgetShowRefresh = false,
                    reconcileEqualKb = 30L * 1024L,
                )
            }
            val loaded = store.load()
            assertEquals(now, loaded.lastAttemptAt)
            assertEquals(now.minusSeconds(60), loaded.lastSuccessAt)
            assertEquals(3, loaded.failStreak)
            assertEquals(Duration.ofMinutes(30), loaded.baseInterval)
            assertEquals(now.plusSeconds(900), loaded.nextEligibleAt)
            assertEquals(now.plusSeconds(1800), loaded.nextAlarmAt)
            assertEquals(false, loaded.quietHoursEnabled)
            assertEquals(false, loaded.notificationsEnabled)
            assertEquals(true, loaded.exactAlarmEnabled)
            assertEquals(true, loaded.notificationPermissionAsked)
            assertEquals(40, loaded.widgetOpacityPct)
            assertEquals(false, loaded.widgetShowToday)
            assertEquals(false, loaded.widgetShowRefresh)
            assertEquals(30L * 1024L, loaded.reconcileEqualKb)
        }
    }

    @Test
    fun widgetAppearance_missingKeys_fallBackToDefaults() {
        // 新文件 = 旧版本 / 手动清键后的盘面：外观三键缺失按默认值处理，不崩、不写 0
        newFile()
        withStore(importId = null) { store ->
            store.update { it.copy(lastAttemptAt = Instant.parse("2026-12-02T06:00:00Z")) }
            val loaded = store.load()
            assertEquals(85, loaded.widgetOpacityPct)
            assertEquals(true, loaded.widgetShowToday)
            assertEquals(true, loaded.widgetShowRefresh)
            // 对账阈值新键缺失 → 默认 50MB（靠默认值免迁移，不写 0）
            assertEquals(50L * 1024L, loaded.reconcileEqualKb)
        }
    }

    @Test
    fun markAuthCorrupted_setsNeedsReimport() {
        newFile()
        val now = Instant.parse("2026-12-02T06:00:00Z")
        withStore(importId = "import-1") { store ->
            store.update { ScheduleState(lastAttemptAt = now, failStreak = 4, nextEligibleAt = now.plusSeconds(600)) }
            val corrupted = store.markAuthCorrupted()
            assertEquals(true, corrupted.needsReimport)
            assertEquals(false, corrupted.reimportPrompted)
            assertEquals(0, corrupted.failStreak)
            assertNull(corrupted.nextEligibleAt)
            assertEquals("lastAttemptAt 不清", now, corrupted.lastAttemptAt)
        }
    }

    // ------------------------------------------------------------ F2 导入后恢复标志失效

    @Test
    fun onCredentialImported_afterRecovery_repairsStuckStateInSameProcess() {
        newFile()
        withStore(importId = "import-1") { store ->
            store.recoverIfNeeded()                                  // 进程内短路已生效
            // auth 侧已经换成新凭据（旧实现的卡死场景：page scope 取消导致这里没复位）
            currentImportId = "import-2"
            store.update {
                it.copy(
                    needsReimport = true,
                    reimportPrompted = true,
                    failStreak = 2,
                    nextEligibleAt = Instant.parse("2026-12-02T10:00:00Z"),
                )
            }

            val repaired = store.onCredentialImported("import-2")

            assertEquals(false, repaired.needsReimport)
            assertEquals(false, repaired.reimportPrompted)
            assertEquals(0, repaired.failStreak)
            assertNull(repaired.nextEligibleAt)
            assertEquals("import-2", repaired.acknowledgedImportId)

            // 有效导入后 load() 直接读盘：不再对账、不回退
            val callsAfterImport = importIdCalls.get()
            val reloaded = store.load()
            assertEquals(false, reloaded.needsReimport)
            assertEquals("import-2", reloaded.acknowledgedImportId)
            assertEquals("有效导入后 load() 不应再对账（不重复解密）", callsAfterImport, importIdCalls.get())

            // update() 也不能把 ack 回退
            val afterUpdate = store.update { it.copy(failStreak = 1) }
            assertEquals("import-2", afterUpdate.acknowledgedImportId)
            assertEquals(false, afterUpdate.needsReimport)
        }
    }

    @Test
    fun onCredentialImported_writeFails_leavesRecoveredFalse_soNextRecoverySelfHeals() {
        newFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scopes += scope
        val real = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
        // 预置「待重导入 + 有退避」的旧状态（直接写真实 DataStore，不经过失败包装）
        runBlocking {
            real.edit { prefs ->
                prefs[booleanPreferencesKey("needsReimport")] = true
                prefs[longPreferencesKey("failStreak")] = 2L
            }
        }
        currentImportId = "import-1"
        val store = ScheduleStateStore(
            dataStore = FailFirstUpdateDataStore(real),
            credentialImportId = {
                importIdCalls.incrementAndGet()
                currentImportId
            },
        )

        // 模拟导入落盘失败 / 被取消：异常必须上抛，且 recovered 保持 false
        assertThrows(IllegalStateException::class.java) {
            runBlocking { store.onCredentialImported("import-1") }
        }
        val callsAfterFailure = importIdCalls.get()

        // 下一次 load() 重新对账 → 自愈（不再卡到进程重启）
        val healed = runBlocking { store.load() }
        assertEquals(false, healed.needsReimport)
        assertEquals(0, healed.failStreak)
        assertEquals("import-1", healed.acknowledgedImportId)
        assertTrue("自愈必须重新走一次对账", importIdCalls.get() > callsAfterFailure)
    }

    @Test
    fun load_toleratesCorruptedTimestamps_asNull() = runBlocking {
        // R2：手改 / 旧版本 / 磁盘损坏写进非 Instant 字符串 → load() 不抛，四个时间字段按缺失处理
        newFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scopes += scope
        val dataStore = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
        dataStore.edit { prefs ->
            prefs[stringPreferencesKey("lastAttemptAt")] = "not-an-instant"
            prefs[stringPreferencesKey("lastSuccessAt")] = ""
            prefs[stringPreferencesKey("nextEligibleAt")] = "2026-13-45T99:99:99Z"
            prefs[stringPreferencesKey("nextAlarmAt")] = "垃圾时间戳"
        }
        val store = ScheduleStateStore(dataStore = dataStore, credentialImportId = { null })

        val loaded = store.load()

        assertNull(loaded.lastAttemptAt)
        assertNull(loaded.lastSuccessAt)
        assertNull(loaded.nextEligibleAt)
        assertNull(loaded.nextAlarmAt)
        // 其它字段仍按默认值可用（坏字段不拖垮整个状态机）
        assertEquals(0, loaded.failStreak)
        assertEquals(true, loaded.notificationsEnabled)
        assertEquals(true, loaded.quietHoursEnabled)
    }

    /** 第一次 `updateData` 抛异常，之后透传：模拟「导入落盘失败一次」。 */
    private class FailFirstUpdateDataStore(
        private val inner: DataStore<Preferences>,
    ) : DataStore<Preferences> {
        private val failuresLeft = AtomicInteger(1)

        override val data: Flow<Preferences> get() = inner.data

        override suspend fun updateData(
            transform: suspend (t: Preferences) -> Preferences,
        ): Preferences {
            if (failuresLeft.getAndDecrement() > 0) throw IllegalStateException("模拟导入落盘失败")
            return inner.updateData(transform)
        }
    }
}
