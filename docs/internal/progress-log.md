# multibody · 进展史（按版本倒序）

> 从 `AGENTS.md` 拆出来的流水记录：每个版本的改动、真因、判准。
> **AGENTS.md 只留可复用的判准与当前状态**，逐版本的来龙去脉看这里。
> 变更规矩与格式见上级 `docs/agents-changelog.md`（那是"为什么改文档"，这里是"code 发生了什么"）。

## 进展

- **2026-11-02（dev.74，高级页去滚动 + 贴底布局）**：用户实测三条反馈 —— 调试模式要贴「关闭」上方、
  「本次会话」摘要行信息量太低删掉、「需先关闭会话」改成重置按钮的注脚；外加 guiScale=5 时滚动很怪。
  - 去掉滚轮，改为**可用高度内等距摊开**：富余均分进行距 → 不够压行距 → 再不够让调试模式让位左栏。
  - 标签从「上方一行」改「左侧同排」，省 14px × 3 行；四个保底也改成两行两个、标签内联。
  - **判准**：原版 Screen 没有滚动容器，假滚动是负收益；宁可摊开 + 降级，也不要做半吊子滚动。

- **2026-11-02（dev.73，高级页双栏化 + 属性池内联）**：用户要「回退回双栏的结构，但是把子页的内容放进去」。
  左栏「世界行为 / 属性」两个分组按钮，右栏出对应控件；属性组把原 `AttrsScreen` 的全部内容搬进来
  （属性池输入框 + 6 个候选按钮 + 4 个保底输入框 + 恢复默认 / 属性重置），**不再跳子页**，`AttrsScreen` 删除。
  - 三处顺带修的布局问题：①切换分组前让输入框失焦（否则隐藏的框继续吃键盘）；
    ②调试模式按钮的 y 跟当前分组底边走（两组高度差 100px，取 max 会让短组下方空一大块）；
    ③卡片高度压回屏幕内（guiScale=4 时逻辑分辨率小，原样返回会顶出下边界，关闭按钮跑到屏幕外）。
  - **判准（可复用）**：双栏里两套控件占同一片坐标时，`visible` 不够——必须同时按分组关 `active`。

- **2026-11-01（D5 击退闭环 → 1.8.12 验收通过）**：用户实测「**四个 kb 都不一样**
  （冲击 II / 击退 II / 击退 I / 默认），符合游戏表现」，冲击弓也不再两个实体一起飞。
  - **复盘：这一条其实是四个独立时序问题叠在一起**，每次只暴露一层，所以修一版"看起来该好了"却没好：
    ① `END_SERVER_TICK` 里救场换身 vs 假人物理的**注册顺序**（1.8.8）
    ② `teleport(5 参)` 内部把 deltaMovement 设成 `Vec3.ZERO`（1.8.9）
    ③ 读速度的时机在**位置同步之后**，读到被清过的值（1.8.11）
    ④ 假人在 `PlayerList` 里，每 tick 被 `tickChildren` 跑 `travel`，把击退**积分成位移**（1.8.12）
  - 🔴 **教训**：同一个「行为看起来没生效」可能是**多条独立时序链同时有问题**。
    修好一条不会让现象消失，只会让它**变个形态**（"完全没有" → "偏小" → "某类攻击不对"）。
    **「现象变了但没修好」不是失败信号，是又排除了一条**——顺着变化方向走能收敛。
  - **方法论**：卡到第三轮就别再读代码推理了，改**埋探针 + 让用户按对照跑**。
    1.8.10 那两个 logging 一次定位 ③，回看日志顺带定位 ④。

- **2026-11-01（1.8.12，击退被 travel 提前吃掉：近战 vs 投射物）**：1.8.11 修好后弓正常、
  近战偏小。回看探针日志发现同一秒两次攻击的差异：弓那次 `targetVel=(-1.6, 0.46, 0.017)` 完整；
  剑那次 `strength=0.4` 明明施加了，但 `targetVel=(0, -0.078, 0)` 水平分量已经没了。
  - 🔴 **假人不在 ServerConnectionListener 里，但它在 `PlayerList` 里** →
    `MinecraftServer.tickChildren` 每 tick 都会替它跑 `connection.tick()`
    （`tickPlayer → doTick → travel`），把击退速度积分成位移。
    `FakePlayerManager::tick` 那次"手动驱动"只是**重复驱动**，不是唯一驱动源。
  - **近战 vs 投射物的差异**：近战击退在处理攻击包时写进去（早于 `PlayerList.tick`）→ 被 travel 吃掉；
    弓的命中发生在关卡 tick 里的箭更新（晚于 `PlayerList.tick`）→ 速度还在。
  - 修 = `LivingEntity.knockback` TAIL 处把假人那一刻的速度存档（`MultibodyKnockback`），
    换身时取"存档 vs 当前值"里较大的。**"换身继承速度"不能读"当时的速度"——
    那个速度可能已经被物理跑掉了，要读"事件发生那一刻记下来的速度"。**
  - 5 参重载委托到 6 参，只 hook 6 参即可覆盖默认击退 + 附魔加成两条路径。

