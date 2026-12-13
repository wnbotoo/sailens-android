**English** | [简体中文](geometry.zh-CN.md)

# Camera geometry, ground contact and depth

How Guidance knows where the camera points, how far an obstacle's ground contact is, and how a
depth model's output is turned into a ground estimate. This document describes the code as it is;
where the two disagree, the code is the fact and this document gets corrected.

The code lives in `sailens-guidance` (`…guidance.geometry`, `…guidance.motion`, `…guidance.depth`),
`sailens-vision` (`…vision.depth`), `sailens-camera` (`CameraCharacteristicsSnapshot`) and the
shell's `CameraFactsAdapter` and `PhoneGeometryStore`.

## 1. Coordinate frames and time

- **Analysis image frame**: the upright analysis image, in which the semantic mask and detection
  boxes already share one coordinate space (letterbox cropped by `SemanticContentRegion`). All
  geometry works in this frame. Intrinsics are mapped from the sensor through CameraX's
  sensor-to-buffer transform and the analysis rotation into it.
- **Pixel coordinates are continuous**: pixel i spans [i, i+1), so the centre of a W-wide image is
  W/2, and a 90° rotation maps buffer y to upright x as `H − y`.
- **Camera frame**: x right, y down, z forward, attached to the analysis image frame.
- **Gravity**: a unit vector `g` in the camera frame pointing down, derived from the device-frame
  gravity sensor by the back camera's `SENSOR_ORIENTATION` and the frame's rotation.
- **Heading and yaw sign**: the heading is where the **phone** points, not where the user walks. It
  increases when the phone turns right. Android's rotation angles follow the right-hand rule about
  their own axes and are converted to this sign before use.
- **Degenerate view**: when the camera points nearly straight down or up, the projected optical axis
  is noise; the heading is carried over from the previous sample and no rate is claimed.
- **Time**: Guidance time is `SystemClock.elapsedRealtime()` end to end. `SensorEvent.timestamp` is
  in that base. A camera timestamp is in that base only when Camera2 reports
  `SENSOR_INFO_TIMESTAMP_SOURCE == REALTIME`; otherwise the frame's source-side receipt time
  (`receivedElapsedRealtimeNanos`, a Sailens fallback, not a Camera2 source) is used and the geometry
  is marked degraded. The time basis is traced. How well frame time and sensor time align on real
  devices is measured with the timing-sync burst ([field-capture.md](field-capture.md) §3).

## 2. Camera facts and intrinsics

Camera facts are recorded raw and resolved per frame, by the same code for a live camera and for a
recorded capture, so old captures stay usable.

