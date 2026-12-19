package com.mar.miwidget.data

fun quotaRefreshDue(s: UiState, now: Long): Boolean {
    val entry = s.quotaEntry
    if (entry?.lastFailure.blocksAutomaticQuota()) return false
    val due = if (entry == null) s.quota?.queriedAt?.plus(Freshness.QUOTA_FRESH_MS)
    else if (entry.attempt == null) entry.nextAttemptAt else null
    return due != null && now >= due
}

internal fun <T> Entry<T>.canOpen(queriedAt: Long?, freshness: Long, now: Long): Boolean =
    (queriedAt == null || now - queriedAt > freshness) &&
        (lastFailure == null || nextAttemptAt == null || now >= nextAttemptAt)

internal fun <T> Entry<T>.failed(kind: ErrorKind, now: Long, jitter: (Long) -> Long): Entry<T> {
    val count = consecutiveFailures.coerceIn(0, Int.MAX_VALUE - 1) + 1
    val ceiling = 60 * 60_000L
    val base = (5 * 60_000L shl (count - 1).coerceAtMost(4)).coerceAtMost(ceiling)
    return copy(
        attempt = null,
        lastFailure = Failure(kind, now),
        nextAttemptAt = now + (base + jitter(base).coerceIn(0, base / 10)).coerceAtMost(ceiling),
        consecutiveFailures = count,
    )
}

internal fun Failure?.blocksAutomaticQuota(): Boolean =
    this?.kind == ErrorKind.AUTH || this?.kind == ErrorKind.CONFIG

internal fun Entry<QuotaSnapshot>.canOpenQuota(now: Long): Boolean =
    !lastFailure.blocksAutomaticQuota() && canOpen(snapshot?.queriedAt, Freshness.QUOTA_DIALOG_MS, now)

internal fun Entry<QuotaSnapshot>?.quotaDueAt(now: Long): Long? =
    if (this?.attempt != null || this?.lastFailure.blocksAutomaticQuota()) null
    else (this?.nextAttemptAt ?: now).coerceAtLeast(now)
