[English](npu-litert-qnn.md) | **简体中文**

# LiteRT Qualcomm NPU (HTP) — 调用链路、运行时交付与排查手册

本文档专门讲清楚 Sailens 里 **Qualcomm NPU(Hexagon HTP)** 这条路:怎么被调用、运行时库怎么交付、本地怎么装、怎么诊断,以及一路踩过的坑(case study)。模型本身的契约/选型见 [models.zh-CN.md](models.zh-CN.md)。

---

## 0. 范围

**这是平台开发者的实验性 NPU 运行时参考，不是正式 Sailens 的安装或发布说明。** 公开发行的 Sailens v1.0.1 使用 GPU 推理；平台默认配置也不选择 NPU。NPU JIT 模块仅在显式构建开关启用时打包；打包本身不改变模型的加速器选择。实际配置以 `SailensRuntimeProfile.kt` 为准。

运行时二进制文件不提交到 Git。以下本地实验流程针对参考宿主；历史故障记录中的版本、机型和配置不等于当前支持范围。

---

## 1. 调用链路(how the NPU is invoked)

语义分割与目标检测通过 `sailens-runtime` 中的 `LiteRtSessionFactory`、`AcceleratorSelector` 和 `LiteRtCompiledModelFactory` 建立 LiteRT CompiledModel 会话。模型来源按实际加速器尝试解析，具体输入输出由模型运行器处理；见 [模型契约](models.zh-CN.md)。

NPU 路径在创建会话前检查运行时和 dispatch 库是否就绪。JIT 编译器把模型转换成 HTP 可执行图，再由 dispatch delegate 执行。

