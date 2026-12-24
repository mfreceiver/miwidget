package com.mar.miwidget.work

import com.mar.miwidget.client.chelaile.ChelaileDigest
import com.mar.miwidget.client.chelaile.LineRealtime
import com.mar.miwidget.config.BusTrackingPrefs
import com.mar.miwidget.config.BusTrackingSettings
import com.mar.miwidget.config.TripConfig
import com.mar.miwidget.data.BusConfig
import com.mar.miwidget.data.BusLineCfg
import com.mar.miwidget.data.BusPeriodCfg
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** 到站通知在底层执行器提交成功后立即置位的回执元素，消除跨执行器返回切线程期间的超时竞态。 */
internal class ArrivalReceipt(val markSubmitted: () -> Unit) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ArrivalReceipt>
}

/**
 * 公交关注核心引擎（纯 JVM，无 Android 依赖）：区间判定、会话状态机与事件串行派发。
 *
 * - 可写状态严格归属于 [BusTrackingController]；[BusTrackingStore] 对外仅暴露只读 [StateFlow]。
 * - 所有副作用（通知、停服）从控制锁内剥离为带会话代号 `token` 与顺序号的 [TrackingEvent]，
 *   在锁外由单一消费者按序执行；会话被替换、停止、超时或销毁时，旧会话的在途或迟到事件自动失效。
 * - 命中通知返回 [NotifyResult]：系统受理后结束关注；权限/渠道被关则立即停服并记录提示原因供弹窗引导；
 *   仅临时投递失败且权限正常时保留会话按原间隔重试（仍受 30 分钟上限约束）。
 */

enum class TrackingPhase { IDLE, TRACKING, ERROR }

/**
 * 一条命中：线路显示名 + 预计分钟（0 = 进站）+ 站点短名。
 * 按车会话额外带车辆标识 [busId] 与距候车站站数 [stopsAway]（0 = 下一站就是候车站）；整行程会话两者为 null。
 */
data class TrackingHit(
    val line: String,
    val minutes: Int,
    val stationShort: String? = null,
    val busId: String? = null,
    val stopsAway: Int? = null,
)

/** 按车关注的一辆标记车：[line] 为线路显示名，[lineIndex] 为其在行程线路列表里的下标（旧快照可能缺失）。 */
data class TrackedBus(
    val line: String,
    val busId: String,
    val lineIndex: Int? = null,
)

/** 标记车在一轮查询里的状态。 */
enum class TrackedBusStatus { APPROACHING, PASSED, MISSING }

/** 标记车的最新状态；[missingRounds] 为连续查不到的轮数（达到 [BUS_MISSING_ROUNDS] 视为失联）。 */
data class BusWatch(
    val status: TrackedBusStatus,
    val stopsAway: Int? = null,
    val minutes: Int? = null,
    val missingRounds: Int = 0,
) {
    /** 已过站或连续查不到：不会再提醒，只在关注栏标注。 */
    val gone: Boolean
        get() = status == TrackedBusStatus.PASSED ||
            (status == TrackedBusStatus.MISSING && missingRounds >= BUS_MISSING_ROUNDS)
}

/** 关注栏 / 常驻通知里的单车摘要：按车会话每辆标记车一条，整行程会话每条线路最近的一辆一条。 */
data class WatchBus(
    val line: String,
    val busId: String? = null,
    val minutes: Int? = null,
    val stopsAway: Int? = null,
    val status: TrackedBusStatus? = null,
    /** 该车（按车会话）或该车所在线路（整行程会话）本轮查询失败：与「查到了但暂无车」区分。 */
    val failed: Boolean = false,
)

/** 按车会话最多同时标记的车辆数。 */
const val MAX_TRACKED_BUSES = 3

/** 标记车连续这么多轮在响应里查不到即视为失联。 */
const val BUS_MISSING_ROUNDS = 2

/** 因系统通知权限或渠道被关而终止命中关注时保留给弹窗的只读提示。 */
data class TrackingStopNotice(
    val tripId: String?,
    val tripName: String,
    val hits: List<TrackingHit>,
    val message: String,
    val at: Long,
)

/**
 * 关注会话的进程内快照（[BusTrackingStore] 持有，弹窗 / 通知都读它）。
 */
data class TrackingState(
    val phase: TrackingPhase = TrackingPhase.IDLE,
    val tripId: String? = null,
    val tripName: String = "",
    val tripRevision: Long = 0,
    val minMinutes: Int = BusTrackingSettings.DEFAULT_MIN_MINUTES,
    val maxMinutes: Int = BusTrackingSettings.DEFAULT_MAX_MINUTES,
    val intervalMinutes: Int = BusTrackingSettings.DEFAULT_INTERVAL_MINUTES,
    val startedAt: Long = 0,
    val lastCheckedAt: Long = 0,
    val consecutiveFailures: Int = 0,
    val errorAlertSent: Boolean = false,
    /** 按车关注：被标记的车辆；空列表 = 整行程关注。 */
    val trackedBuses: List<TrackedBus> = emptyList(),
    /**
     * 最近一轮起查的墙钟时刻（关注栏显示「HH:mm 更新」、常驻通知用系统时间戳显示）。
     * 0 = 还没有任何一轮结果：首轮未回来，或按车会话首轮起就持续全线失败（按车全线失败轮不推进）。
     */
    val polledAt: Long = 0,
    /** 按车会话中每辆标记车的最新状态（busId → 状态）；整行程会话恒为空。 */
    val busStatuses: Map<String, BusWatch> = emptyMap(),
    /** 最近一轮各车摘要（见 [WatchBus]）；首轮查询完成前为空。 */
    val watch: List<WatchBus> = emptyList(),
) {
    val isActive: Boolean get() = phase != TrackingPhase.IDLE && tripId != null

    /** 是否为按车会话（只提醒被标记的车辆）。 */
    val isByBus: Boolean get() = trackedBuses.isNotEmpty()
}

/** 一轮查询的判定结果。 */
sealed interface RoundOutcome {
    /** 至少一条 eta 落在区间内（按分钟、线路名升序）。 */
    data class Hit(val hits: List<TrackingHit>) : RoundOutcome

    /** 有线路查成功但没命中；[nearestMinutes] 为全部成功 eta 中最小的分钟数（无有效 eta 时为 null）。 */
    data class NoHit(val nearestMinutes: Int?) : RoundOutcome

    /** 全线均失败。 */
    data object AllFailed : RoundOutcome
}

/** 从单条线路响应采集 `(allMinutes, hits)`，供 [evaluateTrackingRound] 与流式早停复用。 */
private fun collectLineData(
    line: BusLineCfg,
    realtime: LineRealtime,
    minMinutes: Int,
    maxMinutes: Int,
    allMinutesOut: MutableList<Int>? = null,
    hitsOut: MutableList<TrackingHit>,
) {
    for (eta in realtime.etas) {
        if (eta.travelTime < 0) continue
        val minutes = ChelaileDigest.waitMinutes(eta.travelTime)
        allMinutesOut?.add(minutes)
        if (minutes in minMinutes..maxMinutes) {
            hitsOut += TrackingHit(line.line, minutes, line.stationShort)
        }
    }
}

/**
 * 纯函数：把一轮「线路 → 结果」判定为 [RoundOutcome]。
 */
fun evaluateTrackingRound(
    lines: List<BusLineCfg>,
    results: List<Result<LineRealtime>>,
    minMinutes: Int,
    maxMinutes: Int,
): RoundOutcome {
    if (results.none { it.isSuccess }) return RoundOutcome.AllFailed
    val allMinutes = ArrayList<Int>()
    val hits = ArrayList<TrackingHit>()
    for (index in results.indices) {
        val line = lines.getOrNull(index) ?: continue
        val realtime = results[index].getOrNull() ?: continue
        collectLineData(line, realtime, minMinutes, maxMinutes, allMinutes, hits)
    }
    if (hits.isNotEmpty()) return RoundOutcome.Hit(hits.sortedWith(compareBy({ it.minutes }, { it.line })))
    return RoundOutcome.NoHit(allMinutes.minOrNull())
}

/** 该会话此刻是否应因这个分钟数提醒：整行程会话看 [minMinutes]..[maxMinutes]，按车会话只看上限。 */
internal fun TrackingState.acceptsHit(minutes: Int): Boolean =
    if (isByBus) minutes <= maxMinutes else minutes in minMinutes..maxMinutes

private fun TrackingState.acceptedHits(hits: List<TrackingHit>): List<TrackingHit> = hits.filter { acceptsHit(it.minutes) }

/**
 * 标记车在行程线路列表里的下标：带 [TrackedBus.lineIndex] 时必须与该下标的线路名一致（行程被改过即失配，返回 null），
 * 否则取同名线路的第一条——同名不同站的线路只认一条，避免同一辆车的状态被后一条覆盖。
 */
