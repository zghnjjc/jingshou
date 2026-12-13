package com.jingshu.adguard.data.prefs

import java.io.IOException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreferenceReadRecoveryTest {
    @Test fun `read failure preserves disabled snapshot and retries`() = runBlocking {
        var subscriptions = 0
        val source = flow {
            if (subscriptions++ == 0) {
                emit(ProtectionSettings(splashSkip = false))
                throw IOException("read failed")
            }
            emit(ProtectionSettings(splashSkip = false))
        }
        val states = recoverPreferenceReads(source, wait = {}).take(3).toList()
        assertEquals(listOf(false, true, false), states.map { it.failed })
        assertEquals(false, states[1].value?.splashSkip)
    }

    @Test fun `failure before first snapshot has no trusted settings`() = runBlocking {
        var subscriptions = 0
        val source = flow {
            if (subscriptions++ == 0) throw IOException("read failed")
            emit(ProtectionSettings(splashSkip = false))
        }
        val states = recoverPreferenceReads(source, wait = {}).take(2).toList()
        assertEquals(null, states[0].value)
        assertEquals(true, states[0].failed)
        assertEquals(false, states[1].value?.splashSkip)
    }

    @Test fun `persistent read failure stops after five retries without crashing`() = runBlocking {
        var subscriptions = 0
        val waits = mutableListOf<Long>()
        val source = flow<Int> { subscriptions++; throw IOException("persistent") }
        val states = recoverPreferenceReads(source, wait = { waits.add(it) }).toList()
        assertEquals(6, subscriptions)
        assertEquals(listOf(500L, 1_000L, 2_000L, 4_000L, 8_000L), waits)
        assertTrue(states.all { it.failed && it.value == null })
        assertTrue(states.last().exhausted)
    }

    @Test fun `successful snapshots cannot replenish retry budget for flapping storage`() = runBlocking {
        var subscriptions = 0
        val lastGood = ProtectionSettings(splashSkip = false, popupClose = false)
        val source = flow { subscriptions++; emit(lastGood); throw IOException("flapping") }
        val states = recoverPreferenceReads(source, wait = {}).toList()
        assertEquals(6, subscriptions)
        assertEquals(lastGood, states.last().value)
        assertTrue(states.last().exhausted)
        assertEquals(false, states.last().value!!.enabled)
    }

    @Test fun `independent collectors each get their own bounded recovery`() = runBlocking {
        var subscriptions = 0
        val recovery = recoverPreferenceReads(flow<Int> { subscriptions++; throw IOException() }, wait = {})
        recovery.toList()
        recovery.toList()
        assertEquals(12, subscriptions)
    }
}