- 默认运行配置使用 GPU。显式指定某个 backend 时，失败不应被解释为已成功运行该 backend。
- `accelerator=NPU` 仅是运行配置标签，不是整图在 HTP 上运行的证据。结合日志、delegate 覆盖范围和实际测量判断，见 [§4](#4-诊断diagnosis)。
- 此处使用 CompiledModel API，不是 TFLite Interpreter 的 delegate 接口。

---

## 2. 运行时交付模型(delivery)

LiteRT 2.3.2 把核心库和 GPU 加速库分在两个 Maven AAR 中。可选的 Qualcomm NPU 运行时由官方
`litert_npu_runtime_libraries(.zip / _jit.zip)` 提供，作为 **dynamic feature 模块**接入，
供本地实验验证；正式 Play 设备交付尚未完成。

两套 `.so`,别混:
| 库 | 作用 | 在哪个包 |
|---|---|---|
| `libLiteRtDispatch_Qualcomm.so` | **执行**已编译的 HTP 图 | AOT + JIT 都有 |
| `libLiteRtCompilerPlugin_Qualcomm.so` | 把 `.tflite` **编译**成 HTP 图 | **只有 JIT** |
| `libQnnHtp.so` / `libQnnSystem.so` / `libQnnHtpV81Skel/Stub.so` | QNN HTP 运行时(v81=SM8850) | fetch 脚本从 QAIRT SDK 拉 |
| `libQnnHtpPrepare.so` (~85MB) | on-device 图准备(JIT 编译用) | 只有 JIT |

**JIT vs AOT:**
- **JIT**(`_jit.zip`):带 compiler plugin,模型在设备上首次运行时编译。首帧慢(见 [case 5](#case-5-jit-编译很慢看起来像卡死)),；历史 LiteRT 2.1.5 实验中观察到每次启动重新编译（不可推广到其他版本）。适合 debug。
- **AOT**(`.zip`):dispatch-only,需**离线**把模型用 O3 预编译成 QNN context,运行期零编译(最快、无首帧卡顿)。这是待验证的交付方式，并未用于当前公开发行。

**模块交付方式**:vendor 模块 manifest 是 `dist:install-time` + 条件 `device-group "Qualcomm_SM8850"` + `dist:fusing include="true"`。即 Play 安装时按设备组自动装对应那代的运行时。`downloadLibrary()` 是 on-demand 路径,对 install-time 基本是空操作(`isLibraryReady()` 装好即 true)。

---

## 3. 本地构建与安装

### 接线与启用

默认 `sailens.enableLitertNpuRuntime=false`，不打包可选 Qualcomm 运行时。实验构建显式使用 `-Psailens.enableLitertNpuRuntime=true`，并准备完整的 `litert_npu_runtime_libraries_jit/`：`runtime_strings`、`qualcomm_runtime_v81`、`qualcomm_runtime_v79`、`qualcomm_runtime_v75`、`qualcomm_runtime_v73`、`qualcomm_runtime_v69`。缺失模块时构建应失败，而不是静默生成不完整包。

从与项目 LiteRT 版本匹配的上游运行时归档中获取模块及允许使用的二进制文件。按实际宿主 minSdk 核对模块配置（参考宿主 API 31；正式 v1.0.1 为 API 33）。启用 NPU 运行时打包时，宿主使用 legacy JNI 打包方式。打包并不自动把 sem/det 切换到 NPU；实验者仍需在参考宿主运行配置中显式选择 NPU，并提供匹配模型。

### 本地安装

使用包含 dynamic features 的调试 bundle 与 bundletool 进行本地实验：

```bash
./gradlew :app:bundleDebug -Psailens.enableLitertNpuRuntime=true
```

下面诊断命令使用参考宿主包名 `com.sailens.reference`。不要为实验卸载正式 Sailens（`com.sailens`）或清除用户数据。普通 GPU 构建不需要上述运行时。

---

## 4. 诊断(diagnosis)

### QNN 诊断 marker(详细 profiling/dump)
```powershell
adb shell run-as com.sailens.reference touch files/litert_npu_diagnostics.enabled
adb shell am force-stop com.sailens.reference
# 跑几秒后:
adb exec-out run-as com.sailens.reference tar -C files -cf - litert_npu_diagnostics > litert_npu_diag.tar
adb shell run-as com.sailens.reference rm files/litert_npu_diagnostics.enabled   # 排查完关掉,DEBUG+OPTRACE 很拖时间
```
开启后下次 NPU `CompiledModel` 创建会用 `LogLevel.DEBUG` + `Profiling.OPTRACE`,并把 IR JSON / DLC dump 到 `files/litert_npu_diagnostics/`。

### logcat 判读(最快定性)
| 你看到 | 含义 |
|---|---|
| `Replacing N/N ... DispatchDelegate` | ✅ **整图在 HTP**(QNN 编成一个 context 节点) |
| `Replacing N/M ... LITERT_CL` | ⚠️ 在 **GPU**(OpenCL) |
| `Replacing N/M ... TfLiteXNNPackDelegate` | ⚠️ 在 **CPU**(XNNPACK) |
| `No dispatch library found in .../lib/arm64` | ❌ dispatch 库没解压/没装(见 case 2/3) |
| `Failed to apply compiler plugins: No compiler plugin found` | ❌ 缺 JIT 编译器插件(见 case 4) |
| `1 compiler plugins were applied successfully` | ✅ JIT 编译成功 |
| `dlc/` dump 非空 | ✅ HTP 图编出来了 |

### 调试决策树(症状 → 看哪、改哪)
1. **app 报 `dispatch library ... not found`(护栏抛出)** → 运行时没装到位:基座 APK 不含特性模块,用 universal APK 或 AS 勾 “Dynamic features to deploy” 安装;并确认 `useLegacyPackaging = true`(case 3)。
2. **`accelerator=NPU` 却很慢,det 出现 `LITERT_CL`(GPU)或 `TfLiteXNNPackDelegate`(CPU)** → 没真上 HTP:
   - logcat 有 `No compiler plugin found` → 用 **JIT 包**(带 compiler plugin)(case 4)。
   - logcat 有 `No dispatch library` → 同第 1 条。
3. **init 卡很久像死了(无 SIGABRT/crash)** → JIT 首帧编译慢:别开诊断、等 20–30s;或把 `optimizationLevel` 降到 `PREPARE`;AOT 是待验证的替代方式(case 5)。
4. **`createOutputBuffers` 崩(`litert_compiled_model.h:1656/1620/495`)** → 某 int8 op 在 CPU/GPU prepare 失败。历史上已退役 seg 的 INT8 `TransposeConv` 是典型案例；当前实时链路只保留 sem/det(case 1)。
5. **延迟数字对不上(GPU 看着比 NPU 快很多)** → GPU 异步入队陷阱,要算 `infer + read` 总和(case 7)。
6. **想知道每个 op 落在 HTP 还是 CPU** → 开诊断 marker 看 OPTRACE / `dlc/`;主机侧用下面的脚本看 op 结构、找 SoC 不友好的算子。

### 模型结构脚本(主机侧)
- `scripts/inspect_tflite.py <model>` —— op 直方图 + IO 量化(找 SoC 不支持的 op)。
- `scripts/trace_tflite.py <model> OP1,OP2` —— 按 op 类型追节点(输入/输出/量化/是否常量)。
- 依赖:`python -m pip install tflite numpy`。

---

## 5. Case studies(踩过的坑)

### case 1: 历史 seg INT8 TransposeConv → createOutputBuffers 崩
早期(NPU 未通时)一个全整数量化的**实例分割**模型在 `CompiledModel` 的 **CPU / GPU prepare** 路径上 `createOutputBuffers` 崩(`litert_compiled_model.h:1656/1620/495`),CPU 上还有 `Node N (TfLiteXNNPackDelegate) failed to prepare`。**根因:分割 prototype 头里的 INT8 `TRANSPOSE_CONV`**(2× 上采样),是该图独有、det/sem 没有的算子;经典 TFLite Interpreter 能优雅回退,LiteRT CompiledModel 的 accelerator-prepare 不回退、硬失败。
如果 QNN 编译器能完整接收该图，`TransposeConv` 可被编进 HTP 图，避免 CPU/GPU prepare 路径上的崩溃。
**当前状态**:seg/refinement/provider/prototype mask 解码已退役；这段仅保留为历史 LiteRT 排障案例。当前 `ObstacleOcclusionAnalyzer` 使用 det 跟踪框接地带与 sem passable mask 做交叉验证，不再读取 prototype tensor。

### case 2: dispatch 库缺失 → 静默回退 CPU(假 NPU)
`accelerator=NPU` 却慢(~30ms),logcat 见 `No dispatch library found` + `Replacing 393/401 ... TfLiteXNNPackDelegate`。纯 `adb install` 的包既没自带、也没 Play 下发运行时。
**解**:接入 dynamic feature 运行时模块(见 §2/§3)。**并加了护栏** `requireQualcommDispatchLibrary()`:NPU env 创建时检查 `libLiteRtDispatch_Qualcomm.so`,缺了就**显式 init 失败**而不是假成功。

### case 3: `extractNativeLibs=false` → dispatch 库加载不到
运行时模块装上了,但 LiteRT 按**文件系统路径** dlopen `…/lib/arm64/libLiteRtDispatch_Qualcomm.so`,而 AGP 默认 `extractNativeLibs=false`(库压在 APK 内、`lib/arm64` 为空;logcat 见 `base.apk!/lib/...` 这种加载路径)→ 加载失败、护栏报错。
**解**:`app` 加 `packaging { jniLibs { useLegacyPackaging = true } }`(官方 `/next/npu` 文档也是这么写的)。

### case 4: AOT vs JIT —— 缺编译器插件 → 回退 GPU
dispatch 装好后日志 `Failed to apply compiler plugins: No compiler plugin found`,det 落 `LITERT_CL`(GPU)、`dlc/` 空。根因:用了 **AOT 包**(无 compiler plugin)却喂未预编译的 `.tflite`。
**解**:换 **JIT 包**(`_jit.zip`,带 `libLiteRtCompilerPlugin_Qualcomm.so` + `libQnnHtpPrepare.so`),运行时即可把图编到 HTP。

### case 5: JIT 编译很慢,看起来像卡死
compiler plugin 加载后,QNN 逐 op `Validating ... INT8`(快),然后 **app 进程静默数秒**(HTP graph finalize 在 cDSP 上跑、不逐行打日志)——**不是 crash**(无 SIGABRT),是首次编译耗时,被 `O3` + 诊断 DEBUG/OPTRACE 进一步放大。
**解**:debug 用 `HTP_OPTIMIZE_FOR_PREPARE`(编译最快档),测试时**别开诊断 marker**、启动后**等 20-30s** 让首帧编完。`PREPARE` 推理优化少;AOT 是待验证的替代方式**(离线 O3)彻底消除。OptimizationLevel 三档:`PREPARE`(编译最快)< `INFERENCE` < `INFERENCE_O3`(推理最快)。

### case 6: bundletool 报 minSdk < 基座
`Modules cannot have a minSdkVersion lower than the base module`。历史实验中 zip 自带模块 minSdk=31、当时基座是 34。**解**:把 vendor 模块 minSdk 改成 ≥ 基座。(以及 `title_... not found` → `app` 必须 `implementation(project(":...:runtime_strings"))`。)

### case 7(测量陷阱): GPU “1ms” 是假的
GPU(OpenCL)`run()` 是**异步入队**,~1ms 就返回,真实计算等**读回输出**时才结算。所以“sem 在 GPU 上 1ms”不是真延迟——真实成本藏在 `outputReadTimeMs`(~14-30ms)。对比时要算 `infer + read` 总和，不要把 GPU 的异步入队时间拿来和同步后端数字直接比。

---

## 6. 验证清单(确认真上 HTP)

装好后(建议先不开诊断、给首帧编译留时间):
1. logcat 有 `Obstacle model initialized with NPU`
2. det 那行是 `Replacing N/N ... DispatchDelegate`(**不是** LITERT_CL / TfLiteXNNPackDelegate)
3. 无 `No dispatch library` / 无 `No compiler plugin found`
4. `obstacle runtime tensors ... accelerator=NPU`(detect 真跑了)
5. (开诊断时)`files/litert_npu_diagnostics/dlc/` 非空
6. 真实延迟看 app debug 面板 `obsMs`(logcat 不打每帧 ms)

---

## 7. AOT + AI Pack + Feature Delivery（未实现的交付方案）

以下仅记录实验性 NPU 交付的技术方向，**不是正式发行流程、当前用户能力或已承诺的路线图**。当前发行流程独立于 Google Play。

### 7.1 架构:两条独立的下发线

AOT 编译模型和设备特定 dispatch 运行时需要分别管理；模型交付可研究 AI Pack，运行时可研究动态 feature。两者均需验证设备匹配和版本契约。

### 7.2 AOT 模型编译(离线,Python)

评估上游 LiteRT AOT 编译工具、目标 SoC 与 QNN 版本。不能直接把历史 JIT 实验结果解释为 AOT 支持证据。

### 7.3 用 AI Pack 下发模型

若未来采用该方案，必须验证模型获取、版本完整性、安装后可用性和失败处理。当前模型来源由宿主配置负责。

### 7.4 Feature Delivery 运行时 + device targeting

实际 Play 交付需要重新验证 device group、运行时匹配和安装行为；本地 universal APK 的实验结果不构成 Play 交付验证。

### 7.5 发布清单

NPU 正式交付尚未实施。应先验证模型准确性、delegate 覆盖范围、真实设备时延、安装与故障处理、模型及运行时再分发许可，再按发行仓库的正式发版流程决定是否纳入产品。

## 8. 后续工作

开发优先级见 [ROADMAP.md](../ROADMAP.md)。本参考不维护独立任务列表。

## 9. VLM 引擎(场景描述)

平台提供 `sailens-vlm` 与 `sailens-describe` 的接口和框架；默认没有可用的具体 VLM 后端，正式 Sailens v1.0.1 未发布场景描述功能。接入具体引擎、模型和设备加速路径时，需要单独实现与验证适配器。历史示例不能当作已实现的依赖或 API 契约。

---

## 参考
- LiteRT NPU 文档:https://developers.google.com/edge/litert/next/npu
- 高通 NPU 性能博客:https://developers.googleblog.com/unlocking-peak-performance-on-qualcomm-npu-with-litert/
- AOT 编译 Colab:https://github.com/google-ai-edge/litert-samples/blob/main/compiled_model_api/colab/LiteRT_AOT_Compilation_Tutorial.ipynb
- Play On-device AI(PODAI):https://developer.android.com/google/play/on-device-ai
- Play Feature Delivery:https://developer.android.com/guide/playcore/feature-delivery
- MediaPipe LLM Inference(VLM,Android):https://developers.google.com/edge/mediapipe/solutions/genai/llm_inference/android
