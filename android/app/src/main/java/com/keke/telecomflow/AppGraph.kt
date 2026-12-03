package com.keke.telecomflow

import android.content.Context
import android.util.Log
import com.keke.telecomflow.alarm.AlarmScheduler
import com.keke.telecomflow.cache.RawCache
import com.keke.telecomflow.core.AppClock
import com.keke.telecomflow.core.NetworkState
import com.keke.telecomflow.core.SystemAppClock
import com.keke.telecomflow.data.AuthStore
import com.keke.telecomflow.data.FlowStore
import com.keke.telecomflow.data.ScheduleStateStore
import com.keke.telecomflow.data.SnapshotStore
import com.keke.telecomflow.data.authDataStore
import com.keke.telecomflow.data.dailyDataStore
import com.keke.telecomflow.data.flowDataStore
import com.keke.telecomflow.data.scheduleDataStore
import com.keke.telecomflow.data.model.AuthCredential
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.net.NetworkMonitor
import com.keke.telecomflow.net.OkHttpTelecomApi
import com.keke.telecomflow.widget.WidgetUpdater
import com.keke.telecomflow.net.TelecomApi
import com.keke.telecomflow.notify.OngoingNotifier
import com.keke.telecomflow.notify.RefreshNotifier
import com.keke.telecomflow.worker.RefreshCoordinator
import com.keke.telecomflow.worker.WorkEnqueuer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Duration

/**
 * 手写容器：全部单例在这里装配，无 DI 框架（体积与可读性优先）。
 *
 * M2 起出网只有一个入口：[refreshCoordinator]（`request` 初判入队 / `runOnce` 权威出网）。
 * receiver、Worker、UI 手动刷新都只碰它，禁止再出现「receiver 直连 api」的路径（F1）。
 * 计算层（[snapshotStore] / 日均与预测）与小组件（[widgetUpdater]）自 M3/M4 起已在这里装配；
 * debug 原始响应旁路见 [rawCache]（release/releaseLike 由 BuildConfig 关闭）。
 */
class AppGraph(context: Context) {

    private val appContext: Context = context.applicationContext

    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val clock: AppClock = SystemAppClock
    val networkState: NetworkState = NetworkState(appContext)
    val flowStore: FlowStore = FlowStore(appContext.flowDataStore)
    /** 31 条日快照（M4）：first-of-day / 跨月 / 套餐变更规则都在 `SnapshotRules`。 */
    val snapshotStore: SnapshotStore = SnapshotStore(appContext.dailyDataStore)
    /** 小组件刷新出口（M3）：只读 FlowSummary 缓存。 */
    val widgetUpdater: WidgetUpdater = WidgetUpdater(appContext)

    /** debug 原始响应旁路（PLAN §8 / §16.1 / §16.3 / N6）：release/releaseLike 关闭，不参与渲染。 */
    val rawCache: RawCache = RawCache(File(appContext.cacheDir, "last_raw.json"), BuildConfig.RAW_CACHE_ENABLED)
    val api: TelecomApi = OkHttpTelecomApi(rawCache = rawCache)
    val notifier: RefreshNotifier = OngoingNotifier(appContext)
    val workEnqueuer: WorkEnqueuer = WorkEnqueuer(appContext)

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

    /** 唯一出网点（§5.4）：闸门 + 三条写序都在它内部。 */
    val refreshCoordinator: RefreshCoordinator by lazy {
        RefreshCoordinator(
            credentials = authStore,
            scheduleStore = scheduleStore,
            api = api,
            enqueuer = workEnqueuer,
            notifier = notifier,
            writeSummary = { summary: FlowSummary -> flowStore.write(summary) },
            recordSnapshot = { snapshot -> snapshotStore.record(snapshot) },
            updateWidgets = { widgetUpdater.updateAll() },
            rescheduleAlarm = { alarmScheduler.scheduleQuietly() },
            online = { networkState.isOnline() },
            clock = clock,
        )
    }

    /** 回连补刷（§4.5）：只在进程存活期间有效，进程被杀后由 alarm / periodic 兜底（S14）。 */
    val networkMonitor: NetworkMonitor by lazy {
        NetworkMonitor(appContext, scope, refreshCoordinator)
    }

    /**
     * 导入收尾唯一写点（PLAN §5.5 第 3 步）：写凭据 → 复位调度并 ack → 重排 alarm。
     *
     * - 写序与失败语义：任一步抛异常即中止后续写，异常上抛给调用方展示「导入失败」，
     *   不做成功收尾（清剪贴板 / 清输入框）。
     * - `NonCancellable`：调用方是页面级协程（`rememberCoroutineScope`），切 Tab / 页面销毁会取消。
     *   若中途被取消，会出现「auth 已落盘新 importId、schedule 未复位」的窗口，
     *   本进程内 `recovered` 已置真 → `needsReimport` 卡死到进程重启。写序不可中断。
     * - 两个 DataStore 没有跨库事务：auth 成功而 schedule 失败时，靠
     *   `ScheduleStateStore.onCredentialImported` 的失效语义或下一次启动恢复自愈。
     */
    suspend fun importCredential(credential: AuthCredential) {
        withContext(NonCancellable) {
            authStore.write(credential)
            scheduleStore.onCredentialImported(credential.importId)
            alarmScheduler.scheduleQuietly()
        }
    }

    val flowSummary: Flow<FlowSummary?> get() = flowStore.summary

    /** 设置页写点（§6.4）：先落 `ScheduleState`，再 `UPDATE` periodic，最后统一重算 alarm。 */
    suspend fun applyInterval(interval: Duration) {
        scheduleStore.update { it.copy(baseInterval = interval) }
        workEnqueuer.ensurePeriodic(interval)
        alarmScheduler.scheduleQuietly()
    }

    suspend fun setQuietHours(enabled: Boolean) {
        scheduleStore.update { it.copy(quietHoursEnabled = enabled) }
        alarmScheduler.scheduleQuietly()
    }

    /**
     * 通知开关只影响展示层（PLAN §7.6）：关 → 立即 cancel 且不重建；开 → 用现有 `FlowSummary`
     * 立刻恢复常驻通知，不必等下一次成功刷新。调度与 alarm 全程不受影响（N2）。
     */
    suspend fun setNotifications(enabled: Boolean) {
        scheduleStore.update { it.copy(notificationsEnabled = enabled) }
        if (enabled) {
            flowStore.read()?.let { summary ->
                notifier.update(summary, enabled = true, now = clock.now())
            }
        } else {
            notifier.cancel()
        }
    }

    suspend fun setExactAlarm(enabled: Boolean) {
        scheduleStore.update { it.copy(exactAlarmEnabled = enabled) }
        alarmScheduler.scheduleQuietly()
    }
}
