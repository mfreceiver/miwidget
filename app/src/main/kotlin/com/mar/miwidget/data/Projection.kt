package com.mar.miwidget.data

import java.time.ZoneId
import kotlin.math.roundToInt

/** null 表示该输入尚无一次成功读取；已读空列表是有效配置。 */
data class ProjectionInput(
    val state: UiState? = null,
    val periods: List<Period>? = null,
    val queryableTripIds: Set<String> = emptySet(),
    val lineNames: Map<String, List<String>> = emptyMap(),
    /** null = 显示设置尚未读到 → Reading；已读空配置是有效配置。由 [QuotaDisplay] 的可见项直接给出。 */
    val quotaDisplay: QuotaDisplay? = null,
    /** null is used until credentials have been read successfully. */
    val quotaConfigured: Boolean? = null,
    /** Invalidates time-dependent output in active Glance sessions at an alarm boundary. */
    val renderEpoch: Long = 0,
)

data class DialogSelection(val target: Target = Target.BUS, val trip: ResourceKey.Bus? = null)

enum class PanelStatus { Reading, Ready, ChooseTrip, NoTrips, NoLines, NoSnapshot, Disabled, Unconfigured }
enum class ArrivalPhase { Upcoming, Arrived, Expired }
enum class Signal { Normal, Urgent, Distant, Warning, Critical, Muted }

data class Arrival(
    val row: BusRow = BusRow("", 0),
    val predictedAt: Long = 0,
    val minutes: Int = 0,
    val phase: ArrivalPhase = ArrivalPhase.Upcoming,
    val signal: Signal = Signal.Normal,
)

/**
 * 已解析好名称与顺序、可直接渲染的一项（额度自适应-架构设计 §6）；[enabled] 为 false 的只出现在设置页列表里。
 *
 * @property defaultBase 桌面 / 弹窗用的默认基名（含跨节点同名的节点键前缀）。
 * @property plainBase 不含冲突前缀的默认基名；设置页主行用它，来源由 [origin] 副标题表达。
 * @property node 节点键——身份中真正唯一的一段（上游 `display_name` 可能重名或变化）。
 * @property pool 池键；非池项为 null。
 */
data class QuotaItemSpec(
    val id: String,
    val defaultBase: String,
    val window: String,
    val enabled: Boolean = true,
    val alias: String? = null,
    val node: String = "",
    val pool: String? = null,
    val plainBase: String = defaultBase,
) {
    val base: String get() = alias ?: defaultBase

    /** 桌面 / 弹窗的名称列：基名 + 窗口键原样，统一经 [QuotaNaming.windowLabel] 拼接。 */
    val name: String get() = QuotaNaming.windowLabel(base, window)

    /** 设置页主行的基名：自定义名优先；否则用不带冲突前缀的默认基名（来源见 [origin]）。 */
    val settingsBase: String get() = alias ?: plainBase

    /** 设置页副标题：`节点键` 或 `节点键 · 池键`；无节点信息（旧构造）→ null。 */
    val origin: String? get() = node.takeIf { it.isNotBlank() }?.let { n ->
        pool?.let { p -> "$n · $p" } ?: n
    }
}

/** 由 DisplayConfig + 当前快照算出的全部现存项；[visible] = 合成顺序 − 停用，[allDisabled] = 有项但全部停用。 */
data class QuotaDisplay(
    val items: List<QuotaItemSpec> = emptyList(),
) {
    val visible: List<QuotaItemSpec> get() = items.filter { it.enabled }
    val allDisabled: Boolean get() = items.isNotEmpty() && items.none { it.enabled }
}

data class QuotaCell(
    val spec: QuotaItemSpec,
    val row: QuotaItemRow? = null,
    val signal: Signal = Signal.Normal,
    val elapsedPercent: Int? = null,
)

data class BusPanel(
    val key: ResourceKey.Bus? = null,
    val period: Period? = null,
    val status: PanelStatus = PanelStatus.Reading,
    val busy: Boolean = false,
    val failure: Failure? = null,
    val snapshot: BusSnapshot? = null,
    val arrivals: List<Arrival> = emptyList(),
    val nextAutoSlot: PeriodSlot? = null,
    val pendingLines: List<String> = emptyList(),
    val progress: LineProgress? = snapshot?.progress,
    val failedLines: List<FailedLine> = snapshot?.failedLines.orEmpty(),
    val inSlot: Boolean = false,
)

