package com.mar.miwidget.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.mar.miwidget.R
import com.mar.miwidget.data.DetailContract
import com.mar.miwidget.data.OpenIntent
import com.mar.miwidget.data.Target
import com.mar.miwidget.data.WaitLabels
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** 通知投递结果：由适配器反馈给关注控制器，避免系统关闭权限/渠道或临时失败时误记为已送达。 */
enum class NotifyResult {
    Submitted,
    PermissionOrChannelDisabled,
    Failed,
}

/** 异常通知 (2003) 归属守卫：仅在进程唯一单线程通知执行器内读写，防止旧会话清理误撤新会话已发通知。 */
internal class ErrorOwnerGuard {
    var lastPostedOwner: Long = 0L
        private set

    fun onPosted(ownerId: Long) {
        lastPostedOwner = maxOf(lastPostedOwner, ownerId)
    }

    fun shouldCancelOnPostAbort(ownerId: Long): Boolean {
        if (lastPostedOwner != ownerId) return false
        lastPostedOwner = 0L
        return true
    }

    fun shouldCancel(maxOwnerId: Long): Boolean {
        if (lastPostedOwner > maxOwnerId) return false
        lastPostedOwner = 0L
        return true
    }
}

/**
 * 会话通知的归属标记（纯 JVM）：记录最近一条**实际投出**的会话通知（常驻 2001 或静默收尾 2004）属于哪场会话
 * （[TrackingState.startedAt]）。常驻通知只在换到**另一场**会话时才撤掉上一场的静默收尾通知——同一场会话内
 * 迟到的常驻通知（如首条 `StateChanged` 晚于收尾通知入队）不动它，否则会把刚投出的 2004 删掉、状态栏什么都不剩。
 * 只在通知执行器线程使用。
 */
internal class SessionNoticeMarker {
    /** 最近一条实际投出的会话通知所属的会话；null = 本进程还没投过任何会话通知。 */
    var lastPostedStartedAt: Long? = null
        private set

    /** 静默收尾通知已实际投出：此后本场会话的常驻通知不再把它当作「上一场」。 */
    fun onEndedPosted(startedAt: Long) {
        lastPostedStartedAt = startedAt
    }

    /** 常驻通知已实际投出；返回是否要撤掉上一场会话的静默收尾通知。 */
    fun onOngoingPosted(startedAt: Long): Boolean {
        val replacesEnded = lastPostedStartedAt != startedAt
        lastPostedStartedAt = startedAt
        return replacesEnded
    }
}

/**
 * 公交关注的三个通知渠道与四条通知：
 * - [CHANNEL_ONGOING]（低重要性、静默）常驻前台通知 [NOTIF_ID_ONGOING]：`ongoing` + `onlyAlertOnce`，
 *   正常态 / 异常态两种文案（折叠态只放实时状态与身份，参数行仅在展开态 BigTextStyle；时间戳 = 最近一轮轮询时刻），
 *   带「停止」动作（[BusTrackingService.ACTION_STOP]），点正文打开弹窗；
 * - [CHANNEL_ARRIVAL] 到站命中 [NOTIF_ID_ARRIVAL]、[CHANNEL_ERROR] 连续失败 [NOTIF_ID_ERROR]，
 *   均 `autoCancel`，点开弹窗并选中对应行程。
 *
 * 文案全部是纯函数（便于单测），Android 部分只在 build / notify 里。
 */
object BusTrackingNotifications {
    const val CHANNEL_ONGOING = "bus_tracking_ongoing"
    const val CHANNEL_ARRIVAL = "bus_tracking_arrival"
    const val CHANNEL_ERROR = "bus_tracking_alert"

    const val NOTIF_ID_ONGOING = 2001
    const val NOTIF_ID_ARRIVAL = 2002
    const val NOTIF_ID_ERROR = 2003

    /** 按车会话静默收尾通知：标记车全部过站 / 失联，不响铃。 */
    const val NOTIF_ID_ENDED = 2004

