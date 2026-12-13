# AGENTS.md

Sailens is experimental Android software that attempts to provide limited audio and haptic
environmental cues from selected camera-frame features. It does not determine route safety,
provide reliable navigation, or detect all hazards. This file is the repo's agent guide;
`README.md` is the human entry point.

## License and provenance guardrails
- **This repository is Apache-2.0.** Every contribution must be licensable under Apache-2.0.
- Do not copy, translate, or derive code from copyleft-licensed (GPL/AGPL) sources into this repo.
  Supporting a published *tensor layout* or a public *dataset class order* is a format fact and is
  fine; porting someone else's implementation is not.
- **No model weights are committed here** — the app is bring-your-own-model (`docs/models.md`).
  Never add a `.tflite` to a commit; `app/src/main/assets/*.tflite` is git-ignored on purpose.
  Weights carry their own licenses and dataset terms independent of this code license.

## Repository and product boundary

- Keep user-facing capability claims conservative. Describe Guidance as experimental, limited scene-analysis feedback; never claim that it identifies all hazards, maps safe/walkable routes, or provides reliable navigation. No prompt is not evidence of safety.
- Safety-notice changes must be reflected in both English and Simplified Chinese resources. Increment `SAFETY_NOTICE_VERSION` whenever the notice materially changes what a user should rely on.
- This repository is **Sailens Android**, the Apache-2.0 model-neutral platform plus a reference
  host. It is not the app-store product.
- The first-party shipping app is the separate thin `sailens-app` distribution, which consumes
  this repository by exact submodule pin + Gradle composite build.
- Product identity belongs to that distribution: product name **Sailens**,
  `applicationId = "com.sailens"`. This repository is the **Sailens Reference** host with
  `applicationId = "com.sailens.reference"`; both keep namespace `com.sailens`.
- Do not add store branding, official bundled weights or release-product identity to the platform
  repository. Reusable capability belongs here; distribution choices belong in the shipping app.
- The shipping app keeps its host (`app/src/main` and `app/proguard-rules.pro`) byte-identical to this one except
  `SailensEdition.kt` (its spec and the binding that builds it from whatever it checks), its product strings and
  `app/src/main/assets` (its packaged models; this host has none); its CI checks this.
  So a host change here is mirrored there, and anything an edition varies goes through `SailensEdition.kt`,
  never through `App.kt` or a shared DI module.
- The `sailens-*` Gradle modules are architecture/API boundaries, not a commitment to publish nine
  Maven artifacts. Source/composite consumption remains the policy until a stable external SDK
  surface and independent consumers justify Maven publication.
- Full decision: `docs/distribution-model.md`.

## Big picture
- Modules (`settings.gradle.kts`): nine `sailens-*` libraries plus `:app`. Nothing else.
- Direction: dependencies point downward and never come back up. `:sailens-core` has none.
- Kotlin explicit API mode is on in `:sailens-core`, `:sailens-camera`, `:sailens-vlm`, `:sailens-output` and `:sailens-describe`: a declaration without a visibility modifier does not compile there. The other four library modules are not gated yet (`docs/architecture.md` §4.3) — narrowing their surface comes first.
  `sailens-guidance` and `sailens-describe` never depend on each other, and nothing shared depends on either.
