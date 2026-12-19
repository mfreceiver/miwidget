package com.mar.miwidget.client.quota

import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * 额度接口地址 / 凭证的容错规整（用户手填，常见疏漏一次兜住，保存与请求用同一套）：
 * - 去首尾空白；token 去掉误带的 `Bearer ` 前缀；
 * - 无 scheme → 补 `https://`；
 * - 路径为空 → 补 `/status/upstream`；
 * - 缺 `schema` 参数 → 补 `schema=2`（缺它服务端按旧契约返回，表现为「接口异常」）。
 * 不合法 → [QuotaConfigException]（文案可直接给用户看）。
 */
object QuotaEndpoint {

    fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) throw QuotaConfigException("查询地址为空")
        val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
        val url = withScheme.toHttpUrlOrNull()
            ?: throw QuotaConfigException("查询地址格式不正确：应形如 https://主机名/status/upstream?schema=2")
        val b = url.newBuilder()
        if (url.encodedPath == "/") b.encodedPath("/status/upstream")
        if (url.queryParameter("schema") == null) b.addQueryParameter("schema", "2")
        return b.build().toString()
    }

    fun normalizeToken(raw: String): String {
        val t = raw.trim().replace(Regex("^(?i)bearer +"), "")
        if (t.isEmpty()) throw QuotaConfigException("Token 为空")
        if (t.any { it !in ' '..'~' }) {
            throw QuotaConfigException("Token 含有认证头不允许的字符，请检查换行、制表符或非 ASCII 字符")
        }
        return t
    }

    /** 规整后构造客户端；地址/凭证不合法抛 [QuotaConfigException]。[log] 见 [QuotaClient]。 */
    fun client(rawUrl: String, rawToken: String, log: (String) -> Unit = {}): QuotaClient =
        QuotaClient(token = normalizeToken(rawToken), baseUrl = normalizeUrl(rawUrl), log = log)

    /** 日志用：只取 host（不含路径/query/凭证）；无法解析 → `?`。 */
    fun hostOf(rawUrl: String): String =
        runCatching { normalizeUrl(rawUrl).toHttpUrlOrNull()?.host }.getOrNull() ?: "?"

    /** 日志用：只从原地址提取 scheme、host、port 和 path。无法解析时返回 `?`。 */
    fun targetOf(rawUrl: String): String = runCatching {
        val httpUrl = normalizeUrl(rawUrl).toHttpUrlOrNull() ?: return@runCatching "?"
        HttpUrl.Builder()
            .scheme(httpUrl.scheme)
            .host(httpUrl.host)
            .port(httpUrl.port)
            .encodedPath(httpUrl.encodedPath)
            .build().toString()
    }.getOrNull() ?: "?"

    /** 「测试连接」结果：成功带快照（含上游数据时间），失败带可直接展示的指导文案。 */
    sealed interface Probe {
        data class Success(val snapshot: QuotaSnapshot) : Probe
        data class Failure(val message: String) : Probe
    }

    /**
     * 用给定（未必已保存）的 URL+token 发一次真实请求（阻塞，调用方放 IO 线程）。
     * 纯函数式：不读写任何持久化。协程内请用 [probeCancellable]。
     */
    fun probe(rawUrl: String, rawToken: String, log: (String) -> Unit = {}): Probe =
        runProbe { client(rawUrl, rawToken, log).fetch() }

    /**
     * 可取消的「测试连接」（P4）：走 [QuotaQueries.query]，与同一（规整后）地址 + 凭证 + [revision] 的
     * 在途查询共享同一次 HTTP，不多打一次；只回显结果，**从不提交快照**。
     * - 已保存设置：传该端点已落盘的本地版本号 `revision`（app 层 readVersioned 给出的那个），与保存后的首次请求共享同一次 HTTP；
     * - 未保存草稿：`revision = null`，不与任何已保存端点的在途请求合并。
     * 协程被取消 → 原样抛 [CancellationException]（不当成失败回显）；其他失败翻成 [describe] 文案，
     * 文案与日志都不含凭证。
     */
    suspend fun probeCancellable(
        rawUrl: String,
        rawToken: String,
        revision: Long? = null,
        log: (String) -> Unit = {},
    ): Probe = runProbe { QuotaQueries.query(rawUrl, rawToken, revision, log) }

    private inline fun runProbe(block: () -> QuotaSnapshot): Probe = try {
        Probe.Success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Probe.Failure(describe(e))
    }

    /**
     * 把拉取异常翻成能指导用户的一句话（「试连」与诊断用；不含 token/地址内容）。
     * 沿 cause 链判定底层网络错误。
     */
    fun describe(e: Throwable): String = when (e) {
        is QuotaConfigException -> e.message ?: "配置不合法"
        is AuthExpiredException -> "凭证无效（HTTP 401/403）：请检查 Token 是否填对、是否已过期"
        is QuotaTimeoutException -> "请求超时：服务器 3 秒内没有响应，请检查网络，或地址/端口是否可达"
        is QuotaSchemaException -> when {
            e.invalidObject ->
                "接口未返回额度状态（object 应为 relay_upstream_status）：请检查路径和 ?schema=2"
            e.invalidUpstreams ->
                "接口未返回有效的 upstreams 对象：请检查服务状态或 ?schema=2"
            else ->
                "接口返回的数据版本不是 2（当前 ${e.version ?: "缺失或无效"}）：请确认地址末尾带 ?schema=2"
        }
        is QuotaParseException -> "返回内容不是预期的 JSON：地址可能指向了网页而不是额度接口，请检查路径"
        is QuotaHttpException -> when {
            e.code == 404 -> "地址路径不对（HTTP 404）：请检查主机名与路径"
            e.code == 410 -> "旧接口已退役（HTTP 410）：请确认地址末尾带 ?schema=2"
            e.code in 500..599 -> "服务端错误（HTTP ${e.code}）：请稍后再试"
            else -> "接口返回 HTTP ${e.code}：请检查地址是否正确"
        }
        else -> describeIo(e)
    }

    private fun describeIo(e: Throwable): String {
        generateSequence(e) { it.cause }.take(6).forEach { t ->
            when (t) {
                is UnknownHostException -> return "域名无法解析：请检查地址拼写，以及手机网络/DNS"
                is SSLException -> return "TLS 握手失败：请检查地址应为 https 还是 http，或服务器证书是否可信"
                is ConnectException -> return "无法连接服务器：请检查主机名、端口，以及手机网络"
                is SocketTimeoutException -> return "请求超时：请检查网络，或地址/端口是否可达"
                else -> Unit
            }
        }
        return if (generateSequence(e) { it.cause }.take(6).any { it is IOException }) {
            "网络请求失败：请检查网络连接与地址"
        } else {
            "未知错误（${e.javaClass.simpleName}）"
        }
    }
}
