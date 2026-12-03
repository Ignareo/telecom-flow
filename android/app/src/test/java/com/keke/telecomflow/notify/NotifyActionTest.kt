package com.keke.telecomflow.notify

import com.keke.telecomflow.core.Consts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S2 / N2 的单测层覆盖：通知开关与权限的三种组合落在唯一判定点 [notifyAction] 上。
 * 「不建常驻通知」在执行层体现为 `CANCEL`（cancel 且不 notify），「权限被拒」体现为
 * `SKIP_PERMISSION_DENIED`（不 notify、不调权限请求）——两者都不进入 `SHOW` 分支。
 *
 * F6：撤销哪些 id 也只有一个判定点 [cancelIdsFor]（纯函数），执行层只做薄调用。
 */
class NotifyActionTest {

    @Test
    fun switchOn_withPermission_shows() {
        assertEquals(NotifyAction.SHOW, notifyAction(enabled = true, canPost = true))
    }

    @Test
    fun switchOff_cancels_evenWithPermission() {
        // N2：开关关闭时即使有权限也不展示，只 cancel
        assertEquals(NotifyAction.CANCEL, notifyAction(enabled = false, canPost = true))
        assertEquals(NotifyAction.CANCEL, notifyAction(enabled = false, canPost = false))
    }

    @Test
    fun switchOn_permissionDenied_degradesWithoutNotifying() {
        assertEquals(NotifyAction.SKIP_PERMISSION_DENIED, notifyAction(enabled = true, canPost = false))
    }

    // ---- F6：id 归一 + 撤销集合 ----

    @Test
    fun notificationIds_areSingleSourced() {
        // 1001 引用 Consts 的同一常量；1002 只在 NotificationIds 定义一次
        assertEquals(Consts.NOTIFICATION_ID, NotificationIds.ONGOING)
        assertEquals(1001, NotificationIds.ONGOING)
        assertEquals(1002, NotificationIds.REIMPORT)
        assertTrue("常驻与重导入必须是不同 id", NotificationIds.ONGOING != NotificationIds.REIMPORT)
    }

    @Test
    fun cancelIds_show_onlyClearsStaleReimport() {
        // 常驻通知刚被 notify 覆盖 → 只撤可能滞留的重导入提示，不撤刚建的常驻通知
        assertEquals(listOf(NotificationIds.REIMPORT), cancelIdsFor(NotifyAction.SHOW))
        assertEquals(listOf(1002), cancelIdsFor(NotifyAction.SHOW))
    }

    @Test
    fun cancelIds_cancelAndPermissionDenied_clearBothIds() {
        val expected = listOf(NotificationIds.ONGOING, NotificationIds.REIMPORT)
        assertEquals("开关关闭：1001 与 1002 都要撤", expected, cancelIdsFor(NotifyAction.CANCEL))
        assertEquals(
            "权限被拒按「关」降级：1001 与 1002 都要撤",
            expected,
            cancelIdsFor(NotifyAction.SKIP_PERMISSION_DENIED),
        )
        assertEquals(listOf(1001, 1002), expected)
    }

    /** 状态矩阵全格子：每个 [NotifyAction] 都必须有明确的撤销集合，且不能为空/重复。 */
    @Test
    fun cancelIds_coversEveryNotifyAction() {
        for (action in NotifyAction.values()) {
            val ids = cancelIdsFor(action)
            assertTrue("$action 的撤销集合不得为空", ids.isNotEmpty())
            assertEquals("$action 的撤销集合不得重复", ids.distinct(), ids)
            assertTrue("$action 只允许 1001 / 1002", ids.all { it == 1001 || it == 1002 })
        }
        assertEquals("SHOW 不撤常驻通知", 1, cancelIdsFor(NotifyAction.SHOW).size)
        assertEquals("降级路径两条都撤", 2, cancelIdsFor(NotifyAction.CANCEL).size)
    }
}
