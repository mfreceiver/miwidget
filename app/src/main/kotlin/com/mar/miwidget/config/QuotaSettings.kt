package com.mar.miwidget.config

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mar.miwidget.client.quota.QuotaEndpoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

object QuotaSettings {
    data class Endpoint(val url: String, val token: String) {
        override fun toString(): String = "Endpoint"
    }

    sealed interface EndpointRead {
        data class Valid(val endpoint: Endpoint, val revision: Long = 0) : EndpointRead
        data class Missing(val revision: Long = 0) : EndpointRead
        data object ReadFailed : EndpointRead
    }

    internal enum class WriteStatus { Applied, NotWritten, ReconcilePending }

    internal data class WriteResult(val actual: EndpointRead, val status: WriteStatus)

    private val Context.store by preferencesDataStore(name = "miwidget_quota_settings")
    private val RevisionKey = longPreferencesKey("endpoint_revision")
    private val UrlKey = stringPreferencesKey("quota_url")
    private val TokenKey = stringPreferencesKey("quota_token")

    internal suspend fun readVersioned(read: suspend () -> EndpointRead): EndpointRead =
        try { read() } catch (_: IOException) { EndpointRead.ReadFailed }

    suspend fun readVersioned(context: Context): EndpointRead =
        readVersioned { decode(context.store.data.first()) }

    internal fun changes(context: Context) = context.store.data.map(::decode)

    private fun decode(prefs: Preferences): EndpointRead {
        val url = prefs[UrlKey]
        val token = prefs[TokenKey]
        val revision = prefs[RevisionKey] ?: 0
        return if (url.isNullOrBlank() || token.isNullOrBlank()) EndpointRead.Missing(revision)
        else EndpointRead.Valid(Endpoint(url, token), revision)
    }

    suspend fun readRaw(context: Context): Pair<String?, String?> = try {
        val prefs = context.store.data.first()
        prefs[UrlKey]?.takeIf { it.isNotBlank() } to prefs[TokenKey]?.takeIf { it.isNotBlank() }
    } catch (_: IOException) { null to null }

    internal suspend fun write(
        endpoint: Endpoint?,
        change: suspend (suspend () -> EndpointRead) -> Unit,
        persist: suspend (Endpoint?) -> EndpointRead,
        read: suspend () -> EndpointRead,
    ): WriteResult {
        endpoint?.let {
            QuotaEndpoint.normalizeUrl(it.url)
            QuotaEndpoint.normalizeToken(it.token)
        }
        var persisted: EndpointRead? = null
        return try {
            change { persist(endpoint).also { persisted = it } }
            WriteResult(checkNotNull(persisted), WriteStatus.Applied)
        } catch (_: IOException) {
            val status = if (persisted == null) WriteStatus.NotWritten else WriteStatus.ReconcilePending
            WriteResult(readVersioned(read), status)
        }
    }

    private suspend fun write(
        context: Context,
        endpoint: Endpoint?,
        change: suspend (suspend () -> EndpointRead) -> Unit,
    ): WriteResult = write(
        endpoint = endpoint,
        change = change,
        persist = { input ->
            val prefs = context.store.edit {
                if (input == null) {
                    it.remove(UrlKey)
                    it.remove(TokenKey)
                } else {
                    it[UrlKey] = input.url.trim()
                    it[TokenKey] = input.token.trim()
                }
                it[RevisionKey] = (it[RevisionKey] ?: 0) + 1
            }
            decode(prefs)
        },
        read = { readVersioned(context) },
    )

    internal suspend fun saveBoth(
        context: Context,
        url: String,
        token: String,
        change: suspend (suspend () -> EndpointRead) -> Unit,
    ): WriteResult = write(context, Endpoint(url, token), change)

    internal suspend fun clear(
        context: Context,
        change: suspend (suspend () -> EndpointRead) -> Unit,
    ): WriteResult = write(context, null, change)

    suspend fun endpoint(context: Context): Endpoint? =
        (readVersioned(context) as? EndpointRead.Valid)?.endpoint
}
