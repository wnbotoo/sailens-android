[English](trace_replay_workflow.md) | **简体中文**

# Trace / Replay 工作流

## 用途

本文记录开发者诊断与回放流程，便于依据记录分析双模型管线的性能与行为，而非依靠主观体验。当前平台分支的 trace 字段可能晚于正式发行 APK；分析时应记录代码、模型与设备版本。

## 当前实现

详细指标含义、计算方式和调优判断见 [`trace_metrics_guide.zh-CN.md`](trace_metrics_guide.zh-CN.md)。

- `StartSceneAnalysisUseCase` 会在每次分析会话开始时创建一个新的 `sessionId`
- 被记录的完整管线结果包含以下 `frame trace` 字段（分析前拒绝的过期帧不属于完整管线结果）：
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
  - `frameQuality` / `frameQualityClassified`、`qualification` / `qualificationReasons`、`capabilities`、`receiptToDecisionMs`、`receivedElapsedMs`（见[资格与告警](trace_metrics_guide.zh-CN.md#资格与告警)）
- 每次给用户或试图给用户的告知记一条 `guidance_alert`，归入记录它时打开着的那段会话，按 `seq` 编号：视觉故障的告知，以及 shell 发出的卡死、出错、中断和语音失效告警
- 安全状态或它背后的事实每变化一次记一条 `safety_state`，按 `seq` 编号；会话打开之前保留的那条紧跟在 `session_start` 之后，作为第一条（见[安全状态](trace_metrics_guide.zh-CN.md#安全状态)）。停止之后普通提示被挡着时它带 `hold`，释放它们的那条带 `holdReleased`；`scripts/capture/hold_releases.py TRACE.jsonl` 按之前的记录逐次核验每次释放
- 会话结束时会输出 `session summary`：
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
  - `closedElapsedMs`、`guidanceAlertCount`、`safetyStateCount`（与 `session_start.openedElapsedMs` 一起：trace 能观测的窗口，以及它应有多少条告警记录和状态记录）
- 域层已补齐最小离线 replay 能力：
  - `TraceReplayParser`：基于 `kotlinx.serialization.json` 结构化解析 `trace_<sessionId>.jsonl`
  - `BuildTraceReplayReportUseCase`：生成 replay 聚合报告
  - `ListTraceSessionsUseCase`：枚举已存储会话
  - `LoadTraceReplayReportUseCase` / `LoadLatestTraceReplayReportUseCase`：加载指定或最新报告
  - `EvaluateTraceReplayBudgetUseCase`：对 replay 报告给出预算 warning
  - 报告可输出：
    - `totalEvents`
    - `blockedFrameRate`
    - `dangerousFrameRate`
    - `avgProcessFrameMs` / `avgInferenceMs` / `avgTotalPipelineMs`
    - `p95TotalPipelineMs` / `maxTotalPipelineMs`
    - `errorCount`
    - `uniqueMessageKeys`
    - `qualificationFrameCounts`
    - `guidanceAlertCounts`：会话收录的告警，以及这些记录是否齐全
    - `safetyTimeline`：各安全状态在窗口内持续了多久、状态未知的时长，以及状态记录是否齐全
- Debug 诊断界面提供以下入口（不是正式版用户功能）：
  - `Trace sessions` 页面：查看已存储 session 列表
  - `Trace replay report` 页面：查看指定 session 的详细指标
  - 可从页面中刷新 trace 会话列表
  - 可加载 latest trace report
  - 可按 session 载入 replay report
  - 可复制当前报告摘要到剪贴板
  - 可通过系统分享面板导出当前 session 的原始 `trace_<sessionId>.jsonl`
- Live debug 面板已接入 runtime budget：
  - 当前 `totalPipelineMs`
  - 当前 `process / analyze / decision` 耗时拆分
  - 最近 30 帧 `avg / p95 totalPipelineMs`
  - 最近 30 帧 dropped frame rate
  - 与 replay 共用的预算状态

## 文件位置

运行时 trace 输出目录：
- App 私有目录下的 `files/traces/`

文件格式：
- `trace_<sessionId>.jsonl`
- 每行一条 JSON 记录，按顺序包含：
  - `session_start`
  - 多条 `frame`
  - 可选 `overlay_render`
  - 可选 `prompt_outcome`（每条交出的提示一条）
  - 可选 `guidance_alert`（每次告知一条）
  - `safety_state`（会话打开之前保留的那条紧跟 `session_start`，之后每次变化一条）
  - 可选 `error`
  - `session_summary`

## 当前用途

这批数据当前可以支持：
1. 在 App 内通过 debug session list / report 页面查看最近 trace 的关键性能指标
2. 观察真实会话下的平均时延 / p95 时延
3. 估算 `DROP_OLDEST` 下的帧丢失情况
4. 对比不同模型尺寸、delegate、阈值和 pipeline 策略
5. 给后续离线 replay 与评估脚本提供输入样本
6. 将原始 JSONL 分享到电脑、标注工具或批量评估脚本
7. 在实时运行时提前观察预算是否被击穿

## 使用边界

Trace 回放根据已有事件重建统计与安全状态，不等于重新运行相机画面上的模型。需要复跑图像或验证提示时，应使用 [Field capture](field-capture.zh-CN.md) 对应的采集数据及实验流程。对照实验需记录构建版本、模型、设备、场景及配置，缺失字段不能解释为零故障。分享日志前检查其中的敏感信息；不要公开未经脱敏的现场录制。未来工作见 [ROADMAP.md](../ROADMAP.md)。
