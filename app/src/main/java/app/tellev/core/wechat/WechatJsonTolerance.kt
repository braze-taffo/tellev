package app.tellev.core.wechat

import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 微信模块解析模型 JSON 的宽容读取（2026-12-25 拍板，附近的人解析失败一例的收口）。
 *
 * 背景：此前各模块把回复整块交给 kotlinx 的 DTO 解码，模型输出类型一漂移
 * （hobbies 写成数组、inHours 写成「2小时后」、scores 写成 "75"）就整块解码失败，
 * 连带把这个人 / 这条帖 / 这次分析整个丢掉。地图（WxMapGenerator）一直是逐字段读、
 * 按需宽容，坏字段只影响它自己——本文件把这套口径抽出来给其他模块共用。
 *
 * 口径：**能解析就解析，解析不了退回原文 / 默认值**，绝不因为一个字段丢掉整个对象。
 */
internal object WechatJson {

    /** 文本：null → ""；原语取内容；数组 / 对象把叶子值用「、」拍平（信息不丢，可直接展示）。 */
    fun text(element: JsonElement?): String = when (element) {
        null, is JsonNull -> ""
        is JsonPrimitive -> element.content.trim()
        is JsonArray -> element.map(::text).filter { it.isNotEmpty() }.joinToString("、")
        is JsonObject -> element.values.map(::text).filter { it.isNotEmpty() }.joinToString("、")
    }

    /** 字符串清单：数组逐项拍平；只给了一个值就当成一项。 */
    fun textList(element: JsonElement?): List<String> = when (element) {
        null, is JsonNull -> emptyList()
        is JsonArray -> element.map(::text).filter { it.isNotEmpty() }
        else -> text(element).takeIf { it.isNotEmpty() }?.let { listOf(it) } ?: emptyList()
    }

    /**
     * 数值：数字原语直接读；文本里找第一个数字（「2小时后」→ 2、「约 2.5 小时」→ 2.5）。
     * 解不出返回 null（调用方落默认）。
     */
    fun doubleOrNull(element: JsonElement?): Double? {
        val primitive = element as? JsonPrimitive ?: return null
        if (primitive is JsonNull) return null
        val raw = primitive.content.trim()
        if (raw.isEmpty()) return null
        raw.toDoubleOrNull()?.let { return it }
        return NUMBER.find(raw)?.value?.toDoubleOrNull()
    }

    /** 整数：接受整数 / 小数（四舍五入）/ 文本里的数字（「5人」→ 5）。 */
    fun intOrNull(element: JsonElement?): Int? =
        doubleOrNull(element)?.takeIf { it.isFinite() }?.roundToInt()

    /** 取数组：不是数组但有单个值时当单元素数组（模型偶尔少包一层 `[]`）；缺失 = 空。 */
    fun elements(element: JsonElement?): List<JsonElement> = when (element) {
        null, is JsonNull -> emptyList()
        is JsonArray -> element.toList()
        else -> listOf(element)
    }

    private val NUMBER = Regex("""-?\d+(?:\.\d+)?""")
}

// 对象字段的快捷读取。扩展函数必须放顶层：写在 object 里是「成员扩展」，别的文件用不了。

internal fun JsonObject.text(key: String): String = WechatJson.text(this[key])

internal fun JsonObject.textList(key: String): List<String> = WechatJson.textList(this[key])

internal fun JsonObject.doubleOrNull(key: String): Double? = WechatJson.doubleOrNull(this[key])

internal fun JsonObject.intOrNull(key: String): Int? = WechatJson.intOrNull(this[key])

/** 取对象字段：不是对象返回 null。 */
internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.elements(key: String): List<JsonElement> = WechatJson.elements(this[key])