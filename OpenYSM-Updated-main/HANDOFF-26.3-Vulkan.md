# YSM 26.3 Vulkan 兼容：移交文档（2026-10-16）

## 更新 7（2026-10-17 18:45）：2.6.6.18 —— 模型同步不再扫盘卡顿（**已构建，按用户要求先不发布**）

问题：服务端增删模型或玩家换服后，客户端同步要做的磁盘工作和"新增了几个模型"成倍相关。下载本来就是按内容哈希按需的（只请求本地缓存没有的，加 1 个只下 1 个），卡的是下载之前的**检查**：

- `findReusableCachedFile` 和 `verifyModelIndexAndRequest` 对每个已缓存模型各调一次 `YSMClientCache.verifyFileContent`（整个文件 `readAllBytes` + CityHash），每次同步每个文件读 2 遍。
- 本地没有的模型会进 `findCacheFileByContent`：把所有文件夹里所有 40 位文件名的缓存文件逐个整文件校验一遍，缺 M 个模型就扫 M 遍（M × 缓存文件数次整文件读取）。用户 `latest.log`：16:03:34 握手，16:04:41 才发出 `Requesting 136 missing models`。
- 服务端删掉的模型只从内存里释放，`cachedModelFilesById`（模型界面的"已知模型"）要退出重进才清。
- 磁盘缓存上限写死 512 MB，全部模型缓存已有 463 MB。

做法：

- `YSMClientCache.contentXor(File)`：`calculatedHash ^ storedHash`，按（路径、大小、修改时间）记忆。`verifyFileContent` 判定"文件属于 (hash1, hash2)"等价于 `contentXor == hash1 ^ hash2`，所以 `verifyFileContentCached` 与原函数结果一致，只是没变的文件一个会话内只读一次。
- `ClientModelManager.ContentIndex`：按内容找文件改成每次索引同步最多建一次 `xor → 文件` 的表（首次使用时），不再每个缺失模型扫一遍。
- 同步后把新索引里不存在的模型从 `cachedModelFilesById` 剔除，并通知界面刷新。
- `GeneralConfig.CLIENT_CACHE_MAX_MB`（配置项 `ClientCacheMaxMB`，默认 1024，范围 128–16384）取代写死的 512 MB；`trimClientCache` 删文件时同步忘掉它的记忆。
- 没动的：缓存文件夹名仍是服务端的索引哈希（索引一变就换文件夹并整份复制）。要彻底解决需要服务端固定文件夹名，用户已同意做但**不是现在**（部署时机见下）。

验证：`C:\gtmp\clientcache-test\CacheTest.java`（独立编译运行，不依赖 Minecraft）：60 个文件 × 5 组 (hash1, hash2) 与原 `verifyFileContent` 答案逐一一致；短文件/缺失/目录/null、文件改动后重读、损坏文件被拒、trim 后不串号都过；20 个不在缓存里的模型在 150 个文件（约 211 MB）的缓存上，旧循环 2365 ms 且随缺失数线性增长，新做法一次建表 989 ms（会话内只有第一次）+ 查表 0 ms。同一台机器上整份 463 MB 缓存读+哈希一遍约 0.36 秒（热缓存）。`:fabric:build`（含 `verifyReleaseJar`）26.3 与 26.1.2 都通过。**没有在隔离客户端里启动过**（用户的游戏正开着，没去抢 GPU），同步路径本来也只在连真实服务器时才走；单人世界里测不到。

已知的取舍：大小和修改时间都没变的文件被悄悄改坏，一个会话内发现不了（原先每次都会重新校验）。真被读取解析时仍会失败；退出重进会重新校验。