- **Raw facts**: per binding, `sailens-camera`'s `CameraCharacteristicsSnapshot` (intrinsic
  calibration, distortion, lens pose, active and pre-correction arrays, pixel array, physical size,
  focal lengths, sensor orientation, timestamp source), read on every bind and never cached across
  bindings. Per frame, `ImageFrame` carries the camera timestamp, the source-side receipt time, the
  rotation and `FrameSourceGeometry` (CameraX's sensor-to-buffer transform and crop rect). The shell's
  `CameraFactsAdapter` turns the snapshot into Guidance's `CameraFacts`; a capture gives the same
  through `CaptureCameraRecord.toCameraFacts()` and `FrameFacts.of(FrameRecord)`.
- **`CameraIntrinsicsResolver`**: `LENS_INTRINSIC_CALIBRATION` when reported, else an estimate from
  `LENS_INFO_AVAILABLE_FOCAL_LENGTHS` and `SENSOR_INFO_PHYSICAL_SIZE` (the source is recorded);
  mapped through the frame's sensor-to-buffer transform, then rotated upright.
  - The transform takes **sensor coordinates**, the system in which the active array's rect is
    given, origin offset included. Calibration is relative to the pre-correction array's top-left,
    so it is moved by that array's origin first. The estimate's centre is the active array's centre
    in the same coordinates.
  - The **crop rectangle is not applied**: the models see the whole buffer.
  - With no transform, the buffer is assumed to be a centred fill of the active array, and the
    result is flagged.
  - A transform that is not an axis-aligned scale and offset (possibly with swapped or flipped axes)
    is refused.
- The simulator's camera resolves to 449.625 / 180 / 320 px (fx = fy, cx, cy) in the 360×640 class
  map, from the SM8850 main camera as recorded (4096×3072 active array, f = 2877.6 px, 1280×720
  buffer, sensor orientation 90°).

## 3. Gravity, camera geometry and motion

- **`GravityInCamera`**: device `TYPE_GRAVITY` (the reaction, pointing up) → unit down vector in the
  upright camera frame, for the back camera.
- **`CameraGeometryResolver`**: one `CameraGeometry` per frame, with its time basis, intrinsics,
  nearest gravity sample and its age, and the phone settings (§4).
  - **Unavailable** when there is no frame time, no intrinsics, no sensor orientation or no gravity.
  - **Degraded** for receipt-time alignment, estimated intrinsics or an assumed mapping, or gravity
    more than 100 ms from the frame.
- **`MotionTracker`** (pure, fed game-rotation-vector samples): the camera heading and the yaw rate.
  Within about 10° of vertical the heading is carried over (degraded) and no rate is claimed across
  that stretch. It keeps the last 128 samples and answers for the frame's time: with measured
  samples on both sides it interpolates between them; otherwise it takes the earlier sample's heading
  and rate, or, with no earlier sample, the later one's heading and no rate. The state is
  unavailable only when the nearest sample on either side is more than 200 ms away.
  **Rotation only**: translation is unknown (§8).
- **`AndroidOrientationSource`**: `TYPE_GRAVITY` and `TYPE_GAME_ROTATION_VECTOR` at
  `SENSOR_DELAY_GAME`, on a thread of their own. Started and stopped by the Guidance session itself
  (`StartSceneAnalysisUseCase`, in its `finally`), so the higher sensor rate costs nothing outside
  Guidance; reference-counted, so a session that ends late cannot switch the sensors off under the
  next one.
- **Wiring**: `StartSceneAnalysisUseCase` resolves the frame's geometry *before* processing it,
  because the ground-contact distance (§5) reads it. The motion state is read *after* the decision,
  for the record, so it cannot delay a prompt. A host without a `CameraFactsSource` binding runs
  Guidance with geometry unavailable, which is legal: every distance then stays at today's level.
- **Trace fields**: `geometryQuality`, `geometryIssues`, `geometryTimeBasis`, `gravityAgeMs`,
  `pitchDownDeg`, `rollDeg`, `intrinsicsSource`, `focalPx`, `headingDeg`, `yawRateDegPerS`,
  `orientationQuality`. Older traces parse as `none`.

## 4. Phone height

`PhoneGeometrySettings` comes from a shell-owned store (`PhoneGeometryStore`); the runtime profile
supplies only the seed, 1.3 m (chest height). Guidance reads `current()` once per frame.

| Placement | Preset height | Body-height ratio |
|---|---|---|
| chest lanyard | 1.25 m | 0.73 |
| handheld at chest | 1.20 m | 0.70 |
| waist | 1.00 m | 0.58 |

The heights and ratios are proposals, not calibrated. `PhoneGeometrySettings.of(placement,
bodyHeightCm)` gives: nothing → the seed (`DEFAULT_SEED`); a placement → `PRESET`; a placement and a
body height of 100–220 cm → `CALIBRATED`, rounded to the centimetre; a body height alone → the seed.

- **The ground-contact switch reaches Guidance at a session boundary.**
  `PerceptionProfileManager.selectGroundContact` takes effect at the next `activateSelected`,
  together with the profile, so a running session, and the config its capture records, never changes
  midway.
- **Release keeps it off.** The app sets the switch from the store only in a debug build. The only
  UI is the debug screen Settings → Diagnostics → "Ground-contact distance (experimental)": the
  switch, the placement, an optional body height, and the height in use with its source. In release
  nothing writes the store, so traces record the seed.

## 5. Ground-contact distance

Today's distance level comes from the box bottom's image position (`DistanceLevel.fromNormalizedY`).
The ground-contact estimate is computed beside it on every frame and traced; it may change a level
only when `PerceptionConfig.groundContact.enabled` and the phone height is a preset or a calibration.
Then it can only make a level **nearer**, never farther.

**Estimate** (`GroundContactDistanceEstimator`). The contact pixel is the bottom centre of the box.
β is the ray's angle below the horizon, from gravity, and `d = h / tan β` for phone height `h`. The
interval is `h(1 − Δh) / tan(β + δ)` … `h(1 + Δh) / tan(β − δ)`, with Δh = 15% for the seed or a
preset and 10% when calibrated, and δ = 2°.

**Validity**, checked in this order; an invalid contact never replaces today's level:

- `NO_GEOMETRY`: no geometry, or geometry that is unavailable or whose gravity is stale. Estimated
  intrinsics and receipt-time alignment are accepted.
- `NEAR_HORIZON`: β < 3°; the distance is ill-conditioned.
- `CLIPPED`: the box bottom is within 1% of the bottom edge; the true contact is below the frame.
- `OCCLUDED`: another detection covers the contact row across the box's central half. It must pass
  the extractor's confidence floor and its bottom must be more than 2% of the frame lower.
- `GROUND_UNSEEN`: under 30% of the strip below the contact is ground (passable or a ground type) in
  the semantic class map. The strip is 2% of the frame high and spans the box's central half. It is
  kept apart from `OCCLUDED` because it is common indoors, where reflective floors read as building.
- `IMPLAUSIBLE_BOX`: the box's implied height `H = h (1 − tan β_top / tan β)` falls outside its
  class's range under every allowed error (the height tolerance and the same ±2° gravity error the
  interval allows). Ranges (proposals, not calibrated): person 0.7–2.4 m, bicycle 0.6–2.2 m, vehicle
  0.9–4.5 m; static classes have none; a box whose top touches the frame is not judged.
  - The bound is proved, not sampled. A gravity within δ of the estimate moves the angle between
    gravity and any ray by at most δ (the triangle inequality on the sphere), so each β lies within δ
    of its nominal value, clipped to ±90°.
  - `H` is monotonic in `tan β_top` and `1 / tan β_bottom`, and linear in the phone height, so the
    extremes over those intervals enclose every allowed combination, the interior of the error cone
    included. Where the bottom ray may point straight down, `1 / tan` reaches its limit, exactly 0.
  - Treating the two rays' errors independently only widens the enclosure, so it rejects less.