- **2026-11-01（1.8.11，击退被自己那次位置同步清零）→ 诊断日志定位**：1.8.9/1.8.10 两版没解决，
  用户补了「**普通挥拳和剑的击退也是 0**」——彻底为零只能是 `knockback` 里 `strength*(1-resist)<=0` 早退。
  于是埋两个探针（`MixinKnockbackDiag` 打印 strength/resist、`swapPlayerState` 前后打印 deltaMovement），
  让用户按对照测三次（拳 / 击退剑 / 冲击弓）。
  - **日志是决定性的**：`strength=0.4 resist=0.0 eff=0.4` 正常，换身前目标速度已是 `(-1.6, 0.46, 0.017)`
    —— 击退算出来了、也到实体身上了；但换身后真身变 `(0,0,0)`。
  - 🔴 **真凶**：`swapPlayerState` 里位置同步会改速度，而我在同步**之后**才去读速度。
    `syncPositionAfterSnap` 内部用 5 参 `teleport`（pos, **Vec3.ZERO**），
    `handler.teleport` 也会把 a 设成 b 的。第 884 行重读到的 `velB` 已是 0，
    `a.setDeltaMovement(velB)` 把真身清空——1.8.9 "塞进传送包"的修补被这一行当场抵消。
  - 修 = **跨步骤用它之前先快照**（`snapVelA/snapVelB` 开头取一次，之后不重读）。
    **判准：一个函数里如果中途调用了会改动 X 的操作，就别在它之后读 X。**
  - **方法论**：推理卡住两轮以上就停下来换观测手段。埋探针 + 让用户按对照跑一次，
    比继续读代码猜快一个数量级。

- **2026-11-01（1.8.9，击退完全消失的真因 = 传送包把速度清零）**：1.8.8 修好 tick 顺序后
  复测**仍然完全没有击退**，而用户补了「0.8.0 那时候至少还有一个小击退，这次是完全没有了」——
  「从有到无」= 某个新东西把它清零了。
  - 🔴 **`teleport(x,y,z,yaw,pitch)` 内部是 `new PositionMoveRotation(pos, Vec3.ZERO, yaw, pitch)`**
    （字节码实证）→ 客户端 `handleMovePlayer` 照抄 → `setDeltaMovement(ZERO)`。
    换身那一瞬速度被清成 0，之后补发的 `SetEntityMotionPacket` 只是事后找补，包序一旦错开就没了。
  - 修 = 用 `PositionMoveRotation(pos, vel, yaw, pitch)` + 2 参 `teleport(pmr, relatives)`，
    把速度塞进传送包本身。
  - **判准：位置同步与速度同步若分两条包，后发的那条永远可能被前一条的清零覆盖。
    凡是"换位置"的 API，先 javap -c 看它构造的 PositionMoveRotation 的 deltaMovement 是不是 Vec3.ZERO。**
  - **症状学**：「从有到无」vs「从强到弱」——前者是值被覆盖，后者是逻辑没生效。

- **2026-11-01（1.8.8，D5 击退不继承的真因 = tick 注册顺序）**：用户给出的关键对比
  「**救场为关时击退正常**」把范围从"击退坏了"缩到"救场换身那一刻坏了"。
  - 🔴 **tick 末尾是一个队列，不是一个时间点**：救场换身（`pendingPull`）与假人物理
    （`FakePlayerManager::tick` → `handler.tick` → `doTick` → `travel`）**都在
    `END_SERVER_TICK`**。原来假人 tick 注册在前 → 换身时击退速度已被 travel 消费成位移，
    拿到残速；救场关掉时没人换身，速度在原身体上走完 → 击退正常。
  - 修 = `MultibodySessions::tickAll` 排到 `FakePlayerManager::tick` **之前**。
  - **判准：凡是"延迟到 tick 末尾执行"的逻辑，都要确认它排在被延迟对象的物理更新之前还是之后。**
  - **排查方法论**：用户给的是**对照组**（救场开/关）而不是"再试一次"——对照组直接砍掉一半搜索空间。
    以后遇到「某功能在某些条件下正常」，先问清那几个条件。

- **2026-11-01（1.8.7，random_order 单槽死锁）**：D5 复测里「`/multibody switch` 完全失效，
  退出重进也无效」的真因。`switchToNext()` 的 random 分支先构造 candidates（排除 cursor），
  **total == 1 时候选必然为空 → 直接 return**。total 只数 `fakes + revivings`，
  所以「只剩一具分身」这个常见状态下手动切换与**定时轮转同时静默失效**；
  cursor 又被写进快照，退出重进照样死锁。
  - **判准：排除条件要先问「排除之后还剩不剩」；剩零个时的分支必须是"退化执行"
    而不是"什么也不做"**——只有一个选项时选它是有意义的动作。
  - **这类 bug 会伪装成别的症状**：用户报的是「击退不生效 + 切不了身」两件事，
    实际开关在同一处（切不了身 → 换身继承击退那条路径根本没机会跑）。
    **排查时优先找「多个症状共同的开关」。**

