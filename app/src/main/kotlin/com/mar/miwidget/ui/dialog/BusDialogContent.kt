package com.mar.miwidget.ui.dialog

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mar.miwidget.config.BusTrackingPrefs
import com.mar.miwidget.data.ArrivalPhase
import com.mar.miwidget.data.Period
import com.mar.miwidget.data.PanelStatus
import com.mar.miwidget.data.ResourceKey
import com.mar.miwidget.ui.ArrivalLine
import com.mar.miwidget.ui.BusDialogModel
import com.mar.miwidget.ui.BusStatusLine
import com.mar.miwidget.ui.DialogFailure
import com.mar.miwidget.ui.DialogText
import com.mar.miwidget.ui.Ink
import com.mar.miwidget.work.MAX_TRACKED_BUSES
import com.mar.miwidget.work.BusTrackingNotifications
import com.mar.miwidget.work.TrackingPhase
import com.mar.miwidget.work.TrackingState
import com.mar.miwidget.work.TrackingStopNotice
import java.time.ZoneId

/**
 * 顶部关注栏三段文案（按变化频率分层）：
 * - [title] 身份（按车「标记 N 辆 · 行程」/ 整行程「关注整个行程 · 行程」/ 异常 / 未关注）；
 * - [status] 实时状态（各车位置 / 查询中 / 连续失败 / 权限中止原因）；
 * - [meta] 右栏的更新时间、提醒范围与查询频率，ERROR 态不带时间。
 */
internal data class TrackingBarText(
    val title: String,
    val status: String,
    val meta: String,
    val active: Boolean,
    val tone: Ink,
    val permissionStopped: Boolean = false,
)

/**
 * 关注栏文案：活动态按「身份 / 实时状态 / 更新时刻 + 参数」三段；未关注只留身份与全静态参数；
 * 命中因权限中止时保留原因、不显示参数。时间说「更新」（关注数据面），与底部状态行的「查询」（弹窗数据面）是独立来源。
 */
internal fun trackingBarText(
    tracking: TrackingState?,
    prefs: BusTrackingPrefs,
    stopNotice: TrackingStopNotice? = null,
    zone: ZoneId = ZoneId.systemDefault(),
): TrackingBarText = when {
    tracking != null && tracking.isActive && tracking.phase == TrackingPhase.ERROR ->
        TrackingBarText(
            title = BusTrackingNotifications.ongoingTitle(tracking),
            status = BusTrackingNotifications.ongoingText(tracking),
            // ERROR 态不显示「HH:mm 更新」：上一轮成功的时刻与「连续失败」放在一起会自相矛盾
            meta = trackingBarMeta(tracking, zone),
            active = true,
            tone = Ink.Amber,
        )
    tracking != null && tracking.isActive -> TrackingBarText(
        title = BusTrackingNotifications.trackingIdentity(tracking),
        status = trackingBarStatus(tracking),
        meta = trackingBarMeta(tracking, zone),
        active = true,
        tone = Ink.Blue,
    )
    stopNotice != null ->
        TrackingBarText(
            title = if (stopNotice.hits.isNotEmpty()) "${stopNotice.tripName} · 已命中，提醒未发出" else "${stopNotice.tripName} · 提醒未发出",
            status = stopNotice.message,
            meta = "",
            active = false,
            tone = Ink.Amber,
            permissionStopped = true,
        )
    else ->
        TrackingBarText(
            title = "未在关注",
            status = "",
            meta = trackingParamsText(prefs.minMinutes, prefs.maxMinutes, prefs.intervalMinutes),
            active = false,
            tone = Ink.Secondary,
        )
}

/** 关注栏第二行（实时状态）：各车位置（失败轮也会给出「查询失败」）；首轮尚未回来才是「查询中…」，没有车况时回落身份、不留空行。 */
private fun trackingBarStatus(tracking: TrackingState): String =
    BusTrackingNotifications.trackingStatus(tracking).ifEmpty {
        if (tracking.polledAt <= 0L) "查询中…" else BusTrackingNotifications.trackingIdentity(tracking)
    }

private fun trackingParamsText(min: Int?, max: Int, interval: Int): String {
    val window = if (min == null) "$max 分内提醒" else "$min–$max 分提醒"
    return "$window\n每 $interval 分查询"
}

