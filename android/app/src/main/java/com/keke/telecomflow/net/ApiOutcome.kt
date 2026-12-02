package com.keke.telecomflow.net

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

sealed interface ApiOutcome {
    /** resultCode == "0000"：payload 交 FlowParser 继续解析。 */
    data class Success(val payload: JsonObject) : ApiOutcome

    /** token 失效：不计数、不退避、`nextEligibleAt` 置 null、`needsReimport = true`。 */
    data object AuthX201 : ApiOutcome

    /** 服务端返回鉴权字段为空（防御路径）：按无 token 处理，但已出网。 */
    data object AuthX110 : ApiOutcome

    data class HttpError(val code: Int, val message: String) : ApiOutcome

    data class ParseError(val message: String) : ApiOutcome
}

object ApiClassifier {

    fun classify(httpCode: Int, body: String): ApiOutcome {
        if (httpCode !in 200..299) return ApiOutcome.HttpError(httpCode, "HTTP $httpCode")
        val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: return ApiOutcome.ParseError("响应不是 JSON 对象")
        when ((root["headerInfos"] as? JsonObject)?.stringOrNull("code")) {
            "X201" -> return ApiOutcome.AuthX201
            "X110" -> return ApiOutcome.AuthX110
        }
        val responseData = root["responseData"] as? JsonObject
            ?: return ApiOutcome.ParseError("缺少 responseData")
        val resultCode = responseData.stringOrNull("resultCode")
        if (resultCode != "0000") return ApiOutcome.ParseError("resultCode=$resultCode")
        return ApiOutcome.Success(root)
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
