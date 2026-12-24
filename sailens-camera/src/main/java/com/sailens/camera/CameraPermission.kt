package com.sailens.camera

import android.Manifest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import com.google.accompanist.permissions.shouldShowRationale

public object Permission {
    public const val CAMERA: String = Manifest.permission.CAMERA
}

/**
 * The camera permission as capture sees it: what the system currently allows, and how to ask.
 *
 * This is deliberately a state primitive and nothing more. Whether to show a rationale, what it
 * says and how it looks are presentation policy, so they live in the shell -- otherwise capture
 * would depend back on the design system and no application could reuse it without that UI.
 */
@Stable
public interface CameraPermissionState {
    public val isGranted: Boolean

    /** True when the system says an explanation should precede the next request. */
    public val shouldShowRationale: Boolean

    /** True until the system returns the result, even if it leaves the grant unchanged. */
    public val isRequestInFlight: Boolean get() = false

    public fun request()
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
public fun rememberCameraPermissionState(): CameraPermissionState {
    val pending = rememberSaveable { mutableStateOf(false) }
    val permissionState = rememberPermissionState(
        permission = Permission.CAMERA,
        onPermissionResult = { pending.value = false },
    )
    return remember(permissionState) {
        object : CameraPermissionState {
            override val isGranted: Boolean
                get() = permissionState.status.isGranted

            override val shouldShowRationale: Boolean
                get() = permissionState.status.shouldShowRationale

            override val isRequestInFlight: Boolean
                get() = pending.value

            override fun request() {
                if (isGranted || pending.value) return
                pending.value = true
                permissionState.launchPermissionRequest()
            }
        }
    }
}
