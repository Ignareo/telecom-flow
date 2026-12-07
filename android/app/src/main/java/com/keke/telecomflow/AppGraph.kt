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
import com.keke.telecomflow.data.LocalDailyUsageStore
import com.keke.telecomflow.data.LocalUsageStore
import com.keke.telecomflow.data.ScheduleStateStore
import com.keke.telecomflow.data.SnapshotStore
import com.keke.telecomflow.data.TodayLocalGapStore
import com.keke.telecomflow.data.authDataStore
import com.keke.telecomflow.data.dailyDataStore
import com.keke.telecomflow.data.flowDataStore
import com.keke.telecomflow.data.scheduleDataStore
import com.keke.telecomflow.data.model.AuthCredential
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.local.LocalUsageSampler
import com.keke.telecomflow.local.NsmLocalUsageSampler
import com.keke.telecomflow.local.recordTodayGapQuietly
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
import java.time.Instant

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

    /** 本机用量采样（PLAN §8）：纯本地 nsm 读，零出网；`now` 由 [clock] 注入。 */
    val localUsageSampler: LocalUsageSampler = NsmLocalUsageSampler(appContext, clock)

    /** 本机用量落盘：复用 `dailyDataStore`（键 `local_usage_v1`），不新增第 5 个 preferences_pb。 */
    val localUsageStore: LocalUsageStore = LocalUsageStore(appContext.dailyDataStore)

    /** 本机每日用量（折线图回填）：键 `local_usage_daily_v1`，同样复用 `dailyDataStore`，不写 snapshotStore。 */
    val localDailyUsageStore: LocalDailyUsageStore = LocalDailyUsageStore(appContext.dailyDataStore)

    /** 「今天已用」补量段：键 `local_today_gap_v1`，同一个 `dailyDataStore`，不新增 preferences_pb。 */
    val todayGapStore: TodayLocalGapStore = TodayLocalGapStore(appContext.dailyDataStore)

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
            recordLocalUsage = { now ->
                // 采样失败（含未授权 / 超时）一律吞掉：本机读数不属于 RunReport 的成功语义（N15）
                val snapshot = runCatching { localUsageSampler.sample(now) }.getOrNull()
                if (snapshot != null) {
                    localUsageStore.record(snapshot)
                }
                // 折线图回填：逐日聚合单独落键；空 map（无覆盖 / 失败）不覆盖已存历史
                val daily = runCatching { localUsageSampler.sampleDaily(now) }.getOrDefault(emptyMap())
                if (daily.isNotEmpty()) {
                    localDailyUsageStore.record(daily, now)
                }
                // 补量段（`local_today_gap_v1`）：只在「本日首条快照」上采一次，同日零写零 binder；
                // 自身异常边界与 recordLocalUsageQuietly 同构（CancellationException 上抛，其余只记日志）
                appendTodayGapQuietly(now)
            },
        )
    }

    /**
     * 写序④ 的补量段接线：只做依赖读取 + 转发，判据与落盘**唯一实现**在
     * `local/TodayLocalGap.kt:recordTodayGapQuietly`（纯可测，不依赖 `Context`）。
     *
     * 不新增写点优先级、不改任何写序：异常在转发函数内部收口，`RunReport` 不受影响（N15）。
     */
    private suspend fun appendTodayGapQuietly(now: Instant) {
        recordTodayGapQuietly(
            now = now,
            readSnapshots = { snapshotStore.read() },
            readStored = { todayGapStore.read() },
            sampleToday = { endExclusive -> localUsageSampler.sampleToday(now, endExclusive) },
            record = { gap -> todayGapStore.record(gap) },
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

    /** 对账「视为一致」阈值（30/50/100MB）：只落 ScheduleState，首页与设置页随 Flow 重组。 */
    suspend fun setReconcileEqualKb(kb: Long) {
        scheduleStore.update { it.copy(reconcileEqualKb = kb.coerceAtLeast(0L)) }
    }

    suspend fun setExactAlarm(enabled: Boolean) {
        scheduleStore.update { it.copy(exactAlarmEnabled = enabled) }
        alarmScheduler.scheduleQuietly()
    }

    // ---- 小组件外观设置（PLAN §9 v2.0）：落 ScheduleState 镜像后立即重绘组件，调度与 alarm 不受影响 ----

    /** 卡片底色不透明度（0–100）；只作用于底色，文字与图标恒全不透明。 */
    suspend fun setWidgetOpacity(pct: Int) {
        scheduleStore.update { it.copy(widgetOpacityPct = pct.coerceIn(0, 100)) }
        widgetUpdater.updateAll()
    }

    /** 双列布局的「今日已用」列开关；关 → 组件退回单值布局。 */
    suspend fun setWidgetShowToday(enabled: Boolean) {
        scheduleStore.update { it.copy(widgetShowToday = enabled) }
        widgetUpdater.updateAll()
    }

    /** 右上刷新图标开关；关 → 信息区即组件全部可点区域。 */
    suspend fun setWidgetShowRefresh(enabled: Boolean) {
        scheduleStore.update { it.copy(widgetShowRefresh = enabled) }
        widgetUpdater.updateAll()
    }
}
