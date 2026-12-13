[English](architecture.md) | **简体中文**

# Sailens 架构

本文是 Sailens Android 模型中立平台与参考宿主的架构参考，描述本分支代码，而不是每个正式 APK 已发布的功能。官方 App pin 精确平台提交；已发布的版本以[发版记录](https://github.com/wnbotoo/sailens-app/releases)为准。仓库职责见 [distribution-model.zh-CN.md](distribution-model.zh-CN.md)。

## 1. 摘要

Sailens（Smart AI Lens）：相机采集 → 感知管线 → AI 结果 → 输出。首个公开应用尝试为盲人和低视力人士步行时提供额外环境提示。Guidance 是实验性辅助能力，不是导航或安全保证。

平台定义两个独立配置的 pipeline：

- **Guidance**：持续感知并提供补充性的步行环境提示。语义分割必需，目标检测可选。
- **Describe**：按需场景描述框架。取图、请求策略和输出接口已存在；正式 App 尚未发布具体 VLM 后端及经过产品验证的描述功能。

平台允许以下四种配置：

| Guidance | Describe | 是否合法 |
|---|---|---|
| 无 | 无 | 是 |
| 有 | 无 | 是 |
| 无 | 有 | 是 |
| 有 | 有 | 是 |

零 pipeline 是合法的 shell 状态。某个具体发行版是否承诺必须提供其中一条，是另外一层
application-level contract。

代码围绕这两条 pipeline 和它们共享的 Sailens 基础能力组织。官方维护的一方 Android
发行版是本仓库之上的薄应用，通过 git submodule 精确 pin，并用 Gradle composite build
消费。官方发行仓库为 `sailens-app`。产品命名与仓库职责
见 [distribution-model.zh-CN.md](distribution-model.zh-CN.md)。

## 2. 架构原则

- 可复用能力与产品 identity、模型权重分离。
- Guidance 与 Describe 独立配置，分别拥有可用性与运行时状态（§5.2）。
- 具体 runtime 可选，避免仅 Guidance 的构建引入 VLM 依赖。
- 保持许可边界及 §6.5、§6.9、§12 的性能与验证约束。
- 平台和官方发行版均保持可构建，库 API 边界明确。
- 仅在存在真实的编译、依赖、测试、native 或 API 边界时拆分 module；不为假想需求引入通用 pipeline graph 或发布 Maven。

未来工作见根目录 [ROADMAP.md](../ROADMAP.md)，不代表当前已实现的功能。

## 3. 职责分离

现有架构将可复用的采集、推理、视觉、输出机制与产品策略分离。官方发行版从源码消费平台，而不是维护平行实现。Taxonomy 的数据集事实不等于 Guidance 的解释；输出送达机制不持有产品策略；各 native library 独立注册 JNI。模型配置、感知决策和呈现因此可分别验证。

## 4. 模块结构

### 4.1 Gradle modules

平台包含 **9 个 library module + 1 个 reference app**：

| Module | 职责 |
|---|---|
| sailens-core | 最小共享 contract/value types：ImageFrame/YUV planes、geometry、BinaryMask、MlRuntimeInfo、LogService |
| sailens-camera | CameraX 采集、连续 frame source、带 freshness 上限的当前帧 snapshot、preview composable、相机权限状态/请求 primitive |
| sailens-runtime | LiteRT session、加速器选择、模型来源、metadata、YUV→tensor 预处理、共享预处理 cache、硬件画像、资源仲裁机制 |
| sailens-vision | segmentation/detection runner、数据集 taxonomy、默认后处理器 |
| sailens-vlm | VLM engine contract：frame + 完整 prompt → streamed text；不放产品 prompt policy |
| sailens-output | TTS、audio focus、读屏检测、haptic primitive、speech routing mechanism、clause buffering |
| sailens-guidance | 导航逻辑：NavigationSemantics、fused semantic kernel、连通性、安全分析、事件、cooldown、tracking、depth、sensor、trace/replay、送达协议（所有输出都经端口，端口只用 Guidance 自己的类型） |
| sailens-describe | Describe 产品逻辑：prompt policy、snapshot freshness、请求调度、use case/controller |
| sailens-shell | 可复用 Sailens presentation/composition：root Compose、navigation、settings、design system、Guidance UI、Describe UI、diagnostics/about、DI 聚合、送达端口的 Android 实现 |
| app | 薄 Android 参考宿主：Application、MainActivity、manifest/window ownership、身份和 edition config |

目标中**没有独立 sailens-ux 或 sailens-guidance-ui Gradle module**。它们的逻辑边界继续作为
sailens-shell 内部 package 存在。

原因是它们没有足够价值支撑独立 compile/dependency/API boundary。UI、design system、
settings、navigation 本来就作为一个可复用 application presentation shell 一起变化。
Guidance 算法仍保持独立，因为它包含大量安全逻辑、测试，并且变化轴与 UI 不同。

相机权限的**策略 UI**属于 presentation，不属于 capture。sailens-camera 可以暴露权限状态以及
触发权限请求的动作，但 rationale dialog、文案和 design-system 依赖都放在 sailens-shell。
这样旧 ux module 删除之后，sailens-camera 也不会反向依赖 shell。

### 4.2 依赖图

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

规则：

1. 依赖只向下。
2. sailens-guidance 和 sailens-describe 互不依赖。
3. sailens-guidance 保持无 UI。
4. sailens-shell 持有 presentation policy 与 app composition，但不持有具体 model runtime。
5. sailens-runtime 只提供资源仲裁**机制**，不放 Guidance/Describe 产品策略。
6. 任何共享基础模块都不能依赖 sailens-guidance、sailens-describe 或 sailens-shell。

未来真正的 LiteRT-LM concrete runtime 应优先单独做成例如 sailens-vlm-litert。完全不用
VLM 的 edition 不应承担它的 binary/native dependency cost。

### 4.3 包名与坐标

Gradle module 使用完整 sailens-* 前缀，因为这些是 Sailens 自己的 framework module，
不是独立的通用 Lens SDK。

Kotlin/Java package 不重复产品名：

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

Composite build 坐标跟 module 名一致，例如 com.sailens:sailens-shell。

Kotlin explicit API mode 已经在 public surface 本来就小而克制的模块上开启：**sailens-core、
sailens-camera、sailens-vlm、sailens-output、sailens-describe**。在这些模块里，任何没有写
visibility 修饰符的声明都编译不过，API 就不会被无意扩大。

sailens-runtime、sailens-vision、sailens-guidance、sailens-shell **没有开**。现在开的代价是往
大约九百个声明上加 `public`——它们之所以是 public，只是因为没人说过不是，这等于把一个意外
形成的 surface 固化下来，而不是给它上闸。前置条件是先收窄这几个模块（sailens-shell 的大部分
composable、sailens-guidance 的大部分 processor 应该是 `internal`），那是另一件独立的、需要
单独评审的工作。在此之前，§12.5 的这条 gate 只对上面五个模块成立，别的模块不成立。

除非确实需要跨模块使用，内部实现符号保持 internal。

### 4.4 sailens-shell 内部 package

UI 合并只是 Gradle boundary 合并，不代表逻辑边界消失：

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

每个 host application 仍然自己拥有 Application、MainActivity 以及 manifest/window
lifecycle。shell 提供 SailensRoot()、navigation entries 和 Koin modules 等可复用组装能力。

## 5. Application editions 与 capability model

### 5.1 平台、官方发行版与其他 consumer

**Sailens Android —— `sailens-android`，Apache-2.0**

本仓库是 canonical Android platform：包含全部可复用 Sailens modules 与薄 reference host。
继续保持零权重并支持 BYO model。reference host 可以合法地以零 available pipeline 启动，
显示清晰的 zero-pipeline state。

reference host 不是应用商店产品。它使用 namespace `com.sailens`、
applicationId `com.sailens.reference`。

**Sailens 官方 Android 发行版 —— `sailens-app`**

面向最终用户的一方官方产品 **Sailens** 是 Sailens Android 之上的薄应用。它把本仓库作为 git submodule
精确 pin，并通过 composite build 消费 `sailens-*` libraries。它负责官方 model bundle、
产品 identity、capability expectation、release 配置和 distribution-specific notice。

目标产品名是 **Sailens**，namespace `com.sailens`，applicationId `com.sailens`。
“YOLO”降级为 model provenance，而不是长期产品 branding。

**其他 distribution**

未来官方或第三方应用都可以提供 Guidance、Describe、两者都有或两者都没有，并通过相同的
source dependency 消费 Sailens Android，不需要 fork 平台。

完整的仓库、release 与 Maven publication 决策见
[distribution-model.zh-CN.md](distribution-model.zh-CN.md)。

### 5.2 configured、expected、available 与 runtime state 是四个不同概念

平台不能把四个问题混在一起：

1. **Configured** —— edition 打算提供这条 pipeline。
2. **Expected** —— edition 把它作为产品能力承诺。
3. **Availability / preflight** —— 低成本静态检查确认 implementation、model source 与可机器
   验证的 contract 存在；**不会**初始化模型或加速器。
4. **Runtime state** —— 用户真正开始使用后，session 的运行状态：未开始、初始化中、运行中或失败。

代表性结构：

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

pipeline spec 为 null 表示 NotConfigured；两条都 null 完全合法。

**Available 不等于 runtime ready。**preflight 可以检查 implementation 是否已接线、配置的 model
source 是否能解析、低成本 metadata/shape/count 是否通过、以及 TaxonomyId ↔
NavigationSemantics 等静态 binding 是否一致。它不能为了决定一个入口是否存在，就提前创建
compiled model、初始化 GPU/NPU delegate、分配 inference buffer 或跑一次 probe inference。
真正的模型/加速器初始化继续保持 lazy，在 session 启动时发生，和今天一样。

**"低成本"不等于"只看表面"。**从 mmap 的模型里读 TFLite flatbuffer table，代价是那几页内存，
不加载任何 native runtime——而这正是让 preflight 成为一次真检查的关键："资产存在"这种检查，
形状不对的模型照样能过，然后在 session 启动时才炸——那时用户已经按下开始、已经往前走了。
所以 SemanticModelPreflight 会验证 output tensor 能否解析、它的类别数是否等于声明的
Taxonomy.classCount，并分别报 ModelOutputUnreadable 或 ModelClassCountMismatch，而不是笼统的
"没有"。它止步于证据的边界：没有 labels 就无法机器校验 channel **顺序**，那仍然是人工 release
gate（§6.2）。

expectation 是 edition-level validation，不是 framework 限制。例如官方 Sailens 发行版可以声明
Guidance required。如果它打包的 sem model 缺失、声明的 taxonomy 不兼容，或其他**静态配置**
contract 失败，这是 edition configuration failure，即使 Sailens framework 本身允许
zero-pipeline。

静态配置失败按 build type 区分处理：

- **debug/development：**fail fast，让 packaging/wiring 错误尽早暴露；
- **release：**进入明确的 fatal configuration state，不 crash、不进入 restart loop。这个状态必须
  对 accessibility 可达，并且至少主动通过当前可用的非视觉通道通知一次。

这次通知是**先震动，再说话**，而不是"能说就说、说不了才震"。走到 fatal configuration state 的
那一刻，根本没有任何地方启动过 TTS 引擎——应用压根没走到那个屏幕。把这当成"speech 不可用"，
结果就是用户只收到一下震动，永远不知道出了什么问题。所以震动先发（它不需要引擎），然后再把
引擎起起来，等就绪后把原因说一遍；如果引擎始终起不来，那一下震动已经发生了。整个进程只通知
一次：LaunchedEffect 会在配置变更和进程重建时重跑，而一个每次转屏都震一下的 fatal state，
只会教会用户忽略它。

pipeline 也可能通过 preflight，却在某台设备上真正初始化 session 时失败，例如 GPU delegate
或 output buffer allocation 失败。这是 **runtime failure**，并不与 Available 矛盾。
Guidance 继续走今天已有、用户可见且可重试的 analysis-start-failed 路径；Describe 走对应的
request/runtime error 路径。

optional 但静态 unavailable 的 pipeline 不应作为死控件暴露。shell 可以隐藏它，或者在普通
action path 之外提供明确的 edition-level explanation。

因此四种组合会落到四个不同的地方，而**只有 Describe 的 edition 不会落到导航屏**——那块屏幕
整体就是一个导航会话的开始/停止控件，而它根本没有那个会话，它唯一能做的事也不在上面：

| Guidance | Describe | 起始目的地 |
|---|---|---|
| available | available | 导航屏，并提供 Describe 入口 |
| available | — | 导航屏，没有 Describe 控件 |
| — | available | Describe 屏 |
| — | — | zero-pipeline 屏 |

## 6. 设计决策

### 6.1 Continuous frame 与 on-demand snapshot 是不同 contract

Guidance 消费连续 frame stream。Describe 是按需的，不应该为了拿“当前画面”而自己长期
collect frame stream。

因此 sailens-camera 暴露两个概念：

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

二者由同一个 camera session 实现，而且 **demand 是显式的**。把相机图像转成 ImageFrame 要复制
每个 plane，所以只有有人要的时候才转——但“有人要”不等于“Guidance 在跑”。轮到取帧的 stream
订阅者和 snapshot lease 各自都足以构成需求。这正是 Describe 能在导航停着时回答问题、同时又不会
让相机白转没人读的帧的原因。只想按间隔采样画面的订阅者用 `frames(minIntervalMs)`：两次采样
之间的帧不会送给它，如果也没有别人要，这些帧连转换都不做。

**stream 上的帧是借出的，snapshot 是交给调用方的。** plane 副本来自一个小缓冲池，所以转换一帧
通常复用已有数组，而不是新分配约 1 MB。stream 上的帧在订阅者调用 `releaseFrame` 归还之前一直
归它所有；只有归还之后、并且其他持有者也都放手了，它的数组才会装下一帧。忘了归还是安全的：
这些数组只是不再复用而已。落后的订阅者没来得及取的帧，由帧源自己归还。snapshot 则从池里摘出来，
Describe 拿到的是一张普通的帧，请求要多久就可以留多久。

Describe 必须拒绝过旧 snapshot，绝不能静默描述几秒前的旧画面。

snapshot 请求同样有时间上限：它开出需求、等一张满足新鲜度的帧，等不到就放弃而不是一直挂着
——用户已经按下按钮，"我看不到"也比沉默好。

Describe 仍然不依赖 CameraX；未来其他 source 只需要实现 FrameSnapshotProvider。

### 6.2 Taxonomy 与 NavigationSemantics 分离；机器校验只能做到证据允许的程度

当前 ClassMapper 混着：

- 数据集事实：class count、output order、labels；
- Guidance policy：passable、obstacle、road、traffic light、ground type、obstacle category。

拆成：

- **Taxonomy**，归 sailens-vision；
- **NavigationSemantics**，归 sailens-guidance。

两者都带稳定 TaxonomyId 和 class count。Guidance binding 在 static preflight 阶段验证
**声明的** taxonomy id 与 class count 是否和 NavigationSemantics 一致。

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

但这**不能证明**一个 opaque model 的实际输出通道就真的具有声明的语义。如果可信 model
metadata 带 labels，就进一步机器校验完整 label order；如果没有，channel semantics/order
仍然是人工 release gate。一个 shape 与 class count 都正确的模型，完全可能正常运行，却把
类别含义映射错。

因此，model 旁边的 contract test 只能检查机器真正看得到的东西：shape、dtype、layout、
class count、声明的 taxonomy binding，以及 metadata 里确实存在的 labels。labels 不存在时，
contract test 绝不能声称自己验证了 semantic order。edition 还可以把一次人工确认的 taxonomy
声明绑定到模型的精确 hash；一旦替换权重，就让这次人工验证自动失效。

不存在 neutral NavigationSemantics fallback。缺失或机器可检测到的不兼容会让 Guidance
静态 unavailable；如果 edition 声明 Guidance required，则这是 static configuration failure。
至于 metadata 无法观察到的错误 channel order，它仍然是 release-process safety failure，
不是 startup validation 能凭空检测出来的东西。

### 6.3 Detection output 保持通用

Detection runner 只输出 class id、可选 label、confidence 和 box。ObstacleCategory 属于
Guidance，通过 NavigationSemantics 在 inference 之后映射。

NMS、tensor layout decoding 和 letterbox geometry 保留在 sailens-vision。

### 6.4 Describe 持有 prompt 和请求策略

sailens-vlm 只接收完整 prompt 并返回 streamed text。它不知道用户是否是盲人，也不知道
Sailens 是导航产品，更不知道 frame stale policy。

sailens-describe 持有：

- system/user prompt assembly；
- current-frame freshness；
- single-flight/cancellation；
- quick describe 与 question 的产品语义；
- generation 太慢时结果是否仍有效。

真正的 LiteRT-LM concrete runtime 出现时放在独立 implementation module。

### 6.5 Segmentation 继续只做一次 native pass

现有 semantic 性能红线保持：

- postprocessBackend = native_score
- outputReadTimeMs ≈ 0

native path 通过 handle 读取 LiteRT output buffer，一次 pass 同时计算 argmax 与 Guidance
统计。本次重构不能为了让模块图更漂亮，又重新扫描一次完整 semantic tensor。

保持通用 seam：

~~~text
sailens-vision    SegmentationRunner<R>(..., SemanticPostprocessor<R>)
sailens-vision    ArgmaxPostprocessor
sailens-guidance  NavigationScorePostprocessor
~~~

NavigationScorePostprocessor 就是当前 fused Guidance postprocessor 的迁移版本。

### 6.6 Output arbitration：底层提供机制，上层决定产品策略

sailens-output 提供共享 output mechanism：

- TTS 与 audio focus；
- screen-reader channel；
- haptic primitive；
- priority/preemption primitive；
- clause buffering；
- announcement flow。

它不能知道 Guidance 或 Describe 是什么。

“Guidance safety alert 永远高于 Describe information”属于 sailens-shell / edition composition
的产品策略。Guidance 产生 typed event/urgency；Describe 产生 information result；shell
再把它们映射到 output priority。

一帧的决策怎么送出去是 Guidance 自己的逻辑，放在 sailens-guidance（`GuidanceOutputProtocol`、
`VisionFaultAlerts`），这样评估跑的就是上线的代码。它经端口使用语音、马达、读屏和描述，端口只用
Guidance 自己的类型，不依赖 sailens-output。策略留在端口后面、在 shell 里
（`GuidanceOutputWiring`）：协议只问“这个紧急程度的提示要不要等描述”，交出去的是事件，不是优先级数字。

抢占不等于冲一次语音队列。冲队列只清掉已经排进去的子句，VLM 还在往下解码，描述会接在告警
后面继续念——用户听到的是一句没头没尾的景物描述跟在“前方有台阶”之后，而他看不到屏幕，
分不清哪句是当前的。要停住“对的那一段”描述需要三件事，每件都由一个 shell 级的对象持有，
而不是由某个屏幕持有：

- **整个 shell 只有一个 SceneDescriptionCoordinator。**它持有正在进行的那次描述：job、表示它
  还能不能出声的 token、以及它排进去的语音。导航屏通过它抢占，描述屏通过它发起和取消，所以
  Guidance 停掉的一定是真正在跑的那一段——不管它在哪个屏幕上。（上一版给每个屏幕各一个
  session，告警取消的是导航屏那个空闲的 session，描述屏上的描述照样往下念。）抢占会取消生成、
  让 token 失效（已经解码出来的片段不能再出声），并撤回 Describe 排进去的语音——包括已经解码
  完、但还在念的那段尾巴。取消经由 VlmRuntime.shouldStop 传到 decode，及时把加速器交出来。
- **语音归属是 sailens-output 里的机制。**每条语音可以带一个不透明的 SpeechOwner，
  `withdraw(owner)` 只收回这个 owner 的语音、不动别人的：引擎只能整队清空，所以输出层清空后
  按原顺序把其他人的语音交还回去。于是 Describe 只能取消 Describe 自己——关闭或取消一次描述，
  不可能把恰好正在播的告警掐掉。优先级最高的 Guidance 仍然用 flush 说话。
- **共享引擎比任何屏幕活得久。**语音引擎和描述模型由 SharedEngineOwner 在最后一个持有 lease
  的屏幕放手时释放，而不是由某个屏幕在离开时释放；以前关掉描述屏会把 Guidance 还在用的语音
  引擎释放掉。

一次描述用它开始时的那条通道说话。如果中途通道变了——关掉了语音、打开了读屏——这次描述会被
取消，而不是半句一个声音、半句另一个声音地念完。下一次请求使用新通道。

同一时刻只有一个回答占着输出。一次回答可能已经解码完、却还在念，而解码一结束“描述”就又能
按了，所以新请求开始之前，先撤回上一次回答没念完的部分。否则用户会先听到对刚才所在位置的描述
的后半段，然后才是对眼前的描述，而且分不出哪段是哪段。

读屏播报**只有一个收集者，在 shell 根部**：Android View 属于表现层，而根部是唯一一个与应用
同寿命的 composable。所有屏幕都发布到共享的 ScreenReaderAnnouncer。按屏幕各自收集的话，另一个
屏幕盖在上面时发出的播报会全部丢掉——以前在描述屏上发生的导航告警就是这样谁也收不到的。

Guidance-specific haptic vocabulary 留在 shell 的 Guidance presentation package。
SPEECH_UNAVAILABLE 可以继续作为共享 output-level signal，因为它描述的是输出通道本身，
不是导航语义。

### 6.7 sailens-core 必须刻意保持小

sailens-core 不能变成新的“什么都往里扔”的 domain module。

只放真正被多个低层模块共享的稳定 type/contract。特别是：

- LogService interface 可以放 sailens-core。
- FileLogService **不能**放进去。它依赖 Android Context/files，是 app-platform
  implementation；初始放在 sailens-shell composition。
- trace/replay 在出现第二个真实 consumer 之前继续留在 sailens-guidance。
- sensor、depth、Stabilizer、FrameQualityAnalyzer 同理。

### 6.8 共享 preprocessing cache

sem 与 det 通过 InputPreprocessCache 复用同一帧的 YUV→tensor conversion。必须保持一个
runtime 级共享实例，不能每个 runner 各自一份。

归 sailens-runtime。

### 6.9 Runtime resource arbitration 只做机制，不做 pipeline policy

未来 VLM 与 realtime vision model 可能争抢 GPU/NPU。

sailens-runtime 可以提供中性的 resource coordinator，例如 acquire/release + priority +
preemptibility，但不能出现以 Guidance 或 Describe 命名的策略。

哪些任务是 safety-critical，以及 Guidance protection 暂停时要给用户什么反馈，都是上层
产品决策。如果为了 Describe 暂停 Guidance，这种 protection loss 必须通过非视觉通道告知。

协调器是 `AcceleratorCoordinator`（`sailens-runtime` `…runtime.accelerator`），只做机制：

- 三个档位：`REALTIME`、`INTERACTIVE`、`BACKGROUND`；
- `yieldFor(档位)` 开一个让路区间（可嵌套、按次计数，关闭幂等）；区间内更低的档位不被准入；
- `tryAdmit(档位)` 返回一个 `Admission`，运行结束时关闭；在更高档位的让路区间内返回 null。`REALTIME`
  永远准入，从不等待；
- 区间开始前已经准入的那次运行会跑完：LiteRT 的一次 GPU 运行不能中途取消，跑多久也没有上界；
- 准入的边界在模型的 CPU 预处理之后、推理之前。

档位在它之上、由宿主在 DI 里分配。深度车道是 `BACKGROUND`（GPU 队列优先级 `LOW`），每次运行都申请准入；
sem/det 不经过协调器，所以有没有它，它们的代码路径都一样。接入 VLM 运行时之后，VLM 请求是 `INTERACTIVE`，
由 Describe 在一次请求期间开让路区间。宿主为它们绑定同一个协调器。

### 6.10 JNI：RegisterNatives + 每模块 native library

先摆脱静态 Java JNI symbol，再移动 package。

目标 native library：

| Library | Module | 职责 |
|---|---|---|
| libsailens_runtime.so | sailens-runtime | YUV 预处理 |
| libsailens_vision.so | sailens-vision | 通用 semantic argmax 与 detection postprocess |
| libsailens_guidance.so | sailens-guidance | fused Guidance semantic score 与 connectivity stats |

每个 library 在自己的 JNI_OnLoad 注册 native method。通过 FindClass 找类的场景仍需要
keep rule。

不能让 sailens-runtime 里的共享 native library 去注册 Guidance class，否则 module dependency
会反向。

LiteRT zero-copy helper 继续作为 runtime-owned 的小型 native header/helper，供 vision 与
Guidance 的 CMake 使用，不引入反向 Kotlin/Gradle dependency。

### 6.11 配置

每个低层 module 只持有自己的 config type。硬件检测归 sailens-runtime，各模块默认值归各
模块，edition/tier composition 归 sailens-shell 与 host app。

sailens-shell 绝不直接读取别的应用的 BuildConfig。host 显式传入 AppInfo、product
capability spec、diagnostics flags 和 OSS metadata。

## 7. 开发方式：composite build，不上 Maven

官方 `sailens-app` 发行版把 Sailens Android 作为 git
submodule pin 到具体 commit，并通过 Gradle composite build 引入。

~~~kotlin
includeBuild("sailens")

dependencyResolutionManagement {
    versionCatalogs {
        create("libs") { from(files("sailens/gradle/libs.versions.toml")) }
    }
}
~~~

官方 App 消费例如：

~~~kotlin
implementation("com.sailens:sailens-shell")
~~~

当前阶段不引入 Maven publishing，也不为 library artifact 增加版本号。submodule commit
是产品构建的平台版本边界；官方 App 自己拥有独立的产品 release version/tag。

当前阶段发行版有意直接读取 Sailens Android 的 version catalog，让 AGP/Kotlin/tooling
保持一致。只有稳定 public SDK surface 和独立 consumer 出现后才重新评估 Maven publication；
详见 [distribution-model.zh-CN.md](distribution-model.zh-CN.md)。

composite build 已经是落地架构的一部分，并已用真实 Android resources、assets、CMake 验证。

## 8. 许可证与仓库边界

- Sailens Android 采用 Apache-2.0，不提交模型权重。
- 官方发行版按当前打包模型采用 AGPL-3.0，目前免费提供，并以志愿、非商业方式维护。模型和数据集条款（包括 Cityscapes 限制）独立于平台代码许可；详见[官方发行仓库](https://github.com/wnbotoo/sailens-app)。
- 仓库依赖图而不是共同 source history 是代码边界。
- 已公开 main 历史保持 append-only，保留正式版本提交和 tag 的可复现性，不重写平台历史或重建发行仓库。

## 9. 发行与实现边界

官方 App 是薄源码 consumer，不是 fork。产品模型与配置归发行版；参考宿主使用 `app/src/main/assets/` 下被忽略的本地模型文件。不再有独立的 domain、data、presentation、ux 或 guidance-ui Gradle module，其职责由 §4.1 的模块承接。

## 10. 发行职责

| 职责 | 归属 |
|---|---|
| 首次使用安全须知及共享无障碍行为 | sailens-shell |
| 可复用的相机、推理、感知和 runtime 契约 | Sailens Android |
| 产品要求、隐私政策、模型及许可义务 | 官方发行版 |
| 签名、版本 tag、精确发行物验证与发布 | 官方发行版 |

首个公开版本已经发布。以上是持续维护职责，不是尚未完成的首发任务；发行策略与操作流程见[官方发行仓库](https://github.com/wnbotoo/sailens-app)。

## 11. 维护验证

变更必须保持既有依赖图，并在实际受影响的边界验证。平台变更仅在发行版 pin 相应精确提交并通过自身验证后才成为产品变更。历史迁移步骤不是待办事项。

### 11.1 按边界验证

- Native：在 arm64 真机验证注册、数组内核及真实 handle 集成（§12.2）。
- Camera 和 shell：验证帧所有权、新鲜 snapshot、权限、无障碍启动/停止及中断。
- Vision 和 Guidance：验证模型契约、加速器正确性、回放、普通提示的暂停和恢复，以及 §12.3 同机性能要求。
- Describe 和 output：验证 snapshot 新鲜度、取消、single-flight、输出仲裁和 runtime 不可用时的行为；仅 Guidance 构建不应引入重型依赖。
- Edition 与发行：验证合法 zero-pipeline、必需能力的静态配置失败、运行时失败、composite build 与发行宿主镜像。

### 11.2 变更过程中的验证

开发时运行受影响的 targeted check，合入前运行对应仓库的验证。产品行为、模型或支持设备发生变更时需提供相应证据；构建成功不是安全或真机验证结果。具体测试和测量口径见 §12 及各领域参考文档。

## 12. 验证

### 12.1 测试保持

- 保持有意义的测试覆盖，删除或替换测试须说明原因。
- 运行相关单元测试和适用的仓库完整检查。
- 测试数量本身不代表行为等价或安全性。

### 12.2 Native 验证分三层

验证覆盖当前所有 JNI 注册、数组内核输出和 LiteRT TensorBuffer-handle 集成。

A、B 两层是 instrumentation test，跑在 arm64 真机上，不是 JVM unit test：项目只构建
arm64-v8a，x86 模拟器加载不了这些库。因此它们不属于 §12.1 的 JVM 测试覆盖，也不会在只跑
JVM 的 CI 里执行。

**A. Binding coverage**

- load 每一个目标 native library；
- JNI_OnLoad/RegisterNatives 的每次注册都检查并向上传播失败；
- registration table 覆盖全部 Kotlin native declaration；
- class name、method name 或 JNI signature 任意错误都会让 library load 失败；
- **任何 library 都不导出 `Java_<mangled>` 符号。**entry point 保持 internal linkage，
  按名字绑定不只是“没用上”，而是根本不可用，registration table 成为唯一的绑定来源。
  否则一个残留的导出符号可以在 table 那一行写错或缺失的情况下让方法照常工作——而这正是本层
  要抓的失败。各 native library 必须保住这条性质；用
  `llvm-nm -D --defined-only <lib>.so | grep -E 'Java_|JNI_OnLoad'` 可以检查；结果应当显示 `JNI_OnLoad`，且没有任何 `Java_` entry point。

这已经完整覆盖 RegisterNatives 最初要解决的迁移风险：漏改或改错 binding 不会再隐藏到某条
冷路径第一次执行时才暴露。

**B. Kernel behavior**

- 使用 deterministic synthetic input 真正调用全部 array-based native entry；
- 覆盖 float 与 int8 array kernel；
- 按实际职责覆盖 semantic、detection、YUV/quantization、connectivity；
- 能做的地方，对关键输出做 与已记录参考行为的对比。

某个 kernel 和它的 Kotlin fallback **本来就不等价**时，测试钉住 native 的实际取值，而不是钉住
那个对比 —— 因为 native 才是出货路径。其中一例：connectivity kernel 不做
`KotlinConnectivityStatsExtractor` 的透视宽度缩放，而且根本没拿到所需的那两个 config 值。
对一条正常向远处收窄的走廊，两者在 9 个输出里有 5 个不一致，**包括 `floodReachRatio`** ——
因为洪泛的提前终止判据用的就是同一个 retention。这是既有的产品级分歧，不是重构造成的，
已记录在 `NativeConnectivityKernelTest`，留作单独的行为决策。

**C. Handle integration —— 使用编译后模型**

- 平台在 LiteRT CPU 上运行无权重的 INT8 reshape 图，取得真实输出句柄。语义内核在 NCHW 和
  NHWC 两种布局下分别与独立预期值比对裁剪后的类别图及统计；
- 官方发行版使用实际打包的 float 模型覆盖两条 float handle 热路径：
  native_score 与 native_bbox_nms_float_handle；
- 同时保住 §12.3 的两条性能红线；
- INT8 检测输出句柄的模型集成测试由提供相应测试模型的发行版覆盖。

如果某个 edition 正式声明/支持 int8 handle execution，那么对应 model-backed
integration coverage 就升级为该 edition 的 release gate。

仅手工跑一次 Guidance session 仍然不够：它可以覆盖当前 float 热路径，但不能证明全部 binding
和 array kernel。

### 12.3 性能红线

runtime/vision/Guidance native 拆分后，在同一目标设备验证：

- sem: postprocessBackend = native_score 且 outputReadTimeMs ≈ 0；
- det: postprocessBackend = native_bbox_nms_float_handle；
- preprocessing cache 仍然命中 same-frame reuse；
- 没有新增完整 semantic tensor 的额外读取。

**LiteRT 2.1.5 基线。**以下红线在 OnePlus CPH2747（SM8850，Android 16）GPU 上全部成立，
`sailens-app` 发行版的 debug 包（钉住平台提交 `1a99f6e`），模型是 Ultralytics LiteRT w8a32 NCHW 导出
（`docs/models.zh-CN.md`"加速器结果一致性"一节）：

| 红线 | 状态 |
|---|---|
| sem postprocessBackend = native_score | **成立** —— 547 次运行全部是 |
| sem outputReadTimeMs ≈ 0 | **成立** —— 547 次运行全部是 0 ms |
| det postprocessBackend = native_bbox_nms_float_handle | **成立** —— 599 次运行全部是 |
| det outputReadTimeMs | 599 次运行全部是 0 ms |
| preprocessing cache same-frame reuse | **成立** —— 每一帧都有一个模型报 `shared_native_yuv` |
| 没有新增完整 semantic tensor 的额外读取 | 成立 |
| handle 路径与数组路径输出一致 | **成立** —— `sailens-app` 的仪器测试 `ZeroCopyEquivalenceTest` 在 GPU 上 5/5 通过 |

同一个 debug 包换成 legacy onnx2tf float16 NHWC 导出（2285 帧），这些红线也全部成立。所以红线与
模型无关，成立靠的是下面的修复。本仓库不带权重，所以要用真实模型跑的等价性测试放在发行版里。

使用 LiteRT 2.3.2 和 Flutter v0.7.0 的 w8a32 NCHW 导出时，SM8850（Android 17）实测两个
handle 路径均生效，独立输出读回计时为 0 ms，并观察到同帧预处理复用。发行版的仪器测试用同一次
GPU 推理结果比对两条路径，语义掩码、统计和检测框解码结果一致。

**根因与修复。**zero-copy 这对红线其实有三个独立的错，任何一个都足以
让 handle 路径永远不跑（它们互相遮蔽，所以从没暴露）：

1. `dlsym(RTLD_DEFAULT, ...)` 找不到符号：targetSdk ≥ 23 时 bionic 的 RTLD_DEFAULT 跳过以
   RTLD_LOCAL 加载的库，而 `System.loadLibrary` 正是 RTLD_LOCAL，三个 native 库又都没有把
   `libLiteRt.so` 列为 NEEDED（`llvm-readelf -d` 可查）。现改为 `dlopen("libLiteRt.so",
   RTLD_NOLOAD)` 后对该句柄 dlsym。
2. `LiteRtLockTensorBuffer` 的参数顺序是 `(buffer, void** host_mem_addr, lock_mode)`。
3. Kotlin `TensorBuffer` 的 JNI handle 指向 C++ `litert::TensorBuffer` 包装对象，不是 C 的
   `LiteRtTensorBuffer`；现在从包装对象首字段取出 C handle，并在加锁前用
   `LiteRtGetTensorBufferPackedSize` 校验字节数，字节数不符就退回拷贝路径。读首字段是**已知的
   ABI 依赖**（libLiteRt.so 用 NDK libc++ 构建，其 `unique_ptr` 把指针放在首位），不是契约：
   布局一旦变化会直接崩溃而不是回退。LiteRT 版本已钉死，升级时 `LiteRtVersionPinTest` 会失败，
   必须上真机重新验证。

同帧 cache 不命中是另一个原因：sem 和 det 并发做预处理，cache 只存转换完成的条目时，谁也读不到
对方的条目。现在改为"同帧只转换一次"：先到的一方认领并转换，另一方至多等 50 ms 后直接复制
（`InputPreprocessCache.awaitOrClaim`）。

主机验证用真实 kernel 源码和带上述加锁、字节数接口的假 `libLiteRt.so`（以 RTLD_LOCAL 加载）。
因为第 3 条的 ABI 依赖，升级 LiteRT 时要在真机上重做这项检查，包括
`ZeroCopyEquivalenceTest`。

### 12.4 Session 对比

同一设备、同一路线比较变更前后 trace：

- blocked frames；
- event count/category；
- pipeline average 与 p95；
- backend reporting；
- 异常 startup/unavailability state。

trace compare 仍然只是 coarse integration check，不是 golden frame replay。

### 12.5 结构检查

相关变更持续验证：

- sailens-guidance 没有 Compose/UI dependency；
- sailens-core 没有逐渐吸收 Android application service；
- 低层 shared module 不依赖 sailens-shell；
- Guidance-only edition 不会被拖入 concrete VLM runtime dependency；
- explicit API compile 能阻止 public surface 无意扩大——**只在已开启的那五个模块上成立**
  （§4.3）；另外四个模块没有这道闸，surface 靠人工 review。

## 13. 稳定架构契约

1. Module 使用 `sailens-*` 前缀，package 使用 `com.sailens.*`。
2. UI 与 composition 归 sailens-shell；Guidance 策略归 sailens-guidance。
3. 平台有九个 library module 和参考 App，包括独立的 sailens-vlm 契约。
4. 零 pipeline、仅 Guidance、仅 Describe、两者都有均为合法配置；配置不代表后端已实现或验收。
5. Application 与 MainActivity 归各宿主。
6. Guidance 消费连续帧；Describe 消费带新鲜度上限的 snapshot。
7. 静态预检检查 taxonomy identity 和类别数量；模型通道含义仍需已知场景验证。
8. 平台 main 历史保持 append-only。

后续工作以公开 roadmap 为准，已发布能力以发版记录为准。架构参考不等同于产品发布承诺。
