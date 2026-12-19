package com.mar.miwidget.work

import com.mar.miwidget.BuildConfig
import com.mar.miwidget.client.chelaile.ChelaileClient
import com.mar.miwidget.client.chelaile.SaltAndKey
import com.mar.miwidget.debuglog.DebugLog
import okhttp3.OkHttpClient

/**
 * 公交网络传输共享池（§3.2）：
 * 进程内单次刷新与前台关注服务共用同一个 [OkHttpClient] 连接池与调度器，
 * 而每次 `queryLine` 都在各自协程作用域内发起并取消独立的 `Call`。
 */
internal object BusHttp {
    val client: OkHttpClient by lazy { ChelaileClient.defaultHttpClient() }

    fun newChelaileClient(
        http: OkHttpClient = client,
        log: (String) -> Unit = { DebugLog.log("ChelaileClient", it) },
    ): ChelaileClient = ChelaileClient(
        saltAndKey = SaltAndKey(BuildConfig.CHELAILE_SALT, BuildConfig.CHELAILE_SALT_KEY),
        http = http,
        log = log,
    )
}
