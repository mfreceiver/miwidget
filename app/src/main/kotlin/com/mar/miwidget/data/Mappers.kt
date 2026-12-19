package com.mar.miwidget.data

import com.mar.miwidget.client.chelaile.BusEta
import com.mar.miwidget.client.chelaile.ChelaileDigest
import com.mar.miwidget.client.chelaile.ChelaileException
import com.mar.miwidget.client.chelaile.LineRealtime
import com.mar.miwidget.client.quota.AuthExpiredException
import com.mar.miwidget.client.quota.QuotaException
import com.mar.miwidget.client.quota.QuotaItem as CoreQuotaItem
import com.mar.miwidget.client.quota.QuotaSnapshot as CoreQuotaSnapshot
import com.mar.miwidget.client.quota.QuotaTimeoutException

// core ↔ ui 模型映射（UI设计-4x2 §13.2 Mappers）：client 数据类 → 已消化 UI 模型。
// 单向、纯函数；批次 1 的 work 层编排调用这里组装 UiState。

/** core 单项 → UI 单项，字段名对齐；NO_DATA → 读数全空（`usedPct = null`，不算失败）。 */
fun CoreQuotaItem.toUi(): QuotaItemRow = QuotaItemRow(
    key = QuotaItemKey(key.node, key.pool, key.window),
    nodeDisplayName = nodeDisplayName,
    poolDisplayName = poolDisplayName,
    usedPct = usedPercent,
    windowStartedAt = windowStartedAt,
    resetAt = resetsAt,
    stale = stale,
    observedAt = observedAt,
)

/** core 快照 → UI 快照；[now] 为组装时刻（queriedAt，epoch ms）。顺序 = 上游发现顺序，名称不在这里。 */
fun CoreQuotaSnapshot.toUi(now: Long): QuotaSnapshot = QuotaSnapshot(
    queriedAt = now,
    observedAt = observedEpochSeconds?.times(1000L),
    items = items.map { it.toUi() },
    itemObservedKnown = true,
)

/**
 * 车辆 Eta → 表格一行（§5.2）。[line] 为线路短名；`arrivalTime == -1` 表示缺失 → null，
 * 展示时回落 [BusRow.displayTime]。
 */
fun BusEta.toRow(line: String): BusRow = BusRow(
    line = line,
    travelTimeSec = travelTime,
    arrivalTime = arrivalTime.takeIf { it >= 0 },
    displayTime = displayTime,
    busId = busId,
    stopsAway = stopsAway,
)

/** 额度拉取异常 → [UiError]（§4.1）。网络 IO 类异常 → NET；其余未知异常由调用方兜底为 NET。 */
fun quotaError(e: Exception, now: Long): UiError = when (e) {
    is AuthExpiredException -> UiError(Target.QUOTA, ErrorKind.AUTH, now)
    is QuotaTimeoutException -> UiError(Target.QUOTA, ErrorKind.TIMEOUT, now)
    is java.io.IOException -> UiError(Target.QUOTA, ErrorKind.NET, now)
    is com.mar.miwidget.client.quota.QuotaConfigException -> UiError(Target.QUOTA, ErrorKind.CONFIG, now)
    // 域名解析 / TLS / 连接失败（QuotaClient 把底层 IO 错误包进 QuotaException）归网络类，而非「接口异常」
    is QuotaException ->
        if (e.cause is java.io.IOException) UiError(Target.QUOTA, ErrorKind.NET, now)
        else UiError(Target.QUOTA, ErrorKind.API_CODE, now)
    else -> UiError(Target.QUOTA, ErrorKind.NET, now)
}

/** 公交拉取异常 → [UiError]。ChelaileException（HTTP/上游 code）→ API_CODE；IO → NET。 */
fun busError(e: Exception, now: Long): UiError = UiError(Target.BUS, busErrorKind(e), now)

/** 公交单线异常 → 失败归类（failedLines.kind 与整体 lastError 同一套）。 */
fun busErrorKind(e: Exception): ErrorKind = when (e) {
    is java.io.InterruptedIOException -> ErrorKind.TIMEOUT
    is ChelaileException -> ErrorKind.API_CODE
    is java.io.IOException -> ErrorKind.NET
    else -> ErrorKind.NET
}

/** 一条线路结果的三分类：rows（全部有效车次）/ noCar / failed(kind)。 */
private data class LineClass(
    val rows: List<BusRow>,
    val noCar: Boolean,
    val failed: ErrorKind?,
)

