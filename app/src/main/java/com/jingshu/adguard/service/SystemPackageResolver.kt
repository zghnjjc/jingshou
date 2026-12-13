package com.jingshu.adguard.service

import android.content.*
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.inputmethod.InputMethodManager

/** Resolves default launcher and enabled IME packages at runtime to supplement static PackagePolicy. */
internal object SystemPackageResolver {
    fun resolve(context: Context): Set<String> = buildSet {
        fun addPkg(pkg: String?) { pkg?.takeIf { it.isNotBlank() }?.lowercase()?.let(::add) }
        runCatching {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            addPkg(context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName)
        }
        runCatching { context.getSystemService(InputMethodManager::class.java)?.enabledInputMethodList.orEmpty().forEach { addPkg(it.packageName) } }
        runCatching { addPkg(Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')?.trim()) }
    }
}
