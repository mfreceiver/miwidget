package com.mar.miwidget.client.quota

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * QuotaQueries 传输共享层（P4）：相同规整端点 + 凭证 + 版本只发一次 HTTP；不同 token / revision 不合并；
 * 等待者各自可取消，最后一个离开才取消底层 Call。
 */
class QuotaQueriesTest {

    private val server = MockWebServer()
    private val body = """{"object":"relay_upstream_status","schema_version":2,"upstreams":{"glm":{"windows":{"5h":{"used_percent":7}}}}}"""

    @Before
    fun setUp() {
        server.start()
    }

    @After
    fun tearDown() {
        QuotaQueries.httpClient = QuotaClient.defaultHttpClient()
        server.shutdown()
    }

    private fun url(path: String = ""): String = "http://${server.hostName}:${server.port}$path"

    /** 记录被 cancel 的 Call。 */
    private class Ledger : EventListener() {
        val canceled = CopyOnWriteArrayList<String>()
        override fun canceled(call: Call) {
            canceled += call.request().url.encodedPath
        }
    }

    @Test
    fun `相同规整端点凭证和版本只发一次HTTP`() = runBlocking {
        // 响应头延迟，保证两个等待者在首个请求完成前都挂在同一个在途请求上
        server.enqueue(MockResponse().setBody(body).setHeadersDelay(300, TimeUnit.MILLISECONDS))
        val u = url("/status/upstream")
        val a = async(Dispatchers.IO) { QuotaQueries.query("  $u  ", "Bearer tok", 7L) }
        val b = async(Dispatchers.IO) { QuotaQueries.query("$u?schema=2", "tok\n", 7L) }
        withTimeout(5_000) { while (QuotaQueries.waitersFor(u, "tok", 7L) < 2) delay(20) }
        val (sa, sb) = withTimeout(5_000) { a.await() to b.await() }
        assertEquals(7.0, sa.items.single().usedPercent)
        assertEquals(7.0, sb.items.single().usedPercent)
        assertEquals(1, server.requestCount)
        assertEquals(0, QuotaQueries.waitersFor(u, "tok", 7L)) // 终态已移除
    }

