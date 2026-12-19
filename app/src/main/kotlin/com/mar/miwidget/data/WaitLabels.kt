package com.mar.miwidget.data

/** 候车分钟、到站排序与字段分隔符的纯文本格式（供 `work`、`ui` 与 `ui.dialog` 共用）。 */
internal object WaitLabels {
    /** 字段分隔符（不用全半角双冒号）。 */
    const val SEP: String = " · "

    /** 候车文本：0 →「进站」，否则「N分」。 */
    fun waitLabel(minutes: Int): String = if (minutes <= 0) "进站" else "${minutes}分"

    /** 按固化的预测时刻升序；同刻按线路名稳定排序。 */
    fun sortArrivalsByTime(arrivals: List<Arrival>): List<Arrival> =
        arrivals.sortedWith(compareBy({ it.predictedAt }, { it.row.line }))
}
