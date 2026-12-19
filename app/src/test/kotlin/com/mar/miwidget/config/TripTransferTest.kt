package com.mar.miwidget.config

import com.mar.miwidget.data.TestPeriods
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TripTransferTest {

    private val trip = TestPeriods.trips[2] // 健身回来：3 线、各站不同、stationShort

    private fun fails(raw: String): String = try {
        TripTransfer.decode(raw); throw AssertionError("expected failure")
    } catch (e: TripTransferException) { e.message!! }

    private fun b64(json: String) = Base64.getEncoder().encodeToString(json.toByteArray())

    @Test
    fun `往返保真 含全部线路与坐标`() {
        assertEquals(trip, TripTransfer.decode(TripTransfer.encode(trip)))
    }

    @Test
    fun `导出串是单行 Base64 且带版本字段与单条 trip`() {
        val s = TripTransfer.encode(trip)
        assertTrue(!s.contains('\n') && !s.contains(' '))
        assertTrue(String(Base64.getDecoder().decode(s)).startsWith("""{"v":1,"trip":{"""))
    }

    @Test
    fun `粘贴带换行空白也能解码`() {
        val s = TripTransfer.encode(trip)
        val messy = "  " + s.chunked(60).joinToString("\n") + "\n "
        assertEquals(trip, TripTransfer.decode(messy))
    }

    @Test
    fun `非法输入明确报错`() {
        assertTrue(fails("").contains("空"))
        assertTrue(fails("###").isNotBlank())
        assertTrue(fails(b64("not json")).contains("格式"))
        val ok = TripTransfer.encode(trip)
        val v2 = String(Base64.getDecoder().decode(ok)).replace("\"v\":1", "\"v\":2")
        assertTrue(fails(b64(v2)).contains("版本"))
    }

    @Test
    fun `批量串被拒绝`() {
        assertTrue(fails(b64("""{"v":1,"trips":[]}""")).contains("批量"))
    }

    @Test
    fun `字段校验 全有或全无`() {
        fun enc(t: TripConfig) = TripTransfer.encode(t)
        assertTrue(fails(enc(trip.copy(name = " "))).contains("名称"))
        assertTrue(fails(enc(trip.copy(hour = 24))).contains("时点"))
        assertTrue(fails(enc(trip.copy(lines = emptyList()))).contains("线路"))
        assertTrue(fails(enc(trip.copy(lines = listOf(trip.lines[0].copy(lineId = ""))))).contains("lineId"))
    }

    @Test
    fun `prepareImport 换新 id 且不与现有冲突`() {
        val existing = listOf(trip)
        val p = TripTransfer.prepareImport(trip, existing, nowMs = 1000)
        assertEquals("trip-1000", p.id)
        assertNotEquals(trip.id, p.id)
        // 现有已含 trip-1000 → 顺延
        val p2 = TripTransfer.prepareImport(trip, existing + p, nowMs = 1000)
        assertEquals("trip-1001", p2.id)
    }

    @Test
    fun `重名自动加序号后缀`() {
        assertEquals("上班", TripTransfer.uniqueName("上班", listOf("下班")))
        assertEquals("上班 (2)", TripTransfer.uniqueName("上班", listOf("上班")))
        assertEquals("上班 (3)", TripTransfer.uniqueName("上班", listOf("上班", "上班 (2)")))
        val existing = listOf(trip)
        assertEquals("健身回来 (2)", TripTransfer.prepareImport(trip, existing).name)
    }

    @Test
    fun `旧导出串里的时窗与自动开关字段静默丢弃`() {
        // 旧版本（≤0.11.1）导出串带 windowMin / autoFetch / autoSwitch；解码后不得残留，也不得因此报错
        val legacyJson = TripConfigCodec.encodeOne(trip.copy(id = "old"))
            .replace("\"stationLabel\"", "\"windowMin\":20,\"autoFetch\":true,\"autoSwitch\":false,\"stationLabel\"")
        assertTrue(legacyJson.contains("windowMin"))
        val decoded = TripTransfer.decode(b64("""{"v":1,"trip":$legacyJson}"""))
        assertEquals(trip.copy(id = "old"), decoded)
        assertEquals(0L, decoded.revision)
    }

    @Test
    fun `duplicateName 原名加复制 重复再加序号`() {
        assertEquals("健身回来 (复制)", TripTransfer.duplicateName("健身回来", listOf("健身回来", "下班")))
        assertEquals("健身回来 (复制)", TripTransfer.duplicateName("  健身回来  ".trim(), emptyList()))
        assertEquals("健身回来 (复制 2)", TripTransfer.duplicateName("健身回来", listOf("健身回来 (复制)")))
        assertEquals("健身回来 (复制 3)", TripTransfer.duplicateName("健身回来", listOf("健身回来 (复制)", "健身回来 (复制 2)", "健身回来 (复制 5)")))
    }

    @Test
    fun `prepareDuplicate 换新 id 与复制名 revision 归零 保留时点线路站名`() {
        val source = trip.copy(revision = 7)
        val d = TripTransfer.prepareDuplicate(source, listOf(trip), nowMs = 1000)
        assertEquals("trip-1000", d.id)
        assertEquals("健身回来 (复制)", d.name)
        assertEquals(0L, d.revision)
        assertEquals(source.hour, d.hour)
        assertEquals(source.minute, d.minute)
        assertEquals(source.lines, d.lines)
        assertEquals(source.stationLabel, d.stationLabel)
        // 现有已含 trip-1000 → 顺延；名称已含「(复制)」→ 变「(复制 2)」
        val d2 = TripTransfer.prepareDuplicate(source, listOf(trip, d), nowMs = 1000)
        assertEquals("trip-1001", d2.id)
        assertEquals("健身回来 (复制 2)", d2.name)
        // 原名带空白 → 先 trim 再加后缀
        assertEquals("上班 (复制)", TripTransfer.prepareDuplicate(source.copy(name = " 上班 "), emptyList(), 1).name)
    }

    @Test
    fun `未定时行程往返 且半个时点被拒`() {
        val untimed = trip.copy(hour = null, minute = null)
        assertEquals(untimed, TripTransfer.decode(TripTransfer.encode(untimed)))
        assertTrue(fails(TripTransfer.encode(trip.copy(minute = null))).contains("时点"))
    }
}
