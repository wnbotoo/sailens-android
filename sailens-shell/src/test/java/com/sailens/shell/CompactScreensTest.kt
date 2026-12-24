package com.sailens.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.sailens.shell.describe.DescribeContent
import com.sailens.shell.describe.DescribeUiState
import com.sailens.shell.design.components.PermissionRationaleDialog
import com.sailens.shell.design.components.RationaleState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "en-w720dp-h900dp-mdpi")
class CompactScreensTest {
    @get:Rule val rule = createComposeRule()

    private fun scrollDown(node: SemanticsNodeInteraction) {
        node.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 1000f) }
        rule.waitForIdle()
        assertTrue(node.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f)
    }

    @Test
    fun shortDescribeKeepsPreviewBoundAndActionOutsideScrollingAnswer() {
        var height by mutableStateOf(800.dp)
        var starts = 0
        var describing by mutableStateOf(false)
        val answer = "A long answer. ".repeat(80)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                DescribeContent(
                    DescribeUiState(isDescribing = describing, description = answer),
                    Modifier.size(640.dp, height), {}, {}, onAction = { describing = !describing },
                ) { modifier ->
                    DisposableEffect(Unit) {
                        starts++
                        onDispose {}
                    }
                    Box(Modifier.testTag("camera").then(modifier))
                }
            }
        }
        val camera = rule.onNodeWithTag("camera")
        camera.assertHeightIsEqualTo(260.dp)
        rule.runOnIdle { height = 320.dp }
        val preview = camera.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val viewport = rule.onNode(hasScrollAction() and hasAnyDescendant(hasText(answer)))
        val bounds = viewport.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Preview $preview, answer $bounds", preview.bottom <= bounds.top && bounds.height >= 48f)
        val action = rule.onNodeWithText("What is in front of me?")
        val button = action.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(button.top >= bounds.bottom && button.height >= 64f && button.bottom <= 320f)
        scrollDown(viewport)
        action.performTouchInput { click() }
        rule.onNodeWithText("Stop").assertIsDisplayed().performTouchInput { click() }
        rule.runOnIdle {
            assertTrue(!describing)
            assertEquals(1, starts)
        }
    }

    @Test
    @Config(qualifiers = "en-w640dp-h320dp-land-mdpi")
    fun longRationaleScrollsIndependentlyOfBothReplies() {
        val replies = mutableListOf<Boolean>()
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                PermissionRationaleDialog(
                    RationaleState("Camera access needed", "Camera rationale. ".repeat(80)) { replies += it },
                    "Continue", "Cancel",
                )
            }
        }
        scrollDown(rule.onNode(hasScrollAction()))
        rule.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        rule.onNodeWithText("Continue").assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(listOf(false, true), replies) }
    }
}
