package com.mar.miwidget.client.chelaile

import org.junit.Assert.assertThrows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/** ChelaileClient 的 HTTP 交互与响应解析测试（MockWebServer + 假 salt/key）。 */
class ChelaileClientTest {

    private val fakeSalt = "FAKESALT"
    private val fakeKey = "0123456789abcdef0123456789abcdef"
    private val server = MockWebServer()
    private val client = ChelaileClient(
        saltAndKey = SaltAndKey(fakeSalt, fakeKey),
        baseUrl = run { server.start(); server.url("/api").toString().trimEnd('/') },
    )
    private val req = LineRealtimeRequest(
        cityId = "040", lineId = "020-00001-1", targetOrder = 5,
        stationId = "020-90001", lat = 23.001001, lng = 113.001001,
    )

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(fakeKey.toByteArray(), "AES"))
        return Base64.getEncoder()
            .encodeToString(cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun `非加密响应映射 buses travels0 到 eta 字段`() {
        val body = """
            {"jsonr":{"code":0,"data":{"buses":[
              {"busId":"b1","order":3,"travels":[{"travelTime":240,"arrivalTime":1700000240000,"recommTip":"预计3站后到达"}]},
              {"busId":"b2","order":8,"travels":[]}
            ],"line":{"lineId":"020-00001-1","name":"B8","direction":1,"endSn":"广州东站"},
            "targetOrder":5,"realData":true}}}
        """.trimIndent()
        server.enqueue(MockResponse().setBody(body))
        val r = client.fetchRealtime(req)
        assertEquals("020-00001-1", r.lineId)
        assertEquals("B8", r.lineName)
        assertEquals(1, r.direction)
        assertEquals("广州东站", r.endStationName)
        assertEquals(5, r.targetOrder)
        assertTrue(r.realData)
        assertEquals(BusEta(240, 1700000240000L, "预计3站后到达", busId = "b1", stopsAway = 2), r.eta)
        assertEquals(emptyList<String>(), r.passedBuses)

        val sent = server.takeRequest()
        assertEquals("GET", sent.method)
        // 从实际请求 URL 断言完整参数键序列（固定顺序，DEFAULT_PARAMS 在前 + 增量 + cryptoSign 殿后）
        val url = sent.requestUrl!!
        val names = ArrayList<String>()
        for (fragment in url.encodedQuery!!.split("&")) {
            val k = fragment.substringBefore("=")
            if (k !in names) names.add(k)
        }
        assertEquals(
            listOf(
                "s", "wxs", "sign", "h5RealData", "v", "src", "ctm_mp", "vc",
                "favoriteGray", "gpstype", "geo_type", "scene",
                "cshow", "specail", "specialType", "cityId", "localCityId", "lineId",
                "targetOrder", "specialTargetOrder", "stationId", "lat", "lng",
                "geo_lat", "geo_lng", "userId", "h5Id", "unionId", "accountId", "secret",
                "cryptoSign",
            ),
            names,
        )
        // 固定签名常量（salt=FAKESALT，参数值来自上面的 req（合成数据）；算法变更会立刻暴露。req 参数变动须同步重算）
        assertEquals("7c763ef1f4e20be83c36e0dac8e13208", url.queryParameter("cryptoSign"))
    }

    @Test
    fun `加密响应解密后解析`() {
        val data = """{"buses":[{"travels":[{"travelTime":60,"arrivalTime":1700000060000,"recommTip":"1分钟后到达"}]}],"line":{"lineId":"x","name":"183路","direction":0},"targetOrder":6}"""
        val body = """{"jsonr":{"code":0,"data":{"encryptResult":"""" + encrypt(data) + """"}}}"""
        server.enqueue(MockResponse().setBody(body))
        val r = client.fetchRealtime(req)
        assertEquals("183路", r.lineName)
        assertEquals(60, r.eta!!.travelTime)
        assertEquals("1分钟后到达", r.eta!!.displayTime)
    }

    @Test
    fun `响应含前导噪声时仍能截取首个 JSON`() {
        val body = "garbage{\"jsonr\":{\"code\":0,\"data\":{\"buses\":[],\"line\":{\"name\":\"B8\"}}}}tail"
        server.enqueue(MockResponse().setBody(body))
        val r = client.fetchRealtime(req)
        assertEquals("B8", r.lineName)
        assertEquals(null, r.eta)
    }

    @Test
    fun `extractFirstJson 忽略字符串内与转义的花括号和引号`() {
        // 字符串值里的 { } " \ 不影响 depth 配对
        val raw = """x{"a":"}{{","b":"quote\"brace{","c":1}tail"""
        assertEquals("""{"a":"}{{","b":"quote\"brace{","c":1}""", client.extractFirstJson(raw))
        // 只有字符串外的 } 才闭合
        assertEquals("""{"s":"\\"}""", client.extractFirstJson("""{"s":"\\"}"""))
        assertNull(client.extractFirstJson("""{"s":"unterminated"""))
        assertNull(client.extractFirstJson("no brace"))
    }

    @Test
    fun `线上信封 status 00 也算成功并解密`() {
        // 线上实测（2026-11）：成功信封无 code 字段，用字符串 status="00" 表示
        val data = """{"buses":[{"travels":[{"travelTime":300,"arrivalTime":1700000300000,"recommTip":"5分钟后到达"}]}],"line":{"lineId":"020-00001-1","name":"B8","direction":1},"targetOrder":5,"realData":true}"""
        val body = """{"jsonr":{"data":{"encryptResult":"""" + encrypt(data) + """"},"status":"00"}}"""
        server.enqueue(MockResponse().setBody(body))
        val r = client.fetchRealtime(req)
        assertEquals("B8", r.lineName)
        assertEquals(300, r.eta!!.travelTime)
    }

    @Test
    fun `code 非 0 抛异常`() {
        server.enqueue(
            MockResponse().setBody("""{"jsonr":{"code":400,"msg":"bad"}}"""),
        )
        assertThrows(ChelaileException::class.java) { client.fetchRealtime(req) }
    }

    @Test
    fun `status 非 00 且无 code 抛异常`() {
        server.enqueue(
            MockResponse().setBody("""{"jsonr":{"status":"999","msg":"bad"}}"""),
        )
        assertThrows(ChelaileException::class.java) { client.fetchRealtime(req) }
    }

    @Test
    fun `HTTP 非 2xx 抛异常`() {
        server.enqueue(MockResponse().setResponseCode(502))
        assertThrows(ChelaileException::class.java) { client.fetchRealtime(req) }
    }

    @Test
    fun `请求头无手写 Accept-Encoding`() {
        server.enqueue(
            MockResponse().setBody("""{"jsonr":{"code":0,"data":{"buses":[]}}}"""),
        )
        client.fetchRealtime(req)
        val sent = server.takeRequest()
        // OkHttp 透明注入 "gzip"；断言没有手写 br/deflate（OkHttp 自管压缩）
        val enc = sent.headers.values("Accept-Encoding")
        assertTrue(enc.size <= 1)
        if (enc.isNotEmpty()) assertEquals("gzip", enc[0])
        assertEquals("1", sent.getHeader("xweb_xhr"))
        assertTrue(sent.getHeader("Referer")!!.startsWith("https://servicewechat.com/"))
    }

    @Test
    fun `travelTime 为负或缺失时 eta 为 null 0 保留为进站`() {
        val body = """
            {"jsonr":{"code":0,"data":{"buses":[
              {"travels":[{"travelTime":-1}]},
              {"travels":[{"travelTime":0,"arrivalTime":123,"recommTip":"即将到站"}]}
            ]}}}
        """.trimIndent()
        // 第一个 bus 的 travels[0] travelTime=-1 → null，取下一个 bus
        server.enqueue(MockResponse().setBody(body))
        val r = client.fetchRealtime(req)
        assertEquals(0, r.eta!!.travelTime)
        assertEquals("即将到站", r.eta!!.displayTime)
    }

    // ---------- 按车关注：busId / 站序 / 已过站 ----------

    @Test
    fun `已过站车辆进入 passedBuses 且不进 etas 候车站前车辆带 busId 与站数`() {
        val body = """
            {"jsonr":{"code":0,"data":{"buses":[
              {"busId":"p1","order":6,"distanceToWaitStn":-1,"travels":[]},
              {"busId":"a1","order":3,"distanceToWaitStn":1200,"travels":[{"travelTime":240,"arrivalTime":1700000240000,"recommTip":"4分钟"}]},
              {"busId":"p2","order":9,"distanceToWaitStn":-1,"travels":[]},
              {"order":7,"distanceToWaitStn":-1,"travels":[]},
              {"busId":"a2","order":5,"distanceToWaitStn":0,"travels":[{"travelTime":0,"arrivalTime":1700000000000,"recommTip":"即将到站"}]}
            ],"line":{"lineId":"020-00001-1","name":"B8","direction":1},"targetOrder":5,"realData":true}}}
        """.trimIndent()
        server.enqueue(MockResponse().setBody(body))
        val r = client.fetchRealtime(req)
        // 候车站前的两辆：按 travelTime 升序；站数 = targetOrder - order（order==targetOrder → 0 = 下一站到）
        assertEquals(
            listOf(
                BusEta(0, 1700000000000L, "即将到站", busId = "a2", stopsAway = 0),
                BusEta(240, 1700000240000L, "4分钟", busId = "a1", stopsAway = 2),
            ),
            r.etas,
        )
        // 已过站（order > targetOrder 且 distanceToWaitStn == -1）只进 passedBuses；无 busId 的过站车无法关联，丢弃
        assertEquals(listOf("p1", "p2"), r.passedBuses)
    }

    @Test
    fun `过站判定需 order 大于 targetOrder 且距离为负 缺字段不判过站`() {
        // 1) order > targetOrder 但距离非负：不是过站（也无 ETA），两表都不进
        server.enqueue(
            MockResponse().setBody(
                """{"jsonr":{"code":0,"data":{"buses":[
                    {"busId":"x","order":9,"distanceToWaitStn":50,"travels":[]}
                ],"targetOrder":5}}}""",
            ),
        )
        var r = client.fetchRealtime(req)
        assertEquals(emptyList<String>(), r.passedBuses)
        assertEquals(emptyList<BusEta>(), r.etas)

        // 2) order 缺失：不判过站
        server.enqueue(
            MockResponse().setBody(
                """{"jsonr":{"code":0,"data":{"buses":[
                    {"busId":"y","distanceToWaitStn":-1,"travels":[]}
                ],"targetOrder":5}}}""",
            ),
        )
        r = client.fetchRealtime(req)
        assertEquals(emptyList<String>(), r.passedBuses)

        // 3) targetOrder 缺失：无从比较，不判过站；带 ETA 的车仍进 etas 但无站数
        server.enqueue(
            MockResponse().setBody(
                """{"jsonr":{"code":0,"data":{"buses":[
                    {"busId":"z","order":9,"distanceToWaitStn":-1,"travels":[]},
                    {"busId":"a","order":3,"distanceToWaitStn":800,"travels":[{"travelTime":120}]}
                ]}}}""",
            ),
        )
        r = client.fetchRealtime(req)
        assertEquals(emptyList<String>(), r.passedBuses)
        assertEquals(listOf(BusEta(120, -1L, null, busId = "a", stopsAway = null)), r.etas)

        // 4) order ≤ targetOrder 但 distanceToWaitStn == -1：有 ETA 就仍是正常候车车辆，不判过站
        server.enqueue(
            MockResponse().setBody(
                """{"jsonr":{"code":0,"data":{"buses":[
                    {"busId":"w","order":4,"distanceToWaitStn":-1,"travels":[{"travelTime":90}]}
                ],"targetOrder":5}}}""",
            ),
        )
        r = client.fetchRealtime(req)
        assertEquals(emptyList<String>(), r.passedBuses)
        assertEquals(listOf(BusEta(90, -1L, null, busId = "w", stopsAway = 1)), r.etas)

        // 5) 距离字段缺失：仅凭 order 不判过站（两个条件必须同时成立）
        server.enqueue(
            MockResponse().setBody(
                """{"jsonr":{"code":0,"data":{"buses":[
                    {"busId":"v","order":9,"travels":[]}
                ],"targetOrder":5}}}""",
            ),
        )
        r = client.fetchRealtime(req)
        assertEquals(emptyList<String>(), r.passedBuses)
    }

    @Test
    fun `按车辅助字段类型不符时只让该字段缺失 过站车即使带 ETA 也不进 etas 哨兵值不算站数`() {
        // 1) 数字型 busId、浮点写法的整数 order / 距离（3.0 / -1.0）照常识别；带小数的距离（1200.5）视为缺失，不影响 ETA
        server.enqueue(
            MockResponse().setBody(
                """{"jsonr":{"code":0,"data":{"buses":[
                    {"busId":123,"order":3.0,"distanceToWaitStn":1200.5,"travels":[{"travelTime":120}]},
                    {"busId":"b","order":9.0,"distanceToWaitStn":-1.0,"travels":[]}
                ],"targetOrder":5}}}""",
            ),
        )
        var r = client.fetchRealtime(req)
        assertEquals(listOf(BusEta(120, -1L, null, busId = "123", stopsAway = 2)), r.etas)
        assertEquals(listOf("b"), r.passedBuses)

        // 2) 结构不符（对象 / 数组 / 非数字文本）：三个字段全部缺失，ETA 照常进 etas
        server.enqueue(
            MockResponse().setBody(
                """{"jsonr":{"code":0,"data":{"buses":[
                    {"busId":{"x":1},"order":[3],"distanceToWaitStn":"abc","travels":[{"travelTime":60}]}
                ],"targetOrder":5}}}""",
            ),
        )
        r = client.fetchRealtime(req)
        assertEquals(listOf(BusEta(60, -1L, null)), r.etas)
        assertEquals(emptyList<String>(), r.passedBuses)

        // 3) 两张表互斥：过站车即使带着 ETA 也只进 passedBuses、不进 etas
        //    （否则按车关注会先判「已过站」而静默结束，吞掉这条有效的到站预测）
        server.enqueue(
            MockResponse().setBody(
                """{"jsonr":{"code":0,"data":{"buses":[
                    {"busId":"p","order":9,"distanceToWaitStn":-1,"travels":[{"travelTime":200}]},
                    {"busId":"q","order":2,"distanceToWaitStn":300,"travels":[{"travelTime":100}]}
                ],"targetOrder":5}}}""",
            ),
        )
        r = client.fetchRealtime(req)
        assertEquals(listOf("p"), r.passedBuses)
        assertEquals(listOf(BusEta(100, -1L, null, busId = "q", stopsAway = 3)), r.etas)

        // 4) 哨兵：order = 0 不算站数；距离为 -1 以外的负值不判过站
        server.enqueue(
            MockResponse().setBody(
                """{"jsonr":{"code":0,"data":{"buses":[
                    {"busId":"z","order":0,"distanceToWaitStn":900,"travels":[{"travelTime":80}]},
                    {"busId":"w","order":9,"distanceToWaitStn":-2,"travels":[]}
                ],"targetOrder":5}}}""",
            ),
        )
        r = client.fetchRealtime(req)
        assertEquals(listOf(BusEta(80, -1L, null, busId = "z", stopsAway = null)), r.etas)
        assertEquals(emptyList<String>(), r.passedBuses)
    }

    // ---------- P4：queryLine（可取消挂起 API，一线一响应一完成） ----------

    private val baseUrl = server.url("/api").toString().trimEnd('/')

    private fun cancellableClient(
        readTimeout: Duration = Duration.ofSeconds(10),
        callTimeout: Duration = Duration.ZERO,
        listener: EventListener = EventListener.NONE,
    ) = ChelaileClient(
        saltAndKey = SaltAndKey(fakeSalt, fakeKey),
        baseUrl = baseUrl,
        http = OkHttpClient.Builder().readTimeout(readTimeout).callTimeout(callTimeout).eventListener(listener).build(),
    )

    /** 记录被 cancel 的请求（按 lineId 查询参数）。 */
    private class CancelLedger : EventListener() {
        val canceled = CopyOnWriteArrayList<String>()
        override fun canceled(call: Call) {
            canceled += call.request().url.queryParameter("lineId") ?: "?"
        }
    }

    private val okBody = """{"jsonr":{"code":0,"data":{"buses":[],"line":{"lineId":"x","name":"B8","direction":1},"targetOrder":5,"realData":true}}}}"""

    @Test
    fun `快线返回时慢线仍可取消`() = runBlocking {
        val ledger = CancelLedger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.requestUrl!!.queryParameter("lineId") == "fast") MockResponse().setBody(okBody)
                else MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
        }
        val c = cancellableClient(listener = ledger)
        val fast = async(Dispatchers.IO) { c.queryLine(req.copy(lineId = "fast")) }
        val slow = async(Dispatchers.IO) { c.queryLine(req.copy(lineId = "slow")) }
        // 快线独立完成，不等慢线
        assertEquals("B8", withTimeout(5_000) { fast.await() }.lineName)
        // 慢线仍在等响应头：此刻取消必须立刻收敛（Call.cancel），而不是等到 15s 超时
        withTimeout(5_000) { while (server.requestCount < 2) delay(20) }
        val t0 = System.nanoTime()
        slow.cancel()
        try {
            withTimeout(5_000) { slow.await() }
            fail("expected cancellation")
        } catch (_: CancellationException) {
        }
        assertTrue("cancel took ${(System.nanoTime() - t0) / 1_000_000}ms", (System.nanoTime() - t0) < 3_000_000_000L)
        assertTrue(slow.isCancelled)
        withTimeout(5_000) { while (ledger.canceled.isEmpty()) delay(20) }
        assertEquals(listOf("slow"), ledger.canceled)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `超时与主动取消可区分`() {
        repeat(3) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }

        // 1) 读超时：SocketTimeoutException（上层映射为 TIMEOUT）
        val readTimeout = cancellableClient(readTimeout = Duration.ofMillis(500))
        assertThrows(SocketTimeoutException::class.java) { runBlocking { readTimeout.queryLine(req) } }

        // 2) OkHttp callTimeout（原始是 InterruptedIOException）：同样以 SocketTimeoutException 抛出，cause 保留原始异常
        val callTimeout = cancellableClient(callTimeout = Duration.ofMillis(500))
        val e = assertThrows(SocketTimeoutException::class.java) { runBlocking { callTimeout.queryLine(req) } }
        assertTrue("cause should keep the callTimeout InterruptedIOException, got $e", e.cause is InterruptedIOException)

        // 3) 主动取消：CancellationException（既不是 IOException 也不是超时），底层 Call 被 cancel
        val ledger = CancelLedger()
        runBlocking {
            val c = cancellableClient(listener = ledger)
            val job = launch(Dispatchers.IO) { c.queryLine(req) }
            withTimeout(5_000) { while (server.requestCount < 3) delay(20) }
            job.cancel()
            withTimeout(5_000) { job.join() }
            assertTrue(job.isCancelled)
            withTimeout(5_000) { while (ledger.canceled.isEmpty()) delay(20) }
            assertEquals(listOf("020-00001-1"), ledger.canceled)
        }
    }

    @Test
    fun `明文与解密对缺 buses 均抛 ChelaileException`() {
        val noBusesData = """{"line":{"lineId":"020-00001-1","name":"B8","direction":1},"targetOrder":5,"realData":true}"""
        server.enqueue(MockResponse().setBody("""{"jsonr":{"code":0,"data":$noBusesData}}"""))
        assertThrows(ChelaileException::class.java) { client.fetchRealtime(req) }

        server.enqueue(MockResponse().setBody("""{"jsonr":{"code":0,"data":{"encryptResult":"${encrypt(noBusesData)}"}}}"""))
        assertThrows(ChelaileException::class.java) { client.fetchRealtime(req) }
    }

    @Test
    fun `坏密文 坏JSON 与畸形字段统一抛 ChelaileException`() {
        val payloads = listOf(
            """{"jsonr":{"code":0,"data":{"encryptResult":"***not-base64***"}}}""",
            """{"jsonr":{"code":0,"data":{"encryptResult":"AAAA"}}}""",
            """{"jsonr":{"code":0,"data":{"encryptResult":"${encrypt("not-json")}"}}}""",
            """{"jsonr":{"code":"not-an-int","data":{"buses":[]}}}""",
            """{"jsonr":{"code":0,"data":{"buses":"bad","line":{"name":"B8"}}}}""",
            """{"jsonr":{"code":0,"data":{"buses":[123],"line":{"name":"B8"}}}}""",
            """{"jsonr":{"code":0,"data":{"encryptResult":"${encrypt("""{"buses":"bad"}""")}"}}}""",
            """{"jsonr":{"code":0,"data":{"encryptResult":"${encrypt("""{"buses":[123]}""")}"}}}""",
        )
        for (body in payloads) {
            server.enqueue(MockResponse().setBody(body))
            assertThrows("expected ChelaileException for $body", ChelaileException::class.java) {
                client.fetchRealtime(req)
            }
        }

        server.enqueue(MockResponse().setResponseCode(502).setBody("bad gateway"))
        val httpEx = assertThrows(ChelaileHttpException::class.java) { client.fetchRealtime(req) }
        assertEquals(502, httpEx.code)
        assertTrue(httpEx is ChelaileException)
    }

    @Test
    fun `明文与解密等价载荷产出一致 LineRealtime`() {
        val data = """{"buses":[{"busId":"b1","order":3,"travels":[{"travelTime":240,"arrivalTime":1700000240000,"recommTip":"4分钟"}]}],"line":{"lineId":"020-00001-1","name":"B8","direction":1,"endSn":"广州东站"},"targetOrder":5,"realData":true}"""
        server.enqueue(MockResponse().setBody("""{"jsonr":{"code":0,"data":$data}}"""))
        server.enqueue(MockResponse().setBody("""{"jsonr":{"code":0,"data":{"encryptResult":"${encrypt(data)}"}}}"""))
        val plain = client.fetchRealtime(req)
        val decrypted = client.fetchRealtime(req)
        assertEquals(plain, decrypted)
    }

    @Test
    fun `明文与加密均拒绝含非法未加引号字面量的 JSON 并兼容 Json Default`() {
        val bogusPlain = """{"jsonr":{"code":0,"data":{"buses":[],"unused":bogus}}}"""
        val bogusEnc = """{"jsonr":{"code":0,"data":{"encryptResult":"${encrypt("""{"buses":[],"unused":bogus}""")}"}}}"""
        val nanPlain = """{"jsonr":{"code":0,"data":{"buses":[],"unused":NaN}}}"""
        val dupKeyBogusPlain = """{"jsonr":{"code":0,"data":{"buses":bogus,"buses":[]}}}"""
        val dupKeyNanEnc = """{"jsonr":{"code":0,"data":{"encryptResult":"${encrypt("""{"buses":NaN,"buses":[]}""")}"}}}"""
        for (body in listOf(bogusPlain, bogusEnc, nanPlain, dupKeyBogusPlain, dupKeyNanEnc)) {
            server.enqueue(MockResponse().setBody(body))
            assertThrows("expected ChelaileException for $body", ChelaileException::class.java) {
                client.fetchRealtime(req)
            }
        }

        val strictJsonClient = ChelaileClient(
            saltAndKey = SaltAndKey(fakeSalt, fakeKey),
            baseUrl = server.url("/api").toString().trimEnd('/'),
            json = Json.Default,
        )
        server.enqueue(MockResponse().setBody(dupKeyBogusPlain))
        assertThrows(ChelaileException::class.java) { strictJsonClient.fetchRealtime(req) }

        server.enqueue(MockResponse().setBody("""{"jsonr":{"code":0,"data":{"buses":[]}}}"""))
        val strictResult = strictJsonClient.fetchRealtime(req)
        assertTrue(strictResult.etas.isEmpty())
    }
}
