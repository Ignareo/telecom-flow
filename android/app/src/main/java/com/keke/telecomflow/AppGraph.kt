package com.keke.telecomflow

import android.content.Context
import android.util.Log
import com.keke.telecomflow.alarm.AlarmScheduler
import com.keke.telecomflow.core.AppClock
import com.keke.telecomflow.core.NetworkState
import com.keke.telecomflow.core.SystemAppClock
import com.keke.telecomflow.data.AuthStore
import com.keke.telecomflow.data.FlowParser
import com.keke.telecomflow.data.FlowStore
import com.keke.telecomflow.data.ScheduleStateStore
import com.keke.telecomflow.data.authDataStore
import com.keke.telecomflow.data.flowDataStore
import com.keke.telecomflow.data.scheduleDataStore
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.net.ApiOutcome
import com.keke.telecomflow.net.OkHttpTelecomApi
import com.keke.telecomflow.net.TelecomApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow

/**
 * 手写容器：全部单例在这里装配，无 DI 框架（体积与可读性优先）。
 *
 * M1 只装配「导入 + 单次查询 + 首页展示」所需的部件；`scheduleStore` / `alarmScheduler` /
 * `RefreshCoordinator` / `notifier` / `widgetUpdater` 由 M2 按 §6.1 全文补入，
 * 那时本文件的 `refreshOnce()` 也整体替换为 `RefreshCoordinator.request(...)`。
 */
class AppGraph(context: Context) {

    private val appContext: Context = context.applicationContext

    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val clock: AppClock = SystemAppClock
    val networkState: NetworkState = NetworkState(appContext)
    val flowStore: FlowStore = FlowStore(appContext.flowDataStore)
    val api: TelecomApi = OkHttpTelecomApi()

    val authStore: AuthStore by lazy {
        AuthStore(
            appContext.authDataStore,
            onCorrupted = {
                Log.w("AppGraph", "凭据损坏已清除，标记 needsReimport")
                scheduleStore.markAuthCorrupted()
            },
        )
    }

    /** 调度状态：M2 起由闸门/调度链共享；`load()` 内部即完成幂等启动恢复（N12）。 */
    val scheduleStore: ScheduleStateStore by lazy {
        ScheduleStateStore(
            dataStore = appContext.scheduleDataStore,
            credentialImportId = { authStore.read()?.importId },
        )
    }

    /** 唯一 alarm 出口（§5.2）：receiver / Worker / 设置页改间隔都只走它。 */
    val alarmScheduler: AlarmScheduler by lazy { AlarmScheduler(appContext, scheduleStore, clock) }

    val flowSummary: Flow<FlowSummary?> get() = flowStore.summary

    /** M1 的单次查询：过网络快照 → 请求 → 解析 → 落盘；M2 换成 RefreshCoordinator 的闸门路径。 */
    suspend fun refreshOnce(): RefreshOutcome {
        if (!networkState.isOnline()) return RefreshOutcome.Offline
        val credential = authStore.read() ?: return RefreshOutcome.NeedsReimport
        return when (val outcome = api.query(credential, clock.now())) {
            is ApiOutcome.Success -> {
                val summary = FlowParser.parse(outcome.payload, credential.phone, clock.now())
                if (summary == null) {
                    RefreshOutcome.Failed("响应结构不完整（缺 responseData.data）")
                } else {
                    flowStore.write(summary)
                    RefreshOutcome.Success(summary)
                }
            }
            ApiOutcome.AuthX201, ApiOutcome.AuthX110 -> RefreshOutcome.NeedsReimport
            is ApiOutcome.HttpError -> RefreshOutcome.Failed(outcome.message)
            is ApiOutcome.ParseError -> RefreshOutcome.Failed(outcome.message)
        }
    }
}

sealed interface RefreshOutcome {
    data class Success(val summary: FlowSummary) : RefreshOutcome
    data object NeedsReimport : RefreshOutcome
    data object Offline : RefreshOutcome
    data class Failed(val message: String) : RefreshOutcome
}
