package com.mar.miwidget.data

import com.mar.miwidget.config.TripConfig
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneId

sealed interface ResourceKey {
    @Serializable
    data class Bus(val tripId: String = "", val slotStart: Long = 0, val revision: Long = 0) : ResourceKey
    data class Quota(val endpointRevision: Long = 0) : ResourceKey
}

@Serializable
data class Attempt(val requestId: String = "", val startedAt: Long = 0)

@Serializable
data class Failure(
    val kind: ErrorKind? = null,
    val at: Long = 0,
    val interrupted: Boolean = false,
)

/** 空 attempt 表示没有执行者。快照与最近失败可共存。 */
@Serializable
data class Entry<T>(
    val snapshot: T? = null,
    val attempt: Attempt? = null,
    val lastFailure: Failure? = null,
    val nextAttemptAt: Long? = null,
    val consecutiveFailures: Int = 0,
)

@Serializable
enum class SlotWork { Pending, Claimed, Completed }

@Serializable
data class BusEntry(
    val key: ResourceKey.Bus = ResourceKey.Bus(),
    val entry: Entry<BusSnapshot> = Entry(),
    val autoWork: SlotWork? = null,
    /** 当前批次的暂存快照。完整失败时仍可读取 entry.snapshot 的旧预测。 */
    val partial: BusSnapshot? = null,
    /** 本批全线失败的明细，保留 entry.snapshot 的上次成功数据。 */
    val failedLines: List<FailedLine> = emptyList(),
)

/** 索引指向该 revision 的配置线路，允许同名、同线不同站。 */
@Serializable
data class LineProgress(
    val total: Int = 0,
    val pendingIndices: List<Int> = emptyList(),
    val failedIndices: List<Int> = emptyList(),
) {
    val successfulCount: Int get() = (total - pendingIndices.size - failedIndices.size).coerceAtLeast(0)
}

enum class OpenIntent { OpenOnly, OpenIfStale, RefreshNow }

internal fun UiState.reconcileQuota(revision: Long, configured: Boolean, now: Long): UiState {
    if (revision == endpointRevision && configured && quotaEntry != null) return this
    val legacy = configured && revision == 0L && endpointRevision == 0L && quotaEntry == null
    val snapshot = quota?.takeIf { legacy }
    val failure = when {
        legacy && loading == Target.QUOTA -> Failure(at = now, interrupted = true)
        legacy && lastError?.target == Target.QUOTA -> Failure(lastError.kind, lastError.at)
        else -> null
    }
    val entry = if (!configured && revision == endpointRevision) Entry() else Entry(
        snapshot = snapshot,
        lastFailure = failure,
        nextAttemptAt = snapshot?.queriedAt?.plus(Freshness.QUOTA_FRESH_MS),
    )
    return copy(
        endpointRevision = revision,
        quotaEntry = entry,
        quota = snapshot,
        lastError = lastError?.takeUnless { it.target == Target.QUOTA } ?: failure?.asError(Target.QUOTA),
        loading = loading?.takeUnless { it == Target.QUOTA },
        loadingSince = loadingSince?.takeUnless { loading == Target.QUOTA },
    )
}