data class QuotaPanel(
    val key: ResourceKey.Quota = ResourceKey.Quota(),
    val status: PanelStatus = PanelStatus.Reading,
    val busy: Boolean = false,
    val failure: Failure? = null,
    val queriedAt: Long? = null,
    val observedAt: Long? = null,
    val cells: List<QuotaCell> = emptyList(),
    val providedCount: Int = 0,
    val changedCount: Int = 0,
    val ageStale: Boolean = false,
    val nextVisualChangeAt: Long? = null,
)

data class WidgetProjection(
    val bus: BusPanel = BusPanel(),
    val quota: QuotaPanel = QuotaPanel(),
)

data class DialogProjection(
    val selection: DialogSelection = DialogSelection(),
    val bus: BusPanel = BusPanel(),
    val quota: QuotaPanel = QuotaPanel(),
)

object Projections {
    /** 桌面没有自动时段：公交面板只在存在手动选定时（[ProjectionInput.state] 的 busFocus 之外不再推导）展示默认态。 */
    fun widget(input: ProjectionInput, now: Long, zone: ZoneId): WidgetProjection = WidgetProjection(
        bus = busPanel(input, null, now, zone),
        quota = quotaPanel(input, now, zone),
    )

    fun dialog(input: ProjectionInput, selection: DialogSelection, now: Long, zone: ZoneId): DialogProjection =
        DialogProjection(selection, busPanel(input, selection.trip, now, zone), quotaPanel(input, now, zone))

    private fun busPanel(input: ProjectionInput, key: ResourceKey.Bus?, now: Long, zone: ZoneId): BusPanel {
        val state = input.state
        val periods = input.periods
        if (state == null || periods == null) return BusPanel()
        if (periods.isEmpty()) return BusPanel(status = PanelStatus.NoTrips)
        val period = periods.firstOrNull {
            it.id == key?.tripId && (state.tripRevisions[it.id] ?: 0L) == key.revision
        } ?: return BusPanel(status = PanelStatus.ChooseTrip)
        if (period.id !in input.queryableTripIds) {
            return BusPanel(key, period, PanelStatus.NoLines)
        }

        val stored = state.busEntries.firstOrNull { it.key == key }
        val partial = stored?.partial
        val progress = partial?.progress
        val previous = stored?.entry?.snapshot
        val hasUsableResult = (progress?.successfulCount ?: 0) > 0
        // 已有完整快照的刷新：批次进行中继续显示旧快照，全部结束才一次性换成本批结果——
        // 否则第一条线一回来车次就塌成那几条，再逐线长回去。首查（没有旧快照）仍逐线显示成功线（G5）。
        val snapshot = if (hasUsableResult && previous == null) partial else previous
        val names = input.lineNames[period.id].orEmpty()
        return BusPanel(
            key = key,
            period = period,
            status = if (hasUsableResult || previous != null) PanelStatus.Ready else PanelStatus.NoSnapshot,
            busy = stored?.entry?.attempt != null,
            failure = stored?.entry?.lastFailure,
            snapshot = snapshot,
            arrivals = snapshot?.let { snap ->
                snap.rows.map { arrival(it, snap.queriedAt, now) }.sortedBy { it.predictedAt }
            }.orEmpty(),
            nextAutoSlot = null,
            pendingLines = progress?.pendingIndices.orEmpty().mapNotNull(names::getOrNull),
            progress = progress,
            failedLines = when {
                partial != null -> partial.failedLines
                stored?.failedLines?.isNotEmpty() == true -> stored.failedLines
                else -> snapshot?.failedLines.orEmpty()
            },
            inSlot = false,
        )
    }

    private fun arrival(row: BusRow, queriedAt: Long, now: Long): Arrival {
        val at = row.arrivalTime ?: queriedAt + row.travelTimeSec * 1_000L
        val remaining = at - now
        val phase = when {
            now >= Freshness.busPredictionExpiresAt(at, queriedAt) -> ArrivalPhase.Expired
            remaining <= 0 -> ArrivalPhase.Arrived
            else -> ArrivalPhase.Upcoming
        }
        val signal = when {
            phase == ArrivalPhase.Expired -> Signal.Muted
            remaining < 3 * 60_000 -> Signal.Urgent
            remaining > 15 * 60_000 -> Signal.Distant
            else -> Signal.Normal
        }
        return Arrival(row, at, ((remaining.coerceAtLeast(0) + 59_999) / 60_000).toInt(), phase, signal)
    }

