package com.mar.miwidget.client.chelaile

/**
 * chelaile 直调客户端的公开数据模型。
 *
 * 上游响应字段映射见 [ChelaileClient]：
 * - `buses[].travels[0].travelTime`（秒）→ [BusEta.travelTime]
 * - `buses[].travels[0].arrivalTime`（毫秒时间戳）→ [BusEta.arrivalTime]
 * - `buses[].travels[0].recommTip`（上游 "HH:MM" 提示）→ [BusEta.displayTime]
 * - `buses[].busId` → [BusEta.busId]；`targetOrder - buses[].order` → [BusEta.stopsAway]
 * - 仅最近一辆驶向该站的车有 ETA，其余为 null。
 * - 已驶过候车站的车（`order > targetOrder` 且 `distanceToWaitStn == -1`）→ [LineRealtime.passedBuses]，不进 [LineRealtime.etas]。
 */

/** 最近一班车的预计到站信息。 */
data class BusEta(
    /** 距到站秒数；0 表示即将进站。 */
    val travelTime: Int,
    /** 预计到站毫秒时间戳；上游缺失时为 -1。 */
    val arrivalTime: Long,
    /** 上游给的展示提示（如 "3分钟后到站" / "HH:MM"），可为 null。 */
    val displayTime: String?,
    /** 车辆唯一标识（上游 `busId`）；上游缺失为 null，按车关注无法关联。 */
    val busId: String? = null,
    /** 距候车站的站数 = `targetOrder - order`；0 = 下一站到（摘要里不写站数）。上游缺 `order` / `targetOrder`、`order ≤ 0` 或已过站为 null。 */
    val stopsAway: Int? = null,
)

/** 一条线路的实时查询结果（已映射为精简模型）。 */
data class LineRealtime(
    val lineId: String,
    val lineName: String,
    val direction: Int,
    val endStationName: String,
    val targetOrder: Int,
    val realData: Boolean,
    /** 窗口内全部车的 ETA（多辆 upcoming 车）；无车 / 未预测时为空表。 */
    val etas: List<BusEta> = emptyList(),
    /** 本轮上游可见、但已驶过候车站的车辆 `busId`（去重，按上游顺序）；供按车关注区分「已过站」与「查不到」。 */
    val passedBuses: List<String> = emptyList(),
) {
    /** 距候车站最近的一班车的 ETA（兼容旧调用方）。 */
    val eta: BusEta? get() = etas.firstOrNull()
}

/** encryptedBusDetail.action 的请求参数（业务参数，DEFAULT_PARAMS 之外的增量）。 */
data class LineRealtimeRequest(
    val cityId: String,
    val lineId: String,
    val targetOrder: Int,
    val stationId: String,
    /** WGS-84 纬度。 */
    val lat: Double,
    /** WGS-84 经度。 */
    val lng: Double,
)

/** chelaile 请求失败。 */
open class ChelaileException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** chelaile HTTP 非 2xx 状态码（仍归类为 [ChelaileException]）。 */
class ChelaileHttpException(val code: Int) : ChelaileException("HTTP $code")
