package io.github.nomadcxx.readify.net

import android.Manifest
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalNetworkAccessTest {
    @Test
    fun followsThePermissionFromAndroid17() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext

        // The app is freshly installed for each test run, so nothing has been granted yet.
        assertEquals(Build.VERSION.SDK_INT < 37, isLocalNetworkGranted(context))

        if (Build.VERSION.SDK_INT >= 37) {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName,
                Manifest.permission.ACCESS_LOCAL_NETWORK,
            )
        }
        assertTrue(isLocalNetworkGranted(context))
    }
}
