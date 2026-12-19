package com.mar.miwidget.client.chelaile

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/** 数据消化规则测试：窗口筛选、跨线合并、取整与多车返回。 */
class ChelaileDigestTest {

    private fun rt(travelTime: Int?, displayTime: String? = null) = LineRealtime(
        lineId = "L", lineName = "n", direction = 0, endStationName = "e",
        targetOrder = 1, realData = true,
        etas = travelTime?.let { listOf(BusEta(it, 1700000000000L + it * 1000L, displayTime)) } ?: emptyList(),
    )

    @Test
    fun `窗口筛选 travelTime 小于等于窗口秒数入选`() {
        val win = 20 * 60
        assertEquals(null, ChelaileDigest.filterInWindow("B8", rt(null), win))
        assertEquals(null, ChelaileDigest.filterInWindow("B8", rt(win + 1), win))
        // travelTime 为负 → 不入选（leanEta 已置 null，此处防御性再验一次）
        assertEquals(null, ChelaileDigest.filterInWindow("B8", rt(-1), win))
        val e = ChelaileDigest.filterInWindow("B8", rt(win), win)!!
        assertEquals("B8", e.lineName)
        assertEquals(20, e.minutes)
    }

    @Test
    fun `WaitEntry 保留原始 arrivalTime 与 travelTime 秒数`() {
        val e = ChelaileDigest.filterInWindow("B8", rt(240), 1200)!!
        assertEquals(240, e.travelTimeSeconds)
        assertEquals(1700000240000L, e.arrivalTimeMs)
        // eta.arrivalTime 缺失（-1）原样保留，由 UI 侧回落 displayTime
        val e2 = ChelaileDigest.filterInWindow(
            "B8",
            LineRealtime(
                lineId = "L", lineName = "n", direction = 0, endStationName = "e",
                targetOrder = 1, realData = true,
                etas = listOf(BusEta(240, -1L, null)),
            ),
            1200,
        )!!
        assertEquals(-1L, e2.arrivalTimeMs)
    }

    @Test
    fun `候车分钟四舍五入`() {
        assertEquals(0, ChelaileDigest.waitMinutes(0))
        assertEquals(0, ChelaileDigest.waitMinutes(29))
        assertEquals(1, ChelaileDigest.waitMinutes(30))
        assertEquals(3, ChelaileDigest.waitMinutes(170))
        assertEquals(18, ChelaileDigest.waitMinutes(1100))
    }

    @Test
    fun `跨线合并按 travelTime 升序不限班数`() {
        val entries = listOf(
            ChelaileDigest.filterInWindow("183路", rt(900), 1200)!!,
            ChelaileDigest.filterInWindow("B8", rt(300), 1200)!!,
            ChelaileDigest.filterInWindow("1路", rt(600), 1200)!!,
        )
        val merged = ChelaileDigest.mergeByTravelTime(entries)
        assertEquals(listOf("B8", "1路", "183路"), merged.map { it.lineName })
    }

    @Test
    fun `digest 全无车时 entries 空且 allNoBus 为真`() {
        val r = ChelaileDigest.digest(
            listOf("B8" to rt(null), "183路" to rt(2000)),
            1200,
        )
        assertTrue(r.allNoBus)
        assertTrue(r.entries.isEmpty())
        assertEquals(listOf("B8", "183路"), r.noCarLines)
    }

    @Test
    fun `digest 部分线路无车时只将无车线路放入 noCarLines`() {
        val r = ChelaileDigest.digest(
            listOf("B8" to rt(300), "183路" to rt(null), "1路" to rt(99999)),
            1200,
        )
        assertFalse(r.allNoBus)
        assertEquals(listOf("B8"), r.entries.map { it.lineName })
        assertEquals(listOf("183路", "1路"), r.noCarLines)
    }
    @Test
    fun `filterAllInWindow 返回窗口内全部车次 firstOrNull 为最早`() {
        val win = 20 * 60
        val multi = LineRealtime(
            lineId = "L", lineName = "n", direction = 0, endStationName = "e",
            targetOrder = 1, realData = true,
            etas = listOf(
                BusEta(900, 1700000900000L, null),
                BusEta(300, 1700000300000L, null),
                BusEta(1300, 1700001300000L, null), // 窗口外
            ),
        )
        val all = ChelaileDigest.filterAllInWindow("B8", multi, win)
        assertEquals(listOf(300, 900), all.map { it.travelTimeSeconds })
        assertEquals("B8", all[0].lineName)
        // filterInWindow = 最早一辆（兼容旧行为）
        assertEquals(300, ChelaileDigest.filterInWindow("B8", multi, win)!!.travelTimeSeconds)
    }

    @Test
    fun `allEntries 透传 busId 与站数 缺失为 null`() {
        val rt = LineRealtime(
            lineId = "L", lineName = "n", direction = 0, endStationName = "e",
            targetOrder = 21, realData = true,
            etas = listOf(BusEta(240, 1700000240000L, null, busId = "a1", stopsAway = 2)),
            passedBuses = listOf("p1"),
        )
        val e = ChelaileDigest.allEntries("B8", rt).single()
        assertEquals("a1", e.busId)
        assertEquals(2, e.stopsAway)
        assertEquals(240, e.travelTimeSeconds)
        // 旧式构造（无 busId / 站数）→ null，调用方按「无标识」处理
        assertEquals(null, ChelaileDigest.allEntries("B8", rt(300)).single().busId)
        assertEquals(null, ChelaileDigest.allEntries("B8", rt(300)).single().stopsAway)
    }
}
