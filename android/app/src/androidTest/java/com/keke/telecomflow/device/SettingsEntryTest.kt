package com.keke.telecomflow.device

import android.content.Intent
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.keke.telecomflow.ui.SettingsIntents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * S7 白名单 / 精确闹钟引导的可断言替代：**只断言 Intent 构造**，不打开系统设置、不改任何设备状态。
 *
 * 「点入口不崩」的执行面由 `SettingsIntents` 唯一构造点 + `MainActivity` 的 try/catch 兜底保证；
 * 真机点击属于交互路径，验收时人工确认（见回执「首条补测命令」）。
 */
@RunWith(AndroidJUnit4::class)
class SettingsEntryTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun batteryWhitelist_intentTargetsSystemListPage() {
        val intent = SettingsIntents.batteryWhitelist()
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, intent.action)
        // 只能跳列表页：不得携带 package: data（携带即为「静默申请」那一档，PLAN §7.7 明确禁止）
        assertEquals(null, intent.data)
    }

    @Test
    fun exactAlarmRequest_intentTargetsPackageUri() {
        val intent = SettingsIntents.exactAlarmRequest(context.packageName)
        assertEquals(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, intent.action)
        assertEquals("package:${context.packageName}", intent.data.toString())
    }

    @Test
    fun fallbackAppDetails_isResolvable() {
        val intent = SettingsIntents.appDetails(context.packageName)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
        assertNotNull(context.packageManager.resolveActivity(intent, 0))
    }

    @Test
    fun notificationSettings_intentOpensThisAppNotificationPage() {
        // H1：通知权限被拒时，「去系统设置开启通知」必须落本应用通知设置页（不是电池白名单页）
        val pkg = context.packageName
        val intent = SettingsIntents.notificationSettings(pkg)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, intent.action)
        assertEquals(pkg, intent.getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }

    @Test
    fun settingsIntents_doNotRequestBatteryPermissionSilently() {
        // 白名单入口只跳系统页，绝不使用需要 REQUEST_IGNORE_BATTERY_OPTIMIZATIONS 的「静默申请」action
        val intent = SettingsIntents.batteryWhitelist()
        val silent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        assertTrue("白名单入口不得使用静默申请 action", intent.action != silent.action)
    }
}
