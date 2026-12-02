package com.keke.telecomflow.notify

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * S2 / N2 的单测层覆盖：通知开关与权限的三种组合落在唯一判定点 [notifyAction] 上。
 * 「不建常驻通知」在执行层体现为 `CANCEL`（cancel 且不 notify），「权限被拒」体现为
 * `SKIP_PERMISSION_DENIED`（不 notify、不调权限请求）——两者都不进入 `SHOW` 分支。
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
}
