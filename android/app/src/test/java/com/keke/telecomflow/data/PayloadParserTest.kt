package com.keke.telecomflow.data

import com.keke.telecomflow.data.model.ImportDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * PLAN §5.5 的导入校验表：v 必须是非字符串整数 2、四个必填项、at 必须带 offset。
 *
 * N8 的「无效导入不覆盖旧凭据」在这里的等价断言是：`Rejected` 分支**不产生** credential
 * （没有 importId、没有 AuthCredential 实例），调用方因此没有任何可写入的对象。
 */
class PayloadParserTest {

    private val now: Instant = Instant.parse("2026-03-01T04:05:06Z")

    private fun validJson(
        v: String = "2",
        phone: String = "\"13800000000\"",
        token: String = "\"tok-abc\"",
        provinceCode: String = "\"8110000\"",
        cityCode: String = "\"8110100\"",
        at: String = "\"2026-03-01T11:00:00+08:00\"",
    ): String = """
        {
          "v": $v,
          "phone": $phone,
          "token": $token,
          "provinceCode": $provinceCode,
          "cityCode": $cityCode,
          "at": $at
        }
    """.trimIndent()

    @Test
    fun validPayload_isAccepted() {
        val result = PayloadParser.parse(validJson(), now)
        assertTrue(result is ImportResult.Ok)
        val credential = (result as ImportResult.Ok).credential
        assertEquals("13800000000", credential.phone)
        assertEquals(Instant.parse("2026-03-01T03:00:00Z"), credential.at)
        assertEquals(now, credential.importedAt)
        assertEquals(ImportDefaults.SOURCE, credential.consts.source)
        assertEquals(ImportDefaults.SOURCE_PASSWORD, credential.consts.sourcePassword)
        assertEquals(ImportDefaults.SHOP_ID, credential.consts.shopId)
        assertEquals(ImportDefaults.CLIENT_TYPE, credential.clientType)
        assertEquals(ImportDefaults.USER_AGENT, credential.userAgent)
        assertTrue("缺失的可选字段不应产生警告", result.warnings.isEmpty())
    }

    @Test
    fun emptyText_isRejected() {
        val rejected = PayloadParser.parse("   \n ", now) as ImportResult.Rejected
        assertEquals(RejectReason.EMPTY, rejected.reason)
    }

    @Test
    fun malformedJson_isRejected() {
        val rejected = PayloadParser.parse("{not json", now) as ImportResult.Rejected
        assertEquals(RejectReason.MALFORMED, rejected.reason)
    }

    @Test
    fun topLevelArray_isRejected() {
        val rejected = PayloadParser.parse("[1,2,3]", now) as ImportResult.Rejected
        assertEquals(RejectReason.MALFORMED, rejected.reason)
    }

    @Test
    fun versionMissing_isRejected() {
        val rejected = PayloadParser.parse(validJson(v = "null"), now) as ImportResult.Rejected
        assertEquals(RejectReason.VERSION, rejected.reason)
        assertEquals("v", rejected.field)
    }

    @Test
    fun versionAsString_isRejected() {
        val rejected = PayloadParser.parse(validJson(v = "\"2\""), now) as ImportResult.Rejected
        assertEquals(RejectReason.VERSION, rejected.reason)
    }

    @Test
    fun versionOne_isRejected() {
        val rejected = PayloadParser.parse(validJson(v = "1"), now) as ImportResult.Rejected
        assertEquals(RejectReason.VERSION, rejected.reason)
    }

    @Test
    fun requiredFields_missingOrEmpty_areRejected() {
        val cases = mapOf(
            validJson(phone = "null") to "phone",
            validJson(phone = "\"\"") to "phone",
            validJson(token = "null") to "token",
            validJson(provinceCode = "\"\"") to "provinceCode",
            validJson(cityCode = "null") to "cityCode",
        )
        for ((json, field) in cases) {
            val rejected = PayloadParser.parse(json, now) as ImportResult.Rejected
            assertEquals(RejectReason.REQUIRED, rejected.reason)
            assertEquals(field, rejected.field)
        }
    }

    @Test
    fun atMissing_isRejected() {
        val rejected = PayloadParser.parse(validJson(at = "null"), now) as ImportResult.Rejected
        assertEquals(RejectReason.AT, rejected.reason)
        assertEquals("at", rejected.field)
    }

    @Test
    fun atWithoutOffset_isRejected() {
        val rejected = PayloadParser.parse(validJson(at = "\"2026-03-01T11:00:00\""), now) as ImportResult.Rejected
        assertEquals(RejectReason.AT, rejected.reason)
    }

    @Test
    fun atGarbage_isRejected() {
        val rejected = PayloadParser.parse(validJson(at = "\"昨天\""), now) as ImportResult.Rejected
        assertEquals(RejectReason.AT, rejected.reason)
    }

    @Test
    fun optionalFields_emptyString_fallBackWithWarning() {
        val json = validJson().replaceFirst("{", "{\n  \"clientType\": \"\",\n  \"userAgent\": 42,")
        val ok = PayloadParser.parse(json, now) as ImportResult.Ok
        assertEquals(ImportDefaults.CLIENT_TYPE, ok.credential.clientType)
        assertEquals(ImportDefaults.USER_AGENT, ok.credential.userAgent)
        assertEquals(2, ok.warnings.size)
    }

    @Test
    fun constsObject_partiallyGiven_keepsGivenAndFallsBackRest() {
        val json = validJson().replaceFirst("{", "{\n  \"consts\": {\"shopId\": \"30003\"},")
        val ok = PayloadParser.parse(json, now) as ImportResult.Ok
        assertEquals("30003", ok.credential.consts.shopId)
        assertEquals(ImportDefaults.SOURCE, ok.credential.consts.source)
        assertEquals(ImportDefaults.SOURCE_PASSWORD, ok.credential.consts.sourcePassword)
        assertTrue(ok.warnings.isEmpty())
    }

    @Test
    fun constsNotObject_warnsAndFallsBackAll() {
        val json = validJson().replaceFirst("{", "{\n  \"consts\": \"oops\",")
        val ok = PayloadParser.parse(json, now) as ImportResult.Ok
        assertEquals(1, ok.warnings.size)
        assertEquals(ImportDefaults.SHOP_ID, ok.credential.consts.shopId)
    }

    /** DoD 3：同一份 JSON 可重复导入，每次生成新的 importId（旧凭据仍可读）。 */
    @Test
    fun reimportSameJson_generatesNewImportId() {
        val first = PayloadParser.parse(validJson(), now) as ImportResult.Ok
        val second = PayloadParser.parse(validJson(), now.plusSeconds(60)) as ImportResult.Ok
        assertEquals(first.credential.phone, second.credential.phone)
        assertEquals(first.credential.token, second.credential.token)
        assertNotEquals(first.credential.importId, second.credential.importId)
        assertEquals(now.plusSeconds(60), second.credential.importedAt)
    }
}
