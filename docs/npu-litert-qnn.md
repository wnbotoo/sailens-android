**English** | [简体中文](npu-litert-qnn.zh-CN.md)

# LiteRT Qualcomm NPU (HTP) — call chain, runtime delivery, and troubleshooting

This document covers the **Qualcomm NPU (Hexagon HTP)** path in Sailens: how it is invoked, how the
runtime libraries are delivered, how to install them locally, how to diagnose problems, and the case
studies collected getting there. For the model contract itself see [models.md](models.md).

---

## 0. Scope

**This is a developer reference for the experimental Qualcomm NPU runtime, not the official Sailens installation or release procedure.** Published Sailens v1.0.1 uses GPU inference; the default platform profile also does not select NPU. The optional JIT runtime is packaged only when explicitly enabled. Packaging it does not select the accelerator. See `SailensRuntimeProfile.kt` for the actual model configuration.

Runtime binaries are not committed to Git. The local procedures below refer to the reference host. Historical cases describe their particular runtime versions, devices and configurations, not a current support claim.

---

## 1. Call chain (how the NPU is invoked)

Semantic segmentation and object detection establish LiteRT CompiledModel sessions through `LiteRtSessionFactory`, `AcceleratorSelector` and `LiteRtCompiledModelFactory` in `sailens-runtime`. Model sources are resolved per accelerator attempt; individual model runners handle the tensor inputs and outputs. See [the model contract](models.md).

The NPU path checks runtime readiness and the dispatch library before creating a session. The JIT compiler translates the model into an HTP graph, which is then executed through the dispatch delegate.

