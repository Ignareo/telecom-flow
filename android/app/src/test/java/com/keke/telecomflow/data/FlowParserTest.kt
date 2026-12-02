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
}
