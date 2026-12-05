package com.keke.telecomflow.worker

import android.util.Log
import com.keke.telecomflow.core.AppClock
import com.keke.telecomflow.data.CredentialRepository
import com.keke.telecomflow.data.FlowParser
import com.keke.telecomflow.data.ScheduleStateRepository
import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.data.model.AuthCredential
import com.keke.telecomflow.data.model.DailySnapshot
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.data.model.ScheduleState
import com.keke.telecomflow.net.ApiOutcome
import com.keke.telecomflow.net.TelecomApi
import com.keke.telecomflow.notify.RefreshNotifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant

sealed interface RunReport {
    data object Success : RunReport
    data class Skipped(val reason: Reason) : RunReport
    data class Failed(val message: String) : RunReport
}

/**
 * 闸门唯一调用点 + 唯一出网点（F1 收口）。
 *
 * 写序（不可调换，PLAN §7.2 / §7.4 / §7.8）：
 * 1. 权威判定用**最新**凭据与状态，不沿用入队时的初判（S15）；
 * 2. `Verdict.Skip` 一律不写 `lastAttemptAt` / `lastSuccessAt` / `nextEligibleAt`
 *    （`NEEDS_REIMPORT` 例外：立即落 `needsReimport`，这是 PLAN §7.2 点名的落盘）；
 * 3. `Verdict.Run` → 同一个 `edit` 写 `lastAttemptAt = now` → 随后**直接 POST**，中间不再过闸；
 * 4. 成功 → 先写 `ScheduleState.lastSuccessAt`（调度真源）→ 再写 `FlowSummary.fetchedAt`（UI 镜像）；
 * 5. `X201` / `X110` → 不计数（`failStreak` 保持原值）、`nextEligibleAt` 置 null 退出退避、
 *    `reimportPrompted` 只在 false→true 时提示一次；处理 X201 本身不再推进 `lastAttemptAt`。
 *
 * 出网后的副作用（重排 alarm / 通知）用参数注入，单测可直接断言调用顺序。
 */