private fun trackingBarMeta(tracking: TrackingState, zone: ZoneId): String {
    val params = trackingParamsText(
        tracking.minMinutes.takeUnless { tracking.isByBus }, tracking.maxMinutes, tracking.intervalMinutes,
    )
    if (tracking.phase == TrackingPhase.ERROR) return params
    val stamp = BusTrackingNotifications.ongoingWhen(tracking) ?: return params
    return "${BusTrackingNotifications.hhmm(stamp, zone)} 更新\n$params"
}

/** 行程 chip 的关注状态：实心铃铛只表示整行程被关注；按车关注只记标记数，不加任何符号。 */
internal data class ChipTrackingState(
    val wholeTrip: Boolean = false,
    val markedBuses: Int = 0,
)

/** 只读行程自己的会话：整行程 → [ChipTrackingState.wholeTrip]；按车 → 标记数；其它行程 / 未关注 → 全空。 */
internal fun chipTrackingState(tracking: TrackingState?, tripId: String): ChipTrackingState {
    val session = tracking?.takeIf { it.isActive && it.tripId == tripId } ?: return ChipTrackingState()
    return if (session.isByBus) ChipTrackingState(wholeTrip = false, markedBuses = session.trackedBuses.size) else ChipTrackingState(wholeTrip = true)
}

/** 行程铃铛点击的结果：停止整行程关注，或启动 / 替换为整行程会话（按车期间同行程 = 升级，不悄悄停服）。 */
internal enum class TripBellAction { STOP, START }

/** 同行程整行程关注中 → [TripBellAction.STOP]；其余（含同行程按车关注中）→ [TripBellAction.START]。 */
internal fun tripBellAction(tracking: TrackingState?, tripId: String): TripBellAction =
    if (chipTrackingState(tracking, tripId).wholeTrip) TripBellAction.STOP else TripBellAction.START

/** 到站行的关注铃铛：[enabled] 为 false 时直接置灰不可点，原因见 [stateDescription]。 */
internal data class BusBell(
    val tracked: Boolean,
    val enabled: Boolean,
    val onClickLabel: String,
    val stateDescription: String,
)

/**
 * 这一行是否是当前按车会话里被标记的那辆：要求按车会话、同一行程，且 busId 与线路都相等。
 * 整行程会话不标记任何一行；别的行程正在关注不影响本行程。
 */
internal fun isTrackedBus(row: ArrivalLine, tripId: String?, tracking: TrackingState?): Boolean {
    val busId = row.busId ?: return false
    val session = tracking?.takeIf { it.isActive && it.isByBus && it.tripId == tripId } ?: return false
    return session.trackedBuses.any { it.busId == busId && it.line == row.line }
}

/**
 * 车次表置顶：当前按车会话里被标记的行按原相对顺序排到最前，其余行保持原顺序。
 * 非按车 / 未关注 / 行程不匹配（含未选行程）或没有命中任何行时原样返回同一实例，不触发重组。
 */
internal fun pinTracked(rows: List<ArrivalLine>, tripId: String?, tracking: TrackingState?): List<ArrivalLine> {
    val session = tracking?.takeIf { it.isActive && it.isByBus && it.tripId == tripId } ?: return rows
    val (pinned, rest) = rows.partition { isTrackedBus(it, tripId, session) }
    if (pinned.isEmpty()) return rows
    return pinned + rest
}

/**
 * 推导某一到站行的铃铛状态；返回 null = 这一行没有车辆标识，不显示铃铛。
 * - 已标记（见 [isTrackedBus]）：可点，点击取消标记。
 * - 未标记且尚未进入目标区间（分钟数 > max）：可点，点击标记；这辆车一进入区间就响铃并结束关注。
 * - 其余（已到站 / 已过期 / 分钟数 ≤ max）直接置灰：标记后首轮立即命中，等同于直接开整行程关注。
 *   同一行程已标记满 [MAX_TRACKED_BUSES] 辆时也置灰。
 * - 只读当前行程自己的会话：别的行程正在关注不影响这里的标记（点击即切换到本行程的按车关注）。
 */
