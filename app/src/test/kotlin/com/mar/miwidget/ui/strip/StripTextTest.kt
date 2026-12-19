package com.mar.miwidget.ui.strip

import com.mar.miwidget.data.BusRow
import com.mar.miwidget.data.TestPeriods
import com.mar.miwidget.data.BusSnapshot
import com.mar.miwidget.data.BusPanel
import com.mar.miwidget.data.ErrorKind
import com.mar.miwidget.data.Failure
import com.mar.miwidget.data.OpenIntent
import com.mar.miwidget.data.Target
import com.mar.miwidget.data.PanelStatus
import com.mar.miwidget.data.QuotaCell
import com.mar.miwidget.data.QuotaPanel
import com.mar.miwidget.data.QuotaItemKey
import com.mar.miwidget.data.QuotaItemRow
import com.mar.miwidget.data.QuotaItemSpec
import com.mar.miwidget.data.WidgetProjection
import com.mar.miwidget.ui.Tone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId

/** 4×1 条带纯文本函数（StripText）测试。 */
class StripTextTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun snap(rows: List<BusRow>, noCar: List<String> = emptyList()) = BusSnapshot(
        period = TestPeriods.GYM_BACK, periodStart = 0, queriedAt = 0,
        station = "3站", rows = rows, noCarLines = noCar,
    )

    @Test
    fun `busMain 全局排序拼接与截断折 K`() {
        val rows = listOf("B8" to 5, "183路" to 7, "B8" to 14, "1路" to 19)
        // 容量充足：全部拼接
        assertEquals("B8 5分 · 183路 7分 · B8 14分 · 1路 19分" to 0, StripText.busMain(rows, 4))
        // 容量 2：截断 +2
        assertEquals("B8 5分 · 183路 7分 +2" to 2, StripText.busMain(rows, 2))
        // 同线多辆交错排列（不是每线取一辆）
        assertEquals("B8 5分 · 183路 7分 · B8 14分 +1" to 1, StripText.busMain(rows, 3))
        // 空列表 → null
        assertNull(StripText.busMain(emptyList(), 3))
        // 0 分钟 → 进站
        assertEquals("B8 进站" to 0, StripText.busMain(listOf("B8" to 0), 3))
    }

    @Test
    fun `busSub 行程站点查询时刻`() {
        val s = snap(emptyList()).copy(queriedAt = 1_700_000_000_000L)
        assertEquals("健身回来 · 3站 · 06:13 查询", StripText.busSub(s, zone))
    }

    @Test
    fun `noCarText 无车提示与失败短句`() {
        // 没有时窗：不再按「N 分钟内无车」罗列线路，统一为暂无车次
        assertEquals("暂无车次", StripText.noCarText(snap(emptyList(), listOf("B8", "183路"))))
        assertEquals("暂无车次", StripText.noCarText(snap(emptyList())))
        assertNull(StripText.failedShort(snap(emptyList())))
    }

    @Test
    fun `rowMinutes arrivalTime 优先 缺失按流逝秒兜底折 0`() {
        val now = 1_700_000_000_000L
        // arrivalTime 已知：60s 后 → 1 分
        assertEquals(1, StripText.rowMinutes(BusRow("B8", 999, arrivalTime = now + 60_000L), now, now))
        // arrivalTime 缺失：travelTime 300s，流逝 100s → 200s → 3 分
        assertEquals(3, StripText.rowMinutes(BusRow("B8", 300), now + 100_000L, now))
        // 流逝超过 travelTime → 折 0（进站）
        assertEquals(0, StripText.rowMinutes(BusRow("B8", 100), now + 500_000L, now))
    }

    @Test
    fun `公交与额度入口各自带目标参数且互不影响`() {
        // 2×2 已移除：公交入口只剩「仅打开」语义（带可选的桌面 key），额度入口按需带 OpenIfStale
        val projection = WidgetProjection(bus = BusPanel(busy = true), quota = QuotaPanel(busy = true))
        val bus = StripText.busOpenOnly(projection.bus.busy, projection.bus.key)
        val quota = WidgetDetail(Target.QUOTA, OpenIntent.OpenIfStale, projection.quota.busy)
        assertEquals(true, bus.busy)
        assertEquals(true, quota.busy)
        assertEquals(false, WidgetDetail(Target.QUOTA, OpenIntent.OpenIfStale, projection.copy(quota = QuotaPanel()).quota.busy).busy)
        assertEquals(
            mapOf("target" to "BUS", "open_intent" to "OpenOnly", "no_autofetch" to true),
            bus.parameters().asMap().mapKeys { it.key.name },
        )
        assertEquals(
            mapOf("target" to "QUOTA", "open_intent" to "OpenIfStale"),
            quota.parameters().asMap().mapKeys { it.key.name },
        )
        // 桌面 key 随入口传递（trip / slot_start / revision）
        val key = com.mar.miwidget.data.ResourceKey.Bus("pm", 1_700_000_000_000L, 4)
        assertEquals(
            mapOf("target" to "BUS", "open_intent" to "OpenOnly", "no_autofetch" to true,
                "trip_id" to "pm", "slot_start" to 1_700_000_000_000L, "trip_revision" to 4L),
            StripText.busOpenOnly(false, key).parameters().asMap().mapKeys { it.key.name },
        )
    }

    @Test
    fun `忙时无障碍文案仍包含打开详情`() {
        val bus = StripText.busOpenOnly(false)
        val quota = WidgetDetail(Target.QUOTA)
        assertEquals("打开公交详情", bus.description)
        assertEquals("打开额度详情", quota.description)
        listOf(bus, quota).forEach {
            assertEquals("查询中，打开详情（${it.target.label}）", it.copy(busy = true).description)
        }
    }

    @Test
    fun `额度认证失败有无旧读数均显示红色登录过期`() {
        val now = 1_700_000_000_000L
        val noCache = QuotaPanel(status = PanelStatus.NoSnapshot, failure = Failure(ErrorKind.AUTH, now))
        val spec = QuotaItemSpec("glm/5h", "GLM", "5h")
        val cached = noCache.copy(status = PanelStatus.Ready, providedCount = 1, cells = listOf(QuotaCell(spec, QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = 43.0))))
        for (panel in listOf(noCache, cached)) {
            assertEquals(QuotaStatusText("登录过期", Tone.RED), StripText.quotaPanelStatus(panel, now))
        }
        assertEquals(
            QuotaStatusText("正在刷新", shortText = "刷新中"),
            StripText.quotaPanelStatus(cached.copy(busy = true), now),
        )
        assertEquals(
            QuotaStatusText("刷新失败 · 仍显旧值", Tone.AMBER, "失败"),
            StripText.quotaPanelStatus(cached.copy(failure = Failure(ErrorKind.NET, now)), now),
        )
    }
}
