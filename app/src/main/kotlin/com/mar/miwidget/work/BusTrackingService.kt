package com.mar.miwidget.work

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.mar.miwidget.client.chelaile.queryLine
import com.mar.miwidget.config.BusTrackingSettings
import com.mar.miwidget.config.ConfigRepository
import com.mar.miwidget.config.DataStoreTripConfigPersistence
import com.mar.miwidget.config.VersionedTrips
import com.mar.miwidget.data.BusConfig
import com.mar.miwidget.data.retryReads
import com.mar.miwidget.debuglog.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** 命令执行结果：用于保护已有会话通知并避免拒绝路径破坏消费者状态。 */
internal sealed interface CommandOutcome {
    data object Applied : CommandOutcome
    data class Rejected(val reason: String) : CommandOutcome
    data class Failed(val error: Throwable) : CommandOutcome
}

/**
 * 纯 JVM 的服务命令与停服协调器（全部状态机决策都在主线程回调里串行完成）：
 * - 逐命令捕获非取消异常，保障唯一命令消费者永不因单条命令故障提前退出；
 * - 仅在入队成功时递增 [pendingCommands]，且每条命令严格仅一次结算待处理数；
 * - [onTimeout] / [onDestroy] 先使会话即时失效（不阻塞主线程等待网络/日志/通知 I/O），再清理前台与作用域。
 */
internal class TrackingServiceCoordinator(
    scope: CoroutineScope,
    private val postMain: (() -> Unit) -> Unit,
    private val startForeground: () -> Boolean,
    private val stopForeground: () -> Unit,
    private val stopSelf: (Int) -> Unit,
    private val stopSelfResult: (Int) -> Boolean,
    private val isSessionActive: () -> Boolean,
    private val onStartTrip: suspend (String?) -> Unit,
    private val onStopSession: suspend (String) -> Unit,
    private val onToggleBus: suspend (String, TrackedBus) -> Unit = { _, _ -> },
    private val onFinishSync: (String) -> Unit,
    private val onCommandError: (Throwable) -> Unit = {},
) {
    private sealed interface Cmd {
        data class Start(val startId: Int, val tripId: String?) : Cmd
        data class Stop(val startId: Int, val reason: String) : Cmd
        data class ToggleBus(val startId: Int, val tripId: String, val bus: TrackedBus) : Cmd
    }

    private val commands = Channel<Cmd>(Channel.UNLIMITED)
    private var latestStartId = 0
    private var pendingCommands = 0
    private var stoppedBySystem = false

    private val commandJob: Job = scope.launch {
        for (cmd in commands) {
            try {
                when (cmd) {
                    is Cmd.Start -> onStartTrip(cmd.tripId)
                    is Cmd.Stop -> onStopSession(cmd.reason)
                    is Cmd.ToggleBus -> onToggleBus(cmd.tripId, cmd.bus)
                }
            } catch (e: CancellationException) {
                if (!currentCoroutineContext().isActive || stoppedBySystem) throw e
                onCommandError(e)
            } catch (t: Throwable) {
                onCommandError(t)
            } finally {
                postMain { onCommandFinished() }
            }
        }
    }

    fun onStartCommand(action: String?, tripId: String?, startId: Int, bus: TrackedBus? = null) {
        if (stoppedBySystem) {
            stopSelf(startId)
            return
        }
        latestStartId = startId
        when (action) {
            BusTrackingService.ACTION_START -> {
                if (!startForeground()) {
                    stopSelf(startId)
                    return
                }
                enqueue(Cmd.Start(startId, tripId))
            }
            BusTrackingService.ACTION_TOGGLE_BUS -> {
                // 由 startForegroundService 拉起：先满足前台服务要求，再校验参数
                if (!startForeground()) {
                    stopSelf(startId)
                    return
                }
                if (tripId == null || bus == null) {
                    stopIfIdleOnMain()
                    return
                }
                enqueue(Cmd.ToggleBus(startId, tripId, bus))
            }
            BusTrackingService.ACTION_STOP -> {
                enqueue(Cmd.Stop(startId, "user"))
            }
            else -> stopIfIdleOnMain()
        }
    }

    private fun enqueue(cmd: Cmd) {
        if (commands.trySend(cmd).isSuccess) {
            pendingCommands++
        } else {
            stopIfIdleOnMain()
        }
    }

    fun onSessionStopped() {
        postMain { stopIfIdleOnMain() }
    }

    fun onTimeout(startId: Int) {
        shutdownOnMain("system timeout")
        stopSelf(startId)
    }

    fun onDestroy() {
        shutdownOnMain("destroy")
    }

    private fun shutdownOnMain(reason: String) {
        if (stoppedBySystem) return
        stoppedBySystem = true
        pendingCommands = 0
        commandJob.cancel()
        commands.close()
        onFinishSync(reason)
    }

    private fun onCommandFinished() {
        if (pendingCommands > 0) pendingCommands--
        stopIfIdleOnMain()
    }

    private fun stopIfIdleOnMain() {
        if (stoppedBySystem || pendingCommands > 0 || isSessionActive() || latestStartId <= 0) return
        if (stopSelfResult(latestStartId)) {
            stopForeground()
        }
    }
}