产物（**未复制到 `CSGO专属\构建`，也未部署**）：`C:\gbuild\openysm\fabric\libs\openysm-fabric-2.6.6.18.jar`（26.3，SHA256 `6ACA88D5F639DAC51A2C0CD22894041AA448EF9F4B9EAFAB55B4EDB06C10CB8B`）、`C:\gbuild\openysm-mc261\fabric\libs\openysm-fabric-2.6.6.18.jar`（26.1.2，SHA256 `6DE07881509566B8AFB78815E3DDBC9CCE537D663E06A8AA61106256BEE6813A`）。要发布时按惯例复制成 `[O][YSM模型]OpenYSM-fabric-2.6.6.18-mc26.3.jar` / `...-mc26.1.2.jar`。修改前的文件在 `_backup\2026-10-17-pre-sync-fix\client-files\`。

和服务端部署的关系：bridge 1.1.0 算出的模型索引哈希和条目顺序与旧 bridge **完全一致**（`gradle indexHash` 在真实 280 个模型上比过），所以单独部署 1.1.0 不会让任何客户端换缓存文件夹。只有真的增删模型（比如删 16 个重复模型）才会换一次；旧版 MOD 那时要把全部模型重新下载一遍，新版 MOD 是复制。

## 更新 6（2026-10-17 16:35）：2.6.6.17 —— 轮盘"锁定"被误翻转、换维度/跨服后动作被重置（客户端部分）

用户反馈：跨服/传送/换世界之后，轮盘中间的"锁定"原来是开、之后变成关；如果当时在做动作，动作也被重置成默认。服务端（Velocity 桥）那一半在 `openysm-velocity-bridge` 里改（桥不再在每次回放时发"清除动作"，并且记住每个玩家当前的动作）；这里只记客户端。

### 根因（客户端）

- **锁定翻转**：`AnimationLockEvent` 里原始按键回调（默认 `L`，26.x 的 SDL 扫描码 15）在**任何界面**都会 toggle——聊天栏里打一个字母 `L` 就把锁定翻掉了。`animationLocked` 是静态变量，从不持久化，重进游戏永远是"关"。2.6.6.15 在隔离客户端实测：聊天栏里连按 3 次 `L`，锁定 `true → false`。
- **动作被重置，两条路径**：
  1. `PlayerCapability.copyFrom`（`CLIENT_PLAYER_RESPAWN`，换维度/重生时会新建玩家实体）没有复制当前动作。2.6.6.15 实测：`old[switching=true action=extra0] -> fresh[switching=false action=idle]`。
  2. `S2CSetModelAndTexturePacket.CLIENT_MODEL_STATE_CACHE`：实体被替换时会把"最后一个 set-model 包"重放一遍，这个包带 flag 2048 + 空 key，意思是"清除动作"，于是重放等于清掉刚复制过去的动作。2.6.6.15 实测：重放后 `switching=false`。

### 改动

- `AnimationLockEvent`：按键只在"没有界面"或轮盘界面（`AnimationRouletteScreen` / `ModernAnimationRouletteScreen`）里生效；`toggleLock()` 走 `setLocked(…, "button")`；每次变化打一行 `[YSM] Roulette lock -> on/off (reason)`，加 `-Dysm.debug.lock=1` 还会打调用栈（以后再出现"莫名变关"可以直接看是谁改的）。
- `GeneralConfig.ROULETTE_LOCKED`（配置项 `RouletteLocked`，默认 `false`）：锁定状态持久化，`register()` 时恢复。
- `S2CSyncPlayerStatePacket.handleCapability(entity, message, applyModelSwitch)`：缓存重放（`applyCachedState`）传 `false`，不再应用 flag 2048；正常网络包仍然传 `true`。
- `CustomPlayerEntity.copyActionFrom(other)`，`PlayerCapability.copyFrom` 调用它：把旧实体正在做/正在切换到的动作带到新实体（空 key 和 `idle` 不带）。

### 验证（隔离 26.3 客户端 `C:\gtmp\ysmtest`；脚本 `cmds-keys.txt` / `cmds-lock.txt` / `cmds-dim.txt`）

| 场景 | 2.6.6.15 | 修复后 |
| --- | --- | --- |
| 聊天栏里按 3 次 `L` | `lock=false`（被翻掉） | `lock=true`（不动） |
| 轮盘界面里按 `L` | 切换（预期） | 切换（预期） |
| `copyFrom` 之后新实体 | `switching=false action=idle` | `switching=true action=extra0` |
| 缓存重放之后 | `switching=false` | `switching=true action=extra1` |
| 换维度（下界）后 6 秒的 `lock` | `true` | `true` |

注意：单人世界里换维度时，**内置的 YSM 服务端自己**会发 `stopAnimation`，所以"换维度后动作仍在"这一项在单人世界里测不出来（新版 6 秒后仍是 `action=extra0`，回主世界后变 `idle`，旧版换维度立刻变 `idle`，差异只说明客户端没有多清一次）。真正的多服场景要等桥部署后在实机看。

### 产物与部署

- 版本号 `mod_version = 2.6.6.17`（2.6.6.16 已被另一个会话用在"首次绘制校验竞态"那一版上，所以没有覆盖它）。
- `[O][YSM模型]OpenYSM-fabric-2.6.6.17-mc26.3.jar`，SHA256 `58733AA43C62EAF54F34148CE708167483072649F12EE1EE8DA9FEFD3144AA12`；`...-mc26.1.2.jar`，SHA256 `87628583585C667D6A8781791CA88C66261B0FC5909F0562ADFA151AA11E44BA`。
- **未部署到用户的游戏实例**（用户的两个实例当前仍是 2.6.6.16）。要换：游戏完全退出后 `swap-ysm.ps1 -From 2.6.6.16 -To 2.6.6.17`（另一个实例加 `-VersionName '26.3-Fabric 0.19.5'`）。
- 修改前的文件备份在 `_backup\2026-10-17-pre-fix\client-files\`。

## 更新 5（2026-10-17 15:50）：2.6.6.16 —— 修首次绘制校验的竞态；骨骼矩阵的统计与结论

### 首次绘制校验的竞态（真问题，已修）

- 现象：测试客户端里偶尔出现 `[YSM] fast skin fallback quads=N maxErr=1.0`。`maxErr=1.0` 是"顶点数不一致"的哨兵值。一次出现就是**整个会话**该模型 `fastState = 2`：之后每帧走 `emitSlow`（慢路径，逐顶点 `Vector4f` 变换），而且 `fillFrame` 返回 false，**永远用不上 GPU 蒙皮**。慢路径对一个 1.6 万面的模型约 1.3 ms/帧，快路径+GPU 约 0.05 ms。
- 根因：`NativeModelRenderer.verify()`（首次绘制时跑一次）先后用 `emitSlow`、`emitFast` 各算一遍姿态，两遍各自调用 `prepareBones` 读同一个 `boneParams`；而异步动画线程（`YSM Worker`）在这期间还在往 `boneParams` 里写。动画刚启动时骨骼在显示/隐藏间切换，两遍看到不同的姿态 → 顶点数不同 → 误判为"快路径不准"。
- 修复：`fastReady` 里先 `boneParams.clone()` / `stateBuffer.clone()`，两遍都用这份快照。校验失败时多打一行 `fast skin verify: vertex count differs (slow path X vs fast path Y)`。
- 证据：旧版（2.6.6.15 及更早）在隔离客户端里，已知的几次加载共 5 次被踢（一轮 10 个模型里 2 次、4 个模型里 1 次、40 个不同模型里 1 次，其余几轮为 0）；新版连续两轮共 80 个不同模型（用户库里按名字排序的前 80 个、体积 <1.5 MB）**0 次**，没有任何 `fast skin` 警告、没有 GPU 蒙皮被关闭。旧版按约 5% 的踢出率，80 次里 0 次的概率约 1.6%——不是铁证，但机制（两遍读到不同姿态）和现象吻合。**用户自己实机的日志（本次会话和之前所有会话）里没有出现过这条警告**，所以这个问题在他的真实环境里还没咬到过；但每个新加载的模型都有概率遇到。
- 这也纠正了"更新 4"里的一个错误结论：Kenzaki 在第一次性能测试里 `skin≈1.3 ms`、GPU 开关对 `replay` 没影响，并不是"骨骼多"——它只有 444 根骨骼（265 根可见），当时最可能是被这个竞态踢进了慢路径。修复后重测见下表。

### 重测：半透明混合拆分的 `replay`（ms/帧；6 秒窗口；2.6.6.16）

| 模型（真半透明面占比） | 全 CPU 路径 | 混合路径 |
| --- | --- | --- |
| Waiifu（2.3%） | 0.18–0.20 | 0.048 |
| Keqing（40%，大多在隐藏骨骼上） | 0.27–0.28 | 0.038 |
| Shu（20%） | 0.33–0.38 | 0.16–0.17 |
| Kenzaki（79%） | 0.38 | 0.33–0.36（多数面确实半透明，只省了不透明的那 21%） |

`skin`（骨骼矩阵）：Waiifu 0.045、Keqing 0.06–0.07、Shu 0.07–0.09、Kenzaki 0.11 ms/帧。

### 骨骼矩阵能不能再省：统计与微基准的结论是"不值得改"

- 统计（`-Dysm.debug.bones=1`，每个模型在第 300 次调用时打一行 `bonestats`，只统计骨骼数 >100 的模型）：

| 模型 | 骨骼总数 | 可见 | 有几何的可见骨骼 | 可见且旋转全 0 |
| --- | --- | --- | --- | --- |
| Doro | 993 | 184 | 129（70%） | 103 |
| Keqing | 206 | 136 | 119（88%） | 88 |
| Shu | 181 | 159 | 134（84%） | 62 |
| Waiifu | 103 | 92 | 77（84%） | 48 |
| Wisadel | 237 | 228 | 168（74%） | 107 |
| Kenzaki | 444 | 265 | 176（66%） | 120 |

  可见骨骼只有 100–265 根；缩放 ≠ 1 的只有个位数到 28 根。
- 微基准（`C:\gtmp\ysmtest\BoneBench.java`，JOML 1.10.8，1500 根骨骼）：现在的"局部矩阵链 + 打包"约 62–82 ns/骨骼；把 `rotateZ/Y/X` 换成 `rotateZYX` 并跳过全 0 旋转后降 15–20%（结果与原来逐位相同，最大差 0.0）；再跳过无几何骨骼的打包再降约 10–15%。对一个有 150–250 根可见骨骼的模型，这是**每帧每个模型省 5–10 µs**；实测的 `skin` 是 45–110 µs，里面还有数组清零/拷贝等固定开销。
- 结论：收益太小，不值得为它动全局的骨骼姿态计算（出错的影响面是所有模型）。如果以后真有人同屏几十个玩家再回头做，优先级：跳过无几何骨骼的打包 > `rotateZYX` + 跳过零旋转。
- CPU 上更大的块是 `player`（约 0.2–0.4 ms/玩家，含动画和各层渲染）。没有做 Molang 求值的剖析。

### 其它

- `-Dysm.debug.bones=1` 现在输出 `[YSM-DEBUG] bonestats visible=… withFaces=… noRotation=… scaled=… of N bones`（第 300 次调用时；以前是第一次调用，姿态还没稳定）。
- 压测脚本：`C:\gtmp\ysmtest\cmds-stress.txt` / `cmds-stress2.txt`（用户库里 40+40 个 `.ysm`，每个 `ysm model set` 后等 ~6.5 秒），数 `fast skin` 警告。
- **`swap-ysm.ps1 -Wait` 的后台等待有一个坑**：我先后台起了 14→15 的等待，用户退出游戏的瞬间它就把主实例换成了 15，而我正好在重新起一个 14→16 的等待并 `Stop-Process` 掉旧的——新的等待因为"mods 里已经没有 14"直接报错退出。结果：主实例先变成 15，再用不带 `-Wait` 的 `swap-ysm.ps1 -From 2.6.6.15 -To 2.6.6.16` 换到 16。以后改目标版本要先看旧等待是否已经执行完。
- 产物：`[O][YSM模型]OpenYSM-fabric-2.6.6.16-mc26.3.jar`，SHA256 `C2EFEBA6B99B4DE1C3C0B1BE28FA9B0FF5A3BF33DBA7F7079DAFDC08D7F3C07A`；`...-mc26.1.2.jar`，SHA256 `2A8C0FC886F920BF56410AACC16ABED2BDAE742EAC19890EDD43ADA2C4008F00`。两个都 `:fabric:build`（含 `verifyReleaseJar`）通过；26.3 发布件与压测用的是同一个文件（哈希相同）；26.1.2 仍然只构建、没进游戏验证。
- **部署状态：已完成**（用户退出游戏后）。`26.3-瑶光天工` 和 `26.3-Fabric 0.19.5` 当前启用的都是 2.6.6.16（SHA256 与发布件一致）；2.6.6.15 / 14 / 12 / 11 / 10 各保留为 `.jar.off`（Fabric 0.19.5 那边是 15 / 14 / 5）。回退到 15：游戏完全退出后 `.\swap-ysm.ps1 -Rollback -From 2.6.6.15 -To 2.6.6.16`（另一个实例加 `-VersionName '26.3-Fabric 0.19.5'`）。`swap-ysm.ps1` 默认值现在是 2.6.6.14 → 2.6.6.16。

## 更新 4（2026-10-17 14:50）：2.6.6.15 —— 半透明贴图的模型也走 GPU（"混合拆分"）

> 注：下面 2.6.6.15 的性能表里 Kenzaki 一行和"`skin` 在骨骼多的模型会到 1.3 ms"的说法是错的（那一轮测试里该模型很可能被首次绘制校验的竞态踢进了慢路径），以"更新 5"里的重测为准。

用户问："走 GPU 效益很大，为什么半透明的只能靠 CPU？CPU 能不能再优化？"这一版回答前半句：不需要整套模型留在 CPU 上。

### 问题与数据

- `TranslucencyScanner` 只要某张贴图上**任何一个面**的 UV 区域里有一个 `0 < alpha < 255` 的像素，就把**整张贴图**标成半透明，渲染类型变成 `entityTranslucentCull`（有混合）。`YsmSkinGpu.trySubmit` 只接受不混合的 `ENTITY_CUTOUT_CULL`，于是整个模型回到 CPU 顶点发射 + 原版逐四边形排序。
- 用户模型库（276 个）里 35.5% 的模型被标成半透明，但这些模型里真正含半透明像素的面只占 4.3%，中位数 0.19%。为不到 1% 的面，把其余 99% 的顶点拖回了 CPU。

### 做法

- **每个四边形、每张贴图一个"需要真混合"的位。** `TranslucencyScanner.scan` 现在顺带算出 `lastMask`（第 t 位 = 这个面在贴图 t 上有半透明像素；63 位表示 ≥63 的所有贴图）→ `GeoModel.BakedQuad.translucentMask` → 快路径缓存里的 `GeoModel.fastTrans[quad]`，以及每张贴图的计数 `fastTransCount[t]`。`all_cutout` 模型的位全 0。
- **GPU 绘制不透明的面。** `IGeoRenderer.renderWithBoneAndRenderType`：当 `renderType == GeoRenderTypes.translucent(tex)`（即"因贴图被标记而选的半透明类型"，隐身/发光轮廓等其它类型不在此列）时，把同一张贴图的 `GeoRenderTypes.cutout(tex)` 作为 `opaqueType`，连同贴图序号交给新的 `YsmBufferSource.tryDeferSkin(..., opaqueType, textureIndex)` 重载。`submitSkin`：
  - 该贴图没有任何真半透明面（`fastTransCount[t] == 0`）→ 整个模型按 cutout 走 GPU；
  - 有 → GPU 画其余的面（顶点着色器把"这张贴图上半透明"的四边形丢出裁剪体），CPU 只发射那几个真半透明的面（`SkinFrame.transFilter = t`，`emitBones` 只写 `fastTrans[q]` 第 t 位为 1 的四边形），仍用原来的半透明渲染类型，保留混合和原版排序；
  - 两者共用同一个 `SkinFrame`（只读），用 `SkinFrame.refs` 引用计数，最后一个用完的归还池子（不复制骨骼矩阵）。
  - GPU 不合格（光影包、预览、extra player、`fastState != 1`、功能关闭或本会话已失败）→ 和以前完全一样，整个模型走 CPU 全量回放。
- **着色器/管线。** 顶点属性 `BoneIdx`（`R32_UINT`）现在是 `骨骼序号(低16位) | 半透明位(高16位)`；UBO `YsmDraw` 从 32 字节变成 48 字节，多了 `ivec4 Options`（x = 贴图序号 0..15，y = 1 表示"跳过本贴图上半透明的四边形"）。`ysm_skin.vsh` 对"隐藏骨骼"和"CPU 负责的半透明面"用同一个丢弃手法。`YsmSkinMesh` 在骨骼数 > 65535 时拒绝构建（回到 CPU）。
- **边界。** 高 16 位里半透明位只有 0..14 号贴图是精确的（第 15 位 = "≥15 的任意贴图"），所以贴图序号 ≥ 15（`YsmSkinMesh.EXACT_TEXTURES`）时不拆分，整模型走 CPU，和以前一致。贴图被外部覆盖（`SpecialPlayerRenderEvent.setTextureLocation`，即 `renderEntityWithTexture` 的 `identifier` 非空）时也不拆分：半透明位是按模型自己的贴图扫出来的，对不上覆盖贴图；正常渲染里这个值是 null。26.1.2 没有 GPU 路径：只多了数据结构（位数组），`tryDeferSkin` 的新重载直接返回 false，行为不变。
- 调试：`-Dysm.debug.gpu=1` 时每个模型/贴图打印一次 `[YSM] GPU hybrid: texture N flagged translucent, X of Y quads really need blending (CPU), the rest is drawn on the GPU`。

### 验证（隔离的 26.3 测试客户端）

- Vulkan 和 OpenGL 两个后端都跑了：Keqing（5635/13902 个面真半透明）、Shu（1188/5891）、Waiifu（110/4764）、Wisadel（173/6338）、La Pluma（67/4164）、Kenzaki Tsurugi（12619/15978）。画面里主体、头发、裙摆、半透明的玻璃质剑刃都在，没有缺面、没有重影；日志无异常，没有 `GPU skinning disabled`。
- 普通模型（default / Doro / wine_fox 两个）的 GPU/CPU 对比和之前同一量级，没有回归。
- **像素差对这批模型不可用**：这些 jna 模型自带实时动画（漂浮的剑、尾巴物理、随机"动作"），`/tick freeze` 冻不住（YSM 动画时间按帧累加），同一模式下前后两张图的差都比 GPU 对 CPU 的差还大，所以只能目视对照（`C:\gtmp\doro\hyb_*_montage.png`）。想要确定性的对比需要先给测试代理加"冻结 YSM 动画时间"。
- 性能（`[YSM] perf` 的 `replay`，ms/帧，6 秒窗口，测试客户端与用户的游戏共用 GPU、只有 35–45 fps，只看相对值）：

| 模型（真半透明面占比） | 全 CPU 路径 | 混合路径 |
| --- | --- | --- |
| Waiifu（2.3%） | 0.18–0.21 | 0.04 |
| Keqing（40%，但大多在隐藏骨骼上） | 0.34–0.39 | 0.035–0.043 |
| Shu（20%） | 0.31–0.46 | 0.14–0.16 |
| Kenzaki（79%） | 0.26–0.30 | 0.28–0.29（几乎没收益：多数面确实是半透明的） |

  典型模型（半透明面占比中位数 0.19%）的 CPU 回放几乎降到 GPU 路径本身的开销（≈0.04 ms/帧）。分配：`replayMB` 为 0。

### 剩下的 CPU 成本（回答"CPU 能不能再优化"）

- 现在 YSM 在 CPU 上的大头不是顶点发射，而是**每帧的动画/骨骼**：`[YSM] perf` 里 `player` 约 0.2 ms/玩家（含 `skin`），其中 `skin`（骨骼矩阵）普通模型 0.04–0.09 ms，但骨骼很多的模型会到 1.3 ms（Kenzaki，上千根可见骨骼）。
- 没做、但安全的候选：① `calculateBoneMatrix` 里三次 `rotateZ/Y/X` 换成 `rotateZYX`，旋转全 0 时跳过；② 没有立方体的纯结构骨骼不需要全局矩阵/法线矩阵/打包（GPU 上传也可写零）；③ 动画参数没变的静态骨骼缓存局部矩阵。② 对 Doro 这类模型可能有明显收益，需要先统计"可见但无几何"的骨骼占比。
- JFR 里 `NativeModelRenderer$FrontCapture.addVertex` 帧是 JIT 把 `VertexConsumer.addVertex` 的内联点标成了 `FrontCapture`（首绘校验用的捕获器），实际是在原版缓冲上逐顶点写，不是校验在反复跑。

### 测试脚手架新增

- `imgdiff.ps1`（裁剪区域内的平均绝对差 + 放大差分图；`-File` 方式调用）、`montage.ps1`（多图并排裁剪放大，数组参数要在进程内 `& 脚本 -Files @(...)` 调用，不能走 `powershell -File`）；`gui-shot.ps1` 加了 `-TimeoutSec`；`ctl.ps1 launch` 把测试客户端设为 BelowNormal 优先级（用户可能同时在玩）。
- 聊天栏里"Saved screenshot as …"会叠在画面下方 y≈362–400，裁剪区域要避开，否则 B/CPU 图会因为叠字产生大差异。

### 产物与部署

- `[O][YSM模型]OpenYSM-fabric-2.6.6.15-mc26.3.jar`，SHA256 `2000BEE955A4082B9963226642844B0366B36FBF15C3F4873E096F37722221E6`；`...-mc26.1.2.jar`，SHA256 `91AC378E76089775E4AD62D9D943E30FCAD9A734D28E1F2AC0D841448E002241`。两个都 `:fabric:build`（含 `verifyReleaseJar`）通过；26.1.2 仍然只构建、没进游戏验证。
- `swap-ysm.ps1` 默认值改为 2.6.6.14 → 2.6.6.15，新增 `-VersionName`（默认 `26.3-瑶光天工`，另一个实例用 `-VersionName '26.3-Fabric 0.19.5'`）。守卫（按 `--gameDir` 找进程 + 独占打开当前 jar）没变；已用"游戏运行中拒绝"和"实例不存在时在改动任何文件之前中止"验证过语法。
- **部署状态**：2.6.6.15 先部署过（Fabric 0.19.5 立即、瑶光天工在用户退出游戏后），随后都被 2.6.6.16 取代，当前状态见"更新 5"。上面 2.6.6.15 jar 的哈希是发布过的那一份（`.jar.off` 里保留）。

## 更新 3（2026-10-17 03:30）：2.6.6.13 贴图掩码 bug、2.6.6.14 GPU 蒙皮 + Vulkan 下的 BlurGui

### 2.6.6.13：只修一个 bug（切到第 2、3 套贴图，模型只剩一条手臂）

- 根因：`IGeoRenderer.renderWithBoneAndRenderType` 调 `tryDeferSkin` 时，把**贴图序号 `i`** 传给了 **`renderPartMask`** 参数。主体骨骼的 `partMask` 是 0，`mask != 0 && bone.partMask != mask && bone.partMask != 3` 会把主体骨骼全部跳过：mask=1 只剩左臂子树，mask=2 只剩右臂子树。CPU 回退路径一直是 `renderMesh(..., 贴图序号, 部位掩码 0, ...)`。
- 修复：传 0。26.3 与 26.1.2 共用这段主代码，两个版本都有这个 bug、都已修。
- 验证：`jnaGI_Furina_1.ysm`（black/white/neko 三套贴图）修前只有 black 完整，white/neko 只剩一条飘着的手臂；修后三套都完整。

### 2.6.6.14：26.3 GPU 蒙皮

- **架构**（仅 26.3，26.1.2 没有）：
  - 新增原版"特征"`FeatureRendererType.create("YsmSkin")` + `YsmSkinFeature.Renderer`，由 `FeatureRenderDispatcherMixin` 注册进每个 `FeatureRenderDispatcher`（`mixins.json` 的 26.3 版本里列出；26.1.2 的 `mc261` 版没有）。原版把当前阶段的 `RenderPass` 交给 `executeGroup`，所以深度、雾、光照、剔除、绘制顺序都由引擎负责，我们只换"几何来源"：常驻顶点/索引缓冲 + 每帧骨骼纹理，代替每帧逐顶点写缓冲。
  - `YsmBufferSource.submitSkin` 先问 `YsmSkinGpu.trySubmit`，合格的提交到 `SubmitNodeCollection.solid`；不合格走原来的 `submitCustomGeometry` 回放。
  - `prepareGroup`：取原版 `RenderType.prepare()`（动态变换、纹理、裁剪状态），把骨骼矩阵（每骨 7 个 RGBA32F 像素：4 个模型矩阵 + 3 个法线矩阵）和每次绘制常量（tint / overlay / light，UBO `YsmDraw`）用 `TransientMemory.uploadGpu` 上传。`executeGroup`：`setPipeline` → `bindDefaultUniforms` → `DynamicTransforms` / `YsmDraw` / `BoneData` / 纹理 → 顶点缓冲、索引缓冲 → `drawIndexed`。
  - 管线 `YsmSkinPipelines.cutoutCull()` 克隆 `RenderPipelines.ENTITY_CUTOUT_CULL`（绑定组、深度/颜色状态、剔除），只换顶点着色器 `assets/yes_steve_model/shaders/core/ysm_skin.vsh`；片段着色器直接用原版 `core/entity`（`ALPHA_CUTOUT 0.1`）。顶点属性按名字绑定：`Position` / `UV0` / `Normal` / `BoneIdx`（36 字节）。管线在首次使用时同步编译。
  - 网格 `YsmSkinMesh`：由 CPU 快路径缓存（`GeoModel.fast*`）一次性构建，每个顶点带骨骼索引；非封闭/镜像方块的反向副本和 `NativeModelRenderer.writeQuad` 一致；索引 SHORT/INT 自适应。句柄放在 `GeoModel.gpuMeshHandle`，`GpuRenderPath.disposeMesh` 在模型卸载时关闭缓冲。
  - 隐藏骨骼：矩阵上传为全零，着色器检测 `boneMat[3][3] == 0` 把顶点丢出裁剪体。
- **启用条件**（任何一条不满足就走 CPU 路径，CPU 路径是参照行为）：配置 `UseGpuRenderer` 开且 `UseCompatibilityRenderer` 关；渲染类型必须是 `RenderPipelines.ENTITY_CUTOUT_CULL`（非轮廓、非混合）；没有光影包；不是预览 / extra player；collector 是 `SubmitNodeStorage` 或 `SubmitNodeCollection`；`GeoModel.fastState == 1`。任何一步抛异常：打一次 WARN（`GPU skinning disabled after a failure in ...`），本次会话关掉 GPU 路径。**不要用 `ModelPreviewRenderer.isFirstPersonOnRenderThread()` 做判别**：第一人称视角下它几乎一直为真。
- **开关**：配置 `UseGpuRenderer=false`，或 JVM 参数 `-Dysm.gpuskin=0`。调试：`-Dysm.debug.gpu=1`（每种"拒绝原因"打印一次）。日志里出现 `GPU skinning is active: first model queued` 和 `first draw submitted` 表示在用。（`GPU skinning is not used: Non-OpenGL backend` 是旧的 GL 能力检测的提示，新路径不看它，可以忽略。）
- **验证**：
  - Vulkan 和 OpenGL 两个后端都跑了 6 个模型的前/后视图（default、Doro、taisho_maid、jk、boy、nine_tailed），画面正常。
  - 冻结 tick（`/tick freeze`）后同一运行内背靠背 GPU/CPU 对比：模型区域平均像素差 0.36–0.67，与 GPU 自己两次拍摄的噪声基线（0.27–0.65）同一量级。
  - 穿四件盔甲时 GPU 绘制的主体与 CPU 绘制的盔甲层叠加正确；GUI 模型预览仍走 CPU 路径，不受影响。
  - 故意把着色器改坏：引擎报编译错误，我们只打一次 WARN 并回退 CPU，模型继续正常显示。
- **性能**（JFR，Doro 在屏幕上，约 2.1 万顶点；单位 ms/帧）：

| 路径 | skin（骨骼矩阵） | replay（顶点发射/上传） | 合计 |
| --- | --- | --- | --- |
| 旧 CPU 路径（2.6.6.12） | 0.26 / 0.35 | 0.27 / 0.30 | 0.54 / 0.65 |
| GPU 路径 | 0.27 / 0.24 | 0.04 / 0.05 | 0.31 / 0.28 |
| CPU 路径 + 隐藏骨骼跳过 | 0.14 | 0.24 | 0.39 |
| GPU 路径 + 隐藏骨骼跳过 | 0.16 | 0.04 | 0.20 |

  YSM 在渲染线程 Java 采样中的占比：每千帧 67–76 → 36。**GPU 蒙皮只在重模型 / 人多时有明显收益**；用户实机普通场景里 YSM 本来就只占约 2%，所以那里几乎看不到变化。多人同屏的实际收益没有实测（测试环境只有一个玩家）。
- **没有覆盖**：半透明贴图的模型（2.6.6.15 起已拆分：不透明的面走 GPU，只有真半透明的面留在 CPU，见"更新 4"）、轮廓（发光）、光影包、预览、第一人称手臂、盔甲/披风/鞘翅层仍走 CPU 路径；26.1.2 没有 GPU 蒙皮；首次绘制有一次管线同步编译的卡顿；GPU 路径目前不做逐骨骼的绘制范围合并（隐藏骨骼靠着色器丢弃）。

### 2.6.6.14：隐藏骨骼跳过（`NativeModelRenderer.calculateBoneMatrix` / `prepareBones`）

- 隐藏骨骼（自己缩放为 0，或父骨骼不可见）和它的整个子树不再做任何矩阵运算和打包，直接复用父矩阵占位。理由：蒙皮发射、矩阵打包、GPU 骨骼纹理都先判断 `visible`，没人读隐藏骨骼的矩阵。Doro 993 根骨骼里运行时只有 184 根可见。CPU/GPU 两条路径都受益（`skin` 约 0.26–0.35 → 0.14–0.16 ms）。

### 2.6.6.14：Vulkan 下的 BlurGui

- `McClient.blurBackdrop(graphics)`（`mc263` / `mc261` 各一份）→ 原版 `GuiGraphicsExtractor.blurBeforeThisStratum()`：原版整屏背景模糊，尊重"菜单背景模糊"选项（<1 不模糊），原版一帧只允许调用一次（重复调用会抛 `IllegalStateException`，这里吞掉）。`BlurStack.flush` 在非 GL 后端走它；`OptionScreen.renderPanelBackdrop` 去掉了"Vulkan 下直接 return"。
- 与 OpenGL 下的区别：OpenGL 仍是逐面板区域的模糊（`BlurShader`，裸 GL），Vulkan 是整屏模糊。现代轮盘本来就被原版 `Screen.extractBackground` 模糊（新旧版画面一样）；设置界面在 Vulkan 下从清晰背景变成模糊背景。

### 测试脚手架新增与踩坑

- `gui-shot.ps1`（`-Extra` 额外模型、`-Backend vulkan|opengl`）；代理命令 `roulette`（直接打开现代轮盘）、`gpuskin on|off`（运行中切换 GPU 路径做 A/B）；分析工具 `JfrPhases.java`（按渲染阶段）、`JfrWall.java`（墙钟/阻塞/原生等待）、`JfrBlame.java`（按所属模组归因）、`JfrCallers.java`（热点方法的调用者）。
- **测试世界会持久化**：我的"受伤测试"让玩家死在存档里，之后每次载入都是死亡状态，GUI 预览会变成变形的红色残片（看起来像渲染回归，其实不是）。先 `guiclick 213 140` 点"重生"再做 GUI 测试。生存模式下 `/damage` 对死亡玩家无效（"Target is invulnerable"）。
- PowerShell 里 `diff` 是 `Compare-Object` 的别名，函数别叫 `diff`。`JDK_JAVA_OPTIONS` 环境变量可以一次传多个 JVM 参数（`YSM_EXTRA_JVM` 只能传一个）。
- 26.3 反编译源码在 `C:\gtmp\mcsrc`（Vineflower，工具在 `%TEMP%\opencode\decompiler`）；渲染相关的接入点读 `FeatureRenderDispatcher`、`RenderTypeFeatureRenderer`、`PreparedRenderType`、`FrontendRenderPass`、`PipelineBuilder`。

### 2.6.6.14 在用户实机的第一局（12:43 起，`26.3-瑶光天工`，Vulkan）

- 日志：出现 `GPU skinning is active` 和 `first draw submitted`，没有任何 GPU 路径的异常或 `disabled`；YSM 只有一条无害的 `Replacing cached player capability` WARN。
- 逐分钟统计：独自站着 fps 420–477（YSM 约 0.012 ms/帧）；走进有其它玩家的区域 fps 155–230，`verts` 1.6k–5.2k，YSM（skin+replay+player）0.045–0.18 ms/帧，约占 4.3 ms 帧时间的 4%；帧时间 p99 4–15 ms，偶发单帧 100–160 ms（新玩家/模型出现时，其中一次含我开始采样的那一下）；入服初期有一次 816 ms（加载 + GC）。
- 75 秒实机 JFR（走动，周围有人）：渲染线程 CPU 受限（Java 约占 69%，几乎不等 GPU）。归属（独占）：原版/JDK 45.7%、Sodium 18.7%、**ChatBubble（`com.niuqu.chatbubble`，聊天气泡）5.8%**（`ChatBubbleScreen.extractRenderState` → `GuiRenderState.hasIntersection`，随聊天活跃度增长；之前的会话里只有 0.9%）、Xaero 世界地图约 5.6%、YSM 4.0%（包含式 4.6%）。另有 GUI 物品图集每帧清理（`GuiItemAtlas.endFrame` → `removeIf`）7.5%。
- YSM 内部（包含式，占渲染线程）：GPU 路径本身几乎没有开销（`prepareGroup` 0.06%、`trySubmit` 0.04%、网格构建 0）；`fillFrame` 0.8%、`processAnimation` 0.5%；仍有 `NativeModelRenderer.replay`（CPU 顶点发射）1.5%——这是不满足 GPU 条件的模型（很可能是半透明贴图的模型，没开 `-Dysm.debug.gpu` 所以不知道具体是哪些）。
- 结论：波动来自移动时的地形剔除（Sodium）、聊天气泡和 GUI 开销，YSM 不是原因。可优化的方向：让半透明贴图的模型也走 GPU 路径（需要处理混合与排序，没做）。

### 产物

- `[O][YSM模型]OpenYSM-fabric-2.6.6.13-mc26.3.jar`，SHA256 `E5D9E98DFADA264ABC60D7BE8BFCCBF3DA4B3A4E6D040D2F8172E1BCDBD9136E`；`...-mc26.1.2.jar`，SHA256 `06A59E385470FA665DC4E5C2F4DD451BEEB8E556E4C934F61FFD556C0F456171`（只含贴图掩码修复）。
- `[O][YSM模型]OpenYSM-fabric-2.6.6.14-mc26.3.jar`，SHA256 `EE7688834ADD7D406A82B7056DD904101034A1E3029DD99A4C51245B21C01C9F`；`...-mc26.1.2.jar`，SHA256 `F557DEB9FE9F2C4C87585620FA852502B76EEE4E50760E7CF87B627639BC6247`（26.1.2 没有 GPU 蒙皮，其余都有）。
- `swap-ysm.ps1` 默认值改为 2.6.6.12 → 2.6.6.14。
- **部署状态：已完成**（2026-10-17 04:00，用户完全退出游戏后执行 `swap-ysm.ps1 -Wait`，SHA256 与发布件一致）。用户 `26.3-瑶光天工` 实例的 mods 里启用的是 2.6.6.14，2.6.6.12 / 2.6.6.11 / 2.6.6.10 各保留为 `.jar.off`。2.6.6.13 只发布没部署（它的修复已包含在 2.6.6.14 里）。**更正**：部署那一刻游戏其实还在运行（用户 01:40 启动的会话一直开到 12:37），`--gameDir` 进程检测这次漏掉了；Java 在 Windows 上打开 jar 时带"允许删除"共享标志，所以改名并没有失败。运行中的会话继续用旧 jar（日志里仍是 2.6.6.12，没有任何异常），下一次启动才会加载 2.6.6.14。现在 `swap-ysm.ps1` 多了一道与进程命令行无关的守卫：以独占方式打开当前启用的 jar，被任何进程打开着就拒绝（`-Wait` 会一直等到能独占打开为止），已在沙箱里用"允许删除共享"的持有者验证过拒绝、等待后切换、回退三种情况。回退：完全退出游戏后运行 `.\swap-ysm.ps1 -Rollback`（回到 2.6.6.12，上面的贴图掩码 bug 会回来）；只想关 GPU 蒙皮：在 YSM 设置界面里关掉"使用GPU渲染器（实验性测试）"，或在 `config/yes_steve_model-client.properties` 里写 `general.UseGpuRenderer=false`（用户的实例里目前没有这个文件，全部是默认值，新建即可）。`26.1.2` 的包只构建发布，没有部署，也没有进游戏验证。

## 更新 2（2026-10-16 23:50）：2.6.6.12 —— Doro 黑模根因已修复、Molang 放宽、帧数调查

版本号 `2.6.6.12`。26.3 与 26.1.2 都构建通过，`verifyReleaseJar` 通过，jar 内没有重复类。2.6.6.11 / 2.6.6.10 的包原样保留。

### 1. Doro 黑模：根因与修复（已在 Vulkan 隔离客户端验证）

- **根因不是模型数据。** Doro（`.ysm` v3、formatVersion 15、993 骨骼 / 5823 方块 / 34938 面）的解密、反序列化、贴图（原始 RGBA 1024×1024，服务端缓存时转 PNG）、Molang 解析全部正常，序列化→反序列化往返完全一致。
- **真正原因：** MC 26.x 里 `RenderTypes.entityCutout` / `entityTranslucent` 对应的管线（`entity_cutout` / `entity_translucent`）都是 `cull=false`。YSM 的顶点发射默认依赖背面剔除：封闭方块（`cullable`）只发正面，靠剔除藏住"反向外壳描边"（倒壳法描边，Doro 里的 `Stroke*` / `miaob*` / `miaobian*`，约 2172 个面）。没有剔除，这些黑色外壳把整个模型盖黑，世界里、GUI 预览、模型卡片都一样。早期 YSM 正常，是因为旧版 MC 的 `entityCutout` 默认带剔除，26.x 改了语义，YSM 没跟上。
- **修复：**
  - 新增 `rip.ysm.compat.mc.McRenderTypes`（`mc263`、`mc261` 叠加目录各一份）：`cutoutCull` → `RenderTypes.entityCutoutCull`；`translucentCull` → 26.3 用 `entityTranslucentCull`，26.1.2 没有只接 `Identifier` 的半透明剔除工厂，退回 `entityTranslucent`（行为和以前一样，没有退步）。
  - `GeoRenderTypes`（重写成 5 张 `ConcurrentHashMap`）和 `CustomEntityTranslucentRenderType` 改用剔除版本；用光影包（`OculusCompat.isShaderPackInUse()`）时仍用原来的 `entityCutout`。
  - `NativeModelRenderer.emitSlow` 与快路径一致：只有非封闭（`!cullable`）或镜像（`cubeReversed`）的方块才补发背面副本。
  - `YSMClientMapper.buildMesh` 新增 `cutoutOnly`：`all_cutout` 的模型（Doro 是）不再有半透明通道，也就没有半透明排序。
- **验证：** Vulkan 隔离客户端里 Doro 是粉发白衣的正常外观（世界、GUI 预览、模型卡片）。`default`、`misc/3_default_boy`、`wine_fox/01_taisho_maid`、`07_jk`、`05_magical`、`19_nine_tailed` 在新旧版本下前后视图一致，没有回退。
- **26.1.2 只做了编译和 `verifyReleaseJar`，没有进游戏验证**（测试代理模组只针对 26.3 编过）。
- Doro 的运行时数据（供以后判断"正常"长什么样）：默认配置下可见 184/993 骨骼、5316/34938 面，约 2.1 万顶点/帧，`skin+replay` 约 0.5 ms。
- 新增一个默认关闭的诊断开关 `-Dysm.debug.bones=1`：每个网格只打印一次"可见骨骼/面数"和各骨骼组统计（`[YSM-DEBUG]`）。

### 2. Molang 放宽（只把原来必然失败的路径变成成功，已成功的表达式不受影响）

- 背景：聊天栏里的红字"Molang 表达式解析失败"只在 YSM 调试覆盖层打开时才发（`AnimationDebugOverlay.isDebugActive()`，用户把调试键绑在 `B`）；没打开时只写 debug 日志。用户日志里 ERROR 级别的 `Failed to parse molang expression: Non closed expression`（20:02:01 ×4）和 `Expected an expression.`（21:14:13）就是这样来的。解析失败的表达式整体变成常量 0。
- 改动：
  - `Characters.isValidForWordStart` 接受非 ASCII 字母（中文变量名，如 `头发水平速度物理;`）。
  - `MolangParserImpl`：孤立的未知标识符（后面不是 `.`，如 `{data3}`、`y`、`NaN`、`null`）按 0 处理；带 `.` 的未知命名空间仍然报错。括号在 `;` 或结尾处没闭合时隐式闭合。字符串字面量后面紧跟标识符/数字/字符串/错误标记（注释字符串里又写了单引号）时，整句吃到语句结尾当注释。
- 对用户 `custom` 目录 276 个模型的扫描（`C:\gtmp\doro\ScanMolang`）：有被拒表达式的模型 81 → 49，被拒表达式总数 706 → 88。剩下的是作者笔误（多写一个 `)`、`-2ysm.head_pitch` 缺运算符、`eyelib.*` 是别的模组的 API 等），没有再放宽。

### 3. 帧数调查：结论和数据

- **用户实机日志**（`[YSM] perf`，204 行）：YSM 每帧开销很小，`skin+replay` 0.0–0.5 ms，Doro 在屏幕上（约 2.1 万顶点）时约 0.5 ms。FPS 在 60–300 之间大幅摆动，和 YSM 负载无关：20:50–21:10 只渲染默认模型（`verts`≈700），FPS 仍只有 84–110；22:37 之后我的隔离测试客户端同时占用 GPU，FPS 掉到 60–97。`spikes` 的定义是"帧间隔 > 2× 平均"，是相对值，不是绝对卡顿。22:11 的 `SurfaceException: swapchain out of date` 是一次可恢复的 WARN（窗口尺寸变化），不是崩溃。
- **JFR 对比**（隔离客户端、同一场景：单个 Doro 近景，渲染线程 Java CPU 采样，10 ms 一次，约 40 s/轮，每个版本 3 轮；以"每千帧采样数"归一化，排除帧率差异）：

| 指标（每千帧采样数） | 旧 2.6.6.11（3 轮） | 新 2.6.6.12（3 轮） |
| --- | --- | --- |
| 含 `sort` 方法帧（半透明排序） | 35 / 39 / 35 | 3 / 1 / 2 |
| 含 YSM 帧 | 83 / 60 / 56 | 60 / 51 / 57 |
| 渲染线程 Java CPU 总量 | 345 / 298 / 201 | 263 / 122 / 153 |

  结论：旧版里 Doro 的半透明排序约占 0.35 ms/帧，新版几乎消失；YSM 自身的顶点发射开销两版相同（约 0.55 ms/帧，与 YSM 自带的 `skin+replay`=0.53 ms 互相印证）。渲染线程 55–95% 的时间在原生调用里（Panama 调 Vulkan，等 GPU/驱动），所以在 GPU 受限时这点 CPU 节省不会直接变成 FPS。**没有测到可归因于 YSM 的"移动时掉帧"。** 受外部 GPU 争用影响（用户的游戏和我的测试客户端同时跑），各轮 FPS 无法直接比较（旧 68/38/138，新 38/298/163）。
- 要查"移动掉帧"的真正瓶颈，需要在用户实机上做一次 JFR（`jcmd <pid> JFR.configure repositorypath=C:\gtmp\jfrrepo`，再 `JFR.start settings=profile`，边走动边录 60 s），需要用户同意。
- 仍然没做：GPU 蒙皮（26.3 的 `GpuRenderPath` 仍是 `return false` 桩，要在 renderpearl API 上重写，是另一项大工作）；`BlurGui` 在 Vulkan 下仍是空操作。

### 4. 测试脚手架（`C:\gtmp\ysmtest`，不碰用户的游戏）

- 文件：`ctl.ps1`（建隔离实例/启动/停止）、`run.ps1`（按命令跑场景）、`jfr-ab.ps1`（场景 + JFR）、`gui-shot.ps1`（跑场景、等 `shot` 完成、把截图拷到 `C:\gtmp\doro\<tag>_*.png` 并关掉客户端；`cmds-gui.txt` 是"设置 Doro → `openmodel` → 截图"的场景）、`JfrAnalyze.java` / `JfrWall.java` / `JfrBlame.java` / `JfrCallers.java`（JFR 分析，`java <文件>.java x.jfr "Render thread"`）、`live-jfr.ps1`（只读地录用户实机）、`ysmtest.jar`（进程内代理模组，源码在 `mod\src\ysmtest\YsmTestClient.java`，靠命令文件驱动，不注入键鼠）。
- 模型选择界面的前后对比图（与用户最初截图同一界面，旧版黑色剪影 → 新版正常）：`C:\gtmp\doro\gui-compare.png`。
- 需要的环境变量：`YSM_MC`、`YSM_VER`、`YSM_VERJSON`（指向 PCL 的 26.3 实例）、`DORO_YSM`（Doro.ysm 路径）、可选 `YSM_EXTRA_JVM`。
- 代理命令：`waitworld N`、`nopause`、`servercmd <命令>`、`sleep ms`、`camera front|back`、`shot 名字`、`closescreen`、`statflush`（强制输出一行 `[YSM] perf`）。
- 踩过的坑：
  - `run.ps1 -Cmds` 用 `|` 分隔，`-CmdFile` 是一行一条命令；把 `|` 分隔的文件当 `-CmdFile` 会被当成一条命令（`NumberFormatException`）。
  - 游戏 JVM 会继承调用方的输出管道句柄：包装脚本会一直等到游戏退出。要么把输出重定向到文件，要么在脚本末尾自己 `ctl.ps1 stop`。
  - JFR：Shell 的 TEMP 在含中文的路径下，JFR 写出 0 字节。要加 `-XX:FlightRecorderOptions:repository=C:\gtmp\jfrrepo`（ASCII 路径）；`JFR.stop` 要带 `filename=`。
  - 用上一轮遗留的 `out.txt` 判断进度会误判，启动前先删。
  - `ysm model set` 的模型 id 带 `/` 时要加引号；隔离实例的 `options.txt` 必须以 `version:5023` 开头。

### 5. 产物与部署

- `E:\开发项目\瑶光\CSGO专属\构建`：
  - `[O][YSM模型]OpenYSM-fabric-2.6.6.12-mc26.3.jar`，SHA256 `654DE118CB643A13295FDCFFB3E1ACB33BDFCF9E6A7DC3E545788E8B267B2F62`
  - `[O][YSM模型]OpenYSM-fabric-2.6.6.12-mc26.1.2.jar`，SHA256 `57DB1C3917D5806532D2C406B7BE71D4084CDB5501780360E64E8C5B9C488417`
- `swap-ysm.ps1` 已泛化：`.\swap-ysm.ps1`（2.6.6.11 → 2.6.6.12）、`-Rollback`（回到 2.6.6.11）、`-From/-To`（任意相邻版本）、`-Wait`（游戏还在运行时等它退出再切）。只改名和复制，不删用户文件；只认 `--gameDir` 指向该实例的 java 进程。
- **部署状态：已完成**（2026-10-17 00:33，用户完全退出游戏后执行 `swap-ysm.ps1 -Wait`）。用户 `26.3-瑶光天工` 实例的 mods 里启用的是 2.6.6.12（SHA256 与发布件一致），2.6.6.11 和 2.6.6.10 分别保留为 `.jar.off`。回退：完全退出游戏后运行 `.\swap-ysm.ps1 -Rollback`。`26.1.2` 的包只构建、发布了，没有部署到任何实例，也没有进游戏验证。
- 脚本修过一个坑：函数只返回一个进程时 PowerShell 会把单元素数组展开成标量，CimInstance 上的 `.Count` 是 `$null`，"游戏仍在运行"的守卫就失效了（当时只因为 Windows 对运行中的 jar 有文件锁，`Rename-Item` 报错而没出事）。现在每次调用都套 `@(...)`，并在临时沙箱里用假 jar 模拟验证过正向、重复执行（拒绝）、回退。

### 6. 用户实机的 90 秒 JFR（00:27:40–00:29:11，用户边走动边录；只读，没有改任何游戏文件）

- 做法：`jcmd <pid> JFR.configure repositorypath=C:\gtmp\jfrrepo-live`，再 `JFR.start settings=profile`，90 秒后 `JFR.stop filename=C:\gtmp\live-jfr.jfr`。脚本 `C:\gtmp\ysmtest\live-jfr.ps1` 按 `--gameDir` 现找进程（不要复用旧 PID：用户会重启游戏，附加到不存在的 PID 会报"拒绝访问"）。游戏 JVM 的 `java.io.tmpdir` 在含中文的路径下，必须指定 ASCII 仓库路径。分析用 `JfrWall.java`（墙钟/阻塞/原生等待）、`JfrBlame.java`（按所属模组归因）、`JfrCallers.java`（热点方法的调用者）。
- 结论：渲染线程是 **CPU 受限**（Java 代码占约 62% 墙钟，原生等待只有约 1 秒），录制期间 FPS 171–298。渲染线程 Java 采样的归属（独占，最近的非原版帧）：原版/JDK 48.6%、Sodium 16.2%、EMF（实体模型）4.1%、TACZ 约 5%、Masa 3.4%、Xaero 世界地图 2.9%、ETF 2.1%、LambDynamicLights 2.0%、**YSM 1.7%**、ImmediatelyFast 1.0%。
- 原版里最大的单项：`Collection.removeIf`（4.6%），其中 213 个采样来自 `GuiItemAtlas.endFrame → DynamicAtlasAllocator.freeSlotIf`（GUI 物品图集每帧清理）；`PalettedContainer.get`（3.2%）主要来自 `BiomeManager.getBiome`；`FontSet$Source.getGlyph`（1.8%）来自聊天文字宽度/排版（服务器聊天刷屏）。
- 同一时段 YSM 自带的 `[YSM] perf`：`skin≈0.02 ms`、`replay≈0`、`player≈0–0.016 ms`（只渲染默认模型，`verts`≈1000）。
- 同一会话的日志里没有任何 YSM 异常；只有一条一次性的 `[YSM] Replacing cached player capability` WARN（2.6.6.7 起的无害诊断），其余 ERROR 是 TACZ 枪包/图集的（`Multiple atlases used in model`、`Invalid path in pack`），与 YSM 无关。

## 更新：接手会话的进展（2026-10-16 19:20）

**工程现在能编译了，26.3 与 26.1.2 都构建通过，`verifyReleaseJar` 通过。** 版本号递增到 `2.6.6.11`。原因：`构建` 目录里的 2.6.6.10 是最后一个实测过的版本，不覆盖它，方便回退。

已做的事：

1. 按 A 表处理：删除 5 个重复文件；`mc263/GpuRenderPath.java` 和 `mc263/GpuMesh.java` 从备份原样还原（`xformVao` 已无调用方）；`YSMClientMapper` 补了 `YesSteveModel` 的 import。`:common:compileJava` 两个版本零错误。动手前整份源码备份在 `C:\gtmp\ysm-backup-20261016-pre-fix`。
2. `Pie.drawFallback` 不再是空实现。新增 `RadialRingRenderState`（`mc263`、`mc261` 叠加目录各一份，只差 `RenderPipeline` 的包名）：每个扇片提交一个 GUI 元素，内部按弦高误差 ≤ 0.1px 分段拟合圆弧，不碰任何 GL。非 OpenGL 后端或 `PieShader` 编译失败时走它。OpenGL 下的 shader 路径没动。
3. `NativeModelRenderer`：非 OpenGL 后端上的 "Disabled GPU renderer" 不再刷到聊天栏，只写日志（`[YSM] GPU skinning is not used: ...`）。OpenGL 下仍发聊天，格式串改成 `%s` 传参，避免原因文本带 `%` 时 `String.format` 抛异常。
4. 复核了本文 B 表里标"需要复核"的两项，结论都成立：
   - `renderModel` 方法体不使用 `projectionModelViewMatrix`，只有死分支里的 `nativeRenderModel` 用它。
   - `YsmBufferSource.EMPTY_POSE` 安全：26.3 的 `SubmitNodeCollection.submitCustomGeometry` 内部会 `poseStack.last().copy()`，共享一个从不被改动的静态 PoseStack 没有问题（javap 核实）。

新发现（会改变上面的判断）：

- 默认 `RouletteMode=CLASSIC`。现代轮盘（`Pie` / `BlurStack`）是可选项，用户当前的配置没有 `yes_steve_model-client.properties`，走的是默认的经典轮盘。经典轮盘用 `RadialSliceRenderState`，本来就与后端无关。所以"Vulkan 下轮盘崩溃"只可能出在现代轮盘或设置界面。
- 今天 14:39 的 `hs_err_pid202876.log` 与 YSM、Vulkan 无关：崩在 `NekoVideo-MusicAudio` 线程，`DirectShortBufferU.get()` 读已释放的直接缓冲区。
- 26.3 用 SDL3 而不是 GLFW（classpath 里只有 `lwjgl-sdl`，没有 `lwjgl-glfw`）。
- 用户当前 26.3 实例是 Vulkan（`preferredGraphicsBackend:"vulkan"`），2.6.6.10 在上面已能进 `mcnb.cn` 并完成 YSM 握手；聊天栏里那条 "Disabled GPU renderer for: No GLCapabilities..." 就是上面第 3 条处理的。

隔离测试（`C:\gtmp\ysmtest`，独立目录、假离线账号、只带 fabric-api + architectury + 2.6.6.11，完全不碰用户的在线会话）：Vulkan 1.4 后端启动成功，进入单人世界，YSM 默认模型加载和渲染正常，没有 ERROR；`ysm-ui-trace` 显示 `backend=Vulkan openGl=false`，日志出现 `GPU skinning is not used: Non-OpenGL backend`。

现代轮盘（`general.RouletteMode=MODERN`）也在隔离的 Vulkan 客户端里验证通过：按 `Z` 画出 8 个扇片和齿轮、圆弧平滑、悬停会变金色；点齿轮打开 `ModelSettingsScreen`（带 3D 预览）不崩，`ysm-ui-trace` 里 `preview begin/end settings` 成对出现，日志没有 ERROR，没有 hs_err。这条路径正是 2.6.6.9/2.6.6.10 会让 Vulkan 客户端进程直接消失的那条。

**真机验证（19:50~19:53）**：用户退出后，我执行了 `swap-ysm.ps1`，他用 PCL 启动 `26.3-瑶光天工` 并进了 `mcnb.cn`。日志依次是 `Using graphics backend Vulkan` → `Connecting to mcnb.cn, 25565` → `[YSM] Exchanged Key1` → `Handshake complete`，进服后游戏稳定运行（fps 约 50），没有新的 hs_err 和崩溃报告，聊天栏不再出现 "Disabled GPU renderer"。日志里还有一条一次性的 `[YSM] Replacing cached player capability` WARN，是 2.6.6.7 起就有的诊断，服务器切换玩家实体时触发，不是本次引入的问题；还有一批 `Couldn't load tag ... sulfur_cube_hot` 的 ERROR，是服务器下发的数据包标签引用了新版本条目，与 YSM 无关。