**What validity does not catch.** A box cut short at the bottom (legs behind a wall) reads farther
and *taller*, not shorter, so within the tolerances it often passes. Its point estimate reads farther
than the truth; its lower bound, which carries the tolerances and is what the fusion uses, can still
be nearer than the truth (camera at 1.2 m, 25° down, a 0.9 m person truly 1.6 m away with the bottom
5 cm hidden: 1.67 m, lower bound 1.32 m, MEDIUM → NEAR). What is guaranteed is only the fusion's: the
level used is never farther than today's. The check bites on gross cases, such as a person box that
ends at the knee.

**Fusion** (`DistanceFusion`): the new level is `level(lowerBound)` with the 1.5 m / 4.0 m
thresholds; the level used is the nearer of today's and the new one when the contact is valid, the
switch is on and the height is not the seed, and today's otherwise. `DistanceEstimate` refuses to
hold a used level farther than today's. So an obstacle today's code would announce is never pushed
into FAR and dropped. Letting the estimate *lower* risk would be a separate decision on field
evidence. Events still speak in NEAR / MEDIUM / FAR, never metres.

**Config**: `PerceptionConfig.groundContact = GroundContactDistanceConfig(enabled = false, …)`. As
part of `PerceptionConfig`, a model-regression capture records it.

**Pipeline**: `ProcessFrameUseCase(frame, geometry)`. Each frame's distance context holds the
geometry, that frame's detection boxes, its class map and the config. `DefaultDepthRepository`
computes today's level and the contact on every call. Tracker-predicted frames keep the last
estimate.

**Trace**: per frame `phoneHeightM`, `heightSource`, `groundContactEnabled`; `obstacleDistances[]`,
one entry per tracked obstacle: `category`, `zone`, `contactValidity`, `lowerBoundM`, `pointM`,
`upperBoundM`, `levelToday`, `levelNew`, `levelUsed`.

**Recorded geometry and counterfactual replay.** Schema 1.4 of the model-regression record adds
`RegressionFrameRecord.geometry`, the geometry the frame was processed with: it is recorded, not
re-resolved from the sensor log, because the live pipeline uses the nearest sample *it has*, which a
replay cannot know. Replay uses it by default; a caller can supply geometry for older records. A
counterfactual replay runs a config the device did not run. The device's revokes say only which of
*its* prompts went undelivered, and a changed prompt may have been delivered after all (an upgrade
can interrupt the speech that blocked the original), so a counterfactual run states its assumption:
`UNCHANGED_AS_RECORDED` (a revoke reaches only an identical event; on the recorded config this
reproduces the device exactly, which a test checks) or `ALL_DELIVERED` (no revoke applies).

**Evaluation** (`GroundContactEvaluation`; on local captures through
`GroundContactCaptureEvaluationTest`, on synthetic captures in CI):

- Three runs: **exact** (the recorded config and geometry, untouched; it must reproduce the device),
  **baseline** (the distance explicitly off) and **treatment** (explicitly on). Baseline and treatment
  keep the recorded thresholds, use the evaluation's phone height (`-Pm3aPhoneHeight`), and run once
  under each delivery assumption; the effect is treatment against baseline *under the same
  assumption*. Only a recording made with the distance off must have its `UNCHANGED_AS_RECORDED`
  baseline equal the device.
- Geometry is the recorded one; an older capture is resolved from its sensor log, which needs the
  camera's realtime clock; a capture with neither is reported as not evaluable.
- A capture is complete only if its manifest says so, it lost no frames, the reader warned of
  nothing, and the records read match the manifest's count. Anything else is evaluated as far as it
  goes, labelled, and kept out of the pass. An empty evaluation fails.
- It counts a prompt as **heard** when the device made the identical offer and did not revoke it.
  That is a delivery proxy, not proof the prompt was played to the end: a prompt delivered by
  vibration or the status card alone, or speech that started and was then cut off, counts too (the
  report keeps the word "heard"). Other prompts have unknown delivery and are counted apart.
  The comparison tracks key, priority, NEAR and direction separately. A change to NEAR can count
  even when the words stay the same. Either NEAR or CRITICAL sets a minimum rate of 1.65× for built-in
  obstacle speech. Screen readers and the status card use the same text without a speed override. `SceneEventStringsTest` checks that the base message takes no parameters.

## 6. Depth input transform and ground fit

