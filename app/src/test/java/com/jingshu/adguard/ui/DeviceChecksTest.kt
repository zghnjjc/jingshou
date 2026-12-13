package com.jingshu.adguard.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceChecksTest {

    @Test
    fun `notificationSubtitle reports unauthorized regardless of accessibility state`() {
        for (accessibilityEnabled in listOf(false, true)) {
            for (serviceCrashed in listOf(false, true)) {
                val checks = DeviceChecks(
                    accessibilityEnabled = accessibilityEnabled,
                    notificationAllowed = false,
                    batteryOptimizationIgnored = false
                )
                assertEquals("未授权，守护通知不会显示", checks.notificationSubtitle(serviceCrashed))
            }
        }
    }

    @Test
    fun `notificationSubtitle reports authorized when accessibility is active and not crashed`() {
        val checks = DeviceChecks(
            accessibilityEnabled = true,
            notificationAllowed = true,
            batteryOptimizationIgnored = false
        )
        assertEquals("已授权", checks.notificationSubtitle(serviceCrashed = false))
    }

    @Test
    fun `notificationSubtitle reminds about accessibility when disabled`() {
        val checks = DeviceChecks(
            accessibilityEnabled = false,
            notificationAllowed = true,
            batteryOptimizationIgnored = false
        )
        assertEquals("已授权；防护仍需开启无障碍服务", checks.notificationSubtitle(serviceCrashed = false))
    }

    @Test
    fun `notificationSubtitle reminds about accessibility when service crashed`() {
        val checks = DeviceChecks(
            accessibilityEnabled = true,
            notificationAllowed = true,
            batteryOptimizationIgnored = false
        )
        assertEquals("已授权；防护仍需开启无障碍服务", checks.notificationSubtitle(serviceCrashed = true))
    }
}
