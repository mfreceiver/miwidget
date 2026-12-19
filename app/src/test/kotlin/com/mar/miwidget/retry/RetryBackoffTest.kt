package com.mar.miwidget.retry

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryBackoffTest {

    @Test
    fun `runSuspendCatching 捕获业务异常但原样上抛 CancellationException`() = runBlocking {
        val fail = runSuspendCatching<Int> { error("boom") }
        assertTrue(fail.isFailure)
        assertEquals("boom", fail.exceptionOrNull()?.message)

        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        var enteredCatch = false
        val job = async {
            val res = runSuspendCatching<Int> {
                started.complete(Unit)
                gate.await()
                1
            }
            enteredCatch = res.isFailure
            res
        }
        started.await()
        job.cancel()
        var cancelled = false
        try {
            job.await()
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertTrue("CancellationException must not be turned into Result.failure", !enteredCatch)
    }
}
