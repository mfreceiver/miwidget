package com.mar.miwidget.ui

import com.mar.miwidget.config.TripConfig
import com.mar.miwidget.config.timed

/** 行程列表副标题：时点只作标注（未设显示「未设时点」），后面跟线路数。 */
internal fun tripSubtitle(trip: TripConfig): String =
    (if (trip.timed) "%02d:%02d".format(trip.hour, trip.minute) else "未设时点") + " · ${trip.lines.size} 条线"

/** 草稿态：TripConfig + 允许清空的数字编辑文本（提交时才解析）。 */
internal data class TripDraft(
    val trip: TripConfig,
    val lineNumbers: Map<Int, LineNumbers>,
)

/** 单条线路的数字编辑态。 */
internal data class LineNumbers(val targetOrder: String, val lat: String, val lng: String)

/** 删除第 [index] 条线路的数字编辑态：丢弃该键，后面的键整体前移一位。 */
internal fun <V> Map<Int, V>.removeLineAt(index: Int): Map<Int, V> =
    entries.filter { it.key != index }.associate { (k, v) -> (if (k > index) k - 1 else k) to v }

internal fun TripConfig.toDraft(): TripDraft = TripDraft(
    trip = this,
    lineNumbers = lines.mapIndexed { i, l ->
        i to LineNumbers(l.targetOrder.toString(), l.lat.toString(), l.lng.toString())
    }.toMap(),
)

/** 校验 + 解析草稿；不合法返回 null（[violation] 写入原因文案）。合法返回待保存 TripConfig。 */
internal fun TripDraft.resolve(violation: (String) -> Unit): TripConfig? {
    val name = trip.name.trim()
    if (name.isEmpty()) { violation("名称不能为空"); return null }
    if (trip.lines.isEmpty()) { violation("至少保留 1 条线路"); return null }
    val lines = trip.lines.mapIndexedNotNull { i, l ->
        if (l.lineId.isBlank() || l.stationId.isBlank()) return null.also { violation("线路 ${i + 1} 的 lineId / stationId 不能为空") }
        val order = lineNumbers[i]?.targetOrder?.trim()?.toIntOrNull()
        val lat = lineNumbers[i]?.lat?.trim()?.toDoubleOrNull()
        val lng = lineNumbers[i]?.lng?.trim()?.toDoubleOrNull()
        if (order == null || lat == null || lng == null) return null.also { violation("线路 ${i + 1} 的数字字段未填完整") }
        l.copy(targetOrder = order, lat = lat, lng = lng)
    }
    if (lines.size != trip.lines.size) return null
    return trip.copy(name = name, lines = lines)
}
