package com.keke.telecomflow.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.keke.telecomflow.AppGraph
import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.data.SnapshotRules
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.data.model.ScheduleState
import com.keke.telecomflow.plan.PlanCalculator
import com.keke.telecomflow.plan.PlanStatus
import com.keke.telecomflow.worker.Reason
import com.keke.telecomflow.worker.RequestOutcome
import com.keke.telecomflow.worker.Trigger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant

/** 「xx 分钟前」与过期横幅的自更新周期：前台每 30 秒重读一次注入时钟。 */
private const val NOW_TICK_MILLIS: Long = 30_000L

/**
 * 首页（M3 起全量）：读 `AppGraph.flowSummary` + `AppGraph.scheduleStore.state`，手动刷新只入队。
 *
 * 顶部横幅（PLAN §7.6 / §9，条件出现）：token 失效、通知关闭、通知权限被拒、数据过期；
 * 主卡片：剩余通用流量 + 环形进度 + 「距月底 x天 · 日均可用 y」+ 状态标签（文字与颜色双通道）；
 * 计算口径全部来自 `PlanCalculator` / `PlanStatus`，本文件不重算偏差（P4）。
 * 时间读取一律走 `graph.clock.now()`，并每 30 秒 tick，回前台不依赖重建即可看到最新「xx 分钟前」。
 */
