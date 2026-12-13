**English** | [简体中文](architecture.zh-CN.md)

# Sailens architecture

This is the architecture reference for Sailens Android, the model-neutral platform and reference host. It describes the code on this branch, not the features shipped in every official APK. The official app pins a platform commit; consult its [release records](https://github.com/wnbotoo/sailens-app/releases) for the shipped revision. Repository responsibilities are defined in [distribution-model.md](distribution-model.md).

## 1. Summary

Sailens is **Smart AI Lens**: camera capture → perception pipelines → AI results → output. Its first public application provides additional environmental cues for blind and low-vision people while walking. Guidance is experimental assistive technology, not a navigation or safety guarantee.

The platform defines two independently configurable pipelines:

- **Guidance** — continuous perception for supplementary walking cues. Semantic segmentation is required;
  detection is optional.
- **Describe** — the on-demand scene-description framework. Capture, request policy and output interfaces exist; a concrete VLM backend and its product validation are not shipped in the official app.

The platform accepts all four product combinations:

| Guidance | Describe | Valid |
|---|---|---|
| no | no | yes |
| yes | no | yes |
| no | yes | yes |
| yes | yes | yes |

Zero pipelines is a legitimate shell state. Whether a particular application edition is expected to
provide one of them is a separate application-level contract.

The code is organised around those two pipelines plus shared Sailens infrastructure. The official first-party Android distribution is a thin application over this repository, pinned
as a git submodule and consumed through a Gradle composite build. It is maintained as
`sailens-app`. Product naming and repository ownership are specified in
[distribution-model.md](distribution-model.md).

## 2. Architecture principles

- Keep reusable capabilities independent of product identity and model weights.
- Make Guidance and Describe independently configurable, with separate availability and runtime states (§5.2).
- Keep concrete runtimes optional and avoid imposing VLM dependencies on Guidance-only builds.
- Preserve the licence boundary, native hot paths and performance checks in §6.5, §6.9 and §12.
- Keep the platform and its official distribution buildable, and make library API boundaries explicit.
- Add modules only for a real compilation, dependency, test, native or API boundary. Do not introduce generic pipeline graphs or Maven publication without demonstrated need.

The public roadmap is maintained in [ROADMAP.md](../ROADMAP.md); it does not define currently available capabilities.

## 3. Separation of concerns

The current architecture separates reusable capture, inference, vision, output and product-specific policy. The official distribution consumes the platform from source instead of maintaining a parallel implementation. Taxonomy facts are separate from Guidance's interpretation of them; output delivery mechanisms do not own product policy; JNI registration is local to each native library. This keeps model configuration, perception decisions and presentation independently testable.

## 4. Module structure

### 4.1 Gradle modules

The platform contains **9 library modules + 1 reference app**:

| Module | Responsibility |
|---|---|
| sailens-core | smallest shared contracts and value types: ImageFrame/YUV planes, geometry, BinaryMask, MlRuntimeInfo, LogService |
| sailens-camera | CameraX capture, continuous frame source, bounded current-frame snapshot, preview composable, camera-permission state/request primitives |
| sailens-runtime | LiteRT sessions, accelerator selection, model sources, metadata, YUV→tensor preprocessing, shared preprocessing cache, hardware profile, resource-arbitration mechanism |
| sailens-vision | segmentation and detection runners, dataset taxonomies, default postprocessors |
| sailens-vlm | VLM engine contract: frame + complete prompt → streamed text; no product prompt policy |
| sailens-output | TTS, audio focus, screen-reader detection, haptic primitive, speech-routing mechanism, clause buffering |
| sailens-guidance | navigation logic: NavigationSemantics, fused semantic kernel, connectivity, safety analysis, events, cooldown, tracking, depth, sensors, trace/replay, delivery protocol (every output behind a port in Guidance's own types) |
| sailens-describe | Describe product logic: prompt policy, snapshot freshness, request scheduling, use cases/controller |
| sailens-shell | reusable Sailens presentation and composition: root Compose, navigation, settings, design system, Guidance UI, Describe UI, diagnostics/about, DI aggregation, the Android side of the delivery ports |
| app | the thin Android reference host: Application, MainActivity, manifest/window ownership, identity and edition config |

There is **no separate sailens-ux or sailens-guidance-ui Gradle module**. Their boundaries remain as
packages inside sailens-shell.

Reason: those modules did not earn independent compile/dependency/API boundaries. UI, design system,
settings and navigation change together as one reusable application presentation shell. The
Guidance algorithm boundary remains separate because it has substantial safety logic, tests and a
different change axis.

Camera permission **policy UI** is part of presentation, not capture. sailens-camera may expose the
permission state and the action that requests permission, but the rationale dialog, its copy and its
design-system dependency live in sailens-shell. This keeps sailens-camera from depending back on the
shell after the old ux module is retired.

### 4.2 Dependency graph

~~~text
app / B / C ─────────────► sailens-shell
                              │
                              ├──► sailens-guidance
                              ├──► sailens-describe
                              ├──► sailens-camera
                              └──► sailens-output

sailens-guidance ─────────► sailens-vision ───► sailens-runtime ───► sailens-core
        │                         │                     │
        └─────────────────────────┴─────────────────────┘

sailens-describe ─────────► sailens-vlm ─────► sailens-runtime
        ├──────────────────► sailens-camera     (FrameSnapshotProvider, §6.1)
        └────────────────────────────────────► sailens-core

sailens-camera ───────────────────────────────► sailens-core
sailens-output ───────────────────────────────► sailens-core
~~~

Rules:

1. Dependencies point downward.
2. sailens-guidance and sailens-describe never depend on one another.
3. sailens-guidance remains UI-free.
4. sailens-shell owns presentation policy and application composition, but not concrete model
   runtimes.
5. sailens-runtime provides resource-arbitration **mechanism**, not Guidance/Describe product policy.
6. No shared infrastructure module may depend on sailens-guidance, sailens-describe or sailens-shell.

A future concrete LiteRT-LM implementation should normally be a separate module such as
sailens-vlm-litert. An edition that does not use it should not pay its binary/native dependency cost.

### 4.3 Packages and coordinates

Gradle module names use the full Sailens prefix because these are Sailens framework modules, not a
generic Lens SDK.

Packages do not repeat the product name:

| Module | Package root |
|---|---|
| sailens-core | com.sailens.core |
| sailens-camera | com.sailens.camera |
| sailens-runtime | com.sailens.runtime |
| sailens-vision | com.sailens.vision |
| sailens-vlm | com.sailens.vlm |
| sailens-output | com.sailens.output |
| sailens-guidance | com.sailens.guidance |
| sailens-describe | com.sailens.describe |
| sailens-shell | com.sailens.shell |

Composite-build coordinates follow the module names, for example
com.sailens:sailens-shell.

Kotlin explicit API mode is enabled where the public surface is already small and deliberate:
**sailens-core, sailens-camera, sailens-vlm, sailens-output and sailens-describe**. In those
modules the compiler refuses a declaration without a visibility modifier, so the API cannot grow
by accident.

It is **not** enabled on sailens-runtime, sailens-vision, sailens-guidance or sailens-shell. Turning
it on there today would mean writing `public` on roughly nine hundred declarations that are public
only because nobody has said otherwise — which enshrines an accidental surface rather than gating
it. The prerequisite is narrowing those modules first (most of sailens-shell's composables and
sailens-guidance's processors want `internal`), and that is a separate piece of work with its own
review. Until then, the gate in §12.5 applies to the five modules listed above and to nothing else.

Internal implementation symbols stay internal unless another module genuinely needs them.

### 4.4 sailens-shell package structure

The UI consolidation is a Gradle consolidation, not a loss of logical boundaries:

~~~text
sailens-shell/
└── com/sailens/shell/
    ├── app/
    ├── navigation/
    ├── design/
    │   ├── theme/
    │   └── components/
    ├── guidance/
    │   ├── screen/
    │   ├── overlay/
    │   └── settings/
    ├── describe/
    ├── settings/
    ├── diagnostics/
    ├── about/
    └── di/
~~~

The host application still owns Application, MainActivity and its manifest/window lifecycle. The
shell exposes reusable composition such as SailensRoot(), navigation entries and Koin modules.

## 5. Application editions and capability model

### 5.1 Platform, official distribution and other consumers

**Sailens Android — `sailens-android`, Apache-2.0**

This repository is the canonical Android platform: all reusable Sailens modules plus a thin
reference host. It remains zero-weights and supports bring-your-own-model. Its host may legitimately
start with zero available pipelines and show a clear zero-pipeline state.

The reference host is not the app-store product. Its identity is namespace `com.sailens`,
applicationId `com.sailens.reference`.

**Official Sailens Android distribution — `sailens-app`**

The first-party end-user product, **Sailens**, is a thin application over Sailens Android. It pins this repository
as a git submodule and consumes the `sailens-*` libraries through a composite build. It owns the
official model bundle, product identity, capability expectations, release configuration and
distribution-specific notices.

Its target product name is **Sailens**, with namespace `com.sailens` and applicationId
`com.sailens`. "YOLO" becomes model provenance rather than long-term product branding.

**Other distributions**

Future first- or third-party applications may provide Guidance, Describe, both, or neither and may
consume Sailens Android through the same source dependency. They do not need to fork the platform.

The full repository, release and Maven-publication policy is in
[distribution-model.md](distribution-model.md).

### 5.2 Configured, expected, available and runtime state are different concepts

The platform must not conflate four different questions:

1. **Configured** — the edition intends to expose a pipeline.
2. **Expected** — the edition promises that capability as part of its product.
3. **Availability / preflight** — a cheap, static check says the implementation, model source and
   statically verifiable contracts are present. It does **not** initialize the model or accelerator.
4. **Runtime state** — the real session lifecycle after the user starts work: not started,
   initializing, running or failed.

A representative shape is:

~~~kotlin
data class SailensAppSpec(
    val guidance: GuidanceSpec? = null,
    val describe: DescribeSpec? = null,
    val expectations: CapabilityExpectations = CapabilityExpectations(),
)

sealed interface PipelineAvailability {
    data object NotConfigured : PipelineAvailability
    data object Available : PipelineAvailability
    data class Unavailable(val reason: StaticUnavailableReason) : PipelineAvailability
}

sealed interface PipelineRuntimeState {
    data object NotStarted : PipelineRuntimeState
    data object Initializing : PipelineRuntimeState
    data object Running : PipelineRuntimeState
    data class Failed(val reason: RuntimeFailure) : PipelineRuntimeState
}
~~~

A null pipeline spec means NotConfigured. All-null is valid.

**Available is deliberately not "runtime ready".** Preflight may check that an implementation is
wired, a configured model source resolves, cheap metadata/shape/count checks pass, and required
static bindings such as TaxonomyId ↔ NavigationSemantics agree. It must not create a compiled model,
initialize GPU/NPU delegates, allocate inference buffers or run a probe inference merely to decide
whether a control should exist. That work stays lazy at session start, as it does today.

"Cheap" is not "shallow". Reading the TFLite flatbuffer tables from a memory-mapped model costs the
pages the tables sit on and no native runtime, and it is what turns preflight into an actual check:
*the asset exists* is passed by a model of the wrong shape, which then fails at session start —
after the person has pressed start and begun walking. SemanticModelPreflight therefore verifies that
the output tensor parses and that its class count matches the declared Taxonomy.classCount, and
reports ModelOutputUnreadable or ModelClassCountMismatch rather than a generic absence. It stops
where the evidence stops: channel *order* is not machine-verifiable without labels and stays a
manual release gate (§6.2).

Application expectations are edition-level validation, not a framework restriction. For example,
the official Sailens distribution may declare Guidance required. If its packaged semantic model is missing, its declared
taxonomy is incompatible, or another **static configuration** contract fails, that is an edition
configuration failure even though Sailens itself supports a zero-pipeline state.

Static configuration failure has build-type-specific handling:

- **debug/development:** fail fast so packaging/wiring mistakes are discovered immediately;
- **release:** enter an explicit fatal configuration state instead of crashing/restarting. The state
  must be accessible and must actively signal the failure through an available non-visual channel
  at least once.

The signal is **haptic first, then speech** — not "speech, or haptics if speech is broken". At the
moment a fatal configuration state is reached, nothing has started a TTS engine, because the app
never got to the screen that does. Treating that as "speech is unavailable" means the user gets one
buzz and is never told what is wrong. So the haptic fires immediately, because it needs no engine,
and the engine is then started so the reason can be spoken once it is ready. If it never becomes
ready, the haptic has already happened. Signalling is once per process: a LaunchedEffect restarts on
configuration change and process-death restore, and a fatal state that buzzes on every rotation
teaches the user to ignore it.

A pipeline may still pass preflight and fail when the real session initializes on a particular
device (for example a GPU delegate or output-buffer allocation fails). That is a **runtime failure**,
not a contradiction of Available. Guidance keeps the existing user-visible, retryable
analysis-start-failed path; Describe follows the equivalent request/runtime error path.

An optional but statically unavailable pipeline is not presented as a dead control. The shell either
hides it or presents an explicit edition-level explanation outside the normal action path.

The four combinations therefore route to four different places, and a Describe-only edition does not
land on the guidance screen — that screen is a start/stop control for a navigation session it does
not have, and the one thing it *can* do would not be on it:

| Guidance | Describe | Start destination |
|---|---|---|
| available | available | guidance, with a Describe action |
| available | — | guidance, no Describe control |
| — | available | the Describe screen |
| — | — | the zero-pipeline screen |

## 6. Design decisions

### 6.1 Continuous frames and on-demand snapshots are separate contracts

Guidance consumes a continuous stream. Describe is on demand and must not own or collect a frame
stream merely to obtain the current view.

sailens-camera therefore exposes two concepts:

~~~kotlin
interface FrameSource {
    val frames: Flow<ImageFrame>
    fun frames(minIntervalMs: Long): Flow<ImageFrame>
    fun releaseFrame(frame: ImageFrame)
}

interface FrameSnapshotProvider {
    fun currentFrame(maxAgeMs: Long): ImageFrame?
    suspend fun awaitCurrentFrame(maxAgeMs: Long, timeoutMs: Long): ImageFrame?
    fun openSnapshotLease(): FrameLease
}
~~~

Both are backed by the same camera session, and **demand is explicit**. Turning a camera image into
an ImageFrame copies every plane, so it happens only when something has asked for one — but asking
is not the same as running Guidance. A stream subscriber that is due a frame and a snapshot lease
are each sufficient on their own. That is what lets Describe answer while Guidance is stopped,
without capture converting frames nobody reads. A subscriber that samples the scene asks for
`frames(minIntervalMs)`: frames between its samples are not delivered, and not converted either if
nothing else wants them.

**Stream frames are lent; snapshots are given.** The plane copies come from a small pool, so
converting a frame normally reuses arrays instead of allocating about 1 MB. A frame on a stream is
the subscriber's until it hands it back with `releaseFrame`; only then — and only once every other
holder has let go too — can its arrays carry a later frame. Forgetting to release is safe: the
arrays are simply never reused. Frames a lagging subscriber never took are returned by the source
itself. A snapshot is detached from the pool instead, so Describe owns an ordinary frame it may keep
for as long as its request takes.

Describe rejects a stale snapshot. It must never silently describe a frame from several seconds ago.

A snapshot request is also bounded in time. It opens demand, waits for a frame that satisfies the
freshness bound, and gives up rather than waiting indefinitely: a person who pressed a button is
owed an answer, and "I could not see" is a better answer than silence.

Describe remains independent of CameraX: another source can implement FrameSnapshotProvider later.

### 6.2 Taxonomy and navigation semantics are separate; machine checks stop where evidence stops

ClassMapper currently mixes:

- dataset facts: class count, output order, labels;
- Guidance policy: passable, obstacle, road, traffic light, ground type, obstacle category.

It splits into:

- **Taxonomy** in sailens-vision;
- **NavigationSemantics** in sailens-guidance.

Both carry a stable TaxonomyId and class count. A Guidance binding validates the **declared**
taxonomy id and class count against NavigationSemantics during static preflight.

~~~kotlin
@JvmInline
value class TaxonomyId(val value: String)

interface Taxonomy {
    val id: TaxonomyId
    val classCount: Int
}

interface NavigationSemantics {
    val taxonomyId: TaxonomyId
    val classCount: Int
}
~~~

This does **not** prove that an opaque model's output channels really have the declared meaning.
If trustworthy model metadata contains labels, validate the exact label order too. If it does not,
channel semantics/order remain a manual release gate. A model with the right shape and class count
can otherwise run successfully while assigning the wrong meaning to classes.

The model-adjacent contract test therefore checks only what is machine-observable: shape, dtype,
layout, class count, declared taxonomy binding and any labels that actually exist in metadata. It
must never claim to verify semantic order when labels are absent. An edition may additionally pin a
human-verified taxonomy declaration to the exact model hash so replacing the weight invalidates that
manual verification.

There is no neutral NavigationSemantics fallback. Missing or machine-detectably incompatible
semantics makes Guidance statically unavailable. If the edition declares Guidance required, that is
a static configuration failure. A wrong channel order that cannot be observed from metadata remains
a release-process safety failure, not something startup validation can magically detect.

### 6.3 Detection output stays generic

Detection runners emit class id, optional label, confidence and box. ObstacleCategory belongs to
Guidance and is resolved through NavigationSemantics after inference.

NMS, tensor-layout decoding and letterbox geometry stay in sailens-vision.

### 6.4 Describe owns prompts and request policy

sailens-vlm receives a complete prompt and returns streamed text. It does not know that the user is
blind, that Sailens is a navigation product, or how stale a frame may be.

sailens-describe owns:

- system/user prompt assembly;
- current-frame freshness;
- single-flight/cancellation;
- quick-describe versus question semantics;
- result validity when generation finishes late.

A concrete runtime such as LiteRT-LM belongs in a separate implementation module when it exists.

### 6.5 Segmentation keeps one native pass

The current semantic performance red line remains:

- postprocessBackend = native_score
- outputReadTimeMs approximately 0

The native path reads the LiteRT output buffer by handle and computes argmax plus Guidance statistics
in one pass. The refactor must not introduce a second scan over the full semantic tensor merely to
make the module diagram cleaner.

The seam stays generic:

~~~text
sailens-vision    SegmentationRunner<R>(..., SemanticPostprocessor<R>)
sailens-vision    ArgmaxPostprocessor
sailens-guidance  NavigationScorePostprocessor
~~~

NavigationScorePostprocessor is the moved form of the current fused Guidance postprocessor.

### 6.6 Output arbitration: mechanism below, product policy above

sailens-output provides shared output mechanisms:

- TTS and audio focus;
- screen-reader channel handling;
- haptic primitive;
- priority/preemption primitives;
- clause buffering;
- announcement flow.

It must not know what Guidance or Describe are.

The product policy that a Guidance safety alert outranks Describe information belongs in
sailens-shell / edition composition. Guidance emits typed events/urgency; Describe emits information
results; the shell maps them onto output priorities.

What happens to a frame's decisions on the way out is Guidance's own logic and lives in
sailens-guidance (`GuidanceOutputProtocol`, `VisionFaultAlerts`), so an evaluation can run the code
that ships. It reaches speech, the motor, the screen reader and the description through ports in
Guidance's own types and does not depend on sailens-output. The policy stays behind those ports, in
the shell (`GuidanceOutputWiring`): the protocol asks whether a prompt at this urgency waits for the
description, and hands over an event, not a priority number.

Preemption is more than flushing the speech queue. Flushing removes what is already queued, but the
VLM keeps decoding, so the description resumes behind the alert and the person hears half a sentence
about scenery arriving right after "step down ahead" with no way to tell which is current. Stopping
the right description takes three things, and each is owned by one shell-wide object rather than by
a screen:

- **One SceneDescriptionCoordinator for the whole shell.** It owns the description in flight: the
  job, the token that says whether it may still speak, and the speech it has queued. The guidance
  screen preempts through it, and the Describe screen starts and cancels through it, so the
  description Guidance stops is the one actually running — whichever screen it is on. (An earlier
  iteration gave each screen its own session; a warning then cancelled the guidance screen's idle
  session while the Describe screen's description kept talking.) Preempting cancels the generation,
  invalidates the token so a chunk already decoded cannot speak, and withdraws Describe's queued
  speech, including the tail of an answer that finished decoding but is still being read out.
  Cancellation reaches the decode through VlmRuntime.shouldStop, which frees the accelerator.
- **Speech ownership is a mechanism in sailens-output.** Utterances can carry an opaque SpeechOwner,
  and `withdraw(owner)` takes back that owner's speech and nothing else: the engine can only flush
  its whole queue, so the output layer flushes and hands everyone else's utterances back in order.
  Describe can therefore cancel only Describe — closing or cancelling a description cannot cut off a
  warning that happens to be playing. Guidance, which outranks everything, still speaks with a flush.
- **The shared engines outlive every screen.** The speech engine and the description model are
  released by a SharedEngineOwner when the last screen holding a lease lets go, never by a screen on
  its way out; closing Describe used to release the engine Guidance was still speaking through.

A description speaks through the channel that was current when it started. If the channel changes
mid-way — speech turned off, a screen reader turned on — the description is cancelled rather than
finished half in one voice and half in another. The next request uses the new channel.

Only one answer owns the output at a time. An answer can finish decoding while it is still being
read out, and the Describe action comes back as soon as decoding ends, so a new request first
withdraws whatever is left of the previous answer. Otherwise the rest of a description of where the
person was would play ahead of the description of where they are now, with nothing to tell the two
apart.

Screen-reader announcements have exactly one collector, at the shell root, because the Android View
belongs to presentation and the root is the only composable that exists for as long as the app
does. Every screen publishes to the shared ScreenReaderAnnouncer. A per-screen collector drops every
announcement raised while another screen is on top — which is how a navigation warning raised under
the Describe screen used to reach no one.

Guidance-specific haptic vocabulary stays in the shell's Guidance presentation package.
SPEECH_UNAVAILABLE may remain a shared output-level signal because it describes the output channel,
not navigation semantics.

### 6.7 sailens-core stays deliberately small

sailens-core is not a new miscellaneous domain module.

It contains only stable types/contracts needed by multiple lower modules. In particular:

- LogService interface may live in sailens-core.
- FileLogService does **not**. It depends on Android Context/files and is an application-platform
  implementation; initially it belongs in sailens-shell composition.
- Trace/replay remains in sailens-guidance until a second real consumer exists.
- Sensors, depth, Stabilizer and FrameQualityAnalyzer remain in sailens-guidance for the same reason.

### 6.8 Shared preprocessing cache

Semantic and detection inference reuse one same-frame YUV→tensor conversion through
InputPreprocessCache. The cache remains a single shared runtime instance, not one cache per runner.

This belongs in sailens-runtime.

### 6.9 Runtime resource arbitration is mechanism, not pipeline policy

A future VLM and realtime vision models may contend for GPU/NPU resources.

sailens-runtime may provide a neutral resource coordinator such as acquire/release with priority and
preemptibility. It must not contain rules named after Guidance or Describe.

Which work is safety-critical and what user feedback is required when Guidance protection pauses are
higher-level product decisions. If Guidance is paused for Describe, that loss of protection must be
communicated through a non-visual channel.

The coordinator is `AcceleratorCoordinator` (`sailens-runtime` `…runtime.accelerator`), mechanism only:

- three tiers, `REALTIME`, `INTERACTIVE`, `BACKGROUND`;
- `yieldFor(tier)` opens a yield interval (intervals nest and are counted; closing is idempotent);
  inside it, no lower tier is admitted;
- `tryAdmit(tier)` returns an `Admission`, closed when the run ends, or null inside an interval of a
  higher tier. `REALTIME` is always admitted and never waits;
- a run admitted before an interval opened runs to its end: a LiteRT GPU run cannot be cancelled midway,
  and how long it takes is not bounded;
- the admission boundary is after a model's CPU preprocessing and before its inference.

Tiers are assigned above it, in the host's DI. The depth lane is `BACKGROUND` (with `LOW` GPU queue
priority) and asks for admission on every run; sem/det do not go through the coordinator, so their code
paths are the same with or without it. A VLM request will be `INTERACTIVE`, Describe opening an interval
for the request, once a VLM runtime is wired. The host binds one coordinator for all of them.

### 6.10 JNI: RegisterNatives and per-module native libraries

Move away from static Java JNI symbol names before package movement.

Target native libraries:

| Library | Module | Responsibility |
|---|---|---|
| libsailens_runtime.so | sailens-runtime | YUV preprocessing |
| libsailens_vision.so | sailens-vision | generic semantic argmax and detection postprocessing |
| libsailens_guidance.so | sailens-guidance | fused Guidance semantic scoring and connectivity statistics |

Each library registers its own methods in JNI_OnLoad. Keep rules are still required for classes
resolved through FindClass.

A shared native library in sailens-runtime must not register Guidance classes because that would
invert the module dependency.

The LiteRT zero-copy helper remains a small runtime-owned native header/helper used by the vision and
Guidance CMake builds without introducing an inverse Kotlin/Gradle dependency.

### 6.11 Configuration

Each lower module owns its own config type. Hardware detection belongs in sailens-runtime. Per-module
defaults belong with their modules. Edition/tier composition belongs in sailens-shell and the host
application.

sailens-shell never reads another application's BuildConfig directly. The host passes AppInfo,
product capability specs, diagnostics flags and OSS metadata explicitly.

## 7. Development setup: composite build, no Maven

The official `sailens-app` distribution pins Sailens Android
as a git submodule and includes it as a Gradle composite build.

~~~kotlin
includeBuild("sailens")

dependencyResolutionManagement {
    versionCatalogs {
        create("libs") { from(files("sailens/gradle/libs.versions.toml")) }
    }
}
~~~

The official app consumes coordinates such as:

~~~kotlin
implementation("com.sailens:sailens-shell")
~~~

No Maven publishing or library artifact version numbers are introduced in the current phase. The
submodule commit is the platform version boundary for a product build; the official application has
its own product release version/tag.

The distribution intentionally consumes Sailens Android's version catalog so
AGP/Kotlin/tooling stay aligned during this phase. Maven publication is reconsidered only after a
stable public SDK surface and independent consumers exist; see
[distribution-model.md](distribution-model.md).

The composite build is part of the implemented architecture and is verified against the real Android
resources, assets and CMake setup.

## 8. Licensing boundary

- Sailens Android is Apache-2.0 and ships no model weights.
- The official distribution is AGPL-3.0 under its current bundled-model choices and is currently offered free of charge and maintained on a voluntary, non-commercial basis. Its model and dataset terms, including Cityscapes restrictions, are separate from the platform's code licence; see the [official distribution repository](https://github.com/wnbotoo/sailens-app).
- The repository dependency graph, not shared source history, is the code boundary.
- Published main history is append-only. Keep released commits and tags reproducible; do not rewrite platform history or recreate the official distribution repository.

## 9. Distribution and implementation boundaries

The official app is a thin source consumer, not a fork. Its model files and product configuration belong in the distribution; the reference host uses local, ignored model files under `app/src/main/assets/`. There are no standalone domain, data, presentation, ux or guidance-ui Gradle modules. Keep the responsibilities in the modules listed in §4.1.

## 10. Release responsibilities

| Responsibility | Owner |
|---|---|
| First-run safety notice and shared accessibility behaviour | sailens-shell |
| Reusable camera, inference, perception and runtime contracts | Sailens Android |
| Product requirements, privacy policy, bundled models and licence obligations | Official distribution |
| Signing, version tags, exact-artifact validation and publication | Official distribution |

The first public release has shipped. These responsibilities remain ongoing maintenance obligations, not a checklist of unimplemented first-release work. See the [official app repository](https://github.com/wnbotoo/sailens-app) for the distribution's release policy and runbook.

## 11. Maintenance verification

Changes should preserve the implemented dependency graph and be reviewed in the scope where they have an effect. A platform change only becomes an app change after the official distribution adopts its exact commit and passes its own validation. No historical migration step is a pending task.

### 11.1 Verification by boundary

- Native binding and kernels: verify registration, array behaviour and actual handle integration on arm64 (§12.2).
- Camera and shell: verify frame ownership, fresh snapshots, permissions, accessible startup/stop and interruption handling.
- Vision and Guidance: verify model contracts, accelerator correctness, replay behaviour, ordinary prompt holds and recovery, and the same-device performance properties in §12.3.
- Describe and output: verify snapshot freshness, cancellation, single-flight requests, output arbitration and unavailable-runtime behaviour; do not introduce heavyweight dependencies into Guidance-only builds.
- Editions and distribution: verify legal zero-pipeline state, required static-configuration failures, runtime failure handling, the composite build and distribution host mirror.

### 11.2 Verification during changes

Run targeted checks as the change is developed, then the relevant repository checks before merge. A change to product behaviour, models or supported devices requires corresponding evidence; a successful build is not a safety or real-device validation result. Use §12 and the domain-specific reference documents for test and measurement details.

## 12. Verification

### 12.1 Test preservation

- Preserve meaningful test coverage; justify removals or replacements.
- Run the relevant unit tests and the full applicable repository checks.
- Test counts alone do not establish behavioural equivalence or safety.

### 12.2 Native verification has three layers

Verification covers every current JNI registration, array-kernel output and LiteRT TensorBuffer-handle integration.

Layers A and B are instrumentation tests on a physical arm64 device, not JVM unit tests: the project
builds arm64-v8a only, so an x86 emulator cannot load these libraries. They are therefore not part of
the JVM test coverage in §12.1 and do not run in a JVM-only CI.

**A. Binding coverage**

- load every target native library;
- each JNI_OnLoad/RegisterNatives registration checks and propagates failure;
- the registration tables cover all Kotlin native declarations;
- a wrong class name, method name or JNI signature makes library loading fail;
- **no library exports a `Java_<mangled>` symbol.** The entry points keep internal linkage, so
  name-based binding is not merely unused but unavailable, and the registration table is the only
  thing that can bind a method. Without this, a stale export could keep a method working while its
  table row is wrong or missing, which is the failure the layer is here to catch. Every native library must preserve the property; it is checkable with
  `llvm-nm -D --defined-only <lib>.so | grep -E 'Java_|JNI_OnLoad'`, which should show `JNI_OnLoad` and no `Java_` entry points.

This is the complete guard against the migration risk that motivated RegisterNatives: a renamed or
missed binding cannot hide until a rare code path is executed.

**B. Kernel behaviour**

- invoke all array-based native entries with deterministic synthetic inputs;
- include the float and int8 array kernels;
- exercise semantic, detection, YUV/quantization and connectivity behaviour as applicable;
- compare key outputs against documented reference behaviour where practical.

Where a kernel and its Kotlin fallback are **not** equivalent, the test pins the native values
rather than the comparison, because the native kernel is the shipping path. One such case is:
the connectivity kernel does not apply the perspective width scale that
`KotlinConnectivityStatsExtractor` applies, and is not passed the two config values it would need.
On a corridor that recedes normally the two disagree on five of nine outputs, including
`floodReachRatio`, because the flood's early-stop test consumes that same retention. This is a
pre-existing product divergence, not a refactor artefact; it is recorded in
`NativeConnectivityKernelTest` and left for a separate behavioural decision.

**C. Handle integration — model-backed**

- in the platform, a weight-free INT8 reshape graph runs on LiteRT CPU and supplies a real output handle.
  The semantic kernel checks the cropped class map and statistics against independent expected
  values for NCHW and NHWC;
- in the official distribution, real packaged float models exercise the two float handle hot paths:
  native_score and native_bbox_nms_float_handle;
- preserve their performance red lines in §12.3;
- model-backed INT8 detection handle coverage depends on an edition supplying a suitable fixture.

If an edition claims/supports int8 handle execution as a product path, model-backed integration coverage
for those paths becomes a release gate for that edition.

A manual Guidance session alone is still insufficient: it covers the current float hot paths but
does not prove every binding or array kernel.

### 12.3 Performance red lines

After runtime/vision/Guidance native extraction, validate on the same target device:

- sem: postprocessBackend = native_score and outputReadTimeMs approximately 0;
- det: postprocessBackend = native_bbox_nms_float_handle;
- preprocessing cache still reports same-frame reuse;
- no extra full semantic-tensor read is introduced.

**LiteRT 2.1.5 baseline.** All lines held on a OnePlus CPH2747 (SM8850, Android 16), on the
GPU, in a debug build of the `sailens-app` distribution pinned to platform commit `1a99f6e`, with
the Ultralytics LiteRT w8a32 NCHW exports (`docs/models.md`, "Accelerator result consistency"):

| Red line | State |
|---|---|
| sem postprocessBackend = native_score | **holds** — all 547 runs |
| sem outputReadTimeMs ≈ 0 | **holds** — 0 ms on all 547 runs |
| det postprocessBackend = native_bbox_nms_float_handle | **holds** — all 599 runs |
| det outputReadTimeMs | 0 ms on all 599 runs |
| preprocessing cache same-frame reuse | **holds** — on every frame one of the two models reports `shared_native_yuv` |
| no extra full semantic-tensor read | holds |
| handle path and array path give identical output | **holds** — `sailens-app`'s instrumented `ZeroCopyEquivalenceTest` on the GPU, 5/5 |

The same debug build with the legacy onnx2tf float16 NHWC exports (2285 frames) meets every line
too, so the lines do not depend on the model: they hold because of the fixes below. This
repository ships no weights, so the model-backed equivalence test lives in the distribution.

With LiteRT 2.3.2 and the Flutter v0.7.0 w8a32 NCHW exports, both handle paths ran on SM8850
(Android 17), with independent output-read time of 0 ms and observed same-frame preprocessing reuse.
On the same GPU inference output, the distribution's instrumented equivalence check matched the
semantic mask and statistics and the decoded detections through the handle and array paths.

**Root cause and fix.** The zero-copy pair had three independent bugs, any
one of which keeps the handle path from ever running (they masked each other, which is why none
surfaced):

1. `dlsym(RTLD_DEFAULT, ...)` cannot see the symbols: for apps targeting API 23+ bionic's
   RTLD_DEFAULT skips libraries loaded RTLD_LOCAL, `System.loadLibrary` loads RTLD_LOCAL, and none
   of the three native libraries lists `libLiteRt.so` as NEEDED (check with `llvm-readelf -d`).
   Symbols are now looked up on `dlopen("libLiteRt.so", RTLD_NOLOAD)`.
2. `LiteRtLockTensorBuffer` takes
   `(buffer, void** host_mem_addr, lock_mode)`.
3. The Kotlin `TensorBuffer` JNI handle points at the C++ `litert::TensorBuffer` wrapper, not the C
   `LiteRtTensorBuffer`. The C handle is now read from the wrapper's first member and checked with
   `LiteRtGetTensorBufferPackedSize` against the expected byte count before locking; a size
   mismatch falls back to the copying path. Reading the first member is a **known ABI
   dependency** (libLiteRt.so is built with the NDK libc++, whose `unique_ptr` stores its pointer
   first), not a contract: a changed layout would crash rather than fall back. The LiteRT version
   is pinned and `LiteRtVersionPinTest` fails on upgrade, which must be re-verified on a device.

The same-frame cache missed for a separate reason: sem and det preprocess concurrently, so a cache
that only held finished conversions never had the other model's entry yet. It converts once per
frame: the first caller claims the key and converts, the other waits at most 50 ms and copies
(`InputPreprocessCache.awaitOrClaim`).

The host check runs the real kernel sources against a fake `libLiteRt.so` with the lock and size
signatures above, loaded RTLD_LOCAL. Because of the ABI dependency
in 3, a LiteRT upgrade repeats the device check, `ZeroCopyEquivalenceTest` included.

### 12.4 Session comparison

Compare before/after traces on the same device and route:

- blocked frames;
- event counts/categories;
- average and p95 pipeline time;
- backend reporting;
- unexpected startup/unavailability states.

Trace comparison remains a coarse integration check, not a golden frame replay.

### 12.5 Structural checks

For relevant changes, verify:

- sailens-guidance has no Compose/UI dependency;
- sailens-core does not accumulate Android application services;
- no shared lower module depends on sailens-shell;
- concrete VLM runtime dependencies are not pulled into Guidance-only editions;
- explicit API compilation prevents accidental library-surface growth **in the five modules where
  it is enabled** (§4.3); the other four are not gated and their surface is reviewed by hand.

## 13. Stable architecture contracts

1. Modules use the `sailens-*` prefix; packages use `com.sailens.*`.
2. UI and composition live in sailens-shell, with Guidance policy in sailens-guidance.
3. The platform consists of nine library modules and the reference app, including the separate sailens-vlm contract.
4. Zero, Guidance-only, Describe-only and combined editions are legal configurations; configuration does not imply an implemented or validated backend.
5. Application and MainActivity belong to each host.
6. Guidance uses continuous frames; Describe uses a freshness-bounded snapshot.
7. Static preflight checks taxonomy identity and class count; model channel meaning still requires known-scene validation.
8. Platform main history remains append-only.

Use the public roadmap for future work and release records for shipped capability. The architecture reference is not a product release commitment.
