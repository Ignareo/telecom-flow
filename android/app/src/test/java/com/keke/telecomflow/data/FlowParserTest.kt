package com.keke.telecomflow.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * N10 / S12：缺节点一律 null（不得用 0 兜底），`flowList` 四分支数值正确，
 * 分支 ② 的规则推导零不扩散到缺节点场景。
 */
class FlowParserTest {

    private val fetchedAt: Instant = Instant.parse("2026-03-01T04:05:06Z")
    private val phone = "13800000000"

    private fun root(json: String): JsonObject = Json.parseToJsonElement(json) as JsonObject

    private val fullPayload = """
        {"responseData":{"resultCode":"0000","data":{
          "flowInfo":{
            "commonFlow":{"used":123,"balance":456,"over":0},
            "totalAmount":{"used":1000,"balance":2000,"over":0},
            "specialAmount":{"used":10,"balance":20},
            "flowList":[
              {"title":"国内通用流量","leftTitle":"已用","leftTitleHh":"10.5GB","rightTitle":"剩余","rightTitleHh":"5.5GB"},
              {"title":"已超量包","leftTitle":"已超出","leftTitleHh":"2GB","rightTitle":"","rightTitleHh":""},
              {"title":"达量降速","leftTitle":"已用","leftTitleHh":"20GB","rightTitle":"不限量"},
              {"title":"无数值项","leftTitle":"","leftTitleHh":null,"rightTitle":"无","rightTitleHh":null}
            ]
          },
          "voiceInfo":{"voiceDataInfo":{"used":30,"total":100,"balance":70}},
          "balanceInfo":{"indexBalanceDataInfo":{"balance":"12.34"}},
          "smsInfo":{"left":5}
        }}}
    """.trimIndent()

    @Test
    fun fullPayload_parsesAllFields() {
        val summary = FlowParser.parse(root(fullPayload), phone, fetchedAt)!!
        assertEquals(phone, summary.phone)
        assertEquals(123L, summary.commonUsedKb)
        assertEquals(456L, summary.commonBalanceKb)
        assertEquals(579L, summary.commonTotalKb)
        assertEquals(0L, summary.commonOverKb)
        assertEquals(1000L, summary.totalAmountUsedKb)
        assertEquals(2000L, summary.totalAmountBalanceKb)
        assertEquals(3000L, summary.totalAmountTotalKb)
        assertEquals(10L, summary.specialUsedKb)
        assertEquals(20L, summary.specialBalanceKb)
        assertEquals(30, summary.voiceUsedMin)
        assertEquals(100, summary.voiceTotalMin)
        assertEquals(70, summary.voiceBalanceMin)
        assertEquals("12.34", summary.balanceYuan)
        assertEquals(5, summary.smsLeft)
        assertEquals(fetchedAt, summary.fetchedAt)
    }

    @Test
    fun missingResponseDataOrData_returnsNull() {
        assertNull(FlowParser.parse(root("""{"headerInfos":{}}"""), phone, fetchedAt))
        assertNull(FlowParser.parse(root("""{"responseData":{"resultCode":"0000"}}"""), phone, fetchedAt))
    }

    @Test
    fun missingNodes_areNull() {
        val summary = FlowParser.parse(root("""{"responseData":{"data":{"flowInfo":{}}}}"""), phone, fetchedAt)!!
        assertNull(summary.commonUsedKb)
        assertNull(summary.commonBalanceKb)
        assertNull(summary.commonTotalKb)          // 输入不齐 → 计算属性也必须 null，不能得 0
        assertNull(summary.totalAmountTotalKb)
        assertNull(summary.voiceUsedMin)
        assertNull(summary.balanceYuan)            // 缺失不写 "0"
        assertNull(summary.smsLeft)                // 运营商没给短信节点
        assertTrue(summary.items.isEmpty())
    }

    @Test
    fun literalZero_isPreservedAsZero() {
        val summary = FlowParser.parse(root("""{"responseData":{"data":{"flowInfo":{"commonFlow":{"used":0,"balance":0}}}}}"""), phone, fetchedAt)!!
        assertEquals(0L, summary.commonUsedKb)
        assertEquals(0L, summary.commonBalanceKb)
        assertEquals(0L, summary.commonTotalKb)
    }


