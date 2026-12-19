package com.mar.miwidget.config

import com.mar.miwidget.debuglog.DebugLog
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// 批次 3 第一阶段（sonnet 审阅修订）：原子读改写 / 读失败不回落默认 / 元素容错 / 备份 / 并发。

class ConfigRepositoryTest {

    private fun mem(raw: String? = null) = MemTripConfigPersistence().apply { this.raw = raw }

    @Test
    fun `空存储返回空列表且不写回`() = runTest {
        val m = mem()
        val r = ConfigRepository(m)
        assertEquals(emptyList<TripConfig>(), r.trips())
        assertNull(m.raw) // 「不存在」→ 无内置默认，空列表，不落盘
    }

    @Test
    fun `整串脏数据 trips 抛异常不回落默认`() = runTest {
        val r = ConfigRepository(mem("garbage"))
        try {
            r.trips(); throw AssertionError("expected ConfigFormatException")
        } catch (_: ConfigFormatException) { }
    }

    @Test
    fun `整串脏数据 mutate 抛异常且不写回不备份`() = runTest {
        val m = mem("garbage")
        val r = ConfigRepository(m)
        try {
            r.add(TripConfig(id = "a", name = "x", hour = 1, minute = 0))
            throw AssertionError("expected ConfigFormatException")
        } catch (_: ConfigFormatException) { }
        assertEquals("garbage", m.raw)
        assertNull(m.backup)
    }

    @Test
    fun `单个脏元素丢弃其余保留`() = runTest {
        val good = TripConfig(id = "g", name = "好行程", hour = 7, minute = 0)
        val raw = TripConfigCodec.encode(listOf(good)) // 合法串
        // 手工构造 [good, 脏元素] 数组串
        val dirty = raw.removeSuffix("]") + ",{\"id\":\"d\"}]" // 缺 name/hour 等必填字段
        val r = ConfigRepository(mem(dirty))
        val trips = r.trips()
        assertEquals(1, trips.size)
        assertEquals("好行程", trips.single().name)
    }

    @Test
    fun `旧 JSON 缺字段元素被丢弃`() = runTest {
        // 旧版本 JSON：多出的 lineId 元素缺 stationId → 整元素丢弃
        val raw = """[{"id":"old","name":"旧","hour":7,"minute":20,"windowMin":20,
            "lines":[{"name":"B8","lineId":"020-1","targetOrder":9,"direction":"1","fromStation":"s","lat":1.0,"lng":2.0}]}]""".trimIndent()
        val decoded = TripConfigCodec.decodeList(raw)
        assertEquals(1, decoded.size)
        assertTrue(decoded.single().lines.isEmpty()) // 缺 stationId 的线路元素丢弃，行程保留
    }

    @Test
    fun `add 追加并持久化`() = runTest {
        val m = mem()
        val r = ConfigRepository(m)
        val before = r.trips().size
        val next = r.add(TripConfig(id = "n1", name = "夜归", hour = 22, minute = 0))
        assertEquals(before + 1, next.size)
        assertEquals("夜归", next.last().name)
        assertEquals(next, ConfigRepository(m).trips())
    }

    @Test
    fun `save 按 id 覆盖，不存在则追加`() = runTest {
        val r = ConfigRepository(mem())
        r.add(TripConfig(id = "s1", name = "一", hour = 7, minute = 0))
        r.add(TripConfig(id = "s2", name = "二", hour = 8, minute = 0))
        val orig = r.trips()
        val renamed = orig.first().copy(name = "改名")
        val saved = r.save(renamed)
        assertEquals(orig.size, saved.size)
        assertEquals("改名", saved.first().name)
        assertEquals(orig.map { it.id }, saved.map { it.id })
        val appended = r.save(TripConfig(id = "new", name = "新", hour = 6, minute = 0))
        assertEquals(saved.size + 1, appended.size)
    }

    @Test
    fun `delete 按 id 删除`() = runTest {
        val r = ConfigRepository(mem())
        r.add(TripConfig(id = "s1", name = "一", hour = 7, minute = 0))
        r.add(TripConfig(id = "s2", name = "二", hour = 8, minute = 0))
        val orig = r.trips()
        val after = r.delete(orig.first().id)
        assertEquals(orig.size - 1, after.size)
        assertTrue(after.none { it.id == orig.first().id })
    }

