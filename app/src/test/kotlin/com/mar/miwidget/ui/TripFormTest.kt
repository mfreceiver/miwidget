package com.mar.miwidget.ui

import com.mar.miwidget.config.TripConfig
import com.mar.miwidget.config.TripLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 行程表单校验与列表副标题纯逻辑测试（防回归：空线路校验绕过 M9、副标题线路计数错误 M8）。 */
class TripFormTest {

    private fun sampleLine(
        name: String = "B8",
        lineId: String = "040-10001-1",
        order: Int = 5,
        stationId: String = "040-st-1",
        lat: Double = 23.1291,
        lng: Double = 113.2644,
    ) = TripLine(
        name = name,
        lineId = lineId,
        targetOrder = order,
        direction = "1",
        fromStation = "天河公交场",
        stationId = stationId,
        lat = lat,
        lng = lng,
    )

    @Test
    fun `tripSubtitle 区分未设时点与已设时点并准确统计线路数`() {
        val emptyUntimed = TripConfig(id = "t0", name = "空行程", lines = emptyList())
        assertEquals("未设时点 · 0 条线", tripSubtitle(emptyUntimed))

        val untimedTwo = TripConfig(id = "t1", name = "健身", lines = listOf(sampleLine("183路"), sampleLine("B8")))
        assertEquals("未设时点 · 2 条线", tripSubtitle(untimedTwo))

        val timedThree = TripConfig(
            id = "t2",
            name = "早班",
            hour = 8,
            minute = 5,
            lines = listOf(sampleLine("1"), sampleLine("2"), sampleLine("3")),
        )
        assertEquals("08:05 · 3 条线", tripSubtitle(timedThree))
    }

    @Test
    fun `resolve 合法草稿会裁剪名称并解析各线路数字字段`() {
        val trip = TripConfig(
            id = "t1",
            name = "  上班通勤  ",
            hour = 8,
            minute = 30,
            lines = listOf(sampleLine(order = 1, lat = 1.0, lng = 2.0)),
        )
        val draft = trip.toDraft().copy(
            lineNumbers = mapOf(0 to LineNumbers(targetOrder = " 12 ", lat = "23.135", lng = "113.268")),
        )

        var error: String? = null
        val resolved = draft.resolve { error = it }

        assertNull(error)
        requireNotNull(resolved)
        assertEquals("上班通勤", resolved.name)
        assertEquals(12, resolved.lines.single().targetOrder)
        assertEquals(23.135, resolved.lines.single().lat, 1e-6)
        assertEquals(113.268, resolved.lines.single().lng, 1e-6)
    }

    @Test
    fun `resolve 拒绝空名称或全空白名称`() {
        val draft = TripConfig(id = "t1", name = "   ", lines = listOf(sampleLine())).toDraft()
        var error: String? = null
        assertNull(draft.resolve { error = it })
        assertEquals("名称不能为空", error)
    }

    @Test
    fun `resolve 拒绝空线路列表`() {
        val draft = TripConfig(id = "t1", name = "有效行程名", lines = emptyList()).toDraft()
        var error: String? = null
        assertNull(draft.resolve { error = it })
        assertEquals("至少保留 1 条线路", error)
    }

    @Test
    fun `resolve 拒绝空白 lineId 或 stationId 并指出具体线路序号`() {
        val badLineId = TripConfig(
            id = "t1",
            name = "上班",
            lines = listOf(sampleLine(), sampleLine(lineId = "  ")),
        ).toDraft()
        var error: String? = null
        assertNull(badLineId.resolve { error = it })
        assertEquals("线路 2 的 lineId / stationId 不能为空", error)

        val badStationId = TripConfig(
            id = "t2",
            name = "上班",
            lines = listOf(sampleLine(stationId = "")),
        ).toDraft()
        error = null
        assertNull(badStationId.resolve { error = it })
        assertEquals("线路 1 的 lineId / stationId 不能为空", error)
    }

    @Test
    fun `resolve 拒绝缺失或非法的数字编辑字段`() {
        val trip = TripConfig(id = "t1", name = "下班", lines = listOf(sampleLine(), sampleLine()))
        val draft = trip.toDraft().let {
            it.copy(lineNumbers = it.lineNumbers + (1 to LineNumbers(targetOrder = "abc", lat = "23.1", lng = "113.2")))
        }
        var error: String? = null
        assertNull(draft.resolve { error = it })
        assertEquals("线路 2 的数字字段未填完整", error)

        val missingLat = trip.toDraft().let {
            it.copy(lineNumbers = it.lineNumbers + (0 to LineNumbers(targetOrder = "3", lat = "", lng = "113.2")))
        }
        error = null
        assertNull(missingLat.resolve { error = it })
        assertEquals("线路 1 的数字字段未填完整", error)
    }

    @Test
    fun `删除中间线路并前移数字态后 resolve 对齐正确线路`() {
        val l0 = sampleLine(name = "A线", lineId = "040-1", order = 1, lat = 23.10, lng = 113.10)
        val l1 = sampleLine(name = "B线", lineId = "040-2", order = 2, lat = 23.20, lng = 113.20)
        val l2 = sampleLine(name = "C线", lineId = "040-3", order = 3, lat = 23.30, lng = 113.30)
        val draft = TripConfig(id = "t1", name = "多线", lines = listOf(l0, l1, l2)).toDraft()

        val afterEditC = draft.copy(
            lineNumbers = draft.lineNumbers + (2 to LineNumbers("9", "23.33", "113.33")),
        )
        val afterRemoveB = afterEditC.copy(
            trip = afterEditC.trip.copy(lines = afterEditC.trip.lines.filterIndexed { i, _ -> i != 1 }),
            lineNumbers = afterEditC.lineNumbers.removeLineAt(1),
        )

        var error: String? = null
        val resolved = afterRemoveB.resolve { error = it }
        assertNull(error)
        requireNotNull(resolved)
        assertEquals(listOf("A线", "C线"), resolved.lines.map { it.name })
        assertEquals(1, resolved.lines[0].targetOrder)
        assertEquals(9, resolved.lines[1].targetOrder)
        assertTrue(resolved.lines[1].lat == 23.33)
    }
}