    private const val REQUEST_STOP = 0x4201
    private const val REQUEST_ONGOING = 0x4202
    private const val REQUEST_ARRIVAL = 0x4203
    private const val REQUEST_ERROR = 0x4204
    private const val REQUEST_ENDED = 0x4205

    /** 收尾通知的时刻来源（测试可替换）。 */
    internal var nowMs: () -> Long = System::currentTimeMillis

    /** 进程唯一的单线程后台通知执行器（脱离 Service 作用域生命周期），串行化投递与清理。 */
    private val notifyExecutor = ThreadPoolExecutor(
        1,
        1,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
        ThreadFactory { r -> Thread(r, "bus-tracking-notify").apply { isDaemon = true } },
    ).apply { allowCoreThreadTimeOut(true) }

    val dispatcher: CoroutineDispatcher = notifyExecutor.asCoroutineDispatcher()

    private val nextOwnerId = AtomicLong(0L)
    private val errorOwnerGuard = ErrorOwnerGuard()

    fun nextErrorOwnerId(): Long = nextOwnerId.incrementAndGet()

    // ---- 文案（纯函数） ----
    //
    // 呈现分层（按变化频率）：实时状态（每轮轮询都变）> 身份与新鲜度（开始 / 每轮变）> 参数（用户设置才变）。
    // 常驻通知折叠态只放前两层，参数行只在展开态（BigTextStyle）出现；查询时刻不写进正文，交给 setWhen(polledAt)。

    /** 身份层：按车会话讲标记了几辆，整行程会话讲关注整个行程。 */
    fun trackingIdentity(state: TrackingState): String =
        if (state.isByBus) "标记 ${state.trackedBuses.size} 辆 · ${state.tripName}" else "关注整个行程 · ${state.tripName}"

    /** 参数层：按车只看上限（ADR-10），不写下限；整行程写区间。只在展开态出现。 */
    fun trackingParams(state: TrackingState): String =
        if (state.isByBus) "${state.maxMinutes} 分内提醒 · 每 ${state.intervalMinutes} 分查询"
        else "${state.minMinutes}–${state.maxMinutes} 分提醒 · 每 ${state.intervalMinutes} 分查询"

    /** 实时状态层：最近一轮各车位置（按标记顺序 / 每线最近一辆）。首轮查询完成前为空串；失败轮也会给出「查询失败」。 */
    fun trackingStatus(state: TrackingState): String =
        state.watch.joinToString(WaitLabels.SEP) { watchText(it) }

    /** 单一关注对象（按车 N=1 且已有本轮结果）：只有这时标题才放它的实时状态（含「查询失败」/「暂未查到」）。 */
    private fun singleFocus(state: TrackingState): Boolean =
        state.isByBus && state.trackedBuses.size == 1 && state.watch.size == 1

    /** 常驻通知标题：异常态讲失败；单一关注对象时直接上车况；其余退回身份。 */
    fun ongoingTitle(state: TrackingState): String = when {
        state.phase == TrackingPhase.ERROR -> "关注异常 · ${state.tripName}"
        !state.isActive -> "正在关注 · ${state.tripName}"
        singleFocus(state) -> watchText(state.watch[0])
        else -> trackingIdentity(state)
    }

    /** 常驻通知折叠态正文：不含参数。单一关注对象时放身份，其余放各车位置（没有车况时回落身份，不出现空正文）。 */
    fun ongoingText(state: TrackingState): String = when {
        state.phase == TrackingPhase.ERROR -> "连续 ${state.consecutiveFailures} 次查询失败，仍在每${state.intervalMinutes}分重试"
        !state.isActive -> ""
        singleFocus(state) -> trackingIdentity(state)
        // 首轮尚未回来才说「查询中」；首轮就全线失败时 watch 里已有「查询失败」，不能再说查询中
        else -> trackingStatus(state).ifEmpty { if (state.polledAt <= 0L) "查询中…" else trackingIdentity(state) }
    }