仍然没做、也没验证的：经典轮盘的画面没有重新看过（代码没动，用户默认就是它）；`BlurGui` 在 Vulkan 下仍然是空操作（要做原生模糊得写一个渲染 pass）；26.3 的 GPU 蒙皮依然是 `return false` 桩；Doro 黑模根因还没查（诊断日志已在 2.6.6.11 里，要用户复现后给日志）。

产物（已复制到 `E:\开发项目\瑶光\CSGO专属\构建`，2.6.6.10 的两个包原样保留）：

- `[O][YSM模型]OpenYSM-fabric-2.6.6.11-mc26.3.jar`，SHA256 前 16 位 `52E59FEAE6C0E81F`
- `[O][YSM模型]OpenYSM-fabric-2.6.6.11-mc26.1.2.jar`，SHA256 前 16 位 `1A01761852AFF555`

部署到用户的 `26.3-瑶光天工` 实例：**已完成**（19:47 用户退出游戏后执行了 `swap-ysm.ps1`）。现在 mods 里启用的是 2.6.6.11，旧包保留为 `[O][YSM模型]OpenYSM-fabric-2.6.6.10-mc26.3.jar.off`。回退：完全退出游戏后运行 `.\swap-ysm.ps1 -Rollback`。脚本在游戏还在运行时会拒绝执行，只认 `--gameDir` 指向该实例的 java 进程。`26.1.2` 的包只构建、发布了，没有部署到任何实例。

