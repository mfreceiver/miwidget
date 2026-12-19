package com.mar.miwidget.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** executeCancellable（TODO #6）：取消路径与正常路径。 */
class CancellableCallTest {

    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.shutdown() }

    private fun client(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(Duration.ofSeconds(2))
        .readTimeout(Duration.ofSeconds(2))
        .callTimeout(Duration.ofSeconds(2))
        .build()

    @Test fun normalPathReturnsBody() = runBlocking {
        server.enqueue(MockResponse().setBody("hi"))
        val (r, source) = client().newCall(Request.Builder().url(server.url("/")).get().build())
            .executeCancellable { resp ->
                val source = resp.body!!.source()
                source.readUtf8() to source
            }
        assertEquals("hi", r)
        assertTrue(!source.isOpen)
    }

    @Test fun coroutineCancelUnblocksExecute() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) // 永不响应
        runBlocking(Dispatchers.IO) {
            val job = async {
                client().newCall(Request.Builder().url(server.url("/")).get().build())
                    .executeCancellable { resp -> resp.use { it.body!!.string() } }
                error("should not return normally")
            }
            Thread.sleep(200) // 让 execute 进入阻塞读
            job.cancel()
            // 取消后 5s 内必须收敛（execute 因 Call.cancel 抛 IOException → CancellationException）
            try {
                withTimeout(5_000) { job.await() }
                fail("expected cancellation")
            } catch (_: CancellationException) {
            }
        }
    }

    @Test fun callTimeoutStillApplies() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        runBlocking {
            try {
                withTimeout(6_000) {
                    client().newCall(Request.Builder().url(server.url("/")).get().build())
                        .executeCancellable { resp -> resp.use { it.body!!.string() } }
                }
                fail("expected IOException from callTimeout")
            } catch (_: IOException) {
            }
        }
        assertTrue(true)
    }

    private class Ledger : EventListener() {
        val events = CopyOnWriteArrayList<String>()
        override fun canceled(call: Call) { events += "canceled" }
        override fun callEnd(call: Call) { events += "callEnd" }
        override fun callFailed(call: Call, ioe: IOException) { events += "callFailed" }
    }

    // P4：响应头已到、正卡在读 body 时取消 —— 底层 Call 必须 cancel，Response 必须关闭（不泄漏连接）。
    @Test fun 响应体读取中取消会关闭Call与Response() {
        server.enqueue(MockResponse().setBody("slow-body").setBodyDelay(2, TimeUnit.SECONDS))
        val ledger = Ledger()
        val http = client().newBuilder().eventListener(ledger).build()
        var call: Call? = null
        val response = CompletableDeferred<Response>()
        runBlocking(Dispatchers.IO) {
            val c = http.newCall(Request.Builder().url(server.url("/")).get().build())
            call = c
            val job = async {
                c.executeCancellable { resp ->
                    response.complete(resp)
                    resp.body!!.source().readUtf8()
                }
            }
            val source = withTimeout(5_000) { response.await() }.body!!.source()
            job.cancel()
            try {
                withTimeout(5_000) { job.await() }
                fail("expected cancellation")
            } catch (_: CancellationException) {
            }
            // callFailed 可先于包装层关闭 Response，直接等待 source 关闭。
            withTimeout(5_000) { while (source.isOpen) delay(20) }
        }
        assertTrue(ledger.events.contains("canceled"))
        assertTrue(call!!.isCanceled())
    }
}