internal fun busBell(
    row: ArrivalLine,
    tripId: String?,
    tracking: TrackingState?,
    prefs: BusTrackingPrefs,
): BusBell? {
    if (row.busId == null) return null
    if (isTrackedBus(row, tripId, tracking)) {
        return BusBell(tracked = true, enabled = true, onClickLabel = "取消关注${row.line}这辆车", stateDescription = "已标记，进入目标区间时提醒")
    }
    val markable = row.phase == ArrivalPhase.Upcoming && row.minutes > prefs.maxMinutes
    val full = (tracking?.takeIf { it.isActive && it.tripId == tripId }?.trackedBuses?.size ?: 0) >= MAX_TRACKED_BUSES
    // 低于提醒下限的车整行程关注同样不会为它响铃，文案不能引导用户去开行程铃铛
    val belowMin = row.phase == ArrivalPhase.Upcoming && row.minutes < prefs.minMinutes
    val state = when {
        full -> "最多同时关注${MAX_TRACKED_BUSES}辆车"
        row.phase == ArrivalPhase.Arrived -> "已到站，不能标记"
        row.phase == ArrivalPhase.Expired -> "预测已过期，不能标记"
        !markable && belowMin -> "只剩${row.minutes}分，已低于提醒下限${prefs.minMinutes}分，不能标记"
        !markable -> "已在目标区间内，请用行程铃铛关注整个行程"
        else -> "未标记"
    }
    return BusBell(tracked = false, enabled = markable && !full, onClickLabel = "关注${row.line}这辆车", stateDescription = state)
}

/** 铃铛列只在调用方提供行铃铛回调且至少一行有车辆标识时预留，避免整列为空占位。 */
internal fun showBellColumn(rows: List<ArrivalLine>, bellsEnabled: Boolean): Boolean =
    bellsEnabled && rows.any { it.busId != null }

/**
 * 公交弹窗：关注摘要栏（可选）、行程查询入口、车次列表和固定的底部状态行。
 * 画面全部来自 [BusDialogModel]（由 DialogProjection 推导）；本 composable 只排版、配色，
 * 不读 UiState、不调 Fetcher、不复制 ETA/告警门限。
 *
 * 结构（普通模式）：关注栏（可选）→ 行程按钮网格（按份额分剩余高度，超过份额自身滚动）→ 正文滚动区（只含结果）→ 底部状态行（固定高度）。
 * 紧凑模式（窗口高度 < 700dp 或字号 ≥ 1.3 倍）：关注栏、行程网格与结果区合成一个纵向滚动区，底部状态行仍固定在滚动区外可见。
 * 刷新进度、失败摘要、查询时刻都只出现在底部状态行，窗口高度不随加载状态变化；车次数变化引起的
 * 高度变化正常保留。零结果区固定高度，首查骨架 / 失败 / 尚未查询之间切换也不跳高。
 * 根容器不做尺寸动画：刷新引起的每次高度变化都瞬切，只有用户点状态行展开逐线原因时有一次展开动画。
 */
