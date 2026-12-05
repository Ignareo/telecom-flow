package com.keke.telecomflow.data

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.ScheduleState
import com.keke.telecomflow.data.model.resetAfterCorruption
import com.keke.telecomflow.data.model.resetAfterImport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

interface ScheduleStateRepository {
    suspend fun load(): ScheduleState
    suspend fun update(transform: (ScheduleState) -> ScheduleState): ScheduleState
    suspend fun recoverIfNeeded(): ScheduleState

    /** Keystore 解密失败时的复位；不走恢复互斥锁，见类注释。返回复位后的状态便于调用方断言。 */
    suspend fun markAuthCorrupted(): ScheduleState

    /**
     * 有效导入后的复位与 ack（PLAN §5.5 第 3 步 / §8）。
     *
     * 默认实现只是普通 [update]，供测试替身（`CoordinatorFlowTest` 的假 store）零改动实现；
     * 真实实现见 [ScheduleStateStore.onCredentialImported]，额外负责让进程内恢复短路标志失效。
     */
    suspend fun onCredentialImported(importId: String): ScheduleState =
        update { it.resetAfterImport(importId) }
}

/**
 * 调度状态唯一读写点（PLAN §7.8）。
 *
 * 启动恢复是**权威兜底**：`load()` 内部先跑同一个幂等恢复，因此后台 alarm / Worker
 * 即使从不启动 Activity 也能完成恢复（N12）。恢复本体由一个进程内 Mutex 串行 + 原子标志短路。
 *
 * `markAuthCorrupted()` 刻意绕过该 Mutex：它由 AuthStore.read() 的损坏分支回调，
 * 而 read() 本身可能正被 recoverIfNeeded() 调用，走同一把锁会自锁。它只做一次
 * DataStore 事务（DataStore 自带串行化），语义与恢复一致。
 *
 * 锁序：`recoveryMutex` → `AuthStore.mutex`（`credentialImportId()` 内部取后者）；
 * 反向路径不存在（[markAuthCorrupted] 不取 `recoveryMutex`，[onCredentialImported]
 * 直接用入参 importId、不回调 `credentialImportId()`），因此不会成环。
 */