/**
 * 一条线路的查询结果 → 表格行 / 无车 / 失败 三分类（消化，§5.2）。
 * 不再有时窗：全部 `travelTime >= 0` 的班次都进 rows；失败线路进 failedLines（既不算有车也不算无车）。
 * 弹窗/2×1 需要全部车次（同线多辆），因此这里返回全部 entry。
 */
private fun classify(line: BusLineCfg, result: Result<LineRealtime>): LineClass {
    val rt = result.getOrNull()
        ?: return LineClass(emptyList(), false, busErrorKind(result.exceptionOrNull() as? Exception ?: IllegalStateException()))
    val entries = ChelaileDigest.allEntries(line.line, rt)
    if (entries.isEmpty()) return LineClass(emptyList(), true, null) // 无预测 = 无车
    return LineClass(
        rows = entries.map { entry ->
            BusRow(
                line = line.line,
                travelTimeSec = entry.travelTimeSeconds,
                arrivalTime = entry.arrivalTimeMs.takeIf { it >= 0 },
                displayTime = entry.displayTime,
                stationShort = line.stationShort,
                busId = entry.busId,
                stopsAway = entry.stopsAway,
            )
        },
        noCar = false,
        failed = null,
    )
}

/**
 * 一个行程全部线路的查询结果 → BusSnapshot（rows 升序、noCarLines、failedLines）。
 * [start] 为该次时段起点（正常时段 = slot.start；手动选定 = focus.start）。
 */
fun busSnapshot(
    cfg: BusPeriodCfg,
    results: List<Pair<BusLineCfg, Result<LineRealtime>>>,
    start: Long,
    now: Long,
): BusSnapshot {
    val rows = mutableListOf<BusRow>()
    val noCar = mutableListOf<String>()
    val failed = mutableListOf<FailedLine>()
    for ((line, result) in results) {
        val c = classify(line, result)
        rows += c.rows
        if (c.noCar) noCar += line.line
        c.failed?.let { failed += FailedLine(line.line, it) }
    }
    return BusSnapshot(
        period = cfg.period,
        periodStart = start,
        queriedAt = now,
        station = cfg.station,
        rows = rows.sortedBy { it.travelTimeSec },
        noCarLines = noCar,
        failedLines = failed,
    )
}

/**
 * 2×1 面板用：每线只保留最早一辆（多 entry 收敛为旧行为），升序。
 * 2×1/弹窗用全量 [BusSnapshot.rows]，不走这里。
 */
fun BusSnapshot.panelRows(): List<BusRow> {
    val predictedAt: (BusRow) -> Long = { it.arrivalTime ?: queriedAt + it.travelTimeSec * 1_000L }
    return rows.groupBy { it.lineIndex to it.line }.values.map { it.minBy(predictedAt) }.sortedBy(predictedAt)
}

/** Indexed by the immutable configuration of one attempt. */
internal class BusBatch(private val config: BusPeriodCfg, private val start: Long) {
    private val results = arrayOfNulls<LineClass>(config.lines.size)

    fun record(index: Int, result: Result<LineRealtime>, now: Long) {
        val line = classify(config.lines[index], result)
        results[index] = line.copy(
            rows = line.rows.map {
                it.copy(arrivalTime = it.arrivalTime ?: now + it.travelTimeSec * 1_000L, lineIndex = index)
            },
        )
    }

    fun snapshot(now: Long): BusSnapshot {
        val pending = results.indices.filter { results[it] == null }
        val failed = results.indices.filter { results[it]?.failed != null }
        return BusSnapshot(
            period = config.period,
            periodStart = start,
            queriedAt = now,
            station = config.station,
            rows = results.filterNotNull().flatMap { it.rows }.sortedBy { it.arrivalTime },
            noCarLines = results.indices.filter { results[it]?.noCar == true }.map { config.lines[it].line },
            failedLines = failed.map { FailedLine(config.lines[it].line, checkNotNull(results[it]?.failed)) },
            progress = LineProgress(results.size, pending, failed),
        )
    }
}

/**
 * 以本次响应为准（缺席项不保留，直接消失），只补上与 [previous] 相比读数发生变化的项 id
 * （按 [QuotaItemKey.id] 对账；读数为空的项不算变化）。
 */
internal fun QuotaSnapshot.withChangedIds(previous: QuotaSnapshot?): QuotaSnapshot {
    val history = previous?.items.orEmpty().associateBy { it.key.id }
    val changed = items.mapNotNull { item ->
        val used = item.usedPct ?: return@mapNotNull null
        item.key.id.takeIf { history[it]?.usedPct != used }
    }
    return copy(changedIds = changed)
}
