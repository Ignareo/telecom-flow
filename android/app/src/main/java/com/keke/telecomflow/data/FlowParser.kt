package com.keke.telecomflow.data

import com.keke.telecomflow.data.model.FlowItem
import com.keke.telecomflow.data.model.FlowSummary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

/**
 * 宽松解析：任何未返回的节点落 null，禁止用 0 兜底（PLAN §5.3、N10）。
 * 只有 responseData / data 整体缺失才返回 null（视为解析失败）。
 */
object FlowParser {

    private val SIZE_REGEX = Regex("([0-9]+(?:\\.[0-9]+)?)\\s*(TB|GB|MB|KB|B)?", RegexOption.IGNORE_CASE)

    fun parse(root: JsonObject, phone: String, fetchedAt: Instant): FlowSummary? {
        val responseData = root["responseData"] as? JsonObject ?: return null
        val data = responseData["data"] as? JsonObject ?: return null

        val flowInfo = data["flowInfo"] as? JsonObject
        val totalAmount = flowInfo?.obj("totalAmount")
        val commonFlow = flowInfo?.obj("commonFlow")
        val specialAmount = flowInfo?.obj("specialAmount")
        val voiceInfo = data.obj("voiceInfo")?.obj("voiceDataInfo")
        val balanceInfo = data.obj("balanceInfo")?.obj("indexBalanceDataInfo")

        val items = (flowInfo?.get("flowList") as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let(::toItem) }
            ?: emptyList()

        return FlowSummary(
            phone = phone,
            balanceYuan = balanceInfo?.str("balance"),
            voiceUsedMin = voiceInfo?.int("used"),
            voiceTotalMin = voiceInfo?.int("total"),
            voiceBalanceMin = voiceInfo?.int("balance"),
            commonUsedKb = commonFlow?.long("used"),
            commonBalanceKb = commonFlow?.long("balance"),
            commonOverKb = commonFlow?.long("over"),
            totalAmountUsedKb = totalAmount?.long("used"),
            totalAmountBalanceKb = totalAmount?.long("balance"),
            totalAmountOverKb = totalAmount?.long("over"),
            specialUsedKb = specialAmount?.long("used"),
            specialBalanceKb = specialAmount?.long("balance"),
            smsLeft = data.obj("smsInfo")?.int("left"),
            items = items,
            fetchedAt = fetchedAt,
        )
    }

    /** flowList 四分支（PLAN §8）：①已用+剩余 ②已超出 ③达量降速/不限量 ④无数值。 */
    fun toItem(source: JsonObject): FlowItem? {
        val leftTitleHh = source.str("leftTitleHh")
        val rightTitleHh = source.str("rightTitleHh")
        val leftTitle = source.str("leftTitle").orEmpty()
        val rightTitle = source.str("rightTitle").orEmpty()
        val leftKb = parseSizeKb(leftTitleHh)
        val rightKb = parseSizeKb(rightTitleHh)
        val isOver = rightTitle.contains("超出") || leftTitle.contains("超出")

        val numbers: Triple<Long?, Long?, Long?> = when {
            isOver && leftKb != null -> Triple(leftKb, 0L, leftKb)          // ② 唯一允许的「规则推导零」
            leftKb != null && rightKb != null -> Triple(leftKb, rightKb, leftKb + rightKb)  // ①
            leftKb != null -> Triple(leftKb, null, null)                     // ③ 未知 ≠ 0
            else -> Triple(null, null, null)                                 // ④
        }
        if (leftTitleHh.isNullOrBlank() && rightTitleHh.isNullOrBlank() && leftTitle.isBlank()) return null

        return FlowItem(
            title = source.str("title").orEmpty(),
            leftTitle = leftTitle,
            leftTitleHh = leftTitleHh,
            rightTitle = rightTitle,
            rightTitleHh = rightTitleHh,
            rightTitleEnd = source.str("rightTitleEnd"),
            usedKb = numbers.first,
            balanceKb = numbers.second,
            totalKb = numbers.third,
        )
    }

    /** 文案单位换算：KB/MB/GB/TB 大小写不敏感，1 MB = 1024 KB；无后缀按 KB。 */
    fun parseSizeKb(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        val match = SIZE_REGEX.find(text) ?: return null
        val number = match.groupValues[1].toDoubleOrNull() ?: return null
        val unit = match.groupValues[2].uppercase()
        val kb = when (unit) {
            "B" -> number / 1024.0
            "MB" -> number * 1024.0
            "GB" -> number * 1024.0 * 1024.0
            "TB" -> number * 1024.0 * 1024.0 * 1024.0
            else -> number
        }
        return kb.toLong()
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString == false }?.content?.toIntOrNull()

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString == false }?.content?.toLongOrNull()

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
}
