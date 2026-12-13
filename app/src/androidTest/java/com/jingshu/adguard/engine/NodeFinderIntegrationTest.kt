package com.jingshu.adguard.engine

import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NodeFinderIntegrationTest {
    @Test fun completeSnapshotIncludesDeepText() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.context
        context.startActivity(Intent(context, NodeFixtureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val automation = instrumentation.uiAutomation
        var root: AccessibilityNodeInfo? = null
        val deadline = SystemClock.elapsedRealtime() + 5_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            val candidate = automation.rootInActiveWindow
            if (candidate?.packageName?.toString() == context.packageName &&
                candidate.findAccessibilityNodeInfosByText("取消").isNotEmpty()) {
                root = candidate
                break
            }
            SystemClock.sleep(50)
        }
        requireNotNull(root) { "Fixture window not visible" }
        var captured = false
        var capturedText = ""
        val selectionDeadline = SystemClock.elapsedRealtime() + 5_000L
        while (SystemClock.elapsedRealtime() < selectionDeadline && !captured) {
            try {
                NodeFinder.withTraversalBudget {
                    val current = requireNotNull(automation.rootInActiveWindow)
                    capturedText = NodeFinder.collectWindowText(current)
                    captured = true
                }
            } catch (limit: NodeTraversalLimit) {
                // A cold or incomplete snapshot is discarded, as on the service's next callback.
                SystemClock.sleep(50)
            }
        }
        assertTrue("No complete tree within the bounded retry period", captured)
        assertTrue("A deep sibling must be included in the complete snapshot", capturedText.contains("立即下载"))
    }
}
