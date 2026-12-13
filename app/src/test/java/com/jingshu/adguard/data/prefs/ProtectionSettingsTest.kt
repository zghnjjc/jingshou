package com.jingshu.adguard.data.prefs

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtectionSettingsTest {
    @Test fun disablingBothAdvertisingFeaturesStopsProtection() {
        assertFalse(ProtectionSettings(splashSkip = false, popupClose = false).enabled)
        assertTrue(ProtectionSettings(splashSkip = true, popupClose = false).enabled)
        assertTrue(ProtectionSettings(splashSkip = false, popupClose = true).enabled)
        assertTrue(ProtectionSettings().enabled)
    }
}
