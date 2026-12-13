package com.jingshu.adguard.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PopupSessionStateTest {
    private val key = PopupSessionState.Key("com.example.app", 7)

    @Test fun `waiting reason survives replacement in the same window without consuming attempts`() {
        val state = PopupSessionState()
        val old = key.copy(target = "old")
        val replacement = key.copy(target = "replacement")
        val id = state.markDispatched(old)!!
        repeat(20) {
            assertEquals("popup_waiting", state.dispatchStatus(replacement).reasonCode)
            assertFalse(state.canDispatch(replacement))
        }
        assertTrue(state.isAwaiting(old, id))
        assertTrue(state.onStillVisible(old, id))
        assertEquals(PopupSessionState.DispatchStatus.READY, state.dispatchStatus(old))
    }

    @Test fun `exhausted reason is distinct and a new window gets a fresh budget`() {
        val state = PopupSessionState()
        repeat(PopupSessionState.MAX_ATTEMPTS) {
            state.onStillVisible(key, state.markDispatched(key)!!)
        }
        repeat(20) { assertEquals("popup_exhausted", state.dispatchStatus(key).reasonCode) }
        assertFalse(state.canDispatch(key))
        assertEquals(PopupSessionState.DispatchStatus.READY, state.dispatchStatus(key.copy(windowId = 8)))
    }

    @Test fun `animation events cannot dispatch another click until observation`() {
        val state = PopupSessionState()
        val id = state.markDispatched(key)!!
        repeat(20) { assertFalse(state.canDispatch(key)) }
        assertTrue(state.onStillVisible(key, id))
        assertTrue(state.canDispatch(key))
    }

    @Test fun `ineffective close stops after three attempts`() {
        val state = PopupSessionState()
        repeat(2) {
            assertTrue(state.onStillVisible(key, state.markDispatched(key)!!))
        }
        assertFalse(state.onStillVisible(key, state.markDispatched(key)!!))
        assertFalse(state.canDispatch(key))
        state.reset()
        assertTrue(state.canDispatch(key))
    }

    @Test fun `overlay releases wait without treating popup as gone`() {
        val state = PopupSessionState()
        val id = state.markDispatched(key)!!
        repeat(PopupSessionState.MAX_UNAVAILABLE_CHECKS) {
            assertEquals(PopupSessionState.Recovery.RECHECK, state.onUnavailable(key, id))
        }
        assertEquals(PopupSessionState.Recovery.RELEASED, state.onUnavailable(key, id))
        assertEquals(PopupSessionState.Recovery.STALE, state.onUnavailable(key, id))
        assertTrue(state.canDispatch(key))
    }

    @Test fun `old popup disappearing releases exhausted budget for same window`() {
        val state = PopupSessionState()
        repeat(3) { state.onStillVisible(key, state.markDispatched(key)!!) }
        repeat(20) { state.onWindowObserved(key, targetPresent = true) }
        assertFalse(state.canDispatch(key))
        state.onWindowObserved(key, targetPresent = false)
        assertTrue(state.canDispatch(key))
    }

    @Test fun `different window observation cannot reset exhausted target`() {
        val state = PopupSessionState()
        repeat(3) { state.onStillVisible(key, state.markDispatched(key)!!) }
        state.onWindowObserved(PopupSessionState.Key("com.example.app", 8), targetPresent = false)
        assertFalse(state.canDispatch(key))
    }

    @Test fun `presence events cannot release a click awaiting animation observation`() {
        val state = PopupSessionState()
        val id = state.markDispatched(key)!!
        state.onWindowObserved(key, targetPresent = false)
        assertFalse(state.canDispatch(key))
        assertTrue(state.onGone(key, id))
        assertTrue(state.canDispatch(key))
        assertFalse(state.onGone(key, id))
    }

    @Test fun `a rebuilt close button in the same window cannot refill the attempt budget`() {
        val old = key.copy(target = "old-node")
        val fresh = key.copy(target = "new-node")
        val state = PopupSessionState()
        repeat(PopupSessionState.MAX_ATTEMPTS) { state.onStillVisible(old, state.markDispatched(old)!!) }
        assertFalse(state.canDispatch(old))
        assertFalse(state.canDispatch(fresh))
        // 只有"完整观察到目标不在"才释放预算，节点身份变化不算。
        state.onWindowObserved(fresh, targetPresent = false)
        assertTrue(state.canDispatch(fresh))
    }

    @Test fun `rebuilt nodes cannot exceed the attempt limit inside one window`() {
        val state = PopupSessionState()
        var dispatches = 0
        repeat(PopupSessionState.MAX_ATTEMPTS + 5) { index ->
            val candidate = key.copy(target = "node-$index")
            val id = state.markDispatched(candidate) ?: return@repeat
            dispatches++
            state.onStillVisible(candidate, id)
        }
        assertEquals(PopupSessionState.MAX_ATTEMPTS, dispatches)
    }

    @Test fun `replacement node and stale callback cannot bypass observation gate`() {
        val old = key.copy(target = "old-node")
        val fresh = key.copy(target = "new-node")
        val state = PopupSessionState()
        val id = state.markDispatched(old)!!
        assertFalse(state.canDispatch(fresh))
        assertTrue(state.onGone(old, id))
        val newId = state.markDispatched(fresh)!!
        assertFalse(state.onGone(old, id))
        assertTrue(state.isAwaiting(fresh, newId))
    }

    @Test fun `popup_replaced keeps window exhaustion while popup_recovery clears it when target disappears`() {
        val state = PopupSessionState()
        val initial = key.copy(target = "initial-node")
        repeat(PopupSessionState.MAX_ATTEMPTS) {
            val id = state.markDispatched(initial)!!
            state.onStillVisible(initial, id)
        }
        assertTrue(state.isExhaustedForWindow("com.example.app", 7))

        // popup_replaced: target remains present in window 7, so exhaustion stays and rebuilt node is blocked.
        assertTrue(state.needsPresenceObservation("com.example.app", 7))
        state.onWindowObserved("com.example.app", 7, targetPresent = true)
        assertTrue(state.isExhaustedForWindow("com.example.app", 7))
        val replaced = key.copy(target = "replaced-node")
        assertEquals(PopupSessionState.DispatchStatus.EXHAUSTED, state.dispatchStatus(replaced))
        assertFalse(state.canDispatch(replaced))
        assertNull(state.markDispatched(replaced))

        // popup_recovery: target disappears in window 7, clearing exhaustion so a subsequent node can dispatch.
        assertTrue(state.needsPresenceObservation("com.example.app", 7))
        state.onWindowObserved("com.example.app", 7, targetPresent = false)
        assertFalse(state.isExhaustedForWindow("com.example.app", 7))
        val recovered = key.copy(target = "recovery-node")
        assertEquals(PopupSessionState.DispatchStatus.READY, state.dispatchStatus(recovered))
        assertTrue(state.canDispatch(recovered))
        assertNotNull(state.markDispatched(recovered))
    }
}