internal fun trackedLineIndex(cfg: BusPeriodCfg, bus: TrackedBus): Int? {
    val index = bus.lineIndex
    if (index != null) return index.takeIf { cfg.lines.getOrNull(it)?.line == bus.line }
    return cfg.lines.indexOfFirst { it.line == bus.line }.takeIf { it >= 0 }
}

/** 标记车所在的线路（去重，保持行程配置顺序）：按车会话只查这些线路；失配（不在行程线路上）的标记车不占线路。 */
internal fun trackedLines(cfg: BusPeriodCfg, tracked: List<TrackedBus>): List<Pair<Int, BusLineCfg>> =
    tracked.mapNotNull { trackedLineIndex(cfg, it) }
        .distinct()
        .sorted()
        .mapNotNull { index -> cfg.lines.getOrNull(index)?.let { index to it } }

/** 按车会话一轮的判定结果。 */
data class BusRoundEval(
    /** 命中的标记车（按分钟、线路名升序）。 */
    val hits: List<TrackingHit>,
    /** 每辆标记车的最新状态（含本轮未刷新、沿用上一轮的）。 */
    val statuses: Map<String, BusWatch>,
    /** 被查线路本轮全部失败。 */
    val allFailed: Boolean,
    /** 所在线路本轮查询失败的标记车：摘要写「查询失败」，不拿上一轮的位置冒充本轮结果。 */
    val failed: Set<String> = emptySet(),
)

/**
 * 纯函数：按车会话一轮「标记车 → 状态」判定。[results] 与 [trackedLines] 一一对应。
 * - 命中 = 标记车分钟数 ≤ [maxMinutes]：低于下限的车即将进站，同样提醒，避免轮询间隔跨过整个区间而漏报；
 * - 车辆出现在上游过站列表里 → [TrackedBusStatus.PASSED]；本轮响应里找不到 → [TrackedBusStatus.MISSING]（累加连续轮数）；
 * - 线路查询失败时该车沿用上一轮状态，不计入「查不到」，但记入 [BusRoundEval.failed]；
 * - 标记车不在行程任何一条线路上（行程被改过的旧快照）→ 按「查不到」计轮：连续 [BUS_MISSING_ROUNDS] 轮即结束，不会空转到超时。
 */
fun evaluateBusRound(
    cfg: BusPeriodCfg,
    tracked: List<TrackedBus>,
    results: List<Result<LineRealtime>>,
    maxMinutes: Int,
    previous: Map<String, BusWatch> = emptyMap(),
): BusRoundEval {
    val lines = trackedLines(cfg, tracked)
    check(results.size == lines.size) { "results (${results.size}) must pair with tracked lines (${lines.size})" }
    val lineOf = tracked.associate { it.busId to trackedLineIndex(cfg, it) }
    val hits = ArrayList<TrackingHit>()
    val statuses = LinkedHashMap<String, BusWatch>()
    val failed = HashSet<String>()
    val allFailed = results.isNotEmpty() && results.all { it.isFailure }
    for ((i, result) in results.withIndex()) {
        val (cfgIndex, line) = lines[i]
        val busesHere = tracked.filter { lineOf[it.busId] == cfgIndex }
        if (result.isFailure) {
            failed += busesHere.map { it.busId }
            continue
        }
        val realtime = result.getOrThrow()
        for (bus in busesHere) {
            if (bus.busId in realtime.passedBuses) {
                statuses[bus.busId] = BusWatch(TrackedBusStatus.PASSED, stopsAway = 0)
                continue
            }
            val eta = realtime.etas.firstOrNull { it.busId == bus.busId }
            if (eta == null || eta.travelTime < 0) {
                val missed = previous[bus.busId]?.takeIf { it.status == TrackedBusStatus.MISSING }?.missingRounds ?: 0
                statuses[bus.busId] = BusWatch(TrackedBusStatus.MISSING, missingRounds = missed + 1)
                continue
            }
            val minutes = ChelaileDigest.waitMinutes(eta.travelTime)
            statuses[bus.busId] = BusWatch(TrackedBusStatus.APPROACHING, stopsAway = eta.stopsAway, minutes = minutes)
            if (minutes <= maxMinutes) {
                hits += TrackingHit(line.line, minutes, line.stationShort, bus.busId, eta.stopsAway)
            }
        }
    }
    for (bus in tracked) {
        if (bus.busId in statuses) continue
        if (lineOf[bus.busId] == null) {
            val missed = previous[bus.busId]?.takeIf { it.status == TrackedBusStatus.MISSING }?.missingRounds ?: 0
            statuses[bus.busId] = BusWatch(TrackedBusStatus.MISSING, missingRounds = missed + 1)
        } else {
            previous[bus.busId]?.let { statuses[bus.busId] = it }
        }
    }
    return BusRoundEval(
        hits = hits.sortedWith(compareBy({ it.minutes }, { it.line })),
        statuses = statuses,
        allFailed = allFailed,
        failed = failed,
    )
}

/** 整行程会话的各车摘要：每条线路取最近的一辆；线路失败标注 [WatchBus.failed]，无车时只有线路名。 */
internal fun wholeTripWatch(lines: List<BusLineCfg>, results: List<Result<LineRealtime>>): List<WatchBus> =
    watchFrom(lines, results.map { it })

/** 早停轮次的摘要：只收已返回的线路，未返回（被取消的慢线）不进 watch —— 不能让它们冒充「查询失败」或「暂无车」。 */
internal fun earlyStopWatch(lines: List<BusLineCfg>, collected: List<Result<LineRealtime>?>): List<WatchBus> =
    watchFrom(lines, collected)

/** 整行程各线摘要：每条线路一条（顺序与配置一致）；[results] 为 null 的线路跳过。 */
private fun watchFrom(lines: List<BusLineCfg>, results: List<Result<LineRealtime>?>): List<WatchBus> =
    lines.mapIndexedNotNull { index, line ->
        val result = results.getOrNull(index) ?: return@mapIndexedNotNull null
        val nearest = result.getOrNull()
            ?.etas?.filter { it.travelTime >= 0 }?.minByOrNull { it.travelTime }
        WatchBus(
            line = line.line,
            busId = nearest?.busId,
            minutes = nearest?.let { ChelaileDigest.waitMinutes(it.travelTime) },
            stopsAway = nearest?.stopsAway,
            failed = result.isFailure,
        )
    }

/** 按车会话的各车摘要：每辆标记车一条，按标记顺序；本轮线路查询失败的车标 [WatchBus.failed]。 */
internal fun byBusWatch(tracked: List<TrackedBus>, statuses: Map<String, BusWatch>, failed: Set<String> = emptySet()): List<WatchBus> =
    tracked.map { bus ->
        val watch = statuses[bus.busId]
        WatchBus(bus.line, bus.busId, watch?.minutes, watch?.stopsAway, watch?.status, failed = bus.busId in failed)
    }

/**
 * 关注状态的只读进程视图：UI 只读 [state] 与 [notice]，可写更新仅限包内 [BusTrackingController] 驱动。
 */
object BusTrackingStore {
    private val _state = MutableStateFlow(TrackingState())
    val state: StateFlow<TrackingState> = _state.asStateFlow()

    private val _notice = MutableStateFlow<TrackingStopNotice?>(null)
    val notice: StateFlow<TrackingStopNotice?> = _notice.asStateFlow()

    internal fun publish(state: TrackingState) {
        _state.value = state
    }

    internal fun reset() {
        _state.value = TrackingState()
    }

    internal fun setNotice(notice: TrackingStopNotice?) {
        _notice.value = notice
    }

    fun dismissNotice() {
        _notice.value = null
    }
}

/**
 * 挂起式通知适配器：除 [onEndedSilently] 外都在控制器锁外由事件执行器按序调用。
 * [onEndedSilently] 由会话协程在**会话结束之前**直接等待：此时会话仍是活动会话，服务层的停服判定不会抢先销毁实例。
 */
interface BusTrackingNotifier {
    suspend fun onStateChanged(state: TrackingState): NotifyResult = NotifyResult.Submitted
    suspend fun onArrival(state: TrackingState, hits: List<TrackingHit>): NotifyResult = NotifyResult.Submitted
    suspend fun onError(state: TrackingState): NotifyResult = NotifyResult.Submitted
    suspend fun onErrorCleared() {}
    suspend fun onStopped(last: TrackingState, reason: String) {}

    /**
     * 按车会话静默收尾（标记车全部过站 / 失联）：会话尚未结束时调用，实现方应在返回前完成投递。
     * 返回后会话立即以 [BusTrackingController.STOP_ALL_BUSES_GONE] 结束；投递抛错或超时都不影响结束。
     */
    suspend fun onEndedSilently(state: TrackingState) {}
}

/** 兼容同步回调接口（由测试替身与现有调用方实现）。 */
interface BusTrackingListener {
    fun onStateChanged(state: TrackingState)
    fun onArrival(state: TrackingState, hits: List<TrackingHit>)
    fun onError(state: TrackingState)
    fun onErrorCleared()
    fun onStopped(last: TrackingState, reason: String)
    fun onEndedSilently(state: TrackingState) {}
}

