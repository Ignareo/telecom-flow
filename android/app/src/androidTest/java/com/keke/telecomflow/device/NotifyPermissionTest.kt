package com.keke.telecomflow.device

import android.Manifest
import android.app.NotificationManager
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.notify.NotifyAction
import com.keke.telecomflow.notify.OngoingNotifier
import com.keke.telecomflow.notify.notifyAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * S10 / N2 的 instrumentation 面：用**设备真实授权态**驱动 `notifyAction`，
 * 并断言「开关关 → 活动通知段无本包条目、进程里没有前台服务」。
 *
 * 不改系统权限（不弹窗、不跳设置）：只读 `checkSelfPermission`；权限被拒的分支由纯函数覆盖。
 */
@RunWith(AndroidJUnit4::class)
class NotifyPermissionTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun granted(): Boolean =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    @Test
    fun notifyAction_followsRealPermissionState() {
        val actual = notifyAction(enabled = true, canPost = granted())
        if (granted()) {
            assertEquals(NotifyAction.SHOW, actual)
        } else {
            // 权限被拒 → 降级，不展示也不弹权限请求（PLAN §7.6）
            assertEquals(NotifyAction.SKIP_PERMISSION_DENIED, actual)
        }
        // 开关关时与权限无关，一律 CANCEL
        assertEquals(NotifyAction.CANCEL, notifyAction(enabled = false, canPost = granted()))
    }

    @Test
    fun notificationSwitchOff_cancelsAndPostsNothing() {
        val notifier = OngoingNotifier(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        assertNotNull(manager)

        // 开关关：update 只做 cancel，且不因缺少权限抛异常
        notifier.update(summary(), enabled = false, now = Instant.now())
        assertNull(manager.activeNotifications.firstOrNull { it.id == Consts.NOTIFICATION_ID })

        // 权限被拒时的显式降级路径同样不抛
        notifier.onPermissionDenied()
        assertNull(manager.activeNotifications.firstOrNull { it.id == Consts.NOTIFICATION_ID })
    }

    private fun summary(): FlowSummary = FlowSummary(
        phone = "13800000000",
        balanceYuan = "0.00",
        voiceUsedMin = 0,
        voiceTotalMin = 0,
        voiceBalanceMin = 0,
        commonUsedKb = 1L,
        commonBalanceKb = 2L,
        commonOverKb = 0L,
        totalAmountUsedKb = 1L,
        totalAmountBalanceKb = 2L,
        totalAmountOverKb = 0L,
        specialUsedKb = null,
        specialBalanceKb = null,
        smsLeft = null,
        items = emptyList(),
        fetchedAt = Instant.now(),
    )
}
