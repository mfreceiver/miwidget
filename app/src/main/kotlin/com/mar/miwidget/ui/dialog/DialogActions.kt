package com.mar.miwidget.ui.dialog

import android.content.Context
import androidx.core.content.edit
import com.mar.miwidget.data.BusFocus
import com.mar.miwidget.data.DetailContract
import com.mar.miwidget.data.OpenIntent
import com.mar.miwidget.data.Period
import com.mar.miwidget.data.ProjectionInput
import com.mar.miwidget.data.QuotaPanel
import com.mar.miwidget.data.ResourceKey
import com.mar.miwidget.data.Target
import com.mar.miwidget.data.canOpenQuota
import com.mar.miwidget.work.RequestCoordinator
import java.time.ZoneId

/**
 * 弹窗内操作（体验重构 §1「从点击到桌面」）：
 * - 入口意图只解析一次（[parseOpenIntent]），在 Activity 首次就绪时由 [DialogSession.consumeOpen] 消费一次；
 * - 之后所有动作只产出 `DialogCommand`，由 Activity 经 [RequestCoordinator] 执行——本文件不直接调 Fetcher，
 *   也不向 UiState 写全局 screen/loading。
 */
object DialogActions {

    /** 弹窗偏好文件：只存最近手选提示（tripId / slotStart / revision 三元组），不再记忆视图。 */
    const val PREFS = "bus_dialog"

    /** 最近手选三元组键名；缺任一项视为无提示。 */
    const val KEY_HINT_TRIP = "hint_trip"
    const val KEY_HINT_START = "hint_start"
    const val KEY_HINT_REVISION = "hint_revision"

    // ---- 新 extra 协议（P2 传入，P3 解析）----

    /** 字符串 extra：[OpenIntent.name]。 */
    const val EXTRA_OPEN_INTENT = DetailContract.EXTRA_OPEN_INTENT
    /** 重试入口：行程 id / 时段起点 / 配置版本。 */
    const val EXTRA_TRIP_ID = DetailContract.EXTRA_TRIP_ID
    const val EXTRA_SLOT_START = DetailContract.EXTRA_SLOT_START
    const val EXTRA_TRIP_REVISION = DetailContract.EXTRA_TRIP_REVISION

    /** 旧 PendingIntent 的 target extra 名。 */
    const val EXTRA_TARGET = DetailContract.EXTRA_TARGET

    /**
     * 解析入口意图。规则（兼容旧 PendingIntent）：
     * 1. `no_autofetch=true` 优先 → OpenOnly；
     * 2. `open_intent` 为已知值 → 该值；
     * 3. 其余按 target 视为 OpenIfStale；
     * 4. `open_intent` 有值但未知 → 保守按 OpenOnly。
     */
    fun parseOpenIntent(
        openIntent: String?,
        noAutofetch: Boolean,
    ): OpenIntent = when {
        noAutofetch -> OpenIntent.OpenOnly
        openIntent == null -> OpenIntent.OpenIfStale
        else -> runCatching { OpenIntent.valueOf(openIntent) }.getOrElse { OpenIntent.OpenOnly }
    }

    /**
     * 重试入口携带的选择（`trip_id` / `slot_start` / `trip_revision`）。三者缺任一、或 tripId 为空 → null
     * （只打开并展示当前可选项）。版本/时段是否仍有效由 [DialogSession] 对照当前配置判断。
     */
    fun parseRetrySelection(
        tripId: String?,
        slotStart: Long?,
        revision: Long?,
    ): ResourceKey.Bus? {
        val id = tripId?.takeIf { it.isNotBlank() } ?: return null
        val start = slotStart?.takeIf { it > 0 } ?: return null
        val version = revision?.takeIf { it >= 0 } ?: return null
        return ResourceKey.Bus(id, start, version)
    }

    /** 解析 target extra；未知/缺失 → null（调用方决定默认）。 */
    fun parseTarget(name: String?): Target? =
        name?.let { runCatching { Target.valueOf(it) }.getOrNull() }

    // ---- 偏好（最近手选提示）----