- **2026-11-01（1.8.6，入水误判坠落伤害 + 存档缺失落在原点）**：1.8.5 复测时用户补的两条观察。
  - 🔴 **`grounded` 被揉成一个布尔**：`onGround() || isInWater() || onClimbable() || isFallFlying()`
    四个条件共用一个分支，然后统一按「峰值 - Y」结算伤害。原版里后三者是**取消**坠落高度、
    不是**结算**它 → 「从高处砸进水里」被算成真实坠落。修 = 拆两类：只有 `onGround()` 结算，
    其余只 `clear` 峰值。**判准：把多个条件 OR 成一个布尔再用，先问它们的"后果"是否相同；
    「重置计数器」与「消费计数器」是两种语义，混一起必然错。**
  - **`.dat` 缺失时落在 (0,0,0)**：那个存档出生点附近是实心方块 → 分身集体「在墙里窒息而亡」，
    玩家体感是"切不了身/游戏坏了"。修 = 落到主人身边（同 Y、四向 1.6 格分散）。
    **判准：任何「读不到就新建」的路径都要显式给合法出生位，不能吃实体构造器默认值。**

- **2026-11-01（1.8.5，全功能验收第一轮修复）**：A/B 全过；C6/D5/K2/K8-K9 四处问题。
  - 🔴 **K8/K9 崩溃**：`DebugHudElement` 的 `String.format("... 剩余 %.2fs ...", secondsUntilSwitch)`
    吃了一个 **int** → `IllegalFormatConversionException` 抛在**渲染线程**，整局崩。
    **判准：`String.format` 的格式串是编译期不校验的契约；改字段类型时它不会报错，
    只会在运行到那一行把游戏炸掉。**（同类历史：1.8.3 的 setRectangle 参数顺序）
  - **C6 幽灵屏障**：26.x 客户端预测——服务端只 cancel 不回 `ackBlockChangesUpTo(sequence)`，
    客户端本地放下的那块方块就永远留着（退出重进才消失）。修 = cancel + ack +
    `ClientboundBlockUpdatePacket` 回滚 + 整包物品同步。**判准：拒绝带 sequence 的预测型操作
    （放方块/用物品/容器点击）= cancel + ack + 快照回滚，三件缺一不可。**
  - **K2 `/multibodypanel` 不生效**：客户端命令执行完，原版关屏逻辑在回调**之后**跑，
    等于刚 `setScreen` 就被顶掉。修 = 置 pending 标记，下一 tick 再开。
    快捷键那条路不在命令栈里，所以一直是好的（这正是 K1 过 K2 不过的原因）。
  - **D5 冲击弓击退不继承**：只加了一步确定性的 `needsSync = true`（让 tracker 换身后重发一次
    运动包），**没有臆造力度修正**——真实机理未坐实，留观察。

- **2026-11-01（1.8.4，待复活槽真·冻结）**：最后一项功能缺口。1.8.3 及以前挂起时把待复活槽
  **物质化**成假人再存 playerdata（"没有实体的东西无处可存"），代价是离线期间它其实已经复活成
  真实体——服务器还开着时会挨打、会掉岩浆。现在只序列化、不物质化：
  `session/RevivingSnapshot`（世界根 `multibody-reviving.json`，与 `multibody-sessions.json` 同级），
  物品用 `ItemStack.CODEC` 稀疏存（41 格只存非空）、重生点用 `RespawnConfig.CODEC`（床/锚全在里面）、
  快照写失败才退回物质化。
  - 🔴 **降级成纯数据后必须重算所有"枚举实体汇总"的路径**：`mergeBack()` 只汇总 `self + fakes`，
    冻结槽既不在 bodies 也没有 entity——1.8.3 看着没事只是因为物质化把它混进了 fakes。
    本版补了四项 cap / 饥饿 / 格数 / **物品**（路线 R 是"全量回归"，关会话也不能丢）。
    **判准：把 X 从实体降级成数据时，凡是"遍历实体求和/搬运"的代码都要重新点一遍。**
  - **顺序即语义**：`switchToNext()` 用 `cursor` 做 `fakes + revivings` 的统一索引，
    revivings 顺序 = **死亡先后**（不是 slot 顺序）→ 快照存 `order` 并按它排序。
  - **顺带修**：`tick()` 原 `if (fakes.isEmpty() || !self.isAlive()) return` 在活身体全灭后
    连倒计时都不走，玩家只能手动 `switch`。改成只挡"玩家自己死了"——冻结让这个状态从罕见变常态。
  - 向后兼容：旧档没有 `multibody-reviving.json`（那时它们是 .dat），读到空列表即正常。

- **2026-11-01（1.8.3，份数屏按钮撑满整屏）→ 已验收通过**：
  🔴 `AbstractWidget.setRectangle(int,int,int,int)` 的参数顺序是 **(width, height, x, y)**，不是 (x,y,w,h)
  （字节码实证：内部先 `setSize(a,b)` 再 `setPosition(c,d)`）。我把坐标当尺寸传进去 →
  按钮被撑成几百像素盖满屏幕（首测截图：整屏灰块 + 只剩"取消"两个字）。
  修 = 一律用显式 `setX/setY/setWidth/setHeight`。
  **判准：位置/尺寸混在一起的多参 API，先 javap -c 看它内部调 setSize 还是 setPosition；
  能分开写就分开写，参数名就是语义。**

