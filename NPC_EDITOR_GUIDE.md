# FancyNpcs / YSM NPC 编辑器

适用于 Minecraft 26.3 Fabric、Velocity 与 Paper/Folia。NPC 集成在现有 `OpenYSMCompanion` 中，通过 FancyNpcs API 修改原生数据，不需要额外的 NPC 桥插件，不修改模型自带 BGM 链路。

## 指令一览

| 在哪里输入 | 指令 | 作用 | 需要的权限 |
| --- | --- | --- | --- |
| 游戏聊天栏 | `/ysmclient npc` | 打开 NPC 编辑器 | `openysm.npc.admin` |
| 游戏聊天栏 | `/openysm npc` | 同上，另一种写法 | `openysm.npc.admin` |
| 代理控制台或聊天栏 | `/ysmbridge status` | 查看谁装了 MOD、模型数量、哪些子服已接管 | `openysm.admin` |
| 代理控制台或聊天栏 | `/ysmbridge reload [force]` | 重载设置和模型；`force` 表示没有变化也同步给所有人 | `openysm.admin` |
| 代理控制台或聊天栏 | `/ysmbridge cleancache` | 清理没有模型在用的服务端缓存 | `openysm.admin` |
| 代理控制台或聊天栏 | `/ysmbridge force <玩家> <模型> [贴图]` | 强制玩家使用某个模型 | `openysm.admin` |
| 代理控制台或聊天栏 | `/ysmbridge clear <玩家>` | 取消强制模型 | `openysm.admin` |

NPC 的新建、改模型、改动作、删除都在编辑器界面里点，没有单独的 YSM 指令。在控制台输入时不带 `/`。

## 第一次使用

1. 客户端装 OpenYSM MOD；代理装 `openysm-velocity-bridge`；放 NPC 的子服装 FancyNpcs 和 `openysm-paper-companion`。
2. **代理和子服两边都要**给管理员 `openysm.npc.admin`。在子服有 OP 不等于在代理有权限。用 LuckPerms 时：
   - 代理控制台：`lpv user <玩家> permission set openysm.npc.admin true`
   - 子服控制台：`lp user <玩家> permission set openysm.npc.admin true`
3. 子服上还要有 FancyNpcs 自己的权限，改哪一项就查哪一项，格式是 `fancynpcs.command.npc.<项目>`，例如 `create`、`remove`、`skin`。给 `fancynpcs.command.npc.*` 就是全部。
4. 给完权限后重新进服，再输入 `/ysmclient npc`。

## 编辑器怎么用

**新建一个带模型的 NPC：**

1. 站到要放 NPC 的位置，输入 `/ysmclient npc`。
2. 点底部“新建 NPC”，输入内部名（只能用字母、数字、`_`、`-`，最长 64 个字符），按回车。编辑器会自动选中它。
3. 在“模型与材质”页的右栏点一个模型，或点“打开模型库”（默认 Alt+Y）从卡片里选。`◀` `▶` 切换材质。
4. 点“保存”。

**四个页签：**

| 页签 | 用途 |
| --- | --- |
| 模型与材质 | 选模型、切换材质；选“未设置 YSM 模型”即移除模型 |
| 待机动作 | NPC 平时一直播放的动作；可点“动作轮盘”（默认 Z）选 |
| 点击动作 | 玩家点 NPC 时播放一次；“触发方式”在右键、左键、任意点击之间切换 |
| 批量编辑 | 左栏点选多个 NPC，统一设置待机动作或应用当前模型 |

- 这四页的修改是草稿，**点“保存”才生效**。“撤销此 NPC”“全部撤销”可退回；有未保存的修改时，“关闭”要再点一次“放弃并关闭”。
- 选择模型只影响 NPC，不会换掉管理员自己的模型。

## 原生设置（FancyNpcs 的功能）

先在左栏选中 NPC，再点底部“原生设置”。这里的开关和选项**立即生效**；文本项输入后按回车或点“应用”。

