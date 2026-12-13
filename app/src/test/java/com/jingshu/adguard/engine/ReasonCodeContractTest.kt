package com.jingshu.adguard.engine

import com.jingshu.adguard.data.DiagnosticReasons
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 枚举里的原因码必须落在 [DiagnosticReasons] 契约内。
 * 这类一致性以前靠文档说明维持，现在由测试在 CI 中断言。
 */
class ReasonCodeContractTest {

    @Test fun `popup rejections only expose contract codes`() {
        for (rejection in PopupCloseRejection.values()) {
            val code = rejection.reasonCode ?: continue
            assertTrue("$rejection -> $code", DiagnosticReasons.isAllowed(code))
        }
    }

    @Test fun `tree failures only expose contract codes`() {
        for (failure in NodeTraversalFailure.values()) {
            assertTrue("$failure", DiagnosticReasons.isAllowed(failure.reasonCode))
        }
    }
}