    /** 常驻通知展开态（BigTextStyle.bigText）：折叠态正文 + 换行 + 参数行；异常态不带参数行，未在关注只剩参数行。 */
    fun ongoingBigText(state: TrackingState): String {
        if (state.phase == TrackingPhase.ERROR) return ongoingText(state)
        val text = ongoingText(state)
        return if (text.isEmpty()) trackingParams(state) else "$text\n${trackingParams(state)}"
    }

    /** 常驻通知的时间戳来源：最近一轮轮询时刻；尚无有效轮询（首轮未回来 / 按车会话首轮起就全线失败）为 null，此时隐藏系统时间戳。 */
    internal fun ongoingWhen(state: TrackingState): Long? = state.polledAt.takeIf { it > 0L }

    /** 单辆车在摘要里的写法：`B8 还有2站 5分` / `183路 5分` / `B8 已过站` / `B8 暂未查到` / `183路 查询失败` / `183路 暂无车`。
     *  已过站不受线路查询失败影响；其余情况下本轮线路查询失败一律写「查询失败」，不拿上一轮的位置冒充本轮结果。 */
    internal fun watchText(bus: WatchBus): String = when {
        bus.status == TrackedBusStatus.PASSED -> "${bus.line} 已过站"
        bus.failed -> "${bus.line} 查询失败"
        bus.status == TrackedBusStatus.MISSING -> "${bus.line} 暂未查到"
        bus.minutes == null -> "${bus.line} 暂无车"
        bus.stopsAway != null && bus.stopsAway > 0 -> "${bus.line} 还有${bus.stopsAway}站 ${WaitLabels.waitLabel(bus.minutes)}"
        else -> "${bus.line} ${WaitLabels.waitLabel(bus.minutes)}"
    }

