package niaromi.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Benchmarks Home screen cold startup, initial scroll, and repeated scroll across a 450-title library
 * with realistic JPEG covers under uncompiled ([CompilationMode.None]), Baseline Profile
 * ([CompilationMode.Partial]), and full AOT ([CompilationMode.Full]) conditions.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class HomeScrollBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun scrollCompilationNone() = benchmark(CompilationMode.None())

    @Test
    fun scrollCompilationBaselineProfiles() =
        benchmark(CompilationMode.Partial(BaselineProfileMode.Require))

    @Test
    fun scrollCompilationFull() = benchmark(CompilationMode.Full())

    private fun benchmark(compilationMode: CompilationMode) {
        rule.measureRepeated(
            packageName = TARGET_PACKAGE_NAME,
            metrics = listOf(StartupTimingMetric(), FrameTimingMetric()),
            compilationMode = compilationMode,
            startupMode = StartupMode.COLD,
            iterations = 3,
            setupBlock = {
                device.executeShellCommand(
                    "content call --uri content://$TARGET_PACKAGE_NAME.benchmark.seed --method seed --arg 450",
                )
                pressHome()
            },
            measureBlock = {
                startActivityAndWait()
                device.awaitHome()

                val x = device.displayWidth / 2
                val bottom = device.displayHeight * 4 / 5
                val top = device.displayHeight / 4

                // First scroll immediately after Home becomes interactive
                repeat(4) {
                    device.swipe(x, bottom, x, top, 24)
                }
                device.waitForIdle()
                // Repeated scroll back up and down
                repeat(4) {
                    device.swipe(x, top, x, bottom, 24)
                }
                device.waitForIdle()
                repeat(4) {
                    device.swipe(x, bottom, x, top, 24)
                }
                device.waitForIdle()
            },
        )
    }
}