- **2026-11-01（1.8.2，份数选择改滑块）→ 随 1.8.3 一并验收通过**：
  ①`CountScreen` 从 8 行列表改成**整数滑块（1–8）+ 下方实时重算的数据行**（每具生命/饥饿/格数/移速，
  绿/白/橙三档配色）+「合计」行证明总量守恒。
  ②**预览与执行分离**：`applyValue()` 只改本地 `selected`，**真正摊分只在「确定」时发生**——
  摊分是一整套 回收→合并→重分，跟着拖动每帧跑会把背包反复搬几十次。
  **判准：连续调节类 UI，调节过程只允许改预览，不允许触发有副作用的操作。**
  ③预览公式必须与 `splitWith` 一致，基数取 `SessionDebug` 的**启用前**值——
  预览与真实结果不一致比没有预览更糟。

- **2026-11-01（1.8.1，面板开关不更新 + 份数选择屏 + 悬停说明）**：
  ①🔴 **内容去重 + 读错状态源 = 按钮永远不动**：无会话分支报的是 config 默认值，而开关写的是
  **存档里的 per-player 选择**——两者相等时快照零变化，去重把整包吞掉（用户实测"死亡/救场文字不变"）。
  修 = 读对源（`MultibodySettings`）+ 开关类动作 `LAST.remove(uuid)` 强制发一次。
  **判准：快照每个字段必须来自「它被写入的那个源」；写入源 ≠ 读取源，去重就会判成没变化。**
  ②**「点一下 +1」是伪优化**：每点一次都是一整套 回收→合并→重新摊分。改成 `client/CountScreen`——
  一屏列出 1–8 具，每行写明「生命 x · 饥饿 y · 背包 z 格」，一次点击 = 一次摊分。
  预览公式与 `splitWith` 一致（`max(保底, 原值/n)` / `max(1, 饥饿/n)` / `floor(格/n)`），
  基数取 `SessionDebug` 的启用前值。
  ③**易用性 = 减少「必须查文档」的地方**：按钮文字必须短（原版只裁不换行），解释放 `Tooltip`；
  文案说「会发生什么」而不是机制名。
  ④`SessionDebug` 增 `baseHunger` / `baseCapacity`——饥饿上限与格数不在属性系统里，
  它们的"启用前值"只能从 `MultibodySettings` 取，否则选择屏的预览是错的。

- **2026-11-01（1.8.0，调试 HUD + 面板开关按钮）**：
  ①**调试 HUD**（`client/DebugHudElement`）：左上角精确数据——逐身属性基值/饥饿上限/容量、
  会话游标与剩余 tick、**启用前基值**（均分的分母）与「理论 1/n」。**默认关**，开关两条等价：
  面板按钮 / 客户端命令 `/multibodydebug`，状态存**客户端** `config/multibody-client.json`。
  ②饥饿精确读数（1.7.6 那行文字）**改为只在调试 HUD 打开时画**——用户验收「显示没问题了」，
  常驻精确数字属于排查信息、不该占玩法视野。
  ③`StatePayload` 扩了 `BodyView`（速度/方块/实体/格数）+ 新 `SessionDebug`（游标/剩余 tick/启用前四项）。
  **快照里带精确量比另开通道便宜**：这些值本来就每 tick 可读，record 大几字节而已；
  稳态流量仍由**内容去重**兜住。
  ④面板第二排三个**开关**按钮（死亡路线 / 受伤救场 / 调试 HUD）。**按钮 = 命令的快捷方式**，
  统一转 `performPrefixedCommand`，语义不与命令漂移；文案自带当前值，面板不必另找状态行。
  ⑤26.3 的 `Options.hideGui` **已不存在**（javap 确认），HUD 元素里别用它做「F1 隐藏时跳过」。

- **2026-11-01（1.7.8，饥饿条补回描边 + 每 tick 推送带去重）**：
  ①原版 `extractFood` 是**先画 `food_empty` 打底、再盖彩色图标**（字节码实证），
  1.7.7 只画了彩色层 → 丢了描边。修 = 照抄分层顺序：每格先 empty 再 full/half。
  **判准：照抄原版渲染 = 照抄它的分层顺序，不只是坐标与贴图。**
  ②推送改**每 tick**，但配**内容去重**（record `equals` 比较整份快照，相同就不发）——
  空闲零流量、动起来才发。缓存要在 DISCONNECT 时 `forget(uuid)`，否则 UUID 复用会漏第一包。
  ③用户"饥饿不消耗"是错觉：**饱和度先于 foodLevel 消耗**，Hunger 效果只给 10 秒时还没轮到掉 foodLevel。

- **2026-11-01（1.7.7，饥饿条画满 10 格 + HUD 迟滞）**：1.7.6 照抄原版**画满 10 格**，
  于是 cap=4 的身体显示「2 格满 + 8 格空」，看着像只剩 20%。修 = **图标个数 = ceil(cap/2)**。
  同时把状态推送从 20 tick 提到 **5 tick**（1s → 0.25s），HUD 不再有肉眼迟滞。
  **判准**：①照抄原版渲染时，"画多少个"与"怎么画"是两件事——原版的 10 格是绑定 cap=20 的常量；
  ②HUD 刷新尺度按人的感知定（"吃一口立刻要看到"的元素，1 秒太钝）；
  ③推送的**范围**与**频率**是两个独立决策，别用同一个理由糊过去。

