package com.sailens.shell.camera

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.sailens.camera.CameraPermissionState
import com.sailens.camera.CameraPreview
import com.sailens.camera.rememberCameraPermissionState
import com.sailens.shell.R
import com.sailens.shell.design.components.PermissionRationaleDialog
import com.sailens.shell.design.components.RationaleState

/**
 * The camera preview plus the permission policy around it.
 *
 * sailens-camera owns capture and the permission state primitive; deciding when to explain
 * ourselves, in what words and in which design system is presentation policy, so it lives here.
 * That is what keeps sailens-camera from depending back on the shell.
 */
@Composable
fun CameraViewWithPermission(
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    recovering: Boolean = false,
) {
    val action = cameraPermissionAction(recovering = recovering)
    if (action == null) {
        CameraPreview(modifier = modifier, contentScale = contentScale)
    } else if (!recovering) {
        Button(onClick = action.onClick, modifier = modifier) { Text(stringResource(action.label)) }
    }
}

internal class CameraPermissionAction(val label: Int, val onClick: () -> Unit)

/** A denied preview needs a reachable action even if the preview itself has no room or semantics.
 * Granting access only removes that action. It never replays a pending start. */
@Composable
internal fun cameraPermissionAction(
    permission: CameraPermissionState = rememberCameraPermissionState(),
    recovering: Boolean = false,
    openSettings: (() -> Unit)? = null,
): CameraPermissionAction? {
    if (permission.isGranted) return null
    val context = LocalContext.current
    var requested by rememberSaveable { mutableStateOf(false) }
    var dismissed by rememberSaveable { mutableStateOf(false) }

    // The system reports no rationale both before the first response and after a final
    // denial. Keep the allow label through the permission window, including recreation.
    val firstRequest = !recovering && !permission.shouldShowRationale && !requested && !dismissed
    if (firstRequest || permission.isRequestInFlight) {
        fun requestOnce() {
            if (requested || permission.isRequestInFlight) return
            requested = true
            permission.request()
        }
        LaunchedEffect(permission) { requestOnce() }
        return CameraPermissionAction(R.string.permission_camera_allow) { requestOnce() }
    }
    if (permission.shouldShowRationale) {
        if (!dismissed) {
            PermissionRationaleDialog(
                rationaleState = RationaleState(
                    title = stringResource(R.string.permission_camera_title),
                    rationale = stringResource(R.string.permission_camera_rationale),
                    onRationaleReply = { proceed ->
                        dismissed = true
                        if (proceed) {
                            requested = true
                            permission.request()
                        }
                    },
                ),
                confirmLabel = stringResource(R.string.permission_confirm),
                dismissLabel = stringResource(R.string.permission_cancel),
            )
        }
        if (!recovering) return CameraPermissionAction(R.string.permission_camera_allow) { dismissed = false }
    }
    return CameraPermissionAction(R.string.guard_camera_settings, openSettings ?: { context.openCameraSettings() })
}

private fun Context.openCameraSettings() {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.guard_camera_settings_help, Toast.LENGTH_LONG).show()
    }
}
