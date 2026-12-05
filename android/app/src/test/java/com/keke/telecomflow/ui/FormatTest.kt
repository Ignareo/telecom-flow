package com.keke.telecomflow.ui

import com.keke.telecomflow.data.model.FlowItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.time.Instant
import java.util.Locale

/**
 * 显示层规格（PLAN §9，v1.6 按设计原型对齐）：数值与单位之间留一个空格，
 * 流量 ≥1GB 两位小数去尾零、<1GB 用整数 MB，语音整数分钟，金额去尾零加「元」。
 */
class FormatTest {

    // ---- 流量 ----
    @Test
    fun nullFlow_isDash() {
        assertEquals("—", (null as Long?).flowText())
        assertEquals("—", (null as Long?).kbText())
        assertEquals("—", (null as Long?).gbText())
    }

    @Test
    fun zeroFlow_isZeroGb() {
        assertEquals("0 GB", 0L.flowText())
    }

    @Test
    fun negativeFlow_isClampedToZero() {
        assertEquals("0 GB", (-5L).flowText())
        assertEquals("0 GB", (-500_000L).flowText())
    }

    @Test
    fun realBalance_81064657Kb_is7731Gb() {
        // 官方截图同屏值（77.3075 → 77.31）
        assertEquals("77.31 GB", 81_064_657L.flowText())
    }

    @Test
    fun realBalance_81056859Kb_is773Gb() {
        // 我探针时刻的值（77.2999 → 77.30 → 去尾零 77.3）
        assertEquals("77.3 GB", 81_056_859L.flowText())
    }

    @Test
    fun usedFlow_7577570Kb_is723Gb() {
        assertEquals("7.23 GB", 7_577_570L.flowText())
    }

    @Test
    fun oneGbBoundary_exactly1024Mb_is1Gb() {
        assertEquals("1 GB", (1024L * 1024L).flowText())
    }

    @Test
    fun justBelowOneGb_1023Mb_staysMb() {
        assertEquals("1023 MB", (1023L * 1024L).flowText())
    }

    @Test
    fun justBelowOneGb_1023Point9Mb_roundsTo1024Mb() {
        // 1023.9 MB 按整数 MB 四舍五入 → 1024MB（不得跨单位）
        val kb = (1023.9 * 1024).toLong()
        assertEquals("1024 MB", kb.flowText())
    }

    @Test
    fun subGb_512Mb_usesMb() {
        assertEquals("512 MB", (512L * 1024L).flowText())
    }

    @Test
    fun smallNonZeroKb_usesMb() {
        assertEquals("1 MB", 1024L.flowText())
        assertEquals("1 MB", 512L.flowText())     // 0.5MB 四舍五入 → 1MB（单位仍为 MB）
        assertEquals("100 MB", 102_400L.flowText())
    }

    // ---- 语音 ----
    @Test
    fun minutes_renderWithoutSpace() {
        assertEquals("6002 分钟", 6002.minuteText())
        assertEquals("0 分钟", 0.minuteText())
    }

    @Test
    fun nullMinutes_isDash() {
        assertEquals("—", (null as Int?).minuteText())
    }

    @Test
    fun negativeMinutes_areClamped() {
        assertEquals("0 分钟", (-3).minuteText())
    }

    // ---- 金额 ----
    @Test
    fun arrear_trimsTrailingZero() {
        assertEquals("5175.1 元", "5175.10".yuanText())
        assertEquals("0 元", "0.00".yuanText())
        assertEquals("5175.1 元", "5175.1".yuanText())
        assertEquals("8.8 元", "8.80".yuanText())
    }

    @Test
    fun nullOrBlankYuan_isDash() {
        assertEquals("—", (null as String?).yuanText())
        assertEquals("—", "".yuanText())
        assertEquals("—", "   ".yuanText())
    }

    @Test
    fun nonNumericYuan_isKeptVerbatim() {
        assertEquals("待定 元", "待定".yuanText())
    }

    // ---- 百分比 ----
    @Test
    fun percent_hasOneDecimalTrimmed() {
        assertEquals("8.8%", 0.088.pctText())
        assertEquals("9%", 0.09.pctText())
        assertEquals("100%", 1.0.pctText())
        assertEquals("0%", 0.0.pctText())
        assertEquals("—", (null as Double?).pctText())
    }

    @Test
    fun signedPercent_hasSignAndOneDecimal() {
        // 正值带 +、零带 +、负值带 -；一位小数、点号小数点（Locale.ROOT）
        assertEquals("+8.5%", 0.085.signedPctText())
        assertEquals("+0.0%", 0.0.signedPctText())
        assertEquals("-2.0%", (-0.02).signedPctText())
        assertEquals("+15.0%", 0.15.signedPctText())
        assertEquals("+100.0%", 1.0.signedPctText())
        assertEquals("—", (null as Double?).signedPctText())
    }

    @Test
    fun signedPercent_keepsDotDecimalUnderGermanLocale() {
        val original = Locale.getDefault()
        Locale.setDefault(Locale.GERMANY)   // 德语区域用逗号做小数点：不得渗进文案
        try {
            assertEquals("+8.5%", 0.085.signedPctText())
            assertEquals("-2.0%", (-0.02).signedPctText())
        } finally {
            Locale.setDefault(original)
        }
    }

    // ---- 短信 ----
    @Test
    fun smsLeft_nullMeansOperatorDidNotProvide() {
        assertEquals("运营商未提供", (null as Int?).smsText())
        assertEquals("100 条", 100.smsText())
        assertEquals("0 条", 0.smsText())
    }

