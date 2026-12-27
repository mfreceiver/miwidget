package com.mar.miwidget.client.quota

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

/** 地址/凭证规整、错误文案、「测试连接」probe。 */
class QuotaEndpointTest {

    private val server = MockWebServer()

    @After
    fun tearDown() {
        runCatching { server.shutdown() }.getOrDefault(Unit)
    }

    // ---------- 规整 ----------

    @Test
    fun `只写主机名 补 https 路径与 schema=2`() {
        assertEquals("https://relay.example.com/status/upstream?schema=2", QuotaEndpoint.normalizeUrl("relay.example.com"))
        assertEquals("https://relay.example.com/status/upstream?schema=2", QuotaEndpoint.normalizeUrl("  https://relay.example.com/  "))
    }

    @Test
    fun `缺 schema 参数补上 已有则不动`() {
        assertEquals(
            "https://h.example/status/upstream?schema=2",
            QuotaEndpoint.normalizeUrl("https://h.example/status/upstream"),
        )
        assertEquals(
            "https://h.example/status/upstream?schema=2",
            QuotaEndpoint.normalizeUrl("https://h.example/status/upstream?schema=2"),
        )
        assertEquals(
            "https://h.example/x?a=1&schema=2",
            QuotaEndpoint.normalizeUrl("https://h.example/x?a=1"),
        )
    }

    @Test
    fun `http 明文与端口保留`() {
        assertEquals("http://10.0.0.1:8080/status/upstream?schema=2", QuotaEndpoint.normalizeUrl("http://10.0.0.1:8080"))
    }

    @Test
    fun `空或非法地址抛配置异常 文案可读`() {
        assertThrows(QuotaConfigException::class.java) { QuotaEndpoint.normalizeUrl("   ") }
        val ex = assertThrows(QuotaConfigException::class.java) { QuotaEndpoint.normalizeUrl("http://") }
        assertTrue(ex.message!!.contains("格式不正确"))
    }

    @Test
    fun `token 去空白与误带的 Bearer 前缀`() {
        assertEquals("abc", QuotaEndpoint.normalizeToken("  abc\n"))
        assertEquals("abc", QuotaEndpoint.normalizeToken("Bearer abc"))
        assertEquals("abc", QuotaEndpoint.normalizeToken("bearer   abc"))
        assertThrows(QuotaConfigException::class.java) { QuotaEndpoint.normalizeToken("  ") }
    }

    @Test
    fun `Token 拒绝认证头中的控制字符和非 ASCII 字符`() {
        for (input in listOf("a\r\nb", "Bearer\ta", "ab\u0000c", "令牌")) {
            val error = assertThrows(QuotaConfigException::class.java) { QuotaEndpoint.normalizeToken(input) }
            assertTrue(error.message.orEmpty().contains("认证头不允许"))
        }
    }

    // ---------- 文案 ----------

    @Test
    fun `describe 覆盖主要失败类型`() {
        fun d(e: Throwable) = QuotaEndpoint.describe(e)
        assertTrue(d(AuthExpiredException()).contains("凭证无效"))
        assertTrue(d(AuthExpiredException()).contains("Token"))
        assertTrue(d(QuotaTimeoutException()).contains("超时"))
        assertTrue(d(QuotaSchemaException(null)).contains("schema=2"))
        assertTrue(d(QuotaSchemaException(1)).contains("当前 1"))
        assertTrue(d(QuotaSchemaException(null, invalidObject = true)).contains("relay_upstream_status"))
        assertTrue(d(QuotaParseException(RuntimeException())).contains("JSON"))
        assertTrue(d(QuotaHttpException(404)).contains("404"))
        assertTrue(d(QuotaHttpException(410)).contains("schema=2"))
        assertTrue(d(QuotaHttpException(502)).contains("服务端错误"))
        assertTrue(d(QuotaHttpException(418)).contains("418"))
        // 底层网络错误沿 cause 链识别
        assertTrue(d(QuotaException("request failed", UnknownHostException("x"))).contains("域名"))
        assertTrue(d(QuotaException("request failed", SSLHandshakeException("x"))).contains("TLS"))
        assertTrue(d(QuotaException("request failed", ConnectException("x"))).contains("无法连接"))
        assertTrue(d(QuotaException("request failed", java.io.IOException("x"))).contains("网络"))
        assertTrue(d(IllegalStateException("boom")).contains("未知错误"))
    }

    @Test
    fun `describe 不泄露 token 或地址`() {
        val msg = QuotaEndpoint.describe(QuotaException("request failed", UnknownHostException("secret.example.com")))
        assertTrue(!msg.contains("secret"))
    }

    @Test
    fun `hostOf 只给主机名 不含路径 query`() {
        assertEquals("relay.example.com", QuotaEndpoint.hostOf("https://relay.example.com/status/upstream?schema=2&k=secret"))
        assertEquals("relay.example.com", QuotaEndpoint.hostOf("relay.example.com"))
        assertEquals("?", QuotaEndpoint.hostOf("http://"))
    }

    @Test
    fun `targetOf 只保留 scheme 主机端口与路径`() {
        assertEquals(
            "https://relay.example.com:8443/status/upstream",
            QuotaEndpoint.targetOf("https://user:pass@relay.example.com:8443/status/upstream?schema=secret&token=key#private"),
        )
        assertEquals(
            "http://10.0.0.1:8080/status/upstream",
            QuotaEndpoint.targetOf("http://10.0.0.1:8080"),
        )
        assertEquals("http://[::1]:8080/path", QuotaEndpoint.targetOf("http://user:pass@[::1]:8080/path"))
        assertEquals("?", QuotaEndpoint.targetOf("http://"))
    }

