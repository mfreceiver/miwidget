package com.mar.miwidget.ui

import com.mar.miwidget.data.Arrival
import com.mar.miwidget.data.ArrivalPhase
import com.mar.miwidget.data.BusPanel
import com.mar.miwidget.data.BusSnapshot
import com.mar.miwidget.data.ErrorKind
import com.mar.miwidget.data.Failure
import com.mar.miwidget.data.PanelStatus
import com.mar.miwidget.data.Period
import com.mar.miwidget.data.QuotaCell
import com.mar.miwidget.data.QuotaPanel
import com.mar.miwidget.data.Signal
import com.mar.miwidget.data.WaitLabels
import java.time.ZoneId

/**
 * 详情弹窗（DialogProjection 驱动）的纯文本与展示模型推导。
 * composable 只做排版/配色；所有文案、计数、状态行都在这里推导，JVM 可单测。
 */
object DialogText {

    fun arrivalLabel(a: Arrival, compact: Boolean = false): String = when (a.phase) {
        ArrivalPhase.Arrived -> if (compact) "已到站" else "预计已到站"
        ArrivalPhase.Expired -> if (compact) "已过期" else "预测已过期"
        ArrivalPhase.Upcoming -> Fmt.waitLabel(a.minutes)
    }

    /** 先按开始时间排序，未定时放在最后。同一时刻沿用配置顺序。 */
    internal fun orderedTrips(trips: List<Period>): List<Period> =
        trips.sortedBy { trip -> trip.hour?.let { it * 60 + (trip.minute ?: 0) } ?: Int.MAX_VALUE }

    internal fun tripCard(selected: Boolean, queryable: Boolean): TripCardText =
        TripCardText(
            stateDescription = if (selected) "已选中" else "未选中",
            actionLabel = if (queryable) "查询车次" else "选择行程",
        )

    fun inkOf(signal: Signal): Ink = when (signal) {
        Signal.Urgent, Signal.Critical -> Ink.Red
        Signal.Distant -> Ink.Blue
        Signal.Warning -> Ink.Amber
        Signal.Muted -> Ink.Secondary
        Signal.Normal -> Ink.Primary
    }

    /** 公交正文。只按到站时间排序，不再提供按线路视图。 */
    fun bus(
        panel: BusPanel,
        now: Long,
        zone: ZoneId,
    ): BusDialogModel {
        val snap = panel.snapshot
        val arrivals = panel.arrivals
        val pairs = arrivals.map { a ->
            a to ArrivalLine(
                line = a.row.line,
                predictedAt = a.predictedAt,
                minutes = a.minutes,
                phase = a.phase,
                signal = a.signal,
                label = arrivalLabel(a, compact = true),
                accessibilityLabel = arrivalLabel(a),
                ink = inkOf(a.signal),
                arrivalClock = a.predictedAt.takeIf { it > 0 }?.let { Fmt.hhmm(it, zone) },
                stationShort = a.row.stationShort,
                busId = a.row.busId,
                lineIndex = a.row.lineIndex,
                stopsAway = a.row.stopsAway,
            )
        }
        val lineOf = pairs.toMap(HashMap(arrivals.size))
        val ordered = WaitLabels.sortArrivalsByTime(arrivals).map { lineOf.getValue(it) }

        val progressLine = progressText(panel)
        val failureLine = panel.failure?.let { failureHeadline(it, snap != null, zone) }
        val lineFailures = panel.failedLines.map { "${it.line} · ${it.kind.short}" }
        val failure = if (failureLine != null || lineFailures.isNotEmpty()) {
            DialogFailure(failureLine ?: "部分线路查询失败", lineFailures)
        } else null
        val emptyLine = when (panel.status) {
            PanelStatus.NoTrips -> "未配置行程"
            PanelStatus.NoLines -> "尚未添加线路"
            PanelStatus.Unconfigured -> "未配置行程"
            PanelStatus.ChooseTrip -> null
            PanelStatus.NoSnapshot -> when {
                panel.busy -> null
                failureLine != null -> "未获取到车次"
                else -> "尚未查询"
            }
            PanelStatus.Reading -> null
            PanelStatus.Disabled -> "自动查询已停用"
            PanelStatus.Ready -> when {
                snap != null && arrivals.isEmpty() -> noCarText(snap)
                snap == null && !panel.busy && failureLine != null -> "未获取到车次"
                snap == null && !panel.busy -> "尚未查询"
                else -> null
            }
        }
        val previousPrediction = ordered.isNotEmpty() && ordered.all { it.phase == ArrivalPhase.Expired }
        val statusLine = when {
            panel.busy -> BusStatusLine(
                text = progressLine ?: if (snap != null) "刷新中…" else "查询中…",
                ink = Ink.Secondary,
            )
            failure != null -> BusStatusLine(
                text = snap?.let { "${Fmt.pastLabel(it.queriedAt, now, zone)} 查询 · " }.orEmpty() + failure.headline,
                ink = failure.tone,
            )
            snap != null -> BusStatusLine(
                text = "${Fmt.pastLabel(snap.queriedAt, now, zone)} 查询",
                ink = if (previousPrediction) Ink.Amber else Ink.Secondary,
            )
            else -> BusStatusLine(text = "", ink = Ink.Secondary)
        }

        return BusDialogModel(
            status = panel.status,
            failure = failure,
            progressLine = progressLine,
            emptyLine = emptyLine,
            rows = ordered,
            statusLine = statusLine,
            showPlaceholder = panel.status == PanelStatus.Reading ||
                (panel.status == PanelStatus.NoSnapshot && panel.busy),
        )
    }