class ScheduleStateStore(
    private val dataStore: DataStore<Preferences>,
    private val credentialImportId: suspend () -> String?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ScheduleStateRepository {

    private val recoveryMutex = Mutex()
    private val recovered = AtomicBoolean(false)

    /** UI 只读流：不参与闸门判定，仅渲染。 */
    val state: Flow<ScheduleState> = dataStore.data.map { read(it) }

    override suspend fun load(): ScheduleState = withContext(io) {
        recoverIfNeeded()
        read()
    }

    override suspend fun recoverIfNeeded(): ScheduleState = withContext(io) {
        if (recovered.get()) return@withContext read()
        recoveryMutex.withLock {
            if (!recovered.get()) {
                val importId = credentialImportId()
                // F5：短路必须发生在「拿到 importId 之后」，否则首次调用若拿不到凭据（冷启动竞态）
                // 会把 recovered 置真，后续真正导入的复位就永远不跑了
                if (importId != null) {
                    dataStore.edit { prefs ->
                        val current = read(prefs)
                        if (current.acknowledgedImportId != importId) {
                            // 「有效导入后复位」（PLAN §8）：不做任何时间戳比较
                            write(prefs, current.resetAfterImport(importId))
                        }
                    }
                    recovered.set(true)
                }
            }
        }
        read()
    }

    override suspend fun update(transform: (ScheduleState) -> ScheduleState): ScheduleState = withContext(io) {
        recoverIfNeeded()
        var next: ScheduleState? = null
        dataStore.edit { prefs ->
            val value = transform(read(prefs))
            write(prefs, value)
            next = value
        }
        next ?: read()
    }

    /**
     * 有效导入后的复位与 ack（PLAN §5.5 第 3 步 / §8），**导入收尾的权威写点**。
     *
     * 语义：先让进程内短路标志失效 → 原子落盘 `resetAfterImport(importId)`（含 ack）→ 置真。
     *
     * 为什么必须让标志失效：`recoverIfNeeded()` 的 `recovered` 是进程内一次性短路。
     * 导入时若 auth 已换成新 importId 而这里的复位没跑成（页面 scope 被取消 / 落盘失败），
     * 标志仍是 true，本进程内后续所有 `load()` / `recoverIfNeeded()` 都不再对账，
     * `needsReimport` 会一直卡到进程重启。先失效 + 成功后才置真，保证：
     *
     * - 落盘成功：后续 `load()` 直接读盘，不再重复解密/重复复位（N12 短路语义不变）；
     * - 落盘失败或取消：`recovered` 保持 false，下一次 `load()` / `recoverIfNeeded()`
     *   会重新对账并自愈；异常照常上抛，让调用方把「导入失败」显示出来。
     *
     * 持 `recoveryMutex` 是为了与并发的 `recoverIfNeeded()` 串行，避免恢复线程拿着旧
     * importId 把刚落盘的新 ack 覆盖回旧值。锁序见类注释；这里不调 `credentialImportId()`。
     */
    override suspend fun onCredentialImported(importId: String): ScheduleState = withContext(io) {
        recoveryMutex.withLock {
            recovered.set(false)
            var next: ScheduleState? = null
            dataStore.edit { prefs ->
                val value = read(prefs).resetAfterImport(importId)
                write(prefs, value)
                next = value
            }
            recovered.set(true)
            next ?: read()
        }
    }

    override suspend fun markAuthCorrupted(): ScheduleState = withContext(io) {
        var next: ScheduleState? = null
        dataStore.edit { prefs ->
            val value = read(prefs).resetAfterCorruption()
            write(prefs, value)
            next = value
        }
        next ?: read()
    }

    private suspend fun read(): ScheduleState = read(dataStore.data.first())

    private fun read(prefs: Preferences): ScheduleState = ScheduleState(
        lastAttemptAt = safeParseInstant(prefs[KEY_LAST_ATTEMPT]),
        lastSuccessAt = safeParseInstant(prefs[KEY_LAST_SUCCESS]),
        failStreak = prefs[KEY_FAIL_STREAK]?.toInt() ?: 0,
        baseInterval = Duration.ofMinutes(prefs[KEY_BASE_INTERVAL_MIN] ?: Consts.DEFAULT_INTERVAL_MINUTES),
        nextEligibleAt = safeParseInstant(prefs[KEY_NEXT_ELIGIBLE]),
        needsReimport = prefs[KEY_NEEDS_REIMPORT] ?: false,
        reimportPrompted = prefs[KEY_REIMPORT_PROMPTED] ?: false,
        nextAlarmAt = safeParseInstant(prefs[KEY_NEXT_ALARM]),
        acknowledgedImportId = prefs[KEY_ACK_IMPORT_ID],
        quietHoursEnabled = prefs[KEY_QUIET_ENABLED] ?: true,
        notificationsEnabled = prefs[KEY_NOTIFY_ENABLED] ?: true,
        exactAlarmEnabled = prefs[KEY_EXACT_ENABLED] ?: false,
        notificationPermissionAsked = prefs[KEY_NOTIFY_PERMISSION_ASKED] ?: false,
        widgetOpacityPct = prefs[KEY_WIDGET_OPACITY_PCT]?.toInt() ?: Consts.WIDGET_DEFAULT_OPACITY_PCT,
        widgetShowToday = prefs[KEY_WIDGET_SHOW_TODAY] ?: true,
        widgetShowRefresh = prefs[KEY_WIDGET_SHOW_REFRESH] ?: true,
        reconcileEqualKb = prefs[KEY_RECONCILE_EQUAL_KB] ?: Consts.RECONCILE_EQUAL_KB,
    )

    /** 坏时间戳（手改 / 旧版本 / 磁盘损坏）按「缺失」处理：返回 null，不让整个状态机崩在解析上。 */
    private fun safeParseInstant(raw: String?): Instant? {
        if (raw == null) return null
        return runCatching { Instant.parse(raw) }
            .onFailure { Log.w(TAG, "时间戳损坏，按缺失处理：$raw") }
            .getOrNull()
    }

    private fun write(prefs: MutablePreferences, state: ScheduleState) {
        // DataStore 的 Preferences 不接受 null 赋值：null 语义 = 移除该键
        prefs.putOrRemove(KEY_LAST_ATTEMPT, state.lastAttemptAt?.toString())
        prefs.putOrRemove(KEY_LAST_SUCCESS, state.lastSuccessAt?.toString())
        prefs[KEY_FAIL_STREAK] = state.failStreak.toLong()
        prefs[KEY_BASE_INTERVAL_MIN] = state.baseInterval.toMinutes()
        prefs.putOrRemove(KEY_NEXT_ELIGIBLE, state.nextEligibleAt?.toString())
        prefs[KEY_NEEDS_REIMPORT] = state.needsReimport
        prefs[KEY_REIMPORT_PROMPTED] = state.reimportPrompted
        prefs.putOrRemove(KEY_NEXT_ALARM, state.nextAlarmAt?.toString())
        prefs.putOrRemove(KEY_ACK_IMPORT_ID, state.acknowledgedImportId)
        prefs[KEY_QUIET_ENABLED] = state.quietHoursEnabled
        prefs[KEY_NOTIFY_ENABLED] = state.notificationsEnabled
        prefs[KEY_EXACT_ENABLED] = state.exactAlarmEnabled
        prefs[KEY_NOTIFY_PERMISSION_ASKED] = state.notificationPermissionAsked
        prefs[KEY_WIDGET_OPACITY_PCT] = state.widgetOpacityPct.toLong()
        prefs[KEY_WIDGET_SHOW_TODAY] = state.widgetShowToday
        prefs[KEY_WIDGET_SHOW_REFRESH] = state.widgetShowRefresh
        prefs[KEY_RECONCILE_EQUAL_KB] = state.reconcileEqualKb
    }

    private fun MutablePreferences.putOrRemove(key: Preferences.Key<String>, value: String?) {
        if (value == null) remove(key) else this[key] = value
    }

    private companion object {
        const val TAG = "ScheduleStateStore"
        val KEY_LAST_ATTEMPT = stringPreferencesKey("lastAttemptAt")
        val KEY_LAST_SUCCESS = stringPreferencesKey("lastSuccessAt")
        val KEY_FAIL_STREAK = longPreferencesKey("failStreak")
        val KEY_BASE_INTERVAL_MIN = longPreferencesKey("baseIntervalMinutes")
        val KEY_NEXT_ELIGIBLE = stringPreferencesKey("nextEligibleAt")
        val KEY_NEEDS_REIMPORT = booleanPreferencesKey("needsReimport")
        val KEY_REIMPORT_PROMPTED = booleanPreferencesKey("reimportPrompted")
        val KEY_NEXT_ALARM = stringPreferencesKey("nextAlarmAt")
        val KEY_ACK_IMPORT_ID = stringPreferencesKey("acknowledgedImportId")
        val KEY_QUIET_ENABLED = booleanPreferencesKey("quietHoursEnabled")
        val KEY_NOTIFY_ENABLED = booleanPreferencesKey("notificationsEnabled")
        val KEY_EXACT_ENABLED = booleanPreferencesKey("exactAlarmEnabled")
        val KEY_NOTIFY_PERMISSION_ASKED = booleanPreferencesKey("notificationPermissionAsked")
        val KEY_WIDGET_OPACITY_PCT = longPreferencesKey("widgetOpacityPct")
        val KEY_WIDGET_SHOW_TODAY = booleanPreferencesKey("widgetShowToday")
        val KEY_WIDGET_SHOW_REFRESH = booleanPreferencesKey("widgetShowRefresh")
        val KEY_RECONCILE_EQUAL_KB = longPreferencesKey("reconcileEqualKb")
    }
}