    /** 写入最近手选提示；null 清除。 */
    fun writeHint(context: Context, key: ResourceKey.Bus?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            if (key == null) {
                remove(KEY_HINT_TRIP).remove(KEY_HINT_START).remove(KEY_HINT_REVISION)
            } else {
                putString(KEY_HINT_TRIP, key.tripId)
                    .putLong(KEY_HINT_START, key.slotStart)
                    .putLong(KEY_HINT_REVISION, key.revision)
            }
        }
    }

    /**
     * 读取最近手选提示。优先读三元组；三元组不存在时从旧 `busFocus` 兼容读取。
     * 提示只作重开时的默认选择，不触发任何请求。
     */
    fun readHint(context: Context, legacyFocus: BusFocus?): ResourceKey.Bus? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val trip = p.getString(KEY_HINT_TRIP, null)
        if (trip != null) return parseRetrySelection(
            trip, p.getLong(KEY_HINT_START, 0L), p.getLong(KEY_HINT_REVISION, -1L),
        )
        return legacyFocus?.let { ResourceKey.Bus(it.period.id, it.start, 0L) }
    }
}

/** 弹窗会话需要协调器执行的动作。 */
sealed interface DialogCommand {
    data class Request(val key: ResourceKey, val intent: OpenIntent) : DialogCommand
    data class Cancel(val key: ResourceKey.Bus) : DialogCommand
}

/** 把会话命令交给协调器。 */
internal fun DialogCommand.dispatch(context: Context, coordinator: RequestCoordinator) {
    when (this) {
        is DialogCommand.Request -> coordinator.request(context, key, intent)
        is DialogCommand.Cancel -> coordinator.cancel(context, key)
    }
}

internal data class QuotaRefreshBaseline(val revision: Long, val queriedAt: Long?) {
    fun completed(panel: QuotaPanel): Boolean {
        val queried = panel.queriedAt ?: return false
        return panel.key.endpointRevision == revision && (queriedAt == null || queried > queriedAt)
    }
}

internal data class DialogSession(
    val target: Target,
    val selection: ResourceKey.Bus? = null,
    val manual: Boolean = false,
    val openConsumed: Boolean = false,
    val quotaBaseline: QuotaRefreshBaseline? = null,
) {
    /**
     * 消费入口意图。[desktopKey] = 桌面重试入口携带的完整键（trip_id / slot_start / trip_revision）；
     * [tripId] = 通知只带行程 id（到站 / 异常通知），按最新 revision 选中该行程。
     * 公交没有自动时段：默认不选中任何行程，只有桌面键、通知行程或最近手选提示才会给出选择。
     */
    fun consumeOpen(
        input: ProjectionInput,
        intent: OpenIntent,
        desktopKey: ResourceKey.Bus?,
        hint: ResourceKey.Bus?,
        now: Long,
        zone: ZoneId,
        tripId: String? = null,
    ): Pair<DialogSession, List<DialogCommand>> {
        if (openConsumed || !isReady(input)) return this to emptyList()
        val opened = copy(openConsumed = true)

        if (target == Target.QUOTA) {
            if (intent == OpenIntent.OpenOnly || input.quotaConfigured != true) return opened to emptyList()
            val state = checkNotNull(input.state)
            val entry = checkNotNull(state.quotaEntry)
            val baseline = QuotaRefreshBaseline(state.endpointRevision, entry.snapshot?.queriedAt)
                .takeIf { intent == OpenIntent.RefreshNow || entry.attempt != null || entry.canOpenQuota(now) }
            return opened.copy(quotaBaseline = baseline) to
                listOf(DialogCommand.Request(ResourceKey.Quota(state.endpointRevision), intent))
        }

        val display = desktopKey?.takeIf { input.validHint(it, now, zone) }
        val manualKey = hint?.takeIf { input.validHint(it, now, zone) }
        // 通知入口只认行程 id：未定时行程沿用该行程上次的选定时刻，否则以打开时刻为快照起点。
        val notified = tripId?.takeIf { it.isNotBlank() && desktopKey == null }
            ?.let { input.notifiedKey(it, manualKey, now, zone) }
        val current = defaultBusSelection(input, now, zone)
        // OpenOnly with no displayed key is the 1×1 entry (and the legacy icon protocol).
        val preferHint = intent == OpenIntent.OpenOnly && desktopKey == null
        val useHint = manualKey != null && display == null && notified == null && (preferHint || current == null)
        val session = opened.copy(
            selection = display ?: notified ?: if (useHint) manualKey else current,
            manual = notified != null || useHint,
        )
        val command = when (intent) {
            OpenIntent.OpenOnly -> null
            OpenIntent.OpenIfStale -> (display ?: current.takeIf { desktopKey == null })
                ?.takeIf { it.tripId in input.queryableTripIds }?.let { DialogCommand.Request(it, intent) }
            OpenIntent.RefreshNow -> display?.takeIf { it.tripId in input.queryableTripIds }
                ?.let { DialogCommand.Request(it, intent) }
        }
        return session to listOfNotNull(command)
    }

    fun isReady(input: ProjectionInput): Boolean = when (target) {
        Target.BUS -> input.state != null && input.periods != null
        Target.QUOTA -> input.state?.quotaEntry != null && input.quotaConfigured != null &&
            input.quotaDisplay != null
    }

    /** 配置改版、删除或日期变化后重新检查已打开会话的选择（行程仍存在于当前版本即为有效）。 */
    fun revalidate(input: ProjectionInput, now: Long, zone: ZoneId): DialogSession {
        if (target != Target.BUS || !openConsumed || !isReady(input)) return this
        val key = selection ?: return this
        if (input.periodFor(key) != null) return this
        return copy(selection = defaultBusSelection(input, now, zone), manual = false)
    }

    /** 点击行程即查询；切走手选键时先撤销原查询。 */
    fun selectTrip(
        key: ResourceKey.Bus, input: ProjectionInput, now: Long, zone: ZoneId,
    ): Pair<DialogSession, List<DialogCommand>> {
        val selected = copy(selection = key, manual = true, openConsumed = true)
        val cancel = selection?.takeIf { manual && it != key }?.let { DialogCommand.Cancel(it) }
        return selected to (listOfNotNull(cancel) + selected.refresh(input, now, zone).second)
    }

    fun refresh(input: ProjectionInput, now: Long, zone: ZoneId): Pair<DialogSession, List<DialogCommand>> {
        if (!openConsumed || !isReady(input)) return this to emptyList()
        return when (target) {
            Target.BUS -> {
                val key = selection ?: return this to emptyList()
                val period = input.periodFor(key) ?: return this to emptyList()
                val canRefresh = key.tripId in input.queryableTripIds
                this to if (canRefresh) listOf(DialogCommand.Request(key, OpenIntent.RefreshNow)) else emptyList()
            }
            Target.QUOTA -> {
                if (input.quotaConfigured != true) return this to emptyList()
                val state = checkNotNull(input.state)
                copy(quotaBaseline = QuotaRefreshBaseline(state.endpointRevision, state.quotaEntry?.snapshot?.queriedAt)) to
                    listOf(DialogCommand.Request(ResourceKey.Quota(state.endpointRevision), OpenIntent.RefreshNow))
            }
        }
    }
}

