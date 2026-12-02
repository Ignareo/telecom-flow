package com.keke.telecomflow.data

import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.data.serial.AppJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

/**
 * PLAN §5.3 修订 v1.4 的兼容性守卫：`FlowSummary` 新增的语音/欠费字段全部「可空 + 默认 null」，
 * 因此 M1 时期写进 `flow.preferences_pb` 的旧 JSON（没有这些键）必须照样反序列化成功，不得崩。
 */
class FlowSummaryCompatTest {

    private val oldJson = """
        {
          "phone": "13800000000",
          "balanceYuan": "0.00",
          "voiceUsedMin": 0,
          "voiceTotalMin": 8002,
          "voiceBalanceMin": 8002,
          "commonUsedKb": 7577570,
          "commonBalanceKb": 81056859,
          "commonOverKb": 0,
          "totalAmountUsedKb": 7577570,
          "totalAmountBalanceKb": 81056856,
          "totalAmountOverKb": 0,
          "specialUsedKb": null,
          "specialBalanceKb": null,
          "smsLeft": null,
          "items": [],
          "fetchedAt": "2026-12-02T12:42:39Z"
        }
    """.trimIndent()

    @Test
    fun oldFlowJson_withoutNewFields_decodesWithNulls() {
        val summary = AppJson.decodeFromString(FlowSummary.serializer(), oldJson)
        assertEquals("13800000000", summary.phone)
        assertEquals(8_002, summary.voiceBalanceMin)
        assertNull(summary.arrearYuan)
        assertNull(summary.voiceGeneralBalanceMin)
        assertNull(summary.voiceGeneralUsedMin)
        assertNull(summary.voiceDedicatedBalanceMin)
    }

    @Test
    fun roundTrip_keepsNewFields() {
        val summary = FlowSummary(
            phone = "13800000000",
            balanceYuan = "0.00",
            voiceUsedMin = 0,
            voiceTotalMin = 8002,
            voiceBalanceMin = 8002,
            commonUsedKb = 1L,
            commonBalanceKb = 2L,
            commonOverKb = 0L,
            totalAmountUsedKb = 1L,
            totalAmountBalanceKb = 2L,
            totalAmountOverKb = 0L,
            specialUsedKb = null,
            specialBalanceKb = null,
            smsLeft = null,
            arrearYuan = "5175.10",
            voiceGeneralBalanceMin = 6002,
            voiceGeneralUsedMin = 0,
            voiceDedicatedBalanceMin = 2000,
            items = emptyList(),
            fetchedAt = Instant.parse("2026-12-02T12:42:39Z"),
        )
        val encoded = AppJson.encodeToString(FlowSummary.serializer(), summary)
        val decoded = AppJson.decodeFromString(FlowSummary.serializer(), encoded)
        assertEquals(summary, decoded)
        assertEquals("5175.10", decoded.arrearYuan)
        assertEquals(6_002, decoded.voiceGeneralBalanceMin)
    }
}