    /** 「已更新 1/3 · 183 查询中」：total 来自 LineProgress，pending 为仍在查的索引；失败索引单独计数。 */
    fun progressText(panel: BusPanel): String? {
        val p = panel.progress?.takeIf { it.total > 0 } ?: return null
        val pending = panel.pendingLines
        val failed = p.failedIndices.size
        return buildString {
            append("已更新 ").append(p.successfulCount).append('/').append(p.total)
            if (failed > 0) append(" · ").append(failed).append(" 条失败")
            if (pending.isNotEmpty() && panel.busy) append(" · ").append(pending.joinToString("、")).append(" 查询中")
        }
    }

    private fun failureHeadline(f: Failure, hasSnapshot: Boolean, zone: ZoneId): String {
        val time = Fmt.hhmm(f.at, zone)
        if (f.interrupted) return "上次查询中断 · $time"
        val action = if (hasSnapshot) "刷新失败" else "查询失败"
        val headline = f.kind?.let { "$action：${it.phrase}" } ?: action
        return "$headline · $time"
    }

    private fun noCarText(@Suppress("UNUSED_PARAMETER") snap: BusSnapshot): String = "暂无车次"

    fun quota(
        panel: QuotaPanel,
        now: Long,
        zone: ZoneId,
        showReceipt: Boolean,
    ): QuotaDialogModel {
        val noSnapshot = panel.status == PanelStatus.NoSnapshot
        val reading = panel.status == PanelStatus.Reading || (noSnapshot && panel.busy)
        val failure = panel.failure?.takeUnless { panel.busy }?.let { f ->
            val oldTime = panel.queriedAt?.let { Fmt.hhmm(it, zone) }
            if (!f.interrupted && f.kind == ErrorKind.AUTH) {
                val detail = if (oldTime == null) "请更新 Token" else "旧值 $oldTime · 请更新 Token"
                DialogFailure("登录已过期 · ${Fmt.hhmm(f.at, zone)}", listOf(detail), isAuthFailure = true)
            } else {
                DialogFailure(
                    headline = failureHeadline(f, oldTime != null, zone),
                    details = listOfNotNull(oldTime?.let { "显示 $it 的旧值" }),
                )
            }
        }
        val cards = if (noSnapshot) emptyList() else panel.cells.map { card(it, now, zone) }
        val queried = panel.queriedAt
        val receipt = if (panel.status == PanelStatus.Ready && cards.isNotEmpty() &&
            !panel.busy && queried != null && showReceipt
        ) {
            when {
                panel.providedCount == 0 -> QUOTA_NOT_PROVIDED
                panel.providedCount < panel.cells.size -> "已更新 ${panel.providedCount}/${panel.cells.size} 项"
                panel.changedCount > 0 -> "已更新 ${panel.changedCount} 项"
                else -> "数值未变"
            }
        } else null
        val showTimes = !reading
        val queryLine = queried?.takeIf { showTimes }?.let { "查询 ${Fmt.absoluteLabel(it, now, zone)}" }
        val upstreamLine = panel.observedAt?.takeIf { showTimes }?.let { "上游 ${Fmt.absoluteLabel(it, now, zone)}" }
        val allDisabled = if (panel.status == PanelStatus.Disabled) "尚未启用任何额度项" else null
        return QuotaDialogModel(
            status = panel.status,
            busy = panel.busy,
            failure = failure,
            cards = cards,
            receiptLine = receipt,
            queryLine = queryLine,
            upstreamLine = upstreamLine,
            emptyLine = when {
                panel.status == PanelStatus.Ready && cards.isEmpty() -> QUOTA_NOT_PROVIDED
                noSnapshot && !reading && failure?.isAuthFailure != true -> "暂无额度数据，点右上「刷新」查询"
                else -> null
            },
            allDisabledLine = allDisabled,
            reading = reading,
        )
    }

