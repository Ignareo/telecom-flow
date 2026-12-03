package com.keke.telecomflow.data

import com.keke.telecomflow.core.HttpHeader
import com.keke.telecomflow.data.model.AuthCredential
import com.keke.telecomflow.data.model.ImportDefaults
import com.keke.telecomflow.data.model.RequestConsts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.UUID

sealed interface ImportResult {
    /** 全部通过；warnings 记录「可选字段回落默认值」的逐项提示。 */
    data class Ok(
        val credential: AuthCredential,
        val warnings: List<String>,
    ) : ImportResult

    /** 任一致命项失败：整体拒绝，调用方不得写任何文件。 */
    data class Rejected(
        val reason: RejectReason,
        val field: String?,
        val message: String,
    ) : ImportResult
}

enum class RejectReason { EMPTY, MALFORMED, VERSION, REQUIRED, AT }

object PayloadParser {

    fun parse(text: String, now: Instant): ImportResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return ImportResult.Rejected(RejectReason.EMPTY, null, "内容为空，请粘贴 token_v2.json 全文")
        }
        val root = try {
            Json.parseToJsonElement(trimmed)
        } catch (e: IllegalArgumentException) {
            return ImportResult.Rejected(RejectReason.MALFORMED, null, "不是合法 JSON：${e.message}")
        } as? JsonObject
            ?: return ImportResult.Rejected(RejectReason.MALFORMED, null, "顶层必须是 JSON 对象")

        // 1) v：缺失 / 非整数 / ≠ 2 → 整体拒绝，不猜测解析
        val version = (root["v"] as? JsonPrimitive)?.takeIf { it.isString == false }?.content?.toIntOrNull()
        if (version != ImportDefaults.PAYLOAD_VERSION) {
            return ImportResult.Rejected(
                RejectReason.VERSION,
                "v",
                "payload 版本不支持（需要 v=${ImportDefaults.PAYLOAD_VERSION}，实际 ${root["v"] ?: "缺失"}）",
            )
        }

        // 2) 必填：缺失 / 空串 / 类型错误 → 整体拒绝
        val required = listOf("phone", "token", "provinceCode", "cityCode")
        for (name in required) {
            val value = root.stringOrNull(name)
            if (value.isNullOrEmpty()) {
                return ImportResult.Rejected(RejectReason.REQUIRED, name, "必填字段 $name 缺失或为空")
            }
        }

        // 3) at：必须是带 offset 的合法 ISO-8601，不做「现在」兜底
        val atText = root.stringOrNull("at")
        if (atText.isNullOrEmpty()) {
            return ImportResult.Rejected(RejectReason.AT, "at", "必填字段 at 缺失（需要带 offset 的 ISO-8601）")
        }
        val at = try {
            OffsetDateTime.parse(atText).toInstant()
        } catch (e: DateTimeParseException) {
            return ImportResult.Rejected(RejectReason.AT, "at", "at 不是带 offset 的 ISO-8601：$atText")
        }

        // 4) 可选字段：缺失属正常路径；存在但空串/类型错 → 仅该项回落默认值并提示
        val warnings = mutableListOf<String>()
        val clientType = root.optionalString("clientType", ImportDefaults.CLIENT_TYPE, "clientType", warnings)
        // userAgent 会原样进 HTTP header：可选字段解析完再过一道可见 ASCII 校验（F5），
        // 非法字符（换行/制表符/控制符/非 ASCII）落盘后必然让 OkHttp 抛异常，所以导入时就回落默认值。
        val rawUserAgent = root.optionalString("userAgent", ImportDefaults.USER_AGENT, "userAgent", warnings)
        val userAgent = if (HttpHeader.isValidValue(rawUserAgent)) {
            rawUserAgent
        } else {
            warnings += "userAgent 含非法字符，已回落默认值"
            ImportDefaults.USER_AGENT
        }
        val constsObject = root["consts"] as? JsonObject
        if (constsObject == null && root.containsKey("consts")) {
            warnings += "consts 不是对象，source / sourcePassword / shopId 全部回落默认值"
        }
        val source = constsObject.optionalString("source", ImportDefaults.SOURCE, "consts.source", warnings)
        val sourcePassword = constsObject.optionalString(
            "sourcePassword", ImportDefaults.SOURCE_PASSWORD, "consts.sourcePassword", warnings,
        )
        val shopId = constsObject.optionalString("shopId", ImportDefaults.SHOP_ID, "consts.shopId", warnings)

        val credential = AuthCredential(
            phone = root.stringOrNull("phone")!!,   // 明文入库；account / userLoginName 只在请求构造时 shift(+2)
            token = root.stringOrNull("token")!!,
            provinceCode = root.stringOrNull("provinceCode")!!,
            cityCode = root.stringOrNull("cityCode")!!,
            clientType = clientType,
            userAgent = userAgent,
            consts = RequestConsts(source = source, sourcePassword = sourcePassword, shopId = shopId),
            at = at,
            importedAt = now,
            importId = UUID.randomUUID().toString(),   // 只在 Ok 分支生成（N8：无效导入不产生 importId）
        )
        return ImportResult.Ok(credential, warnings)
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject?.optionalString(
        key: String,
        fallback: String,
        label: String,
        warnings: MutableList<String>,
    ): String {
        val raw: JsonElement? = this?.get(key)
        if (raw == null) return fallback                       // 缺失：正常路径，不提示
        val primitive = raw as? JsonPrimitive
        if (primitive == null || !primitive.isString) {
            warnings += "$label 类型错误，已回落默认值"
            return fallback
        }
        if (primitive.content.isEmpty()) {
            warnings += "$label 为空串，已回落默认值"
            return fallback
        }
        return primitive.content
    }
}
