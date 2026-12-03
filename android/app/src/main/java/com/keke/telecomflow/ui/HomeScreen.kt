package com.keke.telecomflow.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.keke.telecomflow.AppGraph
import com.keke.telecomflow.R
import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.data.DailyUsage
import com.keke.telecomflow.data.SnapshotRules
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.data.model.ScheduleState
import com.keke.telecomflow.plan.ForecastState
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

/** 折线图范围：近 7 日 / 本月（31 条快照缓冲即整个账期）。 */
private enum class ChartRange(val label: String, val days: Int) {
    WEEK("近 7 日", 7),
    MONTH("本月", 31),
}

/**
 * 首页（信息三层：读数 → 轨道 / 趋势 → 折叠区）。
 *
 * 顶部「今日已用」来自 [SnapshotRules.todayUsedKb]：接口只给月累计，没有 today 字段，
 * 因此口径是「当月累计 - 当天首条快照」，界面明确标注「自今日首次刷新起」，缺快照显示「—」，
 * 不用 0 兜底（PLAN §9 三态）。所有计算走 `PlanCalculator` / `SnapshotRules` 纯函数，
 * 所有格式化走 `ui/Format.kt`，本文件不重算偏差、不拼装数值单位。
 */
@Composable
fun HomeScreen(
    graph: AppGraph,
    darkTheme: Boolean,
    onToggleTheme: () -> Unit,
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

    val snapshots by graph.snapshotStore.snapshots.collectAsState(initial = emptyList())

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

    val daysInMonth = PlanCalculator.daysInMonth(now, CN_ZONE)
    val elapsed = PlanCalculator.elapsedDays(now, CN_ZONE)
    val status = summary?.let { PlanStatus.evaluate(it, elapsed, daysInMonth) }
    val forecast = summary?.let { PlanCalculator.forecastState(it, elapsed, daysInMonth, now, CN_ZONE) }

    LazyColumn(
        modifier = modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            // 顶栏（原型 .appbar）：左账期说明，右主题 + 刷新图标按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${now.atZone(CN_ZONE).monthValue} 月账期 · 通用流量",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(onClick = onToggleTheme) {
                        Icon(
                            painter = painterResource(
                                if (darkTheme) R.drawable.ic_theme_light else R.drawable.ic_theme_dark
                            ),
                            contentDescription = if (darkTheme) "切换到浅色主题" else "切换到深色主题",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(enabled = !busy, onClick = {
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
                    }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_refresh),
                            contentDescription = "立即刷新",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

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

        item {
            HeroCard(
                summary = summary,
                todayUsedKb = SnapshotRules.todayUsedKb(
                    snapshots = snapshots,
                    currentUsedKb = summary?.commonUsedKb,
                    today = now.atZone(CN_ZONE).toLocalDate(),
                ),
                status = status,
                now = now,
            )
        }

        item {
            TrendCard(
                graph = graph,
                summary = summary,
                todayUsedKb = SnapshotRules.todayUsedKb(
                    snapshots = snapshots,
                    currentUsedKb = summary?.commonUsedKb,
                    today = now.atZone(CN_ZONE).toLocalDate(),
                ),
                now = now,
            )
        }

        item { AlertLine(summary = summary, forecast = forecast, now = now) }

        message?.let { item { Text(it, style = MaterialTheme.typography.bodySmall) } }

        item { AccountFold(summary = summary) }

        if (summary == null) {
            item {
                Text(
                    "还没有数据。去底部「导入」页粘贴电脑端 JSON，再回来点右上角刷新。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            item { FlowPackageFold(summary = summary) }
        }
    }
}

/** 顶部横幅（PLAN §7.6 / §9）：信息 + 可选「一键跳系统设置」按钮；不静默申请、不反复弹窗。 */
@Composable
private fun Banner(text: String, actionLabel: String?, onAction: (() -> Unit)?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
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

/** 首屏读数（原型 .hero）：平面区块，无卡片容器。 */
@Composable
private fun HeroCard(summary: FlowSummary?, todayUsedKb: Long?, status: PlanStatus?, now: Instant) {
    val colors = MaterialTheme.colorScheme
    val daysInMonth = PlanCalculator.daysInMonth(now, CN_ZONE)
    val elapsed = PlanCalculator.elapsedDays(now, CN_ZONE)
    val allowance = summary?.let { PlanCalculator.dailyAllowanceKb(it, elapsed, daysInMonth) }
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("剩余通用流量", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        Text(
            text = if (summary == null) "尚无数据" else summary.commonBalanceKb.flowText(),
            style = MaterialTheme.typography.displayMedium,
            fontWeight = FontWeight.SemiBold,
            color = colors.primary,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = PlanCalculator.statusLabel(status),
                style = MaterialTheme.typography.titleMedium,
                color = Color(PlanCalculator.statusColorArgb(status).toInt()),
            )
            Text(
                text = " · 更新于 ${summary?.fetchedAt.agoText(now)}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "今天已用 ",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            Text(
                text = todayUsedKb.flowText(),
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.secondary,
            )
            Text(
                text = status?.usagePct.pctText(),
                style = MaterialTheme.typography.titleLarge,
                color = colors.primary,
                modifier = Modifier.weight(1f).padding(start = 12.dp),
                textAlign = TextAlign.End,
            )
        }
        Text(
            text = "自今日首次刷新起 · 接口仅提供月累计",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        Text(
            text = "本月共 ${summary?.commonTotalKb.flowText()} · ${PlanCalculator.allowanceLine(allowance)}",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
    }
}

/**
 * 每日用量折线图（原型 .trend）：顶部细线分隔的平面区块；点位来自 `SnapshotRules.dailyUsageKb`，
 * 断档日不产出点（图上缺口，不填 0）。纯自绘 Canvas，无新增依赖。
 */
@Composable
private fun TrendCard(
    graph: AppGraph,
    summary: FlowSummary?,
    todayUsedKb: Long?,
    now: Instant,
) {
    var range by remember { mutableStateOf(ChartRange.WEEK) }
    val snapshots by graph.snapshotStore.snapshots.collectAsState(initial = emptyList())
    val colors = MaterialTheme.colorScheme
    val daysInMonth = PlanCalculator.daysInMonth(now, CN_ZONE)
    val elapsed = PlanCalculator.elapsedDays(now, CN_ZONE)
    val allowance = summary?.let { PlanCalculator.dailyAllowanceKb(it, elapsed, daysInMonth) }
    val trend = SnapshotRules.trendWarning(snapshots, allowance)
    // 不满 7 日也出点：只要相邻快照有正差就画；不足 2 点才显示引导
    val usage = SnapshotRules.dailyUsageKb(snapshots, range.days)
    val averageKb = SnapshotRules.dailyAverageKb(snapshots, range.days)

    Column(modifier = Modifier.fillMaxWidth()) {
        HorizontalDivider()
        Column(
            modifier = Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("每日用量", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ChartRange.entries.forEach { entry ->
                        Text(
                            text = entry.label,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (range == entry) colors.primary else colors.onSurfaceVariant,
                            fontWeight = if (range == entry) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.clickable { range = entry },
                        )
                    }
                }
            }
            if (usage.isEmpty()) {
                Text(
                    text = "还没有每日用量点。多刷新几次，攒够两天的快照就能看到折线。",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            } else {
                // 本月视图按日期在账期中的位置定位（1 日在左端、月末在右端），
                // 近 7 日视图按点位等分定位；刻度与折线共用同一 x 公式。
                val xOf: (Int, DailyUsage) -> Float = { index, point ->
                    if (range == ChartRange.MONTH) {
                        ((point.date.dayOfMonth - 1).toFloat() / (daysInMonth - 1).toFloat()).coerceIn(0f, 1f)
                    } else {
                        (index + 0.5f) / usage.size.toFloat()
                    }
                }
                UsageChart(
                    points = usage,
                    xOf = xOf,
                    primary = colors.primary,
                    secondary = colors.secondary,
                    muted = colors.onSurfaceVariant,
                )
                ChartAxisLabels(
                    points = usage,
                    range = range,
                    daysInMonth = daysInMonth,
                    xOf = xOf,
                    color = colors.onSurfaceVariant,
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = when (range) {
                        ChartRange.WEEK -> "7 日均 ${averageKb.flowText()}"
                        ChartRange.MONTH -> "账期第 ${elapsed.toInt() + 1} 天 · 日均 ${averageKb.flowText()}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                Text("今天 ${todayUsedKb.flowText()}", style = MaterialTheme.typography.bodySmall)
            }
            Text(
                text = PlanCalculator.trendText(trend.level),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

/** 刻度文字与折线共用 xOf，避免日期与点位错位。 */
@Composable
private fun ChartAxisLabels(
    points: List<DailyUsage>,
    range: ChartRange,
    daysInMonth: Int,
    xOf: (Int, DailyUsage) -> Float,
    color: Color,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth().height(18.dp)) {
        val width = maxWidth
        if (range == ChartRange.MONTH) {
            listOf(1, 5, 10, 15, 20, 25, daysInMonth).distinct().forEach { day ->
                val fraction = (day - 1).toFloat() / (daysInMonth - 1).toFloat()
                Text(
                    text = "$day",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                    color = color,
                    modifier = Modifier.offset(x = width * fraction - 9.dp),
                )
            }
        } else {
            points.forEachIndexed { index, point ->
                Text(
                    text = "${point.date.monthValue}/${point.date.dayOfMonth}",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                    color = color,
                    modifier = Modifier.offset(x = width * xOf(index, point) - 14.dp),
                )
            }
        }
    }
}

/** 折线 + 面积 + 日均虚线，坐标由点位数量与最大值线性归一，不做业务计算。 */
@Composable
private fun UsageChart(
    points: List<DailyUsage>,
    xOf: (Int, DailyUsage) -> Float,
    primary: Color,
    secondary: Color,
    muted: Color,
) {
    Canvas(modifier = Modifier.fillMaxWidth().height(104.dp)) {
        val pad = 8.dp.toPx()
        val height = size.height - pad * 2f
        val maxValue = points.maxOf { it.usedKb }.toFloat().coerceAtLeast(1f)
        fun yOf(kb: Long): Float = pad + height - (kb.toFloat() / maxValue) * height
        fun xPx(index: Int, point: DailyUsage): Float = xOf(index, point) * size.width

        drawLine(muted, Offset(0f, size.height - pad), Offset(size.width, size.height - pad), 1.dp.toPx())
        val avg = points.map { it.usedKb }.average().toFloat()
        val avgY = yOf(avg.toLong())
        drawPath(
            path = Path().apply {
                moveTo(xPx(0, points.first()), avgY)
                lineTo(xPx(points.lastIndex, points.last()), avgY)
            },
            color = muted,
            style = Stroke(width = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))),
        )

        val coords = points.mapIndexed { index, point ->
            Offset(xPx(index, point), yOf(point.usedKb))
        }
        drawPath(
            path = Path().apply {
                moveTo(coords.first().x, size.height - pad)
                coords.forEach { lineTo(it.x, it.y) }
                lineTo(coords.last().x, size.height - pad)
                close()
            },
            color = primary.copy(alpha = 0.18f),
        )
        drawPath(
            path = Path().apply {
                moveTo(coords.first().x, coords.first().y)
                coords.drop(1).forEach { lineTo(it.x, it.y) }
            },
            color = primary,
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
        )
        drawCircle(secondary, radius = 3.5.dp.toPx(), center = coords.last())
    }
}

/** 告警行（原型 .alert）：珊瑚左边条 + 7% 淡底 + 右圆角，一行文字不占卡。 */
@Composable
private fun AlertLine(summary: FlowSummary?, forecast: ForecastState?, now: Instant) {
    if (summary == null) return
    val colors = MaterialTheme.colorScheme
    val exhausted = forecast is ForecastState.Value && forecast.exhaustDate != null
    val message = PlanCalculator.alertText(forecast, PlanCalculator.daysInMonth(now, CN_ZONE), now)
    val barColor = if (exhausted) colors.error else colors.onSurfaceVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 0.dp, bottomStart = 0.dp, topEnd = 6.dp, bottomEnd = 6.dp))
            .background(barColor.copy(alpha = 0.07f))
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .padding(end = 11.dp)
                .width(3.dp)
                .height(16.dp)
                .background(barColor),
        )
        Text(message, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * 折叠区共用骨架（原型 .fold）：顶部细线 + 标题行 + chevron，正文随 expanded 显隐。
 */
@Composable
private fun FoldSection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        HorizontalDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Icon(
                painter = painterResource(
                    if (expanded) R.drawable.ic_collapse else R.drawable.ic_expand
                ),
                contentDescription = if (expanded) "收起" else "展开",
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (expanded) {
            content()
        }
    }
}

/** kv 单元（原型 .kv）：上标签（弱化小字）、下数值（等宽加粗）；RowScope 内自动等分列宽。 */
@Composable
private fun RowScope.Kv(label: String, value: String, warn: Boolean = false, txt: Boolean = false) {
    Column(modifier = Modifier.weight(1f)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text = value,
            style = if (txt) MaterialTheme.typography.bodySmall else MaterialTheme.typography.titleSmall,
            fontWeight = if (txt) FontWeight.Normal else FontWeight.SemiBold,
            color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(top = 3.dp),
        )
    }
}

/** 两列网格行（原型 .fold-body grid 2 列）。 */
@Composable
private fun KvRow(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        content = content,
    )
}

/**
 * 账户细节（原型折区一）：两列 kv 网格；欠费警示色，短信/专用/号码走 txt 样式，
 * 号码全宽脱敏。默认收起——欠费不与首屏读数抢注意力。
 */
@Composable
private fun AccountFold(summary: FlowSummary?) {
    var expanded by remember { mutableStateOf(false) }
    FoldSection(title = "语音、欠费、余额与套餐详情", expanded = expanded, onToggle = { expanded = !expanded }) {
        if (summary != null) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                KvRow {
                    Kv("剩余语音", summary.voiceGeneralBalanceMin.minuteText())
                    Kv("已用语音", summary.voiceGeneralUsedMin.minuteText())
                }
                KvRow {
                    Kv("当前欠费", summary.arrearYuan.yuanText(), warn = true)
                    Kv("账户余额", summary.balanceYuan.yuanText())
                }
                KvRow {
                    Kv("套餐总量", summary.totalAmountTotalKb.flowText())
                    Kv("短信剩余", summary.smsLeft.smsText(), txt = true)
                }
                KvRow {
                    Kv("专用流量", specialFlowText(summary.specialUsedKb, summary.specialBalanceKb), txt = true)
                    summary.voiceDedicatedBalanceMin?.let { Kv("专用语音", it.minuteText()) }
                }
                KvRow {
                    Kv("号码", summary.phone.maskPhone(), txt = true)
                }
            }
        }
    }
}

/** 流量包明细（原型折区二）：每条包一行全宽，txt 样式原样文案。 */
@Composable
private fun FlowPackageFold(summary: FlowSummary) {
    var expanded by remember { mutableStateOf(false) }
    FoldSection(title = "流量包明细", expanded = expanded, onToggle = { expanded = !expanded }) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            summary.items.forEach { detail ->
                KvRow {
                    Kv(detail.title.ifEmpty { "—" }, detail.detailLine(), txt = true)
                }
            }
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
