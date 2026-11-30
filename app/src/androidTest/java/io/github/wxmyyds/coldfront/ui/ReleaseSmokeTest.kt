package io.github.wxmyyds.coldfront.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** Black-box test: also runs against the optimized Release APK without referencing application code. */
@RunWith(AndroidJUnit4::class)
class ReleaseSmokeTest {
    @Test
    fun tabsAndDetailNavigationSurviveActivityRecreation() {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val appPackage = "io.github.wxmyyds.coldfront"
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
            assertNotNull("Expected visible app text: $value", node)
            return requireNotNull(node)
        }

        text("Cooler Control")
        text("RGB").click()
        text("RGB Lighting")
        text("Settings").click()
        text("Dynamic color")
        text("Devices").click()
        text("My devices")
        text("Add device").click()
        text("Scan for cooler")
        try {
            // Rotation recreates MainActivity and exercises the real serialized navigation stack.
            device.setOrientationLeft()
            text("Scan for cooler")
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
        text("Scan for cooler")
        device.pressBack()
        text("My devices")
        text("Home").click()
        text("Cooler Control")
    }
}
