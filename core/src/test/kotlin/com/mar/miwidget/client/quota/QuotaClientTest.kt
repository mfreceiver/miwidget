package com.mar.miwidget.client.quota

import org.junit.Assert.assertThrows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.time.Duration
import java.io.IOException
import java.net.ConnectException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** QuotaClient 解析（发现式）、错误语义与诊断日志测试；纯函数细节见 [QuotaParserTest]。 */
class QuotaClientTest {

    private val server = MockWebServer()
    private val json = Json { ignoreUnknownKeys = true }

    private fun client(
        url: String,
        http: OkHttpClient = quickHttp(),
        backoff: Long = 0,
        log: (String) -> Unit = {},
    ) =
        QuotaClient(
            token = "grpo-test-token",
            baseUrl = url,
            http = http,
            json = json,
            backoffMillis = backoff,
            log = log,
        )

    private fun quickHttp(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(Duration.ofMillis(500))
        .readTimeout(Duration.ofMillis(500))
        .build()

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun start(): String {
        server.start()
        return server.url("/status/upstream?schema=2").toString()
    }

    /** 夹具：glm + codex-1 + 两个反重力账号（gemini / 3p 池），键序即上游遍历顺序。 */
    internal fun fullBody(): String = """
        {"object":"relay_upstream_status","schema_version":2,"server_time":1700000000,"upstreams":{
          "glm":{"provider":"glm","display_name":"GLM Coding","windows":{"5h":{"used_percent":93,"resets_at":"2023-11-15T00:30:00Z"}}},
          "codex-1":{"provider":"codex","display_name":"ChatGPT (Codex)","windows":{"1w":{"used_percent":2.875,"resets_at":"2023-11-24T17:46:29Z"}}},
          "ag-mfe":{"provider":"antigravity","display_name":"Antigravity","pools":{
            "gemini":{"display_name":"Gemini","5h":{"used_percent":12.5,"resets_at":"2023-11-15T00:30:00Z"},"1w":{"used_percent":45.0,"resets_at":"2023-11-21T08:00:00Z"}},
            "3p":{"display_name":"Claude and GPT models","5h":{"used_percent":60.0,"resets_at":"2023-11-15T00:40:00Z"},"1w":{"used_percent":80.0,"resets_at":"2023-11-21T05:20:00Z"}}
          }},
          "ag-mfr":{"provider":"antigravity","display_name":"Antigravity","pools":{
            "gemini":{"display_name":"Gemini","5h":{"used_percent":1.0},"1w":{"used_percent":2.0}},
            "3p":{"display_name":"Claude and GPT models","5h":{"used_percent":3.0},"1w":{"used_percent":4.0}}
          }}
        }}
        """.trimIndent()

    @Test
    fun `正常解析 按上游顺序发现 glm codex 与两个反重力账号的全部窗口 共 10 项`() {
        val url = start()
        server.enqueue(MockResponse().setBody(fullBody()))
        val snap = client(url).fetch()

        assertEquals(
            listOf(
                "glm/5h",
                "codex-1/1w",
                "ag-mfe/gemini/5h", "ag-mfe/gemini/1w", "ag-mfe/3p/5h", "ag-mfe/3p/1w",
                "ag-mfr/gemini/5h", "ag-mfr/gemini/1w", "ag-mfr/3p/5h", "ag-mfr/3p/1w",
            ),
            snap.items.map { it.key.id },
        )
        val glm = snap.items[0]
        assertEquals(QuotaItemStatus.OK, glm.status)
        assertEquals(QuotaItemKey("glm", null, "5h"), glm.key)
        assertEquals("GLM Coding", glm.nodeDisplayName)
        assertNull(glm.poolDisplayName)
        assertEquals(93.0, glm.usedPercent)
        assertEquals(1_700_008_200_000L, glm.resetsAt) // 2023-11-15T00:30:00Z，epoch ms
        assertNull(glm.windowStartedAt)
        assertFalse(glm.stale)

        val codex = snap.items[1]
        assertEquals(2.875, codex.usedPercent)
        assertEquals(1_700_847_989_000L, codex.resetsAt)

        val gemini5h = snap.items[2]
        assertEquals("Gemini", gemini5h.poolDisplayName)
        assertEquals("Antigravity", gemini5h.nodeDisplayName)
        assertEquals(12.5, gemini5h.usedPercent)
        val threeP1w = snap.items[5]
        assertEquals(QuotaItemKey("ag-mfe", "3p", "1w"), threeP1w.key)
        assertEquals("Claude and GPT models", threeP1w.poolDisplayName)
        assertEquals(80.0, threeP1w.usedPercent)
        // observed_at 全缺 → null
        assertNull(snap.observedEpochSeconds)

        // 请求带 Bearer
        val sent = server.takeRequest()
        assertEquals("Bearer grpo-test-token", sent.getHeader("Authorization"))
        assertTrue(sent.path!!.contains("schema=2"))
    }

    @Test
    fun `缺席节点不产生占位项 只发现 glm 5h`() {
        val url = start()
        val body = """{"object":"relay_upstream_status","schema_version":2,"upstreams":{"glm":{"windows":{"5h":{"used_percent":1}}}}}"""
        server.enqueue(MockResponse().setBody(body))
        val snap = client(url).fetch()
        assertEquals(listOf("glm/5h"), snap.items.map { it.key.id })
        assertEquals(QuotaItemStatus.OK, snap.items.single().status)
    }

    @Test
    fun `不含 used_percent 或 remaining_percent 键的成员不是窗口 被忽略`() {
        val url = start()
        val body = """
        {"object":"relay_upstream_status","schema_version":2,"upstreams":{
          "glm":{"windows":{}},
          "codex-1":{"windows":{"1w":{"resets_at":"2023-11-15T00:30:00Z"}}},
          "antigravity":{"pools":{"gemini":{"display_name":"Gemini","5h":{}},"3p":{"display_name":"3P"}}}
        }}
        """.trimIndent()
        server.enqueue(MockResponse().setBody(body))
        val snap = client(url).fetch()
        assertTrue(snap.items.isEmpty())
    }


    @Test
    fun `401 抛 AuthExpired 不重试`() {
        val url = start()
        server.enqueue(MockResponse().setResponseCode(401))
        assertThrows(AuthExpiredException::class.java) { client(url).fetch() }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `403 抛 AuthExpired`() {
        val url = start()
        server.enqueue(MockResponse().setResponseCode(403))
        assertThrows(AuthExpiredException::class.java) { client(url).fetch() }
    }

    @Test
    fun `认证响应头先于迟到的响应体决定失败类型`() = runBlocking {
        val url = start()
        for (code in listOf(401, 403)) {
            server.enqueue(MockResponse().setResponseCode(code).setBody("slow").setBodyDelay(2, TimeUnit.SECONDS))
        }
        assertThrows(AuthExpiredException::class.java) { client(url).fetch() }
        val failure = try {
            client(url).fetchCancellable()
            error("expected AuthExpiredException")
        } catch (e: AuthExpiredException) {
            e
        }
        assertTrue(failure.message.orEmpty().contains("403"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `连续超时抛 QuotaTimeout 且尝试两次`() {
        val url = start()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        assertThrows(QuotaTimeoutException::class.java) { client(url).fetch() }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `首次失败二次成功不抛异常`() {
        val url = start()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(
            MockResponse().setBody(
                """{"object":"relay_upstream_status","schema_version":2,"upstreams":{"glm":{"windows":{"5h":{"used_percent":5}}}}}""",
            ),
        )
        val snap = client(url).fetch()
        assertEquals(5.0, snap.items.single().usedPercent)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `混排 timeout 与 IOException 不算连续超时`() {
        val url = start()
        // 第一次超时（NO_RESPONSE），第二次连接被断（IOException 非 SocketTimeoutException）
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        assertThrows(QuotaException::class.java) { client(url).fetch() }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `真实 schema 2 抽样结构 RFC3339 resets_at 与 window_started_at 解析为 epoch ms`() {
        val url = start()
        val body = """
        {"object":"relay_upstream_status","schema_version":2,"server_time":1793599168,
         "upstreams":{
           "glm":{"provider":"glm","display_name":"GLM","scope":"team","node_id":"glm",
             "identity_status":"ok","observed_at":"2026-11-02T05:59:00Z","stale":false,
             "poll":{"interval_seconds":300},
             "windows":{"5h":{"used_percent":87.5,"remaining_percent":12.5,
                 "resets_at":"2026-11-02T05:59:28Z","window_started_at":"2026-11-02T00:59:28Z"},
               "fable":{"used_percent":1}}},
           "codex-1":{"provider":"codex","display_name":"Codex","node_id":"codex-1","stale":false,
             "windows":{"1w":{"used_percent":3.2,"remaining_percent":96.8,
                 "resets_at":"2026-11-05T00:00:00Z","window_started_at":"2026-10-29T00:00:00Z"}}},
           "antigravity":{"provider":"antigravity","display_name":"Antigravity",
             "observed_at":"2026-11-02T06:00:00Z",
             "pools":{
               "gemini":{
                 "display_name":"Gemini",
                 "5h":{"used_percent":15.0,"resets_at":"2026-11-02T05:59:28Z"},
                 "1w":{"used_percent":25.0,"resets_at":"2026-11-09T12:00:00+08:00"}
               },
               "3p":{
                 "display_name":"Claude and GPT models",
                 "5h":{"used_percent":35.0,"resets_at":"2026-11-02T05:59:28Z"},
                 "1w":{"used_percent":45.0,"resets_at":"2026-11-09T12:00:00Z"}
               }
             }}
         }}
        """.trimIndent()
        server.enqueue(MockResponse().setBody(body))
        val snap = client(url).fetch()

        assertEquals(
            listOf("glm/5h", "glm/fable", "codex-1/1w", "antigravity/gemini/5h", "antigravity/gemini/1w", "antigravity/3p/5h", "antigravity/3p/1w"),
            snap.items.map { it.key.id },
        )
        val glm = snap.items[0]
        assertEquals(QuotaItemStatus.OK, glm.status)
        assertEquals(87.5, glm.usedPercent)
        assertEquals(1_793_599_168_000L, glm.resetsAt) // RFC3339 Z
        assertEquals(1_793_581_168_000L, glm.windowStartedAt) // 2026-11-02T00:59:28Z = 5h 窗口起点
        assertEquals(1_793_599_140_000L, glm.observedAt) // 2026-11-02T05:59:00Z
        assertEquals(1_793_599_140_000L, snap.items[1].observedAt)

        val codex = snap.items[2]
        assertEquals(3.2, codex.usedPercent)
        assertEquals(1_793_836_800_000L, codex.resetsAt)
        assertEquals(1_793_232_000_000L, codex.windowStartedAt) // 2026-10-29T00:00:00Z
        assertNull(codex.observedAt)

        val gemini1w = snap.items[4]
        assertEquals(25.0, gemini1w.usedPercent)
        assertEquals(1_794_196_800_000L, gemini1w.resetsAt) // 2026-11-09T12:00:00+08:00
        assertEquals(1_793_599_200_000L, snap.items[3].observedAt) // 2026-11-02T06:00:00Z
        assertEquals(1_793_599_200_000L, gemini1w.observedAt)

        assertEquals(35.0, snap.items[5].usedPercent)
        assertEquals(45.0, snap.items[6].usedPercent)
        assertEquals(1_793_599_200_000L, snap.items[5].observedAt)
        assertEquals(1_793_599_200_000L, snap.items[6].observedAt)

        // 上游数据时间 = 全部节点 observed_at 的最新值 = antigravity(06:00:00Z) vs glm(05:59:00Z)
        assertEquals(1_793_599_200L, snap.observedEpochSeconds)
    }

    @Test
    fun `observed_at 取全部节点最新值并透传到对应项 全缺失为 null`() {
        val c = client(start())
        val two = c.parseSnapshot("""{"object":"relay_upstream_status","schema_version":2,"upstreams":{
          "glm":{"observed_at":"2026-11-02T05:59:00Z","windows":{"5h":{"used_percent":1}}},
          "codex-1":{"observed_at":"2026-11-02T05:50:00Z","windows":{"1w":{"used_percent":2}}},
          "antigravity":{"observed_at":"2026-11-02T06:30:00Z","pools":{"gemini":{"display_name":"Gemini","5h":{"used_percent":3}}}}}}""")
        assertEquals(1_793_601_000L, two.observedEpochSeconds)
        assertEquals(
            listOf(1_793_599_140_000L, 1_793_598_600_000L, 1_793_601_000_000L),
            two.items.map { it.observedAt },
        )
        val antiFirst = c.parseSnapshot("""{"object":"relay_upstream_status","schema_version":2,"upstreams":{
          "glm":{"observed_at":"2026-11-02T06:00:00Z","windows":{"5h":{"used_percent":1}}},
          "antigravity":{"observed_at":"2026-11-02T05:30:00Z","pools":{"gemini":{"display_name":"Gemini","5h":{"used_percent":3}}}}}}""")
        assertEquals(1_793_599_200L, antiFirst.observedEpochSeconds)
        assertEquals(
            listOf(1_793_599_200_000L, 1_793_597_400_000L),
            antiFirst.items.map { it.observedAt },
        )
        // 畸形 observed_at 的节点不参与取最大值，项级同样为 null
        val bad = c.parseSnapshot("""{"object":"relay_upstream_status","schema_version":2,"upstreams":{
          "glm":{"observed_at":"yesterday","windows":{"5h":{"used_percent":1}}},
          "antigravity":{"observed_at":1793599140,"pools":{"gemini":{"5h":{"used_percent":3}}}}}}""")
        assertNull(bad.observedEpochSeconds)
        assertEquals(listOf(null, null), bad.items.map { it.observedAt })
        val none = c.parseSnapshot("""{"object":"relay_upstream_status","schema_version":2,"server_time":5,"upstreams":{"glm":{"windows":{"5h":{"used_percent":1}}}}}""")
        assertNull(none.observedEpochSeconds)
        assertNull(none.items.single().observedAt)
    }

    @Test
    fun `池只有 display_name 无窗口 不产生项`() {
        val c = client(start())
        val body = """
        {"object":"relay_upstream_status","schema_version":2,"upstreams":{
          "antigravity":{
            "pools":{
              "gemini":{"display_name":"Gemini"},
              "3p":{"display_name":"Claude and GPT models"}
            }
          }
        }}
        """.trimIndent()
        val snap = c.parseSnapshot(body)
        assertTrue(snap.items.isEmpty())
    }

    @Test
    fun `池内窗口键与 display_name 顺序任意 按 JSON 出现顺序解析`() {
        val c = client(start())
        // 顺序 1：1w 在前，display_name 居中，5h 在后；其他未知对象键忽略
        // 顺序 2：display_name 在后
        val body = """
        {"object":"relay_upstream_status","schema_version":2,"upstreams":{
          "antigravity":{
            "pools":{
              "gemini":{
                "1w":{"used_percent":40.0,"resets_at":"2023-11-21T08:00:00Z"},
                "display_name":"Gemini",
                "extra_meta":"some_text",
                "5h":{"used_percent":20.0,"resets_at":"2023-11-15T00:30:00Z"}
              },
              "3p":{
                "5h":{"used_percent":70.0,"resets_at":"2023-11-15T00:40:00Z"},
                "1w":{"used_percent":90.0,"resets_at":"2023-11-21T05:20:00Z"},
                "display_name":"Claude and GPT models"
              }
            }
          }
        }}
        """.trimIndent()
        val snap = c.parseSnapshot(body)
        assertEquals(
            listOf("antigravity/gemini/1w", "antigravity/gemini/5h", "antigravity/3p/5h", "antigravity/3p/1w"),
            snap.items.map { it.key.id },
        )
        assertEquals(listOf(40.0, 20.0, 70.0, 90.0), snap.items.map { it.usedPercent })
        assertEquals("Gemini", snap.items[0].poolDisplayName)
    }

    @Test
    fun `schema version 非 2 或缺失抛 QuotaException`() {
        val url = start()
        server.enqueue(
            MockResponse().setBody("""{"object":"relay_upstream_status","schema_version":1,"upstreams":{}}"""),
        )
        val ex = assertThrows(QuotaException::class.java) { client(url).fetch() }
        assertTrue(ex.message!!.contains("schema_version"))
        server.enqueue(MockResponse().setBody("""{"upstreams":{}}"""))
        assertThrows(QuotaException::class.java) { client(url).fetch() }
    }

    @Test
    fun `HTTP 200 错误封套不重试 合法空树返回空快照`() {
        val client = client(start())
        server.enqueue(MockResponse().setBody("""{"object":"other","schema_version":2,"upstreams":{}}"""))
        val error = assertThrows(QuotaSchemaException::class.java) { client.fetch() }
        assertTrue(error.invalidObject)
        assertEquals(1, server.requestCount)

        server.enqueue(MockResponse().setBody("""{"object":"relay_upstream_status","schema_version":2,"upstreams":{}}"""))
        assertTrue(client.fetch().items.isEmpty())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `410 旧契约退役抛 QuotaException 不重试`() {
        val url = start()
        server.enqueue(
            MockResponse().setResponseCode(410).setBody(
                """{"code":"upstream_quota_contract_retired","message":"retry with ?schema=2"}""",
            ),
        )
        assertThrows(QuotaException::class.java) { client(url).fetch() }
        assertEquals(1, server.requestCount)
    }

    // ---------- 纯函数 ----------

    @Test
    fun `parseInstantMs 只接受 RFC3339 数字 北京墙钟 垃圾串 null 均 null`() {
        assertNull(QuotaParser.parseInstantMs(JsonPrimitive(1700009000))) // Unix 秒数字：schema 2 不再有
        assertNull(QuotaParser.parseInstantMs(JsonPrimitive("2023-11-15 08:30:00"))) // schema 1 北京墙钟已退役
        assertNull(QuotaParser.parseInstantMs(JsonPrimitive("garbage")))
        assertNull(QuotaParser.parseInstantMs(JsonPrimitive("")))
        assertNull(QuotaParser.parseInstantMs(null))
        assertNull(QuotaParser.parseInstantMs(JsonNull))
        assertNull(QuotaParser.parseInstantMs(kotlinx.serialization.json.JsonObject(emptyMap())))
    }

    @Test
    fun `parseInstantMs 支持 RFC3339 Z 后缀 纳秒 与 offset`() {
        // 秒级 Z
        assertEquals(1_793_599_168_000L, QuotaParser.parseInstantMs(JsonPrimitive("2026-11-02T05:59:28Z")))
        // 纳秒精度 Z
        assertEquals(1_793_599_168_123L, QuotaParser.parseInstantMs(JsonPrimitive("2026-11-02T05:59:28.123456789Z")))
        // +08:00 offset（= 同一时刻的北京写法）
        assertEquals(1_793_599_168_000L, QuotaParser.parseInstantMs(JsonPrimitive("2026-11-02T13:59:28+08:00")))
        // -05:00 offset
        assertEquals(1_793_599_168_000L, QuotaParser.parseInstantMs(JsonPrimitive("2026-11-02T00:59:28-05:00")))
        // 非法 RFC3339 形态回 null（含 T 但解析不了）
        assertNull(QuotaParser.parseInstantMs(JsonPrimitive("2026-13-02T05:59:28Z")))
    }

    @Test
    fun `formatPercent 整数无小数 浮点至多两位`() {
        assertEquals("93%", QuotaItem.formatPercent(93.0))
        assertEquals("2.88%", QuotaItem.formatPercent(2.875))
        assertEquals("2.9%", QuotaItem.formatPercent(2.90))
        assertNull(QuotaItem.formatPercent(null))
    }

    @Test
    fun `formatPercent 固定 Locale ROOT 不随设备语言变`() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("12.5%", QuotaItem.formatPercent(12.5))
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            assertEquals("2.88%", QuotaItem.formatPercent(2.875))
            assertEquals("100%", QuotaItem.formatPercent(100.0))
        } finally {
            Locale.setDefault(previous)
        }
    }

    // ---------- 日志诊断测试 ----------

    @Test
    fun `fetch 记录 start target 与 HTTP 失败诊断`() {
        val url = start()
        server.enqueue(
            MockResponse()
                .setResponseCode(500)
                .setHeader("Content-Type", "application/json; charset=utf-8")
                .setBody("""{"error":"internal_server_error"}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(500)
                .setHeader("Content-Type", "application/json; charset=utf-8")
                .setBody("""{"error":"internal_server_error"}"""),
        )
        val logs = ArrayList<String>()
        val c = client(url, log = { logs += it })
        assertThrows(QuotaHttpException::class.java) { c.fetch() }

        assertTrue(logs.any { it.startsWith("fetch start target=") && it.endsWith("/status/upstream") })
        val failLog = logs.first { it.contains("attempt 1/") }
        assertTrue(failLog.contains("HTTP 500"))
        assertTrue(failLog.contains("contentType=application/json"))
        assertTrue(failLog.contains("len="))
        assertTrue(failLog, !failLog.contains("internal_server_error"))
    }

    @Test
    fun `parse 失败输出 schema_version 不对与响应元数据`() {
        val url = start()
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody("""{"object":"relay_upstream_status","schema_version":1,"upstreams":{}}"""),
        )
        val logs = ArrayList<String>()
        val c = client(url, log = { logs += it })
        assertThrows(QuotaSchemaException::class.java) { c.fetch() }

        val parseLog = logs.first { it.contains("parse failed: schema_version 不对") }
        assertTrue(parseLog.contains("version=1"))
        assertTrue(parseLog.contains("HTTP 200"))
        assertTrue(parseLog.contains("contentType=application/json"))
        assertTrue(parseLog.contains("len="))
    }

    @Test
    fun `parse 失败输出根本不是 JSON 与响应元数据`() {
        val url = start()
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/html")
                .setBody("<html>\n<head><title>Login</title></head>\n<body>Please login</body>\n</html>"),
        )
        val logs = ArrayList<String>()
        val c = client(url, log = { logs += it })
        assertThrows(QuotaParseException::class.java) { c.fetch() }

        val parseLog = logs.first { it.contains("parse failed: 根本不是 JSON") }
        assertTrue(parseLog.contains("HTTP 200"))
        assertTrue(parseLog.contains("contentType=text/html"))
        assertTrue(parseLog.contains("len="))
        assertTrue(parseLog.contains("QuotaParseException"))
    }

    @Test
    fun `解析失败日志剔除 URL 凭证和响应头正文中的凭证`() {
        val url = start().toHttpUrl().newBuilder()
            .username("private-user")
            .password("private-password")
            .addPathSegment("grpo-test-token")
            .setQueryParameter("schema", "private-schema")
            .addQueryParameter("token", "private-query")
            .fragment("private-fragment")
            .build()
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/html; private=private-header")
                .setHeader("Authorization", "Basic private-auth-header")
                .setBody("Authorization: Bearer private-response-token\npassword=private-body")
        )
        val logs = mutableListOf<String>()
        assertThrows(QuotaParseException::class.java) { client(url.toString(), log = { logs += it }).fetch() }
        assertTrue(logs.any { it.contains("/status/upstream/***") })
        assertTrue(logs.any { it.contains("contentType=text/html") })
        assertTrue(logs.joinToString("\n"), logs.none { it.contains("private-") || it.contains("grpo-test-token") })
    }

    @Test
    fun `IO 日志保留异常类型链并剔除各层凭证消息`() {
        val url = start()
        val http = quickHttp().newBuilder().addInterceptor {
            throw IOException(
                "Authorization: Bearer grpo-test-token",
                ConnectException("failed https://hidden-user:hidden-password@relay.example/?token=hidden-token"),
            )
        }.build()
        val logs = mutableListOf<String>()
        assertThrows(QuotaException::class.java) { client(url, http = http, log = { logs += it }).fetch() }
        assertEquals(2, logs.count { it.contains("IOException -> ConnectException") })
        assertTrue(logs.joinToString("\n"), logs.none { it.contains("hidden-") || it.contains("grpo-test-token") })
    }

    @Test
    fun `IO 超时输出异常 cause 链摘要`() {
        val url = start()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val logs = ArrayList<String>()
        val c = client(url, log = { logs += it })
        assertThrows(QuotaTimeoutException::class.java) { c.fetch() }

        val timeoutLogs = logs.filter { it.contains("timeout after") }
        assertEquals(2, timeoutLogs.size)
        assertTrue(timeoutLogs[0].contains("SocketTimeoutException"))
    }

    // ---------- P4：可取消挂起路径 fetchCancellable（设置页试连 / 传输共享层走这里） ----------

    @Test
    fun `节点在但窗口全缺或合法空 upstreams 返回空列表 upstreams 缺失或全畸形抛异常`() {
        val url = start()
        // 合法空窗口节点与显式 upstreams: {} 均返回空快照（由 app 层按快照语义决定后续）
        server.enqueue(
            MockResponse().setBody(
                """{"object":"relay_upstream_status","schema_version":2,"upstreams":{"glm":{},"antigravity":{"pools":{}},"codex-1":{"windows":{}}}}""",
            ),
        )
        val snap = runBlocking { client(url).fetchCancellable() }
        assertTrue(snap.items.isEmpty())
        assertNull(snap.observedEpochSeconds)

        server.enqueue(MockResponse().setBody("""{"object":"relay_upstream_status","schema_version":2,"upstreams":{}}"""))
        assertTrue(runBlocking { client(url).fetchCancellable() }.items.isEmpty())
        server.enqueue(MockResponse().setBody("""{"object":"relay_upstream_status","schema_version":2}"""))
        assertThrows(QuotaSchemaException::class.java) { runBlocking { client(url).fetchCancellable() } }
        server.enqueue(MockResponse().setBody("""{"object":"relay_upstream_status","schema_version":2,"upstreams":[]}"""))
        assertThrows(QuotaSchemaException::class.java) { runBlocking { client(url).fetchCancellable() } }
        server.enqueue(MockResponse().setBody("""{"object":"relay_upstream_status","schema_version":2,"upstreams":{"glm":false}}"""))
        assertThrows(QuotaSchemaException::class.java) { runBlocking { client(url).fetchCancellable() } }
        assertEquals(5, server.requestCount)
    }

    @Test
    fun `同步与可取消路径超时期望文案一致`() {
        val url = start()
        repeat(4) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }
        val c = client(url)
        val syncEx = assertThrows(QuotaTimeoutException::class.java) { c.fetch() }
        val cancelEx = assertThrows(QuotaTimeoutException::class.java) { runBlocking { c.fetchCancellable() } }
        assertEquals("重试后仍未收到响应", syncEx.message)
        assertEquals("重试后仍未收到响应", cancelEx.message)
    }

    @Test
    fun `根不是 JSON 对象抛 QuotaParseException`() {
        val c = client(start())
        assertThrows(QuotaParseException::class.java) { c.parseSnapshot("[1,2,3]") }
        assertThrows(QuotaParseException::class.java) { c.parseSnapshot("\"text\"") }
        assertThrows(QuotaParseException::class.java) { c.parseSnapshot("null") }
        assertThrows(QuotaParseException::class.java) { c.parseSnapshot("<html>") }
    }

    @Test
    fun `退避中取消不发第二次`() = runBlocking {
        val url = start()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val logs = ArrayList<String>()
        val c = client(url, backoff = 60_000, log = { logs += it })
        val job = launch(Dispatchers.IO) { c.fetchCancellable() }
        try {
            // 第一次尝试已超时，正卡在 60s 退避的 delay 里
            withTimeout(10_000) { while (logs.none { it.contains("timeout after") }) delay(20) }
        } finally {
            job.cancel()
        }
        val t0 = System.nanoTime()
        withTimeout(5_000) { job.join() }
        assertTrue("cancel took ${(System.nanoTime() - t0) / 1_000_000}ms", (System.nanoTime() - t0) < 2_000_000_000L)
        assertTrue(job.isCancelled)
        assertEquals(1, server.requestCount) // 退避被取消，没有第二次
    }

    @Test
    fun `callTimeout与socket超时分类一致`() = runBlocking {
        val url = start()
        // OkHttp callTimeout 到期抛的是 InterruptedIOException（不是 SocketTimeoutException）
        val callTimeoutHttp = OkHttpClient.Builder()
            .connectTimeout(Duration.ofMillis(500))
            .readTimeout(Duration.ofSeconds(10))
            .callTimeout(Duration.ofMillis(500))
            .build()
        repeat(4) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }

        suspend fun capture(http: OkHttpClient): Pair<Throwable?, List<String>> {
            val logs = ArrayList<String>()
            val e = try {
                client(url, http = http, log = { logs += it }).fetchCancellable()
                null
            } catch (e: Throwable) {
                e
            }
            return e to logs
        }

        val (e1, logs1) = capture(callTimeoutHttp)
        val (e2, logs2) = capture(quickHttp()) // socket 读超时
        assertTrue("got $e1", e1 is QuotaTimeoutException)
        assertTrue("got $e2", e2 is QuotaTimeoutException)
        // 两种超时都按「超时」记日志（不是 failed in），所以「连续超时」判定一致
        for (logs in listOf(logs1, logs2)) {
            assertEquals(2, logs.count { it.contains("timeout after") })
            assertEquals(0, logs.count { it.contains("failed in") })
        }
        assertEquals(4, server.requestCount)
    }
}