    fun card(cell: QuotaCell, now: Long, zone: ZoneId): QuotaCardModel {
        val row = cell.row
        val errorText = row?.error?.phrase
        val used = row?.usedPct?.takeIf { errorText == null }
        val valueText = used?.let { "${Fmt.pct(it)}%" }
        val missingLine = QUOTA_NOT_PROVIDED.takeIf { used == null && errorText == null }
        val resetLine = row?.takeIf { it.hasResetHint }?.resetAt?.let { Fmt.resetHint(it, now, zone) }
        val muted = cell.signal == Signal.Muted
        val ink = when {
            errorText != null -> Ink.Red
            muted || used == null -> Ink.Secondary
            else -> Ink.Primary
        }
        val usedPct = used?.let { Fmt.pct(it) }
        return QuotaCardModel(
            spec = cell.spec,
            valueText = valueText,
            errorText = errorText,
            missingLine = missingLine,
            ink = ink,
            valuePct = usedPct,
            elapsedFraction = cell.elapsedPercent?.let { it / 100f },
            resetLine = resetLine,
            fillArgb = when {
                usedPct == null -> null
                muted -> QuotaScale.MUTED_FILL
                else -> QuotaScale.usedFillColor(usedPct)
            },
            frameArgb = if (muted) null else cell.elapsedPercent?.let { QuotaScale.elapsedColor(it) },
            detailLine = detailLine(cell, now, zone),
        )
    }

    internal fun detailLine(cell: QuotaCell, now: Long, zone: ZoneId): String? {
        val parts = buildList {
            val observedAt = cell.row?.observedAt.takeUnless { cell.row?.error != null }
            if (observedAt != null) {
                add("上游 ${Fmt.absoluteLabel(observedAt, now, zone)}")
            }
            val resetAt = cell.row?.resetAt.takeUnless { cell.row?.error != null }
            if (resetAt != null) {
                val at = Fmt.absoluteLabel(resetAt, now, zone)
                add(if (resetAt <= now) "已于 $at 重置" else "重置 $at")
            }
            cell.spec.node.takeIf { it.isNotBlank() }?.let { node ->
                add(listOfNotNull("节点 $node", cell.spec.pool?.let { "池 $it" }).joinToString(Fmt.SEP))
            }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(Fmt.SEP)
    }
}
