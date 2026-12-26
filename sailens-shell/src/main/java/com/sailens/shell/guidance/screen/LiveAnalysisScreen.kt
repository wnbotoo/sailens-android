package com.sailens.shell.guidance.screen

import com.sailens.shell.guidance.overlay.overlayRotationDegrees
import com.sailens.camera.CameraViewModel
import com.sailens.camera.CameraPreview
import com.sailens.camera.rememberCameraPermissionState
import android.view.Surface
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sailens.camera.Permission
import com.sailens.shell.device.TouchEffect
import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import android.graphics.Paint
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.windowsizeclass.WindowHeightSizeClass
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sailens.shell.camera.CameraPermissionAction
import com.sailens.shell.camera.cameraPermissionAction
import com.sailens.core.geometry.NormalizedRect
import com.sailens.guidance.model.common.ObstacleCategory
import com.sailens.guidance.model.perception.ObstacleDetection
import com.sailens.shell.R
import com.sailens.shell.capture.FieldCaptureMarkerButton
import com.sailens.shell.device.SceneEventText
import com.sailens.shell.device.SceneEventTextResolver
import com.sailens.shell.guidance.overlay.SafetyStateLine
import com.sailens.shell.guidance.overlay.SceneDebugInfoView
import com.sailens.shell.guidance.overlay.SceneOverlayMode
import com.sailens.output.SpeechEngineState
import com.sailens.shell.device.toSceneEventText
import com.sailens.shell.design.components.PrimaryActionButton
import com.sailens.shell.design.theme.SailensDimens
import com.sailens.shell.safetynotice.SafetyNoticeDialog
import org.koin.androidx.compose.koinViewModel

/**
 * The primary guidance screen. Camera-forward, with an oversized start/stop control, accessible
 * status announcements, and a direct Settings entry for feedback and debug tooling.
 */
