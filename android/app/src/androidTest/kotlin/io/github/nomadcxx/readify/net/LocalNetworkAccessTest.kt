package io.github.nomadcxx.readify.net

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nomadcxx.readify.ShowWhenLocked
import io.github.nomadcxx.readify.ui.LOCAL_NETWORK_REFUSED
import io.github.nomadcxx.readify.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalNetworkAccessTest {
    @get:Rule(order = 0)
    val showWhenLocked = ShowWhenLocked()

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    /** One test, because taking the permission back would end the app's process and the test with it. */
    @Test
    fun savingAHomeAddressAsksForThePermission() {
        // The app is freshly installed for each test run, so nothing has been granted yet.
        assertEquals(Build.VERSION.SDK_INT < 37, isLocalNetworkGranted(context))
        assumeTrue(Build.VERSION.SDK_INT >= 37)

        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithContentDescription("Settings").performClick()
            compose.onNodeWithText("OpenAI-compatible server").performClick()
            compose.onNode(hasText("Server address") and hasSetTextAction())
                .performTextReplacement("http://192.168.0.10:8880/v1")
            compose.onNodeWithText("Save").performScrollTo().performClick()
            systemButton("permission_deny_button").performAction(AccessibilityNodeInfo.ACTION_CLICK)
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasText(LOCAL_NETWORK_REFUSED)).fetchSemanticsNodes().isNotEmpty()
            }
        }

        instrumentation.uiAutomation.grantRuntimePermission(
            context.packageName,
            Manifest.permission.ACCESS_LOCAL_NETWORK,
        )
        assertTrue(isLocalNetworkGranted(context))
    }

    private fun systemButton(id: String): AccessibilityNodeInfo {
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        repeat(100) {
            // The test rule runs the app's work only when asked to.
            compose.waitForIdle()
            for (window in automation.windows) {
                val root = window.root ?: continue
                for (owner in listOf("com.android.permissioncontroller", "com.google.android.permissioncontroller")) {
                    root.findAccessibilityNodeInfosByViewId("$owner:id/$id").firstOrNull()?.let { return it }
                }
            }
            Thread.sleep(100)
        }
        error("Android did not show $id")
    }
}
