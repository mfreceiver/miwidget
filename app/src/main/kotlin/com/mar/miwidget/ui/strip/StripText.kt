package com.mar.miwidget.ui.strip

import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import com.mar.miwidget.data.BusRow
import com.mar.miwidget.data.BusSnapshot
import com.mar.miwidget.data.DetailContract
import com.mar.miwidget.data.ErrorKind
import com.mar.miwidget.data.Failure
import com.mar.miwidget.data.OpenIntent
import com.mar.miwidget.data.PanelStatus
import com.mar.miwidget.data.QuotaPanel
import com.mar.miwidget.data.ResourceKey
import com.mar.miwidget.data.Target
import com.mar.miwidget.ui.Fmt
import com.mar.miwidget.ui.QUOTA_NOT_PROVIDED
import com.mar.miwidget.ui.Tone
import java.time.ZoneId
import kotlin.math.roundToInt

private val TargetKey = ActionParameters.Key<String>(DetailContract.EXTRA_TARGET)
private val NoAutofetchKey = ActionParameters.Key<Boolean>(DetailContract.EXTRA_NO_AUTOFETCH)
private val OpenIntentKey = ActionParameters.Key<String>(DetailContract.EXTRA_OPEN_INTENT)
private val TripIdKey = ActionParameters.Key<String>(DetailContract.EXTRA_TRIP_ID)
private val SlotStartKey = ActionParameters.Key<Long>(DetailContract.EXTRA_SLOT_START)
private val TripRevisionKey = ActionParameters.Key<Long>(DetailContract.EXTRA_TRIP_REVISION)

internal data class WidgetDetail(
    val target: Target,
    val intent: OpenIntent = OpenIntent.OpenIfStale,
    val busy: Boolean = false,
    val trip: ResourceKey.Bus? = null,
) {
    val description: String
        get() = if (busy) "查询中，打开详情（${target.label}）" else "打开${target.label}详情"

    fun parameters(): ActionParameters {
        val parameters = buildList<ActionParameters.Pair<out Any>> {
            add(TargetKey to target.name)
            add(OpenIntentKey to intent.name)
            if (intent == OpenIntent.OpenOnly) add(NoAutofetchKey to true)
            trip?.let {
                add(TripIdKey to it.tripId)
                add(SlotStartKey to it.slotStart)
                add(TripRevisionKey to it.revision)
            }
        }
        return actionParametersOf(*parameters.toTypedArray())
    }
}

internal data class QuotaStatusText(val text: String, val tone: Tone = Tone.SEC, val shortText: String = text)

internal data class QuotaEmptyText(val title: String?, val hint: String? = null) {
    val description: String get() = listOfNotNull(title, hint).joinToString(Fmt.SEP)
}

/**
 * 4×1 条带纯文本函数（v2 §4）：全部纯函数、无 Android 依赖，可 JVM 单测。
 * 公交主行 = 窗口内全部车次全局按到站时间排序（同线多辆交错），超出档容量截断折「+K」。
 */
object StripText {

    internal fun busOpenOnly(busy: Boolean, displayed: ResourceKey.Bus? = null) =
        WidgetDetail(Target.BUS, OpenIntent.OpenOnly, busy, trip = displayed)

    internal fun quotaEmpty(panel: QuotaPanel): QuotaEmptyText = when (panel.status) {
        PanelStatus.Reading -> QuotaEmptyText("读取额度中…")
        PanelStatus.Ready -> QuotaEmptyText(QUOTA_NOT_PROVIDED.takeIf { panel.cells.isEmpty() })
        PanelStatus.ChooseTrip, PanelStatus.NoTrips, PanelStatus.NoLines, PanelStatus.NoSnapshot -> QuotaEmptyText(
            when {
                panel.busy -> null
                panel.failure != null -> "暂无额度读数"
                else -> "点此查询额度"
            },
        )
        PanelStatus.Disabled -> QuotaEmptyText("尚未启用额度项", "管理显示项")
        PanelStatus.Unconfigured -> QuotaEmptyText("额度未配置", "点此设置")
    }

