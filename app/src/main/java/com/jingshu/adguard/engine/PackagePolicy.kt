package com.jingshu.adguard.engine

/** System/launcher/IME packages where auto-clicking is always forbidden. */
object PackagePolicy {
    private val EXACT_PROTECTED = hashSetOf(
        "android", "com.android.settings", "com.android.systemui", "com.android.permissioncontroller",
        "com.google.android.permissioncontroller", "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.android.providers.downloads", "com.android.providers.downloads.ui", "com.android.documentsui",
        "com.google.android.documentsui", "com.android.emergency", "com.android.server.telecom",
        "com.android.dialer", "com.google.android.dialer", "com.android.contacts", "com.android.mms",
        "com.android.vpndialogs", "com.android.shell", "com.miui.securitycenter", "com.miui.packageinstaller",
        "com.miui.home", "com.vivo.launcher", "com.bbk.launcher2", "com.android.launcher3",
        "com.google.android.apps.nexuslauncher", "com.huawei.android.launcher", "com.oppo.launcher",
        "com.coloros.launcher", "com.vivo.hiboard", "com.vivo.globalsearch", "com.vivo.fingerprintui",
        "com.vivo.ai.ime.nex", "com.baidu.input", "com.sohu.inputmethod.sogou", "com.iflytek.inputmethod",
        "com.google.android.inputmethod.latin", "com.tencent.wetype", "com.touchtype.swiftkey",
        "com.android.incallui", "com.android.captiveportallogin", "com.android.certinstaller",
        "com.android.keychain", "com.android.nfc", "com.huawei.systemmanager", "com.coloros.securityguard",
        "com.oplus.securityguard", "com.vivo.permissionmanager", "com.miui.guardprovider", "com.vivo.upslide",
        "com.samsung.android.settings", "com.samsung.android.packageinstaller"
    )

    private class ExtraSetMeta(val ref: Set<String>, val size: Int, val allLowercase: Boolean)

    @Volatile private var lastExtraMeta: ExtraSetMeta? = null

    @JvmOverloads
    fun isAutoClickForbidden(packageName: String?, extraForbidden: Set<String> = emptySet()): Boolean {
        if (packageName.isNullOrBlank()) return true
        val pkg = if (hasUpperCase(packageName)) packageName.lowercase() else packageName
        return pkg in EXACT_PROTECTED ||
            matchesExtraForbidden(pkg, extraForbidden) ||
            hasProtectedSuffix(pkg)
    }

    private fun matchesExtraForbidden(lowerPkg: String, extraForbidden: Set<String>): Boolean {
        if (extraForbidden.isEmpty()) return false
        if (lowerPkg in extraForbidden) return true
        if (isAllLowercaseSet(extraForbidden)) return false
        for (entry in extraForbidden) {
            if (entry.equals(lowerPkg, ignoreCase = true)) return true
        }
        return false
    }

    private fun isAllLowercaseSet(set: Set<String>): Boolean {
        val meta = lastExtraMeta
        if (meta != null && meta.ref === set && meta.size == set.size) return meta.allLowercase
        var allLower = true
        for (entry in set) {
            if (hasUpperCase(entry)) {
                allLower = false
                break
            }
        }
        lastExtraMeta = ExtraSetMeta(set, set.size, allLower)
        return allLower
    }

    private fun hasUpperCase(s: String): Boolean {
        val len = s.length
        var i = 0
        while (i < len) {
            val c = s[i]
            if ((c in 'A'..'Z') || (c > '\u007F' && c.isUpperCase())) return true
            i++
        }
        return false
    }

    private fun hasProtectedSuffix(pkg: String): Boolean {
        val lastDot = pkg.lastIndexOf('.')
        if (lastDot < 0) return false
        val segStart = lastDot + 1
        val segLen = pkg.length - segStart
        return when (segLen) {
            7 -> matchesAt(pkg, segStart, "hiboard")
            8 -> matchesAt(pkg, segStart, "settings") || matchesAt(pkg, segStart, "systemui") || matchesAt(pkg, segStart, "launcher")
            9 -> matchesAt(pkg, segStart, "launcher2") ||
                (matchesAt(pkg, segStart, "downloads") && lastDot >= 10 && matchesAt(pkg, lastDot - 10, ".providers"))
            11 -> matchesAt(pkg, segStart, "documentsui") || matchesAt(pkg, segStart, "inputmethod")
            12 -> matchesAt(pkg, segStart, "globalsearch")
            13 -> matchesAt(pkg, segStart, "securityguard") || matchesAt(pkg, segStart, "fingerprintui")
            14 -> matchesAt(pkg, segStart, "securitycenter")
            16 -> matchesAt(pkg, segStart, "packageinstaller")
            17 -> matchesAt(pkg, segStart, "packageinstaller2") || matchesAt(pkg, segStart, "permissionmanager")
            20 -> matchesAt(pkg, segStart, "permissioncontroller")
            else -> false
        }
    }

    private fun matchesAt(s: String, offset: Int, literal: String): Boolean {
        val n = literal.length
        if (offset < 0 || offset + n > s.length) return false
        var i = 0
        while (i < n) {
            if (s[offset + i] != literal[i]) return false
            i++
        }
        return true
    }
}
