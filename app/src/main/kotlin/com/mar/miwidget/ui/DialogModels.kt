package com.mar.miwidget.ui

import com.mar.miwidget.data.ArrivalPhase
import com.mar.miwidget.data.PanelStatus
import com.mar.miwidget.data.QuotaItemSpec
import com.mar.miwidget.data.Signal

internal const val QUOTA_NOT_PROVIDED = "本次未提供"

/** 画面用色语义（与 Palette 现有色义一一对应：红=紧急/严重，蓝=远，琥珀=提醒/预警，灰=次要/陈旧）。 */
enum class Ink { Primary, Secondary, Red, Blue, Amber }

/** 到站行：projection 的 `Arrival` + 格式化后的文本。 */
data class ArrivalLine(
    val line: String,
    val predictedAt: Long,
    val minutes: Int,
    val phase: ArrivalPhase,
    val signal: Signal,
    val label: String,
    val accessibilityLabel: String,
    val ink: Ink,
    val arrivalClock: String?,
    val stationShort: String?,
    /** 车辆标识（上游 busId）；null = 本次结果没有车辆明细，这一行不能按车关注。 */
    val busId: String? = null,
    /** 所在线路在行程配置里的序号；null = 非批量结果，按车关注退化为按线路名匹配。 */
    val lineIndex: Int? = null,
    /** 距等车站还有几站；null = 未知。 */
    val stopsAway: Int? = null,
)

/** 公交弹窗正文模型（只按到站时间排序）。 */
data class BusDialogModel(
    val status: PanelStatus,
    /** 整体失败与逐线失败的说明；null = 无失败。 */
    val failure: DialogFailure?,
    /** 「已更新 1/3 · 183 查询中」；null = 无逐线进度。 */
    val progressLine: String?,
    /** 无车/空态行；null = 有车。 */
    val emptyLine: String?,
    val rows: List<ArrivalLine>,
    /** 窗口底部固定状态行（恒存在：刷新进度 / 失败原因 / 查询时刻，或空串占位）。 */
    val statusLine: BusStatusLine,
    val showPlaceholder: Boolean,
) {
    /** 有车次时显示表头。 */
    val showHeader: Boolean get() = rows.isNotEmpty()
}

/** 公交弹窗底部状态行：同一时刻只出一条文案，保证窗口高度不因加载状态变化。 */
data class BusStatusLine(val text: String, val ink: Ink)

/** 整体失败与逐线／旧值说明共用一个横幅。 */
data class DialogFailure(
    val headline: String,
    val details: List<String> = emptyList(),
    val isAuthFailure: Boolean = false,
) {
    val tone: Ink get() = if (isAuthFailure) Ink.Red else Ink.Amber
}

/** 公交行程卡片的状态及点击语义。 */
internal data class TripCardText(
    val stateDescription: String,
    val actionLabel: String,
)

/**
 * 额度卡片 = miscreen 式的「格」（名称来自 [QuotaItemSpec]：基名 + 窗口，已由 QuotaNaming 解析）。
 */
data class QuotaCardModel(
    val spec: QuotaItemSpec,
    /** 主读数：「43%」；从未提供或出错 → null。 */
    val valueText: String?,
    /** 错误短语（TIMEOUT/AUTH/FAILED）；null = 正常或无读数。 */
    val errorText: String?,
    /** 无读数说明：「本次未提供」；null = 有读数或出错。 */
    val missingLine: String?,
    val ink: Ink,
    val valuePct: Int? = null,
    /** 刻线位置 0..1 = 时间已过比例；null = 不画刻线、外框转灰。 */
    val elapsedFraction: Float?,
    val resetLine: String?,
    val fillArgb: Int?,
    val frameArgb: Int?,
    val detailLine: String? = null,
)

/** 额度弹窗正文模型。 */
data class QuotaDialogModel(
    val status: PanelStatus,
    val busy: Boolean,
    val failure: DialogFailure?,
    val cards: List<QuotaCardModel>,
    val receiptLine: String?,
    val queryLine: String?,
    val upstreamLine: String?,
    val emptyLine: String?,
    val allDisabledLine: String?,
    val reading: Boolean,
)