**Model contract** ([models.md](models.md), "The `depth` contract"). Input RGB in [0, 1] with the
model's own normalisation inside it, fixed shape; output relative disparity (larger = nearer), one
channel, the input's size; layout resolved from the tensor shape as for sem/det. The resize is part of
the contract, not of the model: `PAD_KEEP_ASPECT`, the native preprocessing's letterbox. There is no
class order to get wrong; the equivalent risk is **inverse output** (depth instead of disparity), which static
preflight cannot see, so the ground fit checks the slope's sign on every frame and refuses an inverted
model. The rule for whatever consumes depth: a configured but broken depth model is never worse than
none. A failing, stale or inverse-output model leaves Guidance running as without it, and a failure
never turns into "no obstacles".

**Depth input transform** (`sailens-vision` `…vision.depth`). The mapping between the analysis image
and the model tensor is part of the model's configured contract, because every disparity sample is
turned into a ray.

- The transform knows three `ResizePolicy`s: `STRETCH` (resize without keeping aspect),
  `CROP_KEEP_ASPECT` (centre crop to the tensor aspect, then resize) and `PAD_KEEP_ASPECT`. The depth
  contract fixes `PAD_KEEP_ASPECT`, because that is what the native preprocessing writes; the other two
  serve the fit's tests and offline experiments.
- `DepthInputTransform.create(analysis size, tensor size, policy)` gives `toTensor*` / `toAnalysis*`
  and `covers`. `scaleX ≠ scaleY` is allowed (stretch); it only has to be known.
- **All geometry is done in analysis-image pixels.** Ground-fit samples are analysis-image pixels
  `p`; `q = g · K⁻¹ p` uses the analysis-image intrinsics `K`; the disparity for `p` is read from the
  tensor at `toTensor(p)`. Nothing works in tensor pixels, so no tensor-space intrinsics are needed.
- Pixels where `covers(p)` is false (cropped away or padding) are **unknown**: never interpolated or
  extrapolated into ground, above or below. `DisparityMap.sampleAt(u, v)` is bilinear, returns null
  where the model did not see the point, and interpolates only between content pixels. A tensor pixel
  is content when the native kernel wrote image data into it, `[ceil(pad), ceil(pad + content))`, and
  its centre lies inside the content, `< pad + content`: the first column is `ceil(pad)`, the last
  `ceil(pad + content − 0.5) − 1`, rows alike. So padding never blends in, even when it is fractional
  (540×960 → 224×392 pads 1.75 px) or a half pixel (a centre exactly on the open right end is padding).
  `DepthContentRuleNativeTest` holds the rule to the native kernel on device, at five paddings and the
  four rotations.

**Ground fit** (`…guidance.geometry` `GroundFitter`, Kotlin):

1. Sample the image below 40% of its height on a coarse grid. Far ground is where a small step or a
   gentle slope stays within the inlier threshold, and sampling it would bend the fit (a 15 cm curb's
   far road pulled `t` from 0.20 to 0.10).
2. With `q = g · r` per sample, RANSAC `disparity = A·q + t` with a 4% threshold, over both slopes. A
   better negative slope means inverse output and makes the observation invalid.
3. **Every decision uses the depth ratio `(d − t)/(A·q) = Z_ground/Z`**: the inlier test, the above /
   below labels and the recession check. Relative-depth models output `a/Z + b` with a and b free per
   frame; a residual relative to `d` itself lets a large b hide a 15 cm curb or a 1.5 m drop, while
   the depth ratio is unchanged by any a and b.
4. **The ground is the plane under the user.** Samples are ordered nearest first and grouped into 20
   bins. A candidate's run is the unbroken sequence of bins, from the nearest outward, in each of
   which it explains at least half of the samples; it ends at the first bin where it explains fewer.
   The candidate is scored by its inliers within that run (not by the number of bins), and a tie goes
   to the candidate with fewer inliers outside the run. The refit uses only the run's inliers, and the run must span at least 25% in
   depth, else the result is `NO_SUPPORT`. Ranked by total inliers instead, the floor of a drop being
   approached becomes "the ground" once it fills more of the view. Selection and refit are
   deliberately redundant: each alone handles the approach.
5. **Support-switch guard.** The guard counts as another level only cells at least a quarter of the
   camera height below the fitted ground: depth ratio `Z_ground/Z ≤ 1/(1 + 1/4)`, −0.2 or less, which
   holds for any camera height, so no phone height is read (`SupportGuardRule.QUARTER_HEIGHT`). When
   more than half of the cells the last valid fit saw that far below now read as ground (on a grid
   where at least 2% was that far below), the result is `SUPPORT_SWITCH`, which is unknown: relative
   depth cannot tell "stepped down" from "looking over the edge". It is released when a fit sees
   another level that far below its own ground again (2% of the grid), or a new session starts — not
   after some number of fits, because a user standing at the edge gives any number of identical frames.
   Only a translation estimate could release it otherwise. Shallower levels arm nothing and release
   nothing: on the reference model a few metres of flat floor or pavement read that deep (−0.13 to
   −0.2), which armed the guard on flat ground and then held it for hundreds of fits; a single step or
   a curb is that shallow too, and is not guarded.

   What it does and does not establish (`GroundFitterTest`, noise-free disparity, 1.3 m, 25° down):
   - Approaching drops of 0.6 m and more, slowly or at walking pace, it switches once only the floor
     is in view; so does pitching the phone up at the edge until only the floor is in view.
   - Drops of 0.4 m and less are not caught on a slow approach, under this rule or under the label
     threshold it replaced: one fit just before the near ground runs out takes a line across both
     levels, sees nothing below it and clears the history. At walking pace a 0.4 m drop is caught or
     not depending on where the fits fall.
   - It is only as deep as the model reads the drop: a 1.5 m drop read with half its depth difference
     is caught, with 45% it is not.
   - Seeing two levels again ends the suspicion; it does not prove the nearer one is the user's. A
     further drop beyond the floor of the first releases the hold with the user still at the top, and
     a floor that ends in a further drop is not caught at all.
   So a `VALID` observation says this frame's candidate plane fits, not that it is confirmed to be the
   one under the user: a reader that needs that needs evidence of its own. A navigation decision that
   reads depth has to be validated on these known failures itself -- a passing fit clearing the
   guard's history, a drop read shallow, more than one level below -- before it relies on the guard;
   `VALID` is no confirmation of the user's level.
