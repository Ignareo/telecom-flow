package com.keke.telecomflow.data.model

import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.serial.DurationMillisSerializer
import com.keke.telecomflow.data.serial.InstantIso8601Serializer
import com.keke.telecomflow.data.serial.LocalDateYmdSerializer
import com.keke.telecomflow.data.serial.NullableInstantSerializer
import kotlinx.serialization.Serializable
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

@Serializable
data class RequestConsts(
    val source: String,
    val sourcePassword: String,
    val shopId: String,
)

@Serializable
data class AuthCredential(
    val phone: String,
    val token: String,
    val provinceCode: String,
    val cityCode: String,
    val clientType: String,                 // 导入时已解析为最终有效值
    val userAgent: String,                  // 同上
    val consts: RequestConsts,              // 同上
    @Serializable(with = InstantIso8601Serializer::class) val at: Instant,          // payload 的 at（带 offset 解析）
    @Serializable(with = InstantIso8601Serializer::class) val importedAt: Instant,  // 仅 UI 展示「已使用 x 天」
    val importId: String,                   // App 生成，每次有效导入一个新 UUID
)

@Serializable
data class FlowItem(
    val title: String,
    val leftTitle: String,
    val leftTitleHh: String?,
    val rightTitle: String,
    val rightTitleHh: String?,
    val rightTitleEnd: String?,
    val usedKb: Long?,
    val balanceKb: Long?,
    val totalKb: Long?,
)

@Serializable
data class FlowSummary(
    val phone: String,
    val balanceYuan: String?,               // 接口原样字符串；缺失 null，不写 "0"
    val voiceUsedMin: Int?,
    val voiceTotalMin: Int?,
    val voiceBalanceMin: Int?,
    val commonUsedKb: Long?,
    val commonBalanceKb: Long?,
    val commonOverKb: Long?,
    val totalAmountUsedKb: Long?,
    val totalAmountBalanceKb: Long?,
    val totalAmountOverKb: Long?,
    val specialUsedKb: Long?,
    val specialBalanceKb: Long?,
    val smsLeft: Int?,                      // null = 运营商未提供
    /** 当前欠费（PLAN §5.3 修订 v1.4）：`indexBalanceDataInfo.arrear` 非空优先，否则回落 `balance`。 */
    val arrearYuan: String? = null,
    /** 通用语音剩余/已用（分钟）：`voiceInfo.voiceBars` 中标题含「通用」的条目；无则回落合计值。 */
    val voiceGeneralBalanceMin: Int? = null,
    val voiceGeneralUsedMin: Int? = null,
    /** 专用语音剩余（分钟）：`voiceBars` 中标题含「专用」的条目，UI 明细单列。 */
    val voiceDedicatedBalanceMin: Int? = null,
    val items: List<FlowItem>,
    @Serializable(with = InstantIso8601Serializer::class) val fetchedAt: Instant,   // UI 镜像，不参与闸门
) {
    // 计算属性：输入不齐为 null，不落盘（kotlinx.serialization 不序列化 getter）
    val commonTotalKb: Long?
        get() = if (commonUsedKb != null && commonBalanceKb != null) commonUsedKb + commonBalanceKb else null

    val totalAmountTotalKb: Long?
        get() = if (totalAmountUsedKb != null && totalAmountBalanceKb != null) totalAmountUsedKb + totalAmountBalanceKb else null
}

/**
 * first-of-day 不可变：同一 date 只保留当天首次成功写入的那条。
 * at 是采样时刻，供 §3.6 的日差窗口与归一化使用。
 */
@Serializable
data class DailySnapshot(
    @Serializable(with = LocalDateYmdSerializer::class) val date: LocalDate,
    @Serializable(with = InstantIso8601Serializer::class) val at: Instant,
    val commonUsedKb: Long,
    val commonBalanceKb: Long,
    val totalAmountUsedKb: Long,
)

/**
 * 调度状态：闸门唯一状态源（PLAN §7.8）。
 * 末尾字段是设置镜像（quietHoursEnabled / notificationsEnabled / exactAlarmEnabled /
 * notificationPermissionAsked），与调度字段同文件（保持 4 个 preferences_pb 不变）。
 */
@Serializable
data class ScheduleState(
    @Serializable(with = NullableInstantSerializer::class) val lastAttemptAt: Instant? = null,
    @Serializable(with = NullableInstantSerializer::class) val lastSuccessAt: Instant? = null,
    val failStreak: Int = 0,
    @Serializable(with = DurationMillisSerializer::class) val baseInterval: Duration = Duration.ofMinutes(15),
    @Serializable(with = NullableInstantSerializer::class) val nextEligibleAt: Instant? = null,
    val needsReimport: Boolean = false,
    val reimportPrompted: Boolean = false,
    @Serializable(with = NullableInstantSerializer::class) val nextAlarmAt: Instant? = null,
    val acknowledgedImportId: String? = null,
    val quietHoursEnabled: Boolean = true,
    val notificationsEnabled: Boolean = true,
    val exactAlarmEnabled: Boolean = false,
    /** 通知权限是否已经由前台 Activity 申请过一次（PLAN §7.6：拒绝后不反复弹窗）。 */
    val notificationPermissionAsked: Boolean = false,
    /** 小组件外观镜像（PLAN §9 v2.0）：卡片底色不透明度百分比（0–100）。调度不读，只供组件渲染。 */
    val widgetOpacityPct: Int = Consts.WIDGET_DEFAULT_OPACITY_PCT,
    /** 小组件双列布局的「今日已用」列开关（默认开；关 → 单值布局）。 */
    val widgetShowToday: Boolean = true,
    /** 小组件右上刷新图标开关（默认开；关 → 信息区即全部可点区域）。 */
    val widgetShowRefresh: Boolean = true,
    /** 对账「视为一致」阈值（KB，默认 50MB；30/50/100 三档）。调度不读，只供展示判定。 */
    val reconcileEqualKb: Long = Consts.RECONCILE_EQUAL_KB,
)

/** 有效导入后的复位（PLAN §5.5 第 3 步）：三处调用点共用，禁止各写一套字段组。 */
fun ScheduleState.resetAfterImport(importId: String): ScheduleState = copy(
    needsReimport = false,
    reimportPrompted = false,
    failStreak = 0,
    nextEligibleAt = null,
    acknowledgedImportId = importId,
)

/** 凭据损坏后的复位（§3.3 / N7）：保留 lastAttemptAt（本次已出网），清退避与重导入提示去重位。 */
fun ScheduleState.resetAfterCorruption(): ScheduleState = copy(
    needsReimport = true,
    reimportPrompted = false,
    failStreak = 0,
    nextEligibleAt = null,
)

/** DataStore 读写用的常量默认值：只在导入时解析一次。 */
object ImportDefaults {
    const val CLIENT_TYPE: String = "#12.2.0#channel50#iPhone 14 Pro#"
    const val USER_AGENT: String = "P216010901"
    const val SOURCE: String = "110003"
    const val SOURCE_PASSWORD: String = "Sid98s"
    const val SHOP_ID: String = "20002"
    const val PAYLOAD_VERSION: Int = 2
}
