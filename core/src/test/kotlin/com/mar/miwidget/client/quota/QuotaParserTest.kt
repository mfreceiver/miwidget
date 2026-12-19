package com.mar.miwidget.client.quota

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** [QuotaParser] 纯函数：按上游响应发现读数项（设计 §1.3 / §1.4）。 */
class QuotaParserTest {

    private fun parse(body: String, log: (String) -> Unit = {}): QuotaSnapshot =
        QuotaParser.parse(Json.parseToJsonElement(body).jsonObject, log)

    @Test
    fun `节点内先 windows 再 pools 池内按键出现顺序 全程不排序`() {
        val snap = parse(
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":{
              "zeta":{"display_name":"Zeta","windows":{"1w":{"used_percent":1},"5h":{"used_percent":2}}},
              "alpha":{"display_name":"Alpha","pools":{"b":{"display_name":"B","1w":{"used_percent":3},"5h":{"used_percent":4}},"a":{"display_name":"A","5h":{"used_percent":5}}}}
            }}""".trimIndent(),
        )
        assertEquals(
            listOf("zeta/1w", "zeta/5h", "alpha/b/1w", "alpha/b/5h", "alpha/a/5h"),
            snap.items.map { it.key.id },
        )
    }

    @Test
    fun `ocgo windows 为 null 空对象 或 含 1mo 窗口 分别得到 0 0 3 项且不抛`() {
        val nulls = parse("""{"object":"relay_upstream_status","schema_version":2,"upstreams":{"ocgo":{"provider":"ocgo","windows":null}}}""")
        assertTrue(nulls.items.isEmpty())
        val empty = parse("""{"object":"relay_upstream_status","schema_version":2,"upstreams":{"ocgo":{"provider":"ocgo","windows":{}}}}""")
        assertTrue(empty.items.isEmpty())
        val months = parse(
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":{"ocgo":{"provider":"ocgo","display_name":"OC Go","windows":{
              "5h":{"used_percent":11.0},"1w":{"used_percent":22.0},"1mo":{"used_percent":33.0}}}}}""".trimIndent(),
        )
        assertEquals(listOf("ocgo/5h", "ocgo/1w", "ocgo/1mo"), months.items.map { it.key.id })
        assertEquals(listOf(11.0, 22.0, 33.0), months.items.map { it.usedPercent })
        assertEquals("OC Go", months.items[0].nodeDisplayName)
        assertNull(months.items[0].poolDisplayName)
    }

    @Test
    fun `kimi 节点缺窗口 得到 0 项`() {
        val snap = parse("""{"object":"relay_upstream_status","schema_version":2,"upstreams":{"kimi":{"provider":"kimi","display_name":"Kimi"}}}""")
        assertTrue(snap.items.isEmpty())
    }

    @Test
    fun `某窗口 used_percent 变成对象 该项 NO_DATA 其余正常`() {
        val snap = parse(
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":{"glm":{"display_name":"GLM","windows":{
              "5h":{"used_percent":{"raw":"93"},"resets_at":"2026-11-02T05:59:28Z"},
              "1w":{"used_percent":12.5}}}}}""".trimIndent(),
        )
        assertEquals(2, snap.items.size)
        val bad = snap.items[0]
        assertEquals(QuotaItemStatus.NO_DATA, bad.status)
        assertNull(bad.usedPercent)
        assertEquals(1_793_599_168_000L, bad.resetsAt) // 读数坏了不影响其他字段
        assertEquals(QuotaItemStatus.OK, snap.items[1].status)
        assertEquals(12.5, snap.items[1].usedPercent)
    }

    @Test
    fun `按 used_percent 键是否存在选择来源 两种来源统一夹取`() {
        val snap = parse(
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":{"glm":{"windows":{
              "missing":{"remaining_percent":12.5},
              "null":{"used_percent":null,"remaining_percent":50},
              "malformed":{"used_percent":{},"remaining_percent":50},
              "both":{"used_percent":20,"remaining_percent":50},
              "used_outside":{"used_percent":120},
              "remaining_outside":{"remaining_percent":120}}}}}""".trimIndent(),
        )
        assertEquals(listOf(87.5, null, null, 20.0, 100.0, 0.0), snap.items.map { it.usedPercent })
        assertEquals(listOf("null", "malformed"), snap.items.filter { it.status == QuotaItemStatus.NO_DATA }.map { it.key.window })
    }

    @Test
    fun `null 字符串 布尔和指数溢出均无读数`() {
        val snap = parse(
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":{"glm":{"windows":{
              "null":{"used_percent":null},"string":{"used_percent":"12.5"},
              "bool":{"used_percent":true},"overflow":{"used_percent":1e999,"remaining_percent":50}}}}}""".trimIndent(),
        )
        assertEquals(4, snap.items.size)
        assertTrue(snap.items.all { it.status == QuotaItemStatus.NO_DATA && it.usedPercent == null })
    }

    @Test
    fun `扩展年仅丢弃单个时间字段 负纪元观测时间按 epochSecond`() {
        val snap = parse(
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":{
              "empty":{"observed_at":"1969-12-31T23:59:59.900Z"},
              "glm":{"observed_at":"1970-01-01T00:00:05Z","windows":{
                "5h":{"used_percent":10,"resets_at":"+999999999-12-31T23:59:59Z"}}}
            }}""".trimIndent(),
        )
        assertEquals(5L, snap.observedEpochSeconds)
        assertEquals(10.0, snap.items.single().usedPercent)
        assertEquals(5_000L, snap.items.single().observedAt)
        assertNull(snap.items.single().resetsAt)

        // 全为负纪元节点时，observedEpochSeconds 按 Instant.epochSecond 向下取整为 -1L，且项级保留毫秒 -100L
        val negativeOnly = parse(
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":{
              "older":{"observed_at":"1969-12-31T23:59:50Z"},
              "empty":{"observed_at":"1969-12-31T23:59:59.900Z","windows":{"5h":{"used_percent":20}}}
            }}""".trimIndent(),
        )
        assertEquals(-1L, negativeOnly.observedEpochSeconds)
        assertEquals(-100L, negativeOnly.items.single().observedAt)
    }

    @Test
    fun `display_name 缺失 空白 或 非字符串 时为 null 读数照常`() {
        val snap = parse(
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":{
              "glm":{"display_name":"   ","windows":{"5h":{"used_percent":1}}},
              "codex-1":{"display_name":7,"windows":{"1w":{"used_percent":2}}},
              "kimi":{"windows":{"5h":{"used_percent":3}}},
              "antigravity":{"display_name":"Antigravity","pools":{"gemini":{"display_name":"","5h":{"used_percent":4}},"3p":{"display_name":null,"1w":{"used_percent":5}}}}
            }}""".trimIndent(),
        )
        assertEquals(listOf(null, null, null, "Antigravity", "Antigravity"), snap.items.map { it.nodeDisplayName })
        assertEquals(listOf(null, null, null, null, null), snap.items.map { it.poolDisplayName })
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0, 5.0), snap.items.map { it.usedPercent })
    }

    @Test
    fun `stale true 透传到该节点全部项 其他节点默认 false`() {
        val snap = parse(
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":{
              "glm":{"stale":true,"windows":{"5h":{"used_percent":1},"1w":{"used_percent":2}}},
              "codex-1":{"stale":false,"windows":{"1w":{"used_percent":3}}},
              "antigravity":{"stale":true,"pools":{"gemini":{"5h":{"used_percent":4}},"3p":{"5h":{"used_percent":5}}}},
              "kimi":{"stale":"true","windows":{"5h":{"used_percent":6}}}
            }}""".trimIndent(),
        )
        assertEquals(listOf(true, true, false, true, true, false), snap.items.map { it.stale })
    }

    @Test
    fun `时间字段畸形或缺失 对应字段为 null 读数保留`() {
        val snap = parse(
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":{"glm":{"display_name":"GLM","windows":{
              "5h":{"used_percent":10,"resets_at":"not-a-time","window_started_at":1700000000},
              "1w":{"used_percent":20,"resets_at":null},
              "2w":{"used_percent":30}
            }}}}""".trimIndent(),
        )
        assertEquals(listOf(10.0, 20.0, 30.0), snap.items.map { it.usedPercent })
        assertTrue(snap.items.all { it.status == QuotaItemStatus.OK })
        assertNull(snap.items[0].resetsAt)
        assertNull(snap.items[0].windowStartedAt)
        assertNull(snap.items[1].resetsAt)
        assertNull(snap.items[1].windowStartedAt)
        assertNull(snap.items[2].resetsAt)
    }

    @Test
    fun `节点值是字符串 pools 是数组 成员是数组 均跳过 不抛 并记诊断`() {
        val logs = mutableListOf<String>()
        val snap = parse(
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":{
              "glm":"unavailable",
              "antigravity":{"pools":[1,2,3]},
              "codex-1":{"windows":[],"display_name":"Codex"},
              "kimi":{"display_name":"Kimi","pools":{"gemini":"oops","3p":{"5h":{"used_percent":5}}}},
              "ocgo":{"windows":{"5h":[1,2],"1w":{"used_percent":6}}}
            }}""".trimIndent(),
            logs::add,
        )
        assertEquals(listOf("kimi/3p/5h", "ocgo/1w"), snap.items.map { it.key.id })
        assertEquals(
            listOf(
                "node=glm not-an-object skipped",
                "node=antigravity pools-not-an-object skipped",
                "node=kimi pool=gemini not-an-object skipped",
            ),
            logs,
        )
    }

    @Test
    fun `schema_version 缺失 字符串 小数或非 2 抛 QuotaSchemaException`() {
        val missing = assertThrows(QuotaSchemaException::class.java) { parse("""{"object":"relay_upstream_status","upstreams":{}}""") }
        assertNull(missing.version)
        val string = assertThrows(QuotaSchemaException::class.java) { parse("""{"object":"relay_upstream_status","schema_version":"2","upstreams":{}}""") }
        assertNull(string.version)
        for (version in listOf("2.0", "2.9", "2e0", "+2", "02", "{}", "null")) {
            assertThrows(QuotaSchemaException::class.java) {
                parse("""{"object":"relay_upstream_status","schema_version":$version,"upstreams":{}}""")
            }
        }
        val one = assertThrows(QuotaSchemaException::class.java) { parse("""{"object":"relay_upstream_status","schema_version":1,"upstreams":{}}""") }
        assertEquals(1, one.version)
        assertEquals("unsupported schema_version 1 (expected 2)", one.message)
    }

    @Test
    fun `合法空树与缺失或错误 object 封套可区分`() {
        assertTrue(parse("""{"object":"relay_upstream_status","schema_version":2,"upstreams":{}}""").items.isEmpty())
        for (field in listOf("", """"object":"other",""", """"object":{},""", """"object":null,""")) {
            val error = assertThrows(QuotaSchemaException::class.java) {
                parse("""{${field}"schema_version":2,"upstreams":{}}""")
            }
            assertTrue(error.invalidObject)
        }
    }

    @Test
    fun `upstreams 缺失或非对象抛 QuotaSchemaException`() {
        for (raw in listOf(
            """{"object":"relay_upstream_status","schema_version":2}""",
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":null}""",
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":[]}""",
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":"bad"}""",
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":{"glm":false}}""",
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":{"glm":{"windows":[]}}}""",
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":{"ag":{"pools":[1,2]}}}""",
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":{"glm":{"windows":{"5h":false}}}}""",
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":{"ag":{"pools":{"gemini":{"5h":false}}}}}""",
        )) {
            val error = assertThrows("expected QuotaSchemaException for $raw", QuotaSchemaException::class.java) {
                parse(raw)
            }
            assertTrue("expected invalidUpstreams for $raw", error.invalidUpstreams)
            assertTrue(QuotaEndpoint.describe(error).contains("upstreams"))
        }

        // 混合边界：只要存在结构合法的空节点（如 ocgo windows=null），同级畸形节点按单节点容错跳过，不抛整包异常
        val mixedLogs = mutableListOf<String>()
        val mixedEmpty = parse(
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":{"ocgo":{"windows":null},"glm":false}}""",
            mixedLogs::add,
        )
        assertTrue(mixedEmpty.items.isEmpty())
        assertEquals(listOf("node=glm not-an-object skipped"), mixedLogs)

        // 唯一产出为 NO_DATA 且同节点另含非对象窗口时，因已有 QuotaItem 产出仍返回该 NO_DATA 项
        val noDataWithMalformed = parse("""{"object":"relay_upstream_status","schema_version":2,"upstreams":{"glm":{"windows":{"5h":{"used_percent":null},"1w":false}}}}""")
        assertEquals(1, noDataWithMalformed.items.size)
        assertEquals(QuotaItemStatus.NO_DATA, noDataWithMalformed.items.single().status)
    }

    @Test
    fun `formatPercent 整数无小数 浮点两位`() {
        assertEquals("93%", QuotaItem.formatPercent(93.0))
        assertEquals("0%", QuotaItem.formatPercent(0.0))
        assertEquals("2.88%", QuotaItem.formatPercent(2.875))
        assertEquals("2.9%", QuotaItem.formatPercent(2.9))
        assertNull(QuotaItem.formatPercent(null))
    }
}