- **2026-11-01（1.7.6，原版值仍显示旧读数 + 真替换原版饥饿条）**：
  ①reset 回原版值后 HUD 仍显示「饥饿 3/3」——服务端**只给有会话的玩家推状态**，会话没了就永远停在
  最后一份快照。修 = 给所有玩家每秒推（原版客户端 canSend=false 自动跳过）。
  **判准：只要存在"只在某条件下推"的同步，就要问"条件不再成立时客户端怎么办"。**
  ②用户要求改原版饥饿条渲染 → 用 `HudElementRegistry.replaceElement(VanillaHudElements.FOOD_BAR,
  HungerBarElement::new)`，**自己按绝对饥饿画图标**（1 鸡腿 = 2 点，与原版同刻度），
  cap≥20 / 无会话时**转发给原版元素**（回调能拿到原实例）。
  坐标与贴图照抄 `javap -c Hud.extractFood`：x 从 `guiWidth/2+91` 起、每格往左 8px、9×9、
  y = `guiHeight-39`、贴图 `minecraft:hud/food_full|half|empty`（Hunger 效果另有三张 `_hunger`）、
  pipeline `RenderPipelines.GUI_TEXTURED`。
  ③文字读数拆成 `HungerReadoutElement` 单独挂（图标只有半格精度）。

- **2026-11-01（1.7.5，enable 8 可以无限进食但不涨饥饿）**：1.7.4 把饥饿钳到 cap（8 份时 cap=2）后，
  `FoodData.needsFood()` 里**写死的 `foodLevel < 20`** 永远为 true → 能一直吃、吃进去立刻被钳回 2。
  修 = `needsFood` 的常量 20 换成 cap；顺带 `hasEnoughFood`（疾跑门槛，常量 6.0=30%）换成 cap×0.3。
  **判准：钳制一个值 = 钳制它所在的所有判据**。钳了值不改阈值，判据就永远不满足；
  排查顺序是先找所有**写这个数的常量**，再逐个问"cap 变小后它还成立吗"。
  症状学：「能操作但没效果」= 前置判据通过、实际写入被钳，两处用了不同的基准值。

- **2026-11-01（1.7.4，饥饿钳制漏了 setter + M4-3 饥饿读数 + M4-4 tooltip）**：
  - 🔴 **真 bug**：面板三行都显示「饥饿 20/2」——实际饥饿远超该身体上限。根因：`FoodData.add`
    是**直接写字段**，我只 hook 了它；而**和平模式的 `ServerPlayer.tickRegeneration()`
    每 10 tick `setFoodLevel(food+1)`** 完全绕过钳制（用户观察"一步一步涨上去"正好对上）。
    修 = 在 `setFoodLevel` / `setSaturation` 入口加 `@ModifyVariable` 钳制。
    **判准：钳制一个值，先枚举它的全部写入路径**（字段直写 / setter / 读档 / 命令），
    只 hook 一条漏斗必然漏。
  - **M4-3 饥饿读数**：服务端发的是**比例**（绝对量/cap×20），原版鸡腿按百分比画——
    cap=2 时一根鸡腿 = 0.1 点真实饥饿，看着掉得极快且读不出绝对值。做法 = **不动原版条**，
    `HudElementRegistry.attachElementAfter(VanillaHudElements.FOOD_BAR, ...)` 在旁边补
    「饥饿 3/10」+ 份数。**别用 `replaceElement`**——那是整个替换，原版图标会消失。
  - **M4-4**：占位符屏障不再弹 tooltip（`DataComponents.TOOLTIP_DISPLAY`，
    26.3 的 `HIDE_TOOLTIP` 已移除）。灰罩暂未做。
  - 服务端每秒推一次状态（`tickCount % 20`）给有会话的玩家，HUD 与面板都靠它刷新。

- **2026-11-01（1.7.3，面板按钮重叠 + 开面板即崩）→ 已验收通过**：两个独立 bug。
  ①**按钮互相压住**（用户澄清：不是文字截断）——三按钮摆在 `cx-96-4`/`cx-48`/`cx+4`、宽都 96，
  第一个右边界 `cx-4` 压进第二个左边界 `cx-48`，后画的盖掉前面的。修 = 从左边界累加
  `(bw+gap)*i`，卡片与按钮共用一份 `geometry()`。
  ②**`Can only blur once per frame` 崩**——`extractRenderState` 里自己调了 `extractBackground`，
  而外层 `extractRenderStateWithTooltipAndSubtitles` **已经调过一次**（字节码实证）。修 = 删掉自己那次。
  另外把 widget 排版抽成可重入的 `layoutWidgets()`：`init()` 时服务端状态还没到、卡片矮，
  状态到货后卡片变高，按钮不重摆就会飘出卡片。
  **判准**：UI 重叠先量坐标边界（A 右 vs B 左），别先猜文字宽度；`Screen.extractRenderState`
  里不画背景；"异步数据决定布局"的界面必须有可重入排版函数。