    @Test
    fun `诊断日志钩子记录完整请求目标与 HTTP 码 且不含 token`() {
        val url = hostUrl()
        server.enqueue(MockResponse().setResponseCode(401))
        val lines = ArrayList<String>()
        QuotaEndpoint.probe(url, "super-secret-token") { lines += it }
        val all = lines.joinToString("\n")
        assertTrue(all, all.contains("fetch start target="))
        assertTrue(all, all.contains("HTTP 401"))
        assertTrue(all, all.contains("attempt 1/"))
        assertTrue(all, !all.contains("super-secret-token"))
    }

    // ---------- probe（MockWebServer，真实 HTTP） ----------

    private fun hostUrl(): String {
        server.start()
        return "http://${server.hostName}:${server.port}"
    }

    @Test
    fun `probe 成功 带上游数据时间 且请求带规整后的 schema 与 Bearer`() {
        val url = hostUrl()
        server.enqueue(
            MockResponse().setBody(
                """{"object":"relay_upstream_status","schema_version":2,"upstreams":{"glm":{"observed_at":"2026-11-02T05:59:00Z","windows":{"5h":{"used_percent":1}}}}}""",
            ),
        )
        val r = QuotaEndpoint.probe(url, "Bearer tok123")
        assertTrue(r is QuotaEndpoint.Probe.Success)
        assertEquals(1_793_599_140L, (r as QuotaEndpoint.Probe.Success).snapshot.observedEpochSeconds)
        val req = server.takeRequest()
        assertEquals("/status/upstream?schema=2", req.path)
        assertEquals("Bearer tok123", req.getHeader("Authorization"))
    }

    @Test
    fun `probe 401 给出凭证无效`() {
        val url = hostUrl()
        server.enqueue(MockResponse().setResponseCode(401))
        val r = QuotaEndpoint.probe(url, "bad") as QuotaEndpoint.Probe.Failure
        assertTrue(r.message.contains("凭证无效"))
    }

    @Test
    fun `probe 404 与 返回网页 与 旧 schema 各有指导`() {
        val url = hostUrl()
        server.enqueue(MockResponse().setResponseCode(404))
        assertTrue((QuotaEndpoint.probe(url, "t") as QuotaEndpoint.Probe.Failure).message.contains("404"))
        server.enqueue(MockResponse().setBody("<html>hello</html>"))
        assertTrue((QuotaEndpoint.probe(url, "t") as QuotaEndpoint.Probe.Failure).message.contains("JSON"))
        server.enqueue(MockResponse().setBody("""{"object":"relay_upstream_status","schema_version":1,"upstreams":{}}"""))
        assertTrue((QuotaEndpoint.probe(url, "t") as QuotaEndpoint.Probe.Failure).message.contains("版本不是 2"))
    }

    @Test
    fun `probe 地址非法不发请求`() {
        val r = QuotaEndpoint.probe("http://", "t") as QuotaEndpoint.Probe.Failure
        assertTrue(r.message.contains("格式不正确"))
    }

    @Test
    fun `probe 连接被拒 给出无法连接`() {
        val url = hostUrl()
        server.shutdown()
        val r = QuotaEndpoint.probe(url, "t") as QuotaEndpoint.Probe.Failure
        assertTrue(r.message, r.message.contains("无法连接") || r.message.contains("网络") || r.message.contains("超时"))
    }

    // ---------- P4：可取消试连 probeCancellable（走 QuotaQueries 传输共享层） ----------

    @Test
    fun `可取消试连保留原有诊断且不暴露凭证`() = runBlocking {
        val url = hostUrl()
        // 401：与同步 probe 相同的诊断文案；日志有完整请求目标与 HTTP 码，但没有 token
        server.enqueue(MockResponse().setResponseCode(401))
        val lines = ArrayList<String>()
        val r = QuotaEndpoint.probeCancellable(url, "super-secret-token") { lines += it }
        assertTrue((r as QuotaEndpoint.Probe.Failure).message.contains("凭证无效"))
        assertTrue("logs=$lines", lines.any { it.contains("fetch start target=") })
        assertTrue("logs=$lines", lines.any { it.contains("HTTP 401") })
        assertTrue("logs=$lines", lines.none { it.contains("super-secret-token") })
        assertEquals("/status/upstream?schema=2", server.takeRequest().path)

        // 地址非法：仍是 Failure（配置异常），不发请求
        val bad = QuotaEndpoint.probeCancellable("http://", "t") as QuotaEndpoint.Probe.Failure
        assertTrue(bad.message.contains("格式不正确"))

        // 取消：原样抛 CancellationException（页面销毁时不该回显成「失败」），底层 Call 被 cancel
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val job = launch(Dispatchers.IO) { QuotaEndpoint.probeCancellable(url, "tok") {} }
        withTimeout(5_000) { while (server.requestCount < 2) delay(20) }
        job.cancel()
        withTimeout(5_000) { job.join() }
        assertTrue(job.isCancelled) // 取消原样传递，没有被包成 Probe.Failure 正常返回
        assertEquals(2, server.requestCount)
    }
}
