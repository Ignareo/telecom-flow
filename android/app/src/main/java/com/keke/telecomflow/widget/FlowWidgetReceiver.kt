package com.keke.telecomflow.widget

import android.content.Context
import android.util.Log
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.updateAll

/** 组件注册入口：`updatePeriodMillis="0"`，系统不做周期调度，刷新只由 Worker 收尾触发。 */
class FlowWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = FlowWidget()
}

/** 组件刷新唯一入口：Coordinator 成功路径末尾 `updateAll()`；失败/断开保留上次值。 */
class WidgetUpdater(private val context: Context) {
    suspend fun updateAll() {
        try {
            FlowWidget().updateAll(context)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "刷新小组件失败（保留上次值）", e)
        }
    }

    private companion object {
        const val TAG = "WidgetUpdater"
    }
}