- **2026-10-31（1.7.2，面板排版重写）**：用户截图显示按钮只剩「开启多」「切到下」——不是 GUI scale
  没适配，是**按钮宽度写死 96px 而中文文案更长**，原版按钮只裁不换行。重写：
  卡片固定 320 逻辑像素（随窗口收窄）→ 内宽 → 三等分按钮；名字超宽用 `font.width` 截断加省略号；
  概要拆两行；面板高度按身体行数算；压暗改用原版 `extractBackground(...)`（不再自绘满屏黑）。
  **判准**：客户端排版一律从 `font.width` / 容器宽度反推，不写死像素常量——GUI scale 改的是
  逻辑分辨率，我们拿到的 width/height 已缩放，写死常量在任何 scale 下都会错。

- **2026-10-31（1.7.1，1.7.0 首测启动崩）**：payload 的 `Type` 用
  `CustomPacketPayload.createType("multibody:state")` 建——那个方法收的是 **path**，
  拼成 `minecraft:multibody:state` 后冒号非法 → 静态初始化抛 `IdentifierException` →
  `ExceptionInInitializerError` → **main entrypoint 失败、游戏启动即崩**。
  修 = `new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath("multibody","state"))`。
  教训：①`createType` 的签名有歧义，凡"往 Identifier 家族 API 塞 ns:path 字符串"先确认要 path 还是 id；
  ②看 `ExceptionInInitializerError` 要顺 `Caused by` 找**第一个非 loader 帧**（报错点写的
  `MultibodyServerNet.register` 是受害者，真凶在 `MultibodyNetworking$StatePayload.<clinit>`）；
  ③字符串常量在编译期不校验，新增 payload / 注册键时要专门想"它什么时候被校验"。

- **2026-10-31（1.7.0，M4 第一波：客户端控制面板）**：用户纠正形态——**要的是控制面板，不是常驻 HUD**，
  用快捷键 / 命令触发。落地：
  - `client/MultibodyClient`（client entrypoint）：KeyMapping（默认 M，Category.MISC）+
    客户端命令 `/multibodypanel`，两条入口都开 `client/PanelScreen`。
  - `client/PanelScreen`：一屏看全所有身体（名字 / 血条 / 饥饿 / 待复活灰显）+ 概要行
    （份数 / 死亡路线 / 救场 / 顺序 / 周期 / 倒计时）+ 四个按钮（开启或改份数 / 切下一具 /
    关闭会话 / 关面板）。`isPauseScreen()=false`——单机也不暂停世界。
  - `net/MultibodyNetworking`：两个 payload（`StatePayload` 服务端→客户端快照、
    `ActionPayload` 客户端→服务端动作）。**不每 tick 推**：面板打开请求一次、动作后服务端回推一次、
    面板每秒轮询一次。
  - `net/MultibodyServerNet`：注册 payload + 收动作。**动作一律转成命令**
    （`performPrefixedCommand("multibody enable N" / "multibody disable")`）——语义不与命令漂移。
  - ⚠ **26.3 客户端 API 全换代**（见「26.x API 改名备忘」新增的三条）：GUI 是
    `extractRenderState(GuiGraphicsExtractor,...)`、屏幕容器是 `client.gui.screen()/setScreen()`、
    HUD 是 Fabric `HudElementRegistry`。

- **2026-10-31（1.6.1，属性池在恢复路径上没生效）→ 已验收通过**：1.6.0 实测**全过**（用户：属性池/边界开关
  四条都对），但补了一句「一开始 attack_damage 好像溢出了，后面正常了」——不是溢出，是**没摊**。
  `preAttrs` 只在 `applySplitPool`（enable 那一刻）填；恢复挂起会话走 `restored()` 读
  `splitBases`，而 1.5.1 时代的旧快照**没有这个字段** → 池里属性完全不参与均分，看到的是满值。
  修 = 新增 `reconcileSplitPool()`，恢复后按**当前 config** 对账：
  config 有而快照没有 → 以当前基值补进 pre 并当场摊分；config 删了而快照还有 → **保留**
  （值已摊在各身体 .dat 里，删 pre = 合并没封顶 = 永久缩水）。
  **这是「会话级状态必须在恢复路径上对账」的第三个实例**（前两个：revive/damagePull 没读回、
  移速 base 被原版覆盖）——凡「只在一条入口写入、恢复时只读快照」的状态，都要问：
  老快照没这个字段会怎样？答案是按当前 config 对账，而不是静默跳过。

- **2026-10-31（1.6.0，待办 6 + 8：属性池 + 边界开关，一起做）**：
  - **config 新增 5 键**：`split_attributes`（数组，属性 id 列表）/ `idle_hunger=true` /
    `show_in_tab=true` / `warn_phantom=true` / `sleep_skip_night=true`。缺键合并回写照旧，
    老 config 进世界自动长出新键。
  - **split_attributes 属性池**（DESIGN §3）：属性 id 走 `BuiltInRegistries.ATTRIBUTE` 解析，
    未知名字 warn 后忽略，四项基础 cap 自动排除（它们本来就在均分）。均分 = 每具 base/n，
    **不吃 attribute_floors**（保底只对四项基础 cap 有意义）。随灵魂互换；mergeBack 求和后
    以启用前基值封顶；启用前基值写进 `multibody-sessions.json` 的 `splitBases`。
    `status` 显示「属性池：N 项」，`reset` 把池内属性拨回原版默认。
  - **idle_hunger=false**：闲置分身每 tick 把饥饿补回上限（不 mixin 原版 tick，对原版零侵入）。
  - **warn_phantom=false**：每 5s 把假人的 `Stats.TIME_SINCE_REST` 清零——幻翼生成读的就是它。
  - **show_in_tab=false**：广播 `ClientboundPlayerInfoRemovePacket` 后**补发一次
    `ClientboundAddEntityPacket`**（摘 PlayerInfo 时部分客户端会连玩家实体一起丢）。
    代价：没有 PlayerInfo 就没有正版皮肤，这是取舍不是 bug。
  - **sleep_skip_night=true**：主人睡满 1s 即把主世界 clock 拨到 `WAKE_UP_FROM_SLEEP` 并唤醒。
    ⚠ 26.3 的 `Level.setDayTime` **已经不存在**——日夜是 `ServerClockManager` +
    `WorldClocks.OVERWORLD` + `ClockTimeMarkers` 的标记制，改时间一律先 javap 这三个类。

