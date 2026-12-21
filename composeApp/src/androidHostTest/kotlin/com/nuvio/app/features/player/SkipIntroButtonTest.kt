package com.nuvio.app.features.player

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.LayoutDirection
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.player.skip.SkipInterval
import com.nuvio.app.features.player.skip.SkipIntroButton
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SkipIntroButtonTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun countdownFillsFromLeftInLtr() = checkCountdown(LayoutDirection.Ltr)

    @Test
    fun countdownFillsFromRightInRtl() = checkCountdown(LayoutDirection.Rtl)

    @Test
    fun controlsPauseTheCountdownAndDisableDismissal() {
        val controlsVisible = mutableStateOf(false)
        var skips = 0
        var dismissals = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            NuvioTheme {
                SkipIntroButton(
                    interval = SkipInterval(1.0, 60.0, "intro", "introdb"),
                    dismissed = false,
                    controlsVisible = controlsVisible.value,
                    onSkip = { skips++ },
                    onDismiss = { dismissals++ },
                )
            }
        }
        val button = compose.onNode(hasClickAction())
        compose.mainClock.advanceTimeBy(4_000)
        compose.runOnIdle { controlsVisible.value = true }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(11_000)
        button.assert(SemanticsMatcher.keyNotDefined(SemanticsActions.Dismiss))
        button.performClick()
        assertEquals(1, skips)
        assertEquals(0, dismissals)
        compose.runOnIdle { controlsVisible.value = false }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        button.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
        button.performTouchInput { swipe(center, Offset(-width.toFloat(), centerY)) }
        compose.runOnIdle {
            assertEquals(1, dismissals)
            assertEquals(1, skips)
        }
    }

    private fun checkCountdown(direction: LayoutDirection) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            NuvioTheme {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    SkipIntroButton(
                        interval = SkipInterval(1.0, 60.0, "intro", "introdb"),
                        dismissed = false,
                        controlsVisible = false,
                        onSkip = {},
                        onDismiss = {},
                        modifier = Modifier.testTag("skip"),
                    )
                }
            }
        }

        val button = compose.onNodeWithTag("skip")
        fun filledSamples(): List<Boolean> {
            val pixels = button.captureToImage().toPixelMap()
            // Sample the dark fill against the light track, away from the rounded corners.
            return listOf(0.2f, 0.5f, 0.8f).map { fraction ->
                val x = if (direction == LayoutDirection.Ltr) fraction else 1f - fraction
                pixels[(pixels.width * x).toInt(), pixels.height - 2].red < 0.6f
            }
        }

        compose.mainClock.advanceTimeBy(3_000)
        assertEquals(listOf(true, false, false), filledSamples())
        compose.mainClock.advanceTimeBy(4_000)
        assertEquals(listOf(true, true, false), filledSamples())
        compose.mainClock.advanceTimeBy(3_500)
        button.assertDoesNotExist()
    }
}