@Composable
fun LiveAnalysisScreen(
    windowSizeClass: WindowSizeClass,
    onOpenSettings: () -> Unit,
    /**
     * Null when this edition has no Describe pipeline available. A control that cannot answer is
     * worse than no control for someone reaching it by touch exploration, so it is absent rather
     * than disabled (architecture.md §5.2).
     */
    onOpenDescribe: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    viewModel: SceneAnalysisViewModel = koinViewModel(),
) {
    val context = LocalContext.current
    val view = LocalView.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val compactHeight = windowSizeClass.heightSizeClass == WindowHeightSizeClass.Compact

    // 屏幕阅读器播报不在这里收：它走 ScreenReaderAnnouncer，由根部唯一的收集者念出来——描述屏
    // 盖在上面时这个屏幕没有被组合，在这里收的话导航提示会被静默丢掉。用显式 announce 而不是给
    // 状态卡片挂 liveRegion，是为了播报**简短的提示原文**，而不是卡片上那串带标签和补充说明的
    // 完整描述——后者在行走时太长了。
    LaunchedEffect(Unit) {
        viewModel.uiEffect.collect { effect ->
            when (effect) {
                is SceneAnalysisUiEffect.ShowToast ->
                    Toast.makeText(context, effect.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    // 辅助运行期间保持屏幕常亮。
    //
    // 相机是绑在 Activity 生命周期上的（CameraX bindToLifecycle）：屏幕一灭，Activity 走
    // onStop，相机解绑，整条分析链路**静默停止**。盲人用户不会察觉——他会继续举着一个
    // 已经瞎掉的手机往前走。这是防住这个失效的第一道，也是最重要的一道。
    GuidanceScreenAwake(state.isRunning)

    // 第二道：常亮挡不住电源键、来电和系统回收。真断了就必须让用户可感知。
    //
    // 用 ProcessLifecycleOwner 而不是 LocalLifecycleOwner：后者会在转屏（Activity 重建）
    // 时也走一遍 ON_STOP，从而误报一句"辅助已中断"。安全提示一旦有误报，用户很快就会学会
    // 忽略它，那就等于没有。ProcessLifecycleOwner 只在整个应用真的进入后台时才派发，
    // 且自带跨配置变更的延迟去抖。
    val interruptionNotice = stringResource(R.string.notice_guidance_interrupted)
    val processLifecycle = remember { ProcessLifecycleOwner.get().lifecycle }
    DisposableEffect(processLifecycle, interruptionNotice) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> viewModel.onGuidanceInterrupted(interruptionNotice)
                Lifecycle.Event.ON_START -> viewModel.acknowledgeInterruption()
                else -> Unit
            }
        }
        processLifecycle.addObserver(observer)
        onDispose { processLifecycle.removeObserver(observer) }
    }

    // Shown instead of the start until its current version is confirmed (SafetyNoticeGate).
    val safetyNoticeShown by viewModel.isSafetyNoticeShown.collectAsStateWithLifecycle()
    val startFeedbackBlocked by viewModel.isStartFeedbackBlocked.collectAsStateWithLifecycle()
    val startButtonFocus = remember { FocusRequester() }
    var restoreStartFocus by remember { mutableStateOf(false) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(restoreStartFocus, startFeedbackBlocked, windowFocused) {
        if (restoreStartFocus && !startFeedbackBlocked && windowFocused) {
            startButtonFocus.requestFocus()
            restoreStartFocus = false
        }
    }
    if (startFeedbackBlocked) {
        GuidanceStartFeedbackDialog(
            onOpenSettings = {
                if (viewModel.dismissStartFeedback()) {
                    viewModel.leaveLive()
                    onOpenSettings()
                }
            },
            onDismiss = { if (viewModel.dismissStartFeedback()) restoreStartFocus = true },
        )
    } else if (safetyNoticeShown) {
        SafetyNoticeDialog(
            onConfirm = viewModel::confirmSafetyNotice,
            onDismiss = viewModel::dismissSafetyNotice,
        )
    }

    val guard = viewModel.guard
    val controls = guard.state.collectAsStateWithLifecycle().value
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val phase by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val resumed = phase == Lifecycle.State.RESUMED
    val ready = resumed && windowFocused && !startFeedbackBlocked && !safetyNoticeShown
    val timeout = LocalViewConfiguration.current.doubleTapTimeoutMillis
    val entryFocus = remember { FocusRequester() }
    val headingFocus = remember { FocusRequester() }
    var focusEntry by remember { mutableStateOf(false) }
    fun foreground() = lifecycle.currentState == Lifecycle.State.RESUMED && view.hasWindowFocus() &&
        !viewModel.isSafetyNoticeShown.value && !viewModel.isStartFeedbackBlocked.value
    fun granted() = context.checkSelfPermission(Permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var cameraGranted by remember { mutableStateOf(granted()) }
    var permissionEpoch by remember { mutableIntStateOf(0) }
    // Accompanist may retain an old grant after a settings change. Refresh only the
    // requester on a verified mismatch, keeping preview and guard lifetimes independent.
    val access = key(permissionEpoch) { rememberCameraPermissionState() }
    var stoppedHere by remember { mutableStateOf<LiveControls?>(null) }
    LaunchedEffect(controls.run, controls.result, resumed, windowFocused, access) {
        // Android may end the input stream with the losing window. Don't strand non-touch input.
        if (!windowFocused || !resumed) guard.pointers(false)
        if (!resumed) return@LaunchedEffect
        do {
            cameraGranted = granted()
            controls.run?.let { viewModel.permissionChecked(it, cameraGranted) }
            if (access.isGranted != cameraGranted) {
                permissionEpoch++
                break
            }
            if (controls.run == null && controls.result != GuardResult.Revoked) break
            delay(1000)
        } while (true)
    }

    val canEnter = state.isRunning && controls.run != null && cameraGranted && ready
    val feedback = viewModel.guardFeedback
    fun effect(expected: LiveControls, effect: TouchEffect) {
        feedback.automatic(view, effect, permitted = ::granted) {
            val now = viewModel.uiState.value
            guard.current === expected && now.isRunning && now.promptHold == null &&
                !now.wasInterrupted && foreground()
        }
    }
    fun activate(action: GuardAction) {
        if (!foreground() || guard.current !== controls || !viewModel.uiState.value.isRunning) return
        when (action) {
            GuardAction.Enter -> if (granted()) {
                viewModel.permissionChecked(checkNotNull(controls.run), true)
                if (guard.enter(controls)) effect(guard.current, TouchEffect.Rise)
            }
            GuardAction.Unlock -> if (guard.unlock(controls)) {
                focusEntry = true
                effect(guard.current, TouchEffect.Fall)
            }
            GuardAction.Stop -> {
                viewModel.stopRun(controls, timeout)
                stoppedHere = guard.current
            }
        }
    }
    LaunchedEffect(controls, canEnter) {
        if (focusEntry && canEnter && !controls.guarded) {
            entryFocus.requestFocus()
            focusEntry = false
        }
    }
    val stoppedText = stringResource(R.string.guard_stopped)
    LaunchedEffect(controls) {
        if (controls.guarded || controls.result != null) headingFocus.requestFocus()
        if (controls.result != null) focusEntry = false
        if (viewModel.takeStopConfirmation(controls) && stoppedHere === controls && foreground()) {
            feedback.stopped(view, stoppedText) { guard.current === controls && foreground() }
        }
    }
    DisposableEffect(view, controls, ready) {
        onDispose {
            if (controls.result == GuardResult.Stopped) {
                stoppedHere = null
                feedback.endStop()
            }
        }
    }

    val revoked = controls.result == GuardResult.Revoked
    val permission = cameraPermissionAction(access, recovering = revoked)
    val actions = LiveActions(!controls.guarded && controls.result == null, permission) {
        guard.currentLive(controls) && foreground()
    }
    val settings = { if (actions.allowed()) { viewModel.leaveLive(); onOpenSettings() } }
    val describe = onOpenDescribe?.let { open ->
        { if (actions.allowed()) { viewModel.leaveLive(); open() } }
    }
    val toggle = {
        if (actions.allowed()) {
            when {
                controls.run != null -> viewModel.stopRun(controls, timeout)
                permission != null -> if (granted()) permissionEpoch++ else permission.onClick()
                granted() -> viewModel.requestStart(controls)
                else -> permissionEpoch++
            }
        }
    }
    val liveToggle = { if (actions.enabled) toggle() }
    val liveSettings = { if (actions.enabled) settings() }
    val liveDescribe = describe?.let { open -> { if (actions.enabled) open() } }
    val replay = { if (actions.enabled && actions.allowed()) viewModel.replayLastGuidance() }
    val overlay: (SceneOverlayMode) -> Unit = { if (actions.enabled && actions.allowed()) viewModel.setOverlayMode(it) }

    Box(modifier.fillMaxSize().guardTail(guard)) {
        LiveUnderlay(actions) {
            LiveContent(
                state = state,
                compactHeight = compactHeight,
                entryFocus = entryFocus,
                onEnter = if (canEnter) ({ activate(GuardAction.Enter) }) else null,
                onToggleClick = liveToggle,
                startButtonFocus = startButtonFocus,
                onOpenSettings = liveSettings,
                onOpenDescribe = liveDescribe,
                onReplay = replay,
                onOverlayModeChange = overlay,
                modifier = Modifier.safeDrawingPadding(),
            )
        }
        if (controls.guarded) {
            GuardPanel(controls, state, ready, { action -> activate(action) }, headingFocus)
        } else if (controls.result != null) {
            GuardStandby(
                checkNotNull(controls.result), state.isLoading, toggle, headingFocus,
                startButtonFocus, settings, describe, permission?.label,
            )
        }
    }
}

@Composable
internal fun GuidanceScreenAwake(running: Boolean) {
    if (!running) return
    val window = LocalActivity.current?.window ?: return
    LifecycleStartEffect(window) {
        // A View's keepScreenOn request can stick in the window flags across a resume.
        // Set and clear the window flag directly, leaving any existing host request alone.
        val addedByGuidance = window.attributes.flags and FLAG_KEEP_SCREEN_ON == 0
        if (addedByGuidance) window.addFlags(FLAG_KEEP_SCREEN_ON)
        onStopOrDispose {
            if (addedByGuidance) window.clearFlags(FLAG_KEEP_SCREEN_ON)
        }
    }
}

internal class LiveActions(
    val enabled: Boolean,
    val permission: CameraPermissionAction? = null,
    val allowed: () -> Boolean,
)
internal val LocalLiveActions = compositionLocalOf { LiveActions(true) { true } }

@Composable
internal fun LiveUnderlay(actions: LiveActions, content: @Composable () -> Unit) {
    val blocked = !actions.enabled
    val isolation = if (!blocked) Modifier else Modifier
        .clearAndSetSemantics { hideFromAccessibility() }
        .onPreviewKeyEvent { true }
        .focusProperties { canFocus = false; onEnter = { cancelFocusChange() } }
        .focusGroup()
    Box(Modifier.fillMaxSize().then(isolation)) {
        CompositionLocalProvider(LocalLiveActions provides actions, content = content)
        // A sibling blocks hit testing even in margins the overlay itself doesn't handle.
        if (blocked) Box(Modifier.matchParentSize().pointerInput(Unit) {
            awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
        })
    }
}

@Composable
internal fun LiveContent(
    state: SceneAnalysisUiState,
    compactHeight: Boolean,
    entryFocus: FocusRequester,
    onEnter: (() -> Unit)?,
    onToggleClick: () -> Unit,
    startButtonFocus: FocusRequester,
    onOpenSettings: () -> Unit,
    onOpenDescribe: (() -> Unit)?,
    onReplay: () -> Unit,
    onOverlayModeChange: (SceneOverlayMode) -> Unit,
    modifier: Modifier = Modifier,
    marker: @Composable () -> Unit = { FieldCaptureMarkerButton(Modifier.fillMaxWidth()) },
    preview: @Composable () -> Unit = {
        CaptureView(
            overlayRotationDegrees = rememberOverlayRotationDegrees(),
            segMask = state.segMask,
            overlayMode = state.overlayMode,
            obstacleDetections = state.obstacleDetections,
            frameDisplayWidth = state.frameDisplayWidth,
            frameDisplayHeight = state.frameDisplayHeight,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
    },
) {
    Column(modifier.fillMaxSize()) {
        if (onEnter != null) {
            GuardEntry(state.isScreenReaderActive, entryFocus, enter = onEnter)
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // Use the actual pane width. A short, narrow split window still needs one column.
            val twoPane = maxWidth >= 600.dp || (compactHeight && maxWidth >= 480.dp)
            val gap = if (maxHeight < 360.dp) SailensDimens.spaceXs else SailensDimens.spaceSm
            // Allow wrapped labels to grow with the system font while reserving the rest
            // of the window for the status, diagnostics and start/stop action.
            val textScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val headerLimit = (maxHeight / 3).coerceIn(SailensDimens.minTouchTarget, 112.dp * textScale)
            val header = @Composable {
                HomeTopBar(
                    modifier = Modifier.heightIn(max = headerLimit),
                    isRunning = state.isRunning,
                    isSpeechEnabled = state.isSpeechEnabled,
                    speechEngineState = state.speechEngineState,
                    isScreenReaderActive = state.isScreenReaderActive,
                    onOpenSettings = onOpenSettings,
                    onOpenDescribe = onOpenDescribe,
                )
            }
            val controls: @Composable ColumnScope.() -> Unit = {
                // Only the scene and diagnostics share leftover height. New pipeline rows
                // must never displace Settings, the status card or the stop action.
                if (state.showDiagnostics) {
                    DiagnosticsPanel(state, onOverlayModeChange, marker, Modifier.weight(1f).fillMaxWidth())
                } else if (twoPane) {
                    Spacer(Modifier.weight(1f))
                }
                GuidanceToggle(state, onToggleClick, startButtonFocus)
            }
            // Let both actions share the full screen width. A narrow control pane can also
            // force the voice status below the header when text is enlarged.
            val headerAbove = !twoPane || onOpenDescribe != null || maxWidth < 600.dp * textScale
            Column(
                Modifier.fillMaxSize().padding(horizontal = SailensDimens.screenPadding, vertical = gap),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                if (headerAbove) header()
                Row(
                    Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(SailensDimens.spaceLg),
                ) {
                    val pane = Modifier.weight(1f).fillMaxHeight()
                    // Keep the camera at one composition site even when a resize moves the controls.
                    Column(pane, verticalArrangement = Arrangement.spacedBy(gap)) {
                        ScenePane(state, onReplay, preview, compactHeight, Modifier.weight(2f).fillMaxWidth())
                        if (!twoPane) controls()
                    }
                    if (twoPane) {
                        Column(pane, verticalArrangement = Arrangement.spacedBy(gap)) {
                            if (!headerAbove) header()
                            controls()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScenePane(
    state: SceneAnalysisUiState,
    onReplay: () -> Unit,
    preview: @Composable () -> Unit,
    compactHeight: Boolean,
    modifier: Modifier,
) {
    BoxWithConstraints(modifier) {
        val gap = SailensDimens.spaceSm
        val available = (maxHeight - gap).coerceAtLeast(0.dp)
        // A full-width aspectRatio can exceed a short parent's constraints. Fit both axes
        // before measuring the shared camera/overlay viewport and reserve the status first.
        val previewHeight = minOf(
            maxWidth * 9 / 16,
            if (compactHeight) 240.dp else 260.dp,
            available / 2,
            (available - SailensDimens.minTouchTarget).coerceAtLeast(0.dp),
        )
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            Surface(
                modifier = Modifier.size(previewHeight * 16 / 9, previewHeight).clipToBounds(),
                shape = MaterialTheme.shapes.medium,
                color = Color.Black,
                tonalElevation = 1.dp,
                border = BorderStroke(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.48f),
                ),
                content = preview,
            )
            PrimaryStatusView(
                state = state,
                onReplay = onReplay,
                modifier = Modifier.fillMaxWidth().weight(1f),
                compactHeight = compactHeight,
                showLabel = available - previewHeight >= 160.dp * LocalDensity.current.fontScale,
            )
        }
    }
}

@Composable
internal fun HomeTopBar(
    modifier: Modifier,
    isRunning: Boolean,
    isSpeechEnabled: Boolean,
    speechEngineState: SpeechEngineState,
    isScreenReaderActive: Boolean,
    onOpenSettings: () -> Unit,
    onOpenDescribe: (() -> Unit)? = null,
) {
    val runningLabel = stringResource(
        if (isRunning) R.string.status_preview_live else R.string.status_preview_idle
    )
    val speechLabel = stringResource(
        when {
            !isSpeechEnabled -> R.string.status_speech_off
            // 屏幕阅读器接管播报时自带引擎本就不启动，不该显示成"语音启动中"。
            isScreenReaderActive -> R.string.status_speech_screen_reader
            speechEngineState == SpeechEngineState.UNAVAILABLE -> R.string.status_speech_unavailable
            speechEngineState == SpeechEngineState.READY -> R.string.status_speech_ready
            else -> R.string.status_speech_initializing
        }
    )

    Column(
        modifier = modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(SailensDimens.spaceXs),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = SailensDimens.minTouchTarget),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Measure Settings first. A long Describe label can wrap in the remaining space.
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.title_sailens),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
                if (onOpenDescribe != null) {
                    TextButton(
                        enabled = LocalLiveActions.current.enabled,
                        onClick = onOpenDescribe,
                        modifier = Modifier.heightIn(min = SailensDimens.minTouchTargetCompact),
                    ) {
                        Text(
                            text = stringResource(R.string.btn_open_describe),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
            TextButton(
                enabled = LocalLiveActions.current.enabled,
                onClick = onOpenSettings,
                modifier = Modifier.heightIn(min = SailensDimens.minTouchTargetCompact),
            ) {
                Text(
                    text = stringResource(R.string.btn_settings),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }

        Row(
            modifier = Modifier.semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(SailensDimens.spaceSm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HeaderStatusText(text = runningLabel, highlighted = isRunning)
            Text(
                text = "·",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HeaderStatusText(
                text = speechLabel,
                highlighted = isSpeechEnabled &&
                    (isScreenReaderActive || speechEngineState == SpeechEngineState.READY),
            )
        }
    }
}

@Composable
private fun HeaderStatusText(
    text: String,
    highlighted: Boolean,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.labelLarge,
        color = if (highlighted) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    )
}

@Composable
internal fun statusHeadline(headline: StatusTitle): String {
    val context = LocalContext.current
    val textResolver = remember(context) { SceneEventTextResolver(context) }
    return when (headline) {
        StatusTitle.Error -> stringResource(R.string.status_error_title)
        StatusTitle.Interrupted -> stringResource(R.string.status_interrupted_title)
        StatusTitle.SpeechUnavailable -> stringResource(R.string.status_speech_unavailable_title)
        StatusTitle.Starting -> stringResource(R.string.status_starting_title)
        StatusTitle.Idle -> stringResource(R.string.status_idle_title)
        // The sentence spoken for the stop, word for word: the same renderer as speech.
        is StatusTitle.HeldFault -> textResolver.resolve(SceneEventText(messageKey = headline.messageKey))
        StatusTitle.HeldStall -> stringResource(R.string.notice_guidance_stalled)
        StatusTitle.HeldStaleFrame -> stringResource(R.string.status_stale_camera_frame)
        StatusTitle.Confirming -> stringResource(R.string.status_hold_confirming_title)
        // The sentence its notice is spoken with, word for word: the same renderer as speech.
        is StatusTitle.Paused -> textResolver.resolve(SceneEventText(messageKey = headline.messageKey))
        is StatusTitle.Event -> textResolver.resolve(headline.event.toSceneEventText())
        StatusTitle.Clear -> stringResource(R.string.status_clear_title)
    }
}

@Composable
internal fun PrimaryStatusView(
    state: SceneAnalysisUiState,
    onReplay: () -> Unit,
    modifier: Modifier = Modifier,
    compactHeight: Boolean = false,
    showLabel: Boolean = true,
) {
    val enabled = LocalLiveActions.current.enabled
    val canReplay = state.lastAnnouncedEvent != null && enabled
    val content = state.statusCardContent()
    val title = statusHeadline(content.title)
    val detail = stringResource(
        when (content.detail) {
            StatusDetail.ERROR -> R.string.error_analysis_start_failed
            StatusDetail.INTERRUPTED -> R.string.status_interrupted_detail
            StatusDetail.SPEECH_UNAVAILABLE -> R.string.status_speech_unavailable_detail
            StatusDetail.STARTING -> R.string.status_starting_detail
            StatusDetail.IDLE -> R.string.status_idle_detail
            StatusDetail.HOLD_STOPPING -> R.string.status_hold_stopping_detail
            StatusDetail.HOLD_RECOVERING -> R.string.status_hold_recovering_detail
            StatusDetail.PATH_PAUSED -> R.string.status_path_paused_detail
            StatusDetail.GUIDANCE -> R.string.status_guidance_detail
            StatusDetail.CLEAR -> R.string.status_clear_detail
        }
    )
    val label = stringResource(
        when (content.label) {
            StatusLabel.ERROR -> R.string.status_label_error
            StatusLabel.STARTING -> R.string.status_label_starting
            StatusLabel.STANDBY -> R.string.status_label_standby
            StatusLabel.PAUSED -> R.string.status_label_paused
            StatusLabel.PATH_PAUSED -> R.string.status_label_path_paused
            StatusLabel.LATEST_GUIDANCE -> R.string.status_label_latest_guidance
            StatusLabel.MONITORING -> R.string.status_label_monitoring
        }
    )
    val isAlert = content.alert
    val containerColor = when {
        isAlert -> MaterialTheme.colorScheme.errorContainer
        state.isRunning -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = when {
        isAlert -> MaterialTheme.colorScheme.onErrorContainer
        state.isRunning -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val showDetail = content.showsDetail(compactHeight)
    val holdFirst = compactHeight && showDetail && content.title == StatusTitle.SpeechUnavailable
    val headline = if (holdFirst) detail else title
    val supportingText = if (holdFirst) title else detail
    val spokenDescription = when {
        holdFirst -> "$label. $detail $title"
        showDetail -> "$label. $title. $detail"
        else -> "$label. $title"
    }

    // 这里刻意**不挂 liveRegion**。挂上会让每条提示被念两遍：一遍走播报通道，一遍由
    // TalkBack 朗读变化的 live region，两者还不同步。自动播报统一由 ViewModel 决定走哪条通道
    // （见 ScreenReaderAnnouncer）；contentDescription 保留，供用户手动浏览到这张卡片时朗读。
    //
    // 整张卡片可点击 = 重播上一条提示。选它当重播入口是因为它是屏幕上最大的一块区域
    // （portrait 下占满剩余空间），走路时不需要任何视觉定位就能戳中；同时挂了自定义无障碍
    // 动作，TalkBack 用户可以从局部菜单直接触发，不必先把焦点移过来。
    val replayLabel = stringResource(R.string.action_replay_last_guidance)
    Surface(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = spokenDescription
            if (enabled) customActions = listOf(
                CustomAccessibilityAction(replayLabel) {
                    onReplay()
                    true
                }
            )
        },
        onClick = onReplay,
        enabled = canReplay,
        color = containerColor,
        contentColor = contentColor,
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 2.dp,
    ) {
        // Key only the scroll position, not the replay target or focus. Event timestamps change between frames.
        val scrollState = key(title.takeIf { isAlert }, state.promptHold) { rememberScrollState() }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = SailensDimens.cardPadding, vertical = 4.dp)
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!compactHeight && showLabel) {
                GuidanceStatusLabel(text = label, contentColor = contentColor)
                Spacer(modifier = Modifier.height(SailensDimens.spaceMd))
            }
            Text(
                text = headline,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            if (showDetail) {
                Spacer(modifier = Modifier.height(SailensDimens.spaceSm))
                Text(
                    text = supportingText,
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun GuidanceStatusLabel(
    text: String,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        color = contentColor.copy(alpha = 0.14f),
        contentColor = contentColor,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(
                horizontal = SailensDimens.spaceMd,
                vertical = SailensDimens.spaceSm,
            ),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun CaptureView(
    /** Clockwise turn from analysis-frame coordinates to the preview's; see [overlayRotationDegrees]. */
    overlayRotationDegrees: Int,
    segMask: android.graphics.Bitmap?,
    overlayMode: SceneOverlayMode,
    obstacleDetections: List<ObstacleDetection>,
    frameDisplayWidth: Int?,
    frameDisplayHeight: Int?,
    contentScale: ContentScale,
    modifier: Modifier = Modifier,
) {
    // Hoisted out of the Canvas draw lambdas: these are constant, so allocating a Paint per overlay
    // redraw (every frame while a box/mask overlay is active) was pure GC churn.
    val labelPaint = remember { createOverlayLabelPaint() }
    val backgroundPaint = remember { createOverlayLabelBackgroundPaint() }
    Box(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        if (LocalLiveActions.current.permission == null) {
            CameraPreview(modifier = Modifier.fillMaxSize(), contentScale = contentScale)
        }
        AnalysisOverlayFrame(rotationDegrees = overlayRotationDegrees) {
            if (segMask != null) {
                Image(
                    bitmap = segMask.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .clearAndSetSemantics {},
                    contentScale = contentScale,
                    alpha = 0.6f,
                )
            }
            if (overlayMode == SceneOverlayMode.DETECTION_BOXES && obstacleDetections.isNotEmpty()) {
                Canvas(modifier = Modifier.fillMaxSize().clearAndSetSemantics {}) {
                    val transform = ViewContentTransform.from(
                        containerSize = size,
                        sourceWidth = frameDisplayWidth,
                        sourceHeight = frameDisplayHeight,
                        contentScale = contentScale,
                    )
                    obstacleDetections.forEach { detection ->
                        drawOverlayBox(
                            transform = transform,
                            boundingBox = detection.boundingBox,
                            color = detection.category.overlayColor(),
                            label = detection.overlayLabel(),
                            labelPaint = labelPaint,
                            backgroundPaint = backgroundPaint,
                        )
                    }
                }
            }
        }
    }
}

/**
 * The analysis-frame overlays (mask, boxes) laid out in analysis coordinates and turned onto the
 * preview. For a quarter turn the frame is laid out with the container's sides swapped, so after
 * turning it covers the container exactly and the overlay's content scaling matches the preview's.
 */
@Composable
private fun AnalysisOverlayFrame(
    rotationDegrees: Int,
    content: @Composable BoxScope.() -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val quarterTurn = rotationDegrees % 180 != 0
        Box(
            modifier = Modifier
                .requiredSize(
                    width = if (quarterTurn) maxHeight else maxWidth,
                    height = if (quarterTurn) maxWidth else maxHeight,
                )
                .graphicsLayer { rotationZ = rotationDegrees.toFloat() },
            contentAlignment = Alignment.Center,
            content = content,
        )
    }
}

/** See [overlayRotationDegrees]: analysis orientation from the camera, display orientation from the window. */
@Composable
private fun rememberOverlayRotationDegrees(
    cameraViewModel: CameraViewModel = koinViewModel(),
): Int {
    val analysisRotation by cameraViewModel.analysisTargetRotation.collectAsStateWithLifecycle()
    // Reading the configuration recomposes this when the display rotates.
    LocalConfiguration.current
    val displayRotation = LocalView.current.display?.rotation ?: Surface.ROTATION_0
    return overlayRotationDegrees(analysisRotation, displayRotation)
}

@Composable
private fun GuidanceToggle(
    state: SceneAnalysisUiState,
    onToggleClick: () -> Unit,
    startButtonFocus: FocusRequester,
) {
    val enabled = LocalLiveActions.current.enabled
    PrimaryActionButton(
        text = stringResource(
            if (state.isRunning) R.string.btn_stop_guidance
            else LocalLiveActions.current.permission?.label ?: R.string.btn_start_guidance
        ),
        onClick = onToggleClick,
        enabled = enabled,
        loading = state.isLoading,
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(startButtonFocus)
            // Closing the feedback dialog can return focus in touch mode too.
            .focusProperties { canFocus = !state.isLoading && enabled },
    )
}

@Composable
private fun DiagnosticsPanel(
    state: SceneAnalysisUiState,
    onOverlayModeChange: (SceneOverlayMode) -> Unit,
    marker: @Composable () -> Unit,
    modifier: Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 1.dp,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.56f),
        ),
    ) {
        val scrollState = rememberScrollState()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = SailensDimens.cardPadding, vertical = 4.dp)
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(SailensDimens.spaceSm),
        ) {
            marker()
            HomePanelSectionTitle(text = stringResource(R.string.label_overlay_mode))
            val selectableOverlayModes =
                listOf(SceneOverlayMode.OFF) + SceneOverlayMode.entries.filter { mode ->
                    mode != SceneOverlayMode.OFF && mode in state.enabledOverlayModes
                }
            if (selectableOverlayModes.size > 1) {
                OverlayModeChips(
                    modes = selectableOverlayModes,
                    selectedMode = state.overlayMode,
                    onOverlayModeChange = onOverlayModeChange,
                )
            }
            Text(
                text = stringResource(
                    R.string.label_current_overlay_mode,
                    stringResource(state.overlayMode.labelResId()),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HomePanelDivider()
            HomePanelSectionTitle(text = stringResource(R.string.label_live_pipeline))
            state.latestSceneDebugInfo?.let { debugInfo ->
                SceneDebugInfoView(
                    debugInfo = debugInfo,
                    maskSourceAgeMs = state.maskSourceAgeMs,
                    safetyState = state.safetyState,
                    promptHold = state.promptHold,
                    modifier = Modifier.fillMaxWidth(),
                )
            } ?: run {
                SafetyStateLine(state.safetyState, state.promptHold, modifier = Modifier.fillMaxWidth())
                Text(
                    text = stringResource(R.string.msg_no_live_pipeline_debug),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun HomePanelDivider(
    modifier: Modifier = Modifier,
) {
    HorizontalDivider(
        modifier = modifier.padding(vertical = SailensDimens.spaceXs),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.64f),
    )
}

@Composable
private fun HomePanelSectionTitle(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        modifier = modifier.semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
internal fun OverlayModeChips(
    modes: List<SceneOverlayMode>,
    selectedMode: SceneOverlayMode,
    onOverlayModeChange: (SceneOverlayMode) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(SailensDimens.spaceSm)) {
        modes.forEach { mode ->
            FilterChip(
                enabled = LocalLiveActions.current.enabled,
                selected = mode == selectedMode,
                onClick = { onOverlayModeChange(mode) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = SailensDimens.minTouchTargetCompact),
                label = {
                    Text(
                        text = stringResource(mode.labelResId()),
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelLarge,
                    )
                },
            )
        }
    }
}

private fun ObstacleCategory.overlayColor(): Color {
    return when (this) {
        ObstacleCategory.PERSON -> Color(0xFFFF5252)
        ObstacleCategory.VEHICLE -> Color(0xFF42A5F5)
        ObstacleCategory.BICYCLE -> Color(0xFFFFCA28)
        ObstacleCategory.STATIC_OBSTACLE -> Color(0xFFAB47BC)
        ObstacleCategory.UNKNOWN -> Color.White
    }
}

private fun SceneOverlayMode.labelResId(): Int {
    return when (this) {
        SceneOverlayMode.OFF -> R.string.btn_overlay_off
        SceneOverlayMode.PASSABLE_AREA_MASK -> R.string.btn_overlay_passable_area_mask
        SceneOverlayMode.SEMANTIC_CLASS_MASK -> R.string.btn_overlay_semantic_class_mask
        SceneOverlayMode.DETECTION_BOXES -> R.string.btn_overlay_detection_boxes
        SceneOverlayMode.GROUND_GEOMETRY -> R.string.btn_overlay_ground_geometry
    }
}

private fun ObstacleDetection.overlayLabel(): String {
    val label = className.ifBlank { category.name }
    return "$label ${(confidence * 100).toInt()}%"
}

private fun createOverlayLabelPaint(): Paint {
    return Paint().apply {
        color = android.graphics.Color.WHITE
        textSize = 32f
        isAntiAlias = true
        style = Paint.Style.FILL
    }
}

private fun createOverlayLabelBackgroundPaint(): Paint {
    return Paint().apply {
        color = android.graphics.Color.argb(180, 0, 0, 0)
        style = Paint.Style.FILL
    }
}

private fun DrawScope.drawOverlayBox(
    transform: ViewContentTransform,
    boundingBox: NormalizedRect,
    color: Color,
    label: String,
    labelPaint: Paint,
    backgroundPaint: Paint,
) {
    val left = transform.offsetX + boundingBox.x * transform.sourceWidth * transform.scale
    val top = transform.offsetY + boundingBox.y * transform.sourceHeight * transform.scale
    val width = boundingBox.width * transform.sourceWidth * transform.scale
    val height = boundingBox.height * transform.sourceHeight * transform.scale

    if (width <= 0f || height <= 0f) return

    drawRect(
        color = color,
        topLeft = Offset(left, top),
        size = Size(width, height),
        style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
    )

    val labelLeft = left.coerceIn(0f, size.width)
    val textWidth = labelPaint.measureText(label)
    val labelRight = (labelLeft + textWidth + 18f).coerceAtMost(size.width)
    if (labelRight <= labelLeft) return

    drawContext.canvas.nativeCanvas.apply {
        val labelTop = (top - 38f).coerceAtLeast(0f)
        val labelBottom = (top - 4f).coerceAtLeast(30f).coerceAtMost(size.height)
        drawRoundRect(labelLeft, labelTop, labelRight, labelBottom, 10f, 10f, backgroundPaint)
        drawText(label, labelLeft + 8f, (top - 12f).coerceAtLeast(24f), labelPaint)
    }
}

private data class ViewContentTransform(
    val sourceWidth: Float,
    val sourceHeight: Float,
    val scale: Float,
    val offsetX: Float,
    val offsetY: Float,
) {
    companion object {
        fun from(
            containerSize: Size,
            sourceWidth: Int?,
            sourceHeight: Int?,
            contentScale: ContentScale,
        ): ViewContentTransform {
            val safeSourceWidth = sourceWidth?.takeIf { it > 0 }?.toFloat() ?: containerSize.width
            val safeSourceHeight = sourceHeight?.takeIf { it > 0 }?.toFloat() ?: containerSize.height
            val scaleX = containerSize.width / safeSourceWidth
            val scaleY = containerSize.height / safeSourceHeight
            val scale = when (contentScale) {
                ContentScale.Fit -> minOf(scaleX, scaleY)
                ContentScale.FillHeight -> scaleY
                ContentScale.FillWidth -> scaleX
                ContentScale.Crop -> maxOf(scaleX, scaleY)
                else -> minOf(scaleX, scaleY)
            }
            val drawnWidth = safeSourceWidth * scale
            val drawnHeight = safeSourceHeight * scale
            return ViewContentTransform(
                sourceWidth = safeSourceWidth,
                sourceHeight = safeSourceHeight,
                scale = scale,
                offsetX = (containerSize.width - drawnWidth) / 2f,
                offsetY = (containerSize.height - drawnHeight) / 2f,
            )
        }
    }
}
