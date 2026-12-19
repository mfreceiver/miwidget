package com.mar.miwidget.client.chelaile

import com.mar.miwidget.client.executeCancellable
import kotlinx.coroutines.CancellationException
import java.net.SocketTimeoutException

/**
 * 查询一条线路在指定站的实时到站——可取消的挂起版（P4）。
 *
 * 一次调用 = 一个 HTTP 响应 = 一次完成：**不等待整批**，返回即表示该线已有结果；
 * 扇出、持久化、进度与按键取消的协调归 app 的 work 层（P1）。
 * HTTP 经 [executeCancellable]（协程取消 → `Call.cancel()`，Response 必关闭），
 * 参数、签名与解析和同步版 [ChelaileClient.fetchRealtime] 完全一致。
 *
 * 异常约定（上层做 ErrorKind 映射时只需区分这几种，取消必须原样传递、不得计为网络失败）：
 * - [CancellationException]：协程 / 所属 Job 被取消（正常替换、删行程、清凭证）；
 * - [SocketTimeoutException]：超时——连接 / 读超时，**以及** OkHttp callTimeout（后者原始类型是
 *   `InterruptedIOException("timeout")`，[executeCancellable] 已转成 SocketTimeoutException，`cause` 保留原异常）；
 * - [ChelaileException]：HTTP 非 2xx（`"HTTP <code>"`）、空 body、上游 code 非 0、响应不是 JSON；
 * - 其他 `java.io.IOException`：DNS / 连接 / TLS 等网络失败（取消导致的 IOException 不会出现在这里）。
 */
suspend fun ChelaileClient.queryLine(request: LineRealtimeRequest): LineRealtime =
    callFor(request).executeCancellable(::readResponse)
