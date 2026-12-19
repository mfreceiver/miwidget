package com.mar.miwidget.ui.dialog

import androidx.glance.action.ActionParameters
import com.mar.miwidget.data.Arrival
import com.mar.miwidget.data.BusRow
import com.mar.miwidget.data.DetailContract
import com.mar.miwidget.data.WaitLabels

/** 4×1 / 弹窗之间的 action 参数键（target = Target.name）。 */
val TargetKey: ActionParameters.Key<String> = ActionParameters.Key(DetailContract.EXTRA_TARGET)

/** 2×1 公交入口专用：true = 弹窗打开时不自动拉取，点选行程时查询。extra 名 = "no_autofetch"。 */
val NoAutofetchKey: ActionParameters.Key<Boolean> = ActionParameters.Key(DetailContract.EXTRA_NO_AUTOFETCH)

/** 弹窗内排序纯函数（可 JVM 单测）。 */
object DialogSort {

    /**
     * 行排序键（旧 API，保留给兼容调用者）：arrivalTime 优先，缺失时按查询时刻 + travelTime 推算。
     * 新页面不要用这个：逐线后到的响应会改变 queriedAt，从而"移动"已画出的车辆——见 [sortKey]（Arrival）。
     */
    fun sortKey(row: BusRow, queriedAt: Long): Long =
        row.arrivalTime ?: (queriedAt + row.travelTimeSec * 1000L)

    /**
     * 新页面的排序键：projection 已把每辆车的预测时刻**固化**在 [Arrival.predictedAt]
     * （缺绝对 ETA 时 = 该线响应时刻 + travelTimeSec，立即固化）。排序只读这个绝对值，
     * 与 30s tick、逐线后到、快照 queriedAt 变化都无关。
     */
    fun sortKey(a: Arrival): Long = a.predictedAt

    /** 按时间视图：全部车次全局按到站时间升序（同线多辆交错）。 */
    fun byTime(rows: List<BusRow>, queriedAt: Long): List<BusRow> =
        rows.sortedBy { sortKey(it, queriedAt) }

    /** 新页面：按固化的预测时刻升序；同刻按线路名稳定排序，避免重组时行跳动。 */
    fun byTime(arrivals: List<Arrival>): List<Arrival> = WaitLabels.sortArrivalsByTime(arrivals)
}