给后续会话的提醒：

- 往游戏窗口注入键鼠前，先用 `GetLastInputInfo` 确认用户不在操作电脑；用户在时不要注入。这次测试中途用户回来在隔离窗口里玩了，我已停止注入。
- 隔离实例的 `options.txt` 必须带 `version:5023`，否则会走旧版 DataFixer，整份选项解析失败，后端会回退成 OpenGL。

## 现状一句话（交接时的状态，已被上面的更新取代）

`OpenYSM-Updated-main` 当前编译不过（`:common:compileJava` 有 28 处错误）。今天的两个会话（"YSM掉帧与Vulkan适配及Doro黑模"、"Minecraft MOD 开发继续"）把 1.20.1 的 GPU 蒙皮代码直接复制进了 26.3，导致同名类重复，还调用了 26.3 已经不存在的 API。最后一个能编译的版本是 10-13 21:59 构建的 2.6.6.10。

## 工程与构建要点

- 工程路径：`E:\开发项目\瑶光\1\OpenYSM-Updated-main`，`mod_version = 2.6.6.10`，默认 `mc_target=26.3`，用 `-Pmc_target=26.1.2` 切到 26.1.2。
- 源码集：`common/src/main/java` 加上叠加目录 `src/mc263/java`（26.3）或 `src/mc261/java`（26.1.2）。叠加目录是追加的 srcDir，不会覆盖 main（根 `build.gradle` 第 54-57 行）。同一个全限定类名如果同时出现在 main 和叠加目录，javac 会报「类重复」。
  - 上一份交接里"mc263 覆盖 main"的说法是错的。
  - 仓库原有约定：按版本区分的类只放在叠加目录，main 里不放。例如 `mc261` 和 `mc263` 各自有 `GpuMesh`、`GpuMeshBuilder`、`GpuRenderPath`、`BlurShader`，main 里没有。
