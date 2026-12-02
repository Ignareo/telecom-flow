package com.keke.telecomflow.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

/**
 * 显示层规格（PLAN §9，与官方小程序同屏文案一致）：数值与单位之间无空格，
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
        assertEquals("0GB", 0L.flowText())
    }

    @Test
    fun negativeFlow_isClampedToZero() {
        assertEquals("0GB", (-5L).flowText())
        assertEquals("0GB", (-500_000L).flowText())
    }

    @Test
    fun realBalance_81064657Kb_is7731Gb() {
        // 官方截图同屏值（77.3075 → 77.31）
        assertEquals("77.31GB", 81_064_657L.flowText())
    }

    @Test
    fun realBalance_81056859Kb_is773Gb() {
        // 我探针时刻的值（77.2999 → 77.30 → 去尾零 77.3）
        assertEquals("77.3GB", 81_056_859L.flowText())
    }

    @Test
    fun usedFlow_7577570Kb_is723Gb() {
        assertEquals("7.23GB", 7_577_570L.flowText())
    }

    @Test
    fun oneGbBoundary_exactly1024Mb_is1Gb() {
        assertEquals("1GB", (1024L * 1024L).flowText())
    }

    @Test
    fun justBelowOneGb_1023Mb_staysMb() {
        assertEquals("1023MB", (1023L * 1024L).flowText())
    }

    @Test
    fun justBelowOneGb_1023Point9Mb_roundsTo1024Mb() {
        // 1023.9 MB 按整数 MB 四舍五入 → 1024MB（不得跨单位）
        val kb = (1023.9 * 1024).toLong()
        assertEquals("1024MB", kb.flowText())
    }

    @Test
    fun subGb_512Mb_usesMb() {
        assertEquals("512MB", (512L * 1024L).flowText())
    }

    @Test
    fun smallNonZeroKb_usesMb() {
        assertEquals("1MB", 1024L.flowText())
        assertEquals("1MB", 512L.flowText())     // 0.5MB 四舍五入 → 1MB（单位仍为 MB）
        assertEquals("100MB", 102_400L.flowText())
    }

    // ---- 语音 ----
    @Test
    fun minutes_renderWithoutSpace() {
        assertEquals("6002分钟", 6002.minuteText())
        assertEquals("0分钟", 0.minuteText())
    }

    @Test
    fun nullMinutes_isDash() {
        assertEquals("—", (null as Int?).minuteText())
    }

    @Test
    fun negativeMinutes_areClamped() {
        assertEquals("0分钟", (-3).minuteText())
    }

    // ---- 金额 ----
    @Test
    fun arrear_trimsTrailingZero() {
        assertEquals("5175.1元", "5175.10".yuanText())
        assertEquals("0元", "0.00".yuanText())
        assertEquals("5175.1元", "5175.1".yuanText())
        assertEquals("8.8元", "8.80".yuanText())
    }

    @Test
    fun nullOrBlankYuan_isDash() {
        assertEquals("—", (null as String?).yuanText())
        assertEquals("—", "".yuanText())
        assertEquals("—", "   ".yuanText())
    }

    @Test
    fun nonNumericYuan_isKeptVerbatim() {
        assertEquals("待定元", "待定".yuanText())
    }

    // ---- 百分比 ----
    @Test
    fun percent_isRoundedInteger() {
        assertEquals("9%", 0.09.pctText())
        assertEquals("100%", 1.0.pctText())
        assertEquals("0%", 0.0.pctText())
        assertEquals("—", (null as Double?).pctText())
    }

    // ---- 陈旧度 ----
    @Test
    fun agoText_buckets() {
        val now = Instant.parse("2026-12-02T06:00:00Z")
        assertEquals("尚无数据", (null as Instant?).agoText(now))
        assertEquals("刚刚更新", now.minusSeconds(30).agoText(now))
        assertEquals("5 分钟前", now.minusSeconds(300).agoText(now))
        assertEquals("2 小时前", now.minusSeconds(2 * 3600).agoText(now))
    }
}
