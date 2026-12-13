package com.jingshu.adguard.data.prefs

import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*

internal data class PreferenceRead<T>(val value: T?, val failed: Boolean, val exhausted: Boolean = false)

/** Preserve the last trusted snapshot while marking failed reads so actions can pause. */
internal fun <T> recoverPreferenceReads(
    source: Flow<T>,
    wait: suspend (Long) -> Unit = { delay(it) }
): Flow<PreferenceRead<T>> = flow {
    var lastGood: T? = null
    var retries = 0
    var delayMs = 500L
    emitAll(
        source.map { value -> PreferenceRead(value, false).also { lastGood = value } }
            .retryWhen { error, _ ->
                if (error !is IOException || retries >= MAX_PREFERENCE_READ_RETRIES) return@retryWhen false
                emit(PreferenceRead(lastGood, true))
                retries++
                wait(delayMs)
                delayMs = (delayMs * 2).coerceAtMost(8_000L)
                true
            }.catch { error ->
                if (error !is IOException) throw error
                emit(PreferenceRead(lastGood, true, exhausted = true))
            }
    )
}

internal const val MAX_PREFERENCE_READ_RETRIES = 5
