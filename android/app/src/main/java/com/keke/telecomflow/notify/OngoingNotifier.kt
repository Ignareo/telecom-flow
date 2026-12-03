package com.keke.telecomflow.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.util.Log
import com.keke.telecomflow.MainActivity
import com.keke.telecomflow.alarm.ManualRefreshReceiver
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.ui.agoText
import com.keke.telecomflow.ui.gbText
import java.time.Instant

/**
 * 常驻通知：`NotificationManager.notify` + `setOngoing(true)`，**不用前台服务**（PLAN §7.6）。
 *
 * 三种输入组合由 [notifyAction] 一处判定：开关关 → `cancel()` 且不重建（S2 / N2）；
 * 开关开但权限被拒 → 按「关」降级，只记日志不弹窗；权限请求只由前台 Activity 发起。
 */
class OngoingNotifier(private val context: Context) : RefreshNotifier {

    private val manager: NotificationManager? = context.getSystemService(NotificationManager::class.java)

    override fun update(summary: FlowSummary, enabled: Boolean, now: Instant) {
        val action = notifyAction(enabled, canPost())
        if (action != NotifyAction.SHOW) {
            // 关闭 → cancel；权限被拒 → 同一降级路径（cancel + 日志），两条都不重建通知
            if (action == NotifyAction.SKIP_PERMISSION_DENIED) onPermissionDenied() else cancel()
            return
        }

        ensureChannel()
        val contentIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val refreshIntent = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, ManualRefreshReceiver::class.java)
                .setAction(ManualRefreshReceiver.ACTION_MANUAL_REFRESH),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("剩余通用流量 ${summary.commonBalanceKb.gbText()}")
            .setContentText("上次更新：${summary.fetchedAt.agoText(now)}")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(context, android.R.drawable.ic_menu_rotate),
                    "刷新",
                    refreshIntent,
                ).build(),
            )
            .build()
        manager?.notify(NotificationIds.ONGOING, notification)
        // 常驻通知重建成功 → 撤掉可能滞留的「token 已失效」提示（否则 1002 长期不退）
        cancelAll(cancelIdsFor(NotifyAction.SHOW))
    }

    override fun showReimportEntry() {
        if (!canPost()) {
            onPermissionDenied()
            return
        }
        ensureChannel()
        val openApp = PendingIntent.getActivity(
            context,
            1,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("token 已失效，需要重新导入")
            .setContentText("粘贴电脑端新生成的 token_v2.json 即可恢复刷新")
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(openApp)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(context, android.R.drawable.ic_menu_upload),
                    "重新导入",
                    openApp,
                ).build(),
            )
            .build()
        manager?.notify(NotificationIds.REIMPORT, notification)
    }

    override fun cancel() {
        // 关闭开关 / 权限被拒：常驻通知与重导入提示都要清掉（S2 / N2）
        cancelAll(cancelIdsFor(NotifyAction.CANCEL))
    }

    /** 撤销集合只由 [cancelIdsFor] 决定，这里只做 Android 侧的薄调用。 */
    private fun cancelAll(ids: List<Int>) {
        for (id in ids) {
            manager?.cancel(id)
        }
    }

    /** 降级路径：只在 App 内提示，不反复弹窗、不后台调权限（PLAN §7.6）。 */
    override fun onPermissionDenied() {
        Log.i(TAG, "通知权限被拒，降级为「仅组件 + App 内」")
        cancel()
    }

    /** 后台路径唯一允许的动作：检测并降级，绝不调起权限请求。 */
    private fun canPost(): Boolean {
        val granted = context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        return granted && manager != null
    }

    private fun ensureChannel() {
        if (manager == null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "流量状态",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "常驻显示剩余通用流量"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private companion object {
        const val CHANNEL_ID = "flow_ongoing"
        const val TAG = "OngoingNotifier"
    }
}
