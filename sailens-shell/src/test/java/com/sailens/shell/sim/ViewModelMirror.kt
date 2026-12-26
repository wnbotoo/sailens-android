package com.sailens.shell.sim

import com.sailens.core.frame.ImageFrame
import com.sailens.core.log.LogService
import com.sailens.guidance.config.DetFirstConfig
import com.sailens.guidance.delivery.GuidanceOutputSettings
import com.sailens.guidance.delivery.VisionFaultAlerts
import com.sailens.guidance.model.common.EventPriority
import com.sailens.guidance.model.scene.SceneEvent
import com.sailens.guidance.model.scene.SceneResult
import com.sailens.guidance.safety.FrameFreshness
import com.sailens.guidance.safety.isStaleAt
import com.sailens.guidance.processor.decision.SpeechRanks
import com.sailens.guidance.processor.decision.SpeechScale
import com.sailens.output.Announcement
import com.sailens.output.SpeechEngineState
import com.sailens.shell.device.GuidanceHaptic
import com.sailens.shell.device.GuidanceNotice
import com.sailens.shell.device.SceneEventText
import com.sailens.shell.device.SharedEngineOwner
import com.sailens.shell.device.toSceneEventText
import com.sailens.shell.guidance.safety.GuidanceSystemAlerts
import com.sailens.shell.guidance.safety.OutputFacts
import com.sailens.shell.guidance.screen.GuidanceOutputWiring
import com.sailens.shell.guidance.screen.GuidanceRunSequencer
import com.sailens.shell.guidance.screen.GuidanceStallDetector
import com.sailens.shell.guidance.screen.GuidanceToggleAction
import com.sailens.shell.guidance.screen.SceneAnalysisUiState
import com.sailens.shell.guidance.screen.flowStarted
import com.sailens.shell.guidance.screen.guidanceToggleAction
import com.sailens.shell.guidance.screen.GuardResult
import com.sailens.shell.guidance.screen.LiveControls
import com.sailens.shell.guidance.screen.PracticeGate
import com.sailens.shell.guidance.screen.PracticeOwner
import com.sailens.shell.guidance.screen.TouchGuardSession
import com.sailens.shell.guidance.screen.startRequested
import com.sailens.shell.guidance.screen.stopped
import com.sailens.shell.guidance.screen.toTrace
import com.sailens.shell.guidance.screen.withHoldBegun
import com.sailens.shell.guidance.screen.withResultEvents
import com.sailens.shell.guidance.settings.GuidanceFeedbackSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import com.sailens.shell.safetynotice.SAFETY_NOTICE_VERSION
import com.sailens.shell.safetynotice.SafetyNoticeGate
import com.sailens.shell.safetynotice.SafetyNoticeStore
import com.sailens.guidance.world.LocalWorldOwner
import com.sailens.guidance.world.LocalWorldRun
import com.sailens.shell.guidance.screen.observeResult
import com.sailens.shell.guidance.screen.observeSafety
import kotlinx.coroutines.flow.onCompletion

private const val TAG = "SceneAnalysisViewModel"

/** `StartSceneAnalysisUseCase.invoke`, as the view model calls it. */
internal typealias AnalysisPipeline = suspend (
    frames: Flow<ImageFrame>,
    releaseFrame: (ImageFrame) -> Unit,
    semanticMaskSnapshot: () -> Boolean,
    depthFrames: ((minIntervalMs: Long) -> Flow<ImageFrame>)?,
    localWorldRun: LocalWorldRun?,
) -> Flow<SceneResult>

/**
 * `SceneAnalysisViewModel`, mirrored: its forwarding, entry by entry, onto the real system alerts, output wiring,
 * run sequencer, UI state and its three forwarding helpers, which the view model cannot be built without an Android
 * `Context` to reach. Every step names the line of `SceneAnalysisViewModel.kt` it mirrors. Kept in step with the
 * file by `SimulatorMirrorPinTest`; that the steps are the view model's, in its order, is `MirrorOrderTest`'s.
 *
 * Left out, because they only draw: the overlay (its collector, renders and the semantic-mask copy, which is never
 * asked for here) and the debug panel's info. The first-frame diagnostics log is left out too. The safety notice is
 * mirrored, with the real gate; unless a test gives it a store of its own, the person has confirmed it, so every start
 * goes ahead.
 *
 * What the mirror adds is observation only, never a call the view model makes: [observer] hears a run asked for and
 * its block beginning, each result arriving and handled, and each reset a stop asks for; the alerts' four ports onto
 * the UI state are recorded as they are written.
 *
 * The view model's own scope runs in [context], the session's one thread, as `viewModelScope` runs on the main
 * thread, and so does its release scope (`Dispatchers.IO` on a phone), so that a session is one ordered thread; the
 * models' release runs there too instead of in `withContext(Dispatchers.IO)`. A failure no coroutine catches goes to
 * [context]'s handler, as it would crash the app.
 *
 * @param seams how the real alerts and wiring built below are reached; a recorder in the mirror's own test.
 */
