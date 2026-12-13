package com.jingshu.adguard

import com.jingshu.adguard.data.model.WindowEventTypes
import com.jingshu.adguard.engine.EventFilter
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 规则能声明的事件、服务向系统请求的事件、[EventFilter] 处理的事件必须是同一组。
 *
 * 三者曾经各写一份：`TYPE_VIEW_CLICKED` 可以被规则声明，却没在 `accessibility_config.xml`
 * 里请求，也不会被 [EventFilter] 处理——那种规则永远不会触发，且没有任何提示。
 * 这个测试把三处钉在一起；改任一处都必须同时改其余两处。
 */
class WindowEventContractTest {

    private val moduleDir: File = File(System.getProperty("user.dir").orEmpty()).absoluteFile
    private val root: File = generateSequence(moduleDir) { it.parentFile }
        .firstOrNull { File(it, "settings.gradle.kts").isFile }
        ?: moduleDir.parentFile
        ?: moduleDir

    /** XML 属性取值到 Kotlin 常量名的映射；新增事件类型时必须同步这里。 */
    private val tokenToName = mapOf(
        "typeWindowStateChanged" to "TYPE_WINDOW_STATE_CHANGED",
        "typeWindowContentChanged" to "TYPE_WINDOW_CONTENT_CHANGED",
        "typeViewScrolled" to "TYPE_VIEW_SCROLLED",
        "typeViewClicked" to "TYPE_VIEW_CLICKED"
    )

    @Test fun `requested events, rule vocabulary and handler stay the same set`() {
        val config = File(root, "app/src/main/res/xml/accessibility_config.xml")
        assertTrue("accessibility config missing at " + config.absolutePath, config.isFile)
        val declared = Regex("""android:accessibilityEventTypes="([^"]*)"""")
            .find(config.readText())
            ?.groupValues
            ?.get(1)
        assertTrue("accessibilityEventTypes must be declared", declared != null)

        val tokens = declared.orEmpty().split('|').map { it.trim() }.filter { it.isNotEmpty() }
        val unknown = tokens.filterNot { it in tokenToName }
        assertTrue("unknown event token(s) in accessibility_config.xml: " + unknown, unknown.isEmpty())
        val requested = tokens.map { tokenToName.getValue(it) }.toSet()

        assertEquals(
            "the manifest requests a different set than the rule model allows",
            requested,
            WindowEventTypes.NAMES
        )
        assertEquals(
            "EventFilter handles a different set than the manifest requests",
            requested.map { WindowEventTypes.BY_NAME.getValue(it) }.toSet(),
            EventFilter.HANDLED_EVENT_TYPES
        )
    }
}