- 构建目录：`C:/gbuild/openysm/<子项目>`（26.1.2 用 `C:/gbuild/openysm-mc261`）。
- 没有 git：该目录在 `E:\开发项目\瑶光` 仓库里是未跟踪状态（`?? ./`），不能用 git 回滚。今天改动前的原文件备份在 Claude file-history 里（见下表）。
- `--offline` 不可用（`architectury-plugin 3.5-SNAPSHOT` 需要在线解析），必须走代理：

```bash
cd "E:/开发项目/瑶光/1/OpenYSM-Updated-main"
export JAVA_TOOL_OPTIONS="-Djdk.net.unixdomain.tmpdir=C:\\gtmp -Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=7890 -Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=7890"
./gradlew :common:compileJava -q
./gradlew :fabric:build
./gradlew -Pmc_target=26.1.2 :fabric:build
```

  `GRADLE_USER_HOME=E:\开发项目\环境\gradle-home`，PATH 上是 Zulu JDK 25。最近一次失败的编译日志：`C:/gtmp/ysm-compile.log`。
- 26.3 原版 jar（查 API 用）：`E:/开发项目/环境/gradle-home/caches/fabric-loom/minecraftMaven/net/minecraft/minecraft-merged/26.3-null.unspecified.26_3.1.0-v2/minecraft-merged-26.3-null.unspecified.26_3.1.0-v2.jar`

