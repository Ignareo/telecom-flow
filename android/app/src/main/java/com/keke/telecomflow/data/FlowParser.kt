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

    // 两段式：先找「数字 + 单位」（大小写不敏感、可在任意位置出现），没有再要求整串是纯数字（单位=KB）。
    // 反例：`"1月 10GB"` 若用单位可选正则 find，会把「1」当无单位 KB 先匹配掉。
    private val SIZE_WITH_UNIT_REGEX =
        Regex("([0-9]+(?:\\.[0-9]+)?)\\s*(TB|GB|MB|KB|B)", RegexOption.IGNORE_CASE)
    private val SIZE_PLAIN_REGEX = Regex("^\\s*([0-9]+(?:\\.[0-9]+)?)\\s*$")
    private val MINUTE_REGEX = Regex("([0-9]+)")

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

        // 语音口径（PLAN §5.3 修订 v1.4）：主显示取 voiceBars 里「通用」那条，合计值只做回退与保留。
        val voiceRoot = data.obj("voiceInfo")
        val voiceBars = (voiceRoot?.get("voiceBars") as? JsonArray)
            ?.mapNotNull { it as? JsonObject }
            ?: emptyList()
        val generalBar = voiceBars.firstOrNull { it.str("title")?.contains("通用") == true }
        val dedicatedBar = voiceBars.firstOrNull { it.str("title")?.contains("专用") == true }
        val voiceGeneralBalanceMin = parseMinutes(generalBar?.str("rightTitleHh")) ?: voiceInfo?.int("balance")
        val voiceGeneralUsedMin = parseMinutes(generalBar?.str("leftTitleHh")) ?: voiceInfo?.int("used")
        val voiceDedicatedBalanceMin = parseMinutes(dedicatedBar?.str("rightTitleHh"))

        // 欠费口径（PLAN §5.3 修订 v1.4）：arrear 非空优先，空/缺回落 balance；两者都原样保留。
        val plainBalance = balanceInfo?.str("balance")
        val arrearYuan = balanceInfo?.str("arrear")?.takeIf { it.isNotBlank() } ?: plainBalance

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
            arrearYuan = arrearYuan,
            voiceGeneralBalanceMin = voiceGeneralBalanceMin,
            voiceGeneralUsedMin = voiceGeneralUsedMin,
            voiceDedicatedBalanceMin = voiceDedicatedBalanceMin,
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

    /** 分钟文案换算：`"6002分钟"` → 6002；无数字/空串 → null（不得落 0）。 */
    fun parseMinutes(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        return MINUTE_REGEX.find(text)?.groupValues?.get(1)?.toIntOrNull()
    }

    /** 文案单位换算：KB/MB/GB/TB 大小写不敏感，1 MB = 1024 KB；无单位（纯数字）按 KB。 */
    fun parseSizeKb(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        SIZE_WITH_UNIT_REGEX.find(text)?.let { match ->
            val number = match.groupValues[1].toDoubleOrNull() ?: return null
            val kb = when (match.groupValues[2].uppercase()) {
                "B" -> number / 1024.0
                "MB" -> number * 1024.0
                "GB" -> number * 1024.0 * 1024.0
                "TB" -> number * 1024.0 * 1024.0 * 1024.0
                else -> number
            }
            return kb.toLong()
        }
        // 无单位：整串必须就是数字（`"1月 10"` 这类混合文案不再被截出「1」）
        val plain = SIZE_PLAIN_REGEX.find(text) ?: return null
        return plain.groupValues[1].toDoubleOrNull()?.toLong()
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /**
     * 真实响应里 KB / 分钟数都是**字符串**（如 `"used":"7577570"`），空串 `""` 表示运营商没给值。
     * 因此这里接受「数字字面量」与「数字字符串」两种形态，空串/非数字/null 一律 null（N10：禁止 0 兜底）。
     */
    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }?.toIntOrNull()

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }?.toLongOrNull()

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
}