    @Test
    fun `首个等待者未提供日志时后来者也收到完整诊断`() = runBlocking {
        val release = CountDownLatch(1)
        QuotaQueries.httpClient = QuotaClient.defaultHttpClient().newBuilder()
            .addInterceptor {
                check(release.await(5, TimeUnit.SECONDS))
                it.proceed(it.request())
            }.build()
        server.enqueue(MockResponse().setBody(body))
        val url = url()
        val token = "shared-request-secret"
        val logs = mutableListOf<String>()
        val first = async { QuotaQueries.query(url, token, 7L) }
        try {
            withTimeout(5_000) { while (QuotaQueries.waitersFor(url, token, 7L) != 1) delay(10) }
            val second = async { QuotaQueries.query(url, token, 7L) { logs += it } }
            withTimeout(5_000) { while (QuotaQueries.waitersFor(url, token, 7L) != 2) delay(10) }
            release.countDown()
            withTimeout(5_000) { first.await(); second.await() }
            assertEquals(1, server.requestCount)
            assertTrue(logs.any { it.startsWith("fetch start target=") })
            assertTrue(logs.any { it.contains("HTTP 200") })
            assertTrue(logs.none { it.contains(token) })
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `不同token或revision不合并`() = runBlocking {
        repeat(3) { server.enqueue(MockResponse().setBody(body).setHeadersDelay(300, TimeUnit.MILLISECONDS)) }
        val u = url()
        val jobs = listOf(
            async(Dispatchers.IO) { QuotaQueries.query(u, "tok-a", 1L) },
            async(Dispatchers.IO) { QuotaQueries.query(u, "tok-b", 1L) }, // token 不同
            async(Dispatchers.IO) { QuotaQueries.query(u, "tok-a", 2L) }, // revision 不同
        )
        withTimeout(5_000) { jobs.awaitAll() }
        assertEquals(3, server.requestCount)
        val auths = (1..3).map { server.takeRequest().getHeader("Authorization")!! }.sorted()
        assertEquals(listOf("Bearer tok-a", "Bearer tok-a", "Bearer tok-b"), auths)
    }

    @Test
    fun `取消一个等待者另一个仍收到结果`() = runBlocking {
        server.enqueue(MockResponse().setBody(body).setHeadersDelay(500, TimeUnit.MILLISECONDS))
        val u = url()
        val a = async(Dispatchers.IO) { QuotaQueries.query(u, "tok", null) }
        val b = async(Dispatchers.IO) { QuotaQueries.query(u, "tok", null) }
        withTimeout(5_000) { while (QuotaQueries.waitersFor(u, "tok", null) < 2) delay(20) }
        a.cancel()
        val sb = withTimeout(5_000) { b.await() }
        assertEquals(7.0, sb.items.single().usedPercent)
        assertTrue(a.isCancelled)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `最后一个等待者取消后底层Call被取消且后续查询重新发请求`() = runBlocking {
        val ledger = Ledger()
        QuotaQueries.httpClient = QuotaClient.defaultHttpClient().newBuilder().eventListener(ledger).build()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val u = url()
        val a = async(Dispatchers.IO) { QuotaQueries.query(u, "tok", null) }
        withTimeout(5_000) { while (server.requestCount < 1) delay(20) }
        a.cancel()
        withTimeout(5_000) { a.join() }
        assertTrue(a.isCancelled)
        withTimeout(5_000) { while (ledger.canceled.isEmpty()) delay(20) }
        assertEquals(listOf("/status/upstream"), ledger.canceled)
        assertEquals(0, QuotaQueries.waitersFor(u, "tok", null))

        // 被取消的条目已移除：同键再查会发新请求，而不是复用已取消的在途请求
        server.enqueue(MockResponse().setBody(body))
        val snap = withTimeout(5_000) { QuotaQueries.query(u, "tok", null) }
        assertEquals(7.0, snap.items.single().usedPercent)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `试连与查询同版本共享一次HTTP`() = runBlocking {
        server.enqueue(MockResponse().setBody(body).setHeadersDelay(500, TimeUnit.MILLISECONDS))
        val u = url()
        val probe = async(Dispatchers.IO) { QuotaEndpoint.probeCancellable(u, "tok", 3L) {} }
        withTimeout(5_000) { while (QuotaQueries.waitersFor(u, "tok", 3L) < 1) delay(20) }
        val snap = withTimeout(5_000) { QuotaQueries.query(u, "tok", 3L) }
        assertEquals(7.0, snap.items.single().usedPercent)
        assertTrue(withTimeout(5_000) { probe.await() } is QuotaEndpoint.Probe.Success)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `凭证或地址非法直接抛配置异常不建在途请求`() {
        assertThrows(QuotaConfigException::class.java) { runBlocking { QuotaQueries.query("http://", "t", null) } }
        assertThrows(QuotaConfigException::class.java) { runBlocking { QuotaQueries.query(url(), "   ", null) } }
        assertEquals(0, server.requestCount)
        assertEquals(0, runBlocking { QuotaQueries.waitersFor(url(), "t", null) })
    }

    @Test
    fun `log 回调抛异常不遮蔽成功结果或业务异常`() = runBlocking {
        val u = url()
        server.enqueue(MockResponse().setBody(body))
        val delivered = mutableListOf<String>()
        var lineIndex = 0
        val snap = QuotaQueries.query(u, "tok", 1L) { line ->
            if (lineIndex++ == 0) throw IllegalStateException("log boom")
            delivered += line
        }
        assertEquals(7.0, snap.items.single().usedPercent)
        assertTrue("remaining lines should still be logged", delivered.isNotEmpty())

        server.enqueue(MockResponse().setResponseCode(401))
        var err: Throwable? = null
        try {
            QuotaQueries.query(u, "tok", 2L) { throw IllegalStateException("log boom") }
        } catch (t: Throwable) {
            err = t
        }
        assertTrue("expected AuthExpiredException, got $err", err is AuthExpiredException)

        // 日志回调直接抛出 CancellationException（而非外部协程被取消）同样不得遮蔽结果与后续日志
        server.enqueue(MockResponse().setBody(body))
        val deliveredAfterCancelLog = mutableListOf<String>()
        var cancelIdx = 0
        val snap2 = QuotaQueries.query(u, "tok", 3L) { line ->
            if (cancelIdx++ == 0) throw kotlinx.coroutines.CancellationException("logger only")
            deliveredAfterCancelLog += line
        }
        assertEquals(7.0, snap2.items.single().usedPercent)
        assertTrue("remaining lines should still be logged", deliveredAfterCancelLog.isNotEmpty())

        server.enqueue(MockResponse().setResponseCode(401))
        var authErr: Throwable? = null
        try {
            QuotaQueries.query(u, "tok", 4L) { throw kotlinx.coroutines.CancellationException("logger only") }
        } catch (t: Throwable) {
            authErr = t
        }
        assertTrue("expected AuthExpiredException, got $authErr", authErr is AuthExpiredException)
    }
}