6. **A flat line is no ground**: a wall filling the view fits one too, and the run-span check rejects
   it.
7. **Labels** above / below ground by signed depth ratio (3× the threshold); metric height of a pixel
   above ground `h − Z · q` with `Z = A·h / (d − t)` (`GroundObservation.heightAboveGroundM`).
8. **Gravity agreement**: a free 3-parameter plane on the inliers must lean within 10° of the
   direction gravity predicts, with a slope 0.75–1.33 times the predicted one. **Confidence** is the product of inlier ratio (0.2 → 0.6), agreement (×0.5
   when it fails) and the stability of ground coverage over the last 3 fits.

**Validity**: `VALID`, `TOO_FEW_SAMPLES`, `DEGENERATE_VIEW` (camera pointing straight down),
`NO_GROUND`, `NO_SUPPORT`, `SUPPORT_SWITCH`, `INVERSE_OUTPUT` or, for metric depth only,
`METRIC_INCONSISTENT`.

The transform and the fit are pure JVM code, exercised by the simulator's synthetic disparity
(`renderDisparity`, `a/Z + b`, through any transform).

**The depth lane** (`…guidance.depth.geometry` `DepthGeometryLane`) runs the model and the fit beside
Guidance. **Nothing decides on it**: its observations reach the `DEPTH_GEOMETRY` capability, the trace,
the debug views and the debug capture's depth evidence, and no input of `ProcessFrameUseCase`, `AnalyzeSceneUseCase` or
`DecideEventsUseCase` (I1). Depth evidence never shows that the lens is clear, the picture usable or the
way passable, and never raises a qualification or lowers a risk (I6): whatever uses it later starts from
that rule. `DepthLaneInvarianceTest` (every scenario under every golden configuration, with a sound, an
inverted and a failing model) and `DepthLaneSessionTest` (every session script) run each case with and
without the lane and compare the results, and the user's timeline, line for line.

- **Switch.** `DepthGeometrySwitch`, read once at a session's start; off by default, switched only by
  the debug settings. It is not a `PerceptionConfig` field: the lane is no input to a decision, and
  turning it on must not change what a capture says the pipeline ran. Cadence and limits come from the
  host's runtime profile (`DepthGeometryConfig`: 3 Hz, 1 Hz under `MODERATE` heat, stale after 2 periods,
  30 failures in a row stop it).
- **Ownership.** One lane for the app (a Koin `single`), holding only the tail of a barrier chain; there
  is no "current session". `StartSceneAnalysisUseCase` starts a `DepthSession` after sem (and det)
  initialised, keeps the handle, reads its snapshot on every frame and stops it in its flow's `finally`,
  before the trace closes. Guidance never waits for the lane: the start returns at once.
- **Barrier chain.** A session's `done` completes when its own job has ended and the previous
  session's `done` has; a session initialises its runner only after that. The runner is released in the
  job's `finally`, so a new session compiles only after every earlier one let go of its model, even when
  a session in between was cancelled before it ran. Each session has its own runner and fitter.
