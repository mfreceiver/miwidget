package com.mar.miwidget.data

import com.mar.miwidget.client.chelaile.BusEta
import com.mar.miwidget.client.chelaile.ChelaileException
import com.mar.miwidget.client.chelaile.LineRealtime
import com.mar.miwidget.client.quota.AuthExpiredException
import com.mar.miwidget.client.quota.QuotaException
import com.mar.miwidget.client.quota.QuotaItem as CoreQuotaItem
import com.mar.miwidget.client.quota.QuotaItemKey as CoreQuotaItemKey
import com.mar.miwidget.client.quota.QuotaItemStatus
import com.mar.miwidget.client.quota.QuotaSnapshot as CoreQuotaSnapshot
import com.mar.miwidget.client.quota.QuotaTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Mappers 映射与 quotaError 错误归类。 */
class MappersTest {

    @Test
    fun `core 单项映射 OK 与 NoData`() {
        val ok = CoreQuotaItem(
            key = CoreQuotaItemKey("ag-mfe", "gemini", "5h"),
            nodeDisplayName = "AntiGravity",
            poolDisplayName = "Gemini",
            usedPercent = 93.5,
            windowStartedAt = 1_700_000_000_000L,
            resetsAt = 1_700_018_000_000L,
            status = QuotaItemStatus.OK,
            stale = true,
            observedAt = 1_700_017_000_000L,
        )
        val ui = ok.toUi()
        assertEquals(QuotaItemKey("ag-mfe", "gemini", "5h"), ui.key)
        assertEquals("ag-mfe/gemini/5h", ui.key.id)
        assertEquals("AntiGravity", ui.nodeDisplayName)
        assertEquals("Gemini", ui.poolDisplayName)
        assertEquals(93.5, ui.usedPct!!, 0.0)
        assertEquals(1_700_000_000_000L, ui.windowStartedAt)
        assertEquals(1_700_018_000_000L, ui.resetAt)
        assertEquals(true, ui.stale)
        assertEquals(1_700_017_000_000L, ui.observedAt)
        assertNull(ui.error)

        // 无读数（上游本次没给 used_percent）：usedPct 为 null，没有占位错误
        val noData = CoreQuotaItem(CoreQuotaItemKey("codex-1", null, "1w"), null, null, null, null, null, QuotaItemStatus.NO_DATA).toUi()
        assertNull(noData.usedPct)
        assertNull(noData.error)
        assertNull(noData.nodeDisplayName)
        assertNull(noData.observedAt)
        assertEquals("codex-1/1w", noData.key.id)
    }

    @Test
    fun `core 快照逐项映射 保持发现顺序`() {
        val core = CoreQuotaSnapshot(
            items = listOf(
                CoreQuotaItem(CoreQuotaItemKey("glm", null, "5h"), null, null, 1.0, null, null, QuotaItemStatus.OK),
                CoreQuotaItem(CoreQuotaItemKey("codex-1", null, "1w"), null, null, null, null, null, QuotaItemStatus.NO_DATA),
                CoreQuotaItem(CoreQuotaItemKey("ag-mfe", "gemini", "5h"), null, null, 2.0, null, null, QuotaItemStatus.OK),
                CoreQuotaItem(CoreQuotaItemKey("ag-mfe", "gemini", "1w"), null, null, 3.0, null, null, QuotaItemStatus.OK),
                CoreQuotaItem(CoreQuotaItemKey("ag-mfe", "3p", "5h"), null, null, 4.0, null, null, QuotaItemStatus.OK),
                CoreQuotaItem(CoreQuotaItemKey("ag-mfr", "3p", "1w"), null, null, 5.0, null, null, QuotaItemStatus.OK),
            ),
            observedEpochSeconds = 1_793_599_140L,
        )
        val ui = core.toUi(123L)
        assertEquals(123L, ui.queriedAt)
        assertEquals(1_793_599_140_000L, ui.observedAt)
        assertTrue(ui.itemObservedKnown)
        assertEquals(
            listOf("glm/5h", "codex-1/1w", "ag-mfe/gemini/5h", "ag-mfe/gemini/1w", "ag-mfe/3p/5h", "ag-mfr/3p/1w"),
            ui.items.map { it.key.id },
        )
        assertEquals(listOf(1.0, null, 2.0, 3.0, 4.0, 5.0), ui.items.map { it.usedPct })
        assertEquals(emptyList<String>(), ui.changedIds)
    }

