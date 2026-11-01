# multibody · 多身 mod 设计文档

> 状态：**设计定版，未实施**（v1.3，2026-10-24：饥饿改「比例门槛 + 绝对池子」语义；
> 此前同日：cap 统一继承模型 + 可分属性池 +「受伤救场」「死亡复活 / 阵亡继承」两玩法）。
> 目标：MC Java **26.3** / Fabric。启用后把一个玩家拆成 x 具"分身"，
> 原版属性均分给各分身，并按固定/随机周期在各分身之间轮转操控。
> 实施时在本目录建工程 `AGENTS.md`（进展 / 决策 / 踩坑都记那儿），本文件只管设计。

---

## 0. 版本与工具链（直接继承 flashback-ext 现役链）

| 项 | 值 | 依据 |
|---|---|---|
| 目标 MC | **26.3**（"Wilderness Bound"，2026-09-15 发布，data pack format 121.0） | minecraft.net 官方公告 |
| 测试实例 | `D:\.minecraft\versions\26.3-Fabric 0.19.5` | `docs\mod-dev-env.md` |
| Java | **25**（`java-runtime-epsilon`） | 同上 |
| Gradle | **9.7.0**（解压版 `scratch\gradle-9.7.0`，无 wrapper） | flashback-ext 现役 |
| Loom | **1.18.2**（26.3 官方公告推荐 1.17+；1.18.2 已被 flashback-ext 的 mc26.3 分支实测可用） | 同上 |
| Mappings | **无混淆**：`noIntermediateMappings()` + stub tiny mappings | 26.1+ 原版未混淆 |
| Loader / Fabric API | 0.19.5 / **0.165.0+26.3**（与实例一致） | mod-dev-env.md |
| 依赖策略 | **仅 Fabric API**，运行时零前置（不依赖 Carpet / Flashback） | — |

- 版本命名沿用 flashback-ext 定下的惯例：`<mod 版本>+26.3`（首版即 `0.1.0+26.3`）。
- 构建命令照抄 flashback-ext 模式（JAVA_HOME=epsilon、`GRADLE_USER_HOME=scratch\gradle-home`、
  jar 产物不进工作区）。
