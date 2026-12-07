package com.keke.telecomflow.ui

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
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
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.keke.telecomflow.AppGraph
import com.keke.telecomflow.R
import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.SnapshotRules
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.data.model.LocalUsageSnapshot
import com.keke.telecomflow.data.model.LocalUsageStatus
import com.keke.telecomflow.data.model.ScheduleState
import com.keke.telecomflow.local.DailyUsageSource
import com.keke.telecomflow.local.Displayability
import com.keke.telecomflow.local.LocalDailyUsage
import com.keke.telecomflow.local.LocalUsageReconcile
import com.keke.telecomflow.local.LocalUsageRules
import com.keke.telecomflow.local.LocalUsageWindow
import com.keke.telecomflow.local.Reconcile
import com.keke.telecomflow.local.ReconcileLevel
import com.keke.telecomflow.local.TodayLocalUsage
import com.keke.telecomflow.local.TodayUsage
import com.keke.telecomflow.local.TodayUsageRules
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
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

/** 「xx 分钟前」与过期横幅的自更新周期：前台每 30 秒重读一次注入时钟。 */
private const val NOW_TICK_MILLIS: Long = 30_000L

/** 折线图范围：近 7 日 / 本月（31 条快照缓冲即整个账期）。 */
internal enum class ChartRange(val label: String, val days: Int) {
    WEEK("近 7 日", 7),
    MONTH("本月", 31),
}

/**
 * 首页（信息三层：读数 → 轨道 / 趋势 → 折叠区）。
 *
 * 顶部「今日已用」来自 [TodayUsageRules.compose]，**纯本机口径**：主路径 = 本机 `[今天 00:00, now)`
 * （探针前台实时读，纯内存、零落盘、零出网、5 s 超时、≤1 次/分钟）；本机读数不可用时才降级
 * 「补量段 + 账单增量」→「仅账单增量」→ `—`。界面按来源标注口径（文案唯一出处 `ui/TodayUsageCaption.kt`），
 * 不用 0 兜底（PLAN §9 三态）。所有计算走 `PlanCalculator` / `SnapshotRules` / `TodayUsageRules` 纯函数，
 * 所有格式化走 `ui/Format.kt`，本文件不重算偏差、不拼装数值单位。
 */
