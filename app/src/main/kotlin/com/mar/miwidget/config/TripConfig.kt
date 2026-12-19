package com.mar.miwidget.config

import com.mar.miwidget.debuglog.DebugLog
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// 「公交行程」配置模型：用户可增删改/导入导出的 TripConfig 列表，DataStore JSON 持久化（ConfigRepository）。
// 无内置默认行程；查询与到站关注全部由该列表驱动（BusConfig.cfgOf）。

/** 一条关注线路（TripConfig 内一项）。 */
@Serializable
data class TripLine(
    /** 线路短名（displayName，如 `B8` / `183路`）。 */
    val name: String,
    /** 车来了 lineId（含方向后缀，如 `020-00001-1`）。 */
    val lineId: String,
    /** 目标站序（targetOrder）。 */
    val targetOrder: Int,
    /** 方向后缀 `0` / `1`（含在 lineId 里，冗余存一份便于编辑展示）。 */
    val direction: String,
    /** 起点站名（用户视角的上车站，编辑用）。 */
    val fromStation: String,
    /** 上车站 id。 */
    val stationId: String,
    /** 上车站 WGS-84 坐标。 */
    val lat: Double,
    val lng: Double,
    /** 站点短名（§8.4 健身回来三站不同时配置；其余 null）。 */
    val stationShort: String? = null,
)

/** 行程是否设置了时点标注。 */
val TripConfig.timed: Boolean get() = hour != null && minute != null

/**
 * 一个「公交行程」= 若干线路 + 可选的时点标注。时点只用于列表展示与排序（纯文本），
 * 不再驱动时窗 / 自动查询 / 自动切换；到站提醒改由前台关注（BusTrackingService）承担。
 * 旧数据里的 `windowMin` / `autoFetch` / `autoSwitch` 由 [TripConfigCodec]（`ignoreUnknownKeys`）静默丢弃。
 */
@Serializable
data class TripConfig(
    /** 稳定 id（调用方显式生成：UI 新建为 trip-<epochMillis>，导入保持原 id；模型不给默认值）。 */
    val id: String,
    /** 行程名称（如 `上班`）。 */
    val name: String,
    /** 时点标注：小时（0-23）；null = 未设时点。 */
    val hour: Int? = null,
    /** 时点标注：分钟（0-59）；与 [hour] 同为 null 或同非 null。 */
    val minute: Int? = null,
    /** 线路列表（≥1 条才有意义，UI 保证；模型不强制）。 */
    val lines: List<TripLine> = emptyList(),
    /** 页脚站名（沿用 BusPeriodCfg.station 语义，如 `3站`；缺省取首线起点站名）。 */
    val stationLabel: String? = null,
    val revision: Long = 0,
)

/**
 * TripConfig JSON 编解码。
 *  - [decodeList] 按元素容错：单个脏元素（含旧 JSON 缺必填字段的元素）丢弃、其余保留；
 *    整串不是合法 JSON 数组 → [ConfigFormatException]（上层不得回落默认写回）。
 *  - [decode] 宽松包装（null = 不存在/整串脏），仅供往返测试；仓库路径用 [decodeList]。
 */
object TripConfigCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun encode(list: List<TripConfig>): String = json.encodeToString(list)

    fun encodeOne(trip: TripConfig): String = json.encodeToString(trip)

    fun decodeOne(raw: String): TripConfig = json.decodeFromString(raw)

    fun decode(raw: String?): List<TripConfig>? = raw?.let {
        runCatching { decodeList(it) }.getOrNull()
    }

    /** 元素容错解码：单个脏元素丢弃（含 DebugLog 打点）；整串非法抛 [ConfigFormatException]。
     *  容错两级：顶层行程元素脏 → 丢弃；行程内的线路元素脏（如旧 JSON 缺字段）→ 丢线路保行程。 */
    fun decodeList(raw: String): List<TripConfig> {
        val array = runCatching { json.parseToJsonElement(raw) }.getOrElse { e ->
            throw ConfigFormatException("trips JSON parse failed: ${e.message}", e)
        }
        if (array !is kotlinx.serialization.json.JsonArray) {
            throw ConfigFormatException("trips JSON is not an array")
        }
        val out = ArrayList<TripConfig>(array.size)
        var dropped = 0
        for ((index, element) in array.withIndex()) {
            val trip = runCatching {
                json.decodeFromJsonElement(TripConfig.serializer(), element)
            }.getOrNull() ?: salvage(element, index)
            if (trip != null) out.add(trip) else dropped++
        }
        if (dropped > 0) DebugLog.log("TripConfigCodec", "decodeList: kept ${out.size}, dropped $dropped")
        return out
    }

    /** 整行程解码失败的抢救：剥掉 lines 后重试行程，lines 逐条容错解码。 */
    private fun salvage(element: kotlinx.serialization.json.JsonElement, index: Int): TripConfig? {
        val obj = element as? kotlinx.serialization.json.JsonObject ?: return null
        val linesEl = obj["lines"]
        val base = runCatching {
            json.decodeFromJsonElement(
                TripConfig.serializer(),
                kotlinx.serialization.json.buildJsonObject {
                    obj.forEach { (k, v) -> if (k != "lines") put(k, v) }
                },
            )
        }.getOrNull() ?: run {
            DebugLog.log("TripConfigCodec", "dropped dirty trip element #$index (unrecoverable)")
            return null
        }
        val lines = (linesEl as? kotlinx.serialization.json.JsonArray)
            ?.mapNotNull { el ->
                runCatching { json.decodeFromJsonElement(TripLine.serializer(), el) }.getOrNull()
            } ?: emptyList()
        DebugLog.log("TripConfigCodec", "salvaged trip #$index with ${lines.size} line(s)")
        return base.copy(lines = lines)
    }
}