    private fun quotaPanel(input: ProjectionInput, now: Long, zone: ZoneId): QuotaPanel {
        val state = input.state ?: return QuotaPanel()
        val key = ResourceKey.Quota(state.endpointRevision)
        val display = input.quotaDisplay ?: return QuotaPanel(key)
        val entry = state.quotaEntry
        val configured = input.quotaConfigured ?: (entry?.snapshot != null || entry?.attempt != null ||
            entry?.lastFailure != null || entry?.nextAttemptAt != null).takeIf { it }
        val status = when {
            configured == null -> PanelStatus.Reading
            !configured -> PanelStatus.Unconfigured
            display.allDisabled -> PanelStatus.Disabled
            entry?.snapshot == null -> PanelStatus.NoSnapshot
            else -> PanelStatus.Ready
        }
        val snapshot = entry?.snapshot?.takeIf { configured == true }
        val rows = snapshot?.items.orEmpty().associateBy { it.key.id }
        val visible = display.visible
        val staleAt = snapshot?.queriedAt?.let(Freshness::quotaStaleAt)
        val ageStale = staleAt != null && now >= staleAt
        val cells = if (status == PanelStatus.Ready) visible.mapNotNull { spec ->
            rows[spec.id]?.let { cell(spec, it, now, zone, ageStale) }
        } else emptyList()
        val visibleIds = visible.mapTo(HashSet()) { it.id }
        val providedCount = cells.count { it.row?.usedPct != null && it.row.error == null }
        val busy = configured == true && entry?.attempt != null
        val failure = entry?.lastFailure?.takeIf { configured == true }
        // 即使刷新中或遇到失败，仍有正常颜色或刻度的读数会在年龄边界变灰。
        val ageChangesVisuals = providedCount > 0 && (cells.any { it.signal != Signal.Muted } || !busy && failure == null)
        val nextAgeChange = staleAt?.takeIf { !ageStale && ageChangesVisuals }
        // 重置提示到点隐藏、按天递减、跨 24h 阈值换形式：只要有提示就安排重绘，与是否有刻度无关
        //（stale / 旧值 / 未知窗口的项有提示但无刻度）。
        val nextHintChange = cells.asSequence()
            .filter { it.row?.hasResetHint == true }
            .mapNotNull { it.row?.resetAt?.let { at -> ResetHint.nextChangeAt(at, now) } }
            .minOrNull()
        // 弹窗右上角总览取当前可见项的最新上游时间（避免被已停用/无窗口节点或较慢套餐拖旧）：
        // - Disabled：用户已停用全部项，不暴露已停用节点的时间（null）；
        // - 有可见项：取可见项 observedAt 最大值；仅当旧版持久化快照（itemObservedKnown == false 且无任何项级时间）时回落快照级时间；
        // - Ready 但无可见项（如上游返回空对象或仅无窗口节点）：回落快照级 observedAt；
        // - 未配置 / 无快照 / 首读：null。
        val observedAt = when {
            status == PanelStatus.Disabled -> null
            cells.isNotEmpty() -> {
                cells.mapNotNull { it.row?.observedAt }.maxOrNull()
                    ?: snapshot?.observedAt?.takeIf { !snapshot.itemObservedKnown && snapshot.items.none { item -> item.observedAt != null } }
            }
            status == PanelStatus.Ready -> snapshot?.observedAt
            else -> null
        }
        return QuotaPanel(
            key = key,
            status = status,
            busy = busy,
            failure = failure,
            queriedAt = snapshot?.queriedAt,
            observedAt = observedAt,
            cells = cells,
            providedCount = providedCount,
            changedCount = snapshot?.changedIds.orEmpty().count { it in visibleIds },
            ageStale = ageStale,
            nextVisualChangeAt = listOfNotNull(nextAgeChange, nextHintChange).minOrNull(),
        )
    }

    /** 单项颜色和可显示的刻度一并投影，供桌面与弹窗共用。 */
    private fun cell(spec: QuotaItemSpec, row: QuotaItemRow, now: Long, zone: ZoneId, ageStale: Boolean): QuotaCell {
        val used = row.usedPct?.roundToInt()
        if (used == null || row.error != null || ageStale || row.stale) return QuotaCell(spec, row, Signal.Muted)
        val elapsed = WindowScale.elapsedFraction(spec.window, row.windowStartedAt, row.resetAt, now, zone)
            ?.let { (it * 100.0).roundToInt() }
        val signal = when {
            used >= 90 -> Signal.Critical
            used >= 75 -> Signal.Warning
            else -> Signal.Normal
        }
        return QuotaCell(spec, row, signal, elapsed)
    }
}