## 关键判断：Vulkan 崩溃的真正来源

用 javap 核实过：2.6.6.10 jar 里 `GpuRenderPath.tryRender` 和 `IrisRenderPath.tryRender` 都是 `return false` 桩。也就是说 26.3 上 GPU 蒙皮从来没有执行过，交接里"给 `GpuMeshBuilder`/`GpuMesh` 加闸门"针对的是不会运行的代码。

轮盘在 Vulkan 下崩溃，更可能来自 GUI 路径：`ModernAnimationRouletteScreen` 里的 `GlStateManager` 混合调用，以及 `Pie.draw`（`PieShader`）。这两处今天已经加了闸门。`BlurStack.flush` 和 `ClientSetupEvent` 的闸门在 2.6.6.10 里就已存在。

以上是推断，没有崩溃日志佐证。下一个会话最好先向用户要一份 Vulkan 下的崩溃日志来确认。

## 今天改过的文件

路径相对 `common/src/`。备份目录：`H1 = C:/Users/Administrator/.claude/file-history/23928c2b-e10a-46b1-8b88-2ca138b33743`，`H2 = C:/Users/Administrator/.claude/file-history/c0dd4013-63d3-4eb6-b556-a567126afb4a`。

### A. 导致编译失败，建议删除或回滚

| 文件 | 问题 | 建议处置 |
|---|---|---|
| `main/java/rip/ysm/gpu/GpuMesh.java` | 今天新建（1.20.1 裸 GL 版），与 mc263/mc261 重复 | 删除 |
| `main/java/rip/ysm/gpu/GpuMeshBuilder.java` | 同上 | 删除 |
| `mc263/java/rip/ysm/gpu/BoneSkinShader.java` | 今天新建，和 main 版逐字相同 | 删除 |
| `mc263/java/rip/ysm/gpu/BoneXformCompute.java` | 今天新建，和 main 版只差格式 | 删除 |
| `mc263/java/rip/ysm/gpu/IrisRenderPath.java` | 今天新建，与 main 桩重复；引用了 26.3 不存在的 `RenderType`、`ShaderInstance` | 删除（继续用 main 里的 `return false` 桩） |
| `mc263/java/rip/ysm/gpu/GpuRenderPath.java` | `tryRender` 第 50-148 行被换成 1.20.1 代码，18 处 API 不存在（`RenderSystem.getModelViewMatrix/disableCull/enableBlend/getShaderFog*/getShaderTexture`、`AbstractTexture.getGpuTexture`、`GlTexture.getHandle`、`lightTexture()`、`setupOverlayColor`、`BufferUploader`） | 用 `H1/0811d196526b0490@v1` 覆盖回去（与原文件只差这段方法体） |
| `main/java/com/elfmcys/yesstevemodel/resource/YSMClientMapper.java` | 第 191、221 行新加的日志用了 `YesSteveModel` 但没 import | 补 `import com.elfmcys.yesstevemodel.YesSteveModel;` |