private fun ProjectionInput.periodFor(key: ResourceKey.Bus): Period? =
    periods?.firstOrNull { it.id == key.tripId && state?.tripRevisions?.get(it.id) == key.revision }

/** 通知行程 id → 选择键：行程存在即按最新 revision 选中；起点沿用该行程上次手选时刻，否则取打开时刻。 */
private fun ProjectionInput.notifiedKey(
    tripId: String,
    hint: ResourceKey.Bus?,
    now: Long,
    zone: ZoneId,
): ResourceKey.Bus? {
    val period = periods?.firstOrNull { it.id == tripId } ?: return null
    val revision = state?.tripRevisions?.get(tripId) ?: return null
    return tripKeyFor(period, now, zone, revision, hint?.takeIf { it.tripId == tripId })
}

/** 提示键有效 = 行程仍在当前配置版本里（自动调度停用后不再看时窗 / 日期）。 */
internal fun ProjectionInput.validHint(key: ResourceKey.Bus, now: Long, zone: ZoneId): Boolean =
    periodFor(key) != null

/** 没有自动时段：默认不选中任何行程。 */
private fun defaultBusSelection(input: ProjectionInput, now: Long, zone: ZoneId): ResourceKey.Bus? = null

/** 快照归属起点：同一行程的上次选择仍可用就沿用（跨天也沿用，键只做归属不做时窗），否则取当前时刻。 */
internal fun tripKeyFor(
    period: Period,
    now: Long,
    zone: ZoneId,
    revision: Long,
    previous: ResourceKey.Bus?,
): ResourceKey.Bus {
    val start = previous?.takeIf { it.tripId == period.id && it.revision == revision }?.slotStart ?: now
    return ResourceKey.Bus(period.id, start, revision)
}