internal fun UiState.reconcileBus(
    trips: List<TripConfig>,
    now: Long,
    zone: ZoneId,
): UiState {
    val versions = trips.associate { it.id to it.revision }
    val periods = trips.map { it.toPeriod() }
    val focus = busFocus?.takeIf {
        versions[it.period.id] != null &&
            (tripRevisions[it.period.id] ?: 0L) == versions[it.period.id] &&
            periods.firstOrNull { p -> p.id == it.period.id } == it.period
    }
    val entries = busEntries
        .filter { versions[it.key.tripId] == it.key.revision }
        .distinctBy { it.key }
        .map { if (it.autoWork == null) it else it.copy(autoWork = null) }
        .toMutableList()
    var unmatched = legacyBusFailure
    if (!busMigrated && tripRevisions.isEmpty() && busEntries.isEmpty()) {
        val snapshot = bus?.takeIf {
            val period = periods.firstOrNull { period -> period.id == it.period.id }
            val date = Instant.ofEpochMilli(it.periodStart).atZone(zone).toLocalDate()
            it.periodStart > 0 && versions[it.period.id] == 0L && period != null &&
                (!period.timed || UiSchedule.slotOn(date, period, zone).start == it.periodStart)
        }
        val knownKey = focus?.let { ResourceKey.Bus(it.period.id, it.start, 0) }
        val oldError = lastError?.takeIf { it.target == Target.BUS }
        val errorKey = knownKey?.takeIf { oldError != null && oldError.at >= focus.chosenAt }
        unmatched = oldError?.takeIf { errorKey == null }
        val snapKey = snapshot?.let { ResourceKey.Bus(it.period.id, it.periodStart, 0) }
        val interruptedKey = knownKey?.takeIf { loading == Target.BUS }
        listOfNotNull(snapKey, errorKey, interruptedKey).distinct().forEach { key ->
            val imported = snapshot?.takeIf { key == snapKey }
            val failure = when (key) {
                interruptedKey -> Failure(at = now, interrupted = true)
                errorKey -> oldError?.let { Failure(it.kind, it.at) }
                else -> null
            }
            entries += BusEntry(
                key,
                Entry(snapshot = imported, lastFailure = failure),
                autoWork = null,
            )
        }
    }
    return copy(
        busEntries = entries,
        tripRevisions = versions,
        busFocus = focus,
        busMigrated = true,
        legacyBusFailure = unmatched,
    )
}

internal fun UiState.recoverOrphans(activeIds: Set<String>, now: Long): UiState {
    fun <T> Entry<T>.recover(): Entry<T> {
        if (attempt == null || attempt.requestId in activeIds) return this
        return copy(attempt = null, lastFailure = Failure(at = now, interrupted = true))
    }
    return copy(
        quotaEntry = quotaEntry?.recover(),
        busEntries = busEntries.map { bus ->
            val recovered = bus.entry.recover()
            if (recovered == bus.entry) bus else bus.copy(
                entry = recovered,
                partial = null,
                failedLines = emptyList(),
                autoWork = if (bus.autoWork == SlotWork.Claimed) SlotWork.Pending else bus.autoWork,
            )
        },
    )
}

internal fun UiState.withBus(bus: BusEntry): UiState {
    val entries = busEntries.toMutableList()
    val index = entries.indexOfFirst { it.key == bus.key }
    if (index < 0) entries.add(bus) else entries[index] = bus
    return copy(busEntries = entries)
}

internal fun UiState.mirror(
    periods: List<Period>?,
    now: Long,
    zone: ZoneId,
): UiState {
    val displayKey = busFocus?.let {
        ResourceKey.Bus(it.period.id, it.start, tripRevisions[it.period.id] ?: 0)
    }
    val attempts = busEntries.mapNotNull { it.entry.attempt?.let { a -> Target.BUS to a } } +
        listOfNotNull(quotaEntry?.attempt?.let { Target.QUOTA to it })
    val legacyLoading = loading?.takeIf { (it == Target.BUS && !busMigrated) || (it == Target.QUOTA && quotaEntry == null) }
    val running = attempts.maxByOrNull { it.second.startedAt }
    val errors = busEntries.mapNotNull { it.entry.lastFailure?.asError(Target.BUS) } +
        listOfNotNull(legacyBusFailure, quotaEntry?.lastFailure?.asError(Target.QUOTA),
            lastError?.takeIf { (it.target == Target.BUS && !busMigrated) || (it.target == Target.QUOTA && quotaEntry == null) })
    return copy(
        screen = if (periods == null) screen else Screen.QUOTA,
        loading = running?.first ?: legacyLoading,
        loadingSince = if (running == null && legacyLoading != null) loadingSince else running?.second?.startedAt,
        bus = if (periods == null) bus else busEntries.firstOrNull { it.key == displayKey }?.entry?.snapshot,
        quota = if (quotaEntry == null) quota else quotaEntry.snapshot,
        lastError = errors.maxByOrNull { it.at },
        offHoursUntil = if (periods == null) offHoursUntil else null,
        lastAutoSwitch = if (periods == null) lastAutoSwitch else busEntries
            .filter { it.autoWork == SlotWork.Completed }.maxOfOrNull { it.key.slotStart },
    )
}

internal fun UiState.keyOf(slot: PeriodSlot): ResourceKey.Bus =
    ResourceKey.Bus(slot.period.id, slot.start, tripRevisions[slot.period.id] ?: 0)

private fun Failure.asError(target: Target): UiError? = kind?.let { UiError(target, it, at) }
