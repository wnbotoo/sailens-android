# Sailens Android roadmap / Sailens Android 路线图

[English](#english) · [中文](#中文)

## English

[Sailens v1.0.1](https://github.com/wnbotoo/sailens-app/releases/tag/v1.0.1) was the first stable Android release. The platform changes below came after that release. The official app integrates a specific platform revision. See the [app release notes](https://github.com/wnbotoo/sailens-app/releases) for what each version includes.

Guidance provides limited, experimental audio and vibration cues. Silence does not mean the way ahead is clear.

### Implemented on the platform · Guidance

- **Stale camera frames.** When capture time can be verified, frames over 500 ms old pause ordinary prompts. Prompts resume only after a series of fresh, usable results. [#88](https://github.com/wnbotoo/sailens-android/issues/88)
- **Feedback at startup.** If Voice alerts are off and the device cannot vibrate, Guidance blocks the start and offers to open Settings. Turn on Voice alerts, return and try again. [#84](https://github.com/wnbotoo/sailens-android/issues/84)
- **Urgent and nearby obstacles.** Shorter English and Chinese prompts retain direction information. Built-in speech uses a higher minimum rate for these prompts. Screen readers use the same wording at their own rate. [#87](https://github.com/wnbotoo/sailens-android/issues/87)
- **Vibration delivery.** When a device has no vibrator, a vibration request no longer counts as delivered. If no other channel accepts the alert, it remains eligible for another attempt. [#93](https://github.com/wnbotoo/sailens-android/issues/93)
- **Optional touch guard.** With the guard on, hold the lower part of the screen to stop Guidance directly. Hold the upper part or use Back to turn off the guard and continue Guidance. TalkBack users can activate either action without a long press. Practice is available in Settings while Guidance is stopped. [#86](https://github.com/wnbotoo/sailens-android/issues/86)

### Next · On-device checks

- **Touch guard.** Test accidental touches, direct stopping, and TalkBack focus and speech in English and Chinese. Check interruptions and manual restart after camera permission is restored. Hardware shortcuts are a separate follow-up. [#86](https://github.com/wnbotoo/sailens-android/issues/86)
- **Warning timing and clarity.** Check how soon listeners understand the warning and its direction. Test earlier obstacle confirmation separately, measuring warning lead time and false alerts from objects to the side. [#87](https://github.com/wnbotoo/sailens-android/issues/87)
- **Frozen images and audio loss.** Compare a frozen feed with still or low-texture scenes and test recovery. When a headset disconnects, check whether alerts switch to the speaker or become inaudible. [#88](https://github.com/wnbotoo/sailens-android/issues/88) · [#84](https://github.com/wnbotoo/sailens-android/issues/84)

### Performance findings and open questions

- **Long sessions.** In two 15-minute Galaxy S22 runs, reducing input conversions did not improve the decision rate in the final five minutes. We are keeping the current analysis cadence. Occasional delays in the local world model still need investigation before spatial features use its output. [#85](https://github.com/wnbotoo/sailens-android/issues/85)
- **Speech latency.** On one OnePlus device, the first phrase took longer to become audible than a repeat. Speech changes are on hold until testing shows a benefit for new prompts. [#93](https://github.com/wnbotoo/sailens-android/issues/93)

### Awaiting review · Japanese localization

Japanese interface text, Guidance prompts and TalkBack feedback need review by fluent speakers and on-device listening tests. Japanese scene descriptions have separate requirements. [#98](https://github.com/wnbotoo/sailens-android/issues/98)

### Later · Local navigation foundations

- **Local world model fusion over time.** Use existing perception data in simulation and replay to verify fusion while stationary. While walking, account for possible movement when extending short-lived risk evidence and expire it promptly. During movement, any finding of open space must come from the current view. Check the model's tail latency before enabling spatial features that depend on it. [#85](https://github.com/wnbotoo/sailens-android/issues/85)
- **Walkable width.** Align perspective handling across both connectivity implementations, then test width estimates from individual frames and while stationary. Updating width across frames while walking requires validated metric displacement.

### Conditional · On-demand scene descriptions

- **Describe.** Describe one fresh frame when the user requests it. Image capture, cancellation, and speech integration are already in place.
- **On-device research.** Evaluate Android’s AICore with Gemini Nano alongside a YOLO-VLM approach. Check whether each can generate natural-language scene descriptions on the target devices. [On-device GenAI for Android](https://developers.google.com/ml-kit/genai)
- **Optional remote API (bring your own model).** Evaluate a remote model if needed. Users configure the service URL and model and supply credentials when required. When enabling remote processing, show which service will receive images submitted for description.
- **Conditions for enabling it.** Validate each backend, target device, and output language. Validate English first. Check Japanese and Chinese separately before enabling them. Check accuracy, natural phrasing, and spoken playback in each language. Review service and runtime terms and distribution rights for bundled models. Measure response time and, for on-device models, peak memory and thermal load. For remote models, test timeouts, cancellation, and network failures. Verify that Guidance safety alerts can interrupt a description promptly. Roll out to devices and languages that pass these checks.
- **Follow-up interactions.** Evaluate spoken questions, hardware shortcuts, and occasional automatic descriptions after the single-frame experience passes validation. [Describe architecture](docs/architecture.md#64-describe-owns-prompts-and-request-policy)

### Paused · Monocular depth and depth-assisted obstacle alerts

Monocular depth research, supplemental alerts while walking, formal acceptance testing, and bundling the model are paused. Existing debug tools and experiment results remain available for future work. Reconsider this work when repeatable walking tests show that depth meaningfully reduces missed obstacles or gives users more time to act compared with semantic segmentation, object detection, and lightweight image geometry, while the main pipeline still meets its warning timing and long-session performance targets. [Current operating limits](docs/guidance-operating-envelope.md)

### Planned · Movement estimates

- **Evaluate movement sources.** Test the direction a person is walking and how far they move between frames independently. Record accuracy, availability, and operating conditions for each.
- **Implement validated movement estimates.** Bring validated capabilities into the app and verify freshness, confidence, and failure behavior on a phone. Movement direction supports directional guidance. Metric displacement supports spatial alignment while moving.

### Planned · Debug planning and control validation

- **Short-range debug planner.** Use the overlay, traces, and simulator to see how the space ahead produces candidate hold, steer, or stop signals.
- **Control validation.** Use simulation, recordings, and on-device tests to check for left-right oscillation, expired signals, loss of eligibility, and recovery.

### Experiment · Spatial audio and directional guidance

- **Spatial audio cue experiment.** After control validation, test how intended users understand and use spatial audio cues. Shipping directional guidance depends on control validation, results from testing with intended users, and an on-device validated source of movement direction.

### Later · Performance and camera evaluation

- **Native performance optimization.** Once walkable width, movement sources, and the control path are stable, profile the hot paths and verify correctness and performance through replay and on-device comparisons.
- **ARCore evaluation.** Evaluate ARCore last as a camera and metric pose source, including accuracy, camera session ownership, Describe image capture, device coverage, and privacy.

## 中文

[Sailens v1.0.1](https://github.com/wnbotoo/sailens-app/releases/tag/v1.0.1) 是首个 Android 正式版。以下平台改进均在该版本发布后合入。官方应用按指定的平台版本集成，各版本已包含的功能见[发版说明](https://github.com/wnbotoo/sailens-app/releases)。

导航辅助（Guidance）提供有限的实验性声音和振动提示。没有提示不代表前方安全。

### 平台已实现 · 导航辅助

- **相机画面过期。** 当捕获时间可核实时，画面超过 500 毫秒就暂停普通提示。收到多次新鲜且可用的分析结果后才恢复。 [#88](https://github.com/wnbotoo/sailens-android/issues/88)
- **启动前检查反馈。** 如果“语音提醒”已关闭且设备无法振动，应用会拦截启动，并提供“打开设置”入口。打开语音提醒后，需返回手动重试。 [#84](https://github.com/wnbotoo/sailens-android/issues/84)
- **紧急和近处障碍。** 中英文提示已缩短并保留方向信息。内置语音提高了这类提示的最低语速，读屏软件按自己的语速朗读相同文案。 [#87](https://github.com/wnbotoo/sailens-android/issues/87)
- **振动送达。** 设备没有振动器时，应用不再将振动请求误记为已送达。如果其他通道也未接收提示，冷却机制不会阻止再次尝试。 [#93](https://github.com/wnbotoo/sailens-android/issues/93)
- **可选的触控保护。** 开启保护后，按住屏幕下方可直接停止辅助。按住上方或使用返回可解除保护，辅助继续运行。TalkBack 用户可以直接激活这两项操作，无需长按。辅助停止时可在设置中练习。 [#86](https://github.com/wnbotoo/sailens-android/issues/86)

### 近期 · 真机验证

- **触控保护。** 验证误触、直接停止、中英文 TalkBack 焦点和朗读，检查系统中断以及相机权限恢复后的手动重启。实体键快捷操作另行评估。 [#86](https://github.com/wnbotoo/sailens-android/issues/86)
- **提示时效与听辨。** 测量用户多久能听懂警示内容和方向。另行评估更早确认前方障碍的效果，记录实际提示提前量和侧方误报。 [#87](https://github.com/wnbotoo/sailens-android/issues/87)
- **画面冻结与声音中断。** 对比画面冻结、静止和低纹理场景，验证画面恢复。耳机断开后，区分提示正常切回扬声器和用户听不到提示这两种情况。 [#88](https://github.com/wnbotoo/sailens-android/issues/88) · [#84](https://github.com/wnbotoo/sailens-android/issues/84)

### 性能结论与待查事项

- **长时间运行。** Galaxy S22 两组各 15 分钟的对照测试中，减少输入转换没有提高末 5 分钟的有效决策频率。保留当前分析节奏。空间功能使用局部世界模型的输出前，仍需排查偶发长延迟。 [#85](https://github.com/wnbotoo/sailens-android/issues/85)
- **语音延迟。** 在一台 OnePlus 手机上，首次播报比重复同一句话更晚出声。待证实优化对新提示有效后，再考虑调整语音策略。 [#93](https://github.com/wnbotoo/sailens-android/issues/93)

### 待审校 · 日语本地化

日语界面、导航辅助提示和 TalkBack 反馈需由熟悉日语的人审校，并在真机上听辨。日语场景描述单独验收。 [#98](https://github.com/wnbotoo/sailens-android/issues/98)

### 后续 · 局部导航基础

- **局部世界模型的时间融合。** 先用现有感知数据在仿真和回放中验证静止时整合观测。走动时按可能位移扩展短时风险证据，并及时过期。走动时的空地判断来自当前观测。空间功能启用前需核对局部世界模型的尾延迟。 [#85](https://github.com/wnbotoo/sailens-android/issues/85)
- **可通行宽度。** 统一两条连通性计算路径的透视处理后，验证逐帧和静止时的宽度估计。行走中的滚动估计需要经过验证的公制平移。

### 条件成熟后 · 按需场景描述

- **Describe。** 用户主动请求时，描述一张新鲜画面。运行框架已有取图、取消和播报。
- **端侧调研。** 评估 Android 系统侧 AICore／Gemini Nano 与 YOLO-VLM 方案，核对各方案在目标设备上生成自然语言场景描述的能力。 [Android 端侧生成式 AI](https://developers.google.com/ml-kit/genai)
- **可选远程 API（BYOM）。** 有需要时可评估远程模型。用户自行配置服务地址、模型及所需凭据。启用时说明请求描述的画面会发往哪项服务。
- **启用条件。** 按运行方式、目标设备和输出语言分别验收。优先验收英语。日语和中文分别验证，通过验收后开放。各语言均核对描述准确性、用语是否自然和实际播报效果。核对使用条款及随包模型的分发权，测响应时间和端侧的峰值内存、热负载。远程方案另验超时、取消和网络失败。Guidance 的安全提示须能及时打断描述。通过验收的设备和语言可分批开放。
- **后续交互。** 单次描述通过验收后，再评估语音提问、实体键触发和低频自动描述。 [Describe 架构](docs/architecture.zh-CN.md#64-describe-持有-prompt-和请求策略)

### 暂缓 · 单目深度及深度障碍提示

单目深度研究、行走补报、正式验收和模型随包发布均暂缓，既有调试能力和实验结果留作后续参考。若可复现的走测显示，深度相比现有语义分割、物体检测与轻量图像几何，能显著减少障碍漏报或增加有效提前量，同时主链路的提示时效和长时运行表现仍然达标，再评估重启及安全验收。 [当前使用范围和已知限制](docs/guidance-operating-envelope.zh-CN.md)

### 已规划 · 移动来源

- **移动来源评估。** 分别验证人正在朝哪边走，以及两帧之间实际上移动了多远。独立记录误差、可用性和适用条件。
- **移动来源运行时实现。** 接入评估通过的能力，在真机核对新鲜度、置信度和失败行为。经过验证的行走方向用于方向提示门槛，公制平移用于移动中的空间对齐。

### 已规划 · 调试规划与控制验证

- **短视距调试规划器。** 在叠加层、trace 和仿真中观察前方可通行空间如何转成等待、转向或停止的候选控制信号。
- **控制验证。** 用仿真、录像和真机验证左右反复、信号过期、失去判断资格和恢复。

### 实验 · 空间声音与方向提示

- **空间音提示实验。** 控制验证通过后，与目标用户评估空间音提示的理解和使用。正式方向提示取决于控制验证、目标用户试用结果，以及通过真机验证的移动方向来源。

### 后续 · 性能优化与相机评估

- **原生性能优化。** 等可通行宽度、移动来源和控制路径稳定后，根据性能剖析选择热点，用回放和真机对照核对正确性与性能。
- **ARCore 评估。** 最后评估 ARCore 作为相机与公制位姿来源的精度、相机会话、Describe 取图、设备覆盖和隐私影响。