    @Test
    fun `BusEta 到表格行 arrivalTime 缺失为 null`() {
        val row = BusEta(240, 1_700_000_240_000L, "预计", busId = "a1", stopsAway = 2).toRow("B8")
        assertEquals("B8", row.line)
        assertEquals(240, row.travelTimeSec)
        assertEquals(1_700_000_240_000L, row.arrivalTime)
        assertEquals("预计", row.displayTime)
        assertEquals("a1", row.busId)
        assertEquals(2, row.stopsAway)

        val missing = BusEta(240, -1L, null).toRow("1路")
        assertNull(missing.arrivalTime)
        assertNull(missing.displayTime)
        assertNull(missing.busId)
        assertNull(missing.stopsAway)
    }

    @Test
    fun `quotaError 分类 auth timeout io 与 api`() {
        val now = 1_700_000_000_000L
        assertEquals(ErrorKind.AUTH, quotaError(AuthExpiredException(), now).kind)
        assertEquals(ErrorKind.TIMEOUT, quotaError(QuotaTimeoutException(), now).kind)
        assertEquals(ErrorKind.API_CODE, quotaError(QuotaException("x"), now).kind)
        assertEquals(ErrorKind.API_CODE, quotaError(com.mar.miwidget.client.quota.QuotaHttpException(404), now).kind)
        assertEquals(ErrorKind.API_CODE, quotaError(com.mar.miwidget.client.quota.QuotaSchemaException(null), now).kind)
        // 域名解析 / TLS 等底层 IO 错误被 QuotaClient 包进 QuotaException → 归网络类
        assertEquals(ErrorKind.NET, quotaError(QuotaException("request failed", java.net.UnknownHostException("h")), now).kind)
        // 地址/凭证本身不合法 → 配置有误（不再误报「接口异常」）
        assertEquals(ErrorKind.CONFIG, quotaError(com.mar.miwidget.client.quota.QuotaConfigException("x"), now).kind)
        // 网络 IO 类异常 → NET 而非 API_CODE
        assertEquals(ErrorKind.NET, quotaError(java.net.SocketTimeoutException("t"), now).kind)
        assertEquals(ErrorKind.NET, quotaError(IOException("conn reset"), now).kind)
        assertEquals(ErrorKind.NET, quotaError(RuntimeException("other"), now).kind)
        assertEquals(Target.QUOTA, quotaError(IOException(), now).target)
        assertEquals(now, quotaError(IOException(), now).at)
    }

    @Test
    fun `busError 分类 chelaile 与 io`() {
        val now = 1_700_000_000_000L
        assertEquals(ErrorKind.API_CODE, busError(ChelaileException("code=1"), now).kind)
        assertEquals(ErrorKind.NET, busError(IOException("reset"), now).kind)
        assertEquals(ErrorKind.NET, busError(RuntimeException("other"), now).kind)
        assertEquals(Target.BUS, busError(IOException(), now).target)
        assertEquals(now, busError(IOException(), now).at)
    }

    @Test
    fun `busSnapshot 三分类与升序排列`() {
        val cfg = TestPeriods.cfg(TestPeriods.GYM_BACK) // 3 线，站名「3站」，stationShort 各异
        val now = 1_700_000_000_000L
        val start = now - 60_000

        fun rt(lineId: String, vararg travels: Int, arrival: Long = -1, display: String? = null) = LineRealtime(
            lineId = lineId, lineName = "", direction = 1, endStationName = "", targetOrder = 1,
            realData = true,
            etas = travels.map { BusEta(it, arrival, display) },
        )

        val results = listOf(
            // 183路 5 分钟后到 → 行
            cfg.lines[1] to Result.success(rt("020-00002-1", 300, arrival = 1_700_000_300_000L, display = "5分钟后")),
            // B8 没有任何有效 ETA → noCar
            cfg.lines[0] to Result.success(rt("020-00001-1")),
            // 1路 失败 → failed
            cfg.lines[2] to Result.failure(ChelaileException("http 502")),
        )
        val snap = busSnapshot(cfg, results, start, now)

        assertEquals(TestPeriods.GYM_BACK, snap.period)
        assertEquals(start, snap.periodStart)
        assertEquals(now, snap.queriedAt)
        assertEquals("3站", snap.station)
        assertEquals(listOf("183路"), snap.rows.map { it.line })
        assertEquals("测试站C②", snap.rows[0].stationShort) // stationShort 从参数表补入
        assertEquals(1_700_000_300_000L, snap.rows[0].arrivalTime)
        assertEquals(listOf("B8"), snap.noCarLines)
        assertEquals(listOf(FailedLine("1路", ErrorKind.API_CODE)), snap.failedLines)

        // 不再按时窗过滤：50 分钟后的车也算有效车次，按 travelTime 升序排列；travelTime < 0 仍忽略
        val far = results.mapIndexed { index, pair ->
            if (index == 1) pair.first to Result.success(rt("020-00001-1", 3000, -1)) else pair
        }
        val farSnap = busSnapshot(cfg, far, start, now)
        assertEquals(listOf("183路", "B8"), farSnap.rows.map { it.line })
        assertEquals(listOf(300, 3000), farSnap.rows.map { it.travelTimeSec })
        assertTrue(farSnap.noCarLines.isEmpty())
    }