    @Test
    fun `覆盖前原串备份到 backup`() = runTest {
        val m = mem()
        val r = ConfigRepository(m)
        val first = r.add(TripConfig(id = "n1", name = "一", hour = 1, minute = 0))
        val snapshotAfterFirst = m.raw
        r.add(TripConfig(id = "n2", name = "二", hour = 2, minute = 0))
        assertEquals(snapshotAfterFirst, m.backup) // 第二次写前，第一次的串已备份
        assertEquals(TripConfigCodec.decodeList(m.backup!!), first)
    }

    @Test
    fun `并发 mutate 不丢更新`() = runTest {
        val m = mem()
        val r = ConfigRepository(m)
        val base = r.trips().size
        (1..50).map { i ->
            async { r.add(TripConfig(id = "c$i", name = "并发$i", hour = 1, minute = 0)) }
        }.awaitAll()
        // 每个并发 add 都应体现在最终持久化串里（无丢更新）
        assertEquals(base + 50, TripConfigCodec.decodeList(m.raw!!).size)
    }

    @Test
    fun `importTrip 原子新增 换 id 且重名加后缀`() = runTest {
        val r = ConfigRepository(mem())
        val t = TripConfig(id = "orig", name = "上班")
        val a = r.importTrip(t)
        assertEquals(listOf("上班"), a.map { it.name })
        assertTrue(a[0].id != "orig")
        val b = r.importTrip(t)
        assertEquals(listOf("上班", "上班 (2)"), b.map { it.name })
        assertEquals(2, b.map { it.id }.toSet().size)
    }

    @Test
    fun `duplicate 原子复制 保留初始版本 0 之后编辑再递增 且 id 不存在返回空结果`() = runTest {
        val m = mem()
        val r = ConfigRepository(m)
        val source = r.importTrip(TripConfig(id = "orig", name = "上班", hour = 7, minute = 20)).single()
        val firstRes = r.duplicateWithResult(source.id)
        val after = firstRes.trips
        assertEquals(2, after.size)
        assertEquals(source, after[0]) // 原行程不动（含 revision）
        val copy = after[1]
        assertEquals(copy, firstRes.created)
        assertTrue(copy.id != source.id)
        assertEquals("上班 (复制)", copy.name)
        assertEquals(7, copy.hour)
        assertEquals(20, copy.minute)
        assertEquals(0L, copy.revision) // 复制件初始版本保持 0
        val reloaded = ConfigRepository(m).trips()
        assertEquals(after, reloaded) // 重新从持久化读出一致，版本仍为 0
        assertEquals(0L, reloaded[1].revision)
        // 之后对副本编辑保存，版本递增为正数
        val edited = r.save(copy.copy(stationLabel = "新站名")).first { it.id == copy.id }
        assertTrue(edited.revision > 0L)
        // 再复制一次 → 名字顺延且初始版本仍为 0
        val secondRes = r.duplicateWithResult(source.id)
        assertEquals("上班 (复制 2)", secondRes.created?.name)
        assertEquals(0L, secondRes.created?.revision)
        // id 不存在 → created 为 null、原样返回且不写回
        val before = m.raw
        val missing = r.duplicateWithResult("nope")
        assertNull(missing.created)
        assertEquals(3, missing.trips.size)
        assertEquals(before, m.raw)
    }

    @Test
    fun `修改站序或站名推进版本且重建不复用`() = runTest {
        val persistence = mem()
        val repo = ConfigRepository(persistence)
        val trip = com.mar.miwidget.data.TestPeriods.trips.first()
        val first = repo.save(trip).single()
        val reordered = first.copy(lines = first.lines.map { it.copy(targetOrder = it.targetOrder + 1) })
        val next = repo.save(reordered).single()
        val longer = repo.save(next.copy(stationLabel = "新站名")).single()
        assertTrue(first.revision < next.revision)
        assertTrue(next.revision < longer.revision)
        assertEquals(longer, repo.save(longer).single())
        repo.delete(trip.id)
        val rebuilt = ConfigRepository(persistence).save(trip).single()
        assertTrue(longer.revision < rebuilt.revision)
    }

}
