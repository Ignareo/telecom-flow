package com.keke.telecomflow.ui

import android.content.Intent
import android.provider.Settings
import androidx.core.net.toUri

/**
 * 设置页跳转的系统 Intent 唯一构造点（纯构造、不启动）。
 *
 * 三个入口都只「跳系统页」，不静默申请：精确闹钟走 `ACTION_REQUEST_SCHEDULE_EXACT_ALARM`，
 * 通知权限走本应用通知设置页，白名单走系统列表页（PLAN §7.6 / §7.7）。抽成纯构造便于
 * instrumentation 断言 action/extra/data，不必真的打开系统设置（S7）。
 */
object SettingsIntents {

    fun exactAlarmRequest(packageName: String): Intent =
        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, "package:$packageName".toUri())

    fun appDetails(packageName: String): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri())

    /**
     * 本应用的通知设置页（PLAN §7.6：「去系统设置开启通知」的落点）。
     * `minSdk 36` 恒支持 `ACTION_APP_NOTIFICATION_SETTINGS` + `EXTRA_APP_PACKAGE`，无需兼容分支。
     */
    fun notificationSettings(packageName: String): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)

    fun batteryWhitelist(): Intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)

    /**
     * 本机流量统计的「使用情况访问」授权页（PLAN §8 本地数据源）。
     * 只跳系统页：`PACKAGE_USAGE_STATS` 是 system-level appop，三方 App 不能自授，也不做静默重试。
     */
    fun usageAccessSettings(): Intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
}
