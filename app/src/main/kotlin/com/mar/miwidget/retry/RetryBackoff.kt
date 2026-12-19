package com.mar.miwidget.retry

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.retryWhen

/** Bounded exponential backoff delay in milliseconds: 1s, 2s, 4s, ..., capped at [maxMs]. */
internal fun exponentialBackoffMs(attempt: Int, baseMs: Long = 1_000L, maxMs: Long = 30_000L): Long =
    (baseMs shl attempt.coerceIn(0, 5)).coerceAtMost(maxMs)

/**
 * Retries upstream failures matching [shouldRetry] with per-collection exponential backoff,
 * preserving previously emitted downstream values and resetting backoff after each emission.
 */
internal fun <T> Flow<T>.retryWithBackoff(
    pause: suspend (Long) -> Unit = { delay(it) },
    shouldRetry: (Throwable) -> Boolean,
): Flow<T> = flow {
    var retries = 0
    this@retryWithBackoff.retryWhen { cause, _ ->
        if (cause is CancellationException) throw cause
        if (!shouldRetry(cause)) return@retryWhen false
        pause(exponentialBackoffMs(retries))
        retries = (retries + 1).coerceAtMost(5)
        true
    }.collect {
        retries = 0
        emit(it)
    }
}

/**
 * 挂起块专用 Result 包装：业务异常收入 [Result.failure]，[CancellationException] 必须原样上抛，
 * 避免 `runCatching` 吞掉协程结构化取消。
 */
internal suspend inline fun <T> runSuspendCatching(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}
