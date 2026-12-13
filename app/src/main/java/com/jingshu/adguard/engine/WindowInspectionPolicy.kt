package com.jingshu.adguard.engine

internal object WindowInspectionPolicy {
    fun allowsInspection(
        packageName: String, settingsReady: Boolean, adClicksEnabled: Boolean,
        extraForbiddenPackages: Set<String> = emptySet()
    ): Boolean = settingsReady && adClicksEnabled &&
        !PackagePolicy.isAutoClickForbidden(packageName, extraForbiddenPackages)
}