- **One run** (the lane's own `frames(333)` subscription): skip, and give the frame back, when the lane
  has stopped, the device is hot (`SEVERE` pauses; `MODERATE` keeps 1 Hz by frame time), the
  coordinator is yielding to a higher tier, the main pipeline has no baseline yet or its latest is
  unqualified, or the frame's own geometry is unavailable. Otherwise the attempt begins (a run id), the
  native preprocessing reads the frame and **the frame goes back in its `finally`**, before admission,
  inference and the fit (I7); a native failure is `preprocess_unavailable`, never an OpenCV fallback.
  Admission (`AcceleratorCoordinator.tryAdmit(BACKGROUND)`), inference on the GPU at `LOW` queue
  priority, a non-finite output is a failed run, then `GroundFitter.fit` on a dispatcher of one thread.
  A producer that does not run on the accelerator (`DepthProducer.needsAccelerator` false) neither
  pauses for a yield nor waits for admission.
  A frame the source replaced while the lane was busy never reaches it, so there is no "busy" skip.
- **Accounting.** Every step a record or the snapshot shows is under the session's own lock: `begin`
  gives the run id, `commit` publishes the snapshot together with the attempt's `depth_run` record, and
  `seal` (the stop) closes the session and writes its closing record, which carries the attempt in
  flight. So every attempt is settled exactly once, the closing record is its session's last, and a run
  that returns after the stop publishes nothing. The records go through the trace's ledger and are
  refused once their trace session has closed ([trace_metrics_guide.md](trace_metrics_guide.md),
  `depth_run`).
- **Failures stay in the lane.** Every `Throwable` but cancellation becomes the session's state
  (`init_failed`, `run_failed`, `model_unreadable`, ...), never an error of the Guidance flow; a
  cancellation is rethrown. The lane's jobs are children of its own supervisor, not of the flow.
- **Capability** (`DepthGeometryCapability`, first match wins): no session or no model → not configured;
  `model_unreadable`; `preprocess_unavailable`; `init_failed` / `run_failed`; `initializing`;
  `paused_thermal` / `paused_yield`; no observation yet, or one older than 2 periods by measurement time
  (or on another time basis) → `stale`, with the last skip reason; a fresh observation on degraded
  geometry → degraded; else available. What the fit found (no ground, inverted output, a support switch)
  is the observation's content, not a failure of the capability. The age is the main frame's time minus
  the observation's measurement time (a model's is its frame's), so it can be negative; it is judged by
  its size.
- **Debug views** (debug builds). The switch is on the ground-contact distance screen. The debug panel
  has a depth line: the capability, then the latest run's number, age, the fit's validity and label
  shares, its timings and the model's shape. The `GROUND_GEOMETRY` overlay draws the latest valid fit
  while the capability is fresh (available or degraded): ground green, above ground red, below ground
  blue, unknown not drawn. The label grid covers the whole analysis frame, so the overlay is the whole grid
  stretched to the frame's shape, never cropped to the grid's. The replay report has the `depthRuns` and `depthMs` lines
  ([trace_metrics_guide.md](trace_metrics_guide.md)).
- **Depth evidence** (debug builds). A field capture can also record each run's planes, the geometry it
  used, its output and its fit (`DepthEvidenceRecorder`, fed by the lane under the same guard as any
  observation: a recorder that fails changes nothing the lane does or records), so that a PC can redo the
  preprocessing and the model and the JVM the fit ([field-capture.md](field-capture.md) §11).
- **Sources, times and what a reader gets.** The lane runs a `DepthProducer` (in the app the model,
  `LiteRtDepthProducer`). Its maps are `DepthMap`s of a `DepthKind`, and the lane and the fit branch on
  the kind only, never on the producer: `RELATIVE_DISPARITY` (`DisparityMap`, a model's `a/Z + b`). A map
  carries `DepthTimes`: when it was measured, the moment of the view its pixels belong to, and which
  measurement it is (`MeasurementKey`). A model measures and views at its frame's time, and each run is a
  new measurement, keyed `(generation, runId)`. The fit's gravity and intrinsics are resolved at the view
  time; the age counts from the measurement time. Each main frame carries one `DepthReading`
  (`SceneResult.depthReading`): the capability, the kind and its scale basis, the observation's id
  `(generation, runId)` and times, the view's geometry (`DepthViewGeometry`: intrinsics, gravity, the
  grid, the phone the settings describe), the observation, and `DepthCells` -- each cell's depth along
  the optical axis at its centre and its height above the fitted ground, for relative depth in units of
  the assumed phone height, with the share of the cell that was seen. Frames that read one run share its
  observation, view and cells, which are never copied or written. A cell's value is a point observation
  at its centre, and its coverage is what was seen, not what is free. Nothing reads a `DepthReading` to
  decide anything.
- **Metric depth** (`METRIC_DEPTH`, `MetricDepthMap`: Z along the optical axis in metres, from a source
  such as an AR depth API or a time-of-flight sensor; none ships, the simulator has one). The fit reads
  it as `1/Z`, which is a = 1 and b = 0: the same thresholds, labels and guard, `A = 1/h` and `t = 0`.
  So it measures the phone's height, `1/A`; a `PhoneHeightCheck` sets that beside the setting's for the
  trace, the debug panel and the reading, and nothing else uses it. A fit whose shift is more than 1.5 %
  of the inverse depth it predicts at its run's median is `METRIC_INCONSISTENT` (a range offset of 5 cm
  gives about 2.3 %); a depth wrong by a constant factor passes, and so the check says nothing of the
  scale. The depth image is placed by the mapping the source reports (`DepthSourceMapping`): it can have
  another aspect than the camera image and be a crop of it, but once upright it must be a scale per axis
  and an offset; anything else is refused, and the capability is `Unavailable(mapping)`. What it does
  not cover, a hole, a pixel below its confidence threshold, and a mixed pixel between two depth jumps
  of more than 10 % are unknown, and nothing is interpolated across them. A map more than 80 % unknown
  measured nothing: the attempt is `no_measurement`, no failure, and does not refresh the last
  observation's time; the capability names it (`stale`, `no_measurement`) once that observation ages
  out. A metric map with no view time, or a map whose view is more than a period from its frame's time,
  is `depth_time_mismatch`. Both post-inference skips restore running and end a failure streak, without
  replacing the last observation or refreshing its time. A measurement older than its view (a source
  that reprojects one measurement into later views) is
  placed at the view and aged from the measurement, under one measurement key. A source that cannot say
  when it measured is never fresh. It does not use the accelerator. Its cells are in metres, heights
  `1/A − Z·q`.

