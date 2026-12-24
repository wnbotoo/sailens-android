package com.sailens.shell.guidance.screen

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sailens.output.SpeechEngineState
import com.sailens.shell.R
import com.sailens.shell.design.components.PrimaryActionButton
import com.sailens.shell.guidance.safety.GuidanceSafetyState

private val warning = Color(0xFFFFAB91)

/** No clickable/combinedClickable here. A semantic or keyboard activation need not hold. */
@Composable
internal fun GuardButton(
    action: GuardAction,
    reader: Boolean,
    targets: GuardTargets,
    enabled: Boolean,
    activate: () -> Unit,
    modifier: Modifier = Modifier,
    practiceStatus: String? = null,
) {
    val stop = action == GuardAction.Stop
    val enter = action == GuardAction.Enter
    val ink = if (stop) Color.Black else Color.White
    val shape = RoundedCornerShape(12.dp)
    val label = stringResource(when {
        enter -> R.string.guard_enter
        stop -> if (reader) R.string.btn_stop_guidance else R.string.guard_hold_stop
        else -> if (reader) R.string.guard_unlock else R.string.guard_hold_unlock
    })
    var focused by remember { mutableStateOf(false) }
    var pressed by remember(enabled) { mutableStateOf(false) }
    val progress = targets.progress?.takeIf { it.first == action }?.second
    Box(
        modifier.fillMaxWidth()
            .onGloballyPositioned {
                if (enabled) targets.bounds[action] = it.boundsInRoot() else targets.bounds.remove(action)
            }
            .background(if (stop) warning else Color.Black, shape)
            .border(if (focused) 5.dp else 2.dp, if (focused) Color.Cyan else Color.White, shape)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                if (practiceStatus != null) stateDescription = practiceStatus
                traversalIndex = if (stop) 1f else 2f
                if (enabled) onClick { activate(); true } else disabled()
            }
            .onFocusChanged { focused = it.isFocused; if (!focused) pressed = false }
            .onKeyEvent {
                if (!enabled || it.key !in listOf(Key.Enter, Key.NumPadEnter, Key.DirectionCenter, Key.Spacebar)) false
                else {
                    if (it.type == KeyEventType.KeyDown) pressed = true
                    if (it.type == KeyEventType.KeyUp && pressed) {
                        pressed = false
                        activate()
                    }
                    true
                }
            }
            .focusProperties { canFocus = enabled }.focusable(enabled),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Canvas(Modifier.size(26.dp)) {
                val u = size.width / 26
                if (stop) drawRect(ink, Offset(3*u, 3*u), Size(20*u, 20*u))
                else {
                    drawArc(ink, 180f, 180f, false, Offset(7*u, 2*u), Size(12*u, 14*u), style = Stroke(3*u))
                    drawLine(ink, Offset(7*u, 8*u), Offset(7*u, 13*u), 3*u)
                    if (enter) drawLine(ink, Offset(19*u, 8*u), Offset(19*u, 13*u), 3*u)
                    drawRect(ink, Offset(3*u, 12*u), Size(20*u, 13*u))
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                BasicText(
                    label,
                    if (practiceStatus == null) Modifier else Modifier.weight(1f, fill = false),
                    style = TextStyle(color = ink, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
                    autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 20.sp),
                )
                if (practiceStatus != null) {
                    BasicText(
                        practiceStatus, Modifier.weight(1f, fill = false).clearAndSetSemantics {},
                        style = TextStyle(color = ink, textAlign = TextAlign.Center),
                        autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 16.sp),
                    )
                }
            }
        }
        if (progress != null) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp).fillMaxWidth()
                    .clearAndSetSemantics {},
                color = ink, trackColor = ink.copy(alpha = 0.3f),
            )
        }
    }
}

@Composable
internal fun GuardEntry(
    reader: Boolean,
    focus: FocusRequester,
    clock: () -> Long = android.os.SystemClock::uptimeMillis,
    enter: () -> Unit,
) {
    val targets = remember { GuardTargets() }
    val enabled = LocalLiveActions.current.enabled
    val activate by rememberUpdatedState(enter)
    GuardButton(
        GuardAction.Enter, reader, targets, enabled, enter,
        Modifier.padding(horizontal = 24.dp).heightIn(min = 48.dp, max = 68.dp)
            .focusRequester(focus)
            .onGloballyPositioned { targets.origin = it.positionInRoot() }
            .guardPresses(targets, enabled, reader, LocalViewConfiguration.current.longPressTimeoutMillis, clock) { activate() },
    )
}

@Composable
internal fun GuardPanel(
    controls: LiveControls,
    state: SceneAnalysisUiState,
    interactive: Boolean,
    activate: (GuardAction) -> Unit,
    headingFocus: FocusRequester,
    clock: () -> Long = android.os.SystemClock::uptimeMillis,
) = key(controls) {
    // A return invalidates pending presses and retained button callbacks together. Function
    // references that capture different controls can still compare equal in rememberUpdatedState.
    BackHandler(enabled = interactive) { activate(GuardAction.Unlock) }
    val targets = remember { GuardTargets() }
    val reader = state.isScreenReaderActive
    val onAction by rememberUpdatedState(activate)
    val pane = stringResource(R.string.guard_name)
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color.Black)
            .onGloballyPositioned { targets.origin = it.positionInRoot() }
            .guardPresses(targets, interactive, reader, LocalViewConfiguration.current.longPressTimeoutMillis, clock) {
                onAction(it)
            }
            .semantics { isTraversalGroup = true; paneTitle = pane }
            .safeDrawingPadding(),
    ) {
        val bottom = (maxHeight / 4).coerceIn(80.dp, 136.dp).coerceAtMost(maxHeight)
        val top = (maxHeight / 4).coerceIn(64.dp, 120.dp).coerceAtMost(maxHeight - bottom)
        val space = ((maxHeight - top - bottom - 80.dp) / 8).coerceIn(0.dp, 24.dp)
        Column(
            Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = space),
            verticalArrangement = Arrangement.spacedBy(space),
        ) {
            GuardButton(GuardAction.Unlock, reader, targets, interactive, { activate(GuardAction.Unlock) }, Modifier.height(top))
            GuardDetails(controls, state, headingFocus, Modifier.weight(1f).fillMaxWidth())
            GuardButton(GuardAction.Stop, reader, targets, interactive, { activate(GuardAction.Stop) }, Modifier.height(bottom))
        }
    }
}