### B. 能编译，改动合理，建议保留

| 文件 | 改动 | 原文件备份 |
|---|---|---|
| `main/java/rip/ysm/gui/ModernAnimationRouletteScreen.java` | 第 209、214、272、277 行把 `GlStateManager` 混合调用包进 `if (McClient.isOpenGlBackend())` | `H1/b46097d30e780022@v1` |
| `main/java/rip/ysm/gpu/Pie.java` | 非 OpenGL 后端走 `drawFallback()`；目前是空实现，Vulkan 下扇片不画 | `H1/f56934101cb03bfa@v1` |
| `main/java/rip/ysm/gpu/GpuCapability.java` | 非 OpenGL 时设置 reason 后返回，不再调用 `GL.getCapabilities()` | `H1/44d7d218aa229f3f@v1` |
| `mc263/java/rip/ysm/gpu/GpuMeshBuilder.java` | `build()` 开头加 `isOpenGlBackend()` 闸门 | `H2/41220b48dc36adfd@v1` |
| `mc263/java/rip/ysm/gpu/GpuMesh.java` | 新增 `xformVao` 字段、`xformVao()` 和 VAO 创建/销毁。现在只有 `IrisRenderPath` 会用到，桩状态下用不到；可保留，也可回滚 | `H1/c947713043d0b38f@v1` |
| `mc263/java/rip/ysm/render/YsmBufferSource.java` | 两处 `new PoseStack()` 改为 `static final EMPTY_POSE`（减少分配） | `H1/03f2e001327dd038@v1` |
| `mc263/java/com/elfmcys/yesstevemodel/client/texture/OuterFileTexture.java` | 上传失败时打印前 16 字节十六进制（用于 Doro 黑模诊断） | `H1/d7304268f9f326dc@v1` |
| `main/java/com/elfmcys/yesstevemodel/geckolib3/geo/NativeModelRenderer.java` | 删掉无用的 `isCompatMode` 局部变量；`projectionModelViewMatrix` 的计算挪进第 63 行 `if (false && ...)` 的 SIMD 分支 | `H1/d6391170e50a5f54@v1` |
| `fabric/build.gradle` | 第 178-202 行：26.3 发布 jar 校验内嵌 ImageStream（AVIF/WebP 解码器） | `H1/5bca3d714718ce61@v1` |

