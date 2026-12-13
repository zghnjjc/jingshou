package com.jingshu.adguard.ui

import android.content.ComponentName
import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import com.jingshu.adguard.service.AdGuardAccessibilityService

/** 设备自检结果（仅包含系统可读项；厂商自启动无公开 API）。 */
data class DeviceChecks(val accessibilityEnabled: Boolean, val notificationAllowed: Boolean, val batteryOptimizationIgnored: Boolean) {
    val allReadableChecksPassed: Boolean get() = accessibilityEnabled && notificationAllowed && batteryOptimizationIgnored

    fun notificationSubtitle(serviceCrashed: Boolean): String = when {
        !notificationAllowed -> "未授权，守护通知不会显示"
        accessibilityEnabled && !serviceCrashed -> "已授权"
        else -> "已授权；防护仍需开启无障碍服务"
    }
}

object DeviceCheckReader {
    private class ExpectedServiceNames(val packageName: String, val full: String, val short: String)

    @Volatile
    private var cachedNames: ExpectedServiceNames? = null

    fun read(context: Context): DeviceChecks {
        val appContext = context.applicationContext ?: context
        return DeviceChecks(
            accessibilityEnabled = isAccessibilityServiceEnabled(appContext),
            notificationAllowed = NotificationManagerCompat.from(appContext).areNotificationsEnabled(),
            batteryOptimizationIgnored = runCatching {
                appContext.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(appContext.packageName) == true
            }.getOrDefault(false)
        )
    }

    private fun expectedNames(context: Context): ExpectedServiceNames {
        val pkg = context.packageName
        val existing = cachedNames
        if (existing != null && existing.packageName == pkg) return existing
        val component = ComponentName(context, AdGuardAccessibilityService::class.java)
        val created = ExpectedServiceNames(pkg, component.flattenToString(), component.flattenToShortString())
        cachedNames = created
        return created
    }

    // 进程被杀时服务静态标志不更新，直接读系统设置更准确。
    private fun isAccessibilityServiceEnabled(context: Context): Boolean {
        val resolver = context.contentResolver
        if (Settings.Secure.getInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) return false
        val services = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        if (services.isNullOrEmpty()) return false
        val expected = expectedNames(context)
        return containsComponent(services, expected.full, expected.short)
    }

    internal fun containsComponent(services: String, full: String, short: String): Boolean {
        val len = services.length
        var start = 0
        while (start < len) {
            var end = services.indexOf(':', start)
            if (end < 0) end = len
            var trimStart = start
            var trimEnd = end
            while (trimStart < trimEnd && services[trimStart] <= ' ') trimStart++
            while (trimEnd > trimStart && services[trimEnd - 1] <= ' ') trimEnd--
            val entryLen = trimEnd - trimStart
            if ((entryLen == full.length && services.regionMatches(trimStart, full, 0, entryLen, ignoreCase = true)) ||
                (entryLen == short.length && services.regionMatches(trimStart, short, 0, entryLen, ignoreCase = true))
            ) {
                return true
            }
            start = end + 1
        }
        return false
    }
}