@Composable
fun BusDialogContent(
    model: BusDialogModel,
    trips: List<Period>,
    selectedKey: ResourceKey.Bus?,
    busyTripIds: Set<String>,
    onSelectTrip: (Period) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    queryableTripIds: Set<String> = trips.mapTo(mutableSetOf()) { it.id },
    selectableTripIds: Set<String>? = null,
    // 关注：null → 不显示关注栏与行程上的关注按钮（无会话数据的调用方）
    tracking: TrackingState? = null,
    trackingPrefs: BusTrackingPrefs? = null,
    trackingStopNotice: TrackingStopNotice? = null,
    onToggleTracking: ((String) -> Unit)? = null,
    onOpenTrackingPrefs: (() -> Unit)? = null,
    onOpenNotificationSettings: (() -> Unit)? = null,
    // 按车关注：参数为这一行（行程即当前选中的行程）；null → 到站行不显示铃铛
    onToggleBus: ((ArrivalLine) -> Unit)? = null,
) {
    // 逐线失败原因默认收起：状态行只放简短摘要，点状态行展开；换了新的失败就重新收起。
    val failure = model.failure
    val failureExpandable = !failure?.details.isNullOrEmpty()
    var failureExpanded by rememberSaveable(model.failure) { mutableStateOf(false) }
    val trackingBar = trackingPrefs?.let { trackingBarText(tracking, it, trackingStopNotice) }
    val showTrackingBar = trackingBar != null && onOpenTrackingPrefs != null
    // 行程区与车次区的份额：两者都按 weight 分正文里剩下的高度，剩余高度由布局在同一次测量里算好
    // （正文上限 − 关注栏实际高度 − 间距 − 底部状态行），所以关注栏换行、权限中止、字号变大都不需要额外测量或修正，
    // 也没有「先按关注栏高度为 0 量一帧、下一帧再收紧」的跳动。有关注栏时它自身占两三行，车次区的份额相应放大。
    val tripsShare = if (showTrackingBar) TRIPS_MAX_SHARE_WITH_TRACKING_BAR else TRIPS_MAX_SHARE
    // 被标记的车置顶：只随车次、所选行程与关注会话的变化重排，刷新进度 / 弹窗数据面变化不触发
    val pinnedRows = remember(model.rows, selectedKey?.tripId, tracking?.isActive, tracking?.tripId, tracking?.trackedBuses) {
        pinTracked(model.rows, selectedKey?.tripId, tracking)
    }

    val showResults = model.status != PanelStatus.ChooseTrip
    // 紧凑正文：窗口矮（横屏、分屏）或字号放大时，行程区与车次区不再各自滚动，而是和关注栏一起放进同一个滚动区，
    // 底部状态行留在滚动区外固定可见 —— 极矮正文下也不会出现零高度、无法到达的区域。
    val compact = compactDialogBody()

    Column(modifier.fillMaxWidth().heightIn(max = dialogBodyMaxHeight())) {
        if (compact) {
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())) {
                if (showTrackingBar) {
                    TrackingBar(trackingBar, onOpenTrackingPrefs, onOpenNotificationSettings)
                    Spacer(Modifier.height(8.dp))
                }
                if (trips.isNotEmpty()) {
                    TripsGrid(
                        trips = trips,
                        selectedTripId = selectedKey?.tripId,
                        busyTripIds = busyTripIds,
                        queryableTripIds = queryableTripIds,
                        selectableTripIds = selectableTripIds,
                        reading = model.status == PanelStatus.Reading,
                        tracking = tracking,
                        onSelectTrip = onSelectTrip,
                        onToggleTracking = onToggleTracking,
                    )
                    if (showResults) Spacer(Modifier.height(10.dp))
                }
                if (showResults) {
                    ResultsSection(
                        model = model,
                        failure = failure,
                        failureExpanded = failureExpanded,
                        pinnedRows = pinnedRows,
                        tripId = selectedKey?.tripId,
                        tracking = tracking,
                        trackingPrefs = trackingPrefs,
                        onToggleBus = onToggleBus,
                        onOpenSettings = onOpenSettings,
                    )
                }
            }
        } else {
            if (showTrackingBar) {
                TrackingBar(trackingBar, onOpenTrackingPrefs, onOpenNotificationSettings)
                Spacer(Modifier.height(8.dp))
            }
            if (trips.isNotEmpty()) {
                // 行程区按份额分剩余高度：行程再多也只占这一份，超出部分在行程区内滚动，剩下的留给车次区。
                TripsGrid(
                    trips = trips,
                    selectedTripId = selectedKey?.tripId,
                    busyTripIds = busyTripIds,
                    queryableTripIds = queryableTripIds,
                    selectableTripIds = selectableTripIds,
                    reading = model.status == PanelStatus.Reading,
                    tracking = tracking,
                    onSelectTrip = onSelectTrip,
                    onToggleTracking = onToggleTracking,
                    modifier = Modifier.weight(tripsShare, fill = false).verticalScroll(rememberScrollState()),
                )
                if (showResults) Spacer(Modifier.height(10.dp))
            }
            // 车次区拿剩下的份额；两者都用 fill = false，内容少时各自按内容高度收，不留空白。
            // 未选行程（ChooseTrip）时整个结果区不参与排版：行程区成为唯一权重子项，可以用满剩余高度。
            if (showResults) {
                Column(Modifier.weight(1f - tripsShare, fill = false).then(scrollableDialogBody())) {
                    ResultsSection(
                        model = model,
                        failure = failure,
                        failureExpanded = failureExpanded,
                        pinnedRows = pinnedRows,
                        tripId = selectedKey?.tripId,
                        tracking = tracking,
                        trackingPrefs = trackingPrefs,
                        onToggleBus = onToggleBus,
                        onOpenSettings = onOpenSettings,
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        BusStatusRow(
            status = model.statusLine,
            expandable = failureExpandable,
            expanded = failureExpanded,
            onToggle = { failureExpanded = !failureExpanded },
        )
    }
}

/** 行程网格：两列 chip；高度份额与滚动由调用方给（普通模式按 weight 分剩余高度并自滚动，紧凑模式跟随外层滚动区）。 */
@Composable
private fun TripsGrid(
    trips: List<Period>,
    selectedTripId: String?,
    busyTripIds: Set<String>,
    queryableTripIds: Set<String>,
    selectableTripIds: Set<String>?,
    reading: Boolean,
    tracking: TrackingState?,
    onSelectTrip: (Period) -> Unit,
    onToggleTracking: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        trips.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { period ->
                    TripChip(
                        period = period,
                        selected = period.id == selectedTripId,
                        busy = period.id in busyTripIds,
                        queryable = period.id in queryableTripIds,
                        enabled = !reading && (selectableTripIds == null || period.id in selectableTripIds),
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectTrip(period) },
                        chip = chipTrackingState(tracking, period.id),
                        onTrack = onToggleTracking?.let { toggle -> { toggle(period.id) } },
                    )
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/**
 * 结果区：逐线失败原因（可展开）+ 表头与到站行 / 零结果区。
 * 自身不滚动也不占份额：普通模式由调用方给 weight + 滚动，紧凑模式跟随外层滚动区。
 */
@Composable
private fun ResultsSection(
    model: BusDialogModel,
    failure: DialogFailure?,
    failureExpanded: Boolean,
    pinnedRows: List<ArrivalLine>,
    tripId: String?,
    tracking: TrackingState?,
    trackingPrefs: BusTrackingPrefs?,
    onToggleBus: ((ArrivalLine) -> Unit)?,
    onOpenSettings: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        // 动画只挂在用户主动展开的这一块上；刷新导致的车次增减不经过任何尺寸动画。
        // 明细区按失败内容标识：失败一变（含刷新后变回 null）就直接换掉旧区域、不走退场动画，
        // 否则退场动画期间仍会组合内容去读已经变 null 的失败；同一组明细内展开 / 收起才有动画。
        failure?.takeIf { it.details.isNotEmpty() }?.let { detailsOf ->
            key(detailsOf) {
                AnimatedVisibility(visible = failureExpanded) {
                    Column {
                        FailureDetails(detailsOf)
                        Spacer(Modifier.height(6.dp))
                    }
                }
            }
        }
        when {
            model.showHeader -> {
                val showBells = showBellColumn(pinnedRows, onToggleBus != null)
                TableHeader(bells = showBells)
                pinnedRows.forEach { row ->
                    BusEntryRow(
                        row,
                        pinned = isTrackedBus(row, tripId, tracking),
                        bell = if (showBells) busBell(row, tripId, tracking, trackingPrefs ?: BusTrackingPrefs()) else null,
                        showBells = showBells,
                        onToggle = onToggleBus,
                    )
                }
            }
            else -> ZeroResult(model, onOpenSettings)
        }
    }
}

/** 底部状态行：固定 32dp，始终占位；文字节点恒在（空串也画），刷新状态变化时由 TalkBack 播报。有逐线失败原因时整行可点开。 */
@Composable
private fun BusStatusRow(status: BusStatusLine, expandable: Boolean, expanded: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(32.dp)
            .then(
                if (expandable) {
                    Modifier
                        .clickable(role = Role.Button, onClick = onToggle)
                        .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
                } else {
                    Modifier
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // liveRegion 直接挂在文字上：TalkBack 只在文字节点自身变化时触发播报。
        Text(
            status.text, fontSize = 12.sp, color = ink(status.ink),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (expandable) {
            Icon(
                Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = ink(status.ink),
                modifier = Modifier.size(16.dp).rotate(if (expanded) 180f else 0f),
            )
        }
    }
}

/** 逐线失败原因：每条一行，放在正文滚动区顶部，再多也不会把状态行挤出窗口。 */
@Composable
private fun FailureDetails(failure: DialogFailure) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        failure.details.forEach { Text(it, fontSize = 12.sp, color = ink(failure.tone)) }
    }
}

/**
 * 零结果区：固定高度，首查骨架 / 未配置 / 尚未查询 / 无车 / 失败几种状态切换时窗口高度不变。
 * 未选行程（ChooseTrip）只有行程网格，不占位。
 */
@Composable
private fun ZeroResult(model: BusDialogModel, onOpenSettings: () -> Unit) {
    if (model.status == PanelStatus.ChooseTrip) return
    Box(Modifier.fillMaxWidth().height(ZERO_RESULT_HEIGHT), contentAlignment = Alignment.CenterStart) {
        when {
            model.showPlaceholder -> ReadingPlaceholder()
            model.status == PanelStatus.NoTrips ||
                model.status == PanelStatus.Unconfigured ||
                model.status == PanelStatus.NoLines ->
                EmptyAction(model.emptyLine.orEmpty(), "去配置", onOpenSettings)
            else -> model.emptyLine?.let {
                Text(it, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** 「刷新」图标按钮（G4：连点由协调器合并；这里不去重）；刷新中换成转圈，无障碍仍播报「刷新中」。 */
@Composable
internal fun RefreshButton(busy: Boolean, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled && !busy) {
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp).semantics { contentDescription = "刷新中" },
                strokeWidth = 2.dp,
            )
        } else {
            Icon(Icons.Filled.Refresh, contentDescription = "刷新", tint = MaterialTheme.colorScheme.primary)
        }
    }
}

/** 首读占位（X3）：稳定占位，不出现「未配置」；住在固定高度的零结果区里，自身不撑高度。 */
@Composable
private fun ReadingPlaceholder() {
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth(0.5f).height(14.dp).background(MaterialTheme.colorScheme.outline.copy(alpha = 0.18f), RoundedCornerShape(6.dp)))
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth(0.3f).height(14.dp).background(MaterialTheme.colorScheme.outline.copy(alpha = 0.12f), RoundedCornerShape(6.dp)))
    }
}

