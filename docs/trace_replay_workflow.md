**English** | [简体中文](trace_replay_workflow.zh-CN.md)

# Trace / replay workflow

## Purpose

This reference describes developer diagnostics and replay for evaluating pipeline behavior and performance from recorded evidence. Trace fields on the current platform branch may be newer than those in released APKs; record the code, model and device versions when analysing them.

## Current implementation

For what each metric means, how it is computed, and how to read it when tuning, see
[`trace_metrics_guide.md`](trace_metrics_guide.md).

- `StartSceneAnalysisUseCase` creates a fresh `sessionId` at the start of every analysis session.
- Recorded full pipeline results contain these `frame trace` fields (stale frames rejected before analysis are not full pipeline results):
  - `sequenceNumber`
  - `frameTimestamp`
  - `frameWidth` / `frameHeight`
  - `droppedFramesSinceLast`
  - `processFrameMs`
  - `inferenceMs`
  - `analyzeSceneMs`
  - `decideEventsMs`
  - `totalPipelineMs`
  - `obstacleCount`
  - `eventCount`
  - `isBlocked` / `isNarrowing` / `isRoadDangerous`
  - `messageKeys`
  - `frameQuality` / `frameQualityClassified`, `qualification` / `qualificationReasons`,
    `capabilities`, `receiptToDecisionMs`, `receivedElapsedMs` (see
    [Qualification and alerts](trace_metrics_guide.md#qualification-and-alerts))
- Every alert given or offered records a `guidance_alert` in the session open when it is recorded,
  numbered by `seq`: the vision faults' and, from the shell, a stall, a failure, an interruption and
  speech going unavailable.
- Every change of the safety state or a fact behind it records a `safety_state`, numbered by `seq`;
  the one kept from before the session opened is its first, right after `session_start` (see
  [Safety state](trace_metrics_guide.md#safety-state)). While ordinary prompts are held after a stop
  it carries `hold`, and the record that releases them `holdReleased`;
  `scripts/capture/hold_releases.py TRACE.jsonl` checks each release against the records before it.
- At session end a `session summary` is emitted:
  - `totalFrames`
  - `droppedFrames`
  - `totalEvents`
  - `blockedFrames`
  - `dangerousFrames`
  - `avgProcessFrameMs`
  - `avgInferenceMs`
  - `avgTotalPipelineMs`
  - `p95TotalPipelineMs`
  - `maxTotalPipelineMs`
  - `closedElapsedMs`, `guidanceAlertCount`, `safetyStateCount` (with
    `session_start.openedElapsedMs`: the window the trace observes, and how many alert and state
    records it should hold)
- The domain layer has minimal offline replay:
  - `TraceReplayParser` — structured parse of `trace_<sessionId>.jsonl` via
    `kotlinx.serialization.json`
  - `BuildTraceReplayReportUseCase` — builds the aggregate replay report
  - `ListTraceSessionsUseCase` — enumerates stored sessions
  - `LoadTraceReplayReportUseCase` / `LoadLatestTraceReplayReportUseCase` — load a specific or the
    latest report
  - `EvaluateTraceReplayBudgetUseCase` — emits budget warnings for a replay report
  - The report can output:
    - `totalEvents`
    - `blockedFrameRate`
    - `dangerousFrameRate`
    - `avgProcessFrameMs` / `avgInferenceMs` / `avgTotalPipelineMs`
    - `p95TotalPipelineMs` / `maxTotalPipelineMs`
    - `errorCount`
    - `uniqueMessageKeys`
    - `qualificationFrameCounts`
    - `guidanceAlertCounts`: the alerts the session recorded, with whether those records are complete
    - `safetyTimeline`: how long each safety state held within the window, the time whose state is
      unknown, and whether the state records are complete
- The debug diagnostics UI provides these entry points (not official release-user features):
  - **Trace sessions** page — browse stored sessions
  - **Trace replay report** page — detailed metrics for a chosen session
  - Refresh the session list from the page
  - Load the latest trace report
  - Load a replay report per session
  - Copy the current report summary to the clipboard
  - Export the session's raw `trace_<sessionId>.jsonl` through the system share sheet
- The live debug panel is wired to the runtime budget:
  - current `totalPipelineMs`
  - current `process / analyze / decision` split
  - `avg / p95 totalPipelineMs` over the last 30 frames
  - dropped-frame rate over the last 30 frames
  - the same budget state replay uses

## File locations

Runtime trace output directory:
- `files/traces/` under the app's private directory

File format:
- `trace_<sessionId>.jsonl`
- One JSON record per line, in order:
  - `session_start`
  - many `frame`
  - optional `overlay_render`
  - optional `prompt_outcome` (one per offered prompt)
  - optional `guidance_alert` (one per alert given or offered)
  - `safety_state` (the one kept from before the opening right after `session_start`, then one per
    change)
  - optional `error`
  - `session_summary`

## What this supports today

1. Viewing key performance metrics for recent traces in the debug session list / report pages
2. Observing average and p95 latency on real sessions
3. Estimating frame loss under `DROP_OLDEST`
4. Comparing model sizes, delegates, thresholds, and pipeline strategies
5. Feeding input samples to later offline replay and evaluation scripts
6. Sharing raw JSONL to a computer, an annotation tool, or a batch evaluation script
7. Spotting budget overruns live, while running

## Scope and interpretation

Trace replay reconstructs statistics and safety states from recorded events; it does not rerun inference on camera images. For image reprocessing or prompt validation, use the capture data and workflow in [Field capture](field-capture.md). Comparisons should record the build, models, device, scene and configuration. Missing fields are not evidence of zero faults. Review logs for sensitive information before sharing and do not publish unredacted field recordings. Future work is tracked in [ROADMAP.md](../ROADMAP.md).