| 分类 | 可以改什么 |
| --- | --- |
| 基本 | 显示名称、实体类型、缩放、交互冷却、Tab 显示、碰撞 |
| 外观与皮肤 | 原生皮肤、纤细手臂、镜像观看者皮肤、发光和颜色 |
| 行为与可见 | 看向玩家及距离、可见规则、可视距离 |
| 装备 | 主副手和四件盔甲；“手持”复制你主手的物品，也可输入物品 ID |
| 实体属性 | 当前实体类型支持的属性 |
| 交互动作 | 点击后发消息、执行指令、播放声音、跨服、等待、检查权限或物品、播放一次 YSM 动作；可修改、删除和调整顺序 |
| 位置与管理 | 移到我的位置、传送到 NPC、精确坐标、只改朝向、对齐方块、修复、新建、复制、删除 |

- 删除、清空等操作要**点两次**：第一次按钮变成“确认…”，4 秒内再点一次才执行。
- 内部名不能用中文；中文名写在“显示名称”里，支持颜色。
- 把实体类型改成 PLAYER 以外的类型，会清除 YSM 模型和装备，只有 PLAYER 能显示 YSM 模型。
- 没装 MOD 的玩家看到的是“原生皮肤”。
- 指令类动作不带 `/`，`{player}` 代表点击的玩家；受 FancyNpcs 的禁用指令设置限制。“OP 指令”不能从界面添加。

## 打不开时

| 现象 | 原因和处理 |
| --- | --- |
| 指令不存在、显示红字，或提示“需要 openysm.npc.admin 权限” | 代理没有给权限，或给完没有重新进服 |
| 编辑器没打开，且提示需要权限 | 子服那边没有给 `openysm.npc.admin` |
| “该后端未启用 NPC 支持（companion 版本过旧）” | 这个子服没装 FancyNpcs 或 `openysm-paper-companion`，或版本太旧 |
| “需要 fancynpcs.command.npc.… 权限” | 子服缺少提示里写的那一项权限 |

权限在每次操作时都会由代理和子服重新检查，改客户端绕不过去。

## 升级与构建

本轮伴生协议为 **3**，编辑列表新增原生设置表。需配套更新客户端、Velocity bridge 和 Paper companion；代理拒绝将旧协议列表交给新编辑器。

- Companion / Velocity：Java 25，执行 `compileJava jar`。
- Fabric MOD：执行 `:fabric:build verifyReleaseJar`。
- Companion 的 FancyNpcs API 为 `compileOnly`，仓库附编译期 API 与上游 MIT 许可，不把 API 类打进 companion。

## 2026-11-03 实际验收记录

在独立的 26.3 客户端、Velocity 与 Paper/Folia 实例中验证：

- 三端构建通过，Fabric `verifyReleaseJar` 通过。
- `/ysmclient npc` 实际打开编辑页。
- 854×480 游戏窗口中三栏、文字、按钮保持在边界内，模型完整显示；1280×800 窗口检查了响应布局。
- Y 打开原生模型卡片目录，选中模型后返回 NPC 草稿页。
- Z 打开该模型自带中文动作轮盘，选择“打招呼”后返回编辑页；右侧显示“打招呼 / extra1”。
- GUI 修改原生显示名后 `npcs.yml` 持久化新名称。
- GUI 保存后 `npcs.yml` 持久化 `ysm_action: extra1`、`ysm_click_action: RIGHT|extra1` 及原生 `ysm_action_once` 动作。
- 选中已有 NPC 时通过原生页新建 NPC 成功，列表与磁盘出现新 NPC。
- 在独立验收代理撤销权限后，打开请求被拒绝；客户端更新状态后命令不可用；测试结束恢复权限。

尚未逐项实测所有装备、所有实体属性、不同模型的群舞兼容性、纯原版客户端的皮肤回退及模型自带声音。以上项目不能仅由编译和配置落盘推断为全部通过。

原先用户要求保留的服务和客户端未因本轮验收而关闭；独立实例与原测试服端口分开。