## 7. Simulator

`sailens-guidance/src/testFixtures/java/com/sailens/guidance/sim/` runs scripted walks through a
synthetic world on the JVM, deterministically. It is in the module's test fixtures so that other
modules' tests can use it as well; the tests that run it, such as `SyntheticSceneTest` and
`ScenarioGoldenTest`, are in the module's `src/test`.

- **`SyntheticScene`** is the physical truth: the camera of §2, a pose (camera height, pitch below
  horizontal, distance walked), and a world of ground patches at given heights, upright boxes and a
  far background. A ray-cast renderer turns it into what the models would report: the class map and
  detection boxes (a box can be detected only above a height, for a person behind a wall).
  `Scenario.facts(i)` gives the raw facts a capture of the same frame would hold (camera record,
  frame record with sensor-to-buffer transform, gravity samples), so the geometry resolves a scenario
  exactly as it resolves a recording. `SyntheticSceneTest` checks that the two describe one camera.
- **`GuidanceSimulator`** runs the whole `StartSceneAnalysisUseCase` path, wired by
  `SimulatedPipeline` as `DomainBindingsModule` wires the app, with fakes only for the two models, the
  clock and the stationary flag. Two substitutions are forced by the JVM, because the native libraries are
  arm64-only: connectivity runs on the Kotlin fallback, not the native kernel (the two differ on a
  narrowing corridor; see the connectivity note in [architecture.md](architecture.md)), and semantic
  stats come from the Kotlin extractor. The goldens' blockage, width and flood figures are the
  fallback's.
- **Depth.** `SimulatedPipeline(depth = SimulatedDepthModel())` adds the depth lane (§6): the real lane
  and ground fit with a depth model that reports `renderDisparity` of each frame's own pose and world,
  on the lane's own threads, unsynchronised with the pipeline. `SimulatedDepthModel` can also output
  depth instead of disparity, fail its initialization, or report the device hot. With
  `metric = SimulatedMetricDepth(...)` the lane's source is a metric one instead (`renderMetricDepth`,
  Z by the same ray cast), on a depth image of its own aspect placed by its reported mapping, with the
  faults such sources have: holes, low confidence, quantization, range scale and offset, mixed edge
  pixels, one measurement held across frames, an old or untimed measurement, a view off its frame.
  A held measurement caches its depths, holes and confidence; neighbouring known samples of one
  surface form triangles reprojected with a z-buffer. It never renders the later world: holes, depth
  edges and newly visible regions stay unknown until another measurement.
- **Goldens**: `sailens-guidance/src/test/resources/scenarios/<name>.golden.txt`, headed by the
  scenario's description, then one line per frame: decided events (key, priority, parameters),
  tracked obstacles (category / zone / distance), ground recognition, the connectivity figures and
  `geometry=<quality>/<pitch>`, rounded to 4 decimals. `ScenarioGoldenTest` fails on the first
  differing line. `<name>.m3a.golden.txt` is the same scenario with the ground-contact distance on (a
  1.3 m chest preset), with each obstacle's distance evidence (`GroundContactScenarioTest`); with the
  distance off the plain goldens are unchanged. After an intended change, regenerate both kinds and
  commit the diff with the change:
  `gradlew :sailens-guidance:testDebugUnitTest --tests "*ScenarioGoldenTest*" --tests "*GroundContactScenarioTest*" -PupdateGoldens`.
- **Edge scenarios**: `EdgeScenarios` holds the scenarios at the edges of what Guidance is given:
  obstacles in each zone, a narrowing and a blocked path, a flickering class map, single-frame and
  vanishing detections, detection limited in rate, frames lost, frozen, received late or failed by a
  model, a covered lens and the dark. They are scripted with the perturbation fields of
  `ScenarioFrame` (lighting, delivery, what each model sees, model failures, receipt lag), each of
  which defaults to the undisturbed frame. `EdgeScenarioGoldenTest` produces their goldens, in the same
  directory and format as above, except that a frame that is lost or that a model fails on has no
  line (its sequence number is skipped); a run that the pipeline ends by throwing keeps the lines
  before it, and the test, not the golden, asserts how it ended. Each test also asserts that its
  scenario reaches the path it is there to exercise. They are not in `Scenarios.all`, where every
  frame must have a result. Regenerate:
  `gradlew :sailens-guidance:testDebugUnitTest --tests "*EdgeScenarioGoldenTest*" -PupdateGoldens`.