    @Test
    fun `busSnapshot 多行按 travelTimeSec 升序`() {
        val cfg = TestPeriods.cfg(TestPeriods.COMMUTE_AM)
        val now = 1_700_000_000_000L

        fun rt(vararg travels: Pair<Int, Long>) = LineRealtime(
            lineId = "", lineName = "", direction = 1, endStationName = "", targetOrder = 1,
            realData = true, etas = travels.map { BusEta(it.first, it.second, null) },
        )

        val results = listOf(
            cfg.lines[0] to Result.success(rt(600 to now + 600_000)),
            cfg.lines[1] to Result.success(rt(180 to now + 180_000)),
        )
        val snap = busSnapshot(cfg, results, start = now, now = now)
        assertEquals(listOf("183路", "B8"), snap.rows.map { it.line })
        // arrivalTime 缺失（-1）→ null
        assertNull(busSnapshot(
            cfg,
            listOf(cfg.lines[0] to Result.success(rt(60 to -1L))),
            now, now,
        ).rows[0].arrivalTime)
    }

    @Test
    fun `行程配置映射保留测试线路查询参数`() {
        assertEquals("040", BusConfig.CITY_ID)
        for (p in TestPeriods.all) TestPeriods.cfg(p) // 4 时段齐全
        // 抽查 TestPeriods 中的关键参数。
        val am = TestPeriods.cfg(TestPeriods.COMMUTE_AM)
        assertEquals(listOf("B8", "183路"), am.lines.map { it.line })
        assertEquals("020-90001", am.lines[0].stationId)
        assertEquals(5, am.lines[0].targetOrder)
        val back = TestPeriods.cfg(TestPeriods.GYM_BACK)
        assertEquals("测试站D②", back.lines[2].stationShort)
        assertEquals("020-90005", back.lines[2].stationId)
        // requestOf 组装
        val req = BusConfig.requestOf(am.lines[0])
        assertEquals("040", req.cityId)
        assertEquals("020-00001-1", req.lineId)
        assertEquals(23.001001, req.lat, 1e-9)
        assertEquals(113.001001, req.lng, 1e-9)
    }
    @Test
    fun `busSnapshot 多 entry 同线多辆全部保留并升序`() {
        val cfg = TestPeriods.cfg(TestPeriods.GYM_BACK) // 窗口 40min
        val now = 1_700_000_000_000L
        val rt = LineRealtime(
            lineId = "020-00002-1", lineName = "", direction = 1, endStationName = "",
            targetOrder = 1, realData = true,
            etas = listOf(
                BusEta(900, now + 900_000L, null),
                BusEta(300, now + 300_000L, null),
            ),
        )
        val snap = busSnapshot(cfg, listOf(cfg.lines[1] to Result.success(rt)), now, now)
        assertEquals(listOf(300, 900), snap.rows.map { it.travelTimeSec })
        assertEquals(listOf("183路", "183路"), snap.rows.map { it.line })
    }

    @Test
    fun `panelRows 每线收敛最早一辆升序`() {
        val snap = BusSnapshot(
            period = TestPeriods.GYM_BACK, periodStart = 0, queriedAt = 0, station = "s",
            rows = listOf(
                BusRow("B8", 900), BusRow("183路", 300),
                BusRow("B8", 120), BusRow("1路", 600),
            ),
        )
        assertEquals(listOf("B8" to 120, "183路" to 300, "1路" to 600),
            snap.panelRows().map { it.line to it.travelTimeSec })
    }