    /** 墙钟时刻 `HH:mm`（关注栏 / 静默收尾通知用；不依赖 ui 层的 Fmt）。 */
    internal fun hhmm(epochMs: Long, zone: ZoneId): String =
        DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(epochMs).atZone(zone))

    fun arrivalTitle(state: TrackingState): String = "${state.tripName} · 车辆即将到站"

    /** 命中线路与分钟：`B8 5分 · 183路 7分`；0 分显示「进站」；按车命中带距目标站剩余站数：`B8 还有2站 5分`。 */
    fun arrivalText(hits: List<TrackingHit>): String =
        hits.joinToString(WaitLabels.SEP) { hit ->
            val stops = hit.stopsAway?.takeIf { it > 0 }?.let { "还有${it}站 " }.orEmpty()
            "${hit.line} $stops${WaitLabels.waitLabel(hit.minutes)}"
        }

    /** 按车会话静默收尾（标记车全部过站 / 失联）的标题与正文。 */
    fun endedTitle(state: TrackingState): String = "${state.tripName} · 关注已结束"

    fun endedText(state: TrackingState): String {
        val buses = state.watch.joinToString(WaitLabels.SEP) { watchText(it) }
        return "$buses · 标记的车辆已过站或已查不到，未再提醒"
    }

    fun errorTitle(state: TrackingState): String = "${state.tripName} · 查询连续失败"

    fun errorText(state: TrackingState): String =
        "已连续 ${state.consecutiveFailures} 次查询失败，将继续按每 ${state.intervalMinutes} 分钟尝试"

    // ---- 渠道 / 通知 ----

    /** 首项为延迟，之后交替为震动和停顿时长（毫秒）。null 表示旧渠道不存在，默认开启。 */
    internal fun arrivalVibration(previouslyEnabled: Boolean?): LongArray? =
        if (previouslyEnabled == false) null else longArrayOf(0, 600, 200, 180, 200, 600)

    /** 原共享渠道保留给查询失败。仅首次创建到站渠道时继承旧设置，之后由系统管理。 */
    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ONGOING, "公交关注进行中", NotificationManager.IMPORTANCE_LOW).apply {
                description = "关注期间的常驻状态，不出声"
                setShowBadge(false)
            },
        )
        val previous = manager.getNotificationChannel(CHANNEL_ERROR)
        val defaultSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        if (manager.getNotificationChannel(CHANNEL_ARRIVAL) == null) {
            val importance = previous?.importance ?: NotificationManager.IMPORTANCE_HIGH
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ARRIVAL, "公交到站提醒", importance).apply {
                    description = "车辆即将到站，默认长短长震动"
                    vibrationPattern = arrivalVibration(previous?.shouldVibrate())
                    // 已有渠道的 null 铃声表示用户选择了静音。
                    if (previous == null) setSound(defaultSound, attributes)
                    else setSound(previous.sound, previous.audioAttributes)
                },
            )
        }
        val error = previous ?: NotificationChannel(
            CHANNEL_ERROR, "公交查询失败", NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            enableVibration(true)
            setSound(defaultSound, attributes)
        }
        error.name = "公交查询失败"
        error.description = "公交关注连续查询失败"
        manager.createNotificationChannel(error)
    }

    /** `startForeground` 必须同步调用的占位通知：读配置之前先满足前台服务要求。 */
    fun placeholder(context: Context): Notification = ongoing(context)
        .setContentTitle("公交关注")
        .setContentText("正在启动关注…")
        .build()

    /**
     * 构建常驻通知：标题 / 折叠态正文只放实时状态与身份，参数行只在展开态（BigTextStyle）；
     * 时间戳取最近一轮轮询时刻 [ongoingWhen]（只在这里设置，共用的 [ongoing] builder 与占位 / 2004 不受影响）；
     * 还没有有效轮询时不显示系统时间戳——否则每次重建都会换成「现在」，看起来像刚查过。
     * 带「停止」动作；已存在活动会话时也可直接用于保底前台通知。
     */
    fun ongoingNotification(context: Context, state: TrackingState): Notification = ongoing(context)
        .setContentTitle(ongoingTitle(state))
        .setContentText(ongoingText(state))
        .setStyle(NotificationCompat.BigTextStyle().bigText(ongoingBigText(state)))
        .also { b -> ongoingWhen(state)?.let { b.setWhen(it).setShowWhen(true) } ?: b.setShowWhen(false) }
        .setContentIntent(detailIntent(context, state.tripId, REQUEST_ONGOING))
        .addAction(0, "停止", stopIntent(context))
        .build()

    /**
     * 按车会话静默收尾（[BusTrackingController.STOP_ALL_BUSES_GONE]）：走静默的常驻渠道、不响铃、可划掉，
     * 停服清理不撤除它（留给用户看）。由 [BusTrackingService.onEndedSilently] 在会话结束前、在本进程唯一的
     * 通知执行器上投递，与常驻通知的投递 / 撤除严格串行；[shouldPost] 在真正 `notify` 之前于执行器线程校验。
     */
    fun showEndedSilently(
        context: Context,
        state: TrackingState,
        zone: ZoneId = ZoneId.systemDefault(),
        shouldPost: () -> Boolean = { true },
    ): NotifyResult {
        val text = "${hhmm(nowMs(), zone)} ${endedText(state)}"
        val notification = ongoing(context)
            .setOngoing(false)
            .setAutoCancel(true)
            .setContentTitle(endedTitle(state))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(detailIntent(context, state.tripId, REQUEST_ENDED))
            .build()
        return notify(
            context = context,
            channelId = CHANNEL_ONGOING,
            id = NOTIF_ID_ENDED,
            notification = notification,
            shouldPost = shouldPost,
            canCancel = { false },
            recheckAfterNotify = false,
            // 记下归属：本场会话迟到的常驻通知不会再把它当作「上一场」而撤掉
            onPosted = { sessionNotice.onEndedPosted(state.startedAt) },
        )
    }

    /** 会话通知的归属标记（最近一条实际投出的 2001 / 2004 属于哪场会话）；只在通知执行器线程读写。 */
    private val sessionNotice = SessionNoticeMarker()

    /**
     * 结束中的会话（[ended]）是否已被更新的关注会话取代：当前有活动会话且不是同一场。
     * 取代后不再补发静默收尾通知——新会话的首条常驻通知才是状态栏上的当前状态。
     */
    internal fun supersededByNewerSession(current: TrackingState?, ended: TrackingState): Boolean =
        current?.isActive == true && current.startedAt != ended.startedAt

    /**
     * 常驻通知：正常态 / 异常态文案 + 「停止」动作；与前台服务同一 id，更新即替换。
     * 新会话的首条常驻通知投出之后才撤除上一场关注的静默收尾通知（不留两者都不在的空档）；
     * 本次没有真正投出（[shouldPost] 未通过）时既不记会话、也不动 2004。
     */
    fun showOngoing(
        context: Context,
        state: TrackingState,
        shouldPost: () -> Boolean = { true },
        canCancel: () -> Boolean = shouldPost,
    ): NotifyResult {
        return notify(
            context = context,
            channelId = CHANNEL_ONGOING,
            id = NOTIF_ID_ONGOING,
            notification = ongoingNotification(context, state),
            shouldPost = shouldPost,
            canCancel = canCancel,
            onPosted = {
                if (sessionNotice.onOngoingPosted(state.startedAt)) cancelEnded(context)
            },
        )
    }

    /** 撤掉静默收尾通知（2004）：新的关注会话开始时由常驻通知取代它。 */
    fun cancelEnded(context: Context) {
        try {
            NotificationManagerCompat.from(context).cancel(NOTIF_ID_ENDED)
        } catch (_: Exception) {
        }
    }

    /** 到站命中：高优先级，自动消失。仅在提交前校验期限，一旦 `notify()` 成功即视为 Submitted。 */
    fun showArrival(
        context: Context,
        state: TrackingState,
        hits: List<TrackingHit>,
        onSubmitted: () -> Unit = {},
        shouldPost: () -> Boolean = { true },
    ): NotifyResult {
        val text = arrivalText(hits)
        val notification = alert(context, CHANNEL_ARRIVAL)
            .setSmallIcon(R.drawable.ic_arrival)
            .setColor(ContextCompat.getColor(context, R.color.arrival_accent))
            .setLargeIcon(ContextCompat.getDrawable(context, R.drawable.ic_arrival_large)?.toBitmap())
            .setContentTitle(arrivalTitle(state))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(detailIntent(context, state.tripId, REQUEST_ARRIVAL))
            .build()
        return notify(
            context = context,
            channelId = CHANNEL_ARRIVAL,
            id = NOTIF_ID_ARRIVAL,
            notification = notification,
            shouldPost = shouldPost,
            canCancel = { false },
            recheckAfterNotify = false,
            onPosted = onSubmitted,
        )
    }

    /** 连续失败：高优先级，自动消失；恢复或停服时 [cancelError]。 */
    fun showError(
        context: Context,
        state: TrackingState,
        ownerId: Long = nextErrorOwnerId(),
        shouldPost: () -> Boolean = { true },
    ): NotifyResult {
        val notification = alert(context, CHANNEL_ERROR)
            .setContentTitle(errorTitle(state))
            .setContentText(errorText(state))
            .setContentIntent(detailIntent(context, state.tripId, REQUEST_ERROR))
            .build()
        return notify(
            context = context,
            channelId = CHANNEL_ERROR,
            id = NOTIF_ID_ERROR,
            notification = notification,
            shouldPost = shouldPost,
            canCancel = { errorOwnerGuard.shouldCancelOnPostAbort(ownerId) },
            onPosted = { errorOwnerGuard.onPosted(ownerId) },
        )
    }

    /** 撤掉异常通知：恢复成功、会话被替换或停服时调用。到站通知（2002）停服后保留给用户看。 */
    fun cancelError(context: Context, maxOwnerId: Long = Long.MAX_VALUE) {
        if (!errorOwnerGuard.shouldCancel(maxOwnerId)) return
        try {
            NotificationManagerCompat.from(context).cancel(NOTIF_ID_ERROR)
        } catch (_: Exception) {
        }
    }

    /** 撤掉常驻通知（停服/销毁竞态兜底）。 */
    fun cancelOngoing(context: Context) {
        try {
            NotificationManagerCompat.from(context).cancel(NOTIF_ID_ONGOING)
        } catch (_: Exception) {
        }
    }

    /** 异步撤掉异常通知并按序记录日志（停服回调专用，不让 coordinator.onSessionStopped 等待阻塞的清理/磁盘队列）。 */
    fun enqueueCancelErrorAndLog(
        context: Context,
        maxErrorOwnerId: Long,
        afterCancel: () -> Unit = {},
    ) {
        val appCtx = context.applicationContext
        notifyExecutor.execute {
            try {
                cancelError(appCtx, maxErrorOwnerId)
            } finally {
                afterCancel()
            }
        }
    }

    /**
     * 主线程 `finish()` 专用异步收尾：脱离服务作用域在单线程执行器内按序撤除 2003 / 2001 并落盘日志，
     * 不阻塞主线程也不受新服务实例重启干扰。
     */
    fun finishAsync(
        context: Context,
        maxErrorOwnerId: Long,
        canCancelOngoing: () -> Boolean,
        afterCleanup: () -> Unit = {},
    ) {
        val appCtx = context.applicationContext
        notifyExecutor.execute {
            try {
                cancelError(appCtx, maxErrorOwnerId)
                if (canCancelOngoing()) {
                    cancelOngoing(appCtx)
                }
            } finally {
                afterCleanup()
            }
        }
    }

    // ---- 内部 ----

    /** 常驻：ongoing + onlyAlertOnce，低优先级静默。 */
    private fun ongoing(context: Context): NotificationCompat.Builder =
        NotificationCompat.Builder(context, CHANNEL_ONGOING)
            .setSmallIcon(R.drawable.ic_bus)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)

    /** 高优：响铃 / 震动 / 横幅由渠道重要性决定，通知本身不静默。 */
    private fun alert(context: Context, channelId: String): NotificationCompat.Builder =
        NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_bus)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)

    /** 打开弹窗：公交页、只打开不拉取、选中 [tripId]（按最新版本匹配）。 */
    private fun detailIntent(context: Context, tripId: String?, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            Intent().apply {
                setClassName(context, DetailContract.ACTIVITY_CLASS)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(DetailContract.EXTRA_TARGET, Target.BUS.name)
                putExtra(DetailContract.EXTRA_OPEN_INTENT, OpenIntent.OpenOnly.name)
                putExtra(DetailContract.EXTRA_TRIP_ID, tripId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun stopIntent(context: Context): PendingIntent =
        PendingIntent.getService(
            context,
            REQUEST_STOP,
            Intent(context, BusTrackingService::class.java).setAction(BusTrackingService.ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun notify(
        context: Context,
        channelId: String,
        id: Int,
        notification: Notification,
        shouldPost: () -> Boolean = { true },
        canCancel: () -> Boolean = { false },
        recheckAfterNotify: Boolean = true,
        onPosted: () -> Unit = {},
    ): NotifyResult {
        if (!shouldPost()) return NotifyResult.Failed
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return NotifyResult.PermissionOrChannelDisabled
        }
        val compat = NotificationManagerCompat.from(context)
        if (!compat.areNotificationsEnabled()) {
            return NotifyResult.PermissionOrChannelDisabled
        }
        val channel = context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(channelId)
        if (channel != null && channel.importance == NotificationManager.IMPORTANCE_NONE) {
            return NotifyResult.PermissionOrChannelDisabled
        }
        if (!shouldPost()) return NotifyResult.Failed
        return try {
            compat.notify(id, notification)
            onPosted()
            if (recheckAfterNotify && !shouldPost()) {
                if (canCancel()) {
                    try {
                        compat.cancel(id)
                    } catch (_: Exception) {
                    }
                }
                NotifyResult.Failed
            } else {
                NotifyResult.Submitted
            }
        } catch (_: SecurityException) {
            NotifyResult.PermissionOrChannelDisabled
        } catch (_: Exception) {
            NotifyResult.Failed
        }
    }
}
