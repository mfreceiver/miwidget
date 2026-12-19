package com.mar.miwidget.client.quota

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * 额度传输共享层（P4）：试连（设置页）与保存端点的正式查询走同一个入口，相同键的在途请求只发一次 HTTP。
 *
 * 键 = 规整后的地址（[QuotaEndpoint.normalizeUrl]）+ 规整后的 token（[QuotaEndpoint.normalizeToken]）+ 本地版本号 revision：
 * - 地址 / 凭证不合法 → 发请求之前就抛 [QuotaConfigException]；
 * - 不同 token 或不同 revision 不合并（保存后 revision 变化 → 新请求，不复用旧端点的在途结果）；
 * - 键只在内存里比较：不出现在日志、异常信息或 `toString` 里。
 *
 * 等待者语义：每个调用方各自可取消——取消一个等待者不影响其他等待者收结果；最后一个等待者离开
 * （正常拿到结果或被取消）时才取消底层 Call 并移除条目，移除按 Deferred 身份匹配，不会误删后来者。
 *
 * 结果语义：成功返回 [QuotaSnapshot]；失败（[AuthExpiredException] / [QuotaTimeoutException] / [QuotaException]）
 * 由所有等待者各自收到同一次异常；协程被取消原样抛 [CancellationException]。传输层不用缓存补值：
 * 缺窗口的快照照实返回 NO_DATA 行，是否拿缓存顶替由 app 层决定。缓存提交完全由 app 层负责，这里不写任何状态。
 *
 * 同一次 HTTP 生成一份已脱敏的诊断，结束后交给每个仍在等待的调用方。
 */
object QuotaQueries {

    /** 底层 HTTP 客户端；测试可替换（生产环境用 [QuotaClient.defaultHttpClient]）。 */
    internal var httpClient: OkHttpClient = QuotaClient.defaultHttpClient()

    private class Key(val url: String, val token: String, val revision: Long?) {
        override fun equals(other: Any?): Boolean =
            other is Key && other.url == url && other.token == token && other.revision == revision
        override fun hashCode(): Int = 31 * (31 * url.hashCode() + token.hashCode()) + (revision?.hashCode() ?: 0)
        // 不输出 token：Key 可能出现在调试输出里
        override fun toString(): String = "QuotaQueries.Key(revision=$revision)"
    }

    /** 在途请求的结果包装：Deferred 永远「正常」完成，异常由等待者各自重新抛出。 */
    private sealed interface Outcome {
        class Ok(val snapshot: QuotaSnapshot) : Outcome
        class Err(val error: Exception) : Outcome
    }

    private class Trace(val outcome: Outcome, val lines: List<String>)

    private class Flight(val result: Deferred<Trace>) {
        /** 当前挂在 result 上的等待者数（受 [mutex] 保护）。 */
        var waiters = 0
    }

    private val mutex = Mutex()
    private val flights = HashMap<Key, Flight>()

    /** 在途请求跑在自己的 Supervisor 作用域里，不随任何一个等待者的作用域取消。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val noLog: (String) -> Unit = {}

    suspend fun query(
        url: String,
        token: String,
        revision: Long? = null,
        log: (String) -> Unit = noLog,
    ): QuotaSnapshot {
        val key = Key(QuotaEndpoint.normalizeUrl(url), QuotaEndpoint.normalizeToken(token), revision)
        val flight = mutex.withLock {
            val existing = flights[key]
            val f = if (existing != null && !existing.result.isCompleted) {
                existing
            } else {
                Flight(scope.async {
                    val lineLock = Any()
                    val lines = mutableListOf<String>()
                    val outcome = run(key) { line -> synchronized(lineLock) { lines += line } }
                    Trace(outcome, synchronized(lineLock) { lines.toList() })
                }).also { flights[key] = it }
            }
            f.waiters++
            f
        }
        try {
            val trace = flight.result.await()
            if (log !== noLog) {
                withContext(Dispatchers.IO) {
                    for (line in trace.lines) {
                        currentCoroutineContext().ensureActive()
                        try {
                            log(line)
                        } catch (_: Throwable) {
                            // 若协程本身被外部取消，ensureActive 会在下方立即传播取消；否则日志异常（含回调自抛 CancellationException）均隔离
                        }
                        currentCoroutineContext().ensureActive()
                    }
                }
            }
            return when (val outcome = trace.outcome) {
                is Outcome.Ok -> outcome.snapshot
                is Outcome.Err -> throw outcome.error
            }
        } finally {
            // 正常返回、异常、取消三条路都要退等待者计数；NonCancellable 保证被取消时也能完成清理。
            withContext(NonCancellable) {
                mutex.withLock {
                    flight.waiters--
                    if (flight.waiters == 0) {
                        if (flights[key] === flight) flights.remove(key) // 身份匹配：不误删后来者
                        if (!flight.result.isCompleted) flight.result.cancel() // 最后一个离开才取消底层 Call
                    }
                }
            }
        }
    }

    /** 测试探针：当前挂在（url, token, revision）在途请求上的等待者数；无在途请求时为 0。键只在内存比较，不输出。 */
    internal suspend fun waitersFor(url: String, token: String, revision: Long? = null): Int = mutex.withLock {
        flights[Key(QuotaEndpoint.normalizeUrl(url), QuotaEndpoint.normalizeToken(token), revision)]?.waiters ?: 0
    }

    /** 主体：异常包成 [Outcome]（Deferred 不会异常完成，未被等待的失败也不会变成未捕获异常）；取消原样传递。 */
    private suspend fun run(key: Key, log: (String) -> Unit): Outcome = try {
        Outcome.Ok(QuotaClient(token = key.token, baseUrl = key.url, http = httpClient, log = log).fetchCancellable())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Outcome.Err(e)
    }
}
