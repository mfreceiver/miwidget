package com.mar.miwidget.client.chelaile

/**
 * 公交数据消化纯函数，处理候车窗口、班次选择与分钟换算。
 * 全部无副作用，可 JVM 单测；展示颜色与文案由 `:app` UI 层决定。
 */
object ChelaileDigest {

    /** 一条进入窗口的候选班次（领域模型）。 */
    data class WaitEntry(
        val lineName: String,
        /** 候车分钟（round(travelTime/60)）；0 = 即将进站。 */
        val minutes: Int,
        /** 上游展示提示（eta.displayTime）。 */
        val displayTime: String?,
        /** 原始 travelTime 秒数。 */
        val travelTimeSeconds: Int,
        /** 原始 eta.arrivalTime（毫秒时间戳，缺失时为 -1），UI 第三列 HH:mm 回落用。 */
        val arrivalTimeMs: Long,
        /** 车辆唯一标识（上游 busId）；缺失为 null，按车关注无法关联。 */
        val busId: String? = null,
        /** 距候车站站数；0 = 下一站到。缺失为 null。 */
        val stopsAway: Int? = null,
    )

    /** 候车分钟：四舍五入 round(秒/60)。 */
    fun waitMinutes(travelTimeSeconds: Int): Int = Math.round(travelTimeSeconds / 60.0).toInt()

    /**
     * 窗口筛选：eta.travelTime <= windowSeconds 的班次才入选；
     * eta 为 null（无车/无预测）的线路不入选。
     */
    fun filterInWindow(
        lineName: String,
        realtime: LineRealtime,
        windowSeconds: Int,
    ): WaitEntry? = filterAllInWindow(lineName, realtime, windowSeconds).firstOrNull()

    /** 同 [filterInWindow]，但返回窗口内全部班次（多辆 upcoming 车），按 travelTime 升序。 */
    fun filterAllInWindow(
        lineName: String,
        realtime: LineRealtime,
        windowSeconds: Int,
    ): List<WaitEntry> = allEntries(lineName, realtime).filter { it.travelTimeSeconds <= windowSeconds }

    /**
     * 不限窗口：返回所有 `travelTime >= 0` 的班次（多辆 upcoming 车），按 travelTime 升序；
     * eta 为 null / 负数（无车/无预测）的线路返回空列表。
     */
    fun allEntries(lineName: String, realtime: LineRealtime): List<WaitEntry> = realtime.etas
        .filter { it.travelTime >= 0 }
        .sortedBy { it.travelTime }
        .map { eta ->
            WaitEntry(
                lineName = lineName,
                minutes = waitMinutes(eta.travelTime),
                displayTime = eta.displayTime,
                travelTimeSeconds = eta.travelTime,
                arrivalTimeMs = eta.arrivalTime,
                busId = eta.busId,
                stopsAway = eta.stopsAway,
            )
        }

    /** 跨线合并：按 travelTime 升序，不限班数。 */
    fun mergeByTravelTime(entries: List<WaitEntry>): List<WaitEntry> =
        entries.sortedBy { it.travelTimeSeconds }

    /** 整体消化结果：领域候车条目与无车线路集合。 */
    data class DigestResult(
        val entries: List<WaitEntry>,
        /** 全部线路窗口内无车时为 true。 */
        val allNoBus: Boolean,
        /** 窗口内无车的线路名集合。 */
        val noCarLines: List<String> = emptyList(),
    )

    /**
     * 一步消化：对每条线路做窗口筛选，跨线合并升序。
     * [lines] 为 (线路显示名, 查询结果) 列表。
     */
    fun digest(
        lines: List<Pair<String, LineRealtime>>,
        windowSeconds: Int,
    ): DigestResult {
        val entries = lines.mapNotNull { (name, rt) -> filterInWindow(name, rt, windowSeconds) }
        val absent = lines.filter { (name, rt) ->
            filterInWindow(name, rt, windowSeconds) == null
        }.map { it.first }
        return DigestResult(
            entries = mergeByTravelTime(entries),
            allNoBus = entries.isEmpty(),
            noCarLines = absent,
        )
    }
}
