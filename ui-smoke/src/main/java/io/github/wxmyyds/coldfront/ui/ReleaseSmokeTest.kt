package io.github.wxmyyds.coldfront.ui

import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Log
import java.io.ByteArrayOutputStream
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Independent black-box runner for the exact optimized Release APK produced by Build. */
@RunWith(AndroidJUnit4::class)
class ReleaseSmokeTest {
    @Test
    fun tabsAndDetailNavigationSurviveActivityRecreation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assertEquals(instrumentation.context.packageName, instrumentation.targetContext.packageName)
        val device = UiDevice.getInstance(instrumentation)
        val appPackage = "io.github.wxmyyds.coldfront"
        val appInfo = instrumentation.context.packageManager.getApplicationInfo(appPackage, 0)
        assertEquals("Smoke target must be a non-debuggable Release", 0, appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)
        listOf(
            "BLUETOOTH_SCAN", "BLUETOOTH_CONNECT", "ACCESS_COARSE_LOCATION",
            "ACCESS_FINE_LOCATION", "POST_NOTIFICATIONS",
        ).forEach { permission ->
            device.executeShellCommand("pm grant $appPackage android.permission.$permission")
        }
        device.pressHome()
        device.executeShellCommand("am start -W -n $appPackage/.ui.MainActivity")

        fun text(value: String): UiObject2 {
            val node = device.wait(Until.findObject(By.text(value).pkg(appPackage)), 10_000)
            if (node == null) {
                val hierarchy = ByteArrayOutputStream()
                device.dumpWindowHierarchy(hierarchy)
                hierarchy.toString("UTF-8").chunked(3000).forEach { Log.e("SmokeUiHierarchy", it) }
            }
            assertNotNull("Expected visible app text: $value", node)
            return requireNotNull(node)
        }

        fun waitForRotation(widthBefore: Int, heightBefore: Int) {
            repeat(50) {
                if (device.displayWidth != widthBefore || device.displayHeight != heightBefore) return
                SystemClock.sleep(100)
            }
            assertTrue(
                "Expected display rotation to recreate the activity",
                device.displayWidth != widthBefore || device.displayHeight != heightBefore,
            )
        }

        text("Cooler Control")
        text("RGB").click()
        text("RGB Lighting")
        text("Settings").click()
        text("Dynamic color")
        text("Devices").click()
        text("My devices")
        val addDevice = device.wait(
            Until.findObject(By.desc("Add device").pkg(appPackage)),
            10_000,
        )
        assertNotNull("Expected accessible Add device action", addDevice)
        requireNotNull(addDevice).click()
        text("Scan for cooler")
        val portraitWidth = device.displayWidth
        val portraitHeight = device.displayHeight
        try {
            // Force a real configuration change and wait for the display dimensions to change before
            // checking the restored NavDisplay. The same text alone could still belong to the old view.
            device.unfreezeRotation()
            device.setOrientationNatural()
            device.waitForIdle()
            device.setOrientationLeft()
            waitForRotation(portraitWidth, portraitHeight)
            device.waitForIdle()
            text("Scan for cooler")
        } finally {
            device.setOrientationNatural()
            device.waitForIdle()
            device.unfreezeRotation()
        }
        text("Scan for cooler")
        device.pressBack()
        text("My devices")
        text("Home").click()
        text("Cooler Control")
    }
}
