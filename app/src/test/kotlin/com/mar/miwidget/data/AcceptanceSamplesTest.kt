package com.mar.miwidget.data

import com.mar.miwidget.client.quota.QuotaParser
import com.mar.miwidget.config.QuotaDisplaySettings
import com.mar.miwidget.config.TripConfig
import com.mar.miwidget.config.TripConfigCodec
import com.mar.miwidget.config.TripLine
import com.mar.miwidget.config.TripTransfer
import com.mar.miwidget.config.timed
import com.mar.miwidget.ui.half.halfQuotaText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.util.Base64

/**
 * 脱敏验收样本测试：固化广州公交行程导出信封、旧版本 JSON 升级、gpt-relay schema=2 到 2×1 生产投影、以及历史 UiState 解析契约。
 */
class AcceptanceSamplesTest {

    @Test
    fun `脱敏广州多线导出信封解码与 BusConfig 城码 040 及站名合并`() {
        // 按生产 TripTransfer 信封 {"v":1,"trip":...} 结构构造脱敏导出样本
        val envelopeJson = """
            {
              "v": 1,
              "trip": {
                "id": "trip-gz-sample-1",
                "name": "上班通勤",
                "hour": 8,
                "minute": 15,
                "lines": [
                  {
                    "name": "B8",
                    "lineId": "040-00101-1",
                    "targetOrder": 7,
                    "direction": "1",
                    "fromStation": "文明路①",
                    "stationId": "040-st-101",
                    "lat": 23.1246,
                    "lng": 113.2712
                  },
                  {
                    "name": "183路",
                    "lineId": "040-00183-0",
                    "targetOrder": 4,
                    "direction": "0",
                    "fromStation": "文明路②",
                    "stationId": "040-st-102",
                    "lat": 23.1248,
                    "lng": 113.2715,
                    "stationShort": "文明②"
                  },
                  {
                    "name": "183路",
                    "lineId": "040-00183-1",
                    "targetOrder": 9,
                    "direction": "1",
                    "fromStation": "文德路②",
                    "stationId": "040-st-103",
                    "lat": 23.1251,
                    "lng": 113.2699
                  }
                ],
                "revision": 4
              }
            }
        """.trimIndent()
        val exported = Base64.getEncoder().encodeToString(envelopeJson.toByteArray(Charsets.UTF_8))

        val decoded = TripTransfer.decode(exported)
        assertEquals(TripTransfer.encode(decoded).let(TripTransfer::decode), decoded)
        assertEquals("trip-gz-sample-1", decoded.id)
        assertEquals(4L, decoded.revision)

        val imported = TripTransfer.prepareImport(decoded, existing = listOf(decoded), nowMs = 1730000000000L)
        assertEquals("上班通勤 (2)", imported.name)
        assertTrue(imported.id != decoded.id)

        val busCfg = BusConfig.cfgOf(decoded)
        requireNotNull(busCfg)
        assertEquals("文明路①、文明②、文德路②", busCfg.station)
        assertEquals(3, busCfg.lines.size)
        // 同名 183路 保留 stationShort / 回落 fromStation，仅出现一次的 B8 为 null
        assertNull(busCfg.lines[0].stationShort)
        assertEquals("文明②", busCfg.lines[1].stationShort)
        assertEquals("文德路②", busCfg.lines[2].stationShort)

        val req = BusConfig.requestOf(busCfg.lines[0])
        assertEquals("040", req.cityId)
        assertEquals("040-00101-1", req.lineId)
        assertEquals(7, req.targetOrder)
        assertEquals("040-st-101", req.stationId)
        assertEquals(23.1246, req.lat, 1e-6)
        assertEquals(113.2712, req.lng, 1e-6)
    }

    @Test
    fun `旧版本行程 JSON 含 windowMin autoFetch autoSwitch 时静默升级并完整保留关键字段`() {
        val legacyJson = """
            [
              {
                "id": "trip-legacy-1",
                "name": "早高峰",
                "hour": 8,
                "minute": 0,
                "windowMin": 30,
                "autoFetch": true,
                "autoSwitch": true,
                "lines": [
                  {
                    "name": "B8",
                    "lineId": "040-00101-1",
                    "targetOrder": 5,
                    "direction": "1",
                    "fromStation": "天河公交场",
                    "stationId": "040-st-101",
                    "lat": 23.13,
                    "lng": 113.26
                  }
                ]
              }
            ]
        """.trimIndent()

        val trips = TripConfigCodec.decodeList(legacyJson)
        assertEquals(1, trips.size)
        val trip: TripConfig = trips.single()
        assertEquals("trip-legacy-1", trip.id)
        assertEquals("早高峰", trip.name)
        assertTrue(trip.timed)
        assertEquals(8, trip.hour)
        assertEquals(0, trip.minute)
        assertEquals(1, trip.lines.size)
        val line: TripLine = trip.lines.single()
        assertEquals("B8", line.name)
        assertEquals("040-00101-1", line.lineId)
        assertEquals(5, line.targetOrder)
        assertEquals("1", line.direction)
        assertEquals("天河公交场", line.fromStation)
        assertEquals("040-st-101", line.stationId)
        assertEquals(23.13, line.lat, 1e-6)
        assertEquals(113.26, line.lng, 1e-6)
    }