- **2026-10-30（1.5.1，config 缺键合并回写）**：1.5.0 首测翻车——用户**找不到 random_order 键**
  （模板只在文件不存在时写，1.4.1 生成的老文件不会长出新键），手动加还加进了
  `attribute_floors` 嵌套里（解析器只认顶层，等于没读到）。两个 UX 缺陷一起修：
  - **载入后缺键合并回写**：每次进世界把「内置默认 + 用户已设值」的合并结果写回文件，
    新版本加键自动出现在老 config 里；用户多写的未知顶层键原样保留；
    文件永远反映当前生效值（snapshot 按字段值构造）。
  - **错位键迁移**：顶层没有 `random_order` 而 `attribute_floors` 里有 → 迁到顶层（正是用户的文件）。
  - 日志补打 `randomOrder=`，config 行现在能看到全部 8 组开关。
  原则：**config 是「活的」——新键必须自己出现在老文件里**，不能指望用户手抄 changelog。
- **2026-10-30（1.5.0，random_order 随机切换顺序）**：1.4.1 验收通过（config 模板进世界即落盘 +
  残渣消失/预警窗/保底表三项实测全过，用户确认）。实现待办 5：config `random_order`（默认 false）
  为 true 时 `switchToNext` 改为**均匀随机挑一具**——待复活槽也算（轮到就复活，语义与顺序模式一致），
  排除自己刚换过的那具（再换一次等于空切）；只剩一具时不切。手动 `switch` 同样走随机。
  游标在随机模式下退化为「上次换过的槽」，挂起恢复照旧存取。`status` 新增「顺序：随机/轮转」。
  键写进 config 模板 + SERVER_STARTING 重读（改完重进世界生效）。
