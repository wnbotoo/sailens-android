package com.sailens.shell.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sailens.output.AccessibilityStatusProvider
import com.sailens.output.SpeechEngineState
import com.sailens.output.SpeechManager
import com.sailens.shell.R
import com.sailens.shell.device.TouchEffect
import com.sailens.shell.guidance.screen.*
import org.koin.compose.koinInject

@Composable
internal fun PracticeTouchGuard(speechEnabled: Boolean, close: () -> Unit) {
    val feedback: GuardFeedback = koinInject()
    val readerStatus: AccessibilityStatusProvider = koinInject()
    val speech: SpeechManager = koinInject()
    val reader by readerStatus.isScreenReaderActive.collectAsStateWithLifecycle()
    val idle by feedback.gate.available.collectAsStateWithLifecycle()
    val engine by speech.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val phase by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.guard_practice)) },
        confirmButton = {
            TextButton(onClick = close) { Text(stringResource(R.string.guidance_start_feedback_close)) }
        },
        text = {
            val view = LocalView.current
            val focused = LocalWindowInfo.current.isWindowFocused
            val enabled = idle && focused && phase == Lifecycle.State.RESUMED
            val owner = remember(enabled) { Any() }
            DisposableEffect(owner) {
                if (enabled) feedback.enterPractice(owner)
                onDispose { feedback.leavePractice(owner) }
            }
            val paired = remember(owner) { feedback.supported(view, true) }
            val confirm = remember(owner) { feedback.supported(view, false) }
            var missed by remember(owner) { mutableStateOf(false) }
            val instructions = stringResource(R.string.guard_instructions)
            val targets = remember(owner) { GuardTargets() }
            fun tryAction(action: GuardAction) {
                if (!enabled || !view.hasWindowFocus() || lifecycle.currentState != Lifecycle.State.RESUMED) return
                val effect = when (action) {
                    GuardAction.Enter -> TouchEffect.Rise
                    GuardAction.Unlock -> TouchEffect.Fall
                    GuardAction.Stop -> TouchEffect.Confirm
                }
                missed = !feedback.tryEffect(owner, view, effect)
            }
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(R.string.guard_practice_note))
                Text(stringResource(R.string.guard_description))
                Text(stringResource(R.string.guard_limits))
                Text(instructions)
                Text(stringResource(R.string.guard_reader))
                Button(
                    onClick = {
                        if (view.hasWindowFocus() && lifecycle.currentState == Lifecycle.State.RESUMED) {
                            feedback.listen(owner, instructions)
                        }
                    },
                    enabled = enabled && speechEnabled && !reader &&
                        engine == SpeechEngineState.READY && feedback.gate.maySpeak,
                ) { Text(stringResource(R.string.guard_listen)) }
                if (!idle) Text(stringResource(R.string.guard_idle_only))
                if (!paired || !confirm || missed) Text(stringResource(R.string.guard_unavailable))
                Text(stringResource(R.string.guard_no_feedback))
                Text(stringResource(R.string.guard_pair))
                Column(
                    Modifier.onGloballyPositioned { targets.origin = it.positionInRoot() }
                        .guardPresses(targets, enabled, reader, LocalViewConfiguration.current.longPressTimeoutMillis, activate = ::tryAction),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    for (action in GuardAction.entries) {
                        val stop = action == GuardAction.Stop
                        if (stop) Text(stringResource(R.string.guard_confirm))
                        GuardButton(
                            action, reader, targets, enabled && (if (stop) confirm else paired),
                            { tryAction(action) }, Modifier.height(if (stop) 96.dp else 80.dp),
                        )
                    }
                }
            }
        },
    )
}
