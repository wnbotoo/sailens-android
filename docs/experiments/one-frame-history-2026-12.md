# Can a previous detection cover one empty result?

[简体中文](one-frame-history-2026-12.zh-CN.md)

**Keep the current frame as the only source of this decision.** In the fixed-camera test, remembering an image conflict hides a gap when the object stays. It hides the same surface for just as long when the object has gone. The detector can return exactly the same observations in both cases.

This experiment lives in JVM tests. There is no runtime history, setting, model, or new prompt. A surface label describes image evidence. It does not establish that a route is safe.

## What counts as a gap

The first frame must have one eligible static detection, with evidence of the corresponding image conflict. The immediately following frame must actually run detection and return an empty list. A skipped detector, an intervening result, loss of permission to read, or conflicting evidence ends the attempt. A cell only changes if the current result would otherwise support a surface there. The observer can only withhold that support.

Measure age from the **first exposure**, including processing and delivery. At 150 ms the observer discards the original evidence. Repeated reads and a fresh timestamp on the next frame cannot extend it. Removing the observer clears pending evidence. Reattaching requires new observations.

## Fixed-camera results

In the controlled clock test the bench first appears at 0 ms. The first empty result is readable 10 ms after its exposure. When the bench stays, the next detection is readable 10 ms after the third exposure. When it leaves at the second exposure, count only the extra suppression caused by history.

| Exposure spacing | History active | Gap covered if present | Gap remaining | Extra suppression if gone |
|---|---|---:|---:|---:|
| 50 ms | [60, 110) ms | 50 ms | 0 ms | 50 ms |
| 100 ms | [110, 150) ms | 40 ms | 60 ms | 40 ms |

Checking only at result times misses the 60 ms gap between expiry and the next detection in the second row. The figures are controlled durations. They do not estimate how often either outcome occurs in use.

## What motion and image evidence can establish

- With a fixed optical centre and synchronised orientations, rotating the old rays corrects their projection. For a 15° turn to the right, 40 of 331 reference cells overlap the unchanged footprint. The corrected footprint matches all 331.
- Translation also depends on distance. In the test, a 10 cm lateral shift moves the image centre of an object at 1 m by about 86 pixels, versus 29 pixels at 3 m. Constant velocity can give the same inertial readings as a stationary camera.
- Matching image patches can reject a candidate. A constructed pair with identical pixels and different physical objects gives the same match. Depth inferred from those same pixels cannot distinguish this pair. An independent point measurement is supplied only in the positive controls.

## Reproduce the controls

From the repository root, run the following JVM tests. They need no recording, model weights or device.

```powershell
.\gradlew.bat :sailens-guidance:testDebugUnitTest --tests '*FixedRig*Test' --tests '*RotationCompensationTest' --tests '*HandheldTrialTest' --tests '*VisualHistoryTest' --tests '*DepthInputsTest' --tests '*DepthHistoryTest'
.\gradlew.bat :sailens-shell:testDebugUnitTest --tests '*GapSessionTest'
```

`DepthHistoryTest.prerecordedDisparities` and the three recorded-data tests require separate local inputs and skip when those inputs are absent. The synthetic controls above do not need those inputs.

## What the recordings could answer

In a separate offline review of 39 non-sealed sessions, 199 consecutive pairs had a single eligible static box followed by an empty result. At the next decision entry 150 were already too old. None of the other 49 had both exact images available. The decision timestamp bounds the time left before an authorised read. It cannot establish that the read happened.

A separate set of 210 pairs of stored full-resolution JPEGs spanned intervening decisions. They could only be used to examine matching. No pair met the minimum of eight object matches including the centre and twelve background matches. Neither the false retention rate nor the benefit on genuine misses can be estimated from these samples. Raw recordings remain outside the repository.

## Does requiring several detections add anything to tracking?

Keep the current per-frame decision. The offline counter can remember up to three consecutive hits without carrying their old positions forward. Each hit must be a single eligible static box of the same class. Adjacent boxes must overlap by at least 0.50 intersection over union. Only the newest box retains coordinates. At each association and at the first empty result, the preceding box must still be **under 150 ms old**. The 500 ms comparison changes only how long earlier hits count. The first empty result consumes the candidate.

In the same 39 sessions, a track counted as covering the last detection only if its ID survived the empty result and its last measurement matched the original frame sequence and exposure. The tracker can accumulate hits across gaps. The experiment requires consecutive hits.

| Required hits | Count window | Matching sequences ending in an empty result | Latest box under 150 ms at decision entry | Of those, already tracked from that box | Remaining after all time, qualification and track checks |
|---|---:|---:|---:|---:|---:|
| 1 | 150 ms | 199 | 49 | 12 | 30 |
| 2 | 150 ms | 30 | 4 | 2 | 0 |
| 2 | 500 ms | 30 | 4 | 2 | 2 |
| 3 | 500 ms | 2 | 0 | 0 | 0 |

The two remaining cases demonstrate why a candidate count cannot measure benefit. One empty frame contained no road or sidewalk labels, leaving no surface support to withdraw. In the other, both boxes fell outside the existing position filter and the recording lacked camera geometry. Neither had the evidence needed to use history. The rates of missed detections recovered and stale objects retained remain unknown.

### Replay the recorded comparison

Both tests are optional. For `RecordedGapTest`, set `SAILENS_OPEN_SESSIONS` to a text file listing one non-sealed regression session directory per line. Its output includes each track's ID, last measurement sequence and exposure, and stable hit count. For `RecordedConfidenceTest`, set `SAILENS_CONFIDENCE_INPUT` to a chronological tab-separated file with a header and the following columns in order.

```text
session seq capture decideNs raw label score x y w h allowed tracks accepted geometry
```

Use increasing integer session indices, the recorded sequence and nanosecond timestamps, raw detection count, eligible static class ID (−1 if absent), confidence and normalized box coordinates. Set `allowed` to 1 for a qualified frame with a fresh semantic run and the expected 1280 × 720 input rotated 90°. Use the replayed track count. The final two columns record extractor admission and geometry availability for separate inspection. Keep sequence breaks. Set `SAILENS_OPEN_RESULTS` to a fresh output directory for each run.

```powershell
.\gradlew.bat :sailens-guidance:testDebugUnitTest --tests '*RecordedGapTest' --rerun
.\gradlew.bat :sailens-guidance:testDebugUnitTest --tests '*RecordedConfidenceTest' --rerun
```

Across six desktop JVM runs, the median additional time for the two-hit, 500 ms counter over the disabled observer ranged from 3.2 to 13.3 ns per input. Each measurement averages a pass over 145,229 prepared entries. It excludes input preparation, tracking, image matching, spatial correction and delivery. It cannot establish individual frame latency or Android performance.
