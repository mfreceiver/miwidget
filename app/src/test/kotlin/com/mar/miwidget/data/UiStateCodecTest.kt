package com.mar.miwidget.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 序列化兼容：旧持久化 JSON（failedLines 为字符串数组 / 已移除字段）解码安全回落。 */
class UiStateCodecTest {

    @Test
    fun `旧 failedLines 字符串数组格式 解析失败回落初始 UiState`() {
        // v1 持久化形态：failedLines: ["1路"]
        val legacy = """
            {"screen":"BUS","bus":{"period":"GYM_BACK","periodStart":1000,"queriedAt":2000,
            "station":"3站","rows":[{"line":"183路","travelTimeSec":300}],
            "noCarLines":["B8"],"failedLines":["1路"]}}
        """.trimIndent()
        val s = UiStateCodec.decode(legacy)
        // bus 无法解码被丢弃，其余（screen）保住
        assertEquals(UiState(screen = Screen.BUS), s)
    }

    @Test
    fun `旧版 period 枚举名字符串 丢弃公交字段但保住额度快照`() {
        val quota = QuotaSnapshot(queriedAt = 123, items = listOf(QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = 42.0)))
        val good = UiStateCodec.encode(UiState(screen = Screen.QUOTA, quota = quota))
        val legacy = good.replaceFirst(
            "{",
            """{"bus":{"period":"COMMUTE_AM","periodStart":1,"queriedAt":2},"busFocus":{"period":"GYM_GO","start":1,"chosenAt":2},""",
        )
        val s = UiStateCodec.decode(legacy)
        assertEquals(quota, s.quota)
        assertEquals(Screen.QUOTA, s.screen)
        assertEquals(null, s.bus)
        assertEquals(null, s.busFocus)
    }

    @Test
    fun `未知字段忽略 新格式往返一致`() {
        val s = UiState(
            screen = Screen.BUS,
            bus = BusSnapshot(
                period = TestPeriods.GYM_BACK, periodStart = 1, queriedAt = 2, station = "3站",
                failedLines = listOf(FailedLine("1路", ErrorKind.API_CODE)),
            ),
        )
        val round = UiStateCodec.decode(UiStateCodec.encode(s))
        assertEquals(s, round)
        // 旧版本写入的未知键被忽略
        val withUnknown = UiStateCodec.encode(s).replace("\"screen\"", "\"futureField\":1,\"screen\"")
        assertEquals(s, UiStateCodec.decode(withUnknown))
    }

    @Test
    fun `旧版 quota 行含已删除的 provider 枚举 只丢额度保住其余字段`() {
        // bus 用当前合法形态；quota 行内嵌已不存在的 provider 名（旧枚举值），整包解码失败
        val bus = BusSnapshot(period = TestPeriods.GYM_BACK, periodStart = 5, queriedAt = 6, station = "3站")
        val good = UiStateCodec.encode(UiState(screen = Screen.BUS, bus = bus))
        val legacy = good.replaceFirst(
            "{",
            """{"quota":{"queriedAt":9,"rows":[{"provider":"CLAUDE_1W","usedPct":50.0}]},""",
        )
        val s = UiStateCodec.decode(legacy)
        // 不兼容的额度快照被丢弃，公交状态等其余字段完整保留（不再整包回落空状态）
        assertEquals(bus, s.bus)
        assertEquals(Screen.BUS, s.screen)
        assertEquals(null, s.quota)
    }

    @Test
    fun `0_7_x 真实六行快照与 quotaEntry 只丢额度字段 busEntries 等全部保留`() {
        // 0.7.x 持久化形态：quota / quotaEntry 内嵌 provider 枚举行（含 lastProvidedAt），与按项 id 的新结构不符。
        // 设计 §2：一次性架构替换，不迁移——旧额度快照、旧排序/开关全部丢弃，公交/行程/偏好全保留。
        val trip = TestPeriods.trips.first()
        val period = trip.toPeriod()
        val zone = java.time.ZoneId.of("UTC")
        val slot = UiSchedule.slotOn(java.time.LocalDate.of(2026, 11, 2), period, zone)
        val now = slot.start + 1_000
        val key = ResourceKey.Bus(trip.id, slot.start, trip.revision)
        val bus = BusSnapshot(period, slot.start, now, "车站", listOf(BusRow("B8", 65)))
        val base = UiState(
            screen = Screen.BUS,
            bus = bus,
            busEntries = listOf(BusEntry(key, Entry(bus), SlotWork.Completed, bus)),
            tripRevisions = mapOf(trip.id to trip.revision),
            endpointRevision = 2,
            lastAutoSwitch = slot.start,
        )
        val legacyQuota =
            "\"quota\":{\"queriedAt\":1793599140000,\"rows\":[{\"provider\":\"GLM_5H\",\"window\":\"5h\",\"usedPct\":42.0,\"elapsedPct\":50,\"resetAt\":1700000000000}," +
                "{\"provider\":\"CODEX_1W\",\"window\":\"1w\",\"usedPct\":7.0,\"elapsedPct\":10}," +
                "{\"provider\":\"GEMINI_5H\",\"window\":\"5h\",\"error\":\"ABSENT\",\"lastProvidedAt\":1793599000000}],\"observedAt\":1793599140000}," +
                "\"quotaEntry\":{\"snapshot\":{\"queriedAt\":1793599140000,\"rows\":[{\"provider\":\"GLM_5H\",\"window\":\"5h\",\"usedPct\":42.0}]}," +
                "\"nextAttemptAt\":1793617140000,\"consecutiveFailures\":1},"
        val legacy = UiStateCodec.encode(base).replaceFirst("{", "{$legacyQuota")
        val s = UiStateCodec.decode(legacy)
        assertEquals(null, s.quota)
        assertEquals(null, s.quotaEntry)
        assertEquals(base.copy(quota = null, quotaEntry = null), s)
    }

    @Test
    fun `新额度结构往返一致 含多池多窗口与 changedIds`() {
        val quota = QuotaSnapshot(
            queriedAt = 5,
            items = listOf(
                QuotaItemRow(
                    QuotaItemKey("glm", window = "5h"),
                    nodeDisplayName = "GLM Coding",
                    usedPct = 42.0,
                    windowStartedAt = 1,
                    resetAt = 2,
                    stale = true,
                    observedAt = 3,
                ),
                QuotaItemRow(QuotaItemKey("ag-mfe", "gemini", "1w"), poolDisplayName = "Gemini", usedPct = null, error = QuotaItemError.TIMEOUT),
                QuotaItemRow(QuotaItemKey("ag-mfr", "3p", "1mo"), usedPct = 3.0),
            ),
            observedAt = 4,
            changedIds = listOf("glm/5h"),
            itemObservedKnown = true,
        )
        val state = UiState(screen = Screen.QUOTA, quota = quota, quotaEntry = Entry(quota, lastFailure = Failure(ErrorKind.NET, 10), nextAttemptAt = 50))
        val encoded = UiStateCodec.encode(state)
        assertEquals(state, UiStateCodec.decode(encoded))
        // id 不序列化，线上形态只有 node/pool/window；无池的项 pool 省略
        assertTrue(encoded.contains("\"key\":{\"node\":\"ag-mfe\",\"pool\":\"gemini\",\"window\":\"1w\"}"))
        assertTrue(encoded.contains("\"key\":{\"node\":\"glm\",\"window\":\"5h\"}"))
        assertTrue(encoded.contains("\"observedAt\":3"))
        assertTrue(encoded.contains("\"itemObservedKnown\":true"))
        assertTrue(!encoded.contains("\"id\""))
    }

    @Test
    fun `旧版不含项级 observedAt 的额度快照 JSON 正常解码兼容`() {
        val legacy = """
            {
              "screen": "QUOTA",
              "quotaEntry": {
                "snapshot": {
                  "queriedAt": 1793599200000,
                  "observedAt": 1793599140000,
                  "items": [
                    {"key": {"node": "glm", "window": "5h"}, "usedPct": 42.0, "resetAt": 1793610000000}
                  ]
                }
              }
            }
        """.trimIndent()
        val decoded = UiStateCodec.decode(legacy)
        val snap = decoded.quotaEntry!!.snapshot!!
        assertEquals(1_793_599_140_000L, snap.observedAt)
        assertFalse(snap.itemObservedKnown)
        assertEquals(1, snap.items.size)
        assertNull(snap.items.single().observedAt)
        assertEquals(42.0, snap.items.single().usedPct!!, 0.0)
    }

    @Test
    fun `仅 lastError 坏只丢 lastError 其余字段保留`() {
        // lastError.kind 是已删除的旧枚举值 → 该字段解码失败被独立丢弃；
        // quota / bus / busFocus 仍兼容，必须保留（不再随分组整组丢）
        val quota = QuotaSnapshot(queriedAt = 7)
        val bus = BusSnapshot(period = TestPeriods.GYM_BACK, periodStart = 5, queriedAt = 6, station = "3站")
        val good = UiStateCodec.encode(
            UiState(screen = Screen.QUOTA, quota = quota, bus = bus, busFocus = BusFocus(bus.period, 1, 2)),
        )
        val bad = good.replaceFirst("{", """{"lastError":{"target":"BUS","kind":"NO_SUCH_KIND","at":1},""")
        val s = UiStateCodec.decode(bad)
        assertEquals(quota, s.quota)
        assertEquals(bus, s.bus)
        assertEquals(Screen.QUOTA, s.screen)
        assertEquals(null, s.lastError)
    }

    @Test
    fun `字段级补救后整包等于预期 UiState 含 busFocus`() {
        // 单字段（lastError）损坏 → 整包解码失败走 rescueLegacy → 除该字段外全部保留，
        // 直接比较完整预期 UiState（含 busFocus），不再逐字段断言
        val bus = BusSnapshot(period = TestPeriods.GYM_BACK, periodStart = 5, queriedAt = 6, station = "3站")
        val quota = QuotaSnapshot(queriedAt = 7)
        val focus = BusFocus(bus.period, 10, 20)
        val good = UiStateCodec.encode(
            UiState(screen = Screen.OFF_HOURS, quota = quota, bus = bus, busFocus = focus),
        )
        val bad = good.replaceFirst("{", """{"lastError":{"target":"BUS","kind":"NO_SUCH_KIND","at":1},""")
        val expected = UiState(screen = Screen.OFF_HOURS, quota = quota, bus = bus, busFocus = focus)
        assertEquals(expected, UiStateCodec.decode(bad))
    }

    @Test
    fun `空串与脏数据回落初始状态`() {
        assertEquals(UiState(), UiStateCodec.decode(null))
        assertEquals(UiState(), UiStateCodec.decode(""))
        assertEquals(UiState(), UiStateCodec.decode("not json"))
        assertTrue(UiStateCodec.decode("not json").screen == Screen.EMPTY)
    }

    @Test
    fun resourceSlotsSurviveLegacyFieldRescue() {
        val key = ResourceKey.Bus("home", 10, 2)
        val snapshot = BusSnapshot(TestPeriods.GYM_BACK, 10, 12, "车站", progress = LineProgress(2, listOf(1)))
        val state = UiState(
            endpointRevision = 3,
            tripRevisions = mapOf("home" to 2L),
            busEntries = listOf(BusEntry(key, Entry(attempt = Attempt("b", 11)), SlotWork.Claimed, snapshot)),
            quotaEntry = Entry(QuotaSnapshot(8), lastFailure = Failure(ErrorKind.NET, 10), nextAttemptAt = 50, consecutiveFailures = 1),
        )
        val encoded = UiStateCodec.encode(state)
        assertEquals(state, UiStateCodec.decode(encoded))
        assertEquals(state, UiStateCodec.decode(encoded.replaceFirst("{", """{"screen":"obsolete",""")))
    }

    @Test
    fun `新增字段不带默认值上线 旧 quota 无 items 按设计整体丢弃`() {
        // 新快照必含 items（无默认值）：这是识别 0.7.x 六行快照的依据
        val now = UiState(screen = Screen.QUOTA, quota = QuotaSnapshot(123))
        val encoded = UiStateCodec.encode(now)
        assertEquals("""{"screen":"QUOTA","quota":{"queriedAt":123,"items":[]}}""", encoded)
        assertEquals(now, UiStateCodec.decode(encoded))
        // 旧形态：quota 没有 items → 整包解码失败 → 只丢 quota / quotaEntry，其余字段保留
        val old = """{"screen":"QUOTA","quota":{"queriedAt":123}}"""
        assertEquals(UiState(screen = Screen.QUOTA), UiStateCodec.decode(old))
        val damaged = old.replaceFirst("{", """{"busEntries":false,"endpointRevision":4,""")
        assertEquals(UiState(screen = Screen.QUOTA, endpointRevision = 4), UiStateCodec.decode(damaged))
    }

    @Test
    fun `旧状态首次迁移保持降级镜像`() {
        val trip = TestPeriods.trips.first()
        val period = trip.toPeriod()
        val zone = java.time.ZoneId.of("UTC")
        val slot = UiSchedule.slotOn(java.time.LocalDate.of(2026, 11, 2), period, zone)
        val now = slot.start + 1_000
        val bus = BusSnapshot(period, slot.start, now, "车站")
        val quota = QuotaSnapshot(now, listOf(QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = 42.0)))
        val old = UiState(screen = Screen.BUS, bus = bus, quota = quota, lastAutoSwitch = slot.start)
        val migrated = UiStateCodec.decode(UiStateCodec.encode(old))
            .reconcileBus(listOf(trip), now, zone)
            .reconcileQuota(0, true, now)
            .mirror(listOf(period), now, zone)
        assertEquals(bus, migrated.busEntries.single().entry.snapshot)
        assertNull(migrated.busEntries.single().autoWork)
        // 自动调度停用：旧镜像 bus 只跟随手动选定，没有选定时为空，且首次迁移也不再产生 autoWork
        assertNull(migrated.bus)
        assertNull(migrated.lastAutoSwitch)
        assertEquals(
            bus,
            migrated.copy(busFocus = BusFocus(period, slot.start, now)).mirror(listOf(period), now, zone).bus,
        )
        assertEquals(now, migrated.quotaEntry!!.snapshot!!.queriedAt)
        assertEquals(42.0, migrated.quota!!.items.single().usedPct)
    }

    @Test
    fun `已迁移空额度不从旧镜像导入`() {
        val state = UiState(quota = QuotaSnapshot(99), quotaEntry = Entry())
        val decoded = UiStateCodec.decode(UiStateCodec.encode(state))
        val result = decoded.reconcileQuota(0, true, 100).mirror(null, 100, java.time.ZoneId.of("UTC"))
        assertEquals(Entry<QuotaSnapshot>(), result.quotaEntry)
        assertEquals(null, result.quota)
    }

    @Test
    fun `mirror 完整镜像八个兼容字段且在途和失败优先级一致`() {
        val period = TestPeriods.trips.first().toPeriod()
        val zone = java.time.ZoneId.of("UTC")
        val busSnap = BusSnapshot(period, periodStart = 100L, queriedAt = 200L, station = "站")
        val quotaSnap = QuotaSnapshot(queriedAt = 300L, items = listOf(QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = 15.0)))
        val busKey = ResourceKey.Bus(period.id, 100L, revision = 2L)
        val busFailure = Failure(ErrorKind.TIMEOUT, at = 500L)
        val quotaFailure = Failure(ErrorKind.API_CODE, at = 600L)

        val state = UiState(
            screen = Screen.BUS,
            offHoursUntil = 999L,
            busFocus = BusFocus(period, 100L, 150L),
            tripRevisions = mapOf(period.id to 2L),
            busEntries = listOf(
                BusEntry(
                    key = busKey,
                    entry = Entry(snapshot = busSnap, attempt = Attempt("r1", startedAt = 450L), lastFailure = busFailure),
                    autoWork = SlotWork.Completed,
                ),
            ),
            quotaEntry = Entry(snapshot = quotaSnap, attempt = Attempt("r2", startedAt = 480L), lastFailure = quotaFailure),
            busMigrated = true,
        )

        val mirrored = state.mirror(listOf(period), now = 700L, zone = zone)
        assertEquals(Screen.QUOTA, mirrored.screen)
        assertEquals(Target.QUOTA, mirrored.loading)
        assertEquals(480L, mirrored.loadingSince)
        assertEquals(busSnap, mirrored.bus)
        assertEquals(quotaSnap, mirrored.quota)
        assertEquals(UiError(Target.QUOTA, ErrorKind.API_CODE, 600L), mirrored.lastError)
        assertEquals(null, mirrored.offHoursUntil)
        assertEquals(100L, mirrored.lastAutoSwitch)

        // 当 periods 为 null（配置读取失败）时保留原有 screen / 非空历史 bus / offHoursUntil / lastAutoSwitch
        val preserved = state.copy(bus = busSnap, lastAutoSwitch = 77L).mirror(null, now = 700L, zone = zone)
        assertEquals(Screen.BUS, preserved.screen)
        assertEquals(busSnap, preserved.bus)
        assertEquals(999L, preserved.offHoursUntil)
        assertEquals(77L, preserved.lastAutoSwitch)
    }

}
