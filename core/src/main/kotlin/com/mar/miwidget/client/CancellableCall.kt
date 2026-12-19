package com.mar.miwidget.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Response
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 可取消的同步调用包装：在 IO 线程 [Call.execute]，协程取消时调用 [Call.cancel]
 * （阻塞中的 execute、或正在读取的响应体会立刻以 IOException 失败返回）。
 * [use] 在 [Response.use] 内执行：成功、失败、读取中被取消三种情况 Response 都会被关闭。
 *
 * 不改用 OkHttp `enqueue`：共享 Dispatcher 对同一主机最多 5 个并发请求，公交多线扇出会排队；
 * 阻塞 execute + 协程取消时 Call.cancel 不受此限制。
 *
 * 异常约定（上层据此区分超时与取消；app 的 work 层把 [SocketTimeoutException] 映射为超时）：
 * - 协程被取消 → 原样抛 [CancellationException]；OkHttp 因 cancel 抛出的 `IOException("Canceled")`
 *   不会外泄，也不会被误分类为超时或网络失败；
 * - OkHttp callTimeout 到期抛的是 `InterruptedIOException("timeout")`，这里转成 [SocketTimeoutException]
 *   （`cause` 保留原异常），与连接 / 读超时同型，上层只需识别一种类型；
 * - 其他 IOException 与 [use] 内抛出的任何异常原样抛出。
 *
 * 使用：`client.newCall(req).executeCancellable { resp -> ... }`，不要裸同步调用。
 */
suspend fun <T> Call.executeCancellable(use: (Response) -> T): T =
    withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { cancel() }
            try {
                val result = execute().use(use)
                cont.resume(result)
            } catch (t: Throwable) {
                // 协程已取消时 resume 被忽略（上面的 Call.cancel 导致的 IOException 就此止步），
                // 调用方只会看到 CancellationException。
                cont.resumeWithException(t.asSocketTimeout())
            }
        }
    }

/** callTimeout 的 InterruptedIOException 统一成 SocketTimeoutException（后者本是前者的子类）。 */
private fun Throwable.asSocketTimeout(): Throwable {
    if (this !is InterruptedIOException || this is SocketTimeoutException) return this
    return SocketTimeoutException(message ?: "timeout").apply { initCause(this@asSocketTimeout) }
}