    @Test
    fun voiceBars_withoutGeneral_fallsBackToVoiceDataInfo() {
        val json = """
            {"responseData":{"data":{"voiceInfo":{
              "voiceDataInfo":{"used":"12","total":"8002","balance":"7990"},
              "voiceBars":[{"title":"专用语音","leftTitleHh":"0分钟","rightTitleHh":"2000分钟"}]
            }}}}
        """.trimIndent()
        val summary = FlowParser.parse(root(json), phone, fetchedAt)!!
        assertEquals(7_990, summary.voiceGeneralBalanceMin)   // 无「通用」条目 → 回落合计
        assertEquals(12, summary.voiceGeneralUsedMin)
        assertEquals(2_000, summary.voiceDedicatedBalanceMin)
    }

    @Test
    fun arrear_missingOrEmpty_fallsBackToBalance() {
        val missing = FlowParser.parse(
            root("""{"responseData":{"data":{"balanceInfo":{"indexBalanceDataInfo":{"balance":"0.00"}}}}}"""),
            phone, fetchedAt,
        )!!
        assertEquals("0.00", missing.arrearYuan)

        val empty = FlowParser.parse(
            root("""{"responseData":{"data":{"balanceInfo":{"indexBalanceDataInfo":{"balance":"8.80","arrear":""}}}}}"""),
            phone, fetchedAt,
        )!!
        assertEquals("8.80", empty.arrearYuan)

        val both = FlowParser.parse(
            root("""{"responseData":{"data":{"balanceInfo":{"indexBalanceDataInfo":{"balance":"0.00","arrear":"5175.10"}}}}}"""),
            phone, fetchedAt,
        )!!
        assertEquals("5175.10", both.arrearYuan)
    }

    /** 负向：字面 "0" 必须读成 0，空串必须读成 null —— 两者语义不能混（N10）。 */
    @Test
    fun literalZeroString_isZero_notNull() {
        val zero = FlowParser.parse(
            root("""{"responseData":{"data":{"voiceInfo":{"voiceDataInfo":{"used":"0","total":"0","balance":"0"}}}}}"""),
            phone, fetchedAt,
        )!!
        assertEquals(0, zero.voiceBalanceMin)
        assertEquals(0, zero.voiceTotalMin)
        assertEquals(0, zero.voiceUsedMin)
        assertEquals(0, zero.voiceGeneralBalanceMin)   // 回落路径也保留 0

        val empty = FlowParser.parse(
            root("""{"responseData":{"data":{"voiceInfo":{"voiceDataInfo":{"used":"","total":"","balance":""}}}}}"""),
            phone, fetchedAt,
        )!!
        assertNull(empty.voiceBalanceMin)
        assertNull(empty.voiceGeneralBalanceMin)
    }

    @Test
    fun flowListBranch1_usedPlusBalance() {
        val summary = FlowParser.parse(root(fullPayload), phone, fetchedAt)!!
        val item = summary.items[0]
        assertEquals(11_010_048L, item.usedKb)       // 10.5 GB = 10.5*1024*1024 KB
        assertEquals(5_767_168L, item.balanceKb)     // 5.5 GB
        assertEquals(16_777_216L, item.totalKb)
    }

    @Test
    fun flowListBranch2_over_derivesZeroLocally() {
        val summary = FlowParser.parse(root(fullPayload), phone, fetchedAt)!!
        val item = summary.items[1]
        assertEquals(2_097_152L, item.usedKb)        // 2 GB
        assertEquals(0L, item.balanceKb)             // 规则推导零，只允许出现在本分支
        assertEquals(2_097_152L, item.totalKb)
    }

    @Test
    fun flowListBranch3_unlimited_noZeroFill() {
        val summary = FlowParser.parse(root(fullPayload), phone, fetchedAt)!!
        val item = summary.items[2]
        assertEquals(20_971_520L, item.usedKb)       // 20 GB
        assertNull(item.balanceKb)                   // 未知 ≠ 0
        assertNull(item.totalKb)
    }

    @Test
    fun flowListBranch4_itemWithoutNumbers_isSkipped() {
        val summary = FlowParser.parse(root(fullPayload), phone, fetchedAt)!!
        assertEquals(3, summary.items.size)          // 第 4 条无任何标题数值 → 整条跳过
        assertTrue(summary.items.none { it.title == "无数值项" })
    }

    @Test
    fun parseSizeKb_handlesUnits() {
        assertEquals(1024L, FlowParser.parseSizeKb("1MB"))
        assertNull(FlowParser.parseSizeKb(""))
        assertNull(FlowParser.parseSizeKb(null))
        assertNull(FlowParser.parseSizeKb("不限量"))
        assertEquals(0L, FlowParser.parseSizeKb("1.5B"))    // 1.5 B → 0.0014 KB → 截断为 0
    }