@Composable
private fun EmptyAction(text: String, button: String, onOpen: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, fontSize = 14.sp, color = ink(Ink.Amber), modifier = Modifier.weight(1f))
        FilledTonalButton(onClick = onOpen) { Text(button) }
    }
}

private const val LINE_WEIGHT = 2.1f
private const val WAIT_WEIGHT = 1.5f
private const val CLOCK_WEIGHT = 0.8f

/** 零结果区固定高度：等于首查骨架的高度，骨架 / 文案 / 去配置按钮切换时窗口高度不变。 */
private val ZERO_RESULT_HEIGHT = 60.dp

/** 行程区占正文剩余高度的份额（与车次区按 weight 分配）：无关注栏时行程 55% / 车次 45%；有关注栏时行程降到 45%，把份额还给车次区。 */
private const val TRIPS_MAX_SHARE = 0.55f

/** 有关注栏时的行程区份额：关注栏自身占两三行，行程区再让出 10%，把空间还给车次区。 */
private const val TRIPS_MAX_SHARE_WITH_TRACKING_BAR = 0.45f

/** 表头与到站行对齐；显示行铃铛时右侧留出铃铛列。 */
@Composable
private fun TableHeader(bells: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text("线路", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.weight(LINE_WEIGHT))
        Text("剩余", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline, textAlign = TextAlign.Center, modifier = Modifier.weight(WAIT_WEIGHT))
        Text("到达", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline, textAlign = TextAlign.End, modifier = Modifier.weight(CLOCK_WEIGHT))
        if (bells) Spacer(Modifier.width(ROW_BELL_SLOT))
    }
}

