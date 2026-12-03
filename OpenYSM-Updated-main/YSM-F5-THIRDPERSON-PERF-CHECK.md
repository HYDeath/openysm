# YSM：F5 第三人称模型导致 FPS 暴跌 — 检查结论与后续方案

> 检查日期：2026-11-02  
> 本文为只读排查与诊断计划；本轮没有改动源码，也没有在游戏内复现/采集新的 JFR。

## 用户现象

切到 F5 第三人称后，只要看到 YSM 玩家模型，FPS 就明显下降；OpenGL 与 Vulkan 均有，看到其他玩家也会发生。目标是先定位，不直接猜着改优化。

## 当前源码状态（已核实）

当前工程：`E:\开发项目\瑶光\1\OpenYSM-Updated-main`，版本 `2.6.6.18`，Minecraft 26.3。

### 26.3 已经有跨后端 GPU 蒙皮路径

要区分早期交接文档中的旧状态：现在源码有一套新的 RenderPearl GPU skinning 实现，入口在：

- [YsmBufferSource.java](common/src/mc263/java/rip/ysm/render/YsmBufferSource.java)：将模型 skin frame 排队；不符合条件时 CPU replay。
- [YsmSkinGpu.java](common/src/mc263/java/rip/ysm/gpu/skin/YsmSkinGpu.java)：决定 GPU/CPU 路径；支持 `-Dysm.gpuskin=0` 强制 CPU 作为 A/B。
- [YsmSkinMesh.java](common/src/mc263/java/rip/ysm/gpu/skin/YsmSkinMesh.java)：每个模型建一次持久顶点/索引 buffer。
- [YsmSkinFeature.java](common/src/mc263/java/rip/ysm/gpu/skin/YsmSkinFeature.java)：通过 RenderPearl feature 执行 GPU draw，不是直接 OpenGL 专用实现，理论上可在 OpenGL/Vulkan 共用。
- [YsmSkinPipelines.java](common/src/mc263/java/rip/ysm/gpu/skin/YsmSkinPipelines.java) 和 [ysm_skin.vsh](common/src/main/resources/assets/yes_steve_model/shaders/core/ysm_skin.vsh)：GPU 骨骼蒙皮 shader/pipeline。

配置默认值：`UseGpuRenderer=true`、`FastSkin=true`、`ModelRenderDistance=128`、`AnimationDistanceLod=true`（见 [GeneralConfig.java](common/src/main/java/com/elfmcys/yesstevemodel/config/GeneralConfig.java)）。是否真正走 GPU 仍取决于 model cache、render type、shaderpack、preview 等运行时 eligibility 条件；不能只看配置推断。

### GPU 路径还有 CPU 固定工作，且会按提交分别上传/绘制

从实现看，GPU 蒙皮并不等于零 CPU 开销：

1. 每个 player render 仍需动画/骨骼矩阵准备；[NativeModelRenderer.java](common/src/main/java/com/elfmcys/yesstevemodel/geckolib3/geo/NativeModelRenderer.java) 的 `fillFrame/prepareBones` 在 CPU 上算骨骼矩阵、可见性及顶点统计。
2. [YsmSkinFeature.java](common/src/mc263/java/rip/ysm/gpu/skin/YsmSkinFeature.java) 的每个 submit 会打包骨骼数据，并对 bone buffer 与 draw uniform 分别调用 `TransientMemory.uploadGpu()`；执行阶段对每个 prepared submit 单独 draw。多人、多贴图/多 render type 时，这些按实体/提交增长。
3. 不是所有模型都符合 GPU 条件：当前 GPU 仅接受匹配的 cutout-cull pipeline、已通过 fast cache 首次验证、非 shaderpack、非预览等情况；其余会走 CPU replay。半透明贴图的少数真正半透明 quad 也会保留 CPU pass。
4. Fast cache 对新模型第一次遇到时会 build cache 并运行 slow/fast 对照验证；模型种类多或频繁换模型时，冷启动开销可能再次出现。应区分一次性首帧卡顿和稳定持续掉帧。

因此“两个 backend 都掉”更像共享的每实体 CPU 动画/准备/提交成本或 GPU draw/upload 数量问题，而不能先归因于某一个图形后端。以上是源码层面的候选解释，尚未对当前现象完成采样证明。

### 现有 perf 日志有帮助，但不足以独立归因

