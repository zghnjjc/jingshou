package com.jingshu.adguard.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Guards the contract of the configurable dispatch limits themselves.
 *
 * Two failure modes showed up repeatedly in review of ad-hoc tests for this change, so they are
 * asserted here once instead of being described in prose:
 *  - a "default unchanged" test that loops with the constant it is trying to pin cannot detect the
 *    constant changing, so the published numbers are asserted as literals;
 *  - tests that only tighten a limit cannot detect an implementation that silently clamps the
 *    parameter back to the compile-time constant, so limits are exercised above the default too.
 */
class ConfigurableLimitContractTest {

    @Test fun `published default limits are literal values, not self referencing`() {
        // These numbers are observable behaviour (log lines, retry counts). Pinning them as literals
        // is the point: changing them must be a deliberate edit to this test as well.
        assertEquals(3, SkipSessionState.MAX_DISPATCHES)
        assertEquals(4, SkipSessionState.MAX_UNAVAILABLE_RECHECKS)
        assertEquals(3, PopupSessionState.MAX_ATTEMPTS)
        assertEquals(4, PopupSessionState.MAX_UNAVAILABLE_CHECKS)
    }

    @Test fun `a limit above the default is honoured, so the parameter is not clamped`() {
        val skip = SkipSessionState(maxDispatches = 7, maxUnavailableRechecks = 9)
        var skipCount = 0
        while (true) {
            val id = skip.markDispatched("com.example.app") ?: break
            skipCount++
            if (!skip.onTargetStillVisible("com.example.app", id)) break
        }
        assertEquals(7, skipCount)

        val key = PopupSessionState.Key("com.example.app", 1)
        val popup = PopupSessionState(maxAttempts = 7, maxUnavailableChecks = 9)
        var popupCount = 0
        while (true) {
            val id = popup.markDispatched(key) ?: break
            popupCount++
            if (!popup.onStillVisible(key, id)) break
        }
        assertEquals(7, popupCount)
    }

    @Test fun `unavailable recheck limits above the default are honoured`() {
        val skip = SkipSessionState(maxDispatches = 3, maxUnavailableRechecks = 6)
        val skipId = skip.markDispatched("com.example.app")!!
        repeat(6) {
            assertEquals(
                SkipSessionState.ObservationRecovery.RECHECK,
                skip.onObservationUnavailable("com.example.app", skipId)
            )
        }
        assertEquals(
            SkipSessionState.ObservationRecovery.RELEASED,
            skip.onObservationUnavailable("com.example.app", skipId)
        )

        val key = PopupSessionState.Key("com.example.app", 1)
        val popup = PopupSessionState(maxAttempts = 3, maxUnavailableChecks = 6)
        val popupId = popup.markDispatched(key)!!
        repeat(6) { assertEquals(PopupSessionState.Recovery.RECHECK, popup.onUnavailable(key, popupId)) }
        assertEquals(PopupSessionState.Recovery.RELEASED, popup.onUnavailable(key, popupId))
    }

    @Test fun `unavailable rechecks exhaust against the configured dispatch budget`() {
        // Cross-path: the recheck branch must also read the configurable dispatch limit.
        // With a budget of two dispatches, exhausting the second one leaves nothing to seek.
        val skip = SkipSessionState(maxDispatches = 2, maxUnavailableRechecks = 2)
        val first = skip.markDispatched("com.example.app")!!
        skip.onTargetStillVisible("com.example.app", first)
        val second = skip.markDispatched("com.example.app")!!
        repeat(2) { skip.onObservationUnavailable("com.example.app", second) }
        assertEquals(
            SkipSessionState.ObservationRecovery.EXHAUSTED,
            skip.onObservationUnavailable("com.example.app", second)
        )
    }

    @Test fun `every limit rejects non positive values`() {
        assertThrows(IllegalArgumentException::class.java) { SkipSessionState(maxDispatches = 0) }
        assertThrows(IllegalArgumentException::class.java) { SkipSessionState(maxDispatches = -3) }
        assertThrows(IllegalArgumentException::class.java) { SkipSessionState(maxUnavailableRechecks = 0) }
        assertThrows(IllegalArgumentException::class.java) { SkipSessionState(maxUnavailableRechecks = -3) }
        assertThrows(IllegalArgumentException::class.java) { PopupSessionState(maxAttempts = 0) }
        assertThrows(IllegalArgumentException::class.java) { PopupSessionState(maxAttempts = -3) }
        assertThrows(IllegalArgumentException::class.java) { PopupSessionState(maxUnavailableChecks = 0) }
        assertThrows(IllegalArgumentException::class.java) { PopupSessionState(maxUnavailableChecks = -3) }
    }
}