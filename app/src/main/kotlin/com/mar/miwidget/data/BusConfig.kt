package com.mar.miwidget.data

import com.mar.miwidget.client.chelaile.LineRealtimeRequest
import com.mar.miwidget.config.TripConfig

/**
 * 公交查询参数（运行时视图）：由用户配置的 [TripConfig] 映射而来，**不含任何内置行程/站点数据**。
 */

/** 一条线路的查询参数（站点/坐标均来自用户配置）。 */
data class BusLineCfg(
    /** 线路短名（displayName，如 `B8` / `183路`）。 */
    val line: String,
    /** 车来了 lineId（含方向后缀）。 */
    val lineId: String,
    val targetOrder: Int,
    val stationId: String,
    /** 上车站 WGS-84 坐标。 */
    val lat: Double,
    val lng: Double,
    /** 站点短名（仅多站行程需要区分时配置；其余 null）。 */
    val stationShort: String? = null,
)

/** 一个行程的查询参数：时段 + 页脚站名 + 线路。 */
data class BusPeriodCfg(
    val period: Period,
    val station: String,
    val lines: List<BusLineCfg>,
)

object BusConfig {

    /** 车来了城市 id（明确只在广州使用，不做城市配置）。 */
    const val CITY_ID = "040"

    /** 行程配置 → 查询参数；无线路 = null（不发请求）。页脚站名取 stationLabel，缺省自动合并各线路站点短名。 */
    fun cfgOf(trip: TripConfig): BusPeriodCfg? {
        if (trip.lines.isEmpty()) return null
        val nameCounts = trip.lines.groupingBy { it.name }.eachCount()
        return BusPeriodCfg(
            period = trip.toPeriod(),
            station = trip.stationLabel ?: mergedStationLabel(trip.lines.map { it.stationShort ?: it.fromStation }),
            lines = trip.lines.map { line ->
                BusLineCfg(
                    line = line.name,
                    lineId = line.lineId,
                    targetOrder = line.targetOrder,
                    stationId = line.stationId,
                    lat = line.lat,
                    lng = line.lng,
                    stationShort = line.stationShort ?: line.fromStation.takeIf { nameCounts.getValue(line.name) > 1 },
                )
            },
        )
    }

    fun requestOf(line: BusLineCfg): LineRealtimeRequest = LineRealtimeRequest(
        cityId = CITY_ID,
        lineId = line.lineId,
        targetOrder = line.targetOrder,
        stationId = line.stationId,
        lat = line.lat,
        lng = line.lng,
    )
}

fun TripConfig.toPeriod(): Period =
    Period(id = id, label = name, hour = hour, minute = minute)

/**
 * 多站行程副标题：合并同站不同编号（`文明路①`+`文明路②` → `文明路①②`），
 * 组间用「、」连接：`文明路①②、文德路②`；单站原样返回；重复站名去重（保序）。
 */
internal fun mergedStationLabel(names: List<String>): String {
    val ordered = LinkedHashMap<String, StringBuilder>() // base(无序号) -> 序号序列
    for (name in names.distinct()) {
        val base = name.trimEnd('①', '②', '③', '④', '⑤')
        val mark = name.takeLast(name.length - base.length)
        ordered.getOrPut(base) { StringBuilder() }.append(mark)
    }
    return ordered.entries.joinToString("、") { (base, marks) ->
        if (marks.isEmpty()) base else "$base$marks"
    }
}
