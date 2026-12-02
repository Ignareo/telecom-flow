package com.keke.telecomflow.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * 设置页跳转的系统 Intent 唯一构造点（纯构造、不启动）。
 *
 * 两个入口都只「跳系统页」，不静默申请：精确闹钟走 `ACTION_REQUEST_SCHEDULE_EXACT_ALARM`，
 * 白名单走系统列表页（PLAN §7.7）。抽成纯构造便于 instrumentation 断言 action/data，
 * 不必真的打开系统设置（S7）。
 */
object SettingsIntents {

    fun exactAlarmRequest(packageName: String): Intent =
        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))

    fun appDetails(packageName: String): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))

    fun batteryWhitelist(): Intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
}