NativeModelRenderer 需要复核：原先每帧都会算 `projectionModelViewMatrix`，现在只在死分支里算。CPU 路径 `renderModel(...)` 仍然把它当参数传进去，但在 `renderModel` 方法体（第 99-735 行）里没找到使用点，所以大概率无影响。改动前最好再确认一次。

## 下一个会话的执行顺序

1. 处理 A 表：删除 5 个重复/不可用文件，回滚 `mc263/GpuRenderPath.java`，给 `YSMClientMapper` 补 import。
2. 跑 `:common:compileJava`，确认零错误。然后 `:fabric:build`，26.1.2 也要构建一次，因为 main 下的改动对两个版本都生效。
3. 搜一遍漏网的 GL 调用：除 `rip/ysm/gpu/` 之外，裸 GL 调用只出现在 `ClientSetupEvent`（已有闸门）和 `ModernAnimationRouletteScreen`（已有闸门）。`BlurStack.flush` 第 78 行已有闸门。`PieShader`/`BlurShader` 只从已加闸门的入口调用。
4. 如果用户要 Vulkan 下也能看到轮盘扇片：在 `Pie.drawFallback()` 里用 GUI 原生的几何提交实现（三角扇拟合，不需要 shader）。
5. 产物：把 `fabric` jar 复制到 `E:\开发项目\瑶光\CSGO专属\构建`，沿用命名 `[O][YSM模型]OpenYSM-fabric-<版本>-mc26.3.jar` / `-mc26.1.2.jar`。版本号是否递增到 2.6.6.11 由用户决定。
6. 实测：用 Vulkan 后端进游戏，打开动画轮盘，确认不崩溃；再切回 OpenGL 确认轮盘和模糊效果正常。

## 不要做的事

- 不要再把 1.20.1（`E:\开发项目\瑶光\1\OpenYSM-main`）的 GPU 代码直接复制到 26.3。26.3 的 RenderSystem 和纹理 API 已经被 renderpearl 重构。要恢复 GPU 蒙皮（方案 3），得在 26.3 API 上重写 `tryRender`，这是另一项大工作。
- 不要往 `main` 里放与叠加目录同名的类。

## 未决事项

- ~~Doro 黑模根因~~：**已解决**（2.6.6.12，见"更新 2"）。根因是 26.x 的 `entityCutout` 不再剔除背面，YSM 的倒壳描边没被藏住。
- 版本号是否递增。
- 需要一份 Vulkan 崩溃日志来确认崩溃点。