/**
 * 公交关注前台服务（`dataSync`）：持独立 [ChelaileClient] 与 [BusTrackingController]，
 * 全程不触碰 `StateStore` / `BusSnapshot` / `Widgets.signal`——关注查询与弹窗 / widget 的数据面完全隔离。
 */
class BusTrackingService : Service(), BusTrackingNotifier {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)
    private val serviceGen = nextServiceGen.incrementAndGet()
    private val latestAssignedErrorOwner = AtomicLong(0L)
    private var controller: BusTrackingController? = null
    private var coordinator: TrackingServiceCoordinator? = null
    private var tripsJob: Job? = null
    private var prefsJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        latestServiceGen.set(serviceGen)
        BusTrackingNotifications.ensureChannels(this)
        val client = BusHttp.newChelaileClient()
        val persistence = DataStoreTripConfigPersistence(applicationContext)
        val engine = BusTrackingController(
            scope = scope,
            queryBusLine = { client.queryLine(BusConfig.requestOf(it)) },
            readTrips = { readTripsSafely()?.trips },
            notifier = this,
            elapsed = SystemClock::elapsedRealtime,
        )
        controller = engine
        coordinator = TrackingServiceCoordinator(
            scope = scope,
            postMain = { block -> mainHandler.post(block) },
            startForeground = ::startForegroundSafely,
            stopForeground = ::stopForegroundSafely,
            stopSelf = ::stopSelf,
            stopSelfResult = ::stopSelfResult,
            isSessionActive = { engine.state.value.isActive },
            onStartTrip = { tripId -> handleStartOutcome(startOrToggle(tripId)) },
            onStopSession = { reason -> engine.stop(reason) },
            onToggleBus = { tripId, bus -> handleStartOutcome(toggleBus(tripId, bus)) },
            onFinishSync = ::finish,
            onCommandError = { t ->
                DebugLog.log(TAG, "command failed: ${t::class.java.simpleName}", priority = android.util.Log.WARN)
            },
        )
        tripsJob = scope.launch {
            persistence.changesVersioned().retryReads().collect { versioned ->
                if (engine.onTripsChanged(versioned.trips, versioned.generation)) {
                    DebugLog.log(TAG, "stopped: trip changed")
                }
            }
        }
        prefsJob = scope.launch {
            BusTrackingSettings.flowVersioned(applicationContext).collect { versioned ->
                engine.updatePrefs(versioned.prefs, versioned.version)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val bus = intent?.takeIf { it.action == ACTION_TOGGLE_BUS }?.let(::readBusExtra)
        coordinator?.onStartCommand(intent?.action, intent?.getStringExtra(EXTRA_TRIP_ID), startId, bus)
            ?: stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        handleTimeout(startId)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleTimeout(startId)
    }

    private fun handleTimeout(startId: Int) {
        tripsJob?.cancel()
        prefsJob?.cancel()
        coordinator?.onTimeout(startId) ?: run {
            finish("system timeout")
            stopSelf(startId)
        }
    }

    override fun onDestroy() {
        tripsJob?.cancel()
        prefsJob?.cancel()
        coordinator?.onDestroy() ?: finish("destroy")
        mainHandler.removeCallbacksAndMessages(null)
        scope.cancel()
        super.onDestroy()
    }

    // ---- 控制器异步事件回调（在进程唯一单线程通知执行器上串行执行，避免与销毁清理竞态并释放主/命令线程） ----

    private fun isCurrentServiceSession(state: TrackingState): Boolean =
        !closed.get() && latestServiceGen.get() == serviceGen && controller?.state?.value?.let {
            it.isActive && it.tripId == state.tripId && it.tripRevision == state.tripRevision &&
                it.startedAt == state.startedAt && it.trackedBuses == state.trackedBuses
        } == true

    private fun canCancelOngoing(): Boolean = latestServiceGen.get() == serviceGen && closed.get()

    private fun canPostError(state: TrackingState): Boolean =
        isCurrentServiceSession(state) &&
            controller?.isBeforeDeadline() != false &&
            controller?.state?.value?.phase == TrackingPhase.ERROR

    private fun canPostArrival(state: TrackingState): Boolean =
        isCurrentServiceSession(state) && controller?.isBeforeDeadline() != false

    override suspend fun onStateChanged(state: TrackingState): NotifyResult =
        withContext(BusTrackingNotifications.dispatcher) {
            BusTrackingNotifications.showOngoing(
                context = this@BusTrackingService,
                state = state,
                shouldPost = { isCurrentServiceSession(state) },
                canCancel = ::canCancelOngoing,
            )
        }

    override suspend fun onArrival(state: TrackingState, hits: List<TrackingHit>): NotifyResult {
        val receipt = currentCoroutineContext()[ArrivalReceipt]
        return withContext(BusTrackingNotifications.dispatcher) {
            BusTrackingNotifications.showArrival(
                context = this@BusTrackingService,
                state = state,
                hits = hits,
                onSubmitted = { receipt?.markSubmitted?.invoke() },
            ) {
                canPostArrival(state)
            }
        }
    }

    override suspend fun onError(state: TrackingState): NotifyResult =
        withContext(BusTrackingNotifications.dispatcher) {
            val ownerId = BusTrackingNotifications.nextErrorOwnerId()
            latestAssignedErrorOwner.accumulateAndGet(ownerId, ::maxOf)
            val result = BusTrackingNotifications.showError(
                context = this@BusTrackingService,
                state = state,
                ownerId = ownerId,
                shouldPost = { canPostError(state) },
            )
            if (!canPostError(state)) {
                BusTrackingNotifications.cancelError(this@BusTrackingService, maxOwnerId = ownerId)
            }
            result
        }

    override suspend fun onErrorCleared() {
        val maxOwner = latestAssignedErrorOwner.get()
        withContext(BusTrackingNotifications.dispatcher) {
            BusTrackingNotifications.cancelError(this@BusTrackingService, maxOwnerId = maxOwner)
        }
    }

    override suspend fun onStopped(last: TrackingState, reason: String) {
        // 停服信号优先通知协调器撤除前台，绝不排队等待可能阻塞的 2003 清理或 DebugLog 磁盘 IO
        coordinator?.onSessionStopped()
        val maxOwner = latestAssignedErrorOwner.get()
        BusTrackingNotifications.enqueueCancelErrorAndLog(applicationContext, maxOwner) {
            DebugLog.log(TAG, "stopped: $reason (${last.tripName})")
        }
    }

    /**
     * 按车会话静默收尾（标记车全部过站 / 失联）：引擎在**会话结束之前**调用，此时 [isCurrentServiceSession]
     * 仍成立、协调器不会判定空闲而抢先销毁本实例。在通知执行器上投递，与常驻通知串行；投递前于执行器线程再校验：
     * 本实例仍是当前实例，且期间没有被更新的关注会话取代。
     */
    override suspend fun onEndedSilently(state: TrackingState) {
        val myGen = serviceGen
        withContext(BusTrackingNotifications.dispatcher) {
            BusTrackingNotifications.showEndedSilently(applicationContext, state) {
                !closed.get() &&
                    latestServiceGen.get() == myGen &&
                    !BusTrackingNotifications.supersededByNewerSession(controller?.state?.value, state)
            }
        }
    }

    // ---- 内部 ----

    private suspend fun startOrToggle(tripId: String?): CommandOutcome {
        val engine = controller ?: return CommandOutcome.Rejected("no controller")
        val versionedTrips = readTripsSafely()
            ?: return CommandOutcome.Rejected("trip unreadable")
        val trip = versionedTrips.trips.firstOrNull { it.id == tripId && it.lines.isNotEmpty() }
            ?: return CommandOutcome.Rejected("trip missing or no lines")
        val versionedPrefs = BusTrackingSettings.readVersioned(applicationContext)
        val active = engine.toggle(
            trip = trip,
            prefs = versionedPrefs.prefs,
            prefsStorageVersion = versionedPrefs.version,
            tripsGeneration = versionedTrips.generation,
        )
        DebugLog.log(TAG, if (active) "started: ${trip.name}" else "stopped by toggle")
        return CommandOutcome.Applied
    }

    /** 标记 / 取消标记一辆车（按车关注）：命令在协调器的单一消费者里串行执行，权限门控已在 UI 层完成。 */
    private suspend fun toggleBus(tripId: String, bus: TrackedBus): CommandOutcome {
        val engine = controller ?: return CommandOutcome.Rejected("no controller")
        val versionedTrips = readTripsSafely()
            ?: return CommandOutcome.Rejected("trip unreadable")
        val trip = versionedTrips.trips.firstOrNull { it.id == tripId && it.lines.isNotEmpty() }
            ?: return CommandOutcome.Rejected("trip missing or no lines")
        val versionedPrefs = BusTrackingSettings.readVersioned(applicationContext)
        val wasTracked = engine.state.value.let { it.isActive && it.tripId == tripId && it.trackedBuses.any { b -> b.busId == bus.busId } }
        val active = engine.toggleBus(
            trip = trip,
            bus = bus,
            prefs = versionedPrefs.prefs,
            prefsStorageVersion = versionedPrefs.version,
            tripsGeneration = versionedTrips.generation,
        )
        // 返回 false 且点的本就不是已标记车 → 引擎拒绝了（标记车不在行程线路上 / 行程版本过旧），会话未变
        return if (active) {
            DebugLog.log(TAG, "bus tracking: ${trip.name} ${bus.line}")
            CommandOutcome.Applied
        } else if (wasTracked) {
            DebugLog.log(TAG, "stopped: all buses unmarked")
            CommandOutcome.Applied
        } else {
            CommandOutcome.Rejected("bus not on trip lines: ${bus.line}")
        }
    }

    private suspend fun handleStartOutcome(outcome: CommandOutcome) {
        if (outcome is CommandOutcome.Rejected && !closed.get()) {
            DebugLog.log(TAG, "start rejected: ${outcome.reason}")
            // 若已有会话 A 在运行，B 被拒绝时必须恢复 A 的常驻通知（含「停止」操作），不能卡在占位文案
            controller?.state?.value?.takeIf { it.isActive }?.let { active ->
                withContext(BusTrackingNotifications.dispatcher) {
                    BusTrackingNotifications.showOngoing(
                        context = this@BusTrackingService,
                        state = active,
                        shouldPost = { isCurrentServiceSession(active) },
                        canCancel = ::canCancelOngoing,
                    )
                }
            }
        }
    }

    private fun startForegroundSafely(): Boolean {
        val activeState = controller?.state?.value?.takeIf { it.isActive }
        val notification = if (activeState != null) {
            BusTrackingNotifications.ongoingNotification(this, activeState)
        } else {
            BusTrackingNotifications.placeholder(this)
        }
        return try {
            ServiceCompat.startForeground(
                this,
                BusTrackingNotifications.NOTIF_ID_ONGOING,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
            true
        } catch (e: Exception) {
            DebugLog.log(TAG, "startForeground failed: ${e::class.java.simpleName}", priority = android.util.Log.WARN)
            false
        }
    }

    private fun stopForegroundSafely() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    /** 同步即时收尾：主线程只做内存态失效与撤前台；2003/2001 撤除与日志异步投递至进程单线程执行器。 */
    private fun finish(reason: String) {
        closed.set(true)
        controller?.shutdownNow(reason)
        stopForegroundSafely()
        val myGen = serviceGen
        BusTrackingNotifications.finishAsync(
            context = applicationContext,
            maxErrorOwnerId = latestAssignedErrorOwner.get(),
            canCancelOngoing = { latestServiceGen.get() == myGen },
            afterCleanup = {
                DebugLog.log(TAG, "stopped: $reason")
            },
        )
    }

    private suspend fun readTripsSafely(): VersionedTrips? = try {
        ConfigRepository.fromContext(applicationContext).tripsVersioned()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        DebugLog.log(TAG, "read trips failed: ${e::class.java.simpleName}", priority = android.util.Log.WARN)
        null
    }

    companion object {
        const val TAG = "BusTrackingService"
        const val ACTION_START = "com.mar.miwidget.action.BUS_TRACKING_START"
        const val ACTION_STOP = "com.mar.miwidget.action.BUS_TRACKING_STOP"
        const val ACTION_TOGGLE_BUS = "com.mar.miwidget.action.BUS_TRACKING_TOGGLE_BUS"
        const val EXTRA_TRIP_ID = "trip_id"
        const val EXTRA_LINE_INDEX = "line_index"
        const val EXTRA_LINE = "line"
        const val EXTRA_BUS_ID = "bus_id"

        private val nextServiceGen = AtomicLong(0L)
        private val latestServiceGen = AtomicLong(0L)

        fun start(context: Context, tripId: String) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, BusTrackingService::class.java).setAction(ACTION_START).putExtra(EXTRA_TRIP_ID, tripId),
            )
        }

        /** 标记 / 取消标记一辆车：服务不在时先拉起前台服务，命令由服务端串行处理。 */
        fun toggleBus(context: Context, tripId: String, bus: TrackedBus) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, BusTrackingService::class.java)
                    .setAction(ACTION_TOGGLE_BUS)
                    .putExtra(EXTRA_TRIP_ID, tripId)
                    .putExtra(EXTRA_LINE_INDEX, bus.lineIndex ?: -1)
                    .putExtra(EXTRA_LINE, bus.line)
                    .putExtra(EXTRA_BUS_ID, bus.busId),
            )
        }

        private fun readBusExtra(intent: Intent): TrackedBus? {
            val busId = intent.getStringExtra(EXTRA_BUS_ID) ?: return null
            val line = intent.getStringExtra(EXTRA_LINE) ?: return null
            val index = intent.getIntExtra(EXTRA_LINE_INDEX, -1)
            return TrackedBus(line = line, busId = busId, lineIndex = index.takeIf { it >= 0 })
        }

        fun stop(context: Context) {
            context.startService(Intent(context, BusTrackingService::class.java).setAction(ACTION_STOP))
        }
    }
}
