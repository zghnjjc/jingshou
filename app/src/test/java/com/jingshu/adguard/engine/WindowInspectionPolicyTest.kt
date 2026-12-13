package com.jingshu.adguard.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowInspectionPolicyTest {
    private fun allows(pkg: String, ready: Boolean = true, ads: Boolean = true) =
        WindowInspectionPolicy.allowsInspection(pkg, ready, ads)

    @Test fun `desktop settings and input methods never start a window scan`() {
        for (pkg in listOf("com.bbk.launcher2", "com.android.settings", "com.vivo.ai.ime.nex",
            "com.miui.home", "com.vivo.globalsearch")) assertFalse(allows(pkg))
    }

    @Test fun `system and vendor installers never enter advertising inspection`() {
        for (pkg in listOf("com.android.packageinstaller", "com.google.android.packageinstaller",
            "com.vivo.packageinstaller", "com.miui.packageinstaller", "com.oplus.packageinstaller",
            "com.huawei.android.packageinstaller2", "com.android.permissioncontroller")) {
            assertFalse(allows(pkg))
            assertFalse(allows(pkg, ready = false))
        }
    }

    @Test fun `application windows need loaded settings and an enabled core switch`() {
        assertTrue(allows("com.example.app"))
        assertFalse(allows("com.example.app", ready = false))
        assertFalse(allows("com.example.app", ads = false))
    }

    @Test fun `dynamically resolved system packages are excluded from window inspection`() {
        val extra = setOf("com.thirdparty.home", "com.thirdparty.ime")
        assertFalse(WindowInspectionPolicy.allowsInspection("com.thirdparty.home", true, true, extra))
        assertFalse(WindowInspectionPolicy.allowsInspection("com.thirdparty.ime", true, true, extra))
        assertTrue(WindowInspectionPolicy.allowsInspection("com.example.app", true, true, extra))
    }
}
