package com.mar.miwidget.work

import com.mar.miwidget.client.chelaile.ChelaileClient
import com.mar.miwidget.client.chelaile.ChelaileException
import com.mar.miwidget.client.chelaile.ChelaileHttpException
import com.mar.miwidget.client.chelaile.LineRealtimeRequest
import com.mar.miwidget.client.chelaile.SaltAndKey
import com.mar.miwidget.client.chelaile.queryLine
import com.mar.miwidget.client.quota.QuotaClient
import com.mar.miwidget.client.quota.QuotaSchemaException
import com.mar.miwidget.config.QuotaDisplaySettings
import com.mar.miwidget.config.QuotaSettings
import com.mar.miwidget.data.Entry
import com.mar.miwidget.data.ErrorKind
import com.mar.miwidget.data.OpenIntent
import com.mar.miwidget.data.QuotaItemKey
import com.mar.miwidget.data.QuotaItemRow
import com.mar.miwidget.data.QuotaSnapshot
import com.mar.miwidget.data.ResourceKey
import com.mar.miwidget.data.UiState
import com.mar.miwidget.data.busErrorKind
import com.mar.miwidget.data.toUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class BusHttpAndPhase3Test {

    @Test
    fun `共享池连接池与调度器共用且单路取消互不影响`() = runBlocking {
        val canceled = CopyOnWriteArrayList<String>()
        val listener = object : EventListener() {
            override fun canceled(call: Call) {
                canceled += call.request().url.queryParameter("lineId") ?: "?"
            }
        }
        val sharedHttp = BusHttp.client.newBuilder().eventListener(listener).build()
        BusHttp.newChelaileClient()
        assertSame(BusHttp.client.connectionPool, sharedHttp.connectionPool)
        assertSame(BusHttp.client.dispatcher, sharedHttp.dispatcher)

        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val slowAccepted = CountDownLatch(1)
        val stopServer = CountDownLatch(1)
        val heldSockets = CopyOnWriteArrayList<Socket>()
        val okBody = """{"jsonr":{"code":0,"data":{"buses":[],"line":{"lineId":"fast","name":"B8","direction":1},"targetOrder":5,"realData":true}}}"""
        val acceptThread = thread(isDaemon = true) {
            try {
                while (!server.isClosed) {
                    val sock = try {
                        server.accept()
                    } catch (_: Exception) {
                        break
                    }
                    heldSockets += sock
                    thread(isDaemon = true) {
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        val reqLine = reader.readLine().orEmpty()
                        while (true) {
                            val header = reader.readLine()
                            if (header.isNullOrEmpty()) break
                        }
                        if (reqLine.contains("lineId=slow")) {
                            slowAccepted.countDown()
                            stopServer.await(5, TimeUnit.SECONDS)
                        } else {
                            val bytes = okBody.toByteArray(Charsets.UTF_8)
                            val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                            sock.getOutputStream().write(resp.toByteArray(Charsets.US_ASCII))
                            sock.getOutputStream().write(bytes)
                            sock.getOutputStream().flush()
                        }
                        runCatching { sock.close() }.getOrDefault(Unit)
                    }
                }
            } finally {
                heldSockets.forEach { runCatching { it.close() }.getOrDefault(Unit) }
            }
        }

        try {
            val base = "http://127.0.0.1:${server.localPort}/api"
            val serviceClient = ChelaileClient(SaltAndKey("FAKESALT", "0123456789abcdef0123456789abcdef"), base, http = sharedHttp)
            val widgetClient = ChelaileClient(SaltAndKey("FAKESALT", "0123456789abcdef0123456789abcdef"), base, http = sharedHttp)
            val baseReq = LineRealtimeRequest("040", "slow", 5, "020-90001", 23.0, 113.0)

            val slowJob = async(Dispatchers.IO) { serviceClient.queryLine(baseReq) }
            assertTrue(slowAccepted.await(5, TimeUnit.SECONDS))

            val fastBeforeCancel = withTimeout(5_000) { widgetClient.queryLine(baseReq.copy(lineId = "fast")) }
            assertEquals("B8", fastBeforeCancel.lineName)

            slowJob.cancel()
            var cancelled = false
            try {
                withTimeout(5_000) { slowJob.await() }
            } catch (_: CancellationException) {
                cancelled = true
            }
            assertTrue(cancelled)
            withTimeout(5_000) { while (canceled.isEmpty()) delay(20) }
            assertEquals(listOf("slow"), canceled)

            val fastAfterCancel = withTimeout(5_000) { widgetClient.queryLine(baseReq.copy(lineId = "fast")) }
            assertEquals("B8", fastAfterCancel.lineName)
        } finally {
            stopServer.countDown()
            runCatching { server.close() }.getOrDefault(Unit)
            acceptThread.join(1_000)
        }
    }

    @Test
    fun `坏密文 缺 buses 与 HTTP 异常的 ChelaileException 均归为 API_CODE`() {
        fun interceptorClient(code: Int, body: String): ChelaileClient {
            val http = BusHttp.client.newBuilder().addInterceptor(
                Interceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("Mock")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                },
            ).build()
            return ChelaileClient(SaltAndKey("FAKESALT", "0123456789abcdef0123456789abcdef"), "http://localhost/api", http = http)
        }

        val req = LineRealtimeRequest("040", "L1", 1, "S1", 23.0, 113.0)
        val badDecrypt = assertThrows(ChelaileException::class.java) {
            interceptorClient(200, """{"jsonr":{"code":0,"data":{"encryptResult":"***bad***"}}}""").fetchRealtime(req)
        }
        assertEquals(ErrorKind.API_CODE, busErrorKind(badDecrypt))

        val missingBuses = assertThrows(ChelaileException::class.java) {
            interceptorClient(200, """{"jsonr":{"code":0,"data":{"line":{"name":"B8"}}}}""").fetchRealtime(req)
        }
        assertEquals(ErrorKind.API_CODE, busErrorKind(missingBuses))

        val httpErr = assertThrows(ChelaileHttpException::class.java) {
            interceptorClient(502, "bad gateway").fetchRealtime(req)
        }
        assertEquals(502, httpErr.code)
        assertEquals(ErrorKind.API_CODE, busErrorKind(httpErr))
    }

    @Test
    fun `upstreams 缺失或畸形触发 QuotaSchemaException 时保留上次额度快照并上报 API_CODE`() = runBlocking {
        val prevSnapshot = QuotaSnapshot(
            queriedAt = 1_000L,
            items = listOf(QuotaItemRow(QuotaItemKey("glm", null, "5h"), usedPct = 12.0)),
        )
        var state = UiState(
            endpointRevision = 1L,
            quotaEntry = Entry(snapshot = prevSnapshot),
            quota = prevSnapshot,
        )
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val engine = ExperienceEngine(
                scope = engineScope,
                update = { f -> f(state).also { state = it } },
                readTrips = { emptyList() },
                readEndpoint = {
                    QuotaSettings.EndpointRead.Valid(
                        endpoint = QuotaSettings.Endpoint("https://relay.example/status/upstream?schema=2", "tok"),
                        revision = 1L,
                    )
                },
                readDisplay = { QuotaDisplaySettings.DisplayConfig() },
                queryBusLine = { error("unused") },
                queryQuota = { throw QuotaSchemaException(null, invalidUpstreams = true) },
                now = { 2_000L },
            )

            val job = engine.admit(ResourceKey.Quota(1L), OpenIntent.RefreshNow)
            assertNotNull(job)
            job!!.join()

            assertEquals(prevSnapshot, state.quotaEntry?.snapshot)
            assertEquals(prevSnapshot, state.quota)
            assertEquals(ErrorKind.API_CODE, state.quotaEntry?.lastFailure?.kind)
            assertEquals(ErrorKind.API_CODE, state.lastError?.kind)

            val malformedHttp = BusHttp.client.newBuilder().addInterceptor(
                Interceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"object":"relay_upstream_status","schema_version":2,"upstreams":{"glm":false}}""".toResponseBody("application/json".toMediaType()))
                        .build()
                },
            ).build()
            val realClientEngine = ExperienceEngine(
                scope = engineScope,
                update = { f -> f(state).also { state = it } },
                readTrips = { emptyList() },
                readEndpoint = {
                    QuotaSettings.EndpointRead.Valid(
                        endpoint = QuotaSettings.Endpoint("https://relay.example/status/upstream?schema=2", "tok"),
                        revision = 1L,
                    )
                },
                readDisplay = { QuotaDisplaySettings.DisplayConfig() },
                queryBusLine = { error("unused") },
                queryQuota = { QuotaClient(token = "tok", baseUrl = "https://relay.example/status/upstream?schema=2", http = malformedHttp).fetchCancellable().toUi(2_500L) },
                now = { 2_500L },
            )
            // 先让状态清理 attempt 并在第二次真正发真实客户端请求
            val job2 = realClientEngine.admit(ResourceKey.Quota(1L), OpenIntent.RefreshNow)
            assertNotNull(job2)
            job2!!.join()
            assertEquals(prevSnapshot, state.quotaEntry?.snapshot)
            assertEquals(prevSnapshot, state.quota)
            assertEquals(ErrorKind.API_CODE, state.quotaEntry?.lastFailure?.kind)
        } finally {
            engineScope.cancel()
        }
    }
}