- 工作区归属：`projects\minecraft\mods\multibody\`（父 git 仓库跟踪手写文件）。

## 1. 玩法模型（一句话）

一个玩家 = x 具身体；总资产（生命 / 饥饿 / 物品栏 / 移速 / 交互距离等 cap 配额）在启用瞬间均分成 x 份、
每份进一具身体；同一时刻**只能操控其中一具**，每隔 T 秒（固定或随机）强制轮转到
下一具；**闲置分身受伤的瞬间，控制权被拽到它身上救场**；分身死亡走两条路线
（复活 / 阵亡继承，见 §7）。这是一套"分身走钢丝"玩法：身体越多越耐打，
但每具越脆、切错时机越致命。

- `x` 范围：**1–8**（下限 1 = 关闭；上限防血量/饥饿碎片化与性能浪费）。
- 纯服务端实现，**原版客户端即可游玩**（切换表现为传送 + 屏幕提示）。

## 2. 核心技术选型：三方案对比

### 方案 A：真身换魂（✅ 推荐，MVP 采用）

世界里的"身体"槽位共 x 个：**任意时刻恰好 1 个槽位由真 `ServerPlayer`（网络玩家）
占据，其余槽位各由一个假人实体占据**。"切换操控" = 真身与目标假人**互换全部状态**。

- 假人 = 挂 mock 网络连接的 `ServerPlayer`（Carpet `EntityPlayerMPFake` /
  Flashback `FlashbackFakePlayer` 同一思路，均已证明可行）。
- 优点：
  - **一切原版机制自动成立**：分身会被怪锁定为玩家、会掉摔落伤害、会饿、会中药水、
    盔甲/手持可见、能被推挤掉岩浆——不需要自己实现任何"实体模拟玩家"逻辑；
  - 纯服务端，原版客户端兼容；
  - 状态权威唯一（谁在世界里谁权威），无双份数据对不齐的问题。
- 缺点：切换瞬间有"传送感"（用音效 + title 遮罩弱化，见 §5）；假人需要处理
  keepalive 免疫 / 存盘豁免 / tab 列表等一批服务端边界（见 §6，M1 专项打穿）。

### 方案 B：相机接管（❌ MVP 不做，远期可选）

真身 invisible + noClip 停在原地，`setCameraEntity(假人)` 切视角。
**问题**：survival 下客户端的移动输入仍驱动真身（客户端只给"自己"发移动包），
要让假人真正接收操控必须逐包重定向（移动/跳跃/攻击/交互/物品栏/潜行全套），
等于重写一层玩家控制器，兼容性雷区（载具/鞘翅/马/门）极多。列为 v2+ 研究项。

### 方案 C：多真实账户（❌ 否决）

需要真实认证的多账号，违背"一个玩家"前提，不做。

## 3. 属性均分规则（启用 `/multibody enable <x>` 时定版）

启用瞬间以真身当前状态为"总资产"，摊到 x 个槽位。

**两类值，规则不同（2026-10-24 定版）**：**cap（配额上限）** = 每具身体的持久份额，
参与均分与继承；**current（当前值）** = 瞬时状态，不参与继承——死亡清的是 current，
残渣传的是 cap 的一半。

| cap 配额 | 均分规则 | 实现要点 |
|---|---|---|
| 最大生命 | `20 → 20/x` | `GENERIC_MAX_HEALTH` base value（double，无碎片问题） |
| 饥饿上限 | `20 → 20/x`（浮点，x=3 → 6.67） | **比例门槛 + 绝对池子**（v1.3 定版，见下） |
| 物品栏容量 | `36 → 36/x` 格（余数进累加器，攒满 1 出 1 格）；**盔甲 4 格与副手不拆** | 服务端槽位权限层（三层过滤，见下） |
| 移动速度 | 基值 `/x` | `generic.movement_speed` base |
| 方块交互距离 | `4.5 → 4.5/x` | `player.block_interaction_range` base |
| 实体交互距离 | `3.0 → 3.0/x` | `player.entity_interaction_range` base |
| 经验 | **各身体独立计算，不均分、不合并**（2026-10-24 用户定版，推翻初版"经验均分"；分身移除时其经验随之消失） | |

- current 启用时拉满重置：血 = cap、饥饿 = cap、物品压缩入格；药水效果跟随身体不均分。

**饥饿语义：比例门槛 + 绝对池子（v1.3，用户提案定版）**
- **池子绝对**：foodLevel 真值 = 该身体的绝对饥饿点数（0..cap，浮点，显示/同步 floor），
  消耗（exhaustion → 饱和度 → foodLevel）走绝对量 → 小池子在时间上饿得更快，
  **均分有真实约束力**（小身体吃饭更勤、回血预算更小）；
- **门槛按 cap 同比例缩放**（floor）：饱食回血门槛 = cap×0.9（原版 18/20），
  简单难度 = cap×0.5（原版 10/20）；疾跑门槛 = cap×0.3（原版 >6/20）——
  x=2 即 9/10 与 3/10，任何身体都不会被永久锁死在"不能回血 / 不能疾跑"里；
- **饱和度不单独分**：原版进食自动 clamp 饱和度 ≤ foodLevel ≤ cap，它跟着走；
  门槛问题本来也只读 foodLevel，与饱和度无关；
- 实现三触点（全服务端，原版客户端兼容）：①`FoodData.eat` 封顶（绝对营养入池）；
  ②`FoodData.tick` 回血门槛常量替换为 cap×0.9 / 0.5；③健康/饥饿同步包
  （ClientboundSetHealthPacket 构造处）给客户端发**缩放值** = floor(池子/cap×20)
  ——客户端疾跑判定读的是同步值，于是自动按比例，HUD 显示语义 = 填充百分比；
- **为什么不连池子一起缩放**：全比例 = 系统尺度不变，小身体除了吃东西更省之外
  没有任何额外约束，饥饿均分沦为装饰；绝对池子 + 比例门槛才既公平又硬核。
- **可选属性池**（config `split_attributes`，默认关）：`attack_damage` / `attack_speed` /
  `jump_strength` / `block_break_speed`（挖掘速度）/ `step_height` / `safe_fall_distance` /
  `fall_damage_multiplier` / `sneaking_speed`；整活彩蛋池：`gravity`（失重分身）、
  `scale`（体型分身）。1.20.5+ 起这些都是正式 attribute，`setBaseValue` 即可——
  "更狠"在技术上不构成障碍（名称以 26.3 注册表核实为准）。
- **近 0 保底**（`attribute_floors`，默认开）：移速 ≥ 0.03、方块交互 ≥ 1.5、
  实体交互 ≥ 1.0——防高 x 下身体软锁（够不着任何方块）；保底生效时略微
  破坏严格均分，可关。

**物品栏容量实现（服务端三层过滤，原版客户端兼容）**：
①`handleContainerClick` 拒绝对锁定槽的点击（含 quick-move / 拖分 / 数字键换位，
原版客户端表现为"点了没反应、物品弹回"）；②`Inventory.addItem`（拾取/战利品入包）
跳过锁定槽 → 允许区满 = 捡不起来、掉落物原地留着；③热栏选中不限制
（选中空锁定位无害）；盔甲/副手永远可用。摊分与合并 = 顺序压缩/展开：
原槽 s → 身体 `s mod x` 的第 `s/x` 格。

- **合并回收**（`/multibody disable`）：全部 cap 逐项求和回真身，**以启用前值封顶**
  （保底 floor 会虚增求和——实测移速 0.03×4=0.12>0.10，2026-10-24 修）、current 取活槽
  现值叠加（封顶原版上限）、物品全部回真身（放不下掉在脚下）。死槽不参与回收。
- **重新分份**（`/multibody count <x>`）= 先合并回收、再按新 x 摊分。
- 硬约束：enable / count 仅限 survival / adventure 玩家；创造与旁观直接提示拒绝
  （均分语义在创造下没有意义）。

## 4. 槽位与状态模型（核心数据结构）

```
MultibodySession（每玩家一份）
├─ owner: UUID
├─ bodies[0..x-1]: BodySlot
│   ├─ index
│   ├─ alive / reviving: boolean      ← reviving = 复活路线、等轮次（§7）
│   ├─ respawn: RespawnConfig         ← 每具身体自己的床（随灵魂互换，§5）
│   ├─ caps: CapSet                   ← §3 全部 cap：饥饿上限/格数/属性基值（随灵魂互换）
│   └─ occupant: 真身 | FakePlayer 实体（运行时引用）
├─ activeIndex: int          ← 真身当前占据的槽
├─ switchMode: FIXED(sec) | RANDOM(min,max)
├─ nextSwitchTick: long      ← random 模式每次切换后重采样
└─ config 引用
```

**状态权威原则：以"在世界里的那具实体"为唯一权威**，不另存平行快照——
- 真身占据槽 a 时，槽 a 的血/饿/包/经验就在真身身上；
- 假人占据槽 b 时，槽 b 的状态就在假人实体上（它正常 tick，被打了就掉血）。

## 5. 切换机制（灵魂互换的时序，单 tick 内原子完成）

服务器主线程执行，槽 a（真身）→ 槽 b（假人）：

1. **收尾**：关闭真身打开的容器（`closeContainer`）、强制下坐骑、退出睡觉。
2. **互换**：读真身当前值 ↔ 读假人当前值，交叉写入：
   位置/朝向/生命/饥饿+饱和+消耗/氧气/火_ticks/坠落距离/速度向量/
   XP（level+progress+points）/ 药水效果（含剩余 tick）/ 背包逐槽（含盔甲、副手、selectedSlot）/
   **CapSet**（§3 全部 cap：生命基值、饥饿上限、格数、已开属性基值——真身身上的
   实体属性与盖子必须始终等于当前身体的配额）/ **重生点（RespawnConfig）**。
   重生点随灵魂互换是"每具身体自己的床"成立的关键：哪具身体被操控时睡的床
   就记在那具身体名下，切换后各归各（初始均为启用时刻的重生点）。
3. **位移**：真身 TP 到槽 b 的位置与朝向（跨维度走原版 `teleportTo`，自动重跟踪）。
4. **实体换位**：槽 a 位置生成新假人（继承真身刚交出的状态）；槽 b 的旧假人 discard。
5. **表现**：切换音效（如 `ENTITY_EXPERIENCE_ORB_PICKUP`）+ title 淡入淡出空帧
   （约 2 tick 的"眨眼"遮罩）+ action bar「→ 分身 3」。
6. **计时器重置**；RANDOM 模式重新采样下一次间隔。

- 切换前 **3 秒预警**：action bar 倒计时（3·2·1），每 20 tick 推一次。
- 顺序默认**轮转**（active = 下一具活着的槽）；config `random_order=true` 改为**均匀随机挑一具**
  （待复活槽同样参与，排除刚换过的那具；1.5.0 落地）。
- 手动切换：`/multibody switch`（立即触发同一流程，**并重置周期**——2026-10-24 用户定版，
  推翻本节早先"不重置防白嫖"条款）。
- **切换前的状态归还**（2026-10-24 实测定版）：外部容器走 `ServerPlayer.closeContainer()`
  （客户端关屏 + 服务端归还，防幽灵 UI 刷物品）；光标物品与 2x2 合成格归还进当前背包
  （它们挂在 inventoryMenu 上、会随灵魂走，必须先落进背包才能跟身体留下）。

**受伤救场（玩法 1，默认开）**：**闲置分身受伤的瞬间，控制权直接跳到它身上**救场。
当前操控的身体受伤**不**触发任何切换——避免战斗中被自己频繁拽走（2026-10-24 定版）。

- 触发源：属于本会话的任一**闲置**假人受到伤害（受击钩子：Fabric API 伤害事件，
  不行则 `ServerPlayerEntity` 受击 mixin，26.3 实测定）。
- 防抖：**每具身体 4 秒触发抑制**（默认值可配）——僵尸逐秒磨同一具分身、
  火/岩浆逐 tick 伤害，没有抑制会把切换打成风暴；抑制窗口内伤害照常结算，
  只是不再触发跳转。
- 致死一击不触发救场，直接走死亡流程（死亡优先）。
- 真身处于死亡屏期间救场不触发（由死亡/重生流程接管）。
- 救场也是一次 §5 换魂（目标 = 受伤槽位，可跨维度），并**重置轮转计时器**
  （系统强制的切换都重算；手动切换不重置，防白嫖时间）。

## 6. 假人实现要点（全 mod 技术风险最集中处，M1 专项）

26.1+ 原版未混淆 → 所有注入点直接用 mojmap 名，mixin 好写好调（flashback-ext 已验证此路线）。

| 要点 | 方案 |
|---|---|
| 创建 | `new ServerPlayer(server, level, profile, clientInfo)` + mock `Connection`（`send()` 全丢弃、连接恒"活"），再手工走 `PlayerManager` 的入场等价流程（进 tab 列表 + tracker 同步）。具体构造签名 M1 对 26.3 jar javap 核实 |
| 身份 | 独立 UUID（**绝不复用真玩家 UUID**——两实体会打架/数据互覆）；名字 = 真名截断 + 后缀（合法字符 `[A-Za-z0-9_]`，如 `Steve_MB2`） |
| 皮肤 | 把真玩家 profile 的 `textures` property **原样复制**进假 profile（客户端渲染皮肤不做签名校验，NPC 插件同款做法）；无 textures 时退化默认皮肤 |
| 不被踢 | mixin 在 keepalive 超时判定处（`ServerCommonPacketListenerImpl` / handler 的 tick 检查）对假人跳过；具体目标类以 26.3 实测为准 |
| 不落盘 | mixin 在 playerdata 保存路径跳过假人（`fake` flag 判断）；双保险：`SERVER_STOPPING` 回收 + 加载时清理带标记的孤儿档 |
| tab 列表 | **保留在 tab**（客户端没有 PlayerInfo 条目就不渲染皮肤；藏名暂接受） |
| 行为 | 假人是无输入的真玩家 tick：站桩不乱动、会饿会被打。`idle_hunger=false`（1.6.0）关掉闲置饥饿消耗 |
| 睡眠/幻翼 | 假人从不睡觉 → insomnia 累积会招幻翼（默认接受，玩法上"分身不睡觉活该挨幻翼"）；`warn_phantom=false`（1.6.0）可屏蔽 |
| tab 列表 | 默认保留（皮肤渲染依赖 PlayerInfo）；`show_in_tab=false`（1.6.0）可摘除，代价是失去正版皮肤 |
| 刷怪 | 假人计入玩家数 → 周边刷怪量按人数放大（接受，且符合"分身危险"的主题） |

> 参考先例（只借思路，不抄实现）：Carpet `EntityPlayerMPFake`（LGPL，本 mod 不依赖它）、
> Flashback `FlashbackFakePlayer`（就在 26.3 实例里，可运行时观察行为）。

## 7. 死亡与边界情况矩阵

### 死亡两路线（玩法 2，2026-10-24 定版）

`revive` 是**会话级设定**（默认 **复活**）；`/multibody revive on|off`
只改**后续死亡**适用哪条路线（已死身体维持原路线）。不做死亡瞬间的二选一——
闲置分身死时玩家根本不在死亡屏上，"死时选"对它们不可行。

> **2026-10-27 定版**：`revive` 与 `interval` 同待遇 —— **无会话时也能写**，
> 写进世界存档（`multibody-settings.json` 的 `revive` 键），enable 时读回。
> 1.0.0 的 bug 是必须先有会话才能改，且关会话不落盘。

**R · 复活（默认）**
- 死亡瞬间 = **纯原版语义**：物品与经验是否保留完全由 `keepInventory` 决定
  （保留则跟着尸体走，掉落则掉在死亡地点），mod 不做尸体缓存；
- 槽位标记 `reviving`，被轮转跳过（少一具身体轮班 = 复活的真实代价）；
- **轮到它**（轮转落点 = 该槽）时自动在**它自己的重生点**复活并被直接占据：
  恢复它的全部 cap（含曾继承的部分）并把 current 拉满（血/饥饿 = cap）。

**N · 阵亡（残渣 = 全部 cap 配额的一半）**
- 物品（受 `keepInventory` 支配）与经验（原版经验球）照常掉落；死亡清掉的只有
  current 值——**全部 cap 配额的 1/2**（最大生命、饥饿上限、格数、各已开属性基值）
  凝成「属性残渣」实体留在死亡地点（经验不进残渣，用户定版）；
- 残渣**认主**（`CUSTOM_DATA.owner` 记下归属 UUID）：**只有主人能捡，会话结束后照样能捡**
  （2026-10-27 用户定版——原规则要求"主人当前有会话"，会话一关就永远捡不起来）。
  闲置分身 / 其他玩家碰到**不消失也不拾取**，原版拾取路径整体接管，
  不会当普通回响碎片收进背包：
  拾取者对应 **cap 永久 +残渣值，current 不动**
  （例：4 分身、5 血 + 5 饥饿上限 + 9 格的身体阵亡 → 拾取者 5/5 血变 5/7.5 血、
  3/5 饥饿变 3/7.5、9 格变 13 格，已开属性基值同理各 +半份）；
- **继承永远不突破原版默认值**：x ≥ 2 时单具 cap ≤ 初始份额·(1 + 1/2 + 1/4 + …)
  = 2·(20 或 36 或原基值)/x ≤ 原版默认（几何级数收敛，逐 cap 成立），且系统总量
  **单调不增**——不需要任何上限配置；
- 未拾取的残渣 5 分钟消失（物品语义），会话关闭时同样按消失处理。

| 情况 | 处理 |
|---|---|
| 闲置分身死亡（被怪打/摔/岩浆） | 走上方死亡两路线：R = 标记 reviving 等轮次；N = 原版掉落 + 属性残渣（1/2 最大生命）落地 |
| 当前操控的身体死亡 | 原版死亡屏 → 重生 → **换到下一具身体继续**（灵魂互换，谁都不退场）：真身接管那具分身，分身留在**真身自己的重生点**上持有真身那份份额。轮转回到它即"轮回主视角"。**R 路线不消耗份额**；N 路线的语义与闲置分身阵亡一致——那具身体**整具消散**（移出轮转），死亡前 cap 折半凝成残渣留在死亡点（一半可拾回、一半真损失）。全灭且无 reviving = 正常 game over，会话关闭 |
| 玩家下线 | 会话**挂起**（1.1.5）：不合并份额。每个假人的完整状态走**原版 playerdata** 落盘（UUID 确定性）、实体拆除；multibody 元信息写世界根 `multibody-sessions.json`。上线时重建假人、读回状态，会话原样续上 |
| 服务器关闭 | `SERVER_STOPPING`：逐会话同一套挂起（**不是**合并回收）；下次启动、该玩家进世界时恢复 |
| 传送门 | 真身过门后槽位照常（跨维度切换 = 原版跨维度 TP）；假人留在原维度各自站桩 |
| 睡觉 | 当前操控的身体可以睡 = 给**那具身体**设重生点（重生点随灵魂互换，§5）。假人从不睡觉 → 睡眠占比凑不齐；`sleep_skip_night=true`（1.6.0，默认开）时主人睡满 1s 即把主世界 clock 拨到 `WAKE_UP_FROM_SLEEP` 并唤醒（**假人视作已睡**）。关掉则退回"只存点不跳夜"的原版语义 |
| 其他玩家视角 | 看到 x 个同肤玩家各站一处 + tab 多 x-1 人（接受，自用 mod 不追求隐蔽） |
| 进度/成就 | 假人 UUID 独立 → 各自独立进度树（噪音，接受；后续可屏蔽发给假人的 advancement 包） |
| enable 时正在骑乘/开容器 | 先强制下马/关容器再摊分 |

## 8. 命令与配置

```
/multibody enable <count:1..8>        # 没会话=开启；有会话=回收→重新摊分（count 已并入，1.4.0 用户定版）
/multibody disable                    # 合并回收，移除全部假人
/multibody switch                     # 立即切到下一具活槽（并重置周期，用户定版）
/multibody interval fixed <sec>       # 固定周期；随时可写，无会话时存档待 enable 生效
/multibody interval random <min> <max>  # 每次切换后区间内均匀重采样
/multibody resetattrs                 # 调试用：四项属性重置原版默认（仅无会话时可用）
/multibody revive <on|off>            # 死亡路线默认值（on=复活）；只影响后续死亡
/multibody damagepull <on|off>        # 受伤救场开关（默认 on）
/multibody status                     # 各槽：存活/reviving/血量/饥饿/位置/下次切换倒计时
```

- 权限：`multibody.use` 默认所有玩家（自用玩法 mod；公服可收紧）。
- 周期持久化（2026-10-24 实测定版）：interval 修改**按世界、按玩家**记忆
  （世界根目录 `multibody-settings.json`），重进世界自动恢复。
- 配置文件 `config/multibody.json`（1.4.0 落地：懒加载 + SERVER_STARTING 重读——
  改完重进世界即生效；首次运行写模板；坏键/缺键回内置默认并 warn）。
  **已实装 12 组**（1.6.0 起全量）：`default_interval=15`、`warn_seconds=3`（预警窗，0=不预警）、
  `damage_pull=true`、`damage_pull_suppress_sec=4`（救场每具抑制窗）、
  `revive_default=true`、`essence_despawn_sec=300`（残渣消失，0=永不）、
  `random_order=false`（随机切换顺序）、
  `attribute_floors`（max_health=1.0 / speed=0.03 / block_reach=1.5 / entity_reach=1.0）、
  `split_attributes=[]`（可选属性池，填属性 id 数组）、
  `idle_hunger=true`（false = 闲置分身不饿）、`show_in_tab=true`（false = 假人从 tab 摘除，
  代价是没有正版皮肤）、`warn_phantom=true`（false = 假人不累积失眠、不招幻翼）、
  `sleep_skip_night=true`（主人睡觉视假人为已睡，直接天亮）。
  原则：凡「默认值」，出处只允许是 config（1.3.0 的教训——restore 漏读字段会静默覆盖玩家选择）。

## 9. 持久化（1.1.5 落地）

- 运行时：`Map<UUID, MultibodySession>` 挂在 server 上。
- **挂起 = 两层存档，不合并份额**（`MultibodyPersist`）：
  - **身体状态 → 原版 playerdata**：假人 UUID 是 `owner + slot` 派生的确定性 UUID；挂起那一刻
    临时放开存盘豁免（`SAVE_ALLOWED`），让 `PlayerList.remove` 内部那次 `save(player)` 把
    属性基值 / 血 / 饥饿 / 经验 / 效果 / 背包 / 重生点 / 位置维度全写进 `<uuid>.dat`。
    恢复时 `loadPlayerData` + `TagValueInput` + `Entity.load` 原样读回，再 `placeNewPlayer` 入场。
  - **multibody 元信息 → 世界根 `multibody-sessions.json`**：槽位 / 名字 / 每具身体的饥饿上限与
    背包格数（这两份只在运行时注册表里，.dat 不含）/ 周期 / 轮转游标 / 剩余计时 /
    **启用前属性基值**（mergeBack 的封顶依据，丢了会一合并就永久缩水）/
    **四项属性基值的权威副本**（每具身体 + 真身各一份）。
    后者必须自己存：原版 `Player.readAdditionalSaveData` 每次加载玩家数据都会用
    `abilities.walkingSpeed` **强写** `movement_speed` 的 base（Player.java:633），
    所以 `.dat` 里的移速存了也白存（1.1.6 实测修复）。恢复时在 `setGameMode` 之后再统一重写。
- 真身（active 槽）随原版 playerdata 自然保存，不重复存——它那份 cap 本来就在自己的 .dat 里。
- 兜底：挂起抛异常 → 退回旧的「完整合并回收」并作废快照；恢复时某个 .dat 丢了 → 跳过该身体，
  全丢则关掉快照并提示 `/multibody reset`。
- **待复活槽（1.8.4 起真·冻结）**：它没有实体，所以**单独序列化**——
  世界根 `multibody-reviving.json`（与 `multibody-sessions.json` 同级）：
  槽位 / UUID / 名字 / 物品（`ItemStack.CODEC` 稀疏存 41 格）/ 经验 / 四项属性基值 /
  饥饿上限 / 格数 / 重生点（`RespawnConfig.CODEC`）/ **列表顺序（= 死亡先后）**。
  恢复时按顺序接在活身体之后——`cursor` 是 `fakes + revivings` 的统一索引，顺序错就会切错身体。
  快照写盘失败才退回旧的「物质化」（宁可让它离线挨打，也不能丢份额）。
  1.8.3 及以前物质化的代价：服务器还开着时它在存档点是个真实体，会挨打、会掉岩浆。
- 孤儿防护：假人 UUID 平时不落 playerdata（§6 mixin 豁免）；`/multibody disable`、`/multibody reset`、
  手动 `enable` 都会作废挂起快照，`reset` 还会逐槽删掉假人 .dat / advancements / stats。

## 10. Mixin / 注入点清单（尽量少）

| # | 目标 | 用途 |
|---|---|---|
| 1 | keepalive 超时判定（`ServerCommonPacketListenerImpl` 或 handler tick，26.3 实测定位） | 假人不被超时踢出 |
| 2 | playerdata 保存路径 | 假人不落盘 |
| 3 | 假人死亡钩子 | 槽位标 dead + 广播 |
| 4 | mock `Connection`（普通子类，非 mixin） | 静默收发包 |
| 5 | Fabric API 事件：`ServerTickEvents` / `ServerLifecycleEvents` / `ServerPlayerEvents` | 计时器、关服回收、死亡事件 |
| 6 | 假人受击钩子（Fabric 伤害事件，兜底 = `ServerPlayerEntity` 受击 mixin） | 受伤救场触发 |
| 7 | `FoodData.eat` 封顶 + `FoodData.tick` 门槛常量 + 健康同步包缩放 | 饥饿「比例门槛 + 绝对池子」（§3） |
| 8 | `handleContainerClick` 点击过滤 + `Inventory.addItem` 锁位 | 物品栏容量（服务端槽位权限层） |

## 11. 里程碑

- **M0 骨架**：工程建立（§0 工具链），空 mod 实例加载验证（latest.log 探针）。
- **M1 假人核心**：FakePlayerManager（创建/移除/皮肤/keepalive 免疫/不落盘）+
  `enable/disable`（先不做均分：分身复制满属性）——**单点技术风险先打穿**。
- **M2 均分 + 换魂**：§3 摊分/合并（cap 体系：生命/饥饿比例门槛/格数/属性基值）、
  §5 切换时序（含重生点与 CapSet 互换）、计时器（fixed/random）+ 预警、受伤救场。
- **M3 边界与持久化**：§7 死亡两路线（复活/阵亡 + 属性残渣实体）、下线/关服恢复、
  孤儿清理、`status`。
- **M4 打磨（可选）**：锁槽位容量方案（需 UI）、客户端 companion（HUD：各槽血条 +
  倒计时 + 快捷键切换）、随机顺序、假人 advancement 屏蔽。

## 12. 风险清单

1. **假人稳定性**（最大风险）：mock 连接 + 入场流程的签名在 26.3 的真实形态要 M1
   javap 核实；keepalive/存盘/tab 三件事都要一次打通才算 M1 完成。
2. **互换字段完整性**：玩家可变状态很多，§5 清单之外的（骑乘/容器/睡觉）一律
   切换前强制退出，宁可粗暴不可遗漏。
3. **饥饿「比例门槛 + 绝对池子」（v1.3 定版，用户提案）**：门槛随 cap 缩放
   （回血 0.9×cap、疾跑 0.3×cap，floor），任何身体都不会被永久锁死；硬核感来自
   **绝对池子**——小身体饿得更快、回血预算更小、吃饭更勤，这是均分的真实咬合。
   HUD 因同步值缩放而显示"填充百分比"（不是绝对量），绝对量看 `/multibody status`
   或将来的客户端面板。全比例方案已否决（尺度不变，均分变装饰，见 §3）。
   移速/交互距离近 0 保底（§3）防软锁；怪不减速，低速身体没法风筝，属预期难度。
4. **多人同服**：多玩家各自独立会话，互不干扰；性能（≤8 真玩家 tick）无压力。
5. **救场节奏与"弃车保帅"**：救场跳转由每具 4s 抑制窗口兜底防风暴；挨打就抛下
   那具身体给怪磨是预期内玩法，抑制时长实测再调。

## 13. 参考

- Fabric for Minecraft 26.3：<https://fabricmc.net/2026/09/15/263.html>
- Minecraft Java 26.3 官方更新说明：<https://www.minecraft.net/en-us/article/minecraft-java-edition-26-3>
- Fabric API 26.3（Modrinth）：<https://modrinth.com/project/P7dR8mSH>
- 工作区环境快照：`projects\minecraft\docs\mod-dev-env.md`；
  构建链/调试协议先例：`projects\minecraft\mods\flashback-ext\AGENTS.md`
