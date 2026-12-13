package com.jingshu.adguard.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 诊断原因码与场景码词汇表契约测试。 */
class DiagnosticReasonsContractTest {

    @Test fun `store accepts exactly the contract vocabulary`() {
        for (code in DiagnosticReasons.ALL) {
            assertTrue("accepted: $code", DiagnosticReasons.isAllowed(code))
        }
        assertFalse(DiagnosticReasons.isAllowed("not_a_reason"))
        assertFalse(DiagnosticReasons.isAllowed(""))
    }

    @Test fun `legacy codes stay accepted but are never produced`() {
        for (code in DiagnosticReasons.LEGACY) {
            assertTrue(DiagnosticReasons.isAllowed(code))
            assertFalse("legacy code must not be produced: $code", code in DiagnosticReasons.PRODUCED)
        }
        assertTrue(DiagnosticReasons.PRODUCED.isNotEmpty())
    }

    @Test fun `scene vocabulary stays closed`() {
        for (scene in DiagnosticReasons.SCENES) {
            assertTrue(scene.isNotBlank())
        }
        assertFalse("splash " in DiagnosticReasons.SCENES)
    }
}