/** 到站行右侧铃铛列的宽度；紧贴「到达」列，不再额外叠间距，把横向空间还给线路与剩余列。 */
private val ROW_BELL_SLOT = 28.dp

/** 置顶行左侧竖条：宽 3dp、两端全圆角，线路列让出的 start 内边距 = 竖条宽 + 4dp 间隙。 */
private val PIN_BAR_WIDTH = 3.dp
private val PIN_BAR_RADIUS = 1.5.dp
private val PIN_INSET = 7.dp

/**
 * 到站行；[pinned] = 这一行是被标记的车（已置顶），行背景的行首一侧（跟随布局方向）画主色竖条。
 * 竖条只画在线路列自己让出的内边距里：剩余 / 到达 / 铃铛列的宽度全由 Row 的 weight 决定，仍与表头对齐。
 */
@Composable
private fun BusEntryRow(
    row: ArrivalLine,
    bell: BusBell?,
    pinned: Boolean,
    showBells: Boolean,
    onToggle: ((ArrivalLine) -> Unit)?,
) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f))
    val accent = chipOn()
    // RTL 下线路列在右侧：竖条要画在同一侧，否则会和 start 内边距分居两边
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp)
            .drawBehind {
                if (pinned) {
                    val barWidth = PIN_BAR_WIDTH.toPx()
                    drawRoundRect(
                        accent,
                        topLeft = Offset(if (rtl) size.width - barWidth else 0f, 0f),
                        size = Size(barWidth, size.height),
                        cornerRadius = CornerRadius(PIN_BAR_RADIUS.toPx()),
                    )
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            listOfNotNull(row.stationShort, row.line).joinToString(" "),
            fontSize = 14.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(LINE_WEIGHT).then(if (pinned) Modifier.padding(start = PIN_INSET) else Modifier),
        )
        Box(Modifier.weight(WAIT_WEIGHT), contentAlignment = Alignment.Center) {
            val tone = ink(row.ink)
            ArrivalLabel(
                row,
                Modifier.background(tone.copy(alpha = 0.13f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        Text(
            row.arrivalClock ?: "--:--", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline,
            textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.weight(CLOCK_WEIGHT),
        )
        // 铃铛列：整列显示时每行都占位（无车辆标识的行留空），保证与表头及其余行对齐；
        // 不可标记时直接置灰（不可点），原因放进无障碍状态描述
        if (showBells && onToggle != null) {
            if (bell == null) {
                Spacer(Modifier.width(ROW_BELL_SLOT))
            } else {
                val accent = chipOn()
                val fg = MaterialTheme.colorScheme.onSurface
                Box(
                    Modifier
                        .size(ROW_BELL_SLOT)
                        .clip(RoundedCornerShape(50))
                        .clickable(enabled = bell.enabled, role = Role.Button, onClickLabel = bell.onClickLabel) { onToggle(row) }
                        .semantics {
                            // 置灰后 TalkBack 不播报 onClickLabel，靠这串描述知道是哪条线路的车
                            contentDescription = "${row.line}这辆车"
                            stateDescription = bell.stateDescription
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (bell.tracked) Icons.Filled.Notifications else Icons.Outlined.Notifications,
                        contentDescription = null,
                        tint = when {
                            bell.tracked -> accent
                            bell.enabled -> fg.copy(alpha = 0.8f)
                            else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                        },
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ArrivalLabel(row: ArrivalLine, modifier: Modifier = Modifier) {
    val description = if (row.label == row.accessibilityLabel) Modifier else {
        Modifier.clearAndSetSemantics { contentDescription = row.accessibilityLabel }
    }
    Text(
        row.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = ink(row.ink),
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier.then(description),
    )
}

/** 顶部关注栏：左侧身份与车况，右侧更新时间与参数，权限被关中止时给出恢复通知入口；整行可点 → 打开全局预设对话框。 */
@Composable
private fun TrackingBar(
    text: TrackingBarText,
    onOpenPrefs: () -> Unit,
    onOpenNotificationSettings: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(12.dp)
    val outline = MaterialTheme.colorScheme.outline
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(chipBg())
            .clickable(
                role = Role.Button,
                onClickLabel = "关注设置",
                onClick = onOpenPrefs,
            )
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (text.active) Icons.Filled.Notifications else Icons.Outlined.Notifications,
            contentDescription = null, tint = ink(text.tone), modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        BoxWithConstraints(Modifier.weight(1f)) {
            val scale = LocalDensity.current.fontScale
            val stacked = scale >= 1.3f || maxWidth < 204.dp * scale
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = ink(text.tone),
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    if (text.status.isNotEmpty()) {
                        Text(
                            text.status, fontSize = if (text.permissionStopped) 12.sp else 13.sp,
                            fontWeight = FontWeight.Medium, color = ink(text.tone),
                            maxLines = if (text.permissionStopped) 3 else 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (stacked && text.meta.isNotEmpty()) {
                        Text(text.meta.replace("\n", " · "), fontSize = 11.sp, lineHeight = 15.sp, color = outline)
                    }
                }
                if (!stacked && text.meta.isNotEmpty()) {
                    Text(
                        text.meta, modifier = Modifier.padding(start = 6.dp), textAlign = TextAlign.End,
                        fontSize = 11.sp, lineHeight = 15.sp, color = outline,
                    )
                }
            }
        }
        if (text.permissionStopped && onOpenNotificationSettings != null) {
            Spacer(Modifier.width(6.dp))
            FilledTonalButton(onClick = onOpenNotificationSettings) { Text("恢复通知") }
        }
    }
}

@Composable
private fun TripChip(
    period: Period,
    selected: Boolean,
    busy: Boolean,
    queryable: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    // 关注按钮：仅配了线路（queryable）且调用方提供回调时显示；独立可点，不触发 onSelectTrip。
    // 铃铛只反映本行程自己的关注会话：实心 = 整行程关注中；按车关注中仍是空心（点击 = 升级为整行程）
    chip: ChipTrackingState = ChipTrackingState(),
    onTrack: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(12.dp)
    val accent = chipOn()
    val outline = MaterialTheme.colorScheme.outline
    val bg = if (selected) accent.copy(alpha = 0.14f) else chipBg()
    val fg = when {
        !queryable -> outline
        selected -> accent
        else -> MaterialTheme.colorScheme.onSurface
    }
    val edge = if (selected) accent.copy(alpha = 0.65f) else outline.copy(alpha = 0.18f)
    val text = DialogText.tripCard(selected, queryable)
    val labelSemantics = if (queryable) Modifier else {
        Modifier.clearAndSetSemantics { contentDescription = "${period.label}，未配线路" }
    }
    Row(
        modifier
            .clip(shape)
            .background(bg)
            .border(if (selected) 1.5.dp else 0.5.dp, edge, shape)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = text.actionLabel, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics { stateDescription = text.stateDescription },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            period.label, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = fg,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).then(labelSemantics),
        )
        if (queryable && onTrack != null) {
            Spacer(Modifier.width(4.dp))
            // 无障碍文案按行程自己的会话区分三种动作：停整行程 / 把按车升级为整行程 / 开始关注
            val trackLabel = when {
                chip.wholeTrip -> "停止关注${period.label}"
                chip.markedBuses > 0 -> "改为关注整个${period.label}"
                else -> "关注${period.label}"
            }
            val trackState = when {
                chip.wholeTrip -> "关注中"
                chip.markedBuses > 0 -> "已标记 ${chip.markedBuses} 辆车"
                else -> "未关注"
            }
            Box(
                Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(50))
                    .clickable(enabled = enabled, role = Role.Button, onClickLabel = trackLabel, onClick = onTrack)
                    .semantics {
                        // 与到站行铃铛的「X路这辆车」对齐：TalkBack 先说这是哪个行程的铃铛，再说动作与状态
                        contentDescription = "${period.label}行程"
                        stateDescription = trackState
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (chip.wholeTrip) Icons.Filled.Notifications else Icons.Outlined.Notifications,
                    contentDescription = null,
                    tint = if (chip.wholeTrip) accent else fg.copy(alpha = 0.8f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        if (selected && queryable && busy) {
            Spacer(Modifier.width(6.dp))
            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 1.5.dp)
        }
    }
}

@Composable
private fun chipBg(): Color = if (isSystemInDarkTheme()) Color(0xFF2C2C2E) else Color(0xFFEDEDF0)

@Composable
private fun chipOn(): Color = MaterialTheme.colorScheme.primary

/** 当前主题下的琥珀色（Palette.amber 同色值）。 */
@Composable
internal fun amberColor(): Color = if (isSystemInDarkTheme()) Color(0xFFFFB74D) else Color(0xFFB45309)

/** 颜色语义 → 实际颜色（与 Palette 现有色义一致；红=紧急/严重，蓝=远，琥珀=提醒/预警，灰=次要/陈旧）。 */
@Composable
fun ink(i: Ink): Color = when (i) {
    Ink.Primary -> MaterialTheme.colorScheme.onSurface
    Ink.Secondary -> MaterialTheme.colorScheme.outline
    Ink.Red -> MaterialTheme.colorScheme.error
    Ink.Blue -> MaterialTheme.colorScheme.primary
    Ink.Amber -> amberColor()
}
