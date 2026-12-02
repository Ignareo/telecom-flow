package com.keke.telecomflow.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.keke.telecomflow.MainActivity
import com.keke.telecomflow.R
import com.keke.telecomflow.TelecomFlowApp
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.ui.agoText
import com.keke.telecomflow.ui.gbText
import java.time.Instant

/**
 * 桌面小组件（2×1 / 4×1 共用一套布局，靠 `targetCellWidth/Height` 拉伸）。
 *
 * 只读 `FlowStore` 缓存：断网时保留上次值，组件自己**不出网**、不读 `ScheduleState`。
 * 两个热区：主体 → 打开 App；右上图标 → 静默 `MANUAL`（`actionRunCallback`，不启动 Activity）。
 */
class FlowWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val graph = (context.applicationContext as TelecomFlowApp).graph
        val summary = runCatching { graph.flowStore.read() }.getOrNull()
        provideContent { FlowWidgetContent(summary) }
    }
}

@Composable
private fun FlowWidgetContent(summary: FlowSummary?) {
    Column(
        // 热区 1：卡片主体 → 打开 App 首页
        modifier = GlanceModifier.fillMaxSize()
            .background(ColorProvider(Color(0xFF101418)))
            .padding(12.dp)
            .clickable(actionStartActivity<MainActivity>()),
    ) {
        Row(modifier = GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = GlanceModifier.defaultWeight()) {
                Text(
                    text = "剩余通用流量",
                    style = TextStyle(fontSize = 12.sp, color = ColorProvider(Color(0xFFB0B8C0))),
                )
                Text(
                    text = summary?.commonBalanceKb.gbText(),
                    style = TextStyle(
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = ColorProvider(Color(0xFFFFFFFF)),
                    ),
                )
                Text(
                    text = summary?.fetchedAt.agoText(Instant.now()) ?: "尚无数据",
                    style = TextStyle(fontSize = 10.sp, color = ColorProvider(Color(0xFF88909A))),
                )
            }
            // 热区 2：右上刷新图标 → MANUAL 静默刷新（不打开 App、不闪屏）
            Image(
                provider = ImageProvider(R.drawable.ic_refresh),
                contentDescription = "刷新",
                modifier = GlanceModifier.size(24.dp)
                    .clickable(actionRunCallback<WidgetRefreshCallback>()),
            )
        }
    }
}
