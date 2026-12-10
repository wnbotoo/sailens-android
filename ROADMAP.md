# Sailens Android roadmap / Sailens Android 路线图

[English](#english) · [中文](#中文)

## English

Sailens v1.0.1 is the first stable release of the official Android app. The first post-release improvements focus on helping people tell when Guidance is working and when they need to stop and check. We are prioritizing improvements to the guidance pipeline shared by supported devices. Work that needs additional models, hardware, or on-device evidence has its own prerequisites. Testing and user feedback will guide updates. The release notes record what has shipped. [Release notes and downloads](https://github.com/wnbotoo/sailens-app/releases/tag/v1.0.1)

### Next · Guidance reliability and warning timing

- **Camera frame freshness.** Start with stale frames whose timebase can be verified. Test when alerts pause and when fresh images allow recovery. Collect separate evidence for repeated images. [#88](https://github.com/wnbotoo/sailens-android/issues/88)
- **Check feedback before starting.** Start with the case where speech is off and the device has no usable vibration. Validate audio routing during a session separately. [#84](https://github.com/wnbotoo/sailens-android/issues/84)
- **Wording for urgent and nearby obstacles.** Check whether shorter phrases convey the crucial information sooner and keep direction clear. Evaluate earlier confirmation of obstacles in the walking corridor separately. [#87](https://github.com/wnbotoo/sailens-android/issues/87)
- **Performance baseline for long sessions.** Measure frame freshness, warning timing, tail latency, and thermal load on the existing pipeline during this work. Decide whether to change analysis cadence once those measurements are available. [#85](https://github.com/wnbotoo/sailens-android/issues/85)

### Following · Outdoor touch protection

- **Optional touch guard.** Verify accidental-touch protection, TalkBack access, immediate stopping, and interruption alerts first. Validate hardware-key shortcuts separately. [#86](https://github.com/wnbotoo/sailens-android/issues/86)

### Later validation · Perception and feedback

- **Frozen images, loss of audio, and earlier obstacle confirmation.** Collect stationary, low-texture, repeated-image, and recovery cases. Distinguish normal headset fallback from loss of audible feedback. Measure actual warning lead time and false alerts to the side when testing earlier obstacle confirmation. [#88](https://github.com/wnbotoo/sailens-android/issues/88) · [#84](https://github.com/wnbotoo/sailens-android/issues/84) · [#87](https://github.com/wnbotoo/sailens-android/issues/87)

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

Sailens 已发布首个正式版 v1.0.1。首发后的维护重点是让用户更容易知道导航辅助什么时候在工作、什么时候需要停下来确认。优先改进当前支持机型共用的导航链。需要额外模型、硬件或真机证据的项目按各自条件排期。计划随实测和用户反馈更新，发布状态以正式发版说明为准。 [下载与发版说明](https://github.com/wnbotoo/sailens-app/releases/tag/v1.0.1)

### 近期 · Guidance 可靠性和提示时效

- **相机帧新鲜度。** 先处理时间基准可确认的过期帧，验证提示暂停和新鲜画面恢复。持续重复画面另做取证。 [#88](https://github.com/wnbotoo/sailens-android/issues/88)
- **启动前的反馈检查。** 先覆盖语音关闭且设备没有可用振动的情况，并给出明确反馈。运行中的音频路由另行验证。 [#84](https://github.com/wnbotoo/sailens-android/issues/84)
- **紧急和近处提示的措辞。** 先评估短句能否让用户更早听到关键信息，并核对方向是否仍清楚。走廊内目标的提前确认单独评估。 [#87](https://github.com/wnbotoo/sailens-android/issues/87)
- **长时间运行的性能基线。** 同期测量现有主链路的画面新鲜度、提示时效、尾延迟和热负载。拿到基线后再决定是否调整分析帧率。 [#85](https://github.com/wnbotoo/sailens-android/issues/85)

### 随后 · 户外防误触

- **可选的触控保护。** 先验证屏幕防误触、TalkBack 操作、随时停止导航辅助和系统中断告知。实体按键快捷操作单独验证。 [#86](https://github.com/wnbotoo/sailens-android/issues/86)

### 后续验证 · 感知与反馈

- **冻结画面、音频失效和更早的障碍确认。** 补静止、低纹理、移动画面重复和恢复样本，区分正常的耳机回切与真正的反馈失效。提前确认走廊内目标须量实际提示提前量和侧方误报。 [#88](https://github.com/wnbotoo/sailens-android/issues/88) · [#84](https://github.com/wnbotoo/sailens-android/issues/84) · [#87](https://github.com/wnbotoo/sailens-android/issues/87)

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
