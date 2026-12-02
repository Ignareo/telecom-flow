package com.keke.telecomflow.net

import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.core.shift
import com.keke.telecomflow.data.model.AuthCredential
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** 请求体只读 AuthCredential；本节不出现任何运行期硬编码常量（PLAN §5.1）。 */
object RequestBuilder {

    const val ENDPOINT: String = "https://appfuwu.189.cn:9021/query/qryImportantData"

    private val TIMESTAMP_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmm00")

    fun timestamp(now: Instant, zone: ZoneId = CN_ZONE): String =
        TIMESTAMP_FORMAT.format(ZonedDateTime.ofInstant(now, zone))

    fun body(credential: AuthCredential, now: Instant, zone: ZoneId = CN_ZONE): JsonObject {
        val account = shift(credential.phone, 2)
        return buildJsonObject {
            put(
                "content",
                buildJsonObject {
                    put(
                        "fieldData",
                        buildJsonObject {
                            put("provinceCode", credential.provinceCode)
                            put("cityCode", credential.cityCode)
                            put("shopId", credential.consts.shopId)
                            put("isChinatelecom", "0")
                            put("account", account)
                        },
                    )
                    put("attach", "test")
                },
            )
            put(
                "headerInfos",
                buildJsonObject {
                    put("code", "userFluxPackage")
                    put("clientType", credential.clientType)
                    put("timestamp", timestamp(now, zone))
                    put("shopId", credential.consts.shopId)
                    put("source", credential.consts.source)
                    put("sourcePassword", credential.consts.sourcePassword)
                    put("userLoginName", account)
                    put("token", credential.token)
                },
            )
        }
    }
}
