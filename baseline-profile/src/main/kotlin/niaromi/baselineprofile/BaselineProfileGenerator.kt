package niaromi.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@LargeTest
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() {
        rule.collect(TARGET_PACKAGE_NAME) {
            pressHome()
            startActivityAndWait()

            device.awaitHome()
            val x = device.displayWidth / 2
            val bottom = device.displayHeight * 4 / 5
            val top = device.displayHeight / 4
            repeat(3) { device.swipe(x, bottom, x, top, 32) }
            device.waitForIdle()
            repeat(3) { device.swipe(x, top, x, bottom, 32) }
            device.waitForIdle()
        }
    }
}

internal fun UiDevice.awaitHome() {
    if (wait(Until.hasObject(By.text("Next")), 3_000)) {
        findObject(By.text("Next")).click()
        checkNotNull(wait(Until.findObject(By.text("Get started")), 10_000)).click()
    }
    check(wait(Until.hasObject(By.text("All titles")), 15_000)) { "Home did not load" }
}
