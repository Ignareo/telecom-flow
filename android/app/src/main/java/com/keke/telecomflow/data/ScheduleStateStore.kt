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
    }
}
