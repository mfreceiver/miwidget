package com.mar.miwidget.ui.dialog

import com.mar.miwidget.data.Arrival
import com.mar.miwidget.data.BusRow
import org.junit.Assert.assertEquals
import org.junit.Test

/** 弹窗排序纯函数：只按到站时间（全局升序，同线多辆交错）。 */
class DialogSortTest {

    private val q = 1_000_000L
    private fun row(line: String, travel: Int, arrival: Long? = null) =
        BusRow(line, travel, arrivalTime = arrival)

    @Test
    fun `byTime arrivalTime 优先全局升序 同线多辆交错`() {
        val rows = listOf(
            row("183路", 100, arrival = q + 300_000),
            row("B8", 50, arrival = q + 500_000),
            row("1路", 60, arrival = q + 100_000),
            row("B8", 200, arrival = q + 700_000),
        )
        assertEquals(
            listOf("1路", "183路", "B8", "B8"),
            DialogSort.byTime(rows, q).map { it.line },
        )
    }

    @Test
    fun `byTime arrivalTime 缺失按 travelTime 推算排序`() {
        val rows = listOf(
            row("B8", 600),       // key = q+600s
            row("183路", 100, arrival = q + 300_000), // q+300s
        )
        assertEquals(listOf("183路", "B8"), DialogSort.byTime(rows, q).map { it.line })
    }
}

/** 新页面（DialogProjection.Arrival）排序：只读 projection 固化的 predictedAt，逐线后到不移动已有车辆。 */
class DialogSortArrivalTest {

    private val q = 1_700_000_000_000L

    private fun arrival(line: String, predictedAt: Long, minutes: Int) = Arrival(
        row = BusRow(line, 0), predictedAt = predictedAt, minutes = minutes,
    )

    @Test
    fun `逐线后到不移动已有车辆的预测时刻`() {
        // 第一批：183 与 9路 已到；第二批：B8 后到。已有车辆的 predictedAt 原样保留，顺序只按固化时刻。
        val first = listOf(
            arrival("183路", q + 300_000, 5),
            arrival("9路", q + 120_000, 2),
        )
        val second = listOf(arrival("B8", q + 200_000, 3))
        val merged = first + second
        assertEquals(
            listOf("9路", "B8", "183路"),
            DialogSort.byTime(merged).map { it.row.line },
        )
        // 已有车辆的固化时刻未被后到数据改写
        assertEquals(q + 300_000, merged[0].predictedAt)
        assertEquals(q + 120_000, merged[1].predictedAt)
        assertEquals(q + 300_000, DialogSort.sortKey(first[0]))
    }

    @Test
    fun `byTime 同一刻按线路名稳定`() {
        val list = listOf(arrival("B8", q, 1), arrival("183路", q, 1))
        assertEquals(listOf("183路", "B8"), DialogSort.byTime(list).map { it.row.line })
    }
}