    @Test
    fun `脱敏 gpt-relay schema2 样本经 Projections 与生产 halfQuotaText 产出 2x1 前 2 行`() {
        val payload = Json.parseToJsonElement(
            """
            {
              "object": "relay_upstream_status",
              "schema_version": 2,
              "upstreams": {
                "glm": {
                  "display_name": "GLM",
                  "observed_at": "2026-12-06T04:00:00Z",
                  "windows": {
                    "5h": {
                      "used_percent": 48.0,
                      "window_started_at": "2026-12-06T00:00:00Z",
                      "resets_at": "2026-12-06T05:00:00Z"
                    }
                  }
                },
                "codex-1": {
                  "display_name": "Codex",
                  "observed_at": "2026-12-06T03:58:00Z",
                  "windows": {
                    "1w": {
                      "used_percent": 91.0,
                      "resets_at": "2026-12-10T00:00:00Z"
                    }
                  }
                },
                "ag-mfe": {
                  "display_name": "Antigravity",
                  "stale": true,
                  "pools": {
                    "gemini": {
                      "display_name": "Gemini",
                      "5h": { "used_percent": 12.5 },
                      "1w": { "used_percent": 33.0 }
                    },
                    "3p": {
                      "display_name": "3P",
                      "5h": { "used_percent": 0.0 }
                    }
                  }
                }
              }
            }
            """.trimIndent(),
        ).jsonObject

        val now = 1_765_000_000_000L
        val zone = ZoneId.of("Asia/Shanghai")
        val glmObserved = java.time.Instant.parse("2026-12-06T04:00:00Z").toEpochMilli()
        val codexObserved = java.time.Instant.parse("2026-12-06T03:58:00Z").toEpochMilli()
        val coreSnapshot = QuotaParser.parse(payload)
        val uiSnapshot = coreSnapshot.toUi(now = now)
        assertEquals(5, uiSnapshot.items.size)
        assertEquals(glmObserved, uiSnapshot.observedAt)
        assertEquals(glmObserved, uiSnapshot.items.first { it.key.id == "glm/5h" }.observedAt)
        assertEquals(codexObserved, uiSnapshot.items.first { it.key.id == "codex-1/1w" }.observedAt)
        assertNull(uiSnapshot.items.first { it.key.node == "ag-mfe" }.observedAt)
        assertTrue(uiSnapshot.items.first { it.key.node == "ag-mfe" }.stale)

        val display = QuotaDisplayResolver.resolve(
            config = QuotaDisplaySettings.DisplayConfig(
                order = listOf("codex-1/1w", "glm/5h"),
                disabled = setOf("glm/5h"),
                aliases = mapOf("codex-1/1w" to "主力 Codex"),
            ),
            snapshotItems = uiSnapshot.items,
        )
        assertFalse(display.items.first { it.id == "glm/5h" }.enabled)

        val input = ProjectionInput(
            state = UiState(
                endpointRevision = 1L,
                quota = uiSnapshot,
                quotaEntry = Entry(snapshot = uiSnapshot, nextAttemptAt = now + Freshness.QUOTA_FRESH_MS),
            ),
            periods = emptyList(),
            quotaDisplay = display,
            quotaConfigured = true,
        )
        val widgetProjection = Projections.widget(input, now, zone)
        // glm/5h 已停用，面板总览上游时间取可见项中的最新值（codex-1），不被停用节点干扰
        assertEquals(codexObserved, widgetProjection.quota.observedAt)
        val halfText = halfQuotaText(widgetProjection.quota, now, zone)

        assertEquals(2, halfText.lines.size)
        assertEquals("主力 Codex 1w", halfText.lines[0].name)
        assertEquals("91%", halfText.lines[0].value)
        assertEquals("Gemini 5h", halfText.lines[1].name)
        assertEquals("13%", halfText.lines[1].value)
    }

    @Test
    fun `含历史天气残留键的 UiState JSON 解码保持兼容不丢有效状态`() {
        val raw = """
            {
              "screen": "QUOTA",
              "weather": { "city": "Guangzhou", "temp": 25 },
              "lastWeatherAt": 1764000000000,
              "endpointRevision": 3,
              "quota": {
                "queriedAt": 1765000000000,
                "items": [
                  {
                    "key": { "node": "glm", "window": "5h" },
                    "usedPct": 42.0
                  }
                ]
              }
            }
        """.trimIndent()

        val state = UiStateCodec.decode(raw)
        assertEquals(Screen.QUOTA, state.screen)
        assertEquals(3L, state.endpointRevision)
        assertEquals(42.0, state.quota?.items?.single()?.usedPct ?: -1.0, 1e-6)
    }
}
