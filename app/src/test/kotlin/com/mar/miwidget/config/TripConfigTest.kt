package com.mar.miwidget.config

import com.mar.miwidget.data.BusConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// TripConfig 序列化往返 + 行程 → 查询配置映射。

class TripConfigTest {

    private fun sampleTrip(): TripConfig = TripConfig(
        id = "fixed-id",
        name = "上班",
        hour = 7,
        minute = 20,
        lines = listOf(
            TripLine(
                name = "B8", lineId = "020-00001-1", targetOrder = 5, direction = "1",
                fromStation = "测试站A", stationId = "020-90001",
                lat = 23.001001, lng = 113.001001,
            ),
        ),
        stationLabel = "测试站A",
    )

    @Test
    fun `序列化往返保真`() {
        val trips = listOf(sampleTrip(), sampleTrip().copy(id = "b", name = "下班"))
        val decoded = TripConfigCodec.decode(TripConfigCodec.encode(trips))
        assertEquals(trips, decoded)
    }

    @Test
    fun `decode 脏数据返回 null`() {
        assertNull(TripConfigCodec.decode("not-json"))
        assertNull(TripConfigCodec.decode(null))
    }

    @Test
    fun `encodeDefaults 使缺省字段可往返`() {
        val minimal = TripConfig(id = "m", name = "x", hour = 1, minute = 2)
        assertEquals(minimal, TripConfigCodec.decode(TripConfigCodec.encode(listOf(minimal)))?.single())
    }

    @Test
    fun `单行程 encodeOne decodeOne 往返`() {
        assertEquals(sampleTrip(), TripConfigCodec.decodeOne(TripConfigCodec.encodeOne(sampleTrip())))
    }

    @Test
    fun `decodeList 整串脏抛 ConfigFormatException`() {
        try {
            TripConfigCodec.decodeList("not-json"); throw AssertionError("expected throw")
        } catch (_: ConfigFormatException) { }
        try {
            TripConfigCodec.decodeList("""{"a":1}"""); throw AssertionError("expected throw")
        } catch (_: ConfigFormatException) { }
    }

    @Test
    fun `旧数据含时窗与自动开关字段时静默丢弃`() {
        // 旧版本（≤0.11.1）导出串仍带 windowMin / autoFetch / autoSwitch，解码必须忽略而不是抛错
        val legacy = """[{"id":"am","name":"上班","hour":7,"minute":20,"windowMin":20,"autoFetch":false,"autoSwitch":true,""" +
            """"lines":[{"name":"B8","lineId":"020-00001-1","targetOrder":5,"direction":"1","fromStation":"测试站A",""" +
            """"stationId":"020-90001","lat":23.001001,"lng":113.001001}],"stationLabel":"测试站A","revision":3}]"""
        val decoded = TripConfigCodec.decode(legacy)!!.single()
        assertEquals(TripConfig("am", "上班", 7, 20, sampleTrip().lines, "测试站A", 3), decoded)
        assertEquals(listOf(decoded), TripConfigCodec.decodeList(legacy))
        assertEquals(decoded, TripConfigCodec.decodeOne(legacy.removePrefix("[").removeSuffix("]")))
        // 重新编码后不再带旧字段，再解码仍等价
        val reencoded = TripConfigCodec.encode(listOf(decoded))
        assertTrue(!reencoded.contains("windowMin") && !reencoded.contains("autoFetch") && !reencoded.contains("autoSwitch"))
        assertEquals(decoded, TripConfigCodec.decode(reencoded)!!.single())
    }

    @Test
    fun `cfgOf 映射线路与站点 空线路返回 null`() {
        val cfg = BusConfig.cfgOf(sampleTrip())!!
        assertEquals("测试站A", cfg.station)
        assertEquals("B8", cfg.lines[0].line)
        assertEquals("020-00001-1", cfg.lines[0].lineId)
        assertEquals("fixed-id", cfg.period.id)
        assertNull(BusConfig.cfgOf(sampleTrip().copy(lines = emptyList())))
    }

    @Test
    fun `requestOf 带城市与线路参数`() {
        val line = BusConfig.cfgOf(sampleTrip())!!.lines[0]
        val req = BusConfig.requestOf(line)
        assertEquals("040", req.cityId)
        assertEquals("020-00001-1", req.lineId)
        assertEquals(5, req.targetOrder)
    }
}
