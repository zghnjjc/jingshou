package com.jingshu.adguard.util

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

/** 进程级有界应用名称缓存，避免热点路径重复跨进程查询 PackageManager。 */
object AppLabelCache {
    private const val MAX_ENTRIES = 256
    private val cache = ConcurrentHashMap<String, String>(32)

    fun getOrLoad(context: Context, packageName: String): String {
        cache[packageName]?.let { return it }
        val pm = (context.applicationContext ?: context).packageManager
        val label = runCatching {
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
        }.getOrDefault(packageName)
        if (cache.size >= MAX_ENTRIES) {
            cache.clear()
        }
        cache.putIfAbsent(packageName, label)
        return label
    }

    internal fun clear() {
        cache.clear()
    }
}
