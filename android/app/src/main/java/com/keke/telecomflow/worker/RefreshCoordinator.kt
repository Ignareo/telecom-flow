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
) {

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

    /** 唯一出网点：Worker / 手动路径都走这里；入参 trigger 来自 Worker inputData。 */
    suspend fun runOnce(trigger: Trigger): RunReport {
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

        val report: RunReport = when (val outcome = api.query(cred, now)) {
            is ApiOutcome.Success -> handleSuccess(cred, outcome, now)
            ApiOutcome.AuthX201, ApiOutcome.AuthX110 -> {
                handleAuthInvalid()
                RunReport.Failed("token 失效，需要重新导入")
            }
            is ApiOutcome.HttpError -> handleFailure(now, outcome.message)
            is ApiOutcome.ParseError -> handleFailure(now, outcome.message)
        }

        rescheduleAlarm()   // 成功或失败都先落 ScheduleState，再重算 alarm
        return report
    }

    private suspend fun handleSuccess(
        credential: AuthCredential,
        outcome: ApiOutcome.Success,
        now: Instant,
    ): RunReport {
        val summary = FlowParser.parse(outcome.payload, credential.phone, now)
            ?: return handleFailure(now, "响应结构不完整（缺 responseData.data）")

        // 写序 ②：先 lastSuccessAt（调度真源），后 FlowSummary.fetchedAt（UI 镜像）；禁止反向
        scheduleStore.update { onSuccess(now, it) }
        writeSummary(summary)

        // 快照按 first-of-day / 跨月 / 套餐变更规则落盘；缺必需数据不写（§3.6）
        buildSnapshot(summary, now)?.let { snapshot -> recordSnapshot(snapshot) }

        notifier.update(
            summary = summary,
            enabled = scheduleStore.load().notificationsEnabled,
            now = clock.now(),
        )
        updateWidgets()   // 组件刷新唯一触发点：成功路径末尾（§6.6）
        return RunReport.Success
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
     */
    private suspend fun handleAuthInvalid() {
        scheduleStore.update { it.copy(needsReimport = true, nextEligibleAt = null) }

        val current = scheduleStore.load()
        if (!current.reimportPrompted) {
            if (current.notificationsEnabled) {
                notifier.showReimportEntry()   // 通知关 / 权限被拒 → 首页横幅降级（PLAN §7.6）
            }
            // 去重真源：展示之后才置位，避免「展示了但没置位」重复提示
            scheduleStore.update { it.copy(reimportPrompted = true) }
        }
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
