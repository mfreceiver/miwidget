package com.mar.miwidget.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mar.miwidget.config.ConfigFormatException
import com.mar.miwidget.retry.retryWithBackoff
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.uiStateStore by preferencesDataStore(name = "miwidget_ui_state")

val UiStateKey = stringPreferencesKey("ui_state")

object StateStore {
    suspend fun read(context: Context): UiState =
        UiStateCodec.decode(context.uiStateStore.data.first()[UiStateKey])

    fun flow(context: Context): Flow<UiState> =
        context.uiStateStore.data
            .map { UiStateCodec.decode(it[UiStateKey]) }
            .retryReads()
            .distinctUntilChanged()

    suspend fun update(context: Context, transform: (UiState) -> UiState): UiState {
        var next = UiState()
        context.uiStateStore.edit { prefs ->
            val old = UiStateCodec.decode(prefs[UiStateKey])
            next = transform(old)
            if (next != old) prefs[UiStateKey] = UiStateCodec.encode(next)
        }
        return next
    }
}

/** Keep the downstream collector and its last value through a transient read failure. */
internal fun <T> Flow<T>.retryReads(
    pause: suspend (Long) -> Unit = { delay(it) },
): Flow<T> = retryWithBackoff(pause) { error ->
    error is IOException || error is ConfigFormatException
}