@Composable
fun HomeScreen(
    graph: AppGraph,
    darkTheme: Boolean,
    onToggleTheme: () -> Unit,
    summary: FlowSummary?,
    scheduleState: ScheduleState?,
    localUsage: LocalUsageSnapshot?,
    usageAccessGranted: Boolean,
    onRequestUsageAccess: () -> Unit,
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
    val localDailyForForecast by graph.localDailyUsageStore.stream().collectAsState(initial = emptyMap())
    // 预测速度用「完整日近 7 日」：日值 = 账单差分优先、本机逐日兜底（与折线图同一合并规则）
    val dailyUsedForForecast = LocalDailyUsage.merge(
        billDaily = SnapshotRules.dailyUsageKb(snapshots, Consts.SNAPSHOT_LIMIT - 1)
            .associate { it.date to it.usedKb },
        localDaily = localDailyForForecast,
    ).mapValues { (_, value) -> value.usedKb }
    val forecast = summary?.let {
        PlanCalculator.forecastState(it, dailyUsedForForecast, daysInMonth, now, CN_ZONE)
    }

    val localCardState = LocalUsageCardStateMapper.map(
        snapshot = localUsage,
        now = now,
        usageAccessGranted = usageAccessGranted,
        billUsedKb = LocalUsageReconcile.billUsedKb(
            commonUsedKb = summary?.commonUsedKb,
            commonTotalKb = summary?.commonTotalKb,
            commonBalanceKb = summary?.commonBalanceKb,
        ),
        equalKb = scheduleState?.reconcileEqualKb ?: Consts.RECONCILE_EQUAL_KB,
    )
    // 相差 ≤ 设置阈值（默认 50MB）→ 视为相同并采信账单：整卡不渲染；只有差异 / 本机独有信息时才出现在首页
    val localCardVisibility = localUsageCardVisibility(localCardState)

    // 「今天已用」口径唯一实现是 TodayUsageRules.compose：主路径 = 本机 [00:00, now) 实时读数，
    // 本机不可用才降级「补量段 + 账单增量」→「仅账单增量」；UI 只消费结果，不相加、不判断
    val today = now.atZone(CN_ZONE).toLocalDate()
    val todayGap by graph.todayGapStore.stream().collectAsState(initial = null)
    val firstOfToday = snapshots.firstOrNull { it.date == today }
    val todayLocalHolder = remember(graph) { TodayLocalUsageHolder(graph.localUsageSampler) }
    var liveTodayLocal by remember { mutableStateOf<TodayLocalUsage?>(null) }
    // 探针**始终启动**（不再只在静默期），但仅前台 RESUMED 时读：后台不跑 binder。
    // 每次结果直接覆盖（null 也覆盖）——旧读数（如早间缓存的 NO_USAGE_ACCESS）不得盖住新状态，
    // 否则用户授权后不会自我纠正（Stage 2 NIT-3）。
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    LaunchedEffect(now, lifecycleState) {
        if (lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) {
            liveTodayLocal = todayLocalHolder.read(now)
        }
    }
    val todayUsage = TodayUsageRules.compose(
        currentUsedKb = summary?.commonUsedKb,
        firstSnapshot = firstOfToday,
        gap = todayGap,
        live = liveTodayLocal,
        now = now,
    )

    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp),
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

        item {
            HeroCard(
                summary = summary,
                todayUsage = todayUsage,
                liveStatus = liveTodayLocal?.status,
                status = status,
                now = now,
                darkTheme = darkTheme,
                busy = busy,
                onToggleTheme = onToggleTheme,
                onRefresh = {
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
            )
        }

        if (localCardVisibility != LocalUsageCardVisibility.Hidden) {
            item {
                when (localCardVisibility) {
                    LocalUsageCardVisibility.Card -> LocalUsageCard(
                        state = localCardState,
                        now = now,
                        onRequestUsageAccess = onRequestUsageAccess,
                    )
                    LocalUsageCardVisibility.InlineHint -> LocalUsageInlineHint(
                        state = localCardState,
                        thresholdKb = scheduleState?.reconcileEqualKb ?: Consts.RECONCILE_EQUAL_KB,
                        onRequestUsageAccess = onRequestUsageAccess,
                    )
                    LocalUsageCardVisibility.Hidden -> Unit
                }
            }
        }

        item {
            TrendCard(
                graph = graph,
                summary = summary,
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

/** 轻量 info 轻气泡触发器：点击即弹出 Tooltip，用于渐进式披露口径说明。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InfoTooltipIcon(tooltipText: String, contentDescription: String) {
    val tooltipState = rememberTooltipState(isPersistent = true)
    val scope = rememberCoroutineScope()
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = {
            PlainTooltip(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
                shape = RoundedCornerShape(8.dp),
            ) {
                Text(
                    text = tooltipText,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
        },
        state = tooltipState,
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .clickable { scope.launch { tooltipState.show() } },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_info),
                contentDescription = contentDescription,
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            )
        }
    }
}

/** 首屏读数（原型 .hero）：平面区块，无卡片容器。 */
@Composable
private fun HeroCard(
    summary: FlowSummary?,
    todayUsage: TodayUsage,
    liveStatus: LocalUsageStatus?,
    status: PlanStatus?,
    now: Instant,
    darkTheme: Boolean,
    busy: Boolean,
    onToggleTheme: () -> Unit,
    onRefresh: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val daysInMonth = PlanCalculator.daysInMonth(now, CN_ZONE)
    val elapsed = PlanCalculator.elapsedDays(now, CN_ZONE)
    val allowance = summary?.let { PlanCalculator.dailyAllowanceKb(it, elapsed, daysInMonth) }
    val statusColor = Color(PlanCalculator.statusColorArgb(status).toInt())
    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (summary == null) "尚无数据" else summary.commonBalanceKb.flowText(),
                style = MaterialTheme.typography.displayMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.primary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                IconButton(onClick = onToggleTheme) {
                    Icon(
                        painter = painterResource(
                            if (darkTheme) R.drawable.ic_theme_light else R.drawable.ic_theme_dark
                        ),
                        contentDescription = if (darkTheme) "切换到浅色主题" else "切换到深色主题",
                        tint = colors.onSurfaceVariant,
                    )
                }
                IconButton(enabled = !busy, onClick = onRefresh) {
                    Icon(
                        painter = painterResource(R.drawable.ic_refresh),
                        contentDescription = "立即刷新",
                        tint = colors.onSurfaceVariant,
                    )
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(statusColor))
            Text(
                text = PlanCalculator.statusLabel(status),
                style = MaterialTheme.typography.titleMedium,
                color = statusColor,
            )
            Text(
                text = "· ${summary?.fetchedAt.agoText(now)}",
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
                text = todayUsage.usedKb.flowText(),
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.secondary,
            )
            Box(modifier = Modifier.padding(start = 4.dp)) {
                InfoTooltipIcon(
                    tooltipText = todayUsageCaption(todayUsage, liveStatus),
                    contentDescription = "今天已用口径说明",
                )
            }
            Text(
                text = status?.usagePct.pctText(),
                style = MaterialTheme.typography.titleLarge,
                color = colors.primary,
                modifier = Modifier.weight(1f).padding(start = 12.dp),
                textAlign = TextAlign.End,
            )
        }
        Text(
            text = "共 ${summary?.commonTotalKb.flowText()} · ${PlanCalculator.allowanceLine(allowance)}",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
    }
}

/**
 * 每日用量折线图（原型 .trend，v2.3）：当月 1 日 → 今天，一天一格，可视区固定 7 格；
 * 今天默认落在第 6 格（右侧留 1 格空），手指横向拖动看更早的天；点选一天出数值气泡。
 *
 * 点位合并规则仍由 `LocalDailyUsage.merge`（账单差分优先、本机逐日兜底、都缺不产点）决定；
 * 本函数只做窗口/滑动/命中测试，全部几何与命中判定走 `TrendSeries` 纯函数（可单测）。
 */
@Composable
private fun TrendCard(
    graph: AppGraph,
    summary: FlowSummary?,
    now: Instant,
) {
    val snapshots by graph.snapshotStore.snapshots.collectAsState(initial = emptyList())
    val localDaily by graph.localDailyUsageStore.stream().collectAsState(initial = emptyMap())
    val colors = MaterialTheme.colorScheme
    val daysInMonth = PlanCalculator.daysInMonth(now, CN_ZONE)
    val elapsed = PlanCalculator.elapsedDays(now, CN_ZONE)
    val allowance = summary?.let { PlanCalculator.dailyAllowanceKb(it, elapsed, daysInMonth) }
    val trend = SnapshotRules.trendWarning(snapshots, allowance)
    // 当月点的唯一来源：账单差分（相邻快照）优先、本机逐日兜底；缺的日子不产点。
    val billDaily = SnapshotRules.dailyUsageKb(snapshots, Consts.SNAPSHOT_LIMIT - 1)
        .associate { it.date to it.usedKb }
    val usage = TrendSeries.points(billDaily, localDaily, ChartRange.MONTH, now)
    val today = now.atZone(CN_ZONE).toLocalDate()
    val window = TrendSeries.monthChartWindow(today)
    // 换月 / 首次进入自动贴右（今天第 6 格）；用户手动滑动后不再强制回弹
    var scrollSlots by rememberSaveable(today.year, today.monthValue) {
        mutableFloatStateOf(window.defaultScrollDays.toFloat())
    }
    var selectedEpochDay by rememberSaveable { mutableStateOf<Long?>(null) }
    val selected = usage.firstOrNull { it.date.toEpochDay() == selectedEpochDay }

    Column(modifier = Modifier.fillMaxWidth()) {
        HorizontalDivider()
        Column(
            modifier = Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("每日用量", style = MaterialTheme.typography.titleSmall)
                InfoTooltipIcon(
                    tooltipText = "● 实心点：账单日差值\n○ 空心点：本机读数（该日账单不可用）\n断档日之间不连线",
                    contentDescription = "每日用量口径说明",
                )
            }
            if (usage.isEmpty()) {
                Text(
                    text = "还没有每日用量点。多刷新几次，或等本机历史攒够一天。",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            } else {
                MonthUsageChart(
                    points = usage,
                    window = window,
                    monthValue = today.monthValue,
                    scrollSlots = scrollSlots,
                    onScrollChange = { scrollSlots = it },
                    selected = selected,
                    onSelect = { point ->
                        selectedEpochDay = point?.date?.toEpochDay()
                    },
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_trend),
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = colors.onSurfaceVariant,
                )
                Text(
                    text = PlanCalculator.trendText(trend.level),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

/** 当月单日网格的 x 坐标（px）：一天一格、点落在格中心。 */
private fun slotXPx(dayOfMonth: Int, scrollSlots: Float, slotWidthPx: Float): Float =
    (dayOfMonth - 1 - scrollSlots + 0.5f) * slotWidthPx

/**
 * 当月折线（7 格可视区 + 横向滑动 + 点选）。
 *
 * - Y 值域 = **整月点位最大值**（滑动不重算，避免图形跳动）；
 * - 横向手势只用 `detectHorizontalDragGestures`，不截获首页纵向滚动；
 * - 点选走「已算好的坐标最近邻」（`TrendSeries.nearestPoint`），空白处点击取消。
 */
@Composable
private fun MonthUsageChart(
    points: List<TrendPoint>,
    window: TrendSeries.MonthChartWindow,
    monthValue: Int,
    scrollSlots: Float,
    onScrollChange: (Float) -> Unit,
    selected: TrendPoint?,
    onSelect: (TrendPoint?) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val maxKb = points.maxOfOrNull { it.usedKb } ?: 0L
    val yMaxKb = TrendSeries.niceYMaxKb(maxKb)
    val yMidKb = yMaxKb / 2
    // Y 轴刻度只显示数字（无单位）；轴列宽按最宽标签自适应，上限 40dp，避免再回到宽留白
    val yMaxLabel = yMaxKb.axisLabel()
    val yMidLabel = yMidKb.axisLabel()
    val yZeroLabel = 0L.axisLabel()
    val widestLabel = maxOf(yMaxLabel.length, yMidLabel.length, yZeroLabel.length)
    val yAxisWidthDp = when {
        widestLabel <= 1 -> 22
        widestLabel == 2 -> 26
        widestLabel == 3 -> 32
        else -> 40
    }.coerceAtMost(40)
    val yAxisWidth = yAxisWidthDp.dp
    val plotHeight = PLOT_HEIGHT_DP.dp
    val chartHeight = (PLOT_HEIGHT_DP + CHART_LABEL_ZONE_DP).dp

    Column(modifier = Modifier.fillMaxWidth()) {
        // 气泡：与绘图区同起点（Y 轴宽不计入 slot 基准），随选中点水平定位
        Box(modifier = Modifier.fillMaxWidth().height(20.dp).padding(start = yAxisWidth)) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val widthPx = constraints.maxWidth.toFloat()
                val slot = widthPx / TrendSeries.VISIBLE_SLOT_COUNT
                val selectedPoint = selected
                if (selectedPoint != null) {
                    val x = slotXPx(selectedPoint.date.dayOfMonth, scrollSlots, slot)
                    val initialWidthPx = with(LocalDensity.current) { 80.dp.toPx() }
                    var bubbleWidthPx by remember { mutableFloatStateOf(initialWidthPx) }
                    val maxOffsetX = (widthPx - bubbleWidthPx).coerceAtLeast(0f)
                    val sourceTag = if (selectedPoint.source == DailyUsageSource.LOCAL) " · 本机" else ""
                    Text(
                        text = "${selectedPoint.date.monthValue}/${selectedPoint.date.dayOfMonth} · ${selectedPoint.usedKb.flowText()}$sourceTag",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurface,
                        modifier = Modifier
                            .onSizeChanged { bubbleWidthPx = it.width.toFloat() }
                            .offset {
                                IntOffset((x - bubbleWidthPx / 2f).coerceIn(0f, maxOffsetX).roundToInt(), 0)
                            }
                            .background(colors.surfaceVariant, RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth().height(chartHeight)) {
            // 固定宽 Y 轴列（不随绘图区横向滚动）：竖轴线 + 0 / max/2 / max 三档右对齐刻度
            Box(modifier = Modifier.width(yAxisWidth).height(plotHeight)) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val axisX = size.width - 0.5.dp.toPx()
                    drawLine(
                        color = colors.onSurface.copy(alpha = 0.15f),
                        start = Offset(axisX, 8.dp.toPx()),
                        end = Offset(axisX, size.height - 8.dp.toPx()),
                        strokeWidth = 1.5.dp.toPx(),
                    )
                }
                Text(
                    text = yMaxLabel,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.TopEnd).padding(end = 4.dp).offset(y = 1.dp),
                )
                Text(
                    text = yMidLabel,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.TopEnd).padding(end = 4.dp).offset(y = 45.dp),
                )
                Text(
                    text = yZeroLabel,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.TopEnd).padding(end = 4.dp).offset(y = 89.dp),
                )
            }
            BoxWithConstraints(modifier = Modifier.weight(1f).height(chartHeight)) {
                val widthPx = constraints.maxWidth.toFloat()
                val slot = widthPx / TrendSeries.VISIBLE_SLOT_COUNT
                val selectedPoint = selected
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(plotHeight)
                        .pointerInput(points, window.dayCount, scrollSlots) {
                            detectHorizontalDragGestures { change, dragAmount ->
                                change.consume()
                                val next = scrollSlots - dragAmount / slot
                                onScrollChange(next.coerceIn(0f, window.maxScrollDays.toFloat()))
                            }
                        }
                        .pointerInput(points, window.dayCount, scrollSlots, selectedPoint) {
                            detectTapGestures { offset ->
                                val nearest = TrendSeries.nearestPoint(
                                    points = points,
                                    xPx = { point -> slotXPx(point.date.dayOfMonth, scrollSlots, slot) },
                                    tapX = offset.x,
                                    maxDistancePx = slot / 2f,
                                )
                                onSelect(if (nearest?.date == selectedPoint?.date) null else nearest)
                            }
                        },
                ) {
                    val pad = 8.dp.toPx()
                    val height = size.height - pad * 2f
                    val maxValue = yMaxKb.coerceAtLeast(1L).toFloat()
                    fun yOf(kb: Long): Float = pad + height - (kb.toFloat() / maxValue) * height

                    // 3 条淡网格线（y 固定、随 x 滚动由 Canvas 整体负责）
                    listOf(0L, yMidKb, yMaxKb).forEach { value ->
                        drawLine(
                            color = colors.onSurface.copy(alpha = 0.10f),
                            start = Offset(0f, yOf(value)),
                            end = Offset(size.width, yOf(value)),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }
                    // 基线（比网格线重一档）
                    drawLine(
                        color = colors.onSurface.copy(alpha = 0.30f),
                        start = Offset(0f, yOf(0L)),
                        end = Offset(size.width, yOf(0L)),
                        strokeWidth = 1.dp.toPx(),
                    )
                    val coordsByDate = points.associateWith { point ->
                        Offset(slotXPx(point.date.dayOfMonth, scrollSlots, slot), yOf(point.usedKb))
                    }
                    TrendSeries.segments(points).forEach { segment ->
                        val segmentCoords = segment.map { coordsByDate.getValue(it) }
                        if (segmentCoords.size >= 2) {
                            drawPath(
                                path = Path().apply {
                                    moveTo(segmentCoords.first().x, yOf(0L))
                                    segmentCoords.forEach { lineTo(it.x, it.y) }
                                    lineTo(segmentCoords.last().x, yOf(0L))
                                    close()
                                },
                                color = colors.primary.copy(alpha = 0.18f),
                            )
                            drawPath(
                                path = Path().apply {
                                    moveTo(segmentCoords.first().x, segmentCoords.first().y)
                                    segmentCoords.drop(1).forEach { lineTo(it.x, it.y) }
                                },
                                color = colors.primary,
                                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                            )
                        }
                        segment.forEachIndexed { index, point ->
                            val center = segmentCoords[index]
                            val radius = 2.5.dp.toPx()
                            if (point.source == DailyUsageSource.BILL) {
                                drawCircle(colors.primary, radius = radius, center = center)
                            } else {
                                drawCircle(colors.background, radius = radius, center = center)
                                drawCircle(
                                    colors.primary,
                                    radius = radius,
                                    center = center,
                                    style = Stroke(width = 1.5.dp.toPx()),
                                )
                            }
                        }
                    }
                    selectedPoint?.let { point ->
                        val x = slotXPx(point.date.dayOfMonth, scrollSlots, slot)
                        val y = yOf(point.usedKb)
                        val center = Offset(x, y)
                        drawLine(
                            color = colors.primary,
                            start = Offset(x, pad / 2f),
                            end = Offset(x, yOf(0L)),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f)),
                        )
                        if (point.source == DailyUsageSource.BILL) {
                            drawCircle(colors.primary, radius = 5.dp.toPx(), center = center)
                        } else {
                            drawCircle(colors.background, radius = 5.dp.toPx(), center = center)
                            drawCircle(
                                colors.primary,
                                radius = 5.dp.toPx(),
                                center = center,
                                style = Stroke(width = 2.dp.toPx()),
                            )
                        }
                    }
                }
                // 日期标签：画在基线下方（基线到标签 7dp、标签底距控件底 4dp）
                val firstVisible = scrollSlots.toInt().coerceIn(0, window.dayCount - 1)
                val lastVisible = (scrollSlots + TrendSeries.VISIBLE_SLOT_COUNT).toInt()
                    .coerceIn(firstVisible, window.dayCount - 1)
                for (index in firstVisible..lastVisible) {
                    val dayOfMonth = index + 1
                    val x = slotXPx(dayOfMonth, scrollSlots, slot)
                    Text(
                        text = "$monthValue/$dayOfMonth",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                        color = if (dayOfMonth == window.todayIndex + 1) colors.primary else colors.onSurfaceVariant,
                        fontWeight = if (dayOfMonth == window.todayIndex + 1) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.offset {
                            IntOffset(
                                (x - 14.dp.toPx()).roundToInt(),
                                (PLOT_HEIGHT_DP + 7).dp.toPx().roundToInt(),
                            )
                        },
                    )
                }
            }
        }
    }
}


private const val PLOT_HEIGHT_DP: Int = 104
/** 基线以下留给日期标签的高度：7dp 间距 + 约 14dp 文本 + 4dp 底边距。 */
private const val CHART_LABEL_ZONE_DP: Int = 28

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
                .padding(end = 10.dp)
                .width(3.dp)
                .height(16.dp)
                .background(barColor),
        )
        Icon(
            painter = painterResource(R.drawable.ic_forecast),
            contentDescription = null,
            modifier = Modifier.padding(end = 6.dp).size(15.dp),
            tint = barColor,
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
    iconRes: Int? = null,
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (iconRes != null) {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(title, style = MaterialTheme.typography.bodyMedium)
            }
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
    FoldSection(
        title = "账户与语音",
        expanded = expanded,
        onToggle = { expanded = !expanded },
        iconRes = R.drawable.ic_account,
    ) {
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
    FoldSection(
        title = "流量包明细",
        expanded = expanded,
        onToggle = { expanded = !expanded },
        iconRes = R.drawable.ic_package,
    ) {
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

// ---- 本机已用（PLAN §8 / §9）：与账单已用并列展示，本机读数永不替代账单 ----

/**
 * 首页「本机已用」卡片的状态映射（**纯函数**，单测 `LocalUsageCardStateTest` 直接打这里，不渲染）。
 *
 * 判定全部复用 Stage 1 的单一真源：显示资格 [LocalUsageRules.displayable]、
 * 差值 [LocalUsageReconcile]、时长/流量文案 `ui/Format.kt`；本对象只决定「展示哪一档」。
 *
 * 三档（design §7.2–§7.4）：
 * - [LocalUsageCardState.Reading]：出主数值 + 覆盖度 + 可选的账单对账行；
 * - [LocalUsageCardState.Unavailable]：本机没有可展示的本月读数（待采样 / 跨月 / 中断 / 不支持 / 失败）；
 * - [LocalUsageCardState.NoAccess]：未授予「使用情况访问」且没有可展示旧值 → 只出引导 Banner，**不得出现 0 GB**。
 */
internal sealed interface LocalUsageCardState {
    data object NoAccess : LocalUsageCardState

    data class Reading(
        val usedKb: Long,
        val coverageHours: Long,
        val coverageLostHours: Long,
        val sampledAt: Instant,
        /** 读数中断（授权被撤销 / 采样过旧）：仍展示上次成功读数，但明确标注。 */
        val interrupted: Boolean,
        val billUsedKb: Long?,
        val reconcile: Reconcile?,
    ) : LocalUsageCardState

    data class Unavailable(
        val reason: LocalUsageUnavailableReason,
        val sampledAt: Instant?,
        val usageAccessGranted: Boolean,
    ) : LocalUsageCardState
}

internal enum class LocalUsageUnavailableReason { PENDING, OTHER_MONTH, STALE, UNSUPPORTED, ERROR, NO_WINDOW }

internal object LocalUsageCardStateMapper {

    fun map(
        snapshot: LocalUsageSnapshot?,
        now: Instant,
        usageAccessGranted: Boolean,
        billUsedKb: Long?,
        equalKb: Long = Consts.RECONCILE_EQUAL_KB,
    ): LocalUsageCardState {
        if (snapshot == null) {
            return if (usageAccessGranted) {
                LocalUsageCardState.Unavailable(LocalUsageUnavailableReason.PENDING, null, true)
            } else {
                LocalUsageCardState.NoAccess
            }
        }
        val displayability = LocalUsageRules.displayable(snapshot, now)
        val current = displayability == Displayability.Current

        if (!usageAccessGranted) {
            // M3：撤销后旧值保留并标「读数中断」；没有可展示旧值时才只出 Banner（M2：不出现 0 GB）
            return if (current && snapshot.usedKb != null) {
                reading(snapshot, snapshot.usedKb, now, billUsedKb, equalKb, interrupted = true)
            } else {
                LocalUsageCardState.NoAccess
            }
        }
        val reason = when {
            displayability == Displayability.OtherMonth -> LocalUsageUnavailableReason.OTHER_MONTH
            displayability == Displayability.Stale -> LocalUsageUnavailableReason.STALE
            snapshot.status == LocalUsageStatus.UNSUPPORTED -> LocalUsageUnavailableReason.UNSUPPORTED
            snapshot.status == LocalUsageStatus.ERROR -> LocalUsageUnavailableReason.ERROR
            snapshot.status == LocalUsageStatus.NO_USAGE_ACCESS -> LocalUsageUnavailableReason.PENDING
            snapshot.usedKb == null || snapshot.coverageHours <= 0L -> LocalUsageUnavailableReason.NO_WINDOW
            else -> null
        }
        if (reason != null) {
            return LocalUsageCardState.Unavailable(reason, snapshot.sampledAt, true)
        }
        // 到这里「无窗口数据」已被上一分支拦下，usedKb 必然非空；requireNotNull 把不可破坏的
        // 前提显式化，避免死默认把「读不到」悄悄变成 0
        val usedKb = requireNotNull(snapshot.usedKb) { "reading() 只在 usedKb != null 时调用" }
        return reading(snapshot, usedKb, now, billUsedKb, equalKb, interrupted = false)
    }

    private fun reading(
        snapshot: LocalUsageSnapshot,
        usedKb: Long,
        now: Instant,
        billUsedKb: Long?,
        equalKb: Long,
        interrupted: Boolean,
    ): LocalUsageCardState.Reading {
        val elapsedHours = LocalUsageWindow.hoursBetween(snapshot.windowStart, now)
        val lostHours = (elapsedHours - snapshot.coverageHours).coerceAtLeast(0L)
        return LocalUsageCardState.Reading(
            usedKb = usedKb,
            coverageHours = snapshot.coverageHours,
            coverageLostHours = lostHours,
            sampledAt = snapshot.sampledAt,
            interrupted = interrupted,
            billUsedKb = billUsedKb,
            reconcile = LocalUsageReconcile.reconcile(usedKb, billUsedKb, equalKb),
        )
    }
}

/** 折线图的一个点：日期 + 当日用量 + 来源（账单差分 / 本机 netstats）。 */
internal data class TrendPoint(val date: LocalDate, val usedKb: Long, val source: DailyUsageSource)

/**
 * 折线图的数据窗口与分段（**纯函数**，单测 `TrendSeriesTest` 直接打这里；UI 不重算合并/断点）。
 *
 * - 近 7 日：沿用既有「最近 7 个点」；本月：收敛为「当月 1 日至今」（R3，避免上月尾巴按日号挤在左侧）；
 * - 一天最多一个点（合并规则在 `LocalDailyUsage.merge`：账单优先、本机兜底、都缺不产点）；
 * - 断线条件：仅日期不连续的断档日不连线（来源切换不断线，不插值、不补 0）。
 */
internal object TrendSeries {

    fun points(
        billDaily: Map<LocalDate, Long?>,
        localDaily: Map<LocalDate, Long?>,
        range: ChartRange,
        now: Instant,
        zone: java.time.ZoneId = CN_ZONE,
    ): List<TrendPoint> {
        val today = now.atZone(zone).toLocalDate()
        val merged = LocalDailyUsage.merge(billDaily, localDaily).values.toList()
        val windowed = when (range) {
            ChartRange.WEEK -> merged.takeLast(range.days)
            ChartRange.MONTH -> merged.filter { point ->
                point.date.year == today.year &&
                    point.date.month == today.month &&
                    !point.date.isAfter(today)
            }
        }
        return windowed.sortedBy { it.date }.map { TrendPoint(it.date, it.usedKb, it.source) }
    }

    /** 点位均值（KB）：空列表 → `null`；UI 只消费，不自己求和（AGENTS §5.8 单一计算口径）。 */
    fun averageKb(points: List<TrendPoint>): Long? =
        if (points.isEmpty()) null else points.sumOf { it.usedKb } / points.size

    /** 折线图可视区固定格数（一天一格）。 */
    const val VISIBLE_SLOT_COUNT: Int = 7

    /**
     * Y 轴最大值：整月点位最大值向上取整到「好读」值（1/1.5/2/2.5/3/4/5/6/7/8/9/10 × 10^n MB），
     * 例如 6.49GB → 7GB、763MB → 800MB。坐标轴 3 档 = `0 / max/2 / max`。
     */
    fun niceYMaxKb(maxKb: Long): Long {
        val mb = 1024L
        if (maxKb <= 0L) return mb
        val rawMb = (maxKb + mb - 1) / mb
        var magnitude = 1L
        while (magnitude * 10 <= rawMb) magnitude *= 10
        val fractions = doubleArrayOf(1.0, 1.5, 2.0, 2.5, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0, 9.0, 10.0)
        val chosen = fractions.firstOrNull { it * magnitude >= rawMb } ?: 10.0
        return (chosen * magnitude).toLong() * mb
    }

    /**
     * 当月网格窗口：`dayCount` = 今天几号；今天固定落在第 6 格（`todayIndex - 5`），
     * 右侧留 1 格空；天数 ≤ 6 时不滚动（左对齐）。
     */
    data class MonthChartWindow(
        val dayCount: Int,
        val todayIndex: Int,
        val defaultScrollDays: Int,
        val maxScrollDays: Int,
    )

    fun monthChartWindow(today: LocalDate): MonthChartWindow {
        val dayCount = today.dayOfMonth
        val todayIndex = dayCount - 1
        // 可视 7 格、今天占第 6 格 → 最右可留 1 格空，故最大滚动 = dayCount - 6
        val maxScrollDays = (dayCount - (VISIBLE_SLOT_COUNT - 1)).coerceAtLeast(0)
        val defaultScrollDays = (todayIndex - (VISIBLE_SLOT_COUNT - 2))
            .coerceAtLeast(0)
            .coerceAtMost(maxScrollDays)
        return MonthChartWindow(dayCount, todayIndex, defaultScrollDays, maxScrollDays)
    }

    /**
     * 点选命中：按**已算好的 x 坐标**找最近点（不用 index 等分反推）。
     * 最近距离超过 `maxDistancePx`（默认半格）→ 视为点空白，返回 `null`；等距时取更早的点。
     */
    fun nearestPoint(
        points: List<TrendPoint>,
        xPx: (TrendPoint) -> Float,
        tapX: Float,
        maxDistancePx: Float,
    ): TrendPoint? {
        var best: TrendPoint? = null
        var bestDistance = Float.MAX_VALUE
        for (point in points) {
            val distance = abs(xPx(point) - tapX)
            // 严格小于：等距时保留先出现的（points 已按日期升序 → 更早的那天）
            if (distance < bestDistance) {
                bestDistance = distance
                best = point
            }
        }
        return if (best != null && bestDistance <= maxDistancePx) best else null
    }

    /** 连续段：日期相邻即连线（统一主色）；仅断档日拆段，单点段只画点。 */
    fun segments(points: List<TrendPoint>): List<List<TrendPoint>> {
        val result = mutableListOf<MutableList<TrendPoint>>()
        points.forEachIndexed { index, point ->
            val previous = points.getOrNull(index - 1)
            val connected = previous != null && previous.date.plusDays(1) == point.date
            if (connected) {
                result.last() += point
            } else {
                result += mutableListOf(point)
            }
        }
        return result
    }
}

/** 首页卡片的三态：一致（≤ 设置阈值）→ 隐藏；差异 / 可展示读数 → 卡片；其余 → 一行轻提示。 */
internal enum class LocalUsageCardVisibility { Hidden, Card, InlineHint }

internal fun localUsageCardVisibility(state: LocalUsageCardState): LocalUsageCardVisibility = when (state) {
    LocalUsageCardState.NoAccess -> LocalUsageCardVisibility.InlineHint
    is LocalUsageCardState.Unavailable -> LocalUsageCardVisibility.InlineHint
    is LocalUsageCardState.Reading -> when {
        // 撤销授权后旧值不再作为首页读数展示（M3 的旧值信息降级为一行提示）
        state.interrupted -> LocalUsageCardVisibility.InlineHint
        // 相差 ≤ 设置阈值视为相同：采信账单，整卡不渲染
        state.reconcile?.level == ReconcileLevel.CONSISTENT -> LocalUsageCardVisibility.Hidden
        // 有差异，或账单不可用（本机值仍有信息量）
        else -> LocalUsageCardVisibility.Card
    }
}

/** 未授权 / 无窗口 / 读失败：只占一行轻提示（不占卡片），授权缺失时给「去开启」。 */
@Composable
private fun LocalUsageInlineHint(
    state: LocalUsageCardState,
    thresholdKb: Long,
    onRequestUsageAccess: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val text = when (state) {
        LocalUsageCardState.NoAccess ->
            "本机流量统计未开启（与账单相差 ≤${thresholdKb.thresholdText()} 时不展示本机读数）"
        is LocalUsageCardState.Unavailable -> unavailableText(state.reason)
        is LocalUsageCardState.Reading -> "读数中断：本机统计权限已关闭"
    }
    val needsAction = state is LocalUsageCardState.NoAccess ||
        (state is LocalUsageCardState.Unavailable && !state.usageAccessGranted) ||
        (state is LocalUsageCardState.Reading && state.interrupted)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (needsAction) {
            Text(
                text = "去开启",
                style = MaterialTheme.typography.bodySmall,
                color = colors.primary,
                modifier = Modifier.clickable { onRequestUsageAccess() },
            )
        }
    }
}

/** 本机已用卡片：主数值 + 覆盖度 + 账单对账（差值来自 `LocalUsageReconcile`，本处不重算）。 */
@Composable
private fun LocalUsageCard(
    state: LocalUsageCardState,
    now: Instant,
    onRequestUsageAccess: () -> Unit,
) {
    var showDetail by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, colors.outline),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when (state) {
                LocalUsageCardState.NoAccess -> {
                    Text("本机已用（双卡合并）", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                    Text(
                        "本机流量统计需要「使用情况访问权限」",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(onClick = onRequestUsageAccess) { Text("去开启") }
                }

                is LocalUsageCardState.Unavailable -> {
                    Text("本机已用（双卡合并）", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                    Text(unavailableText(state.reason), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "采样 ${state.sampledAt?.agoText(now) ?: "尚无数据"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    if (!state.usageAccessGranted) {
                        Button(onClick = onRequestUsageAccess) { Text("去开启") }
                    }
                }

                is LocalUsageCardState.Reading -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("本机已用（双卡合并）", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                        Text(
                            "采样 ${state.sampledAt.agoText(now)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Text(
                            state.usedKb.flowText(),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "覆盖 ${coverageText(state.coverageHours)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    if (state.coverageLostHours > Consts.LOST_TOLERANT_HOURS) {
                        // N17：覆盖不足时不宣称整月；把「本月已过多少」与「实际可读多久」同时写出
                        Text(
                            "本月已过 ${elapsedText(state.coverageLostHours + state.coverageHours)}，" +
                                "更早数据本机已不可读（近 ${coverageText(state.coverageHours)}）",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    if (state.interrupted) {
                        Text(
                            "读数中断：显示上次成功读数",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.error,
                        )
                    }
                    val billUsedKb = state.billUsedKb
                    val reconcile = state.reconcile
                    if (billUsedKb != null) {
                        Text("账单已用 ${billUsedKb.flowText()}", style = MaterialTheme.typography.bodySmall)
                    }
                    if (reconcile != null) {
                        val deltaText = reconcile.deltaKb.signedFlowText()
                        val pctText = reconcile.pct.signedPctText()
                        if (reconcile.level == ReconcileLevel.CONSISTENT) {
                            Text("与账单基本一致", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        } else {
                            Text(
                                "差异 $deltaText（$pctText）",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.error,
                            )
                            Text(
                                if (showDetail) "收起差异说明" else "为什么会有差异？",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.primary,
                                modifier = Modifier.clickable { showDetail = !showDetail },
                            )
                            if (showDetail) {
                                Text(
                                    LocalUsageHotspotNote,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                                LocalUsageDiffReasons.forEach { reason ->
                                    Text(
                                        "· $reason",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    "两边都不是权威对账口径，只作参考。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (!state.interrupted && state.reconcile == null) {
                        Text("账单数据不可用", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

private fun unavailableText(reason: LocalUsageUnavailableReason): String = when (reason) {
    LocalUsageUnavailableReason.PENDING -> "本机读数待采样"
    LocalUsageUnavailableReason.OTHER_MONTH -> "本月读数待采样（上月读数不计入本月）"
    LocalUsageUnavailableReason.STALE -> "读数中断：本机采样已过期"
    LocalUsageUnavailableReason.UNSUPPORTED -> "本机不支持使用情况统计"
    LocalUsageUnavailableReason.ERROR -> "本机读取失败"
    LocalUsageUnavailableReason.NO_WINDOW -> "本机暂无可用窗口数据"
}

/**
 * 首页「本机 vs 账单有差异」的展开说明（文案唯一出处，单测断言这里，避免 UI 各写一套）。
 *
 * 2026-12-04 现场取证（`evidence/device-traffic/build/60-hotspot-attribution.md`）：
 * 热点（tethering，`uid=-5`）12 月 3097.48 MiB = 3.02 GiB，与系统流量页「个人热点 3.02 GB」对齐，
 * 且 App 合计 8.55 GiB == 系统页合计 → **热点流量已计入本机读数**，不再列为「本机偏低」的原因。
 */
internal val LocalUsageDiffReasons: List<String> = listOf(
    "免流/定向流量：运营商可能不计费，本机照常计数 → 本机偏高",
    "账单结算延迟：运营商按月结归类，与本机桶边界约差 ≤2 小时",
    "双卡合并：本机为两张卡合计，账单是单卡口径 → 本机偏高",
    "重启后保留窗口：系统统计只保留到本次开机，更早流量本机读不到 → 本机偏低",
)

/** 热点口径的显式说明，与四类差异原因并列展示，避免用户误以为热点没被计入。 */
internal const val LocalUsageHotspotNote: String =
    "个人热点流量已计入本机读数（与系统『数据流量』页一致），不属于差异原因。"

/** 跳系统「使用情况访问」页；Intent 构造收口在 [SettingsIntents.usageAccessSettings]。 */
internal fun Context.openUsageAccessSettings() {
    startActivity(SettingsIntents.usageAccessSettings())
}
