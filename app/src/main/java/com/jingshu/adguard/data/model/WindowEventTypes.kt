package com.jingshu.adguard.data.model

import android.view.accessibility.AccessibilityEvent

/** 规则可声明事件与服务请求/处理事件的唯一映射（由 `WindowEventContractTest` 校验同步）。 */
internal object WindowEventTypes {
    val BY_NAME: Map<String, Int> = linkedMapOf(
        "TYPE_WINDOW_STATE_CHANGED" to AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
        "TYPE_WINDOW_CONTENT_CHANGED" to AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
        "TYPE_VIEW_SCROLLED" to AccessibilityEvent.TYPE_VIEW_SCROLLED
    )

    val NAMES: Set<String> = BY_NAME.keys

    fun resolveEventType(name: String): Int = when (name) {
        "TYPE_WINDOW_STATE_CHANGED" -> AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        "TYPE_WINDOW_CONTENT_CHANGED" -> AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        "TYPE_VIEW_SCROLLED" -> AccessibilityEvent.TYPE_VIEW_SCROLLED
        else -> 0
    }

    fun matches(name: String, eventType: Int): Boolean {
        val resolved = resolveEventType(name)
        return resolved == 0 || resolved == eventType
    }
}