    @Test
    fun `failedLines 结构化含错误类别`() {
        val cfg = TestPeriods.cfg(TestPeriods.COMMUTE_AM)
        val now = 1_700_000_000_000L
        val snap = busSnapshot(
            cfg,
            listOf(cfg.lines[0] to Result.failure(java.io.IOException("reset"))),
            now, now,
        )
        assertEquals(listOf(FailedLine("B8", ErrorKind.NET)), snap.failedLines)
    }


    @Test
    fun `公交 socket 超时映射 TIMEOUT`() {
        assertEquals(ErrorKind.TIMEOUT, busErrorKind(java.net.SocketTimeoutException()))
    }

    @Test
    fun `同名不同站按配置索引累计`() {
        val seed = TestPeriods.cfg(TestPeriods.COMMUTE_AM)
        val cfg = seed.copy(lines = seed.lines.take(2).mapIndexed { index, line -> line.copy(line = "同名", stationId = "station-$index") })
        val batch = BusBatch(cfg, 1_000L)
        val rt = LineRealtime("", "", 1, "", 1, true, listOf(BusEta(60, -1, null)))
        batch.record(1, Result.success(rt), 3_000L)
        assertEquals(listOf(0), batch.snapshot(3_000L).progress!!.pendingIndices)
        batch.record(0, Result.success(rt), 4_000L)
        val both = batch.snapshot(4_000L)
        assertEquals(listOf(1, 0), both.panelRows().map { it.lineIndex })
        assertEquals(listOf(63_000L, 64_000L), both.rows.map { it.arrivalTime })
        assertEquals(emptyList<String>(), both.noCarLines)
    }

    @Test
    fun `changedIds 按项 id 比较 读数变化才算 缺席项不保留`() {
        val glm = QuotaItemKey("glm", null, "5h")
        val codex = QuotaItemKey("codex-1", null, "1w")
        val saved = QuotaSnapshot(
            10,
            listOf(
                QuotaItemRow(glm, usedPct = 43.0, resetAt = 100),
                QuotaItemRow(codex, usedPct = 7.0),
            ),
        )
        // 本次：glm 读数未变、codex 变了、多了一个新项、少了一个不存在于上一次的项（这里就是没有第三项）
        val current = QuotaSnapshot(
            20,
            listOf(
                QuotaItemRow(glm, usedPct = 43.0, resetAt = 200),
                QuotaItemRow(codex, usedPct = 9.0),
                QuotaItemRow(QuotaItemKey("ag-mfe", "gemini", "5h"), usedPct = null),
            ),
        )
        val next = current.withChangedIds(saved)
        assertEquals(listOf("codex-1/1w"), next.changedIds)
        // 缺席项不会被保留进来：本次响应就是全部
        assertEquals(3, next.items.size)
        assertEquals(20L, next.queriedAt)
        // 首次提供算变化（与旧语义一致）；读数为 null 的项不参与比较
        val first = QuotaSnapshot(30, listOf(QuotaItemRow(glm, usedPct = 43.0))).withChangedIds(null)
        assertEquals(listOf("glm/5h"), first.changedIds)
        val noReading = QuotaSnapshot(40, listOf(QuotaItemRow(glm, usedPct = null))).withChangedIds(saved)
        assertEquals(emptyList<String>(), noReading.changedIds)
        // 同一 id 在上次出现多次（理论上不会）取最后一次
        val dupPrev = QuotaSnapshot(1, listOf(QuotaItemRow(glm, usedPct = 1.0), QuotaItemRow(glm, usedPct = 43.0)))
        assertEquals(emptyList<String>(), QuotaSnapshot(2, listOf(QuotaItemRow(glm, usedPct = 43.0))).withChangedIds(dupPrev).changedIds)
    }

}


/** 多站副标题合并：同站不同编号合写、组间「、」、去重保序。 */
class MergedStationLabelTest {
    @Test
    fun mergesSameBaseStations() {
        org.junit.Assert.assertEquals(
            "文明路①②、文德路②",
            mergedStationLabel(listOf("文明路①", "文明路②", "文德路②")),
        )
    }

    @org.junit.Test
    fun singleStationUnchanged() {
        org.junit.Assert.assertEquals("较场西路", mergedStationLabel(listOf("较场西路", "较场西路")))
    }

    @org.junit.Test
    fun plainDistinctStationsJoined() {
        org.junit.Assert.assertEquals("甲站、乙站", mergedStationLabel(listOf("甲站", "乙站")))
    }
}
