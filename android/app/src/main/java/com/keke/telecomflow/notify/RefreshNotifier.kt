package com.keke.telecomflow.notify

import com.keke.telecomflow.data.model.FlowSummary
import java.time.Instant

/**
 * 通知出口（Coordinator 依赖的唯一缝）：
 * - `update(enabled = false)` 必须 `cancel()` 且**不重建**常驻通知（S2 / N2）；
 * - 权限被拒时只降级（吞掉展示），绝不调起权限请求；后台路径不抛异常。
 */
interface RefreshNotifier {

    fun update(summary: FlowSummary, enabled: Boolean, now: Instant)

    /** 重导入入口：只在 Coordinator 判定「未展示过」后调用一次（N4 的 false→true 去重真源）。 */
    fun showReimportEntry()

    fun cancel()

    /** 权限被拒时的降级动作（只记日志 + cancel，绝不调起权限请求）。 */
    fun onPermissionDenied()
}

/** 通知动作的唯一判定点（纯函数，单测直接断言三种组合）。 */
enum class NotifyAction {
    /** 开关开 + 有权限：展示/更新常驻通知。 */
    SHOW,

    /** 开关关：取消已有通知，不重建。 */
    CANCEL,

    /** 开关开但权限被拒：按「关」降级，不展示也不调权限请求。 */
    SKIP_PERMISSION_DENIED,
}

fun notifyAction(enabled: Boolean, canPost: Boolean): NotifyAction = when {
    !enabled -> NotifyAction.CANCEL
    canPost -> NotifyAction.SHOW
    else -> NotifyAction.SKIP_PERMISSION_DENIED
}