class RefreshCoordinator(
    private val credentials: CredentialRepository,
    private val scheduleStore: ScheduleStateRepository,
    private val api: TelecomApi,
    private val enqueuer: RefreshEnqueuer,
    private val notifier: RefreshNotifier,
    private val writeSummary: suspend (FlowSummary) -> Unit,
    /** 写日快照（M4）：缺必需字段时由 [buildSnapshot] 返回 null，调用方不写（§3.6）。 */
    private val recordSnapshot: suspend (DailySnapshot) -> Unit = {},
    /** 刷新全部小组件（M3）：只读缓存，组件自己不出网。 */
    private val updateWidgets: suspend () -> Unit = {},
    private val rescheduleAlarm: suspend () -> Unit,
    private val online: () -> Boolean,
    private val clock: AppClock,
    /**
     * 本机用量采样（写序第 ④ 步，PLAN §8）：只允许在成功路径调用；异常一律吞掉，
     * **不得**改变 [RunReport]（采样失败 ≠ 网络刷新失败，N15）。
     */
    private val recordLocalUsage: (suspend (Instant) -> Unit)? = null,
) {

    /**
     * 进程内串行闸（F1 补强）：两条 Work 链（ONCE / PERIODIC）各自都跑 RefreshWorker，
     * 可能同时进入 `runOnce` → 重复出网 / 状态交叉写。这里把整个出网事务串行化；
     * `request()` 不加锁（它只入队，必须保持快速拒绝）。
     */
    private val runMutex = Mutex()

    /**
     * 触发源入口：只做初判 + 入队（快速拒绝），权威判定在 [runOnce]。
     * 返回值让调用方区分「已入队」与「被跳过及原因」（见 [RequestOutcome]）。
     */
    suspend fun request(trigger: Trigger): RequestOutcome {
        val state = scheduleStore.load()
        val credential = credentials.read()
        val verdict = shouldRun(clock.now(), state, trigger, online(), credential != null)
        if (verdict is Verdict.Skip) {
            markReimportIfNeeded(verdict.reason, state)
            return RequestOutcome.Skipped(verdict.reason)
        }
        enqueuer.enqueueOnce(trigger)
        return RequestOutcome.Accepted
    }

    /**
     * 唯一出网点：Worker / 手动路径都走这里；入参 trigger 来自 Worker inputData。
     *
     * 重排 alarm 的唯一执行点（F7）：放在 `finally`，Run / 各 Skip / 异常都恰好重排一次（N9）。
     * Worker 侧不再额外 `scheduleQuietly()`，否则每轮会多一次 `AlarmManager.set*`
     * 与一次 `nextAlarmAt` 落盘。
     */
    suspend fun runOnce(trigger: Trigger): RunReport = runMutex.withLock {
        try {
            runOnceLocked(trigger)
        } finally {
            rescheduleAlarm()
        }
    }

    /**
     * [runOnce] 的临界区本体：写序与返回语义完全不变，只是被 [runMutex] 串行化。
     * 本函数**不**重排 alarm——重排由 [runOnce] 的 `finally` 统一收口。
     */
    private suspend fun runOnceLocked(trigger: Trigger): RunReport {
        val now = clock.now()
        val credential = credentials.read()
        val state = scheduleStore.load()
        val verdict = shouldRun(now, state, trigger, online(), credential != null)

        if (verdict is Verdict.Skip) {
            markReimportIfNeeded(verdict.reason, state)
            return RunReport.Skipped(verdict.reason)
        }

        val cred = credential ?: return RunReport.Skipped(Reason.NEEDS_REIMPORT)

        // 写序 ①：Run → 同一个 edit 写 lastAttemptAt；写完直接 POST，中间不再过闸（否则被自己的防抖锁死）
        scheduleStore.update { it.copy(lastAttemptAt = now) }

        return when (val outcome = api.query(cred, now)) {
            is ApiOutcome.Success -> handleSuccess(cred, outcome, now)
            ApiOutcome.AuthX201, ApiOutcome.AuthX110 -> {
                handleAuthInvalid()
                RunReport.Failed("token 失效，需要重新导入")
            }
            is ApiOutcome.HttpError -> handleFailure(now, outcome.message)
            is ApiOutcome.ParseError -> handleFailure(now, outcome.message)
        }
    }

    private suspend fun handleSuccess(
        credential: AuthCredential,
        outcome: ApiOutcome.Success,
        now: Instant,
    ): RunReport {
        val summary = FlowParser.parse(outcome.payload, credential.phone, now)
            ?: return handleFailure(now, "响应结构不完整（缺 responseData.data）")

        // 写序 ②：先 lastSuccessAt（调度真源），后 FlowSummary.fetchedAt（UI 镜像）；禁止反向
        // update 返回的新状态就是权威值，不再额外 load()（少一次 I/O，也避免读到别人刚写的中间态）
        val updated = scheduleStore.update { onSuccess(now, it) }
        writeSummary(summary)

        // 快照按 first-of-day / 跨月 / 套餐变更规则落盘；缺必需数据不写（§3.6）
        buildSnapshot(summary, now)?.let { snapshot -> recordSnapshot(snapshot) }

        // 写序 ④：本机用量采样（纯本地读，零出网）；异常只记日志，绝不改 RunReport（N15 / 契约格 X1）
        recordLocalUsageQuietly(now)

        notifier.update(
            summary = summary,
            enabled = updated.notificationsEnabled,
            now = clock.now(),
        )
        updateWidgets()   // 组件刷新唯一触发点：成功路径末尾（§6.6）
        return RunReport.Success
    }

    /**
     * 写序第 ④ 步的异常边界：采样失败只记日志，**不改** [RunReport]（N15）。
     * 协程取消照旧上抛，避免把取消吞成成功。
     */
    private suspend fun recordLocalUsageQuietly(now: Instant) {
        val record = recordLocalUsage ?: return
        try {
            record(now)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "本机用量采样失败：${error.message}")
        }
    }

    /** 快照必需字段齐才返回；任一为 null 返回 null（不用 0 代替，§3.6）。 */
    private fun buildSnapshot(summary: FlowSummary, now: Instant): DailySnapshot? {
        val used = summary.commonUsedKb ?: return null
        val balance = summary.commonBalanceKb ?: return null
        val totalUsed = summary.totalAmountUsedKb ?: return null
        return DailySnapshot(
            date = now.atZone(CN_ZONE).toLocalDate(),
            at = now,
            commonUsedKb = used,
            commonBalanceKb = balance,
            totalAmountUsedKb = totalUsed,
        )
    }

    /**
     * X201 / 服务端 X110：本次已合法出网（`lastAttemptAt` 保持 Gate 写入值，不回滚），
     * 但处理本身不再推进它；不计数、不退避、退出已有退避窗口，重导入入口只提示一次。
     *
     * 原子化：`needsReimport` / `nextEligibleAt` / `reimportPrompted` 在**同一个** update 里决定，
     * 通知在事务提交后按捕获值调用一次。transform 可能被 DataStore 重试，但捕获值每次都从
     * 最新状态重算，取值幂等（重试后若别人已置位，则不会重复提示）。
     */
    private suspend fun handleAuthInvalid() {
        var showEntry = false
        scheduleStore.update { current ->
            showEntry = !current.reimportPrompted && current.notificationsEnabled
            current.copy(needsReimport = true, nextEligibleAt = null, reimportPrompted = true)
        }
        // 通知关 / 权限被拒 → 首页横幅降级（PLAN §7.6）；无论开关如何，reimportPrompted 都已置位
        if (showEntry) notifier.showReimportEntry()
    }

    private suspend fun handleFailure(now: Instant, message: String): RunReport {
        Log.w(TAG, "在线失败：$message")
        scheduleStore.update { onOnlineFailure(now, it) }
        return RunReport.Failed(message)   // 保留上次 FlowSummary，不覆盖
    }

    /** 只有「判定到无 token」时立即落盘 needsReimport；其余 Skip 零写。 */
    private suspend fun markReimportIfNeeded(reason: Reason, state: ScheduleState) {
        if (reason == Reason.NEEDS_REIMPORT && !state.needsReimport) {
            scheduleStore.update { it.copy(needsReimport = true) }
        }
    }

    private companion object {
        const val TAG = "RefreshCoordinator"
    }
}