- **Session timelines**: whole Guidance sessions, from the start pressed to the stop, through the
  real pipeline and on through the shell: the alerts about Guidance itself and the safety state they
  derive (`GuidanceSystemAlerts`), the delivery of each frame's prompts (`GuidanceOutputWiring`), the
  run sequencer, the motor's arbiter, the shared engines' owner and the screen's UI state. They are
  produced in the shell's tests (`sailens-shell/src/test/java/com/sailens/shell/sim/`), because those
  classes are internal to the shell and the dependency runs from the shell to Guidance; the shell's
  tests reach the simulator through Guidance's test fixtures. Four pieces of glue that need an
  Android `Context` are mirrored in the tests instead of run: the guidance screen's view model, the
  motor manager's calls onto its arbiter, the event-to-announcement mapping and the engines' release
  in the DI module. Doubles stand only at the devices: the speech engine (it keeps the rules of
  `SpeechManager` and `UtteranceSettlement`, not their timing), the vibrator, the scene description
  and the screen reader. Time is virtual; every shell coroutine runs on one queue that the test
  thread drains, the pipeline still runs on `Dispatchers.Default`, and the two meet only at
  handshakes, so a session runs the same way every time. Each session is
  `sailens-shell/src/test/resources/timelines/<name>.timeline.txt`: its description, its settings,
  then one line per thing that happened, at its millisecond since the start was pressed, in the order
  it happened: the script's actions, the frames (one with events or a new qualification has its own
  line, the quiet ones in between are merged; one the camera handed over late has its own line with
  `lag=`, how much earlier it was received), the safety state (with `hold=`: whether ordinary prompts
  are held after a stop, since when, and the fresh results counted; `released=` on the result that
  ends a hold), the alerts, each prompt's outcome
  and cooldown receipts, every call the devices got and what they answered, and the state the alerts
  write on the screen. Ids are numbered by first appearance; no line has a wall-clock time or a
  floating-point number. `SessionTimelineTest` fails on the first differing line, and checks what
  each session is there to reach. `SimulatorMirrorPinTest` hashes the mirrored code, and the build
  makes those files inputs of the test task, so any change to them fails it until the mirror is
  checked against the change. Regenerate:
  `gradlew :sailens-shell:testDebugUnitTest --tests "*SessionTimelineTest*" -PupdateGoldens`.
- **The goldens pin behaviour; they do not endorse it.** A person standing still 3 m away is MEDIUM
  or FAR depending only on pitch and phone height; an indoor floor read as building gives a CRITICAL
  "blocked" before "ground unrecognized"; a 15 cm curb down to the road is invisible; walking to a
  1.5 m drop drives blockage to 1.0 without a prompt; a person whose lower body is hidden by a wall
  reads FAR for the whole approach. With the ground contact on, no scenario's decided events change;
  levels do (a person 3 m away at about 29° down stays MEDIUM where today's level says FAR, and the
  parked car becomes NEAR about 0.25 m sooner).

## 8. Rules for geometry and why it is built this way

**Rules for every geometry consumer**

- **Raise before lower**: a new estimator may keep or raise risk relative to today's behaviour;
  letting it lower risk is a separate, evidence-backed decision.
- **Freshness**: every observation carries a timestamp and a validity window, and consumers check
  it. Nothing stale produces a new prompt or direction.
- **Fallbacks are explicit and traced**; a fallback that would change navigation meaning must be
  proven equivalent or degrade the result.
- **Performance**: no per-pixel objects, no `List<Point>` in hot paths; reuse buffers under the
  frame- and mask-pool ownership rules; one JNI call per frame per kernel.
- **Symmetry**: components with state implement `reset()` wired through `StopSceneAnalysisUseCase`.

**Why ground contact and gravity.** A PC experiment on DIODE and Cityscapes
([experiments/geometry-probe-2026-09.md](experiments/geometry-probe-2026-09.md)) found:

- Relative disparity alone cannot tell a floor from a wall (every plane is linear in disparity); on
  frames without a floor it still labelled about half the lower image as ground. With gravity, that
  dropped to about 20%.
- Phone-height error propagates linearly (±15% height → ±15% distance), and 2° of gravity error adds
  about 5 points: phone height is a calibration problem, not a constant.
- Obstacle distance extrapolated from depth is unreliable and biased *far*, the dangerous direction;
  distance has to come from the ground contact, and an occluded or clipped contact fails the same way,
  hence its own validity checks.
- Geometric indoor floor segmentation is weak (IoU about 0.33): it supplements the semantic model
  rather than replacing it.

**What a phone without visual-inertial odometry can know.** Gravity and rotation over a few seconds
are reliable. Translation and velocity are not (double-integrated acceleration drifts, and the step
detector needs a permission Sailens does not request), and device yaw is not walking direction for a
handheld phone. Hence `MotionTracker` is rotation only, and nothing fuses metric evidence across
frames while the user moves.

**Licensing.** No Project Guideline code is copied; if that ever changes, its copyright and licence
headers stay and `NOTICE` is updated. No weights, sound assets or datasets enter this repository; the
scripts under `scripts/experiments/geometry_probe/` are Sailens code. The depth model is
bring-your-own; a distribution that ships one reviews its licence and training-data terms (Depth
Anything V2 Small is Apache-2.0, and its training data includes datasets with research-use terms).
