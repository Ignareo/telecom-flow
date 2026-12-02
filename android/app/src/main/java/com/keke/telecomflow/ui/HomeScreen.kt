package com.keke.telecomflow.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.keke.telecomflow.AppGraph
import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.data.SnapshotRules
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.plan.PlanCalculator
import com.keke.telecomflow.plan.PlanStatus
import com.keke.telecomflow.worker.Trigger
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * 首页（M1 版）：只读 `flow.flow` 与一次手动刷新。
 *
 * 计算层（日均可用 / 月底预测 / 状态色 / 趋势）属 M4，落地后本页把
 * 「剩余通用流量」块换成分级卡片，不改本文件的取数路径（`AppGraph.flowSummary`）。
 */
@Composable
fun HomeScreen(
    graph: AppGraph,
    summary: FlowSummary?,
    onGoImport: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("剩余通用流量", style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = if (summary == null) "尚无数据" else summary.commonBalanceKb.gbText(),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "已用 ${summary?.commonUsedKb.gbText()} / 更新时间 ${summary?.fetchedAt.agoText(Instant.now())}",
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
                    summary?.voiceDedicatedBalanceMin?.let {
                        Text("专用语音剩余 ${it.minuteText()}", style = MaterialTheme.typography.bodySmall)
                    }
                    summary?.let { Text("号码 ${it.phone}", style = MaterialTheme.typography.bodySmall) }
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            // MANUAL 只入队，不直连出网：闸门与写序由 RefreshCoordinator 唯一负责
                            graph.refreshCoordinator.request(Trigger.MANUAL)
                            message = "已提交刷新（结果到达后本页自动更新）"
                            busy = false
                        }
                    },
                ) { Text(if (busy) "刷新中…" else "立即刷新") }

                Button(onClick = onGoImport) { Text("导入 token") }
            }
        }

        message?.let { item { Text(it, style = MaterialTheme.typography.bodySmall) } }

        summary?.let { current ->
            item { PlanCard(graph = graph, summary = current) }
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
            items(summary.items) { detail ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(detail.title, style = MaterialTheme.typography.titleSmall)
                        Text(
                            "${detail.leftTitle.ifBlank { "—" }} ${detail.leftTitleHh.orEmpty()} ／ " +
                                "${detail.rightTitle.ifBlank { "—" }} ${detail.rightTitleHh.orEmpty()}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 计算层卡片（M4）：等级只用 `PlanStatus.evaluate` 的返回值，文案与颜色都来自 `PlanCalculator`，
 * 本组件不重算偏差（PLAN §11 / P4）。任何输入为 null 时显示「—」，不显示 NaN。
 */
@Composable
private fun PlanCard(graph: AppGraph, summary: FlowSummary) {
    val snapshots by graph.snapshotStore.snapshots.collectAsState(initial = emptyList())
    val now = Instant.now()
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
                Text(PlanCalculator.statusLabel(status), style = MaterialTheme.typography.titleMedium)
                Text(
                    PlanCalculator.usageLine(summary, status),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(PlanCalculator.allowanceLine(allowance), style = MaterialTheme.typography.bodyMedium)
            Text(PlanCalculator.forecastText(forecast), style = MaterialTheme.typography.bodyMedium)
            Text(PlanCalculator.trendText(trend.level), style = MaterialTheme.typography.bodySmall)
        }
    }
}
