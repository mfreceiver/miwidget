package com.mar.miwidget.ui.dialog

import android.content.Context
import android.content.ContextWrapper
import com.mar.miwidget.data.*
import com.mar.miwidget.data.Target
import com.mar.miwidget.ui.strip.StripText
import com.mar.miwidget.ui.strip.WidgetDetail
import com.mar.miwidget.work.RequestCoordinator
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class DialogActionsTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val monday = LocalDate.of(2026, 11, 2)
    private fun ms(hour: Int, minute: Int) = monday.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
    private val now = ms(7, 25)
    private val am = Period("am", "上班", 7, 20)
    private val pm = Period("pm", "下班", 17, 30)
    private val amKey = ResourceKey.Bus(am.id, ms(7, 20), 3)
    private val pmKey = ResourceKey.Bus(pm.id, ms(17, 30), 2)
    private val busInput = ProjectionInput(
        state = UiState(tripRevisions = mapOf(am.id to 3L, pm.id to 2L)),
        periods = listOf(am, pm),
        queryableTripIds = setOf(am.id, pm.id),
    )
    private val quotaKey = ResourceKey.Quota(19)
    private val quotaInput = ProjectionInput(
        // 旧镜像故意不同，入口只能取本版本的新槽。
        state = UiState(endpointRevision = 19, quotaEntry = Entry(QuotaSnapshot(100)), quota = QuotaSnapshot(5)),
        quotaDisplay = QuotaDisplay(listOf(QuotaItemSpec("glm/5h", "glm", "5h"))),
        quotaConfigured = true,
    )

    private class Recorder : RequestCoordinator {
        val requests = mutableListOf<DialogCommand>()
        override fun request(context: Context, key: ResourceKey, intent: OpenIntent) {
            requests += DialogCommand.Request(key, intent)
        }
        override fun cancel(context: Context, key: ResourceKey) {
            requests += DialogCommand.Cancel(key as ResourceKey.Bus)
        }
        fun execute(commands: List<DialogCommand>) {
            val context = ContextWrapper(null)
            commands.forEach { it.dispatch(context, this) }
        }
    }

    private fun open(
        widget: WidgetDetail,
        input: ProjectionInput,
        hint: ResourceKey.Bus? = null,
        at: Long = now,
        session: DialogSession = DialogSession(widget.target),
        tripId: String? = null,
    ): Pair<DialogSession, List<DialogCommand>> {
        val extras = widget.parameters().asMap().mapKeys { it.key.name }
        val intent = DialogActions.parseOpenIntent(
            extras[DialogActions.EXTRA_OPEN_INTENT] as String?,
            extras[NoAutofetchKey.name] == true,
        )
        val key = DialogActions.parseRetrySelection(
            extras[DialogActions.EXTRA_TRIP_ID] as String?,
            extras[DialogActions.EXTRA_SLOT_START] as Long?,
            extras[DialogActions.EXTRA_TRIP_REVISION] as Long?,
        )
        return session.consumeOpen(input, intent, key, hint, at, zone, tripId)
    }

    @Test
    fun `旧入口和未知意图兼容`() {
        assertEquals(OpenIntent.OpenOnly, DialogActions.parseOpenIntent("RefreshNow", true))
        assertEquals(OpenIntent.OpenIfStale, DialogActions.parseOpenIntent(null, false))
        assertEquals(OpenIntent.OpenOnly, DialogActions.parseOpenIntent("unknown", false))
    }

    @Test
    fun `新点击替换已消费的弹窗会话 旋转仅恢复当前会话`() {
        val (bus, _) = open(WidgetDetail(Target.BUS), busInput)
        assertTrue(bus.openConsumed)
        // 没有自动时段：打开时不预选任何行程，只恢复有效的手选提示
        assertNull(bus.selection)
        val (hinted, _) = open(WidgetDetail(Target.BUS), busInput, amKey)
        assertEquals(amKey, hinted.selection)
        assertTrue(hinted.manual)

        val quotaWidget = WidgetDetail(Target.QUOTA)
        // 新 Intent 使用自己的会话，旧公交选择及消费标记不会带到额度。
        val (quota, commands) = open(quotaWidget, quotaInput)
        assertNull(quota.selection)
        assertTrue(quota.openConsumed)
        assertEquals(listOf(DialogCommand.Request(quotaKey, OpenIntent.OpenIfStale)), commands)
        assertTrue(open(quotaWidget, quotaInput, session = quota).second.isEmpty())

        // 同一个入口再次点击仍是新会话。
        assertEquals(commands, open(quotaWidget, quotaInput).second)
    }

    @Test
    fun `公交等待同一帧配置和状态 桌面行程优先且旋转不重放`() {
        // 两格入口携带桌面正在展示的行程键。
        val widget = WidgetDetail(Target.BUS, OpenIntent.OpenIfStale, trip = amKey)
        for (incomplete in listOf(busInput.copy(state = null), busInput.copy(periods = null))) {
            val (session, commands) = open(widget, incomplete, pmKey)
            assertFalse(session.openConsumed)
            assertTrue(commands.isEmpty())
        }
        val (session, commands) = open(widget, busInput, pmKey)
        assertEquals(amKey, session.selection)
        assertFalse(session.manual)
        val recorder = Recorder()
        recorder.execute(commands)
        recorder.execute(open(widget, busInput, pmKey, session = session).second)
        assertEquals(listOf(DialogCommand.Request(amKey, OpenIntent.OpenIfStale)), recorder.requests)
    }

    @Test
    fun `一格恢复有效手选 两格的桌面行程优先且均不查询`() {
        val (one, oneCommands) = open(StripText.busOpenOnly(false), busInput, pmKey)
        assertEquals(pmKey, one.selection)
        assertTrue(one.manual)
        assertTrue(oneCommands.isEmpty())
        val (half, halfCommands) = open(StripText.busOpenOnly(false, amKey), busInput, pmKey)
        assertEquals(amKey, half.selection)
        assertFalse(half.manual)
        assertTrue(halfCommands.isEmpty())

        val (offHours, commands) = open(WidgetDetail(Target.BUS), busInput, pmKey, at = ms(12, 0))
        assertEquals(pmKey, offHours.selection)
        assertTrue(offHours.manual)
        assertTrue(commands.isEmpty())
        assertEquals(
            listOf(DialogCommand.Cancel(pmKey), DialogCommand.Request(amKey, OpenIntent.RefreshNow)),
            offHours.selectTrip(amKey, busInput, ms(12, 0), zone).second,
        )
    }

    @Test
    fun `提示键需要匹配版本 已打开的会话也因改版失效`() {
        // 提示键的行程已改版：不再有效（起点跨天仍可沿用，键只做归属不做时窗）
        val staleRevision = pmKey.copy(revision = 1)
        val (stale, _) = open(StripText.busOpenOnly(false), busInput, staleRevision)
        assertNull(stale.selection)
        assertFalse(stale.manual)
        val (crossDay, _) = open(StripText.busOpenOnly(false), busInput, pmKey.copy(slotStart = pmKey.slotStart - 86_400_000))
        assertEquals(pmKey.copy(slotStart = pmKey.slotStart - 86_400_000), crossDay.selection)
        assertTrue(crossDay.manual)

        val selected = open(StripText.busOpenOnly(false), busInput, pmKey).first
        val edited = busInput.copy(state = UiState(tripRevisions = mapOf(am.id to 3L, pm.id to 4L)))
        val revalidated = selected.revalidate(edited, now, zone)
        assertNull(revalidated.selection)
        assertFalse(revalidated.manual)
        assertTrue(open(StripText.busOpenOnly(false), edited, pmKey, session = revalidated).second.isEmpty())
    }

    @Test
    fun `通知传入行程 id 时按最新版本选中 不自动查询 桌面行程优先`() {
        val widget = StripText.busOpenOnly(false)
        // 通知行程：选中该行程（手动语义），沿用同行程有效提示键的起点。
        val (notified, commands) = open(widget, busInput, pmKey, tripId = pm.id)
        assertEquals(pmKey, notified.selection)
        assertTrue(notified.manual)
        assertTrue(commands.isEmpty())
        // 提示键属于另一行程时不沿用，起点取打开时刻，版本取当前最新。
        val (other, _) = open(widget, busInput, pmKey, tripId = am.id)
        assertEquals(ResourceKey.Bus(am.id, now, 3), other.selection)
        assertTrue(other.manual)
        // 提示键已过期（旧版本）时仍按最新版本选中，起点取打开时刻。
        val (staleHint, _) = open(widget, busInput, pmKey.copy(revision = 1), tripId = pm.id)
        assertEquals(ResourceKey.Bus(pm.id, now, 2), staleHint.selection)
        // 未知行程回落到有效提示键；没有提示则不选中。
        val (fallback, fallbackCommands) = open(widget, busInput, pmKey, tripId = "ghost")
        assertEquals(pmKey, fallback.selection)
        assertTrue(fallbackCommands.isEmpty())
        assertNull(open(widget, busInput, tripId = "ghost").first.selection)
        // 桌面行程键优先于通知行程。
        val (desktop, _) = open(StripText.busOpenOnly(false, amKey), busInput, tripId = pm.id)
        assertEquals(amKey, desktop.selection)
        assertFalse(desktop.manual)
        // 选中后点刷新才发请求；行程改版后旧键失效，revalidate 不再保留选择。
        assertEquals(
            listOf(DialogCommand.Request(pmKey, OpenIntent.RefreshNow)),
            notified.refresh(busInput, now, zone).second,
        )
        val edited = busInput.copy(state = UiState(tripRevisions = mapOf(am.id to 3L, pm.id to 3L)))
        assertNull(notified.revalidate(edited, now, zone).selection)
        assertTrue(notified.refresh(edited, now, zone).second.isEmpty())
        // 没有线路时只选择不查询。
        assertTrue(open(widget, busInput.copy(queryableTripIds = emptySet()), pmKey, tripId = pm.id).second.isEmpty())
    }

    @Test
    fun `解析桌面重试键 三个字段缺一不可`() {
        assertNull(DialogActions.parseRetrySelection(am.id, amKey.slotStart, null))
        assertNull(DialogActions.parseRetrySelection(am.id, null, amKey.revision))
        assertNull(DialogActions.parseRetrySelection(am.id, 0, amKey.revision))
        assertNull(DialogActions.parseRetrySelection(" ", amKey.slotStart, amKey.revision))
        assertNull(DialogActions.parseRetrySelection(am.id, amKey.slotStart, -1))
        assertEquals(amKey.copy(revision = 0), DialogActions.parseRetrySelection(am.id, amKey.slotStart, 0))
    }

    @Test
    fun `时段外点行程即刷新 再点同一行程也刷新 无线只选择`() {
        val opened = open(StripText.busOpenOnly(false), busInput).first
        val (selected, commands) = opened.selectTrip(pmKey, busInput, now, zone)
        assertEquals(listOf(DialogCommand.Request(pmKey, OpenIntent.RefreshNow)), commands)
        assertEquals(
            listOf(DialogCommand.Request(pmKey, OpenIntent.RefreshNow)),
            selected.refresh(busInput, now, zone).second,
        )
        assertTrue(selected.refresh(busInput.copy(queryableTripIds = emptySet()), now, zone).second.isEmpty())
        assertTrue(selected.copy(selection = null).refresh(busInput, now, zone).second.isEmpty())
        assertEquals(commands, selected.selectTrip(pmKey, busInput, now, zone).second)
        val (withoutLines, noCommands) = opened.selectTrip(pmKey, busInput.copy(queryableTripIds = emptySet()), now, zone)
        assertEquals(pmKey, withoutLines.selection)
        assertTrue(noCommands.isEmpty())
    }

    @Test
    fun `未定时行程复用有效手选键`() {
        val period = Period("anytime", "随时")
        val first = tripKeyFor(period, now, zone, 9, null)
        assertEquals(now, first.slotStart)
        assertEquals(first, tripKeyFor(period, ms(12, 0), zone, 9, first))
        assertEquals(ms(12, 0), tripKeyFor(period, ms(12, 0), zone, 10, first).slotStart)
    }

    @Test
    fun `未定时行程按点击时刻重验后仍选中并可刷新`() {
        val period = Period("anytime", "随时")
        val input = busInput.copy(
            periods = listOf(period),
            state = UiState(tripRevisions = mapOf(period.id to 9L)),
            queryableTripIds = setOf(period.id),
        )
        val clickAt = now + 1_000L
        val key = tripKeyFor(period, clickAt, zone, 9, null)
        val (selected, commands) = DialogSession(Target.BUS, openConsumed = true).selectTrip(key, input, clickAt, zone)
        assertEquals(listOf(DialogCommand.Request(key, OpenIntent.RefreshNow)), commands)
        val current = selected.revalidate(input, clickAt, zone)
        assertEquals(key, current.selection)
        assertEquals(listOf(DialogCommand.Request(key, OpenIntent.RefreshNow)), current.refresh(input, clickAt, zone).second)
    }

    @Test
    fun `额度首读等待真实版本 手刷用当前版本和该版本的基线`() {
        val widget = WidgetDetail(Target.QUOTA)
        for (incomplete in listOf(quotaInput.copy(state = null), quotaInput.copy(quotaConfigured = null),
            quotaInput.copy(quotaDisplay = null))) {
            val (session, commands) = open(widget, incomplete)
            assertFalse(session.openConsumed)
            assertTrue(commands.isEmpty())
        }

        val (session, commands) = open(widget, quotaInput)
        val recorder = Recorder()
        recorder.execute(commands)
        recorder.execute(open(widget, quotaInput, session = session).second)
        assertEquals(listOf(DialogCommand.Request(quotaKey, OpenIntent.OpenIfStale)), recorder.requests)
        val baseline = checkNotNull(session.quotaBaseline)
        assertFalse(baseline.completed(QuotaPanel(key = quotaKey, queriedAt = 100)))
        assertFalse(baseline.completed(QuotaPanel(key = ResourceKey.Quota(20), queriedAt = 200)))
        assertTrue(baseline.completed(QuotaPanel(key = quotaKey, queriedAt = 200)))

        val newer = quotaInput.copy(state = UiState(endpointRevision = 20, quotaEntry = Entry(QuotaSnapshot(200))))
        val (refreshed, manualCommands) = session.refresh(newer, now, zone)
        assertEquals(listOf(DialogCommand.Request(ResourceKey.Quota(20), OpenIntent.RefreshNow)), manualCommands)
        val manualBaseline = checkNotNull(refreshed.quotaBaseline)
        assertFalse(manualBaseline.completed(QuotaPanel(key = ResourceKey.Quota(20), queriedAt = 200)))
        assertTrue(manualBaseline.completed(QuotaPanel(key = ResourceKey.Quota(20), queriedAt = 201)))
    }

    @Test
    fun `额度恰好五分钟的缓存不预置回执 缺配置也不提交请求`() {
        val input = quotaInput.copy(state = quotaInput.state!!.copy(
            quotaEntry = Entry(QuotaSnapshot(now - Freshness.QUOTA_DIALOG_MS)),
        ))
        assertNull(open(WidgetDetail(Target.QUOTA), input).first.quotaBaseline)
        val (session, commands) = open(WidgetDetail(Target.QUOTA), input.copy(quotaConfigured = false))
        assertTrue(session.openConsumed)
        assertNull(session.quotaBaseline)
        assertTrue(commands.isEmpty())
    }
}
