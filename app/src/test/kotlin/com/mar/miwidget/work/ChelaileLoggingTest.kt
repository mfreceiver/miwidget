package com.mar.miwidget.work

import com.mar.miwidget.client.chelaile.ChelaileClient
import com.mar.miwidget.client.chelaile.ChelaileException
import com.mar.miwidget.client.chelaile.LineRealtimeRequest
import com.mar.miwidget.client.chelaile.SaltAndKey
import com.mar.miwidget.client.chelaile.queryLine
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChelaileLoggingTest {
    @Test
    fun `公交日志只记录请求名及数字状态码`() = runTest {
        val request = LineRealtimeRequest("city", "line-id", 1, "station-id", 25.123, 121.456)
        val responses = listOf(
            Triple(200, """{"jsonr":{"code":31,"status":"12"}}""", "upstream error code=31 status=12"),
            Triple(200, """{"jsonr":{"code":42,"status":"upstream free text"}}""", "upstream error code=42 status=unknown"),
            Triple(503, "upstream body", null),
        )
        for ((code, body, upstreamLog) in responses) {
            val messages = mutableListOf<String>()
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("upstream message")
                    .body(body.toResponseBody())
                    .build()
            }.build()
            val client = ChelaileClient(
                SaltAndKey("test-salt", "test-key"),
                http = http,
                log = messages::add,
            )
            assertTrue(runCatching { client.queryLine(request) }.exceptionOrNull() is ChelaileException)
            assertEquals(listOfNotNull("GET bus detail", "HTTP $code", upstreamLog), messages)
        }
    }
}