private fun BusTrackingListener.asNotifier(): BusTrackingNotifier = object : BusTrackingNotifier {
    override suspend fun onStateChanged(state: TrackingState): NotifyResult {
        this@asNotifier.onStateChanged(state)
        return NotifyResult.Submitted
    }

    override suspend fun onArrival(state: TrackingState, hits: List<TrackingHit>): NotifyResult {
        this@asNotifier.onArrival(state, hits)
        return NotifyResult.Submitted
    }

    override suspend fun onError(state: TrackingState): NotifyResult {
        this@asNotifier.onError(state)
        return NotifyResult.Submitted
    }

    override suspend fun onErrorCleared() {
        this@asNotifier.onErrorCleared()
    }

    override suspend fun onStopped(last: TrackingState, reason: String) {
        this@asNotifier.onStopped(last, reason)
    }

    override suspend fun onEndedSilently(state: TrackingState) {
        this@asNotifier.onEndedSilently(state)
    }
}

class BusTrackingController(
    private val scope: CoroutineScope,
    private val queryBusLine: suspend (BusLineCfg) -> LineRealtime,
    /** 读最新行程配置；返回 null 表示本次读失败（跳过校验，不据此停服）。 */
    private val readTrips: suspend () -> List<TripConfig>?,
    private val notifier: BusTrackingNotifier,
    private val now: () -> Long = System::currentTimeMillis,
    /** 单调时钟（用于 30 分钟超时与轮询节拍；生产环境传 SystemClock::elapsedRealtime）。 */
    private val elapsed: () -> Long = now,
) {
    constructor(
        scope: CoroutineScope,
        queryBusLine: suspend (BusLineCfg) -> LineRealtime,
        readTrips: suspend () -> List<TripConfig>?,
        listener: BusTrackingListener,
        now: () -> Long = System::currentTimeMillis,
        elapsed: () -> Long = now,
    ) : this(scope, queryBusLine, readTrips, listener.asNotifier(), now, elapsed)

    private class DrainContext(val controller: BusTrackingController) :
        kotlin.coroutines.AbstractCoroutineContextElement(Key) {
        companion object Key : kotlin.coroutines.CoroutineContext.Key<DrainContext>
    }

    private sealed interface ArrivalOutcome {
        data object Submitted : ArrivalOutcome
        data class PermissionOrChannelDisabled(val hits: List<TrackingHit>) : ArrivalOutcome
        data object Failed : ArrivalOutcome
        data object SupersededByBounds : ArrivalOutcome
        data object TimedOut : ArrivalOutcome
    }

    private sealed interface EventKind {
        data class StateChanged(val state: TrackingState) : EventKind
        data class Arrival(
            val state: TrackingState,
            val hits: List<TrackingHit>,
            val deadlineElapsed: Long,
            val submitted: AtomicBoolean,
            val result: CompletableDeferred<ArrivalOutcome>,
        ) : EventKind

        data class Error(
            val state: TrackingState,
            val result: CompletableDeferred<NotifyResult>,
        ) : EventKind

        data object ErrorCleared : EventKind
        data class Stopped(val last: TrackingState, val reason: String) : EventKind
    }

    private data class TrackingEvent(val token: Long, val seq: Long, val kind: EventKind)

    private val controlLock = Mutex()
    /** 轻量纯内存锁：仅保护状态提交、在途任务替换与事件队列，绝不包裹外部时间/IO/锁回调。 */
    private val stateLock = Any()
    private val acceptingFlag = AtomicBoolean(true)
    private val closedFlag = AtomicBoolean(false)
    private val activeTokenAtomic = AtomicLong(0L)
    private val sessionDeadlineAtomic = AtomicLong(-1L)
    private var activeJob: Job? = null
    private var activeToken: Long = 0L
    private var eventSeq: Long = 0L
    private var activeErrorDispatchedToken: Long = 0L

    private var appliedPrefsVersion: Long = -1L
    private var latestPrefs: BusTrackingPrefs? = null
    private var latestTripsGeneration: Long = -1L
    private var latestObservedTrips: List<TripConfig>? = null

    private val _state = MutableStateFlow(TrackingState())
    val state: StateFlow<TrackingState> = _state.asStateFlow()

    /** 预设版本号：[updatePrefs] 递增，用来唤醒正在等待下一轮的会话以按新间隔重算到期时刻。 */
    private val prefsVersion = MutableStateFlow(0L)

    private val pendingEvents = ArrayDeque<TrackingEvent>()
    private val activeDrainJobs = mutableSetOf<Job>()
    private var activeDrainId: Long = 0L
    private var drainJob: Job? = null
    private var draining = false
    private var inFlightSessionToken: Long = 0L
    private var inFlightSessionJob: Job? = null

    private fun drainEventsIfNeeded() {
        val launched = synchronized(stateLock) {
            if (draining || pendingEvents.isEmpty() || closedFlag.get()) {
                return
            }
            val drainId = ++activeDrainId
            draining = true
            scope.launch(DrainContext(this)) {
                drainPendingEvents(drainId)
            }.also {
                drainJob = it
                activeDrainJobs += it
            }
        }
        if (closedFlag.get()) {
            launched.cancel()
        }
    }

    private suspend fun drainPendingEvents(drainId: Long) {
        val selfJob = currentCoroutineContext()[Job]
        try {
            while (true) {
                val next = synchronized(stateLock) {
                    if (closedFlag.get() || drainId != activeDrainId || pendingEvents.isEmpty()) {
                        if (drainId == activeDrainId) {
                            draining = false
                            drainJob = null
                        }
                        null
                    } else {
                        pendingEvents.removeFirst()
                    }
                } ?: return
                try {
                    dispatchEvent(next, drainId)
                } catch (e: CancellationException) {
                    if (closedFlag.get() || drainId == activeDrainId) {
                        failPendingRepliesAndReset(drainId)
                    }
                    throw e
                }
            }
        } finally {
            synchronized(stateLock) {
                if (drainId == activeDrainId) {
                    draining = false
                    drainJob = null
                }
                if (selfJob != null) {
                    activeDrainJobs.remove(selfJob)
                }
            }
        }
    }

    private fun failPendingRepliesAndReset(expectedDrainId: Long? = null) {
        val (remaining, jobToCancel) = synchronized(stateLock) {
            if (expectedDrainId != null && expectedDrainId != activeDrainId && !closedFlag.get()) {
                return
            }
            val copy = pendingEvents.toList()
            pendingEvents.clear()
            draining = false
            drainJob = null
            val sessionJob = inFlightSessionJob
            inFlightSessionJob = null
            inFlightSessionToken = 0L
            copy to sessionJob
        }
        jobToCancel?.cancel()
        completeAbandonedEvents(remaining)
    }

    private fun completeAbandonedEvents(events: List<TrackingEvent>) {
        for (ev in events) {
            when (val kind = ev.kind) {
                is EventKind.Arrival -> kind.result.complete(ArrivalOutcome.Failed)
                is EventKind.Error -> kind.result.complete(NotifyResult.Failed)
                else -> {}
            }
        }
    }

    /** 抛弃所有不高于 [staleToken] 的待派发非 Stopped 事件（含已排队的 ErrorCleared；若仍需清错由停服/切线方统一后置补派），并在旧派发器阻塞时解绑重启新派发器。 */
    private fun dropStalePresentationEventsLocked(staleToken: Long): Job? {
        if (pendingEvents.isNotEmpty()) {
            val kept = ArrayDeque<TrackingEvent>(pendingEvents.size)
            for (ev in pendingEvents) {
                val drop = ev.token <= staleToken && ev.kind !is EventKind.Stopped
                if (drop) {
                    when (val kind = ev.kind) {
                        is EventKind.Arrival -> kind.result.complete(ArrivalOutcome.Failed)
                        is EventKind.Error -> kind.result.complete(NotifyResult.Failed)
                        else -> {}
                    }
                } else {
                    kept.addLast(ev)
                }
            }
            pendingEvents.clear()
            pendingEvents.addAll(kept)
        }
        val staleInFlight = inFlightSessionJob?.takeIf { inFlightSessionToken <= staleToken }
        if (staleInFlight != null) {
            inFlightSessionJob = null
            inFlightSessionToken = 0L
            // 若旧派发协程被同步阻塞的 notifier 卡住，立即推进 drainId 并释放 draining 槽位让 ErrorCleared/Stopped 继续投递
            activeDrainId++
            draining = false
            drainJob = null
        }
        return staleInFlight
    }

    private suspend fun dispatchEvent(ev: TrackingEvent, drainId: Long) {
        try {
            when (val kind = ev.kind) {
                is EventKind.StateChanged -> {
                    val callJob = beginSessionCall(ev.token, currentCoroutineContext()[Job], drainId) ?: return
                    try {
                        withContext(callJob) { notifier.onStateChanged(kind.state) }
                    } catch (e: CancellationException) {
                        if (closedFlag.get() || !currentCoroutineContext().isActive) throw e
                    } finally {
                        endSessionCall(callJob)
                        callJob.complete()
                    }
                }
                is EventKind.ErrorCleared -> {
                    val parentJob = currentCoroutineContext()[Job]
                    val callJob = synchronized(stateLock) {
                        if (closedFlag.get() || drainId != activeDrainId || activeErrorDispatchedToken > ev.token) {
                            null
                        } else {
                            Job(parentJob).also {
                                inFlightSessionToken = ev.token
                                inFlightSessionJob = it
                            }
                        }
                    }
                    if (callJob != null) {
                        try {
                            withContext(callJob) { notifier.onErrorCleared() }
                            synchronized(stateLock) {
                                if (activeErrorDispatchedToken <= ev.token) {
                                    activeErrorDispatchedToken = 0L
                                }
                            }
                        } catch (e: CancellationException) {
                            if (closedFlag.get() || !currentCoroutineContext().isActive) throw e
                        } catch (_: Exception) {
                        } finally {
                            endSessionCall(callJob)
                            callJob.complete()
                        }
                    }
                }
                is EventKind.Arrival -> {
                    val elapsedNow = elapsed()
                    val prepared = synchronized(stateLock) {
                        if (closedFlag.get() || drainId != activeDrainId || ev.token != activeTokenAtomic.get()) {
                            Triple(0, kind.state, emptyList())
                        } else if (elapsedNow >= kind.deadlineElapsed) {
                            Triple(-1, kind.state, emptyList())
                        } else {
                            val live = _state.value
                            val liveHits = if (live.isActive && live.tripId == kind.state.tripId) {
                                live.acceptedHits(kind.hits)
                            } else {
                                emptyList()
                            }
                            Triple(1, live, liveHits)
                        }
                    }
                    when {
                        prepared.first == 0 -> {
                            kind.result.complete(ArrivalOutcome.Failed)
                            return
                        }
                        prepared.first < 0 -> {
                            kind.result.complete(ArrivalOutcome.TimedOut)
                            return
                        }
                    }
                    val liveHits = prepared.third
                    if (liveHits.isEmpty()) {
                        kind.result.complete(ArrivalOutcome.SupersededByBounds)
                        return
                    }
                    val callJob = beginSessionCall(ev.token, currentCoroutineContext()[Job], drainId)
                    if (callJob == null) {
                        kind.result.complete(ArrivalOutcome.Failed)
                        return
                    }
                    val res = try {
                        val receipt = ArrivalReceipt { kind.submitted.set(true) }
                        when (withContext(callJob + receipt) { notifier.onArrival(prepared.second, liveHits) }) {
                            NotifyResult.Submitted -> {
                                kind.submitted.set(true)
                                ArrivalOutcome.Submitted
                            }
                            NotifyResult.PermissionOrChannelDisabled -> ArrivalOutcome.PermissionOrChannelDisabled(liveHits)
                            NotifyResult.Failed -> ArrivalOutcome.Failed
                        }
                    } catch (e: CancellationException) {
                        kind.result.complete(ArrivalOutcome.Failed)
                        if (closedFlag.get() || !currentCoroutineContext().isActive) throw e
                        return
                    } catch (_: Exception) {
                        ArrivalOutcome.Failed
                    } finally {
                        endSessionCall(callJob)
                        callJob.complete()
                    }
                    kind.result.complete(res)
                }
                is EventKind.Error -> {
                    val parentJob = currentCoroutineContext()[Job]
                    val callJob = synchronized(stateLock) {
                        if (closedFlag.get() || drainId != activeDrainId || ev.token != activeTokenAtomic.get()) {
                            null
                        } else {
                            activeErrorDispatchedToken = maxOf(activeErrorDispatchedToken, ev.token)
                            Job(parentJob).also {
                                inFlightSessionToken = ev.token
                                inFlightSessionJob = it
                            }
                        }
                    }
                    if (callJob == null) {
                        kind.result.complete(NotifyResult.Failed)
                        return
                    }
                    val res = try {
                        withContext(callJob) { notifier.onError(kind.state) }
                    } catch (e: CancellationException) {
                        kind.result.complete(NotifyResult.Failed)
                        if (closedFlag.get() || !currentCoroutineContext().isActive) throw e
                        return
                    } catch (_: Exception) {
                        NotifyResult.Failed
                    } finally {
                        endSessionCall(callJob)
                        callJob.complete()
                    }
                    kind.result.complete(res)
                }
                is EventKind.Stopped -> {
                    // 若已被新会话 B 接管，则不得再让旧 A 触发停服副作用；清错已由独立的 ErrorCleared 负责
                    val shouldStop = synchronized(stateLock) {
                        val takenOverByNewActive = activeTokenAtomic.get() > ev.token && _state.value.isActive
                        drainId == activeDrainId && !takenOverByNewActive && !closedFlag.get()
                    }
                    if (shouldStop) {
                        try {
                            notifier.onStopped(kind.last, kind.reason)
                        } catch (e: CancellationException) {
                            if (closedFlag.get() || !currentCoroutineContext().isActive) throw e
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private fun beginSessionCall(token: Long, parentJob: Job?, drainId: Long): CompletableJob? = synchronized(stateLock) {
        if (closedFlag.get() || drainId != activeDrainId || token != activeTokenAtomic.get()) {
            null
        } else {
            Job(parentJob).also {
                inFlightSessionToken = token
                inFlightSessionJob = it
            }
        }
    }

    private fun endSessionCall(callJob: Job) {
        synchronized(stateLock) {
            if (inFlightSessionJob === callJob) {
                inFlightSessionJob = null
                inFlightSessionToken = 0L
            }
        }
    }

    /** 供服务通知执行器在真正投递 `notify()` 前校验当前会话是否仍在 30 分钟截止内。 */
    internal fun isBeforeDeadline(): Boolean {
        val dl = sessionDeadlineAtomic.get()
        return dl < 0L || elapsed() < dl
    }

    suspend fun isActive(): Boolean = controlLock.withLock { _state.value.isActive }

    /**
     * 整行程铃铛（[BusTrackingService.ACTION_START]）：
     * - 同一行程正在进行**整行程**关注 → 停止；
     * - 其余（无会话 / 别的行程 / 同一行程正在按车关注）→ 新起或替换为整行程会话。
     *   按车期间同行程再点行程铃铛 = 升级为整行程（替换会话），不再悄悄停服（ADR-10）。
     */
    suspend fun toggle(
        trip: TripConfig,
        prefs: BusTrackingPrefs,
        prefsStorageVersion: Long = 0L,
        tripsGeneration: Long? = null,
    ): Boolean {
        val res = controlLock.withLock {
            currentCoroutineContext().ensureActive()
            if (!acceptingFlag.get() || closedFlag.get()) return@withLock false
            val active = _state.value
            if (active.isActive && active.tripId == trip.id && !active.isByBus) {
                stopLocked("toggle")
                false
            } else {
                startOrReplaceLocked(trip, prefs, prefsStorageVersion, tripsGeneration)
            }
        }
        drainEventsIfNeeded()
        return res
    }

    /**
     * 标记 / 取消标记一辆车（按车关注）：
     * - 无会话、或会话属于其它行程、或同一行程正在进行整行程关注 → 以 [bus] 新起按车会话；
     * - 同一行程的按车会话：已含该车 → 移除（移除后为空即停止，返回 false）；未含 → 加入（上限 [MAX_TRACKED_BUSES]，满员时保持不变）。
     *
     * 每次操作都是一次全新会话：立即重查一轮，30 分钟上限从操作时刻重新起算。返回操作后是否有会话在关注。
     */
    suspend fun toggleBus(
        trip: TripConfig,
        bus: TrackedBus,
        prefs: BusTrackingPrefs,
        prefsStorageVersion: Long = 0L,
        tripsGeneration: Long? = null,
    ): Boolean {
        val res = controlLock.withLock {
            currentCoroutineContext().ensureActive()
            if (!acceptingFlag.get() || closedFlag.get()) return@withLock false
            val active = _state.value
            // 标记车必须落在行程的一条线路上：弹窗旧快照 / 行程被改过时拒绝，不让会话查不到车又空转到超时
            val cfg = BusConfig.cfgOf(trip) ?: return@withLock false
            if (trackedLineIndex(cfg, bus) == null) return@withLock false
            val next = when {
                !active.isActive || active.tripId != trip.id || !active.isByBus -> listOf(bus)
                active.trackedBuses.any { it.busId == bus.busId } -> active.trackedBuses.filterNot { it.busId == bus.busId }
                active.trackedBuses.size >= MAX_TRACKED_BUSES -> return@withLock true
                else -> active.trackedBuses + bus
            }
            if (next.isEmpty()) {
                stopLocked("unmarked all")
                false
            } else {
                startOrReplaceLocked(trip, prefs, prefsStorageVersion, tripsGeneration, next)
            }
        }
        drainEventsIfNeeded()
        return res
    }

    suspend fun startOrReplace(
        trip: TripConfig,
        prefs: BusTrackingPrefs,
        prefsStorageVersion: Long = 0L,
        tripsGeneration: Long? = null,
    ): Boolean {
        val res = controlLock.withLock {
            currentCoroutineContext().ensureActive()
            if (!acceptingFlag.get() || closedFlag.get()) return@withLock false
            startOrReplaceLocked(trip, prefs, prefsStorageVersion, tripsGeneration)
        }
        drainEventsIfNeeded()
        return res
    }

    private fun startOrReplaceLocked(
        trip: TripConfig,
        prefs: BusTrackingPrefs,
        prefsStorageVersion: Long,
        tripsGeneration: Long?,
        trackedBuses: List<TrackedBus> = emptyList(),
    ): Boolean {
        if (tripsGeneration != null) {
            if (tripsGeneration < latestTripsGeneration) {
                val latestList = latestObservedTrips
                if (latestList != null && !tripStillValid(latestList, trip.id, trip.revision)) {
                    return false
                }
            } else if (tripsGeneration > latestTripsGeneration) {
                latestTripsGeneration = tripsGeneration
                latestObservedTrips = null
            }
        }
        val cfg = BusConfig.cfgOf(trip) ?: return false
        val effectivePrefs = if (prefsStorageVersion >= appliedPrefsVersion) {
            appliedPrefsVersion = prefsStorageVersion
            BusTrackingSettings.normalize(prefs).also { latestPrefs = it }
        } else {
            latestPrefs ?: BusTrackingSettings.normalize(prefs)
        }
        val startWall = now()
        val startElapsed = elapsed()
        val next = TrackingState(
            phase = TrackingPhase.TRACKING,
            tripId = trip.id,
            tripName = trip.name,
            tripRevision = trip.revision,
            minMinutes = effectivePrefs.minMinutes,
            maxMinutes = effectivePrefs.maxMinutes,
            intervalMinutes = effectivePrefs.intervalMinutes,
            startedAt = startWall,
            trackedBuses = trackedBuses,
        )
        val (started, oldJobs) = synchronized(stateLock) {
            if (!acceptingFlag.get() || closedFlag.get()) return@synchronized false to emptyList()
            val previous = _state.value
            val prevToken = activeToken
            val token = prevToken + 1
            activeToken = token
            activeTokenAtomic.set(token)
            sessionDeadlineAtomic.set(startElapsed + SESSION_TIMEOUT_MS)
            val prevRunJob = activeJob
            activeJob = null
            val prevDispatchJob = dropStalePresentationEventsLocked(prevToken)
            BusTrackingStore.setNotice(null)
            if (!writeStateAndStoreLocked(token, next)) {
                return@synchronized false to listOfNotNull(prevRunJob, prevDispatchJob)
            }
            if (previous.phase == TrackingPhase.ERROR || previous.errorAlertSent || activeErrorDispatchedToken > 0L) {
                enqueueStateLocked(prevToken, EventKind.ErrorCleared)
            }
            enqueueStateLocked(token, EventKind.StateChanged(next))
            activeJob = scope.launch { run(cfg, token, next, startElapsed) }
            true to listOfNotNull(prevRunJob, prevDispatchJob)
        }
        oldJobs.forEach { it.cancel() }
        return started
    }

    suspend fun updatePrefs(prefs: BusTrackingPrefs, version: Long? = null) {
        val normalized = BusTrackingSettings.normalize(prefs)
        controlLock.withLock {
            currentCoroutineContext().ensureActive()
            if (version != null && version <= appliedPrefsVersion) return@withLock
            var updated = false
            synchronized(stateLock) {
                if (!acceptingFlag.get() || closedFlag.get()) return@synchronized
                if (version != null) {
                    if (version <= appliedPrefsVersion) return@synchronized
                    appliedPrefsVersion = version
                }
                latestPrefs = normalized
                val state = _state.value
                if (!state.isActive) return@synchronized
                updated = publishStateLocked(
                    activeToken,
                    state.copy(
                        minMinutes = normalized.minMinutes,
                        maxMinutes = normalized.maxMinutes,
                        intervalMinutes = normalized.intervalMinutes,
                    ),
                )
            }
            if (updated) prefsVersion.value++
        }
        drainEventsIfNeeded()
    }

    suspend fun stop(reason: String) {
        controlLock.withLock { stopLocked(reason) }
        drainEventsIfNeeded()
    }

    /** 挂起关闭（测试及协同调用兼容）：立即拒绝后续并发启动，派发停服/清错事件后彻底关闭；若已在自身派发协程内则跳过自等。 */
    suspend fun shutdown(reason: String) {
        var closedThisCall = false
        val pendingDrainJob = controlLock.withLock {
            val jobsToCancel = synchronized(stateLock) {
                if (!acceptingFlag.getAndSet(false) || closedFlag.get()) return@synchronized null
                closedThisCall = true
                val last = _state.value
                val token = activeToken
                activeToken = token + 1
                activeTokenAtomic.set(activeToken)
                val prevRun = activeJob
                activeJob = null
                val prevDispatch = dropStalePresentationEventsLocked(token)
                _state.value = TrackingState()
                BusTrackingStore.reset()
                if (last.isActive) {
                    enqueueStateLocked(token, EventKind.Stopped(last, reason))
                    if (last.phase == TrackingPhase.ERROR || last.errorAlertSent || activeErrorDispatchedToken > 0L) {
                        enqueueStateLocked(token, EventKind.ErrorCleared)
                    }
                }
                listOfNotNull(prevRun, prevDispatch)
            }
            jobsToCancel?.forEach { it.cancel() }
            drainEventsIfNeeded()
            synchronized(stateLock) { drainJob }
        }
        try {
            val inOwnDrain = currentCoroutineContext()[DrainContext]?.controller === this
            if (!inOwnDrain) {
                pendingDrainJob?.join()
            }
        } finally {
            if (closedThisCall) {
                closedFlag.set(true)
                failPendingRepliesAndReset()
            }
        }
    }

    /**
     * 非阻塞即时失效（供 `Service.onDestroy` / `onTimeout` 主线程调用）：
     * 立即递增会话代号使一切在途/排队事件作废、清状态、取消作业，不等待锁、网络、日志或通知 I/O。
     */
    fun shutdownNow(@Suppress("UNUSED_PARAMETER") reason: String) {
        val jobsToCancel = synchronized(stateLock) {
            acceptingFlag.set(false)
            if (closedFlag.getAndSet(true)) return
            activeTokenAtomic.incrementAndGet()
            val runJob = activeJob
            activeJob = null
            _state.value = TrackingState()
            BusTrackingStore.reset()
            val allDrainers = activeDrainJobs.toList()
            activeDrainJobs.clear()
            listOfNotNull(runJob, drainJob) + allDrainers
        }
        failPendingRepliesAndReset()
        jobsToCancel.forEach { it.cancel() }
    }

    suspend fun onTripsChanged(trips: List<TripConfig>, generation: Long? = null): Boolean {
        val stopped = controlLock.withLock {
            if (!acceptingFlag.get() || closedFlag.get()) return@withLock false
            if (generation != null) {
                if (generation < latestTripsGeneration) return@withLock false
                if (generation == latestTripsGeneration && latestObservedTrips != null) return@withLock false
                latestTripsGeneration = generation
                latestObservedTrips = trips
            }
            val state = _state.value
            if (!state.isActive || tripStillValid(trips, state.tripId, state.tripRevision)) return@withLock false
            stopLocked("trip changed")
            true
        }
        drainEventsIfNeeded()
        return stopped
    }

    private fun stopLocked(reason: String) {
        val jobsToCancel = synchronized(stateLock) {
            if (closedFlag.get()) return@synchronized emptyList()
            val last = _state.value
            val lastToken = activeToken
            val nextToken = lastToken + 1
            activeToken = nextToken
            activeTokenAtomic.set(nextToken)
            val prevRun = activeJob
            activeJob = null
            val prevDispatch = dropStalePresentationEventsLocked(lastToken)
            if (last.isActive) {
                _state.value = TrackingState()
                BusTrackingStore.reset()
                enqueueStateLocked(lastToken, EventKind.Stopped(last, reason))
                if (last.phase == TrackingPhase.ERROR || last.errorAlertSent || activeErrorDispatchedToken > 0L) {
                    enqueueStateLocked(lastToken, EventKind.ErrorCleared)
                }
            }
            listOfNotNull(prevRun, prevDispatch)
        }
        jobsToCancel.forEach { it.cancel() }
    }

    private fun endLocked(token: Long, last: TrackingState, reason: String) {
        val jobToCancel = synchronized(stateLock) {
            if (token != activeToken || closedFlag.get()) return@synchronized null
            activeToken = token + 1
            activeTokenAtomic.set(activeToken)
            activeJob = null
            val prevDispatch = dropStalePresentationEventsLocked(token)
            _state.value = TrackingState()
            BusTrackingStore.reset()
            enqueueStateLocked(token, EventKind.Stopped(last, reason))
            if (last.phase == TrackingPhase.ERROR || last.errorAlertSent || activeErrorDispatchedToken > 0L) {
                enqueueStateLocked(token, EventKind.ErrorCleared)
            }
            prevDispatch
        }
        jobToCancel?.cancel()
    }

    private fun publishLocked(token: Long, next: TrackingState) {
        synchronized(stateLock) {
            publishStateLocked(token, next)
        }
    }

    private fun writeStateAndStoreLocked(token: Long, next: TrackingState): Boolean {
        if (!acceptingFlag.get() || closedFlag.get() || activeTokenAtomic.get() != token) {
            if (!acceptingFlag.get() || closedFlag.get()) {
                _state.value = TrackingState()
                BusTrackingStore.reset()
            }
            return false
        }
        _state.value = next
        if (!acceptingFlag.get() || closedFlag.get() || activeTokenAtomic.get() != token) {
            if (!acceptingFlag.get() || closedFlag.get()) {
                _state.value = TrackingState()
                BusTrackingStore.reset()
            }
            return false
        }
        BusTrackingStore.publish(next)
        if (!acceptingFlag.get() || closedFlag.get() || activeTokenAtomic.get() != token) {
            if (!acceptingFlag.get() || closedFlag.get()) {
                _state.value = TrackingState()
                BusTrackingStore.reset()
            }
            return false
        }
        return true
    }

    private fun publishStateLocked(token: Long, next: TrackingState): Boolean {
        if (token != activeToken || !writeStateAndStoreLocked(token, next)) return false
        enqueueStateLocked(token, EventKind.StateChanged(next))
        return true
    }

    private fun enqueueLocked(token: Long, kind: EventKind) {
        synchronized(stateLock) {
            enqueueStateLocked(token, kind)
        }
    }

    private fun enqueueStateLocked(token: Long, kind: EventKind) {
        if (closedFlag.get()) {
            if (kind is EventKind.Arrival) kind.result.complete(ArrivalOutcome.Failed)
            if (kind is EventKind.Error) kind.result.complete(NotifyResult.Failed)
            return
        }
        pendingEvents.addLast(TrackingEvent(token, ++eventSeq, kind))
    }

    private fun tripStillValid(trips: List<TripConfig>, tripId: String?, tripRevision: Long): Boolean {
        val trip = trips.firstOrNull { it.id == tripId } ?: return false
        return trip.revision == tripRevision && trip.lines.isNotEmpty()
    }

    private sealed interface RoundResult {
        /** 早停命中：只带已返回线路的摘要，未返回（被取消的慢线）保持 null，不进 watch。 */
        data class EarlyHit(val hit: RoundOutcome.Hit, val collected: List<Result<LineRealtime>?>) : RoundResult
        data class Completed(val results: List<Result<LineRealtime>>) : RoundResult
        data object Cancelled : RoundResult
    }

    private sealed interface LaunchCheck {
        data object Stopped : LaunchCheck
        data object Wait : LaunchCheck
        data class Launch(val queryStartElapsed: Long, val roundRemaining: Long) : LaunchCheck
    }

    private suspend fun run(cfg: BusPeriodCfg, token: Long, initial: TrackingState, startElapsed: Long) {
        var state = initial
        val deadlineElapsed = startElapsed + SESSION_TIMEOUT_MS
        var lastQueryStartElapsed: Long? = null
        try {
            while (true) {
                val preCheckRemaining = deadlineElapsed - elapsed()
                if (preCheckRemaining <= 0) {
                    finish(token, state, "timeout")
                    return
                }
                var readCompleted = false
                val trips = withTimeoutOrNull(preCheckRemaining) {
                    readTrips().also { readCompleted = true }
                }
                if (!readCompleted || elapsed() >= deadlineElapsed) {
                    finish(token, state, "timeout")
                    return
                }
                if (trips != null && !tripStillValid(trips, state.tripId, state.tripRevision)) {
                    finish(token, state, "trip changed")
                    return
                }
                val check = controlLock.withLock {
                    if (token != activeToken || closedFlag.get()) return@withLock LaunchCheck.Stopped
                    val nowElapsed = elapsed()
                    val roundRemaining = deadlineElapsed - nowElapsed
                    if (roundRemaining <= 0) {
                        endLocked(token, state, "timeout")
                        return@withLock LaunchCheck.Stopped
                    }
                    val prevQuery = lastQueryStartElapsed
                    if (prevQuery != null) {
                        val live = _state.value
                        val currentInterval = if (live.isActive && live.tripId == state.tripId) {
                            live.intervalMinutes
                        } else {
                            state.intervalMinutes
                        }
                        if (nowElapsed < prevQuery + currentInterval * 60_000L) {
                            return@withLock LaunchCheck.Wait
                        }
                    }
                    lastQueryStartElapsed = nowElapsed
                    LaunchCheck.Launch(nowElapsed, roundRemaining)
                }
                drainEventsIfNeeded()
                val (queryStartElapsed, roundRemaining) = when (check) {
                    LaunchCheck.Stopped -> return
                    LaunchCheck.Wait -> {
                        if (!waitForNextRound(token, state, checkNotNull(lastQueryStartElapsed), deadlineElapsed)) return
                        continue
                    }
                    is LaunchCheck.Launch -> check.queryStartElapsed to check.roundRemaining
                }
                val roundStartWall = now()
                if (state.isByBus) {
                    // 按车会话：只查标记车所在线路，收齐后按车判定（不早停，因为还要更新每辆车的位置）。
                    val roundResult = withTimeoutOrNull(roundRemaining) { runBusRound(cfg, state.trackedBuses) }
                    if (roundResult == null) {
                        finish(token, state, "timeout")
                        return
                    }
                    val eval = controlLock.withLock {
                        if (token != activeToken || closedFlag.get()) return@withLock null
                        if (elapsed() >= deadlineElapsed) {
                            endLocked(token, state, "timeout")
                            return@withLock null
                        }
                        val live = syncLivePrefsLocked(state)
                        val round = evaluateBusRound(cfg, live.trackedBuses, roundResult, live.maxMinutes, live.busStatuses)
                        // 全线失败：本轮没查到任何位置，「HH:mm 更新」保持上一次有效的时刻，不把旧位置标成刚查到的
                        state = if (round.allFailed) live else live.copy(polledAt = roundStartWall)
                        round
                    }
                    drainEventsIfNeeded()
                    if (eval == null) return
                    val withPositions = state.copy(
                        busStatuses = eval.statuses,
                        watch = byBusWatch(state.trackedBuses, eval.statuses, eval.failed),
                    )
                    state = withPositions
                    when {
                        eval.hits.isNotEmpty() -> {
                            val (nextState, ended) = handleHitFlow(token, withPositions, RoundOutcome.Hit(eval.hits), deadlineElapsed, earlyNarrowCheck = false)
                            state = nextState
                            if (ended) return
                        }
                        eval.allFailed -> {
                            val (nextState, ended) = applyAllFailedFlow(token, withPositions, deadlineElapsed)
                            state = nextState
                            if (ended) return
                        }
                        // 标记车全部过站 / 失联：不响铃，直接结束。静默收尾通知在会话结束**之前**投递（见 [notifyEndedSilently]）
                        state.trackedBuses.all { eval.statuses[it.busId]?.gone == true } -> {
                            notifyEndedSilently(withPositions)
                            finish(token, withPositions, STOP_ALL_BUSES_GONE)
                            return
                        }
                        else -> {
                            val (nextState, ended) = applyNoHit(token, withPositions, deadlineElapsed)
                            state = nextState
                            if (ended) return
                        }
                    }
                    if (!waitForNextRound(token, state, queryStartElapsed, deadlineElapsed)) return
                    continue
                }
                val roundResult = withTimeoutOrNull(roundRemaining) {
                    runRoundStreaming(cfg, token)
                }
                if (roundResult == null) {
                    finish(token, state, "timeout")
                    return
                }
                when (roundResult) {
                    RoundResult.Cancelled -> return
                    is RoundResult.EarlyHit -> {
                        // 早停也要带上本轮已返回线路的摘要与起查时刻：否则首轮命中后 watch 仍为空、polledAt 仍为 0，
                        // 通知与关注栏会一直停在「查询中…」，ERROR 恢复后也可能继续展示上一轮的「查询失败」。
                        val withRound = controlLock.withLock {
                            if (token != activeToken || closedFlag.get()) return@withLock null
                            val live = syncLivePrefsLocked(state)
                            live.copy(polledAt = roundStartWall, watch = earlyStopWatch(cfg.lines, roundResult.collected))
                        }
                        if (withRound == null) return
                        val (nextState, ended) = handleHitFlow(token, withRound, roundResult.hit, deadlineElapsed, earlyNarrowCheck = true)
                        state = nextState
                        if (ended) return
                    }
                    is RoundResult.Completed -> {
                        val outcome = controlLock.withLock {
                            if (token != activeToken || closedFlag.get()) return@withLock null
                            if (elapsed() >= deadlineElapsed) {
                                endLocked(token, state, "timeout")
                                return@withLock null
                            }
                            val live = syncLivePrefsLocked(state)
                            state = live.copy(polledAt = roundStartWall, watch = wholeTripWatch(cfg.lines, roundResult.results))
                            evaluateTrackingRound(cfg.lines, roundResult.results, live.minMinutes, live.maxMinutes)
                        }
                        drainEventsIfNeeded()
                        if (outcome == null) return

                        when (outcome) {
                            is RoundOutcome.Hit -> {
                                val (nextState, ended) = handleHitFlow(token, state, outcome, deadlineElapsed, earlyNarrowCheck = false)
                                state = nextState
                                if (ended) return
                            }
                            is RoundOutcome.NoHit -> {
                                val (nextState, ended) = applyNoHit(token, state, deadlineElapsed)
                                state = nextState
                                if (ended) return
                            }
                            RoundOutcome.AllFailed -> {
                                val (nextState, ended) = applyAllFailedFlow(token, state, deadlineElapsed)
                                state = nextState
                                if (ended) return
                            }
                        }
                    }
                }
                if (!waitForNextRound(token, state, queryStartElapsed, deadlineElapsed)) return
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            finish(token, state, "error: ${e::class.java.simpleName}")
        }
    }

    private suspend fun handleHitFlow(
        token: Long,
        currentState: TrackingState,
        hit: RoundOutcome.Hit,
        deadlineElapsed: Long,
        earlyNarrowCheck: Boolean,
    ): Pair<TrackingState, Boolean> {
        var shortCircuit = currentState to false
        val pending: Triple<TrackingState, CompletableDeferred<ArrivalOutcome>, AtomicBoolean>? = controlLock.withLock {
            if (token != activeToken || closedFlag.get()) {
                shortCircuit = currentState to true
                return@withLock null
            }
            if (elapsed() >= deadlineElapsed) {
                endLocked(token, currentState, "timeout")
                shortCircuit = currentState to true
                return@withLock null
            }
            val synced = syncLivePrefsLocked(currentState)
            val filtered = if (earlyNarrowCheck) synced.acceptedHits(hit.hits) else hit.hits
            if (filtered.isEmpty()) {
                shortCircuit = recoverNoHitLocked(token, currentState, synced) to false
                return@withLock null
            }
            val next = recovered(synced)
            publishLocked(token, next)
            if (currentState.phase == TrackingPhase.ERROR || currentState.errorAlertSent) {
                enqueueLocked(token, EventKind.ErrorCleared)
            }
            val submitted = AtomicBoolean(false)
            val reply = CompletableDeferred<ArrivalOutcome>()
            enqueueLocked(token, EventKind.Arrival(next, filtered, deadlineElapsed, submitted, reply))
            Triple(next, reply, submitted)
        }
        val (preparedState, reply, arrivalSubmitted) = pending ?: run {
            drainEventsIfNeeded()
            return shortCircuit
        }
        drainEventsIfNeeded()
        val remaining = deadlineElapsed - elapsed()
        val delivery = if (remaining <= 0L) null else withTimeoutOrNull(remaining) { reply.await() }
        if (delivery == null) {
            if (arrivalSubmitted.get()) {
                val hitPair = controlLock.withLock {
                    if (token != activeToken || closedFlag.get()) return@withLock preparedState to true
                    val currentLive = _state.value.takeIf { it.isActive && it.tripId == preparedState.tripId } ?: preparedState
                    synchronized(stateLock) {
                        if (!closedFlag.get()) BusTrackingStore.setNotice(null)
                    }
                    endLocked(token, currentLive, "hit")
                    currentLive to true
                }
                drainEventsIfNeeded()
                return hitPair
            }
            val staleJob = synchronized(stateLock) {
                dropStalePresentationEventsLocked(token)
            }
            staleJob?.cancel()
            finish(token, preparedState, "timeout")
            return preparedState to true
        }
        val wallNow = now()
        val endPair = controlLock.withLock {
            if (token != activeToken || closedFlag.get()) return@withLock preparedState to true
            val currentLive = _state.value.takeIf { it.isActive && it.tripId == preparedState.tripId } ?: preparedState
            when (delivery) {
                ArrivalOutcome.Submitted -> {
                    // 2002 通知已交给系统发出，按实时状态无条件以 "hit" 收尾，避免重复提醒
                    synchronized(stateLock) {
                        if (!closedFlag.get()) BusTrackingStore.setNotice(null)
                    }
                    endLocked(token, currentLive, "hit")
                    currentLive to true
                }
                is ArrivalOutcome.PermissionOrChannelDisabled -> {
                    if (elapsed() >= deadlineElapsed) {
                        endLocked(token, currentLive, "timeout")
                        currentLive to true
                    } else {
                        val liveHits = currentLive.acceptedHits(delivery.hits)
                        if (liveHits.isEmpty()) {
                            val latest = syncLivePrefsLocked(currentLive)
                            publishLocked(token, latest)
                            latest to false
                        } else {
                            val notice = TrackingStopNotice(
                                tripId = currentLive.tripId,
                                tripName = currentLive.tripName,
                                hits = liveHits,
                                message = "已命中（${BusTrackingNotifications.arrivalText(liveHits)}），但通知权限或到站渠道已关闭，提醒未发出",
                                at = wallNow,
                            )
                            synchronized(stateLock) {
                                if (!closedFlag.get()) BusTrackingStore.setNotice(notice)
                            }
                            endLocked(token, currentLive, "notification disabled")
                            currentLive to true
                        }
                    }
                }
                ArrivalOutcome.SupersededByBounds -> {
                    val latest = syncLivePrefsLocked(preparedState)
                    publishLocked(token, latest)
                    latest to false
                }
                ArrivalOutcome.TimedOut -> {
                    endLocked(token, currentLive, "timeout")
                    currentLive to true
                }
                ArrivalOutcome.Failed -> {
                    if (elapsed() >= deadlineElapsed) {
                        endLocked(token, currentLive, "timeout")
                        currentLive to true
                    } else {
                        currentLive to false
                    }
                }
            }
        }
        drainEventsIfNeeded()
        return endPair
    }

    private suspend fun applyNoHit(
        token: Long,
        currentState: TrackingState,
        deadlineElapsed: Long,
    ): Pair<TrackingState, Boolean> {
        val res = controlLock.withLock {
            if (token != activeToken || closedFlag.get()) return@withLock currentState to true
            if (elapsed() >= deadlineElapsed) {
                endLocked(token, currentState, "timeout")
                return@withLock currentState to true
            }
            val synced = syncLivePrefsLocked(currentState)
            recoverNoHitLocked(token, currentState, synced) to false
        }
        drainEventsIfNeeded()
        return res
    }

    private suspend fun applyAllFailedFlow(
        token: Long,
        currentState: TrackingState,
        deadlineElapsed: Long,
    ): Pair<TrackingState, Boolean> {
        var alertDeferred: CompletableDeferred<NotifyResult>? = null
        val updated = controlLock.withLock {
            if (token != activeToken || closedFlag.get()) return@withLock null
            if (elapsed() >= deadlineElapsed) {
                endLocked(token, currentState, "timeout")
                return@withLock null
            }
            var next = syncLivePrefsLocked(currentState).copy(consecutiveFailures = currentState.consecutiveFailures + 1)
            if (next.consecutiveFailures >= FAILURE_ALERT_THRESHOLD) {
                val shouldSendAlert = !next.errorAlertSent
                next = next.copy(phase = TrackingPhase.ERROR, errorAlertSent = next.errorAlertSent || shouldSendAlert)
                publishLocked(token, next)
                if (shouldSendAlert) {
                    alertDeferred = CompletableDeferred<NotifyResult>().also { deferred ->
                        enqueueLocked(token, EventKind.Error(next, deferred))
                    }
                }
            } else {
                publishLocked(token, next)
            }
            next
        }
        drainEventsIfNeeded()
        if (updated == null) return currentState to true

        val deferred = alertDeferred ?: return updated to false
        val remaining = deadlineElapsed - elapsed()
        val alertResult = if (remaining <= 0L) null else withTimeoutOrNull(remaining) { deferred.await() }
        if (alertResult == null) {
            val staleJob = synchronized(stateLock) {
                dropStalePresentationEventsLocked(token)
            }
            staleJob?.cancel()
            finish(token, updated, "timeout")
            return updated to true
        }
        val wallNow = now()
        val res = controlLock.withLock {
            if (token != activeToken || closedFlag.get()) return@withLock updated to true
            val currentLive = _state.value
            if (!currentLive.isActive) return@withLock currentLive to true
            when (alertResult) {
                NotifyResult.Submitted -> {
                    if (elapsed() >= deadlineElapsed) {
                        endLocked(token, currentLive, "timeout")
                        currentLive to true
                    } else {
                        currentLive to false
                    }
                }
                NotifyResult.PermissionOrChannelDisabled -> {
                    if (elapsed() >= deadlineElapsed) {
                        endLocked(token, currentLive, "timeout")
                        currentLive to true
                    } else {
                        val notice = TrackingStopNotice(
                            tripId = currentLive.tripId,
                            tripName = currentLive.tripName,
                            hits = emptyList(),
                            message = "连续 ${currentLive.consecutiveFailures} 次查询失败，但通知权限或公交查询失败渠道已关闭，无法发出异常提醒",
                            at = wallNow,
                        )
                        synchronized(stateLock) {
                            if (!closedFlag.get()) BusTrackingStore.setNotice(notice)
                        }
                        endLocked(token, currentLive, "notification disabled")
                        currentLive to true
                    }
                }
                NotifyResult.Failed -> {
                    if (elapsed() >= deadlineElapsed) {
                        endLocked(token, currentLive, "timeout")
                        currentLive to true
                    } else if (currentLive.errorAlertSent) {
                        val reverted = currentLive.copy(errorAlertSent = false)
                        val committed = synchronized(stateLock) {
                            writeStateAndStoreLocked(token, reverted)
                        }
                        (if (committed) reverted else _state.value) to !committed
                    } else {
                        currentLive to false
                    }
                }
            }
        }
        drainEventsIfNeeded()
        return res
    }

    private fun syncLivePrefsLocked(currentState: TrackingState): TrackingState {
        val live = _state.value
        val source = if (live.isActive && live.tripId == currentState.tripId) live else currentState
        return currentState.copy(
            minMinutes = source.minMinutes,
            maxMinutes = source.maxMinutes,
            intervalMinutes = source.intervalMinutes,
            lastCheckedAt = now(),
        )
    }

    private fun recoverNoHitLocked(
        token: Long,
        previousState: TrackingState,
        synced: TrackingState,
    ): TrackingState {
        val next = if (synced.consecutiveFailures > 0 || previousState.phase == TrackingPhase.ERROR) {
            recovered(synced).also {
                publishLocked(token, it)
                if (previousState.phase == TrackingPhase.ERROR) {
                    enqueueLocked(token, EventKind.ErrorCleared)
                }
            }
        } else {
            synced.also { publishLocked(token, it) }
        }
        return next
    }

    private suspend fun waitForNextRound(
        token: Long,
        state: TrackingState,
        queryStartElapsed: Long,
        deadlineElapsed: Long,
    ): Boolean {
        while (true) {
            val (sameToken, seen, interval) = controlLock.withLock {
                if (token != activeToken || closedFlag.get()) Triple(false, 0L, 0)
                else {
                    val live = _state.value
                    val iv = if (live.isActive && live.tripId == state.tripId) live.intervalMinutes else state.intervalMinutes
                    Triple(true, prefsVersion.value, iv)
                }
            }
            if (!sameToken) return false
            val nowElapsed = elapsed()
            val remaining = deadlineElapsed - nowElapsed
            if (remaining <= 0) {
                finish(token, state, "timeout")
                return false
            }
            val wait = queryStartElapsed + interval * 60_000L - nowElapsed
            if (wait <= 0) return true
            withTimeoutOrNull(minOf(wait, remaining)) { prefsVersion.first { it > seen } }
        }
    }

    private suspend fun finish(token: Long, last: TrackingState, reason: String) {
        controlLock.withLock {
            endLocked(token, last, reason)
        }
        drainEventsIfNeeded()
    }

    /**
     * 静默收尾通知在会话结束之前投递：此时会话仍是活动会话，服务层据「会话是否活动」做的停服判定不会抢在
     * 投递之前销毁实例（结束后再补发则要与 `onDestroy` 的清理赛跑，可能整条丢失）。
     * 投递抛错照常结束会话——迟到的投递由服务层自行校验是否仍该发。超时只放弃**尚未开始**的投递：
     * 投递是通知执行器上的阻塞调用，`withTimeoutOrNull` 打断不了它，执行器卡住时结束会随之推迟。
     */
    private suspend fun notifyEndedSilently(state: TrackingState) {
        try {
            withTimeoutOrNull(ENDED_NOTIFY_TIMEOUT_MS) { notifier.onEndedSilently(state) }
        } catch (e: CancellationException) {
            // 只在本协程确实被取消（停止 / 换会话）时向上传播；通知器自己抛的取消异常（如任务被拒）照常结束会话
            currentCoroutineContext().ensureActive()
        } catch (_: Exception) {
        }
    }

    /**
     * 按车会话的一轮并发查询：只查标记车所在线路并全部收齐（不早停——还要用整份响应更新每辆车的位置），
     * 返回顺序与 [trackedLines] 一致；单线被取消只在整轮仍活跃时按单线失败结算，不拖死整轮。
     */
    private suspend fun runBusRound(cfg: BusPeriodCfg, tracked: List<TrackedBus>): List<Result<LineRealtime>> = coroutineScope {
        val roundContext = currentCoroutineContext()
        trackedLines(cfg, tracked).map { (_, line) ->
            async {
                try {
                    Result.success(queryBusLine(line))
                } catch (e: CancellationException) {
                    if (!roundContext.isActive) throw e
                    Result.failure(e)
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
        }.map { it.await() }
    }

    /**
     * 一轮并发批量查询：
     * - 仅当整轮上下文仍在活跃时单线被取消才按单线失败结算（防止单线自行取消拖死 30 分钟）；
     * - 任一线路率先命中即收齐当前已就绪分支命中并取消剩余慢线路。
     */
    private suspend fun runRoundStreaming(cfg: BusPeriodCfg, token: Long): RoundResult = coroutineScope {
        val roundContext = currentCoroutineContext()
        val replies = Channel<Pair<Int, Result<LineRealtime>>>(cfg.lines.size)
        cfg.lines.forEachIndexed { index, line ->
            launch {
                val res = try {
                    Result.success(queryBusLine(line))
                } catch (e: CancellationException) {
                    if (!roundContext.isActive) throw e
                    Result.failure(e)
                } catch (e: Exception) {
                    Result.failure(e)
                }
                replies.send(index to res)
            }
        }
        val collected = arrayOfNulls<Result<LineRealtime>>(cfg.lines.size)
        repeat(cfg.lines.size) {
            val (index, res) = replies.receive()
            collected[index] = res
            val realtime = res.getOrNull() ?: return@repeat
            val bounds = controlLock.withLock {
                if (token != activeToken || closedFlag.get()) return@withLock null
                val live = _state.value
                live.minMinutes to live.maxMinutes
            } ?: return@coroutineScope RoundResult.Cancelled
            val allHits = ArrayList<TrackingHit>()
            collectLineData(cfg.lines[index], realtime, bounds.first, bounds.second, hitsOut = allHits)
            if (allHits.isNotEmpty()) {
                while (true) {
                    val ready = replies.tryReceive().getOrNull() ?: break
                    // 早停排空队列时也要记账：这些线路已经返回，摘要里必须有它们（含失败线路的「查询失败」）
                    if (ready.first in collected.indices) collected[ready.first] = ready.second
                    val readyRt = ready.second.getOrNull() ?: continue
                    val readyLine = cfg.lines.getOrNull(ready.first) ?: continue
                    collectLineData(readyLine, readyRt, bounds.first, bounds.second, hitsOut = allHits)
                }
                coroutineContext.cancelChildren()
                return@coroutineScope RoundResult.EarlyHit(
                    RoundOutcome.Hit(allHits.sortedWith(compareBy({ it.minutes }, { it.line }))),
                    // 只有已返回的线路有结果；被取消的慢线留 null，不能冒充「查询失败」或「暂无车」
                    collected.toList(),
                )
            }
        }
        RoundResult.Completed(collected.indices.map { i -> collected[i] ?: Result.failure(CancellationException("missing")) })
    }

    private fun recovered(state: TrackingState) =
        state.copy(phase = TrackingPhase.TRACKING, consecutiveFailures = 0, errorAlertSent = false)

    companion object {
        /** 会话最长时长：满 30 分钟自动停止。 */
        const val SESSION_TIMEOUT_MS = 30L * 60_000L

        /** 连续全线失败达到此次数转异常态并发一次高优通知。 */
        const val FAILURE_ALERT_THRESHOLD = 3

        /** 按车会话的停服原因：标记车全部过站 / 失联，未响铃即结束（服务层据此补发静默收尾通知）。 */
        const val STOP_ALL_BUSES_GONE = "all buses gone"

        /** 静默收尾通知的等待上限：超过此时长仍未开始投递则放弃投递、照常结束会话（已在执行器上执行的投递不被打断）。 */
        const val ENDED_NOTIFY_TIMEOUT_MS = 2_000L
    }
}