    @Test
    fun parseSizeKb_prefersUnitMatchOverLeadingBareNumber() {
        // R2：单位优先——「1月 10GB」不得把开头的 1 当成无单位 KB
        assertEquals(10L * 1024 * 1024, FlowParser.parseSizeKb("1月 10GB"))
        // 纯数字（无单位）才按 KB；必须整串是数字，避免混合文案被截半
        assertEquals(1024L, FlowParser.parseSizeKb("1024"))
        assertEquals((7.23 * 1024 * 1024).toLong(), FlowParser.parseSizeKb("7.23GB"))
        assertNull("混合文案里的孤立数字不得当 KB", FlowParser.parseSizeKb("1月 10"))
    }

    /**
     * 真实响应回归（tools/fixtures/qryImportantData.sample.json，numbering 已脱敏）：
     * 数值字段是**字符串**、`commonFlow.total` 是空串、`specialAmount` 与 `smsInfo` 是 null。
     * 断言：字符串数值要读出来；空串/缺节点一律 null，绝不落 0（N10）。
     */
    @Test
    fun realFixture_numericStringsParsed_emptyAndMissingAreNull() {
        val text = checkNotNull(javaClass.classLoader!!.getResourceAsStream("qryImportantData.sample.json"))
            .bufferedReader().use { it.readText() }
        val summary = FlowParser.parse(root(text), "13800000000", fetchedAt)!!

        // 字符串数值必须读出
        assertEquals(7_577_570L, summary.commonUsedKb)      // "used":"7577570"
        assertEquals(81_056_859L, summary.commonBalanceKb)  // "balance":"81056859"
        assertEquals(0L, summary.commonOverKb)
        assertEquals(88_634_429L, summary.commonTotalKb)    // 派生：used + balance（commonFlow.total 是空串，不读也不推导）
        assertEquals(7_577_570L, summary.totalAmountUsedKb)
        assertEquals(81_056_856L, summary.totalAmountBalanceKb)
        assertEquals(0L, summary.totalAmountOverKb)
        assertEquals(0, summary.voiceUsedMin)               // "used":"0"
        assertEquals(8_002, summary.voiceTotalMin)
        assertEquals(8_002, summary.voiceBalanceMin)
        assertEquals("0.00", summary.balanceYuan)           // 余额按字符串原样保留

        // 空串 / null / 缺节点 → null（不是 0）
        assertNull(summary.specialUsedKb)                   // "specialAmount": null
        assertNull(summary.specialBalanceKb)
        assertNull(summary.smsLeft)                         // 响应里没有 smsInfo

        // 语音口径（PLAN §5.3 修订 v1.4）：主显示取 voiceBars「通用」，合计值保留
        assertEquals(6_002, summary.voiceGeneralBalanceMin)  // voiceBars[0]「国内通用语音」rightTitleHh="6002分钟"
        assertEquals(0, summary.voiceGeneralUsedMin)
        assertEquals(2_000, summary.voiceDedicatedBalanceMin) // voiceBars[1]「专用语音」rightTitleHh="2000分钟"
        assertEquals(8_002, summary.voiceBalanceMin)          // voiceDataInfo.balance 仍是合计
        assertEquals(8_002, summary.voiceTotalMin)

        // 欠费口径：arrear 优先（balance 是 "0.00"）
        assertEquals("5175.10", summary.arrearYuan)
        assertEquals("0.00", summary.balanceYuan)             // balance 原值保留

        // flowList 只有 1 条：已用 7.23GB / 剩余 77.30GB
        assertEquals(1, summary.items.size)
        val item = summary.items[0]
        assertEquals("国内通用流量", item.title)
        assertEquals(7_581_204L, item.usedKb)               // 7.23GB = 7.23*1024*1024 KB（截断）
        assertEquals(81_054_924L, item.balanceKb)           // 77.30GB
        assertEquals(88_636_128L, item.totalKb)
    }

    @Test
    fun emptyStringNumbers_areNullNotZero() {
        val summary = FlowParser.parse(
            root("""{"responseData":{"data":{"flowInfo":{"commonFlow":{"used":"","balance":""}},"voiceInfo":{"voiceDataInfo":{"used":"","total":"","balance":""}}}}}"""),
            phone,
            fetchedAt,
        )!!
        assertNull(summary.commonUsedKb)
        assertNull(summary.commonBalanceKb)
        assertNull(summary.commonTotalKb)
        assertNull(summary.voiceUsedMin)
        assertNull(summary.voiceBalanceMin)
    }
}
