package com.sailens.shell.camera

import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentDialog
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import com.sailens.camera.CameraPermissionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "en-w400dp-h800dp")
class CameraPermissionTest {
    @get:Rule val rule = createComposeRule()
    private var requests = 0
    private var settings = 0
    private var starts = 0
    private val permission = object : CameraPermissionState {
        override var isGranted by mutableStateOf(false)
        override var shouldShowRationale by mutableStateOf(false)
        override var isRequestInFlight by mutableStateOf(false)
        override fun request() {
            requests++
            isRequestInFlight = true
        }
    }

    private fun show(recovering: Boolean = false): StateRestorationTester {
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            val action = cameraPermissionAction(permission, recovering) { settings++ }
            if (action == null) {
                Button(onClick = { starts++ }) { Text("Start") }
            } else {
                Button(onClick = action.onClick) { Text(stringResource(action.label)) }
            }
        }
        return restoration
    }

    @Test
    fun coldRationaleDismissalSurvivesRecreationAndRetryNeedsExplicitConfirmation() {
        permission.shouldShowRationale = true
        val restoration = show()
        rule.onNodeWithText("Not now").performClick()
        rule.onNode(isDialog()).assertDoesNotExist()
        restoration.emulateSavedInstanceStateRestore()
        rule.onNode(isDialog()).assertDoesNotExist()
        rule.onNodeWithText("Allow camera access").performClick()
        rule.onNodeWithText("Allow").performClick()
        rule.onNode(isDialog()).assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(1, requests)
            permission.isGranted = true
        }
        rule.onNodeWithText("Start").assertIsDisplayed()
        assertEquals(0, starts)
    }

    @Test
    fun backDismissesTheColdRationaleWithoutRequestingOrStarting() {
        permission.shouldShowRationale = true
        show()
        rule.onNode(isDialog()).assertExists()
        rule.runOnIdle {
            (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
        }
        rule.onNode(isDialog()).assertDoesNotExist()
        rule.onNodeWithText("Allow camera access").assertIsDisplayed()
        assertEquals(0, requests)
        assertEquals(0, starts)
    }

    @Test
    fun outstandingRequestKeepsTheAllowActionAcrossRecreation() {
        // Hold the real permission launch open. A final denial can leave both platform
        // flags unchanged, so the result callback must end the pending state on its own.
        var code = -1
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    code = requestCode
                    requests++
                }
            }
        }
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                val action = checkNotNull(cameraPermissionAction { settings++ })
                Button(onClick = action.onClick) { Text(stringResource(action.label)) }
            }
        }
        rule.onNodeWithText("Allow camera access").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("Open app settings").assertDoesNotExist()
        rule.onNodeWithText("Allow camera access").performClick()
        rule.runOnIdle {
            assertEquals(1, requests)
            assertEquals(0, settings)
            assertTrue(owner.activityResultRegistry.dispatchResult(code, false))
        }
        rule.onNodeWithText("Open app settings").assertIsDisplayed()
    }

    @Test
    fun appSettingsUsesTheCurrentPackageAndRequestsItsOwnTask() {
        rule.setContent {
            val action = checkNotNull(cameraPermissionAction(permission, recovering = true))
            Button(onClick = action.onClick) { Text(stringResource(action.label)) }
        }
        rule.onNodeWithText("Open app settings").performClick()
        val app = RuntimeEnvironment.getApplication()
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
        assertEquals("package:${app.packageName}", intent.dataString)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun firstRequestDoesNotLoopAndPermanentDenialOffersSettings() {
        val restoration = show()
        rule.runOnIdle {
            permission.shouldShowRationale = true
            permission.isRequestInFlight = false
        }
        rule.onNodeWithText("Allow").performClick()
        rule.onNodeWithText("Open app settings").assertDoesNotExist()
        rule.runOnIdle {
            permission.shouldShowRationale = false
            permission.isRequestInFlight = false
        }
        restoration.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("Open app settings").performClick()
        rule.runOnIdle {
            assertEquals(2, requests)
            assertEquals(1, settings)
            assertEquals(0, starts)
        }
    }

    @Test
    fun revocationCannotAutomaticallyRequestPermissionOrStart() {
        show(recovering = true)
        rule.onNodeWithText("Open app settings").performClick()
        rule.runOnIdle {
            assertEquals(0, requests)
            assertEquals(1, settings)
            permission.isGranted = true
        }
        rule.onNodeWithText("Start").assertExists()
        assertEquals(0, starts)
    }
}
