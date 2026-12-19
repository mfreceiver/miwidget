package com.mar.miwidget.ui.dialog

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.mar.miwidget.config.BusTrackingPrefs
import com.mar.miwidget.config.BusTrackingSettings
import com.mar.miwidget.data.DialogSelection
import com.mar.miwidget.data.OpenIntent
import com.mar.miwidget.data.ProjectionInput
import com.mar.miwidget.data.Projections
import com.mar.miwidget.data.ResourceKey
import com.mar.miwidget.data.Target
import com.mar.miwidget.ui.ArrivalLine
import com.mar.miwidget.ui.DialogText
import com.mar.miwidget.ui.MainActivity
import com.mar.miwidget.work.BusTrackingService
import com.mar.miwidget.work.BusTrackingStore
import com.mar.miwidget.work.TrackedBus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.ZoneId

@Composable
internal fun DetailScreen(
    target: Target,
    openIntent: OpenIntent,
    desktopKey: ResourceKey.Bus?,
    notifiedTripId: String?,
    foreground: Boolean,
    resumeTick: Int,
) {
    val context = LocalContext.current
    val coordinator = LocalRequestCoordinator.current
    val inputsFlow = LocalInputsFlow.current
    val scope = rememberCoroutineScope()
    val zone = ZoneId.systemDefault()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    fun sampleNow(): Long = System.currentTimeMillis().also { now = it }

    val input by remember(context, inputsFlow) { inputsFlow(context) }.collectAsState(ProjectionInput())
    var openConsumed by rememberSaveable { mutableStateOf(false) }
    var selTripId by rememberSaveable { mutableStateOf<String?>(null) }
    var selSlotStart by rememberSaveable { mutableStateOf<Long?>(null) }
    var selRevision by rememberSaveable { mutableStateOf<Long?>(null) }
    var manual by rememberSaveable { mutableStateOf(false) }
    var quotaRevision by rememberSaveable { mutableStateOf<Long?>(null) }
    var quotaBaseline by rememberSaveable { mutableStateOf<Long?>(null) }
    var quotaReceiptAt by rememberSaveable { mutableStateOf<Long?>(null) }

    val saved = DialogSession(
        target = target,
        selection = DialogActions.parseRetrySelection(selTripId, selSlotStart, selRevision),
        manual = manual,
        openConsumed = openConsumed,
        quotaBaseline = quotaRevision?.let { QuotaRefreshBaseline(it, quotaBaseline) },
    )

    fun applySession(session: DialogSession) {
        selTripId = session.selection?.tripId
        selSlotStart = session.selection?.slotStart
        selRevision = session.selection?.revision
        manual = session.manual
        openConsumed = session.openConsumed
        quotaRevision = session.quotaBaseline?.revision
        quotaBaseline = session.quotaBaseline?.queriedAt
    }

    val session = saved.revalidate(input, now, zone)
    LaunchedEffect(saved, session) {
        if (session != saved) applySession(session)
    }

    val ready = saved.isReady(input)
    LaunchedEffect(foreground, ready, openConsumed) {
        if (!foreground || openConsumed || !ready) return@LaunchedEffect
        val hint = if (target == Target.BUS) DialogActions.readHint(context, input.state?.busFocus) else null
        val (opened, commands) = saved.consumeOpen(input, openIntent, desktopKey, hint, sampleNow(), zone, notifiedTripId)
        applySession(opened)
        commands.forEach { it.dispatch(context, coordinator) }
    }

    val projection = Projections.dialog(input, DialogSelection(target, session.selection), now, zone)
    val queriedAt = projection.quota.queriedAt
    val quotaCompleted = session.quotaBaseline?.completed(projection.quota) == true
    val showQuotaReceipt = quotaCompleted && (quotaReceiptAt == null || quotaReceiptAt == queriedAt)
    LaunchedEffect(quotaCompleted, queriedAt) {
        if (quotaCompleted && quotaReceiptAt == null) quotaReceiptAt = queriedAt
    }

    fun refresh() {
        val at = sampleNow()
        val (next, commands) = session.refresh(input, at, zone)
        if (target == Target.QUOTA && commands.isNotEmpty()) quotaReceiptAt = null
        applySession(next)
        commands.forEach { it.dispatch(context, coordinator) }
    }

    LaunchedEffect(foreground, resumeTick) {
        if (!foreground) return@LaunchedEffect
        while (true) {
            sampleNow()
            delay(30_000)
        }
    }

    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val enter by animateFloatAsState(
        if (shown) 1f else 0f,
        tween(220, easing = FastOutSlowInEasing),
        label = "enter",
    )

    fun openSettings(page: String) {
        context.startActivity(
            Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_PAGE, page),
        )
    }

    val tracking by BusTrackingStore.state.collectAsState()
    val trackingNotice by BusTrackingStore.notice.collectAsState()
    val trackingPrefs by remember(context) { BusTrackingSettings.flow(context) }
        .collectAsState(BusTrackingSettings.DEFAULTS)
    var showTrackingPrefs by rememberSaveable { mutableStateOf(false) }
    var showNotifGuide by rememberSaveable { mutableStateOf(false) }
    var notifGuideShown by rememberSaveable { mutableStateOf(false) }
    var pendingTrackTripId by rememberSaveable { mutableStateOf<String?>(null) }
    /** 等通知权限结果期间挂起的按车标记（行程 + 车辆）。 */
    var pendingBusToggle by rememberSaveable(stateSaver = PendingBusToggle.saver) { mutableStateOf<PendingBusToggle?>(null) }

    fun notificationsEnabled(): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()
    fun postNotificationsGranted(): Boolean? =
        if (Build.VERSION.SDK_INT >= 33) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else null

    // 直接启动 / 替换会话，不再先看「是否已在关注」：按车期间点行程铃铛 = 同行程升级为整行程（不停服），
    // 别的行程则是切换；要停整行程关注只走 [toggleTracking] 的 STOP 分支
    fun startTracking(tripId: String) {
        BusTrackingService.start(context, tripId)
    }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val tripId = pendingTrackTripId
        val bus = pendingBusToggle
        pendingTrackTripId = null
        pendingBusToggle = null
        when {
            granted && bus != null -> BusTrackingService.toggleBus(context, bus.tripId, bus.bus)
            granted && tripId != null -> startTracking(tripId)
            tripId != null || bus != null -> showNotifGuide = true
        }
    }

    fun toggleTracking(tripId: String) {
        when (tripBellAction(tracking, tripId)) {
            // 只有整行程关注中才停；按车关注中（同行程）点铃铛 = 升级为整行程，走 START 的门控
            TripBellAction.STOP -> BusTrackingService.stop(context)
            TripBellAction.START -> when (trackingGate(Build.VERSION.SDK_INT, postNotificationsGranted(), notificationsEnabled())) {
                TrackingGate.START -> startTracking(tripId)
                TrackingGate.ASK_PERMISSION -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pendingBusToggle = null
                        pendingTrackTripId = tripId
                        notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        showNotifGuide = true
                    }
                }
                TrackingGate.GUIDE -> showNotifGuide = true
            }
        }
    }

    /** 按车标记 / 取消标记（当前选中的行程）；通知权限门控与整行程关注一致，但取消已标记的车不设门控。 */
    fun toggleBus(row: ArrivalLine) {
        val tripId = session.selection?.tripId ?: return
        val busId = row.busId ?: return
        val target = PendingBusToggle(tripId, TrackedBus(line = row.line, busId = busId, lineIndex = row.lineIndex))
        // 取消已标记的车（含取消最后一辆即停止关注）直接放行：关注期间通知权限被关掉也要能停，与行程铃铛的停止一致
        val tracked = tracking.isActive && tracking.tripId == tripId && tracking.trackedBuses.any { it.busId == busId && it.line == row.line }
        if (tracked) {
            BusTrackingService.toggleBus(context, tripId, target.bus)
            return
        }
        when (trackingGate(Build.VERSION.SDK_INT, postNotificationsGranted(), notificationsEnabled())) {
            TrackingGate.START -> BusTrackingService.toggleBus(context, tripId, target.bus)
            TrackingGate.ASK_PERMISSION -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pendingTrackTripId = null
                    pendingBusToggle = target
                    notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    showNotifGuide = true
                }
            }
            TrackingGate.GUIDE -> showNotifGuide = true
        }
    }

    fun saveTrackingPrefs(prefs: BusTrackingPrefs) {
        showTrackingPrefs = false
        scope.launch {
            BusTrackingSettings.save(context, prefs)
        }
    }

    LaunchedEffect(tracking.isActive, tracking.tripId) {
        if (target == Target.BUS && tracking.isActive && !notifGuideShown && !notificationsEnabled()) {
            notifGuideShown = true
            showNotifGuide = true
        }
    }
    if (showTrackingPrefs) {
        TrackingPrefsDialog(initial = trackingPrefs, onDismiss = { showTrackingPrefs = false }, onSave = ::saveTrackingPrefs)
    }
    fun openNotificationSettings() {
        BusTrackingStore.dismissNotice()
        context.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
    if (showNotifGuide) {
        NotificationGuideDialog(
            onDismiss = { showNotifGuide = false },
            onOpenSettings = {
                showNotifGuide = false
                openNotificationSettings()
            },
        )
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth().enterAnim(enter),
    ) {
        Box(Modifier.fillMaxWidth().padding(16.dp)) {
            when (target) {
                Target.BUS -> {
                    val model = DialogText.bus(projection.bus, now, zone)
                    BusDialogContent(
                        model = model,
                        trips = remember(input.periods) { DialogText.orderedTrips(input.periods.orEmpty()) },
                        selectedKey = session.selection,
                        busyTripIds = input.state?.busEntries.orEmpty()
                            .filter { it.entry.attempt != null }
                            .mapTo(mutableSetOf()) { it.key.tripId },
                        queryableTripIds = input.queryableTripIds,
                        selectableTripIds = input.state?.tripRevisions?.keys.orEmpty(),
                        onSelectTrip = { period ->
                            input.state?.tripRevisions?.get(period.id)?.let { revision ->
                                val at = sampleNow()
                                val previous = session.selection?.takeIf { it.tripId == period.id }
                                    ?: DialogActions.readHint(context, input.state?.busFocus)
                                        ?.takeIf { it.tripId == period.id && input.validHint(it, at, zone) }
                                    ?: input.state?.busEntries.orEmpty().asSequence().map { it.key }
                                        .filter { it.tripId == period.id && input.validHint(it, at, zone) }
                                        .maxByOrNull { it.slotStart }
                                val key = tripKeyFor(period, at, zone, revision, previous)
                                val (selected, commands) = session.selectTrip(key, input, at, zone)
                                applySession(selected)
                                DialogActions.writeHint(context, key)
                                commands.forEach { it.dispatch(context, coordinator) }
                            }
                        },
                        onOpenSettings = { openSettings(MainActivity.PAGE_TRIPS) },
                        tracking = tracking,
                        trackingPrefs = trackingPrefs,
                        trackingStopNotice = trackingNotice,
                        onToggleTracking = ::toggleTracking,
                        onToggleBus = ::toggleBus,
                        onOpenTrackingPrefs = { showTrackingPrefs = true },
                        onOpenNotificationSettings = ::openNotificationSettings,
                    )
                }
                Target.QUOTA -> {
                    val model = DialogText.quota(
                        projection.quota, now, zone, showQuotaReceipt,
                    )
                    QuotaDialogContent(
                        model = model,
                        onRefresh = ::refresh,
                        onOpenSettings = { openSettings(MainActivity.PAGE_QUOTA_SETTINGS) },
                    )
                }
            }
        }
    }
}

private fun Modifier.enterAnim(p: Float): Modifier =
    this.graphicsLayer {
        alpha = p
        val sc = 0.94f + 0.06f * p
        scaleX = sc
        scaleY = sc
    }

/** 等通知权限结果期间挂起的按车标记；[saver] 让它在弹窗重建（如权限对话框导致的重建）后不丢。 */
private data class PendingBusToggle(val tripId: String, val bus: TrackedBus) {
    companion object {
        val saver = listSaver<PendingBusToggle?, Any>(
            save = { p -> if (p == null) emptyList() else listOf(p.tripId, p.bus.line, p.bus.busId, p.bus.lineIndex ?: -1) },
            restore = { v ->
                // 防御：残缺的恢复列表（不足 4 项或类型不符）当作没有挂起的操作
                val tripId = v.getOrNull(0) as? String
                val line = v.getOrNull(1) as? String
                val busId = v.getOrNull(2) as? String
                val lineIndex = v.getOrNull(3) as? Int
                if (tripId == null || line == null || busId == null) {
                    null
                } else {
                    PendingBusToggle(tripId, TrackedBus(line, busId, lineIndex?.takeIf { it >= 0 }))
                }
            },
        )
    }
}