[YsmPerf.java](common/src/main/java/com/elfmcys/yesstevemodel/client/perf/YsmPerf.java) 默认每 60 秒输出一行 `[YSM] perf ...`。现有字段大致覆盖 `player`、`skin`、`replay`、`hook`、async wait、GC、分配量、frame p99/max：

- `player` 是玩家 renderer 整体耗时，可能包含模型与 armor/cape/elytra/手持物 layer。
- `skin` 是骨骼/CPU skin preparation 一类时间，不含 GPU 实际执行时间。
- `replay` 同时记录 CPU replay 和 GPU feature 的 prepare/upload 时间，不能直接当成“GPU 耗时”。
- 没有按实体、模型、GPU/CPU 路径、bones/quads、每帧 YSM 玩家数、每帧 draw/上传数完整拆分。

因此先采同一场景的 JFR + perf 行；必要时补少量临时计数，而不是马上重写 renderer。

## 候选热点（优先验证顺序）

### P0：GPU eligibility 是否让大量玩家静默回到 CPU

这是最先应确认的。源码允许 fallback，但 release 默认不会逐模型打印拒绝原因；`ysm.debug.gpu` 打开后才记录一次性 reject 理由。对照启动日志是否出现：

- `[YSM] GPU skinning is active: first model queued ...`
- `[YSM] GPU skinning: first draw submitted ...`
- `[YSM] GPU skinning disabled ...` / `GPU skinning declined ...`（诊断开关下）

首个模型成功并不能证明所有玩家都走 GPU：不同模型/texture/render type 可能不同。建议受控测试同时记录各类模型是否走 GPU，避免把 CPU fallback 误判为 OpenGL/Vulkan 慢。

### P1：每帧玩家数量 × 每个模型的 CPU skin/动画成本

F5 把本地玩家身体放进视野；其他 YSM 玩家也各自需要提交。若 YSM 玩家的模型有很多 bones/quads，CPU 动画、`prepareBones`、first-draw fast-cache 验证和 GPU 上传随实体数量叠加。若 `player`/`skin`/`replay` 上升、JFR render thread 显示 YSM 栈占比同步上升，优先从减少可见实体工作和按模型复杂度做 LOD 入手。

### P2：GPU 上传与 draw submit 数量，而非单纯 GPU 蒙皮运算

持久 mesh 避免重复上传静态顶点，但每帧骨骼 buffer 仍按提交上传；每个 prepared submit 分开绘制。若 JFR 的 YSM CPU 份额低而 GPU busy/high frame time，下一步需要 GPU timing capture（backend 支持的 timestamp/query 或外部 profiler），看是否由 draw call/带宽/顶点量造成。

### P3：超出模型本体的 player render layers 和渲染重复

[CustomPlayerRenderer.java](common/src/main/java/com/elfmcys/yesstevemodel/client/renderer/CustomPlayerRenderer.java) 还挂了手持物、披风、鹦鹉、盔甲、鞘翅 layers；[ReplacePlayerRenderEvent.java](common/src/main/java/com/elfmcys/yesstevemodel/client/event/ReplacePlayerRenderEvent.java) 计时包住完整 player renderer。若 `player` 高而 `skin/replay` 不高，需要按 layer/渲染 pass 细分，而不是只优化蒙皮。

### P4：模型复杂度与半透明 CPU remainder

大模型的 bones、quads、材质数，及需要真实混合的 translucent quad 数会决定顶点/上传/CPU replay。之前 2.6.6.12 的一次专项测试中，Doro 约 21k vertices，JFR 中移除全 cutout 模型的 translucent quad sorting 后，单 Doro 约节省 0.35ms/frame；但普通模型接近 0，且另一轮 live JFR 中 YSM 仅约 1.7% render-thread Java CPU。它们是旧版本/特定场景的参考数据，不代表当前 2.6.6.18 + F5 场景；本次症状必须重新测量。

## 推荐的只读诊断流程（新会话可执行）

### 1. 固定可重复场景

尽量选同一世界/服务器、相近视角和相同一批玩家，等待资源/模型加载和 shader warmup 完成后测量。记录：版本、backend、分辨率/渲染距离、shaderpack 状态、场上 YSM 玩家数量、是否本地/别人模型、FPS 或 frametime。每组至少采 60 秒，不要用切换后的前几秒当稳态。

### 2. 做最小 A/B 矩阵

保持位置/相机/场景一致，只改一个变量：

