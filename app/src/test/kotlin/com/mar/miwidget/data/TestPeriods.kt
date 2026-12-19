package com.mar.miwidget.data

import com.mar.miwidget.config.TripConfig
import com.mar.miwidget.config.TripLine

/** 测试用固定行程（时点与线路）。 */
object TestPeriods {
    val COMMUTE_AM = Period("am", "上班", 7, 20)
    val GYM_GO = Period("gym-go", "去健身", 12, 0)
    val GYM_BACK = Period("gym-back", "健身回来", 13, 20)
    val COMMUTE_PM = Period("pm", "下班", 17, 30)
    val all = listOf(COMMUTE_AM, GYM_GO, GYM_BACK, COMMUTE_PM)

    private fun line(name: String, id: String, order: Int, st: String, lat: Double, lng: Double, short: String? = null) =
        TripLine(name, id, order, id.substringAfterLast('-'), short ?: "站", st, lat, lng, short)

    val trips: List<TripConfig> = listOf(
        TripConfig("am", "上班", 7, 20, listOf(
            line("B8", "020-00001-1", 5, "020-90001", 23.001001, 113.001001),
            line("183路", "020-00002-1", 6, "020-90001", 23.001001, 113.001001)), stationLabel = "测试站A"),
        TripConfig("gym-go", "去健身", 12, 0, listOf(
            line("B8", "020-00001-0", 7, "020-90002", 23.002002, 113.002002),
            line("183路", "020-00002-0", 8, "020-90002", 23.002002, 113.002002),
            line("1路", "020-00003-1", 4, "020-90002", 23.002002, 113.002002)), stationLabel = "测试站B①"),
        TripConfig("gym-back", "健身回来", 13, 20, listOf(
            line("B8", "020-00001-1", 9, "020-90003", 23.003003, 113.003003, "测试站C①"),
            line("183路", "020-00002-1", 10, "020-90004", 23.004004, 113.004004, "测试站C②"),
            line("1路", "020-00003-0", 11, "020-90005", 23.005005, 113.005005, "测试站D②")), stationLabel = "3站"),
        TripConfig("pm", "下班", 17, 30, listOf(
            line("B8", "020-00001-0", 7, "020-90002", 23.002002, 113.002002),
            line("183路", "020-00002-0", 8, "020-90002", 23.002002, 113.002002)), stationLabel = "测试站B①"),
    )

    fun cfg(p: Period): BusPeriodCfg = BusConfig.cfgOf(trips.first { it.id == p.id })!!
}
