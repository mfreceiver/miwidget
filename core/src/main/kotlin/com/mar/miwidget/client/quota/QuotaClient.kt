package com.mar.miwidget.client.quota

import com.mar.miwidget.client.executeCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import java.io.InterruptedIOException
import java.io.IOException
import java.time.Duration

/**
 * gpt-relay 额度查询客户端（GET /status/upstream?schema=2，Bearer observer token）。
 *
 * 语义（对齐 ~/.dsh/scripts/list-plan.py）：
 * - 3s 超时、2 次尝试、0.3s 退避；超时含连接/读超时与 OkHttp callTimeout（见 [classify]）；
 * - 401/403 → [AuthExpiredException]（不重试）；
 * - 两次尝试均超时 → [QuotaTimeoutException]；
 * - 解析：[QuotaParser] 校验 schema 2 封套后按节点遍历发现全部读数项
 *   （`windows` 直接成员 + `pools.<pool>` 直接成员），不写死任何节点 / 池 / 窗口；
 * - 单个节点 / 窗口畸形只影响它自己（跳过或 NO_DATA），缺席的节点不产生占位行。
 */
class QuotaClient(
    private val token: String,
    baseUrl: String,
    private val http: OkHttpClient = defaultHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true },
    /** 超时重试间隔。 */
    private val backoffMillis: Long = 300,
    /**
     * 诊断日志钩子（core 无 Android 依赖，由调用方接 DebugLog）。
     * 记录请求目标、HTTP 状态码、常用响应类型、响应长度和异常类型链。
     * 自由文本（响应正文、原始响应头和异常消息）可能回显凭证，因此不进入日志。
     */
    private val log: (String) -> Unit = {},
) {
    companion object {
        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(Duration.ofSeconds(3))
            .readTimeout(Duration.ofSeconds(3))
            .writeTimeout(Duration.ofSeconds(3))
            // 单次尝试硬上限 3.5s（TODO #6）：略高于连接/读超时，兜 DNS + 全链路总时长。
            .callTimeout(Duration.ofMillis(3_500))
            .build()
    }

    private val url: String = baseUrl
    private val logSecrets = buildList {
        add(token)
        url.toHttpUrlOrNull()?.let { parsed ->
            add(parsed.username)
            add(parsed.encodedUsername)
            add(parsed.password)
            add(parsed.encodedPassword)
            for (index in 0 until parsed.querySize) {
                val value = parsed.queryParameterValue(index)
                if (value != null && !(parsed.queryParameterName(index) == "schema" && value == "2")) add(value)
            }
        }
    }.filter(String::isNotBlank).distinct().sortedByDescending(String::length)

    /**
     * 拉取并解析额度快照——同步阻塞版（旧调用者使用）：重试间隔用 `Thread.sleep`，不可取消。
     * 协程内请用 [fetchCancellable]；两条路径的请求构造、响应读取、失败分类与放弃条件共用同一套。
     */
    fun fetch(): QuotaSnapshot {
        logLine("fetch start target=${QuotaEndpoint.targetOf(url)}")
        val resp = fetchResponse()
        return parseLogged(resp)
    }

    /**
     * [fetch] 的可取消版本（P4）：HTTP 经 [executeCancellable]（协程取消 → `Call.cancel()`，Response 必关闭），
     * 重试间隔用 [delay]（退避中取消立刻返回，不发第二次）；协程取消原样抛 [CancellationException]——
     * IOException 分类之前先做取消检查，取消不会被记成超时或网络失败。
     * 其余语义（超时分类、401/403 不重试、解析）与 [fetch] 一致。
     */
    suspend fun fetchCancellable(): QuotaSnapshot {
        logLine("fetch start target=${QuotaEndpoint.targetOf(url)}")
        val resp = fetchResponseCancellable()
        return parseLogged(resp)
    }

    private fun parseLogged(resp: HttpResponse): QuotaSnapshot = try {
        parseSnapshot(resp.body)
    } catch (e: QuotaSchemaException) {
        val reason = when {
            e.invalidObject -> "object 不对"
            e.invalidUpstreams -> "upstreams 不对"
            else -> "schema_version 不对 (version=${e.version ?: "missing"})"
        }
        logLine("parse failed: $reason | HTTP ${resp.code} contentType=${resp.contentType} len=${resp.contentLength}")
        throw e
    } catch (e: QuotaParseException) {
        val reason = formatExceptionTypes(e)
        logLine("parse failed: 根本不是 JSON ($reason) | HTTP ${resp.code} contentType=${resp.contentType} len=${resp.contentLength}")
        throw e
    }

    // ---------- HTTP（3s 超时 / 2 次尝试 / 退避） ----------
    // 同步与可取消两条路径只差「怎么发、怎么等退避」；其余逻辑都在下面的共用函数里。

    private fun newRequest(): okhttp3.Request = okhttp3.Request.Builder()
        .url(url)
        .header("Authorization", "Bearer $token")
        .get()
        .build()

    /** 同步路径（[fetch]）：阻塞 execute，退避用 Thread.sleep。 */
    private fun fetchResponse(): HttpResponse = runWithRetry(
        waitBackoff = { Thread.sleep(it) },
        executeAttempt = { attempt, t0 ->
            http.newCall(newRequest()).execute().use { readResponse(it, attempt, t0) }
        },
    )

    /** 可取消路径（[fetchCancellable]）：executeCancellable，退避用 delay。 */
    private suspend fun fetchResponseCancellable(): HttpResponse = runWithRetry(
        waitBackoff = { delay(it) },
        beforeClassifyIo = { currentCoroutineContext().ensureActive() },
        executeAttempt = { attempt, t0 ->
            http.newCall(newRequest()).executeCancellable { readResponse(it, attempt, t0) }
        },
    )

    private inline fun runWithRetry(
        waitBackoff: (Long) -> Unit,
        beforeClassifyIo: () -> Unit = {},
        executeAttempt: (attempt: Int, t0: Long) -> HttpResponse,
    ): HttpResponse {
        var lastTimeout: IOException? = null
        var lastError: IOException? = null
        repeat(MAX_ATTEMPTS) { attempt ->
            if (attempt > 0) waitBackoff(backoffMillis)
            val t0 = System.nanoTime()
            try {
                return executeAttempt(attempt, t0)
            } catch (e: AuthExpiredException) {
                throw e // 401/403：不重试
            } catch (e: QuotaException) {
                throw e // 其他 HTTP 错误：不重试
            } catch (e: IOException) {
                beforeClassifyIo() // 取消检查先于分类：被取消不记成超时 / 网络失败
                val failure = classify(e, attempt, t0)
                if (failure.timeout) lastTimeout = failure.e else lastError = failure.e
            }
        }
        giveUp(lastTimeout, lastError)
    }

    /**
     * 读响应（在 `use` 内调用，不负责关闭）：2xx → 原样返回 body；401/403 → [AuthExpiredException]；
     * 其他非 2xx → [QuotaHttpException]。认证失败在读取响应体之前判定。
     */
    private fun readResponse(resp: okhttp3.Response, attempt: Int, t0: Long): HttpResponse {
        val code = resp.code
        val attemptStatus = "attempt ${attempt + 1}/$MAX_ATTEMPTS -> HTTP $code in ${elapsedMs(t0)}ms"
        if (code == 401 || code == 403) {
            logLine(attemptStatus)
            throw AuthExpiredException("auth expired (HTTP $code)")
        }
        val contentType = diagnosticContentType(resp.header("Content-Type"))
        val length = resp.header("Content-Length")?.toLongOrNull()?.takeIf { it >= 0 }
            ?: resp.body?.contentLength()?.takeIf { it >= 0 }
        val contentLength = length?.toString() ?: "unknown"
        val body = resp.body?.string().orEmpty()
        if (!resp.isSuccessful) {
            logLine("$attemptStatus contentType=$contentType len=$contentLength")
            throw QuotaHttpException(code)
        }
        logLine(attemptStatus)
        return HttpResponse(code, contentType, contentLength, body)
    }

    /**
     * 单次 IOException 分类并记日志。[InterruptedIOException] 一律视为超时：既覆盖连接 / 读超时的
     * [java.net.SocketTimeoutException]，也覆盖 OkHttp callTimeout 的 `InterruptedIOException("timeout")`
     * （可取消路径上后者已被 [executeCancellable] 转成 SocketTimeoutException，cause 保留原异常）。
     */
    private fun classify(e: IOException, attempt: Int, t0: Long): AttemptFailure {
        val timeout = e is InterruptedIOException
        val kind = if (timeout) "timeout after" else "failed in"
        logLine("attempt ${attempt + 1}/$MAX_ATTEMPTS $kind ${elapsedMs(t0)}ms: ${formatExceptionTypes(e)}")
        return AttemptFailure(timeout = timeout, e = e)
    }

    /** 只有两次尝试均为超时才算「连续超时」；混排 timeout+IOException 按 QuotaException 处理。 */
    private fun giveUp(lastTimeout: IOException?, lastError: IOException?): Nothing =
        if (lastTimeout != null && lastError == null) throw QuotaTimeoutException()
        else throw QuotaException("request failed", lastError ?: lastTimeout)

    private fun logLine(line: String) {
        log(logSecrets.fold(line) { text, secret -> text.replace(secret, "***") })
    }

    // ---------- 解析 ----------

    /**
     * 正文 → [QuotaSnapshot]：根不是 JSON 对象 / 不是 JSON → [QuotaParseException]；
     * [QuotaParser.parse] 校验封套（违例 → [QuotaSchemaException]），并逐项容错。
     */
    internal fun parseSnapshot(body: String): QuotaSnapshot {
        val root = try {
            json.parseToJsonElement(body) as? JsonObject
        } catch (e: kotlinx.serialization.SerializationException) {
            throw QuotaParseException(e)
        } catch (e: IllegalArgumentException) {
            throw QuotaParseException(e)
        } ?: throw QuotaParseException(IllegalArgumentException("root is not a JSON object"))
        return QuotaParser.parse(root) { logLine(it) }
    }
}

private const val MAX_ATTEMPTS = 2

/** 单次尝试失败：[timeout]=true 表示超时（含 callTimeout）。 */
private class AttemptFailure(val timeout: Boolean, val e: IOException)

private fun elapsedMs(t0: Long): Long = (System.nanoTime() - t0) / 1_000_000

internal data class HttpResponse(
    val code: Int,
    val contentType: String,
    val contentLength: String,
    val body: String,
)

private fun diagnosticContentType(header: String?): String {
    if (header == null) return "none"
    val mediaType = header.toMediaTypeOrNull() ?: return "other"
    return when (val type = "${mediaType.type}/${mediaType.subtype}") {
        "application/json", "text/html", "text/plain" -> type
        else -> "other"
    }
}

private fun formatExceptionTypes(t: Throwable): String =
    generateSequence(t) { it.cause }.take(5).joinToString(" -> ") { it.javaClass.simpleName }