- `:sailens-core` — the smallest shared contracts: `ImageFrame`/YUV planes, `NormalizedRect`, `BinaryMask`, `MlRuntimeInfo`, `LogService`. Keep it small; navigation meaning stays out.
- `:sailens-camera` — CameraX capture, `FrameSource` (continuous) and `FrameSnapshotProvider` (freshness-bounded snapshot), `CameraPreview`, and a camera-permission state primitive. The rationale dialog is *not* here; it is presentation policy in the shell.
- `:sailens-runtime` — LiteRT sessions, accelerator selection, optional GPU settings a session can ask for (`GpuSettings`: precision, queue priority; without them a session is built exactly as before), model sources/metadata, YUV→tensor preprocessing (and a native-only path, `preprocessFloatNativeOnly`, with no cache and no OpenCV fallback), the shared preprocessing cache, device hardware profile, the accelerator coordinator (`accelerator/`: `AcceleratorCoordinator`, three tiers, yield intervals and admission; mechanism only, the host assigns the tiers). Native half `libsailens_runtime.so`, which also owns `litert_zero_copy.h` and `tensor_layout.h`, included by path by the vision and Guidance CMake builds.
- `:sailens-vision` — segmentation/detection runners, the optional depth runner (`depth/`: `LiteRtDepthRunner`, split into `prepare` on the CPU and `infer` on the accelerator so a caller can give the frame back in between; the `depth` tensor contract and its preflight; `DepthMap`, a depth source's output by `DepthKind` with its `DepthTimes` and `MeasurementKey`, `DisparityMap`, the relative kind, whose content rule matches the native letterbox, and `MetricDepthMap`, the metric kind, placed on the image by the mapping its source reports (`DepthSourceMapping`)), dataset taxonomies (`Taxonomy`, `CityscapesTaxonomy`, `CocoTaxonomy`), default postprocessors. Output carries no navigation meaning: a `Detection` is class id, label, confidence, box; a disparity map is relative disparity. Native half `libsailens_vision.so`.
- `:sailens-vlm` — the VLM engine contract and the LiteRT-shaped shell. Frame + complete prompt → streamed text; it does not know the user is blind. No GenAI dependency yet (`UnavailableVlmRuntimeFactory`).
- `:sailens-output` — output mechanism only: TTS, audio focus, screen-reader detection, clause buffering, `HapticPlayer`, `Announcement`. It must not learn what Guidance or Describe are (§6.6); its only Sailens dependency is `:sailens-core`.
- `:sailens-guidance` — all navigation logic: `NavigationSemantics`, the fused scoring kernel and connectivity (`kernel/`, native half `libsailens_guidance.so`), analysis, events, cooldown, tracking, depth, the depth lane (`depth/geometry/`: `DepthGeometryLane`, a `DepthProducer` and the ground fit beside Guidance, one session per Guidance session behind a barrier chain; its observations reach only the `DEPTH_GEOMETRY` capability, each main frame's `DepthReading` (capability, observation, times, view and `DepthCells`), the `depth_run` trace records, the debug views and the debug capture's depth evidence stream (`DepthEvidenceRecorder`, guarded: a failing recorder changes nothing), and no decision reads them), sensors, trace/replay, and the delivery protocol (`delivery/`: `GuidanceOutputProtocol`, `VisionFaultAlerts`, the rules of who takes a prompt and what the cooldown is told), which reaches every output through ports in its own types, and the per-frame qualification (`safety/`: `GuidanceQualification`, whether a frame lets Guidance judge the way ahead, plus how the optional inputs stood; the event generator decides its covered-lens, low-light and unrecognised-floor events and the pause of path prompts from the baseline, and the delivery protocol's vision faults are its projection; traced and recorded; the optional inputs decide nothing; and `PromptHold`, which keeps a stop until fresh results — of frames received after it began — show Guidance can judge again: three, spanning 500 ms of picture). **No Compose or UI dependency, and no dependency on `:sailens-output`** — that is what keeps it a separate module from the shell.
- `:sailens-describe` — Describe product logic: prompt policy, snapshot freshness, request scheduling.
- `:sailens-shell` — reusable presentation and composition: `SailensRoot()`, navigation, design system, Guidance UI, the Describe screen, settings, the safety notice (`safetynotice/`: shown instead of a start of Guidance until the person confirms its current version, `SAFETY_NOTICE_VERSION`, raised when the notice comes to say something materially different; the same paragraphs are the Settings safety section), diagnostics, about, trace replay UI, the Guidance haptic vocabulary (`GuidanceHaptic`), `SceneEvent`→`Announcement` mapping, the Android side of the delivery ports and the policy that a prompt below HIGH waits for a description (`GuidanceOutputWiring`), the safety state (`guidance/safety/`: `GuidanceSafetyState`, where Guidance stands for the user — idle, initializing, guiding, degraded, stop required, interrupted, failed — derived by a priority table from separate axes, among them the prompt hold (`PromptHold`: a stop lasts, and the return from the background stays initializing, until fresh results release it, and a stale result never does), so the output alone never moves it into or out of a stop, an interruption or a failure; the view model hands each event it handles to `GuidanceSystemAlerts`, which feeds it to the monitor once, traced as `safety_state`, and gives the alert the monitor returns for it — failed, stalled, interrupted, speech unavailable — with what the screen does around each; the screen's own running and interrupted flags are only compared with the monitor at the start of each input; the state itself is on the debug panel and not announced; a hold of prompts also reaches the status card, which shows the stop or that the view is being confirmed, by `statusCardContent`; so do a paused judgement, named by its notice's sentence unless an ordinary prompt is current, and the wait for a start's first result, so the card never says there is no new guidance without a judgement, and that sentence speaks of prompts, not of a clear way), camera-permission policy UI, `FileLogService`, and the capability model (`app/`).
- `:app` — the thin host: `MainApplication`, `MainActivity`, Koin wiring, runtime profile, and the edition spec (`SailensEdition.kt`) that says what this build offers and promises.
- Capability model (§5.2): *configured* (a null spec), *expected* (`CapabilityExpectations`), *available* (`PipelinePreflight` + the edition's own check — cheap and static: it reads the model's TFLite metadata tables but never compiles a model or opens a delegate), *runtime state*. Zero pipelines is legal; this repository's reference host ships no weights and lands there. The four combinations route to four different start destinations; Describe-only never lands on the guidance screen.

## Runtime flow to preserve
- Guidance starts only through `SceneAnalysisViewModel.toggleAnalysis` (`guidanceToggleAction`): a stop is never held off; a start asks the bound start gate, then needs the current safety notice confirmed, and otherwise shows the notice and starts nothing. Only the notice's button confirms it, and that start goes through the same decision; leaving the notice records nothing. A new way to start Guidance goes through this too.
- `ImageAnalysis` outputs `YUV_420_888` frames -> `ImageFrameAnalyzer` -> `FrameSource.frames` (a one-frame mailbox per subscriber; a newer frame replaces a waiting one). The analyzer converts a frame only on demand, and demand is either a stream subscriber that is due a frame (`frames(minIntervalMs)` samples) or an open `FrameLease`, so `FrameSnapshotProvider` works with Guidance stopped. Stream frames come from a buffer pool and are lent: the subscriber returns each with `releaseFrame` (Guidance does so once the frame is processed); snapshots are detached from the pool and owned by the caller.
- `StartSceneAnalysisUseCase` initializes `PerceptionRepository`; in `DEFAULT` profile it also initializes the realtime obstacle (detection) provider.
- `StartSceneAnalysisUseCase` starts a trace session, maps each frame to `PerceptionResult`, `SceneResult`, and `FrameTrace`, then records runtime backend fields.
- With the debug switch on and a lane bound, `StartSceneAnalysisUseCase` starts a depth session after the models Guidance needs and never waits for it; it reads the session's snapshot for the `DEPTH_GEOMETRY` capability, the frame trace and `SceneResult.depthGeometry` only, and stops it in its flow's `finally`, before the trace closes. Keep it out of every decision: `DepthLaneInvarianceTest` and `DepthLaneSessionTest` run every scenario and session script with and without the lane and must stay identical (`docs/geometry.md` §6).
- `ProcessFrameUseCase` runs semantic segmentation, can reuse cached semantic analysis between scheduled runs, then runs obstacle detection extraction/tracking (det only; no instance-segmentation refinement).
- Obstacle distance (`DepthRepository`): today's level from the box bottom (`DistanceLevel.fromNormalizedY`), plus the ground-contact estimate (`docs/geometry.md` §5) from the frame's `CameraGeometry`, which `StartSceneAnalysisUseCase` resolves *before* `ProcessFrameUseCase`. The estimate is always traced and decides only when `PerceptionConfig.groundContact.enabled` and the phone height is a preset or calibration. Then it can only make a level nearer, never farther (`DistanceFusion`); keep it that way.
- The perception profile decides which models run: `BASIC` = sem only (obstacles from the semantic mask), `DEFAULT` = sem + det (`DETECTION_MODEL`). There is no seg/refinement provider.
- `AnalyzeSceneUseCase` runs `ObstacleOcclusionAnalyzer` (carves corridor-overlapping tracked det-box ground-contact bands out of the sem passable mask — det∩sem cross-validation) then computes connectivity + road safety + ground transition + scene elements.
- `DecideEventsUseCase` order is fixed: `EventGenerator -> EventConflictResolver -> EventMerger -> CooldownManager`.
- `SceneAnalysisViewModel` consumes with `collectLatest`, updates masks/overlays/debug state, and hands each frame to `GuidanceOutputProtocol.onFrame` (vision faults observed, primary prompt offered, faults told, in that order), which triggers speech/haptics only when UI state enables them, and holds an ordinary primary prompt (`safety_hold`) while the safety state holds prompts after a stop. The result reaches the safety monitor first, so the frame that begins or releases a hold is delivered by the hold it leaves.

## Project-specific conventions
- Check `app/SailensRuntimeProfile.kt`, `app/DomainBindingsModule.kt`, `app/SailensEdition.kt`, `sailens-shell/di/ShellModule.kt` and `sailens-guidance/di/GuidanceModule.kt` first; DI is explicit constructor injection via Koin.
- Constructor defaults in `PerceptionConfig` are conservative (`BASIC`, obstacle provider type `NONE`), but the app's runtime profile overrides them to sem + realtime det mode.
- There is one runtime profile, `standard`: every model, the VLM included, targets the GPU. Add a second profile only when a second hardware path exists.
- Treat `SailensRuntimeProfile.kt` as the source of truth for runtime backend targets and cadence; physical model files are resolved by `ModelCatalog` / `ModelSourceResolver` from `(ModelType, actual accelerator)`. Which resolver is the host's choice: the host binds one (`app/ProfileBindingsModule.kt` binds `CatalogModelSourceResolver`) and hands that same instance, with each model config's `acceleratorBackend`, to its static preflight (`editionModule` in `SailensEdition.kt` → `sailensEditionSpec`), so the check reads the file the runner loads. No platform module binds a resolver, and no platform constructor defaults one.
- Runtime hardware label comes from `DeviceHardwareProfileProvider` (`Build.SOC_MANUFACTURER` + `Build.SOC_MODEL`, with board/model fallback), not a hardcoded SoC string.
- ML backend reporting is carried by `MlRuntimeInfo` through outputs, scene debug info, trace JSON, trace replay, and UI.
- Accelerator selection is explicit by default; do not hide initialization failures with backend fallback while debugging model/backend compatibility. The app trace label reports the requested/active LiteRT accelerator, not proof that every op stayed on that backend.
- Obstacle filtering uses a perspective-aware navigation corridor (`navigationCorridorFarWidth` -> `navigationCorridorCenterWidth` from `navigationCorridorHorizonY` to the bottom of frame); obstacle speech uses typed keys for `person` / `bicycle` / `vehicle` / `static`, with slightly later center-person gates, earlier side-person gates that allow medium-urgency side persons, and forward vehicle priority preserved before multi-zone merge.
- User-facing prompt policy defaults away from brittle lane/surface/intersection fallbacks: road warning, road exit, ground-change speech, and traffic-light/road-ratio intersection fallback are off unless explicitly enabled; daily prompts should prefer typed obstacles, high-certainty blocked, path-complex, and low-priority `event_traffic_light` from stable traffic-light evidence. Traffic-light evidence is gated by semantic pixel ratio, road context, and debounce; if intersection prompts are enabled from reliable evidence, keep broad "possible intersection" wording.
- `DetFirstConfig` holds the prompt-policy switches that prefer detected obstacles over semantic path prompts. All are off by default, and off must stay byte-identical to the policy without them (`ScenarioGoldenTest`, the `.m3a` goldens). `DetFirstConfig.LAUNCH` is the combination evaluated for shipping. It did not pass its acceptance on the sealed recordings (`docs/experiments/detfirst-acceptance-2026-11.md`), so it stays off: `-PdetFirst=launch` builds it into a debug APK only, and turning it on in a release build needs a new acceptance (§8 of that record). What the policy can and cannot see is in `docs/guidance-operating-envelope.md`.
- If you add event categories/keys, update the Guidance event generation/merge logic and the shell string resources.
- Every `SceneEvent.messageKey` comes from `SceneEventMessageKeys` (sailens-guidance) and is mapped to a string at compile time in `SceneEventStrings` (sailens-shell), present in both `values/` and `values-zh/`. Never look announcement strings up by name (`getIdentifier`): release resource shrinking removes them. `SceneEventStringsTest` and `scripts/verify-release-strings.py` guard this.
- Speech and haptics only interrupt for strictly higher priority, and the cooldown records only what was delivered (`DecideEventsUseCase` + `RevokeUndeliveredEventUseCase`). Guidance time is `SystemClock.elapsedRealtime()` end to end. While Guidance holds after a stop, ordinary prompts are not offered, not shown on the status card, and their records are revoked (`safety_hold`); an ordinary rhythm still waiting for the motor is withdrawn when the hold begins (`GuidanceOutputProtocol.holdBegan`).
- The semantic mask covers the camera frame only (letterbox padding cropped by `SemanticContentRegion`), so mask pixels and detection boxes share one coordinate space. Ratio thresholds are fractions of the camera frame.
- `BinaryMask` is `BitSet`-based and used in hot loops; avoid allocation-heavy patterns in analysis code.
- The semantic class map (`SegmentationMask`) comes from a pool and is owned by a `SegmentationMaskLease`. `ProcessFrameUseCase`'s cached analysis is its only holder beyond the frame, and closes the lease when a newer analysis replaces it; after that the array carries a later run. So never keep `analysis.segmentation` past the frame being processed: `SceneResult.segmentationMask` is a copy, made only when the caller asks (`semanticMaskSnapshot`).
- Comments say what the code does now and why. No milestone or plan ids, PR numbers, review rounds, or dates kept as history: those belong in the commit message and the PR description. A measured fact keeps its conditions (device, model export, library version), not the day it was measured. When a comment's reason came from a review, keep the reason and drop the review.

## Integrations and assets
- CameraX (`camera-core/camera2/camera-lifecycle/camera-compose`) in `:sailens-camera`.
- Native code is three libraries, one per owning module (§6.10): `libsailens_runtime.so` (YUV preprocessing + quantization), `libsailens_vision.so` (semantic argmax, detection decode/NMS), `libsailens_guidance.so` (fused navigation scoring, connectivity). Each binds through its own `JNI_OnLoad` + `RegisterNatives` and exports **no** `Java_<mangled>` symbols, so a renamed class fails the library load instead of surviving until a rare call. Check with `llvm-nm -D --defined-only <lib>.so | grep -E "Java_|JNI_OnLoad"`.
- LiteRT model execution with native YUV preprocessing (`native_yuv`), OpenCV fallback (`opencv_fallback`), and same-frame preprocessing cache hits (`shared_native_yuv` / `shared_quantized_native_yuv`).
- Semantic postprocess can use native fused score/stat extraction (`native_score`) or fallback argmax paths.
- Obstacle detection postprocess supports raw attribute-major tensors (`[1, 4+classCount, N]`) and end-to-end tensors (`[1, N, 6]`); layout is auto-resolved from the output tensor shape. The realtime path decodes straight from the output buffer handle (zero-copy) when available.
- No weights ship here. `ModelCatalog` resolves `sem` -> `app/src/main/assets/sem.tflite`, `det` -> `app/src/main/assets/det.tflite` and the optional `depth` -> `app/src/main/assets/depth.tflite`; all are git-ignored, so a local working copy can hold weights that never reach a commit. Absent weights are not an error here: static preflight finds no model and, because this host promises nothing, the app opens on the zero-pipeline screen. That is expected, not a bug to "fix" by committing a model. (A distribution that declares Guidance required, such as the official Sailens app, turns the same absence into a fatal configuration state instead.)
- Shape, layout, dtype, and quantization are auto-resolved from the selected TFLite metadata and are not runtime profile fields, so swapping a conforming model needs no code change. To use separate GPU/NPU model files, update `ModelCatalog` / `ModelSourceResolver`, then set `acceleratorBackend` in `SailensRuntimeProfile.kt`. See `docs/models.md`.
- Class channel order is validated only by *count* and by the declared `TaxonomyId` (`NavigationSemanticsBinding`), never by meaning: a wrong-order model passes that check, runs silently and mislabels the scene for a user who cannot see it. Treat it as a safety property (`docs/models.md`).
- Running on an accelerator is not computing correctly there: onnx2tf NHWC exports have run on the LiteRT GPU with no error and answered wrongly (floors as `building`, an obvious chair never detected) on SM8850 and SM8450, while other exports of the same weights were correct. After changing a model file, the LiteRT version or the target device, run the debug **Model consistency check** (accelerator vs CPU on live frames; `docs/models.md`; it covers the depth model and its ground fit when `depth.tflite` is present). Same kind of safety property as the class order. Depth exports have their own silent GPU failures (position-embedding interpolation left in the graph, rank-2/rank-3 token broadcasts): export the reference depth model with `scripts/depth/dav2/export.py`.
- `FileLogService` writes JSONL logs under app internal `files/logs/`.
- `FileTraceService` writes trace JSONL sessions under app internal `files/traces/`; `FileTraceReplayService` reads them back.

## Developer workflows (pwsh)
```powershell
# from the repo root
.\gradlew.bat --no-daemon projects
.\gradlew.bat --no-daemon :app:assembleDebug
.\gradlew.bat --no-daemon test
.\gradlew.bat --no-daemon :sailens-guidance:test
.\gradlew.bat --no-daemon :app:testDebugUnitTest
.\gradlew.bat --no-daemon :app:tasks
python scripts/verify-no-process-history.py
```

## Change guardrails
- **`main` is published and append-only. Never rewrite it** — no squash-and-force-push, no rebase of
  `main`, no amending a pushed commit. Fix mistakes with a new commit that reverts or corrects them.
  A force-push does not just inconvenience clones: anything built on a rewritten commit is orphaned
  from this history, and reconciling it costs far more than the tidy log was worth.
- Follow [`CONTRIBUTING.md`](CONTRIBUTING.md) for branch naming, Conventional Commit messages and PR titles, the PR template, and the merge workflow. Use `codex/` only as the branch namespace for Codex-assisted tasks; it does not replace the change type in commit or PR titles. Squash topic branches through PRs only — this adds a new commit and never permits rewriting published `main` history.
- Keep navigation logic free of UI: `sailens-guidance` has no Compose dependency, and that is what keeps it a separate module from the shell.
- If you change frame resolution/format, update both camera use-case config and ML preprocessing assumptions.
- If you change model files, update `ModelCatalog` / the host's `ModelSourceResolver` binding; if you change class counts, mask coefficient counts, resize filter, or backend targets, update `SailensRuntimeProfile.kt` first. Only change `SemanticModelConfig` or `DetectionModelConfig` when the model contract/defaults change.
- If you change backend reporting fields, update `MlRuntimeInfo`, trace encoding/parsing/reporting, live debug UI, and trace replay UI together.
- Keep start/stop lifecycle symmetry: components with `reset()` should remain wired through `StopSceneAnalysisUseCase`.
- Present a plan and get agreement before starting a refactor.
- `docs/` holds reference material for the current code, including contracts, formats, workflows,
  and reproducible experiment records under `docs/experiments/`. Keep the public roadmap at the
  repository root in `ROADMAP.md`. Keep internal plans, review designs, operating manuals and
  status notes outside this repository. `scripts/verify-no-process-history.py` (CI) checks comments
  and docs for process history and verifies every Markdown path and numbered section they name.
  Write placeholders as `<name>.md`. Top-level reference documents under `docs/` are listed in
  the checker and have Chinese twins.
