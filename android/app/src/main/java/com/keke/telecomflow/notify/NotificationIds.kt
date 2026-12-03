package com.keke.telecomflow.notify

import com.keke.telecomflow.core.Consts

/**
 * 通知 id 的唯一出处（F6）：常驻通知与重导入提示。
 *
 * 1001 不再另定义，直接引用 [Consts.NOTIFICATION_ID]（全项目常量唯一出处在 `core/Consts.kt`）；
 * 1002 只在本文件出现一次，其它地方一律引用 [REIMPORT]。
 */
object NotificationIds {

    /** 常驻通知：与 `Consts.NOTIFICATION_ID` 同一 id，不复制字面量。 */
    val ONGOING: Int = Consts.NOTIFICATION_ID

    /** 「token 已失效，需要重新导入」提示。 */
    const val REIMPORT: Int = 1002
}

/**
 * 「该撤销哪些 id」的唯一判定点（纯函数，单测直接断言）。
 *
 * - `SHOW`：常驻通知刚被 `notify` 覆盖，只撤掉可能滞留的重导入提示；
 * - `CANCEL` / `SKIP_PERMISSION_DENIED`：走 cancel / 降级路径，两条都要清干净。
 */
internal fun cancelIdsFor(action: NotifyAction): List<Int> = when (action) {
    NotifyAction.SHOW -> listOf(NotificationIds.REIMPORT)
    NotifyAction.CANCEL -> listOf(NotificationIds.ONGOING, NotificationIds.REIMPORT)
    NotifyAction.SKIP_PERMISSION_DENIED -> listOf(NotificationIds.ONGOING, NotificationIds.REIMPORT)
}