@Composable
fun HomeScreen(
    graph: AppGraph,
    summary: FlowSummary?,
    scheduleState: ScheduleState?,
    notificationGranted: Boolean,
    onGoImport: () -> Unit,
    onRequestNotificationSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    var now by remember { mutableStateOf(graph.clock.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(NOW_TICK_MILLIS)
            now = graph.clock.now()
        }
    }

    val fetchedAt = summary?.fetchedAt
    val staleAge = fetchedAt?.agoText(now)
    val dataStale = fetchedAt != null &&
        scheduleState != null &&
        now.isAfter(fetchedAt.plus(scheduleState.baseInterval.multipliedBy(2L)))

    val needsReimport = scheduleState?.needsReimport == true
    val showNotificationOff = scheduleState != null && !scheduleState.notificationsEnabled
    // ② 与 ③ 互斥：开关关 → 只提示「通知已关闭」；开关开但权限被拒 → 只提示「权限被拒」
    val showPermissionDenied =
        scheduleState != null && scheduleState.notificationsEnabled && !notificationGranted
    val showAnyBanner = needsReimport || showNotificationOff || showPermissionDenied || dataStale

    LazyColumn(
        modifier = modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showAnyBanner) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (needsReimport) {
                        Banner(
                            text = "token 已失效，需要重新导入",
                            actionLabel = "去导入",
                            onAction = onGoImport,
                        )
                    }
                    if (showNotificationOff) {
                        Banner(
                            text = "通知已关闭：定时刷新继续",
                            actionLabel = "去系统设置",
                            onAction = onRequestNotificationSettings,
                        )
                    }
                    if (showPermissionDenied) {
                        Banner(
                            text = "通知权限被拒：按「关」降级为「仅组件 + App 内」",
                            actionLabel = "去系统设置",
                            onAction = onRequestNotificationSettings,
                        )
                    }
                    if (dataStale) {
                        Banner(
                            text = "数据可能已过期（${staleAge ?: "—"}）",
                            actionLabel = null,
                            onAction = null,
                        )
                    }
                }
            }
        }

        item { MainCard(summary = summary, now = now) }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            try {
                                // MANUAL 只入队，不直连出网：闸门与写序由 RefreshCoordinator 唯一负责；
                                // 被闸门跳过时按原因给真实反馈，不再无条件提示「已提交」
                                message = refreshFeedback(graph.refreshCoordinator.request(Trigger.MANUAL))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                message = "刷新失败：${e.javaClass.simpleName}"
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text(if (busy) "刷新中…" else "立即刷新") }

                Button(onClick = onGoImport) { Text("导入 token") }
            }
        }

        message?.let { item { Text(it, style = MaterialTheme.typography.bodySmall) } }

        summary?.let { current ->
            item { PlanCard(graph = graph, summary = current, now = now) }
        }

        if (summary == null) {
            item {
                Text(
                    "还没有数据。点上面的「导入 token」粘贴电脑端 JSON，再回来点「立即刷新」。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            item { Text("流量包明细", style = MaterialTheme.typography.titleSmall) }
            // 稳定 key：带上 index 兜底，运营商若给两条完全同名字段也不会抛 duplicate key
            itemsIndexed(
                summary.items,
                key = { index, detail ->
                    "${detail.title}|${detail.leftTitle}|${detail.usedKb}|${detail.balanceKb}|$index"
                },
            ) { _, detail ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(detail.title, style = MaterialTheme.typography.titleSmall)
                        Text(detail.detailLine(), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

/**
 * 顶部横幅（PLAN §7.6 / §9）：信息 + 可选「一键跳系统设置」按钮；不静默申请、不反复弹窗。
 * 数据过期横幅只报信息，无按钮。
 */
@Composable
private fun Banner(text: String, actionLabel: String?, onAction: (() -> Unit)?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            if (actionLabel != null && onAction != null) {
                Button(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}

/**
 * 主卡片（PLAN §9 / §11.2）：剩余通用流量大字 + 环形进度 + 「距月底 x天 · 日均可用 y」+ 状态标签，
 * 以及余额原值 / 短信剩余 / 套餐总量 / 专用流量 / 欠费 / 专用语音 / 号码等原值行（F12）。
 *
 * 派生量（进度环 / 日均可用）在 `commonTotalKb` 为 `null` 或 `0` 时不画环、显示「—」（N5 / N10）；
 * 原值（剩余流量）按接口原样展示，`null` 显示「—」。颜色只是辅助，状态文字标签必须同时存在。
 * 所有格式化都走 `ui/Format.kt`，本组件不做数值格式化（PLAN §9）。
 */
@Composable
private fun MainCard(summary: FlowSummary?, now: Instant) {
    val daysInMonth = PlanCalculator.daysInMonth(now, CN_ZONE)
    val elapsed = PlanCalculator.elapsedDays(now, CN_ZONE)
    val remainDays = PlanCalculator.remainDays(elapsed, daysInMonth)
    val status = summary?.let { PlanStatus.evaluate(it, elapsed, daysInMonth) }
    val statusColor = Color(PlanCalculator.statusColorArgb(status).toInt())

    // 环形进度 = commonUsedKb / commonTotalKb（PLAN §9）；总量缺失或为 0 时派生量一律「—」（N5 / N10）。
    // 已超量时 PlanStatus.usagePct 按契约置 null，但环仍应画满，所以这里按原值直接派生。
    val progress = summary?.let { planSummary ->
        val total = planSummary.commonTotalKb
        val used = planSummary.commonUsedKb
        if (total != null && total > 0L && used != null) {
            (used.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
        } else {
            null
        }
    }
    val allowance = summary?.let { planSummary ->
        val total = planSummary.commonTotalKb
        if (total != null && total > 0L) {
            PlanCalculator.dailyAllowanceKb(planSummary, elapsed, daysInMonth)
        } else {
            null
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("剩余通用流量", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = if (summary == null) "尚无数据" else summary.commonBalanceKb.gbText(),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = PlanCalculator.statusLabel(status),
                        style = MaterialTheme.typography.titleMedium,
                        color = statusColor,
                    )
                }
                if (progress != null) {
                    ProgressRing(progress = progress, color = statusColor)
                } else {
                    Text("进度 —", style = MaterialTheme.typography.bodySmall)
                }
            }
            Text(
                text = "距月底 ${remainDays.toInt()}天 · ${PlanCalculator.allowanceLine(allowance)}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "已用 ${summary?.commonUsedKb.gbText()} / 更新时间 ${summary?.fetchedAt.agoText(now)}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "剩余通用语音 ${summary?.voiceGeneralBalanceMin.minuteText()} ／ 已用 ${summary?.voiceGeneralUsedMin.minuteText()}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "当前欠费 ${summary?.arrearYuan.yuanText()}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "账户余额 ${summary?.balanceYuan.yuanText()}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "短信剩余 ${summary?.smsLeft.smsText()}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "套餐总量 已用 ${summary?.totalAmountUsedKb.gbText()} / " +
                    "总量 ${summary?.totalAmountTotalKb.gbText()}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "专用流量 已用 ${summary?.specialUsedKb.gbText()} / " +
                    "剩余 ${summary?.specialBalanceKb.gbText()}",
                style = MaterialTheme.typography.bodyMedium,
            )
            summary?.voiceDedicatedBalanceMin?.let {
                Text("专用语音剩余 ${it.minuteText()}", style = MaterialTheme.typography.bodySmall)
            }
            summary?.let { Text("号码 ${it.phone}", style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/** 环形进度：轨道灰 + 按状态色画弧；进度 = `commonUsedKb / commonTotalKb`，调用方已 coerce 到 [0,1]。 */
@Composable
private fun ProgressRing(progress: Float, color: Color) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    Canvas(modifier = Modifier.size(96.dp)) {
        val strokeWidth = 10.dp.toPx()
        val inset = strokeWidth / 2f
        val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
        drawArc(
            color = trackColor,
            startAngle = -90f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
        )
        val sweep = 360f * progress.coerceIn(0f, 1f)
        if (sweep > 0f) {
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
            )
        }
    }
}

/**
 * 计算层卡片（M4）：等级只用 `PlanStatus.evaluate` 的返回值，文案与颜色都来自 `PlanCalculator`，
 * 本组件不重算偏差（PLAN §11 / P4）。任何输入为 null 时显示「—」，不显示 NaN。
 * 日均可用已由主卡片展示，本卡不再重复，只保留用量/预测/趋势。
 */
@Composable
private fun PlanCard(graph: AppGraph, summary: FlowSummary, now: Instant) {
    val snapshots by graph.snapshotStore.snapshots.collectAsState(initial = emptyList())
    val daysInMonth = PlanCalculator.daysInMonth(now, CN_ZONE)
    val elapsed = PlanCalculator.elapsedDays(now, CN_ZONE)
    val status = PlanStatus.evaluate(summary, elapsed, daysInMonth)
    val allowance = PlanCalculator.dailyAllowanceKb(summary, elapsed, daysInMonth)
    val forecast = PlanCalculator.forecastState(summary, elapsed, daysInMonth, now, CN_ZONE)
    val trend = SnapshotRules.trendWarning(snapshots, allowance)

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    PlanCalculator.statusLabel(status),
                    style = MaterialTheme.typography.titleMedium,
                    color = Color(PlanCalculator.statusColorArgb(status).toInt()),
                )
                Text(
                    PlanCalculator.usageLine(summary, status),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(PlanCalculator.forecastText(forecast), style = MaterialTheme.typography.bodyMedium)
            Text(PlanCalculator.trendText(trend.level), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * 手动刷新的真实反馈：`RefreshCoordinator.request` 只反映入队初判，被闸门跳过时按原因回报，
 * 不再无条件提示「已提交」（M5）。
 */
private fun refreshFeedback(outcome: RequestOutcome): String = when (outcome) {
    RequestOutcome.Accepted -> "已提交刷新（结果到达后本页自动更新）"
    is RequestOutcome.Skipped -> when (outcome.reason) {
        Reason.DEBOUNCED -> "刚刚已刷新过，30 秒内不重复请求"
        Reason.OFFLINE -> "当前离线，刷新已跳过"
        Reason.NEEDS_REIMPORT -> "token 已失效，请先重新导入"
        else -> "刷新已跳过（${outcome.reason.name}）"
    }
}