- The default runtime profile selects GPU. An explicit backend failure must not be treated as successful use of that backend.
- The trace label `accelerator=NPU` is not evidence that the entire graph executes on HTP. Check delegate coverage, logs and measurements; see [§4](#4-diagnosis).
- This path uses CompiledModel rather than the TFLite Interpreter delegate API.

---

## 2. Runtime delivery model

LiteRT 2.3.2 packages the core and GPU in separate Maven AARs. The optional Qualcomm NPU runtime comes from the official
`litert_npu_runtime_libraries(.zip / _jit.zip)`, wired in as a **dynamic feature module** and
delivered per device by **Play Feature Delivery**.

Two sets of `.so`, do not mix them up:

| Library | Purpose | Which package |
|---|---|---|
| `libLiteRtDispatch_Qualcomm.so` | **Executes** a compiled HTP graph | AOT and JIT both |
| `libLiteRtCompilerPlugin_Qualcomm.so` | **Compiles** a `.tflite` into an HTP graph | **JIT only** |
| `libQnnHtp.so` / `libQnnSystem.so` / `libQnnHtpV81Skel/Stub.so` | QNN HTP runtime (v81 = SM8850) | fetched from the QAIRT SDK by the fetch script |
| `libQnnHtpPrepare.so` (~85 MB) | On-device graph preparation (for JIT compilation) | JIT only |

**JIT vs AOT:**

- **JIT** (`_jit.zip`): carries the compiler plugin; the model compiles on-device on first run. The
  first frame is slow (see [case 5](#case-5-jit-compilation-is-slow-and-looks-like-a-hang)), and
  historical LiteRT 2.1.5 experiments observed recompilation on each launch (not a claim about other versions). Good for debug.
- **AOT** (`.zip`): dispatch-only; requires the model to be **offline** pre-compiled into a QNN
  context with O3, giving zero compilation at runtime (fastest, no first-frame stall). Good for
  release. (Planned.)

**Module delivery**: the vendor module's manifest is `dist:install-time` + condition
`device-group "Qualcomm_SM8850"` + `dist:fusing include="true"`. That is, Play installs the matching
generation's runtime at install time, by device group. `downloadLibrary()` is the on-demand path and
is essentially a no-op for install-time (`isLibraryReady()` returns true once installed).

---

## 3. Local build and install

### Wiring and opt-in

The default `sailens.enableLitertNpuRuntime=false` excludes the optional Qualcomm runtime. For experiments, explicitly pass `-Psailens.enableLitertNpuRuntime=true` and prepare the complete `litert_npu_runtime_libraries_jit/` directory with `runtime_strings`, `qualcomm_runtime_v81`, `qualcomm_runtime_v79`, `qualcomm_runtime_v75`, `qualcomm_runtime_v73` and `qualcomm_runtime_v69`. Missing modules are a build error rather than a silently incomplete package.

Obtain the runtime modules and permitted binaries from upstream archives matching the project's LiteRT version. Check module minSdk against the actual host (API 31 for the reference host; API 33 for official v1.0.1). The host uses legacy JNI packaging when NPU runtime packaging is enabled. To run inference on NPU, the experimental reference-host configuration must also explicitly select NPU and supply a compatible model.

### Installing locally

For a local experiment, build a debug bundle including the dynamic features and install its device-compatible APK set with bundletool:

```bash
./gradlew :app:bundleDebug -Psailens.enableLitertNpuRuntime=true
```

The diagnostic commands below use the reference host package `com.sailens.reference`. Do not uninstall the official Sailens app (`com.sailens`) or erase user data to perform an experiment. Normal GPU builds do not require these runtime modules.

---

## 4. Diagnosis

### QNN diagnostic marker (detailed profiling/dump)

```powershell
adb shell run-as com.sailens.reference touch files/litert_npu_diagnostics.enabled
adb shell am force-stop com.sailens.reference
# after running for a few seconds:
adb exec-out run-as com.sailens.reference tar -C files -cf - litert_npu_diagnostics > litert_npu_diag.tar
adb shell run-as com.sailens.reference rm files/litert_npu_diagnostics.enabled   # turn it off when
                                                                              # done; DEBUG+OPTRACE
                                                                              # is very slow
```

With this on, the next NPU `CompiledModel` creation uses `LogLevel.DEBUG` + `Profiling.OPTRACE` and
dumps IR JSON / DLC to `files/litert_npu_diagnostics/`.

### Reading logcat (fastest qualitative check)

| What you see | What it means |
|---|---|
| `Replacing N/N ... DispatchDelegate` | ✅ **whole graph on HTP** (QNN compiled it into one context node) |
| `Replacing N/M ... LITERT_CL` | ⚠️ on the **GPU** (OpenCL) |
| `Replacing N/M ... TfLiteXNNPackDelegate` | ⚠️ on the **CPU** (XNNPACK) |
| `No dispatch library found in .../lib/arm64` | ❌ dispatch library not extracted/installed (see case 2/3) |
| `Failed to apply compiler plugins: No compiler plugin found` | ❌ JIT compiler plugin missing (see case 4) |
| `1 compiler plugins were applied successfully` | ✅ JIT compilation succeeded |
| non-empty `dlc/` dump | ✅ the HTP graph was compiled |

### Debug decision tree (symptom → where to look, what to change)

1. **App reports `dispatch library ... not found` (the guard threw)** → the runtime is not installed:
   the base APK does not contain feature modules, so install the universal APK or tick "Dynamic
   features to deploy" in AS; and confirm `useLegacyPackaging = true` (case 3).
2. **`accelerator=NPU` but slow, det shows `LITERT_CL` (GPU) or `TfLiteXNNPackDelegate` (CPU)** →
   not really on HTP:
   - logcat has `No compiler plugin found` → use the **JIT package** (which has the compiler plugin)
     (case 4).
   - logcat has `No dispatch library` → same as #1.
3. **Init hangs for ages and looks dead (no SIGABRT/crash)** → JIT first-frame compilation is slow:
   turn diagnostics off, wait 20–30 s; or drop `optimizationLevel` to `PREPARE`; AOT is a possible experimental alternative
   (case 5).
4. **`createOutputBuffers` crashes (`litert_compiled_model.h:1656/1620/495`)** → some int8 op fails
   CPU/GPU prepare. The retired seg model's INT8 `TransposeConv` is the classic case; the current
   realtime chain only has sem/det (case 1).
5. **Latency numbers do not add up (GPU looks much faster than NPU)** → the GPU async-enqueue trap;
   you must sum `infer + read` (case 7).
6. **You want to know which ops land on HTP vs CPU** → enable the diagnostic marker and read
   OPTRACE / `dlc/`; on the host, use the scripts below to inspect op structure and find
   SoC-unfriendly ops.

### Model structure scripts (host side)

- `scripts/inspect_tflite.py <model>` — op histogram + I/O quantization (finds ops the SoC will not
  take).
- `scripts/trace_tflite.py <model> OP1,OP2` — trace nodes by op type (inputs/outputs/quantization/
  constness).
- Dependencies: `python -m pip install tflite numpy`.

---

## 5. Case studies (things we got wrong)

### case 1: retired seg INT8 TransposeConv → createOutputBuffers crash

Early on (before NPU worked), a fully integer-quantized **instance segmentation** model crashed
`createOutputBuffers` on `CompiledModel`'s **CPU / GPU prepare** path
(`litert_compiled_model.h:1656/1620/495`), plus `Node N (TfLiteXNNPackDelegate) failed to prepare`
on CPU. **Root cause: an INT8 `TRANSPOSE_CONV` in the segmentation prototype head** (2× upsampling),
an op unique to that graph and absent from det/sem. The classic TFLite Interpreter falls back
gracefully; LiteRT CompiledModel's accelerator-prepare does not — it hard fails.
If the QNN compiler can take the whole graph, `TransposeConv` compiles into the HTP graph and the
CPU/GPU prepare crash never happens.
**Current status**: seg / refinement / provider / prototype mask decode are all retired; this
survives only as a historical LiteRT troubleshooting case. `ObstacleOcclusionAnalyzer` now
cross-validates det tracked-box ground-contact bands against the sem passable mask and never reads a
prototype tensor.

### case 2: missing dispatch library → silent CPU fallback (fake NPU)

`accelerator=NPU` but slow (~30 ms); logcat shows `No dispatch library found` +
`Replacing 393/401 ... TfLiteXNNPackDelegate`. A plain `adb install` package neither bundles the
runtime nor gets it from Play.
**Fix**: wire in the dynamic feature runtime module (see §2/§3). **And a guard was added**:
`requireQualcommDispatchLibrary()` checks for `libLiteRtDispatch_Qualcomm.so` when creating the NPU
env, and **fails init explicitly** rather than succeeding falsely.

### case 3: `extractNativeLibs=false` → dispatch library cannot be loaded

The runtime module installed, but LiteRT dlopens
`…/lib/arm64/libLiteRtDispatch_Qualcomm.so` by **filesystem path**, while AGP defaults to
`extractNativeLibs=false` (libraries stay compressed in the APK and `lib/arm64` is empty; logcat
shows load paths like `base.apk!/lib/...`) → load fails, guard throws.
**Fix**: add `packaging { jniLibs { useLegacyPackaging = true } }` to `app` (the official
`/next/npu` docs say the same).

### case 4: AOT vs JIT — missing compiler plugin → GPU fallback

With dispatch installed, the log said `Failed to apply compiler plugins: No compiler plugin found`,
det landed on `LITERT_CL` (GPU), and `dlc/` was empty. Root cause: using the **AOT package** (no
compiler plugin) while feeding it an un-precompiled `.tflite`.
**Fix**: switch to the **JIT package** (`_jit.zip`, with `libLiteRtCompilerPlugin_Qualcomm.so` +
`libQnnHtpPrepare.so`), which can compile the graph to HTP at runtime.

### case 5: JIT compilation is slow and looks like a hang

After the compiler plugin loads, QNN validates op by op (`Validating ... INT8`, fast), and then the
**app process goes silent for several seconds** (HTP graph finalize runs on the cDSP and does not
log per line) — this is **not a crash** (no SIGABRT). It is first-compile cost, amplified further by
`O3` + diagnostic DEBUG/OPTRACE.
**Fix**: for debug use `HTP_OPTIMIZE_FOR_PREPARE` (fastest compile), **do not enable the diagnostic
marker** while testing, and **wait 20–30 s** after launch for the first frame to finish compiling.
`PREPARE` optimizes inference less; AOT is a possible experimental alternative to reduce initialization work.
Three OptimizationLevels: `PREPARE` (fastest compile) < `INFERENCE` < `INFERENCE_O3` (fastest
inference).

### case 6: bundletool reports minSdk < base

`Modules cannot have a minSdkVersion lower than the base module`. The zip's modules ship
minSdk=31; the base was 34 in that historical experiment. **Fix**: set the vendor modules' minSdk ≥ base. (And `title_... not
found` → `app` must have `implementation(project(":...:runtime_strings"))`.)

### case 7 (measurement trap): the GPU's "1 ms" is fake

A GPU (OpenCL) `run()` **enqueues asynchronously** and returns in ~1 ms; the real computation is
settled when you **read the output back**. So "sem is 1 ms on the GPU" is not real latency — the
real cost hides in `outputReadTimeMs` (~14–30 ms). When comparing, sum `infer + read`; do not put
the GPU's async enqueue time next to a synchronous backend's number.

---

## 6. Verification checklist (confirm you are really on HTP)

After installing (do it with diagnostics off first, and give the first frame time to compile):

1. logcat has `Obstacle model initialized with NPU`
2. det's line is `Replacing N/N ... DispatchDelegate` (**not** LITERT_CL / TfLiteXNNPackDelegate)
3. no `No dispatch library` / no `No compiler plugin found`
4. `obstacle runtime tensors ... accelerator=NPU` (det actually ran)
5. (with diagnostics on) `files/litert_npu_diagnostics/dlc/` is non-empty
6. read real latency from the app's debug panel `obsMs` (logcat does not print per-frame ms)

---

## 7. AOT + AI Pack + Feature Delivery (unimplemented delivery option)

These are technical considerations for experimental NPU delivery, **not the official release process, shipped capabilities or a committed roadmap**. Current public distribution is independent of Google Play.

### 7.1 Architecture: two independent delivery lines

Manage AOT-compiled models separately from device-specific dispatch runtimes. AI Packs and dynamic features are possible delivery mechanisms; both require device matching and version-contract validation.

### 7.2 AOT model compilation (offline, Python)

Evaluate upstream LiteRT AOT tools, target SoCs and QNN versions. Historical JIT observations do not establish AOT compatibility.

### 7.3 Delivering models with an AI Pack

If adopted, validate asset availability, version integrity, installation and failure behavior. The host currently owns model-source configuration.

### 7.4 Feature Delivery runtime + device targeting

Play delivery would need validation of device groups, runtime matching and installation behavior. A local universal APK experiment is not evidence of correct Play delivery.

### 7.5 Release checklist

Production NPU delivery has not been implemented. Before considering it, validate model accuracy, delegate coverage, real-device latency, installation, failure handling and model/runtime redistribution terms. Follow the official distribution repository's release process for any product change.

## 8. Future work

Development priorities are tracked in [ROADMAP.md](../ROADMAP.md), not in a parallel task list here.

## 9. VLM engine (scene description)

The platform provides interfaces and infrastructure in `sailens-vlm` and `sailens-describe`, with no concrete usable VLM backend by default. Scene description is not shipped in official Sailens v1.0.1. A particular runtime, model and accelerator path must be implemented and validated separately. Historical integration snippets are not an implemented dependency or API contract.

---

## References

- LiteRT NPU docs: https://developers.google.com/edge/litert/next/npu
- Qualcomm NPU performance blog: https://developers.googleblog.com/unlocking-peak-performance-on-qualcomm-npu-with-litert/
- AOT compilation Colab: https://github.com/google-ai-edge/litert-samples/blob/main/compiled_model_api/colab/LiteRT_AOT_Compilation_Tutorial.ipynb
- Play On-device AI (PODAI): https://developer.android.com/google/play/on-device-ai
- Play Feature Delivery: https://developer.android.com/guide/playcore/feature-delivery
- MediaPipe LLM Inference (VLM, Android): https://developers.google.com/edge/mediapipe/solutions/genai/llm_inference/android