- **2026-10-29（1.4.1，config 模板落盘时机）**：1.4.0 首测「count 应报错」过了，但用户**没找到
  config/multibody.json**——模板是懒加载写的（第一个旋钮被读才落盘），只跑 count 报错不触发读盘。
  修 = `reload()`（SERVER_STARTING）清缓存后**立即 get()**：进世界当场读盘/写模板，
  与文档宣称的「SERVER_STARTING 重读」对齐。config 文件位置 = **游戏实例目录下**
  `config\multibody.json`（版本隔离 → `D:\.minecraft\versions\26.3-Fabric 0.19.5\config\`）。
- **2026-10-29（1.4.0，enable 收编 + config.json 落地）**：
  - 1.3.0/1.3.1 **验收通过**（damagepull 开关 / 护甲副手回收 / enable=count 别名，用户三条全过）。
  - **命令收敛**：`count` 删除，只留 `enable`（用户定版）——1.3.1 已把两者语义统一成
    「没会话=开启 / 有会话=回收→重新摊分」，`enable` 这个词本来就完整覆盖；关会话有专职
    `disable`，`count 1` 的关闭路径本就冗余。
  - **config/multibody.json**（新 `MultibodyConfig`，config 目录随游戏实例走）：
    懒加载 + SERVER_STARTING 重读（改配置重进世界即生效，不必重启游戏）；首次运行写模板；
    坏键/缺键回内置默认并 warn。实装 7 组旋钮：`default_interval` / `warn_seconds`
    （预警窗，0=不预警，替换 tick 里写死的 60 tick）/ `damage_pull` /
    `damage_pull_suppress_sec`（替换 PULL_COOLDOWN_TICKS=80）/ `revive_default` /
    `essence_despawn_sec`（残渣消失，0=永不，默认 300=原版 5 分钟同款）/
    `attribute_floors`（4 项保底表，替换会话里的硬编码常量）。
    random_order / split_attributes / idle_hunger / show_in_tab / warn_phantom 留待功能实装。
  - 残渣消失走 `MixinItemEntity` 的 `tick` HEAD（判定在 mixinext.EssencePickup.handleDespawn）；
    26.3 的 `Level.isClientSide` 与 `ItemEntity.age` 均**私有**——要走 `isClientSide()` / `getAge()`。
  - **默认值出处唯一化**：restore 链的开关 fallback（MultibodyPersist 两处 + session ctor）
    全部改读 config——1.3.0 的教训推广：凡「默认值」，出处只允许是 config。
- **2026-10-28（1.3.1，换身后的护甲/副手蒸发 + `enable` 并入 `count`）**：
  - 🔴 **物品蒸发**：`swapPlayerState` 对调的是 **41 格**（主栏 + 盔甲 36–39 + 副手 40），所以「在某个分身
    身上穿过的护甲」确实留在它的盔甲槽；而 `mergeBack` 只收 0..35、`PlayerList.remove` 又不丢包 →
    switch 到别处再 disable，那几格当场蒸发。修 = mergeBack 收满 `inv.getContainerSize()`，
    多出来的进主栏（放不下才掉脚下）。**主栏是分份资源，盔甲/副手是随身资源**——回收时都得收。
  - `enable` 退化为 `count` 的别名：没会话 = 开起来，有会话 = 改份数（不再报错）。
- **2026-10-28（1.3.0，新增 `/multibody damagepull on|off`）**：待办 3。救场原来是写死常开，
  现在可关（关掉后只剩计时器轮转）；开关按 interval / revive 的老规矩——随时可写、无会话存 settings、
  enable 读回，并在 `status` 里显示。
  - 🔴 **顺带修掉一个真 bug**：恢复挂起会话时没把 `revive` 读回会话对象 → 用默认 true，
    下一次挂起就把玩家选的「阵亡」覆盖成「复活」。现在 restore 读回 `revive` + `damagePull`。
    **以后会话加任何开关型字段，都要同时补 restore 的读取**（默认值会静默抹掉玩家选择）。
  - 救场抑制窗口仍写死 4s（`PULL_COOLDOWN_TICKS`），归待办 4 的 `damage_pull_suppress_sec`。
- **2026-10-28（1.2.3，enable 凭空少格 → 满背包爆仓）**：容量原本每具 = owner/n（double，usable=floor），
  36/8 = 4.5 → 每具 4 格共 32，**凭空少 4 格**；背包塞满时 `/multibody enable 8` 就把物品吐地上。
  修 = 按 `floor(总/n)` 摊 + **余数逐具补 1 格**，小数尾巴挂第 0 具，Σ 恰好等于 owner 总量，
  mergeBack 求和可原样还回。代价：身体之间**容量差 ±1 格**，不再完全相等。
  原则：**均分不能让总量变少**——离散资源（格数）必须摊余数，浮点资源才可以无脑除。
  （同类的饥饿上限目前仍是 floor 均分 20/8=2×8=16，属 DESIGN §3 明文取舍，未改。）
- **2026-10-28（1.2.2，回收爆仓 / count 1 物品消失）**：两个都是「占位符 + 回收顺序」的坑。
  - **disable（mergeBack）会凭空爆仓**：搬物品时真身还保持分份时的锁位——那些格子是屏障占位符，
    `placeItemBackInInventory` 找不到空格就把物品全掉脚下（用户实测「总数没超也爆仓」）。
    修 = 设好新容量后先 `enforce(self)` 把锁位按新容量梳理掉、腾出可用格，再搬；搬的时候**跳过占位符**
    （占位符是假物品，不能当物品塞进背包）。
  - **`count 1` 物品全消失**：count 先把物品收进 carry，但 n=1 分支直接 return、不进 split → carry 随
    局部变量蒸发。修 = n=1 与异常兜底都走 `restoreCarry(player, carry)` 放回背包。
  - 通用约束（写进代码注释）：把物品从 A 搬到 B 前，先确保 B 的锁定区已按目标容量梳理过；
    先把物品腾出来再决定怎么发的路径，**每条 return 分支都要负责发放**。
- **2026-10-28（1.2.1，count 物品不再走「合并再溢出」）**：1.2.0 实测 count 后物品会零星丢失/错位。
  根因：count 复用 mergeBack，物品先被塞进一个**临时合并的大背包**，装不下的当场掉地上、
  随后又被自动拾取——多一道溢出/回捡的中间态，期间的容量强制会吃掉一部分。
  修 = count 先把各身体主栏物品收进 `carry`（跳过占位符）并腾空，再 mergeBack（此时无物可搬）、
  再 `splitWith(carry)` 一次性按新份数发放；`redistributeItems` 顺带把占位符也清掉（原来会被当物品收集）。
  **通用约束**：凡「先合并再重分」的路径，物品都应先收进 carry，不要让它们经过真实背包。
- **2026-10-28（1.2.0，新增 `/multibody count <n>`）**：待办 2。原来是「回收→重新摊分」，
  现在一条命令做完，周期与死亡路线保持原样（不必走 disable 再 enable 那一套）。
  - 关键顺序：**必须先让旧会话做 mergeBack**（它握着启用前基值做封顶），再拆假人、再建新会话摊分——
    先重建会话的话「启用前基值」会取成当前分份值，一合并就永久缩水。
  - n = 1 = 关闭；当前无会话时等价于 enable；生存/冒险门槛抽成 `ensureSurvival`，与 enable 共用。
- **2026-10-28（1.1.6，移速跨存档修复）**：1.1.5 实测「重进世界后移速回到原版默认」。
  不是挂起逻辑的问题——**原版每次加载玩家数据都会强写移速 base**
  （`Player.readAdditionalSaveData` 里的 `setBaseValue(abilities.getWalkingSpeed())`，Player.java:633），
  所以 `.dat` 里的移速存了也白存，真身和分身一样丢。