@Composable
private fun GuardDetails(
    controls: LiveControls,
    state: SceneAnalysisUiState,
    headingFocus: FocusRequester,
    modifier: Modifier,
) {
    // Voice has its own line, so a lost speech engine cannot replace an instruction to stop.
    val content = state.statusCardContent(separateVoice = true)
    val ground = (state.safetyState as? GuidanceSafetyState.Degraded)?.perception?.isNotEmpty() == true
    val voice = when {
        !state.isSpeechEnabled -> R.string.status_speech_off
        state.isScreenReaderActive -> R.string.status_speech_screen_reader
        state.speechEngineState == SpeechEngineState.UNAVAILABLE -> R.string.guard_voice
        state.isSpeechReady -> R.string.status_speech_ready
        else -> R.string.status_speech_initializing
    }
    val summary = when (content.title) {
        StatusTitle.Confirming -> stringResource(R.string.guard_checking)
        is StatusTitle.Paused -> stringResource(R.string.guard_ground)
        else -> statusHeadline(content.title)
    }
    val scroll = key(summary.takeIf { content.alert }, state.promptHold, voice == R.string.guard_voice) {
        rememberScrollState()
    }
    Column(
        modifier.semantics { isTraversalGroup = false }.verticalScroll(scroll),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        // A wrapped guard heading can fill the viewport. Keep its focus and traversal order, but lead with the alert.
        if (content.alert) {
            Column(
                Modifier.semantics(mergeDescendants = true) { traversalIndex = 3f },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(summary, color = warning, fontWeight = FontWeight.Bold)
                if (content.detail == StatusDetail.HOLD_STOPPING) {
                    Text(stringResource(R.string.status_hold_stopping_detail), color = warning)
                }
            }
        }
        Text(
            stringResource(if (controls.returned) R.string.guard_still_on else R.string.guard_on),
            Modifier.focusRequester(headingFocus).focusProperties { canFocus = true }.focusable().semantics { heading(); traversalIndex = 0f },
            color = Color.White, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
        )
        Column(
            Modifier.semantics(mergeDescendants = true) { traversalIndex = 4f },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!content.alert) Text(summary, color = Color.White, fontWeight = FontWeight.Bold)
            if (ground && content.title is StatusTitle.Event) Text(stringResource(R.string.guard_ground), color = Color.White)
            Text(stringResource(voice), color = Color.White)
            Text(stringResource(R.string.guard_awake), color = Color.White)
            Text(stringResource(R.string.guard_back), color = Color.White)
        }
    }
}

/** No scroll container contains Start. Its bottom is above the full lower action area. */
@Composable
internal fun GuardStandby(
    result: GuardResult,
    loading: Boolean,
    onAction: () -> Unit,
    focus: FocusRequester,
    startFocus: FocusRequester,
    settings: () -> Unit,
    describe: (() -> Unit)?,
    permissionLabel: Int?,
) {
    val needsPermission = permissionLabel != null
    val title = stringResource(when {
        needsPermission -> R.string.permission_camera_title
        result == GuardResult.Failed -> R.string.notice_guidance_failed
        else -> R.string.guard_stopped
    })
    val detail = stringResource(when {
        needsPermission && result == GuardResult.Revoked -> R.string.guard_revoked
        needsPermission -> R.string.permission_camera_required
        result == GuardResult.Failed -> R.string.guard_failed
        else -> R.string.guard_restart
    })
    BoxWithConstraints(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
            .semantics { paneTitle = title; isTraversalGroup = true }.safeDrawingPadding(),
    ) {
        val bottom = (maxHeight / 4).coerceIn(80.dp, 136.dp)
        val space = ((maxHeight - bottom - (maxHeight / 4).coerceIn(64.dp, 120.dp) - 80.dp) / 8).coerceIn(0.dp, 24.dp)
        val above = (maxHeight - bottom - space).coerceAtLeast(0.dp)
        val height = (maxHeight / 4).coerceIn(48.dp, 84.dp).coerceAtMost(above)
        val startTop = ((maxHeight - height) / 2).coerceAtMost(above - height)
        Column(Modifier.fillMaxSize().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(
                Modifier.height(startTop).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    title,
                    Modifier.focusRequester(focus).focusProperties { canFocus = true }.focusable().semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                )
                Row {
                    TextButton(onClick = settings) { Text(stringResource(R.string.btn_settings)) }
                    if (describe != null) TextButton(onClick = describe) { Text(stringResource(R.string.btn_open_describe)) }
                }
            }
            key(permissionLabel) {
                PrimaryActionButton(
                    stringResource(permissionLabel ?: R.string.btn_start_guidance),
                    onAction,
                    Modifier.fillMaxWidth().height(height).focusRequester(startFocus),
                    loading = loading,
                )
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Text(
                    detail,
                    Modifier.verticalScroll(rememberScrollState()), textAlign = TextAlign.Center,
                )
            }
        }
    }
}