| 场景 | 目的 |
|---|---|
| F5，场上没有其他 YSM 玩家 | 单独量本地第三人称模型开销 |
| F5，同一视角其他 YSM 玩家从 0 增至 N | 看成本是否随可见玩家数近似线性增长 |
| 第一人称 vs F5 | 估本地身体/阴影/第三人称姿态额外成本 |
| 当前默认 GPU 路径 vs JVM 启动参数 `-Dysm.gpuskin=0` | 分辨 RenderPearl GPU feature 与 CPU fallback 哪边更慢；必须完整重启客户端，且需确认两边 GPU/CPU eligibility 与画面一致 |
| OpenGL vs Vulkan | 在同一硬件/场景分别复测；如果 YSM CPU 栈/耗时接近但帧率差异大，才重点查 backend/GPU submit | 
| 模型渲染距离不同 | 验证距离裁剪能否降低可见 YSM 数量与 frametime |

注意：仅把 GPU skin 关掉是诊断 A/B，不预设哪条路径应该更快；对不同模型和显卡可能相反。F5 本地模型若有外部第一人称身体/自由视角类 mod，也记录其状态，避免把“同一玩家被两个模组都提交”误判为 YSM 内部重复。

### 3. 收集数据

- 日志：完整 `[YSM] perf ...` 行、GPU skin active/disable/reject 日志、客户端 backend 行。
- JFR：每种重点状态至少 60–90 秒，查看 render thread 的 CPU samples 与 allocations；关注 `NativeModelRenderer.prepareBones/emitBones/writeQuad`、`YsmSkinFeature.prepare/execute`、动画/Molang、player layers、RenderPearl/Sodium 提交栈。若 profiler 显示 YSM 占比低，停止把优化范围限定在 YSM。
- GPU 侧：JFR 不足以判断 GPU busy，必要时另取 GPU timing capture。OpenGL 与 Vulkan 分别采，不用平均 FPS 单指标做结论。
- 旧测试工具可能仍在 `C:\gtmp\ysmtest\jfr-ab.ps1`，使用前先核对当前工具脚本/客户端路径；不要对正在连接服务器的正式客户端注入自动输入。之前的隔离测试流程见本地记忆“Isolated Vulkan test client for OpenYSM”。

## 若数据证实 YSM 是主因，优化方向建议

按风险/预期收益排序，不在本轮实施：

1. **补齐低开销诊断计数**：每秒 visible YSM player 数、每帧 GPU/CPU submit 数、fallback reason 计数、每类模型 bones/quads/vertices/translucent count；避免每实体逐帧日志。
2. **扩大可配置的玩家模型距离/动态 LOD**：对远距离远程玩家切原版/低更新率/低细节路径；现有 `ModelRenderDistance` 是 128 block，确认当前值及距离策略是否命中。对远处降低动画更新频率比单纯减少 GPU 顶点更可能同时减 CPU 与 GPU。
3. **降低动画与骨骼求值频率**：利用现有 `AnimationDistanceLod`；检查离屏、遮挡或低帧预算时能否跳过完整 Molang/physics，显示上一帧 pose，而不是每个模型都持续完整求值。
4. **避免每个 submit 两次 transient upload**：评估把一帧内多个 model 的骨骼矩阵/Draw 数据打包进更大的 arena/buffer，再按 offset slice；合并同 pipeline 的 draws/实例化需确认 RenderPearl 与每模型不同 pose/bone data 的限制，属于中等以上架构改动。
5. **减少 CPU 顶点 replay 与 layer 工作**：先用 JFR + translucent 统计定位，再针对确认的高成本 layer/模型进行缓存或简化；不要无证据删披风/盔甲/半透明排序，以免回归模型表现。
6. **降低首帧验证/冷 cache 的停顿**：在模型后台构建或采用抽样验证，但先证明当前是模型切换/加入服务器时的尖峰，不要把一次性验证开销当稳态 FPS 问题。

## 当前结论

目前没有足够数据断定是“GPU 蒙皮太慢”或“Vulkan/OpenGL 的 YSM 路径有问题”。源代码表明两种 backend 可共用 RenderPearl skinning，但 GPU 路径依旧每个玩家做 CPU 骨骼准备、瞬时上传和单独绘制；不符合条件的模型则 CPU fallback。旧 JFR 曾显示某场景 YSM 占比很低，旧模型优化曾带来单模型约 0.35ms 改善。下一步应优先做**同场景 F5 vs 第一人称、不同可见 YSM 人数、GPU skin on/off 的 60–90 秒 JFR A/B**，并确认 fallback 占比；拿到数据后再决定从 LOD、骨骼/动画、transient upload/draw batching 或 render layers 哪条线优化。