    // ---- 流量包明细（F12：rightTitleEnd 有则追加、无则不留多余空格） ----
    private fun item(rightTitleEnd: String?): FlowItem = FlowItem(
        title = "国内通用流量",
        leftTitle = "已用",
        leftTitleHh = "7.23GB",
        rightTitle = "剩余",
        rightTitleHh = "77.30GB",
        rightTitleEnd = rightTitleEnd,
        usedKb = 7_577_570L,
        balanceKb = 81_056_859L,
        totalKb = 88_634_429L,
    )

    @Test
    fun detailLine_appendsRightTitleEndWhenPresent() {
        assertEquals("已用 7.23GB ／ 剩余 77.30GB/84.53GB", item("/84.53GB").detailLine())
    }

    @Test
    fun detailLine_withoutRightTitleEnd_hasNoTrailingSpaceNorNullLiteral() {
        val line = item(null).detailLine()
        assertEquals("已用 7.23GB ／ 剩余 77.30GB", line)
        assertEquals(line, line.trimEnd())            // 不得留尾随空格
        assertFalse(line.contains("null"))
    }

    // ---- 陈旧度 ----
    @Test
    fun maskPhone_keepsHeadAndTail() {
        assertEquals("138 ···· 0000", "13800000000".maskPhone())
        assertEquals("12345", "12345".maskPhone())          // 不足 7 位原样
        assertEquals("—", "—".maskPhone())                  // 占位符原样
    }

    @Test
    fun specialFlowText_requiresBothValues() {
        assertEquals("已用 2 GB / 剩余 512 MB", specialFlowText(2_097_152L, 524_288L))
        assertEquals("—", specialFlowText(null, 524_288L))
        assertEquals("—", specialFlowText(2_097_152L, null))
        assertEquals("—", specialFlowText(null, null))
    }

    @Test
    fun agoText_buckets() {
        val now = Instant.parse("2026-12-02T06:00:00Z")
        assertEquals("尚无数据", (null as Instant?).agoText(now))
        assertEquals("刚刚更新", now.minusSeconds(30).agoText(now))
        assertEquals("5 分钟前", now.minusSeconds(300).agoText(now))
        assertEquals("2 小时前", now.minusSeconds(2 * 3600).agoText(now))
    }

    // ---- 本机用量（PLAN §9：新增 3 个纯函数，首页卡片与设置页共用） ----

    @Test
    fun signedFlowText_nullIsDash() {
        assertEquals("—", (null as Long?).signedFlowText())
    }

    @Test
    fun signedFlowText_zeroHasNoSign() {
        assertEquals("0 GB", 0L.signedFlowText())
    }

    @Test
    fun signedFlowText_positiveKeepsPlus() {
        assertEquals("+1 MB", 1_234L.signedFlowText())
        assertEquals("+1 GB", (1024L * 1024L).signedFlowText())
    }

    @Test
    fun signedFlowText_negativeKeepsMinus() {
        assertEquals("-1 MB", (-1_234L).signedFlowText())
        assertEquals("-1 GB", (-(1024L * 1024L)).signedFlowText())
        assertEquals("-280 MB", (-(280L * 1024L)).signedFlowText())
    }

    @Test
    fun coverageText_nullIsDash() {
        assertEquals("—", coverageText(null))
    }

    @Test
    fun coverageText_underOneHour() {
        assertEquals("不足 1 小时", coverageText(0L))
    }

    @Test
    fun coverageText_hoursUnderOneDay() {
        assertEquals("1 小时", coverageText(1L))
        assertEquals("23 小时", coverageText(23L))
    }

    @Test
    fun coverageText_daysWithOptionalHours() {
        assertEquals("1 天", coverageText(24L))
        assertEquals("1 天 1 小时", coverageText(25L))
        assertEquals("2 天", coverageText(48L))
        assertEquals("3 天 13 小时", coverageText(85L))
    }

    @Test
    fun coverageText_negativeIsClampedToZero() {
        assertEquals("不足 1 小时", coverageText(-5L))
    }

    @Test
    fun elapsedText_matchesCoverageText() {
        assertEquals("—", elapsedText(null))
        assertEquals("不足 1 小时", elapsedText(0L))
        assertEquals("23 小时", elapsedText(23L))
        assertEquals("1 天", elapsedText(24L))
        assertEquals("1 天 1 小时", elapsedText(25L))
        assertEquals("2 天", elapsedText(48L))
        assertEquals("不足 1 小时", elapsedText(-1L))
    }

    // ---- 设置页阈值标签（30/50/100MB，唯一格式化出口） ----

    @Test
    fun thresholdText_isWholeMb() {
        assertEquals("30 MB", (30L * 1024L).thresholdText())
        assertEquals("50 MB", (50L * 1024L).thresholdText())
        assertEquals("100 MB", (100L * 1024L).thresholdText())
    }

    @Test
    fun thresholdText_nullIsDash() {
        assertEquals("—", (null as Long?).thresholdText())
    }

    // ---- Y 轴刻度：只显示数字（7 / 3.2 / 0，无 G/GB/M 单位） ----

    @Test
    fun axisLabel_zeroIsPlainZero() {
        assertEquals("0", 0L.axisLabel())
        assertEquals("—", (null as Long?).axisLabel())
    }

    @Test
    fun axisLabel_halfGb_keepsOneDecimal() {
        assertEquals("0.5", (512L * 1024L).axisLabel())
    }

    @Test
    fun axisLabel_threePointTwoGb_trimsTo3_2() {
        assertEquals("3.2", (3_355_443L).axisLabel())
    }

    @Test
    fun axisLabel_integerGb_hasNoDecimal() {
        assertEquals("7", (7L * 1024L * 1024L).axisLabel())
        assertEquals("100", (100L * 1024L * 1024L).axisLabel())
    }
}