    internal fun failureReason(failure: Failure): String =
        if (failure.interrupted) "上次查询中断" else failure.kind?.short ?: "原因未知"

    internal fun quotaPanelStatus(panel: QuotaPanel, now: Long): QuotaStatusText? {
        if (panel.busy) return QuotaStatusText("正在刷新", shortText = "刷新中")
        val hasValues = panel.providedCount > 0
        panel.failure?.let { failure ->
            return when {
                failure.interrupted -> QuotaStatusText(
                    if (hasValues) "上次中断 · 仍显旧值" else "上次查询中断",
                    Tone.AMBER, "失败",
                )
                failure.kind == ErrorKind.AUTH -> QuotaStatusText("登录过期", Tone.RED)
                hasValues -> QuotaStatusText("刷新失败 · 仍显旧值", Tone.AMBER, "失败")
                else -> QuotaStatusText(
                    "刷新失败 · ${failureReason(failure)}", Tone.AMBER, "失败",
                )
            }
        }
        val queriedAt = panel.queriedAt ?: return null
        return if (panel.status == PanelStatus.Ready && hasValues && panel.ageStale) {
            QuotaStatusText(Fmt.queryAge(queriedAt, now), shortText = "旧值")
        } else null
    }

    /** 单班车次段：`B8 5分` / `B8 进站`。 */
    fun entryText(line: String, minutes: Int): String = "$line ${Fmt.waitLabel(minutes)}"

    /**
     * 主行文本与被截掉的车次数。rows 需已全局升序（[BusSnapshot.rows] 即是）；
     * [capacity] = 档位条数（[StripTier.entries]）。无车返回 null。
     */
    fun busMain(rows: List<Pair<String, Int>>, capacity: Int): Pair<String, Int>? {
        if (rows.isEmpty()) return null
        val take = rows.take(capacity)
        val more = rows.size - take.size
        var text = take.joinToString(Fmt.SEP) { (line, m) -> entryText(line, m) }
        if (more > 0) text += " +$more"
        return text to more
    }

    /** 快照 → (line, minutes) 全量列表（分钟按查询时刻静态计算，渲染期不再走网络）。 */
    fun busEntries(snap: BusSnapshot): List<Pair<String, Int>> =
        snap.rows.map { it.line to Fmt.waitMinutes(it.travelTimeSec) }

    /** 副行：`上班 · 3站 · 07:25 查询`。 */
    fun busSub(snap: BusSnapshot, zone: ZoneId): String =
        "${snap.period.label}${Fmt.SEP}${snap.station}${Fmt.SEP}${Fmt.hhmm(snap.queriedAt, zone)} 查询"

    /** 无车主行：没有时窗，统一兜底文案。 */
    fun noCarText(@Suppress("UNUSED_PARAMETER") snap: BusSnapshot): String = "暂无车次"

    /** 失败线短句：`183路 查询失败`（面板只报名，原因留给弹窗）。 */
    fun failedShort(snap: BusSnapshot): String? =
        snap.failedLines.takeIf { it.isNotEmpty() }
            ?.joinToString("、") { it.line }?.let { "$it 查询失败" }

    /** 额度右下格：`查询时间 12:30`（名称在前、时刻在后）。 */
    fun quotaSub(queriedAt: Long, zone: ZoneId): String = "查询时间 ${Fmt.hhmm(queriedAt, zone)}"

    /**
     * 弹窗/条带共用的 30s tick 重算：按 [arrivalTime]（毫秒）重算剩余分钟；
     * arrivalTime 缺失时按查询时刻的 travelTimeSec 减去流逝时间兜底，负数折 0（进站）。
     */
    fun rowMinutes(row: BusRow, now: Long, queriedAt: Long): Int {
        row.arrivalTime?.let { at ->
            if (at > 0) return ((at - now) / 60_000.0).roundToInt()
        }
        val elapsedSec = ((now - queriedAt) / 1000L).coerceAtLeast(0)
        return Fmt.waitMinutes((row.travelTimeSec - elapsedSec).toInt().coerceAtLeast(0))
    }
}