internal class ViewModelMirror(
    private val frames: (run: Int) -> Flow<ImageFrame>,
    /** The depth lane's own subscription, as `frameSource.frames(minIntervalMs)`. */
    private val depthFrames: (minIntervalMs: Long) -> Flow<ImageFrame>,
    private val analysis: AnalysisPipeline,
    private val resetProcessors: () -> Unit,
    private val releaseModels: suspend () -> Unit,
    private val description: DescriptionDevice,
    private val announceToScreenReader: (String) -> Unit,
    sharedEngineOwner: SharedEngineOwner,
    private val haptics: HapticDevice,
    private val speech: SpeechDevice,
    private val logger: LogService,
    private val record: SessionRecord,
    private val settings: StateFlow<GuidanceFeedbackSettings>,
    private val screenReaderActive: StateFlow<Boolean>,
    private val textResolver: (SceneEventText) -> String,
    private val announcements: (SceneEvent) -> Announcement,
    private val cooldown: CooldownReceipts,
    private val noticeText: (GuidanceNotice) -> String,
    private val detFirst: DetFirstConfig,
    private val clock: () -> Long,
    context: CoroutineContext,
    private val observer: MirrorObserver,
    seams: MirrorSeams,
    safetyNoticeStore: SafetyNoticeStore = ConfirmedSafetyNotice,
    private val hasVibrator: () -> Boolean = { true },
    private val cameraGranted: () -> Boolean = { true },
    private val openWorld: (() -> LocalWorldOwner)? = null,
    private val eventsForDelivery: ((SceneResult, List<SceneEvent>) -> List<SceneEvent>)? = null,
    private val elapsedRealtimeNanos: () -> Long = { clock() * 1_000_000L },
    private val gapCheck: com.sailens.guidance.sim.SimulatedGapCheck? = null,
    private val observationNanos: () -> Long = { error("missing observation clock") },
) {
    // SceneAnalysisViewModel.kt:119-128 (the diagnostics store's fields keep their defaults: diagnostics off)
    val uiState = MutableStateFlow(
        SceneAnalysisUiState(
            isSpeechEnabled = settings.value.speechEnabled,
            isHapticsEnabled = settings.value.hapticsEnabled,
            isScreenReaderActive = screenReaderActive.value,
        )
    )

    // SceneAnalysisViewModel.kt:135-136
    private val safetyNotice = SafetyNoticeGate(safetyNoticeStore)
    val isSafetyNoticeShown: StateFlow<Boolean> = safetyNotice.isShown
    private val _isStartFeedbackBlocked = MutableStateFlow(false)
    val isStartFeedbackBlocked: StateFlow<Boolean> = _isStartFeedbackBlocked

    /** `viewModelScope`: cancelled when the screen goes, before [onCleared]. */
    val viewModelScope = CoroutineScope(SupervisorJob() + context)

    // SceneAnalysisViewModel.kt:139
    val guard = TouchGuardSession(clock)
    val practiceGate = PracticeGate()
    private val practice = PracticeOwner(practiceGate)
    private val runs = GuidanceRunSequencer(viewModelScope) { resetProcessors() }
    private var worldOwner: LocalWorldOwner? = null
    val localWorldReader get() = worldOwner?.reader
    private var stallWatchJob: Job? = null

    // SceneAnalysisViewModel.kt:147-193
    private val alerts: MirrorAlerts = seams.alerts {
        GuidanceSystemAlerts(
            cancelStallLoop = ::cancelStallLoop,
            stopGuidanceOutput = { guidanceOutput.stop {} },
            clearLatestResult = {
                latestSceneResult = null
                record.ui("clear_latest_result")
            },
            preemptDescription = description::preemptForGuidance,
            holdOrdinaryPrompts = {
                uiState.update { it.withHoldBegun() }
                guidanceOutput.holdBegan()
            },
            playAlarm = { haptic -> haptics.play(haptic) },
            requestInterruptionRhythm = { haptics.play(GuidanceHaptic.INTERRUPTED) },
            speakSystemNotice = { text, priority -> speech.speakSystemNotice(text, priority = priority) },
            announceToScreenReader = announceToScreenReader,
            noticeText = noticeText,
            markInterrupted = {
                uiState.update { it.copy(wasInterrupted = true) }
                record.ui("mark_interrupted")
            },
            clearInterrupted = {
                uiState.update { it.copy(wasInterrupted = false) }
                record.ui("clear_interrupted")
            },
            markFailed = { message ->
                guard.failed()
                uiState.update {
                    it.copy(
                        isRunning = false,
                        isLoading = false,
                        segMask = null,
                        obstacleDetections = emptyList(),
                        activeStatusEvent = null,
                        errorMessage = message,
                    )
                }
                record.ui("mark_failed", message)
            },
            isRunning = { uiState.value.isRunning },
            wasInterrupted = { uiState.value.wasInterrupted },
            outputSettings = {
                val state = uiState.value
                GuidanceOutputSettings(
                    speechEnabled = state.isSpeechEnabled,
                    screenReaderActive = state.isScreenReaderActive,
                    hapticsEnabled = state.isHapticsEnabled,
                )
            },
            speechReady = { speech.isReady },
            initialOutput = uiState.value.outputFacts(),
            recordState = record::recordSafetyState,
            recordAlert = record::recordGuidanceAlert,
            publishState = { state, hold -> uiState.update { it.copy(safetyState = state, promptHold = hold) } },
            observeWorldSafety = { worldOwner?.observeSafety(it) },
            timed = { uiState.value.showDiagnostics },
            logger = logger,
            clock = clock,
            detFirst = detFirst,
            // The trace's wall clock and the main-thread timing reach no line.
            wallClock = { 0L },
            nanoClock = { 0L },
        )
    }

    // SceneAnalysisViewModel.kt:196-247
    private val guidanceOutput: MirrorOutput = seams.output {
        GuidanceOutputWiring(
            speakOwn = { announcement, onSpoken, onOutcome, atMs -> speech.speak(announcement, onSpoken, onOutcome, atMs) },
            settleFrame = speech::settleFrame,
            speechReady = { speech.isReady },
            stopSpeech = { speech.stop() },
            announcementFor = announcements,
            eventText = { event -> textResolver(event.toSceneEventText()) },
            noticeText = { messageKey -> textResolver(SceneEventText(messageKey = messageKey)) },
            announceToScreenReader = announceToScreenReader,
            vibrateEvent = haptics::trigger,
            vibrateEventAlone = haptics::triggerOrQueue,
            dropQueuedNavigation = haptics::dropQueuedNavigation,
            playOrReserveVisionFault = { priority, onPlayed ->
                haptics.playOrReserve(
                    GuidanceHaptic.VISION_UNRELIABLE,
                    speechPriority = SpeechScale.of(priority, SpeechRanks.ofVisionFaultRhythm(priority, detFirst)),
                    amplitude = maxOf(GuidanceHaptic.amplitudeFor(priority), GuidanceHaptic.amplitudeFor(EventPriority.HIGH)),
                    onPlayed = onPlayed,
                )
            },
            cancelVisionFaultReservation = haptics::cancelReservation,
            cancelHaptics = haptics::cancel,
            descriptionHoldsTheFloor = { description.holdsTheFloor },
            preemptDescription = description::preemptForGuidance,
            confirmDelivered = { event -> cooldown.confirm(event) },
            revokeUndelivered = { event, reason -> cooldown.revoke(event, reason) },
            reportCut = { event -> cooldown.reportCut(event) },
            reportHeardAfterCut = { event -> cooldown.reportHeardAfterCut(event) },
            promptAccepted = { event -> cooldown.accepted(event) },
            outputSettings = {
                val state = uiState.value
                GuidanceOutputSettings(
                    speechEnabled = state.isSpeechEnabled,
                    screenReaderActive = state.isScreenReaderActive,
                    hapticsEnabled = state.isHapticsEnabled,
                )
            },
            visionFaultSettings = {
                VisionFaultAlerts.Settings(
                    speechEnabled = uiState.value.isSpeechEnabled,
                    faultHapticsEnabled = settings.value.faultHapticsInEffect,
                )
            },
            logger = logger,
            recordOutcome = record::recordPromptOutcome,
            onReachedUser = { event -> uiState.update { it.copy(lastAnnouncedEvent = event) } },
            detFirst = detFirst,
            // The wall clock (`System.currentTimeMillis()` there) reaches no line.
            recordAlert = { alert -> record.recordGuidanceAlert(alert.toTrace(at = 0L, elapsedMs = clock())) },
        )
    }

    private var releaseJob: Job? = null

    // SceneAnalysisViewModel.kt:254-255
    private val engineLease = sharedEngineOwner.acquire()
    val releaseScope = CoroutineScope(SupervisorJob() + context)
    private var frameCount: Long = 0
    private var latestSceneResult: SceneResult? = null

    // SceneAnalysisViewModel.kt:263-264
    @Volatile
    private var isReleasingResources = false

    // SceneAnalysisViewModel.kt:266-300 (the overlay's collector left out)
    init {
        speech.setSpeechRate(settings.value.speechRate)
        if (settings.value.speechEnabled) {
            initializeSpeech()
        }
        viewModelScope.launch {
            settings.collect { settings ->
                applyFeedbackSettings(settings)
            }
        }
        viewModelScope.launch {
            screenReaderActive.collect { active ->
                applyScreenReaderMode(active)
            }
        }
        viewModelScope.launch {
            speech.state.collect { engineState ->
                uiState.update {
                    it.copy(
                        speechEngineState = engineState,
                        isSpeechReady = engineState == SpeechEngineState.READY,
                    )
                }
                checkSpeechUnavailable()
            }
        }
    }

    // SceneAnalysisViewModel.kt:302-313
    private fun initializeSpeech() {
        if (uiState.value.isScreenReaderActive) {
            logger.info(TAG, "Screen reader active; deferring to it instead of starting own TTS")
            return
        }
        speech.initialize()
    }

    // SceneAnalysisViewModel.kt:315-328
    private fun applyScreenReaderMode(active: Boolean) {
        val wasActive = uiState.value.isScreenReaderActive
        uiState.update { it.copy(isScreenReaderActive = active) }
        if (active == wasActive) return

        if (active) {
            speech.stop()
        } else if (uiState.value.isSpeechEnabled) {
            initializeSpeech()
        }
        checkSpeechUnavailable()
    }

    // SceneAnalysisViewModel.kt:331-334
    private fun checkSpeechUnavailable() {
        val state = uiState.value
        alerts.onOutput(state.speechEngineState, state.isSpeechEnabled, state.isScreenReaderActive, state.isHapticsEnabled)
    }

    // SceneAnalysisViewModel.kt:337-343
    private fun SceneAnalysisUiState.outputFacts() = OutputFacts(
        engineState = speechEngineState,
        speechEnabled = isSpeechEnabled,
        screenReaderActive = isScreenReaderActive,
        hapticsEnabled = isHapticsEnabled,
        speechReady = speech.isReady,
    )

    // SceneAnalysisViewModel.toggleAnalysis and handleGuidanceToggle (no capture gate is bound here).
    private var pendingConfirmation: LiveControls? = null

    internal fun stopRun(expected: LiveControls, doubleTapMs: Long) {
        if (!uiState.value.isRunning || !guard.stop(expected, doubleTapMs)) return
        // reset() drops reservations before cancel() clears the motor. Inspect both before either.
        val confirm = expected.guarded && uiState.value.promptHold == null &&
            !uiState.value.wasInterrupted && !haptics.busy()
        stopSceneAnalysis()
        if (confirm) pendingConfirmation = guard.current
    }

    internal fun takeStopConfirmation(expected: LiveControls): Boolean {
        if (pendingConfirmation !== expected) return false
        pendingConfirmation = null
        return guard.current === expected && expected.result == GuardResult.Stopped &&
            !uiState.value.isRunning && !uiState.value.isLoading
    }

    fun permissionChecked(run: Any, granted: Boolean) {
        if (uiState.value.isRunning && guard.permission(run, granted)) stopSceneAnalysis()
    }

    fun toggleAnalysis() {
        if (!uiState.value.isRunning) {
            if (!guard.canStart(cameraGranted)) return
            pendingConfirmation = null
        }
        if (!uiState.value.isRunning && (_isStartFeedbackBlocked.value || safetyNotice.isShown.value)) return
        handleGuidanceToggle(confirmingSafetyNotice = false)
    }

    private fun handleGuidanceToggle(confirmingSafetyNotice: Boolean) {
        val action = guidanceToggleAction(
            isRunning = uiState.value.isRunning,
            startGate = null,
            speechEnabled = { settings.value.speechEnabled },
            hasVibrator = hasVibrator,
            safetyNoticeConfirmed = { confirmingSafetyNotice || safetyNotice.isConfirmed },
        )
        if (confirmingSafetyNotice && action != GuidanceToggleAction.Start) safetyNotice.dismiss()
        when (action) {
            GuidanceToggleAction.Stop -> stopSceneAnalysis()
            GuidanceToggleAction.Start -> {
                if (confirmingSafetyNotice) safetyNotice.confirm()
                practice.publish(PracticeGate.Phase.Starting)
                uiState.startRequested { alerts.onStartRequested() }
                startSceneAnalysis()
            }
            is GuidanceToggleAction.Refuse -> error("no start gate is bound, so nothing refuses: ${action.reason}")
            GuidanceToggleAction.NoFeedback -> _isStartFeedbackBlocked.value = true
            GuidanceToggleAction.ShowSafetyNotice -> safetyNotice.show()
        }
    }

    fun confirmSafetyNotice() {
        if (safetyNotice.isShown.value && !uiState.value.isRunning) {
            if (!guard.canStart(cameraGranted)) {
                safetyNotice.dismiss()
                return
            }
            handleGuidanceToggle(confirmingSafetyNotice = true)
        }
    }

    fun dismissStartFeedback(): Boolean = _isStartFeedbackBlocked.compareAndSet(true, false)

    fun dismissSafetyNotice() {
        safetyNotice.dismiss()
    }

    // SceneAnalysisViewModel.kt:384-408
    private fun applyFeedbackSettings(settings: GuidanceFeedbackSettings) {
        val previous = uiState.value
        uiState.update {
            it.copy(
                isSpeechEnabled = settings.speechEnabled,
                isHapticsEnabled = settings.hapticsEnabled,
            )
        }

        speech.setSpeechRate(settings.speechRate)

        if (!settings.speechEnabled && previous.isSpeechEnabled) {
            speech.stop()
        } else if (settings.speechEnabled && !previous.isSpeechEnabled) {
            initializeSpeech()
        }

        if (!settings.hapticsEnabled && previous.isHapticsEnabled) {
            haptics.cancelNavigation()
        }
        checkSpeechUnavailable()
        guidanceOutput.settingsChanged()
    }

    // SceneAnalysisViewModel.kt:444-510
    private fun startSceneAnalysis() {
        frameCount = 0
        closeWorldOwner()
        val world = openWorld?.invoke()
        worldOwner = world
        val run = observer.runRequested()
        runs.start {
            observer.blockStarted(run, coroutineContext.job)
            // :424-433
            var waitTime = 0L
            val maxWaitMs = 2000L
            while (isReleasingResources && waitTime < maxWaitMs) {
                delay(50)
                waitTime += 50
            }
            if (isReleasingResources) {
                logger.warning(TAG, "Resource release timeout; proceeding with analysis anyway")
            }

            // :435
            startStallWatch()

            // :438-451 (frames are not lent here, so there is nothing to give back)
            analysis(
                frames(run),
                {},
                { false },
                { minIntervalMs -> depthFrames(minIntervalMs) },
                world?.run,
            ).onStart {
                uiState.flowStarted { alerts.onFlowStarted() }
                guard.started()
                practice.publish(PracticeGate.Phase.Running)
                logger.info(TAG, "Scene analysis started")
            }.catch { e ->
                if (worldOwner === world) {
                    closeWorldOwner()
                    alerts.onFlowFailed(e)
                    practice.cleaning(kotlin.coroutines.coroutineContext.job, PracticeGate.Phase.Failed)
                }
            }.onCompletion {
                world?.close()
                if (worldOwner === world) worldOwner = null
            }.collectLatest { result ->
                observer.resultArrived(run, result)
                val stale = result.isStaleAt(elapsedRealtimeNanos())
                val currentResult = result.takeUnless { stale }
                val baseline = if (stale) FrameFreshness.STALE_QUALIFICATION.baseline else result.qualification.baseline
                if (!stale) frameCount++
                world.observeResult(result, baseline) {
                    if (world != null) gapCheck?.cleared(world, result, observationNanos())
                    alerts.onResult(
                        baseline, result.sequenceNumber, result.frameReceivedAtMs,
                        capturedAtMs = result.capturedElapsedRealtimeNanos?.div(1_000_000),
                    )
                }
                if (world != null) gapCheck?.published(world, result, observationNanos())
                val holdOrdinary = alerts.holdsOrdinaryPrompts
                latestSceneResult = currentResult
                val events = currentResult?.events.orEmpty()
                uiState.update {
                    it.withResultEvents(events, clock(), holdOrdinary).copy(
                        frameDisplayWidth = currentResult?.frameDisplayWidth,
                        frameDisplayHeight = currentResult?.frameDisplayHeight,
                    )
                }
                val offered = eventsForDelivery?.invoke(result, result.events) ?: result.events
                guidanceOutput.onFrame(offered, result.sequenceNumber, result.visionFaults, holdOrdinary, staleFrame = stale)
                observer.resultHandled(run, result.sequenceNumber)
            }
        }
    }

    // SceneAnalysisViewModel.kt:513-522
    private fun startStallWatch() {
        stallWatchJob?.cancel()
        alerts.onStallWatchStarted()
        stallWatchJob = viewModelScope.launch {
            while (true) {
                delay(GuidanceStallDetector.POLL_INTERVAL_MS)
                alerts.poll()
            }
        }
    }

    // SceneAnalysisViewModel.kt:524-527
    private fun stopStallWatch() {
        cancelStallLoop()
        alerts.onStallWatchStopped()
    }

    // SceneAnalysisViewModel.kt:529-532
    fun cancelStallLoop() {
        stallWatchJob?.cancel()
        stallWatchJob = null
    }

    // SceneAnalysisViewModel.kt:538-540
    fun onGuidanceInterrupted(noticeText: String) {
        alerts.onLifecycleStop(noticeText)
    }

    // SceneAnalysisViewModel.kt:543-545
    fun acknowledgeInterruption() {
        if (uiState.value.wasInterrupted) guard.returned()
        alerts.onLifecycleStart()
    }

    // SceneAnalysisViewModel.kt:573-586 (the overlay's render is not mirrored)
    private fun stopSceneAnalysis() {
        if (guard.current.run != null) guard.leaveRun()
        lateinit var reset: Job
        closeWorldOwner()
        stopStallWatch()
        guidanceOutput.stop {
            reset = runs.stop().also(observer::stopIssued)
            latestSceneResult = null
        }
        uiState.stopped { alerts.onStopped() }
        alerts.endOfSession()
        practice.cleaning(reset, runs = runs)
    }

    /**
     * SceneAnalysisViewModel.kt:588-601. The real `viewModelScope` is cancelled before `onCleared` runs (Android's
     * `ViewModel` contract; the view model relies on it at :635), so this cancels it first: the state-flow
     * collectors, the stall loop and the analysis collector run no more after it.
     */
    fun onCleared() {
        viewModelScope.cancel()
        closeWorldOwner()
        alerts.onStopped()
        alerts.endOfSession()
        stopStallWatch()
        guidanceOutput.reset()
        haptics.cancel()
        guard.leaveRun()
        releaseSceneAnalysisResources()
        practice.cleaning(checkNotNull(releaseJob), next = null, runs = runs)
        engineLease.close()
    }

    private fun closeWorldOwner() {
        worldOwner?.close()
        worldOwner = null
    }

    // SceneAnalysisViewModel.kt:661-691 (the release runs in the release scope itself, not in Dispatchers.IO)
    private fun releaseSceneAnalysisResources() {
        releaseJob?.cancel()
        isReleasingResources = true
        releaseJob = runs.stop(on = releaseScope) {
            try {
                runCatching {
                    releaseModels()
                }.onFailure { error ->
                    logger.error(TAG, "Error releasing scene analysis resources", error)
                }
            } finally {
                isReleasingResources = false
                logger.info(TAG, "Scene analysis resources released")
            }
        }.also { job ->
            observer.stopIssued(job)
            job.invokeOnCompletion { cause ->
                if (cause != null) {
                    logger.error(TAG, "Release job failed", cause)
                    isReleasingResources = false
                }
                releaseScope.cancel()
            }
        }
    }
}

/** A person who has confirmed the current safety notice, as in every simulated session. */
internal object ConfirmedSafetyNotice : SafetyNoticeStore {
    override fun confirmedVersion(): Int = SAFETY_NOTICE_VERSION
    override fun recordConfirmed(version: Int) = Unit
}
