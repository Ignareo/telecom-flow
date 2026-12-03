package com.keke.telecomflow.ui

import com.keke.telecomflow.data.model.ScheduleState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F5 通知权限门的五维矩阵（PLAN §7.6）：只有「状态已就绪 + 已有内容 + 未授权 +
 * 通知开关为开 + 从未问过」全部满足才申请，任一项不满足都不弹窗（拒绝后不反复弹窗）。
 */
class NotificationPromptTest {

    private val ready = ScheduleState()

    @Test
    fun allConditionsMet_requests() {
        assertTrue(
            shouldRequestNotificationPermission(state = ready, granted = false, hasSummary = true),
        )
    }

    @Test
    fun stateNotLoaded_doesNotRequest() {
        assertFalse(
            shouldRequestNotificationPermission(state = null, granted = false, hasSummary = true),
        )
    }

    @Test
    fun noSummaryYet_doesNotRequest() {
        assertFalse(
            shouldRequestNotificationPermission(state = ready, granted = false, hasSummary = false),
        )
    }

    @Test
    fun alreadyGranted_doesNotRequest() {
        assertFalse(
            shouldRequestNotificationPermission(state = ready, granted = true, hasSummary = true),
        )
    }

    @Test
    fun notificationsDisabled_doesNotRequest() {
        assertFalse(
            shouldRequestNotificationPermission(
                state = ready.copy(notificationsEnabled = false),
                granted = false,
                hasSummary = true,
            ),
        )
    }

    @Test
    fun alreadyAsked_doesNotRequest() {
        assertFalse(
            shouldRequestNotificationPermission(
                state = ready.copy(notificationPermissionAsked = true),
                granted = false,
                hasSummary = true,
            ),
        )
    }
}
