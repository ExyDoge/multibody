# multibody · 多身 mod

> 工程记忆：进展 / 决策 / 踩坑只记这里。工作区级规则见上级 AGENTS.md 与根 AGENTS.md。
> 设计全文（玩法 / 架构 / 里程碑定版）：[DESIGN.md](DESIGN.md)，**改玩法先读它**。

## 目标（一句话）

把一个玩家拆成 x 具身体（假人），原版属性均分（cap 体系），定时/受击在分身间轮转操控；
死可选复活或阵亡留残渣。**纯服务端，原版客户端可玩。**

## 版本矩阵（2026-10-24 定）

| 项 | 值 | 依据 |
|---|---|---|
| 目标 MC | **26.3**（实例 `D:\.minecraft\versions\26.3-Fabric 0.19.5`） | mod-dev-env.md |
| Java | **25**（java-runtime-epsilon） | 同上 |
| Gradle | **9.7.0**（解压版 `scratch\gradle-9.7.0`，无 wrapper） | flashback-ext 现役 |
| Loom | **1.18.2** + `noIntermediateMappings()` + stub tiny mappings | 同上，已实测 |
| Mappings | 无（26.1+ 原版未混淆，mojmap 名直写） | 同上 |
| Loader / Fabric API | 0.19.5 / 0.165.0+26.3 | 实例 mods |
| 依赖 | **仅 Fabric API**（command-api-v2 / lifecycle-events-v1），无 Carpet / Flashback | 设计 §0 |
| mixin | **M1 = 零 mixin**（mock 子类 + 每 tick 直调全绕开） | 本文件 |

版本命名：`<mod 版本>+26.3`（当前 **`1.8.12+26.3`** —— 玩法闭环 + 挂起恢复 + enable 收编 + config + 随机轮转 + 属性池/边界开关 + 客户端控制面板 + 待复活槽真·冻结）。

## 构建命令（同 flashback-ext 模式）

```bash
export JAVA_HOME="C:/Users/lx/AppData/Roaming/.minecraft/runtime/java-runtime-epsilon"
export GRADLE_USER_HOME="E:/edesktop/Documents/dsh/scratch/gradle-home"
"E:/edesktop/Documents/dsh/scratch/gradle-9.7.0/bin/gradle" build
# 产物：build/libs/multibody-0.1.0+26.3.jar
```

## 调试协议（同 flashback-ext：AI 编译，用户拷 jar，AI 读日志）

1. AI 构建 → 用户拷 `build\libs\multibody-*.jar` 进 26.3 实例 mods → 启动游戏进世界
2. 用户报告现象；**AI 直接读 `D:\.minecraft\versions\26.3-Fabric 0.19.5\logs\latest.log`**
   （沙箱外只读）定位崩溃 / mixin 失败
3. 每轮改动 bump `mod_version`

## 关键源码事实（2026-10-24 对 26.3 jar javap + genSources 实证，勿重查）

反编译源码缓存：`scratch\multibody-src\`（PlayerList / Connection / ServerCommonPacketListenerImpl /
ServerGamePacketListenerImpl / ServerLevel / ServerPlayer 六个类）。

### 假人创建链

- `ServerPlayer` 构造器：`(MinecraftServer, ServerLevel, GameProfile, ClientInformation)`；
  `advancements` 在**构造器内**经 `getPlayerList().getPlayerAdvancements(this)` 初始化（ServerPlayer.java:379）。
- `CommonListenerCookie.createInitial(GameProfile, boolean transferred)` 静态工厂可直接用
  （类在 `net.minecraft.server.network.CommonListenerCookie`，**不在** net.minecraft.common）。
- `PlayerList.placeNewPlayer(Connection, ServerPlayer, CommonListenerCookie)` = 原版完整入场：
  内部**自己 new ServerGamePacketListenerImpl**（不必提前建）→ `connection.setupInboundProtocol` →
  一串给假客户端的包（全被 mock 丢弃）→ `players.add` + `broadcastAll(createPlayerInitializing)`
  （**皮肤渲染的前提**：客户端必须有 PlayerInfo 条目）→ `level.addNewPlayer`（入世界+tracker）。
  它还会 `playerConnection.teleport(当前位)`、广播"xxx joined the game"（噪音，M1 接受）。
- `PlayerList.remove(player)` = 原版完整拆除：存盘 / `level.removePlayerImmediately` /
  tab 摘除广播。移除假人直接调它。
- 服务端 Connection 的 receiving flow = **`PacketFlow.SERVERBOUND`**（客户端连接才是 CLIENTBOUND）。
- `Connection.send(Packet, ChannelFutureListener, boolean)` 是实现真身（1/2 参重载虚分派到它），
  覆写 3 参即拦下全部出站。
- **Connection 必须 mock 覆写的方法**（channel==null 时基类 NPE）：`setupInboundProtocol` /
  `setupOutboundProtocol` / `disconnect(DisconnectionDetails)`（基类会 `channel.close()`）/
  `flushChannel`；`isConnected()` 基类按 channel 判定恒 false；`isMemoryConnection()` 被
  `PlayerChunkSender(connection.isMemoryConnection())` 消费（覆写 true）；`getLoggableAddress`
  对 null address 返回 "local"（getRemoteAddress 不用覆写）。

### 玩家 tick 与 keepalive（M1 零 mixin 的根据）

- `handler.tick()` 是玩家主 tick 泵：`tickPlayer()` → `player.doTick()`（= `super.tick()`
  物理/药水 + `foodData.tick` 饥饿 + 生命/饥饿/空气同步包）+ `keepConnectionAlive()`。
- **`Connection.tick()` 不会自动跑**：mock 连接不在 `ServerConnectionListener` 的列表里，
  且其私有 `packetListener` 字段没设（我们 no-op 了 setupInboundProtocol）→
  **必须每 tick 手动调 `fake.connection.tick()`**（就是 handler.tick()）。
- keepalive：`keepConnectionAlive()`（handler.tick 内，每 tick 检查）15s 无应答 → 踢。
  应答 = `handleKeepAlive(ServerboundKeepAlivePacket)`（**public 且不要求同线程**），
  匹配 challenge 即清 pending；**challenge 不匹配或乱序会主动踢**（else 分支）→
  mock 截获出站 `ClientboundKeepAlivePacket.getId()` 入队，我们下 tick 原样回包，先应答后驱动。
- client-load timeout **无踢出风险**：`clientLoadedTimeoutTimer` 60 tick 倒数到 0 即
  `hasClientLoaded()=true`（不是等客户端发包才算加载完）。
- idle 踢出（`player-idle-timeout`）默认 0 = 关闭；M2 可在驱动里 `player.resetLastActionTime()` 兜底。
- `ServerLevel` 实体循环对 `ServerPlayer` **无条件 tick**（ServerLevel.java:437，
  `entity instanceof ServerPlayer || inEntityTickingRange`）→ `ServerPlayer.tick()` 自动跑
  （gameMode / container / camera / advancement flush），无需我们干预。

### 已知 M1 限制（有意接受，按里程碑解决）

1. **分身不受重力 / 击退**：`tickPlayer()` 末尾 `player.absSnapTo(firstGood...)` 会把服务器
   侧物理位移回滚（真实客户端权威位置的机制，假人没有客户端）。地面消失会悬空、被打不退。
   → M2 移动驱动：仿 Carpet，自算速度后喂 `handler.handleMovePlayer(new ServerboundMovePlayerPacket...)`。
2. **playerdata 落盘未豁免**：假人 `.dat` 会写进 playerdata/（确定性 UUID 跨会话复用，
   无实害但脏）→ M3 清理（PlayerList.save mixin 跳过或启动清扫）。
3. 加入 / 退出聊天广播噪音、假人进 tab 列表 → M1 接受（设计 §6）。
4. text filter：`player.getTextFilter().join()` 在 `chat filtering` 开启的服务器上会走网络——
   自用单机默认关；若上公服再处理。

### 26.x API 改名备忘（编译踩过的）

- ⚠️ **无 refmap mixin 的 `@At INVOKE` owner = 接收者的静态类型**（javac 对继承方法也按
  接收者类型发 invokevirtual）——`tickPlayer` 里的 `this.player.absSnapTo(...)` 的 owner
  是 **`ServerPlayer`** 不是 Entity（字节码实证），@At 写 Entity 会 "Scanned 0 target(s)"
  → InjectionError 启动炸（0.7.3 实测）。**写 @At 前 javap -c 看调用点 owner**。
- ⚠️ **WrapOperation 的接收者参数类型必须与 @At owner 完全一致**——owner 改成
  ServerPlayer 后 handler 第一参也得是 ServerPlayer（写 Entity 会 "invalid signature …
  expected ServerPlayer" 启动炸，0.7.4 实测）。两条合起来：**@At owner 和 handler
  接收者要一起改**。

- ⚠️ **mixin 包规则（0.4.0 实测炸过）**：`mixins.json` 声明的包里**只能放 @Mixin 类**——
  包内普通接口/类被 mixin 子系统接管，运行时直接引用抛
  `IllegalClassLoadError: ... is in a defined mixin package ... cannot be referenced directly`
  （表现为进世界 "Couldn't place player in world" / 无效的玩家数据）。
  → mixin 实现的支持接口一律放 `dev.lx.multibody.mixinext` 包。

- `ResourceLocation` → **`Identifier`**；`ResourceKey.location()` → **`identifier()`**。
- **`displayClientMessage(Component, boolean)` → `sendOverlayMessage`（action bar）/
  `sendSystemMessage`（聊天）**（26.3 改名，M2a 踩过）。
- authlib **10.0.77**：`GameProfile` / `Property` 是 record（`id()/name()/properties()`）；
  ⚠️ **`PropertyMap(Multimap)` 构造器第一步就 `ImmutableMultimap.copyOf`——构造后恒不可变**，
  构造完再 `putAll` 抛 `UnsupportedOperationException`（M1 实测踩过，栈指向
  ImmutableMultimap.putAll）→ 正确姿势：先填 HashMultimap，再 `new PropertyMap(delegate)`。
- `ServerPlayer.connection` 是 public 字段；`ServerPlayer.level()` 协变返回 ServerLevel。
- 玩家经验三字段（experienceLevel/experienceProgress/totalExperience）**全 public**，无 setter。
- `ClientInformation`：record，`clientInformation()` 读取；皮肤外层显隐在
  `modelCustomisation()` 位段里——**假人必须复制主人的 ClientInformation**（外层才亮），
  视距字段单独压回 2（防远处大半径加载）。
- 关真身容器：**`ServerPlayer.closeContainer()` 是 public**（Player 里 protected、子类加宽）——
  先发 `ClientboundContainerClosePacket` 关客户端屏幕、再 `doCloseContainer`（removed() 归还
  光标/合成格 + `inventoryMenu.transferState` + 换回 inventoryMenu）。只走
  `handler.handleContainerClose` 会造成**服务端关了、客户端屏没关**的幽灵 UI（实测可刷物品）。
  `containerMenu`/`inventoryMenu`/`containerId` 全 public。
- 光标物品与 2x2 合成格挂在 `inventoryMenu` 上（不在 `Inventory` 里）——灵魂互换必须手动
  归还进背包；客户端光标用 `ClientboundSetCursorItemPacket` 对齐。
- `Container.removeItem(int)` → **`removeItem(int, int)` 双参**；整格取走用 `removeItemNoUpdate(i)`。
  `Inventory.placeItemBackInInventory(stack, Prediction)` 需要 `net.minecraft.util.Prediction`
  （SERVER_ONLY）。
- `PlayerAdvancements`：假人进度屏蔽 = mixin `award` HEAD cancel（字段 `player` 可 @Shadow）。
- 世界级持久化走 `server.getWorldPath(LevelResource.ROOT)` + 手写 JSON
  （26.3 SavedData 换了 ValueInput/ValueOutput 序列化，未采用）。
- ⚠ **玩家的移速 base 永远不会被 playerdata 还原**：`Player.readAdditionalSaveData` 每次加载都
  无条件 `getAttribute(MOVEMENT_SPEED).setBaseValue(this.abilities.getWalkingSpeed())`（Player.java:633，
  紧跟在 `abilities` 反序列化之后）。⇒ 任何改过移速的 mod / `/attribute` 操作，重进世界一律回到 0.1。
  生命 / 方块交互 / 实体交互三项正常随 `attributes` 落盘还原。**改移速 cap 就自己存一份、load 后重写**
  （本 mod 走 `MultibodyPersist` 的 JSON；且要在 `setGameMode` 之后写，它内部会走 `onUpdateAbilities` 再写一次）。
- `ClientboundKeepAlivePacket.getId()` / `ServerboundKeepAlivePacket(long)`。

### 26.3 客户端 API（M4 实测，旧版记忆一律作废）

- ⚠ **GUI 绘制 = 抽取渲染状态**：`Screen.extractRenderState(GuiGraphicsExtractor g, int mouseX,
  int mouseY, float partialTick)`。**没有 `GuiGraphics` 这个类**（javap 直接 not found），
  也没有 `Screen.render(...)`。绘制 API 全在 `GuiGraphicsExtractor`：
  `fill(x1,y1,x2,y2,argb)` / `text(Font,String,x,y,color)` / `centeredText(...)` / `blit` / `blitSprite`。
- ⚠ **屏幕容器换了**：`Minecraft` 上**没有** `screen` 字段也没有 `setScreen` 方法 →
  读用 `client.gui.screen()`，写用 `client.gui.setScreen(s)`（`Screen.onClose` 内部也是这么关的）。
- ⚠ **HUD 侧 Fabric API 换代**：`HudRenderCallback` 已删除，现在是
  `net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry` +
  `HudElement.extractRenderState(GuiGraphicsExtractor, DeltaTracker)`，
  锚点常量在 `VanillaHudElements`（MISC_OVERLAYS / BOSS_BAR / CHAT …）。
- 客户端入口必须在 `fabric.mod.json` 的 `entrypoints.client`；**payload 类放通用侧**
  （`net/` 包）——`PayloadTypeRegistry` 在 `onInitialize` 注册，专用服务端也要能加载它们。
- 网络回调（`ServerPlayNetworking` 的 handler）**不保证在主线程**，改世界前先
  `context.server().execute(...)`（与 DISCONNECT 同一个坑）。
- ⚠ **`CustomPacketPayload.createType(String)` 收的是 path 不是完整 id**：传 `"multibody:state"`
  会被 `Identifier.withDefaultNamespace` 拼成 `minecraft:multibody:state` → 冒号非法 →
  `IdentifierException` → `ExceptionInInitializerError` → **main entrypoint 整段失败、启动即崩**
  （1.7.0 首测实测）。正确写法：
  `new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath("multibody", "state"))`。
  这类字符串**编译期不校验**，"构建成功"不等于"能启动"。

### 运行期排查事实（2026-10-24 实测轮补充）

- **原版默认吞命令异常栈**（Commands.java:337-357）：非 IDE / debug 下只发聊天报错
  「试图执行该命令时出现意外错误」，异常 message 藏在**错误气泡的 hover** 里；
  `latest.log` 不会有 stack → 自有命令必须自带 try/catch + LOGGER.error（0.1.1 已加）。
- 命令树注册正常（bare `/multibody` 与缺参数的报错都是正确语法错）。
- Fabric networking 会在 `ServerGamePacketListenerImpl` 构造器 RETURN 处创建
  `ServerPlayNetworkAddon`（`lateInit`），并在 placeNewPlayer 的 Abilities 包处触发
  `JOIN` 事件（`PlayerListMixin`）——**假人的异常极可能落在这一带**
  （JOIN/INIT 事件里第三方 mod 的 handler 也是嫌疑）。FlashbackFakePlayer 为绕开
  Fabric 包跟踪实现了内部接口 `UntrackedPacketListener`（fabric-networking impl 包）。
- `ChannelInfoHolder`（ConnectionMixin 实现）会随类继承带到 MockConnection，
  `registerPendingChannels` 的强转不会炸。
- ⚠ **`ServerPlayConnectionEvents.DISCONNECT` 跑在 Netty IO 线程上**（不是主线程）。在里面直接
  `PlayerList.remove` / 拆实体 / 存盘属于跨线程改服务端状态，会与关服的清扫抢同一个 playerdata
  文件（1.1.3 实测：`FileAlreadyExistsException` + `aborting, progress might be lost` 刷屏）。
  → 掉线回调一律 `server.execute(...)` 切回主线程再动世界。
- ⚠ **`PlayerList.remove(player)` 内部会先 `save(player)`**（PlayerDataStorage.save）。
  假人存盘豁免（`MixinPlayerList` → `FakePlayerManager.isFake`）**只认 `FAKE_UUIDS` 里还有这个 UUID**——
  所以 `removeOne` 必须**等 `PlayerList.remove` 返回之后**才能摘 `FAKE_UUIDS`；
  提前摘 = 豁免失效、假人 .dat 照写（1.1.3 的报错正是踩这个顺序）。同理 `removeOne` 要做
  `isRemoved()` 幂等保护（会话关闭 / 关服清扫 / 掉线回收可能对同一假人各来一次）。

## 进展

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
  修 = 四项属性基值的**权威副本改放 `multibody-sessions.json`**（每具身体一份 + 真身一份），
  restore 时在 `setGameMode`（它也会走 onUpdateAbilities 再写一次）**之后**统一重写；
  `.dat` 仍保留（生命/交互距离用它兜底）。旧快照没有这四个字段 → 跳过重写，向后兼容。
- **2026-10-28（1.1.5，§9 持久化完全体：下线/关服挂起 + 进世界恢复）**：1.1.4 验收通过后做待办 1。
  语义变了 —— **下线/关服不再 mergeBack**，而是把会话「挂起」：
  - 每个假人的完整状态直接走**原版 playerdata**（UUID 确定性，天生对得上）。平时假人不落盘，
    挂起那一刻由 `FakePlayerManager.saveAndRemove` 临时放开豁免（`SAVE_ALLOWED`，MixinPlayerList 认它），
    `PlayerList.remove` 内部那次 `save(player)` 就把属性基值/血/饥饿/经验/效果/背包/重生点/位置维度写进 .dat。
  - multibody 元信息写世界根 `multibody-sessions.json`：槽位/名字/**每具身体的饥饿上限与格数**
    （这两份只在运行时注册表里，.dat 不含）/周期/游标/剩余计时/**启用前属性基值**（mergeBack 的封顶依据）。
  - 恢复 = `JOIN` → 切回主线程 → 读 .dat（`loadPlayerData` + `TagValueInput` + `Entity.load`）→
    重建假人 → 回填注册表与游标 → 会话续上；真身那份 cap 本来就在自己的 .dat 里，不用动。
  - 兜底：挂起抛异常 → 退回旧的完整合并回收并作废快照；恢复时 .dat 缺失 → 跳过该身体，全丢则关快照并提示 reset。
  - `/multibody disable`、`/multibody reset`、手动 `enable` 都会作废残留快照；`SERVER_STOPPING` 额外清空
    三张运行时注册表（换世界是同一个 JVM，不清会串档）。
  - **已知简化**：待复活槽没有实体，挂起时先物质化成假人放在它的存档点上（= 离线期间它自己复活了）。
    真·冻结 reviving 需要单独序列化快照，留待后续。
- **2026-10-28（1.1.4，1.1.3 实测报错的根因修复）**：1.1.3 行为验收通过、强杀 javaw **不会**缩水；
  但用户退出游戏时日志刷 `FileAlreadyExistsException`（同一个假人 .dat 被并发 rename，重试 10 次后
  `aborting, progress might be lost`）。三个根因，都是「顺序/线程」问题：
  - **掉线回调在 Netty IO 线程**：`onOwnerDisconnect` 直接在 IO 线程跑 `PlayerList.remove`
    （实体列表/tab/存盘），与 Server 线程的关服清扫并发抢同一个文件。修 = `server.execute()` 切主线程。
  - **`removeOne` 不幂等**：`MultibodySessions.closeAll` 与 `FakePlayerManager.shutdown` 两份清扫，
    加上掉线回收，同一假人可能被拆两次（日志里 7 个 UUID 在两个线程各出现一次）。修 = `isRemoved()` 早退。
  - **存盘豁免被自己的顺序打掉**：`removeOne` 先摘 `FAKE_UUIDS` 再调 `PlayerList.remove`，而后者内部
    `save(fake)` 靠 `isFake` 判定 → 摘早了就照样写盘。修 = 等 `remove` 返回后再摘（调用方 `forget`
    提前摘过的，进 `removeOne` 时补回来）。
  行为零变化，只消噪音与写盘竞争；验收方式 = 进世界 → `enable` → 直接退出游戏，日志应无该异常。
- **2026-10-28（1.1.3，关服/下线掉数据修复）**：1.1.2 验收通过（会话外残渣认主 +
  cap 封顶两项全过）。DSH 维护会话对照 DESIGN.md 盘出剩余功能清单（已落进下方待办），
  其头号问题坐实：**SERVER_STOPPING 先移除假人再 `clear()` 会话、没走 `mergeBack()`**
  → 真身带着分份后的属性上限存盘；owner 中途退出世界则完全没处理，会话留悬空引用。
  修 = 两条路径都汇到 disable 同款的 `MultibodySessions.remove()`（mergeBack → 持久化 →
  逐个拆假人）：`closeAll()` 关服逐会话完整回收（`FakePlayerManager.shutdown()` 降级为
  漏网清扫）；`ServerPlayConnectionEvents.DISCONNECT` 上 owner 掉线自动 disable
  （§9 快照挂起落地前的保守语义：退出即关会话、属性不丢）。查不到 UUID 直接 no-op，
  假人路径误触发也无害。
- **2026-10-27（1.1.2，残渣拾取规则修正）**：实测五项全过后，用户提了个体验问题——
  **会话结束后残渣躺在地上捡不起来**。根因：`EssencePickup` 只认「主人当前有会话」，
  会话一关就永久锁死。（设计文档原写"会话关闭时按消失处理"，但代码既没消失也捡不起来。）
  修 = **残渣认主**：`create` 在 CUSTOM_DATA 里写 `owner` UUID；
  拾取判定改成"UUID 匹配即可"，**有会话没会话都能捡**；闲置分身/其他玩家碰到既不拾取也不消失。
  会话外拾取会把结果同步写进持久化（否则下次 enable 读到旧值）。
  顺带补上设计里一直写着但没实现的保护：**每项 cap 按原版默认值封顶**
  （生命 20 / 移速 0.10 / 方块交互 4.5 / 实体交互 3.0 / 饥饿 20 / 格数 36），
  超出部分直接丢弃——这正是 DESIGN §7 那条"继承永远不突破原版默认值"的几何收敛保证。
  旧版残渣（无 owner 字段）退化为"只有本会话主视角能捡"，避免闲置分身误吞。
- **2026-10-27（1.1.1，实测轮 2：三处根因修复）**：1.1.0 实测 ①③ 仍失败，
  定位到**两个真根因**（都不是"改动没生效"，而是早先埋的坑）：
  - 🔴 **占位符标记是空标签**（`MultibodyCapacity.MARKER = new CompoundTag()`）——
    `CustomData.matchedBy` 是**子集匹配**，空标签是任何标签的子集，于是**任意带
    CUSTOM_DATA 的物品都被认成占位符**。后果：属性残渣（自带 CUSTOM_DATA）一被
    碰到就走 `entity.discard()`（用户实测 ②"捡了没效果"、③"碰一下就消失"），
    且 `enforce` 会清掉背包里任何带自定义数据的物品（**隐性数据丢失**）。
    修 = 标记写入真实键 `multibody_placeholder:true`；旧占位符按「屏障 + 空 CUSTOM_DATA」
    窄形态兼容。
  - 🔴 **滞留传送包把复活的身体拽回去**（用户 ①：m2 和主视角都停在存档点）——
    `placeNewPlayer` 会发一个"传送到当前位"的包，我们每 tick 代发 accept，
    而 accept 走 `handlePlayerPositionChange` 把玩家**搬到包里的坐标**。
    `reviveAndPossess` 里 `swapPlayerState` 刚用 absSnapTo 把假人挪走，
    下一 tick 这个滞留包又把它拽回复活点。修 = `FakePlayerManager.syncPositionAfterSnap`：
    清空待处理传送 + resetPosition + 按**当前位置**补发一个正确包，
    在 `swapPlayerState` 的假人一侧调用。
  - **阵亡路线没真消耗份额**（用户额外报告）：1.1.0 只把换下来的身体"折半后留下"，
    等于份额一点没少。修 = 与闲置分身阵亡同语义——那具身体**整具移出轮转**（removeOne），
    死亡前份额折半凝成残渣留在死亡点。
- **2026-10-27（1.1.0，用户实测 5 条问题修复；dsh 接手首轮）**：
  ZCode 交付 `1.0.0+26.3` 后由 dsh 接手维护，用户实测报 3 个失败项 + 2 个小问题，全部定位并修完：
  ①**复活落点错**（`/multibody enable 3` 杀 m2、switch 两轮后 m2 与主视角都停在死亡点）——
  `FakePlayerManager.reviveBody` 拿快照里的 `blockPosition()`（= **死亡地点**）当重生位。
  修 = 用该身体的 `RespawnConfig` 走原版 `findRespawnPositionAndUseSpawnBlock(false, DO_NOTHING)`
  解算站立位（床/重生锚/维度/被挡兜底全由原版判定），失败才退回快照坐标。
  ②**残渣捡了没效果**（`/multibody revive off` 打死后捡回响碎片无变化；分身也能捡）——
  `MultibodyEssence` 只有 `create/spawn`，**没有任何拾取结算调用点**（`isEssence/apply` 全库零引用）。
  修 = 新 `mixinext.EssencePickup`（判定本体，mixin 包只能放 @Mixin 类）+ `MixinItemEntity` HEAD 接管
  `playerTouch`：占位符丢弃、残渣只由**当前操控的身体**结算、非本会话/闲置分身碰到既不消失也不拾取。
  ③**主视角死亡消耗份额**（用户定版：会话内所有身体等价，只有 revive=off 才消耗）——
  `onOwnerRespawn` 原来"单向 possess 一具分身并 removeOne 它"，每死一次少一具身体。
  修 = 改成**换身继续**：`swapPlayerState` 与下一具分身对调，**谁都不退场**（那具分身留在真身自己的
  重生点上持有真身那份份额，轮转回到它即"轮回主视角"）；身体总数与份额总量恒定。
  ④**revive 无法在会话外改** → 与 interval 同待遇：`MultibodySettings` 增 `revive` 键，
  命令随时可写、enable 时读回、关会话落盘。
  ⑤ 顺带：主视角重生后 `clampFood`（keepInventory=off 时原版给 20/20，超分过份身体的上限）。
  新增踩坑：**Gradle daemon 会继承启动它的令牌** —— 受限令牌下 Java 的 `Files.isWritable`
  对 workspace 全返回 false，`remapJar` 的 zipfs 判成只读 jar 直接失败（普通写文件却正常）。
  解法 = 先 `gradle --stop` 再在完全权限下重建（daemon 复用旧令牌会一直失败）。
- **2026-10-27（M3 编码完成，1.0.0 待实测——设计文档玩法闭环）**：
  - **死亡两路线**（会话级 `revive`，默认复活，`/multibody revive on|off` 只影响后续死亡）：
    R 复活 → 快照（份额/物品/经验/重生点/槽位）进 `revivings`，轮到它时 `reviveAndPossess`：
    在**它自己的存档点**重生（原 UUID/名字）并直接占据（caps/血/饥饿/物品/经验/重生点全量回归）；
    N 阵亡 → 原版掉落 + **属性残渣**（回响碎片 + CUSTOM_DATA 标记，承载全部 cap 的一半），
    只有当前操控的身体碰到才拾取（`MultibodySessions.isSessionSelf`），
    拾取 = caps 永久 +残渣值（current 不动）；5 分钟无人拾取自消失（物品语义）；
  - **playerdata 豁免**（新 mixin MixinPlayerList）：PlayerList.save 对假人跳过——
    不落 .dat 就没有孤儿档（reset 清扫只兜历史残留）；
  - 轮转统一游标（fakes + revivings 合并索引，落在待复活槽 = 复活并占据）；
    全灭 game over 判定改为双空；disable 合并把待复活份额/物品一并回收；
  - 遗留：跨重启会话恢复（关服/下线的分身与待复活快照持久化）——当前关服仍为合并回收语义。
- **2026-10-24（0.7.2 实测：1 过 2 起全败 → 0.7.3 方案 v2）**：跳过校验后不再卡死，但
  喂包的「目标位在地板里」被原版**新碰撞检测**（isEntityCollidingWithAnythingNew）判为
  瞬移弹回 → 分身永不落地/击退被弹回（真客户端自己做完碰撞预测才发包，喂包跳过了这步）。
  **0.7.3 = 方案 v2：废弃喂包，改为 `@WrapOperation` 跳过 tickPlayer 末尾的
  `absSnapTo(firstGood)` 位置回滚**（该回滚 = 客户端权威机制，假人无客户端 →
  服务端 doTick 物理 = 唯一权威）。重力/碰撞/坠落伤害/击退全走 doTick 原版物理，
  喂包/速度消费/knownMovement 补丁全部废弃。

- **2026-10-25（0.8.0 实测：峰值继承 ✓（空中换身躲摔后分身代死），KB 力度不对 → 0.8.1）**：
  救场在 AFTER_DAMAGE 里立即换身，但该事件触发时 hurt 管线的**击退尚未写入速度**——
  换到的是"挨打前"的速度，击退随后落在分身上（"分身按原 motion 被击飞"）。
  修复 = 救场**延迟到本 tick 末尾**（pendingPull + session.tick 执行），击退先落、交换完整继承。
  掉落高度"不继承"存疑：实测流程含**空中切换躲摔**（峰值换给分身、分身代死——机制正确），
  待用户重测「切进致死坠落且不切走」。
  ①**无坠落伤害**：ServerPlayer 覆写的 checkFallDamage 只做粒子 + super，对无客户端
  假人不结算（真玩家走客户端权威）→ mod 侧自管滞空峰值（新类 `session/MultibodyFall`，
  新注入：MixinServerPlayer doTick TAIL，落地按「峰值-落点」走 causeFallDamage）；
  ②**击飞/掉落高度不继承**：服务端换身了速度/峰值但客户端没收到运动包 → swapPlayerState
  尾部给真身发 `ClientboundSetEntityMotionPacket`（原版击退同款，vel≠0 才发）+
  `MultibodyFall.swap`（峰值随灵魂互换 = 掉落高度继承）。
- **2026-10-24（0.7.1 实测仍卡死 → 0.7.2 双修复）**：日志 120 万条同值
  "moved too quickly" ——**死循环在单 tick 内**：`handleAcceptTeleportPacket` 会把 accept
  包位置交给 `handlePlayerPositionChange` 做**移动校验**，而 handler 的 firstGood/lastGood
  初始 (0,0,0)（我们的 while 循环卡死在 accept 里，tickPlayer 从没跑过）→ spawn 点
  "77 格 too quickly" → teleport 弹回 → 新传送包进队列 → while 再 accept → 死循环。
  原版真人单机不踩是因为**房主跳过移动校验**（isSingleplayerOwner）。修复：
  ①mixin `shouldCheckPlayerMovement` → 假人恒 false（反作弊对服务端权威的假人无意义）；
  ②spawn 后 `connection.resetPosition()`（public）对齐校验基准。

- **2026-10-24（0.7.0 实测卡死 → 0.7.1 修复）**：日志实锤速度反馈爆炸——
  "moved too quickly! -6.52, 77.0, -37.5" 每 tick 刷屏且数值冻结（不动点）。
  根因 = `handlePlayerKnownMovement` 把喂包增量回写 `setKnownMovement`，
  与 doTick 的 travel 叠加 → 速度无界。修复 = **喂包后消费速度（清零）**——
  下 tick 由 travel 从零重加重力（物理有界），击退/坠落/换身体惯性仍按单次冲量
  正确积分；另加 |v|>10m/t 熔断（防御性）。教训：**给假人喂移动包后，服务端
  速度状态必须当场消费**——它是"客户端权威"模型的残留，不会像真客户端那样被覆盖。

- **2026-10-24（0.6.3 验收通过，M2b 完整收官）**
- **2026-10-24（M2c 移动驱动编码完成，0.7.0 待实测）**：
  - **Carpet 式喂移动包**：doTick 的 travel 更新速度但位置被 tickPlayer 回滚 →
    每 tick 用「位置 + 速度」喂 `handleMovePlayer(PosRot)`——碰撞 / 坠落伤害 / 击退
    （服务端速度被喂包积分）/ 推挤全部走原版结算。静止在地面时不发包。
  - **传送确认代发**：MockConnection 截获 `ClientboundPlayerPositionPacket`（id+change），
    代发 `ServerboundAcceptTeleportationPacket`（26.3 的 accept 要求回带位置反作弊值，
    原样回填 change 的位姿）——不确认的话 handleMovePlayer 被 awaiting 门控永久挂起。
    处理器方法名是 **`handleAcceptTeleportPacket`**（不是旧版 handleTeleportConfirm）；
    访问器 `id()/change()`（不是 position()）；`PositionMoveRotation` 在 `world.entity` 包。
  - 源码实证的安全边界：坠落 dy < -0.03125 不触发浮空踢出；「moved wrongly」仅在旧位置
    无碰撞时拒绝（正常坠落/击退必被接受）；per-tick 单移动包限制满足。

- **2026-10-24（0.6.2 实测 5/6 + 两修，0.6.3 待实测）**：
  ①**F/快捷键交换仍粘滞**：交换点击同时改两个槽（点击槽 + 副手/快捷栏伙伴槽），
  单槽回滚不够 → 拒绝时改发**整包内容同步**（ClientboundContainerSetContentPacket，
  全槽 + 光标，对全部点击类型通用）；②**/kill 自杀屏障爆出** → 新 mixin MixinInventory
  （dropAll HEAD 剥占位符——占位符是假物品直接消失）。

- **2026-10-24（0.6.1 实测 6/8 + 预测粘滞根因，0.6.2 待实测）**：
  ①**占位符交互"有反应"的根因 = 26.x 容器点击是客户端预测+服务端校验模型**——服务端
  cancel 而不发回执，客户端预测粘滞（显示已挪走/已丢出，实际占位符还在）→ 拒绝时显式
  回滚：slot 包（menu.containerId + getStateId + 占位符）+ 光标包。②分身清零（玩家活着）
  → 会话自动关闭并保留存活份额（格数 9 是死亡代价，reset 可逆）；game-over（玩家也死）
  → 新生重置原版默认（份额随死消失，语义修正）。占位符死亡落地 5 分钟自消失（已知边界）。
  M2c 将并入击退逻辑。

- **2026-10-24（0.6.0 启动炸 → 0.6.1 修复）**：静态初始化顺序——PLACEHOLDER 先于 MARKER
  声明，createPlaceholder() 引用 null MARKER → ExceptionInInitializerError → server tick 崩溃。
  教训：**静态 final 的依赖顺序 = 声明顺序**，被工厂方法引用的常量必须声明在前。

- **2026-10-24（0.5.1 实测 1/2/3 过、拾取震荡残留，0.6.0 改占位符方案）**：
  用户实测发现无会话期间拾取无强制（tick 清扫只在会话内跑）+ 震荡残留 → 采纳用户提议
  **改屏障占位符方案**（用户数据包同思路：占位符物理占格，新拾取被原版"吐出"动画挡住）：
  - 占位符 = 带标记的屏障（`CUSTOM_DATA` {multibody_placeholder:true}，`matchedBy` 子集
    识别；26.3 `CustomData.getUnsafe()` 不存在，用 `matchby`；HIDE_TOOLTIP 已被
    TOOLTIP_DISPLAY 取代，未做 tooltip 隐藏——屏障图标本身就是"禁止"标识）；
  - 交互防线（新 mixin 2 个）：容器点击目标为占位符槽 → 拒绝；手持占位符的
    handleUseItem/handleUseItemOn → 拒绝（**防屏障被右键放下**——用户数据包时代用
    命令方块矿车改贴图绕的坑）；掉落实体 playerTouch → discard（不可拾取）；
  - enforce(player) 取代 sweep：允许区移除占位符 + 锁定区归还物品并补占位符 +
    光标占位符清除；tickAll 驱动注册表内全部 UUID（**disable 后真身仍持缩水容量，
    强制不中断**）；split 压缩发放后 enforce；merge 物品并回 + enforce。
  - 死亡掉落的占位符落地 5 分钟自消失（playerTouch 丢弃，不可再收集）——已知边界。

- **2026-10-24（0.5.0 实测 4/6 + 两修，0.5.1 待实测）**：
  ①**拾取震荡**：拾取进锁定区 → sweep 归还 → 允许区满 → placeItemBackInInventory 走
  add(-1) 又落回锁定区 → 自动拾取半径内无限震荡（净效果"能捡起来"）→ sweep 改手动归位
  （并入允许区同物堆 → 首空允许格 → 仍满则 `ServerPlayer.drop(stack,false,Prediction)`
  原地掉落 + `setPickUpDelay(40)`，26.3 的 drop 从 Player 下沉到 ServerPlayer 且带
  Prediction 参数）；②**reset 漏容量重置** → 补 clear + putCapacity(36) + sweep。
  27 格反馈 = 设计内死亡代价（死一具少 9 格，与血量同构），reset 后可逆。
  屏障图标建议归 M4（图标渲染必须客户端面板）。

- **2026-10-24（0.4.1 验收 8/8 通过——皮肤瞬丢为 tab 时序抖动，重进自愈；经验记账对账成功）**
- **2026-10-24（M2b-3 编码完成，0.5.0 待实测）**：
  - **背包格数均分**：容量 = double（owner 持久值 ÷ n，usable=floor），盔甲/副手不拆；
    强制手段 = **「锁定位恒空」不变式 + 清扫**（放弃点击包过滤——26.3 点击包是 record、
    QUICK_CRAFT 拖分带 changedSlots 映射，逐槽过滤太脆）：会话每 tick + 每次容器点击后
    （新 mixin MixinServerGamePacketListenerImpl，handleContainerClick TAIL）把锁定区
    物品 `placeItemBackInInventory` 归还（add 从槽 0 起填，天然先落允许区，溢出掉脚下）。
    拾取路径 ≤1 tick 延迟被扫出。**零 addItem 重定向**。
  - split 压缩发放（第 k 个物品 → 身体 k mod n 的第 k/n 格，越界回退首空允许格）；
    merge 物品并回真身（溢出掉脚下）+ 容量 double 求和持久化（无 floor 损耗）；
    swapPlayerState 容量互换 + 双向清扫；game-over 恢复 36。
  - 持久化扩展：settings JSON 增 `capacity` 键（旧格式迁移兼容）。

- **2026-10-24（0.4.0 启动炸 → 0.4.1 修复）**：FoodDataPlayerRef 放进 mixin 包被
  mixin 子系统接管 → 进世界 IllegalClassLoadError（"无效的玩家数据"）。接口迁至
  `mixinext` 包（踩坑记录见改名备忘）。0.4.0 的饥饿功能本体未实测，随 0.4.1 一起验。

- **2026-10-24（0.3.2 实测 4/5 通过，第 4 条建议并入 0.4.0）**：game-over 属性不回原版默认
  （restoreFrom 带份额基值过重生）→ game-over 分支显式重置 + 聊天提示。M2c 将并入击退逻辑
  （mock 丢 motion 包 → 服务端速度状态喂移动包自然带出）。
- **2026-10-24（M2b-2 编码完成，0.4.0 待实测）**：
  - **饥饿上限（比例门槛 + 绝对池子，DESIGN.md §3 v1.3）全套落地**：
    - 运行时注册表 `session/MultibodyHunger`（body UUID → capInt，无条目=20）；
    - 持久化并入 `MultibodySettings`（hunger 键，JSON 结构迁移兼容旧格式）；
    - **四个新 mixin**：MixinPlayer（ctor 挂 FoodData player 反向引用，接口
      FoodDataPlayerRef）+ MixinFoodData（`add` TAIL 进食封顶；tick 两常量
      `@ModifyExpressionValue intValue=20/18` → capInt / capInt×0.9——26.3 无难度分支，
      比例映射干净）+ MixinServerPlayer（doTick 血包 `@ModifyExpressionValue` on NEW，
      food/sat 同步值 floor(绝对值/cap×20)——疾跑门槛 30% 自动比例、HUD 显示填充百分比）；
    - split：bodyCap = max(1, ownerCap/n)（ownerCap 持久化值，默认 20）+ 现值钳制；
      swap：cap 随身体走（真身重写）；merge：Σ 活身体 cap 持久化回 owner（floor 只减不增
      无需封顶）+ 清注册表；possess/game-over/清理路径全带 clear。
  - **重生点互换**：26.3 已有公开 API（`getRespawnConfig()` / `setRespawnPosition(rc, false)`，
    无需 accessor）——swapPlayerState 交换每具身体自己的床。
  - 0.3.2 的 `server.getPlayerList().remove` 调用统一收口到 `FakePlayerManager.removeOne`
    （饥饿注册表清理 choke point）。

- **2026-10-24（0.3.1 实测均分通过 + 三修复，0.3.2 待实测）**：
  ①**仇恨转移**：怪按 UUID 锁实体，换魂会追穿越后的你 → switchTo 后扫描周围 32 格
  Mob（target==self）改写 setTarget 到留在原地的分身；②**主视角死亡份额蒸发修复**：
  重生新真身带原版默认状态，旧"占据=互换"会把 20 血塞给分身 → disable 合并虚增；
  改为**单向 possess**（真身收编分身状态、分身实体带新鲜默认状态一起退场）；
  ③`resetattrs` → **`reset`**：属性重置 + 逐槽清除分身落盘残留（确定性 UUID，
  playerdata/advancements/stats 三处，共 24 个候选文件）——孤儿档源头治理。

- **2026-10-24（0.3.0 实测 5/6 + 四改，0.3.1 待实测）**：
  ①经验改**独立计算**（不均分不合并，用户定版推翻初版均分；分身移除即其经验消失）；
  ②移速合并虚增修复：保底 floor 破坏求和守恒（0.03×4=0.12>0.10）→ split 记录启用前基值、
  merge 求和后以启用前值封顶（死亡份额损失保留）；③`/multibody resetattrs` 调试命令
  （重置四项属性原版默认，仅无会话可用）；④interval 随时可写（无会话存档待生效）。

- **2026-10-24（0.2.4 验收通过，站位重叠收口；M2a 全部完成）**
- **2026-10-24（M2b 第一波编码完成，0.3.0 待实测）**：
  - **cap 均分第一波**：enable 时 `session.split()`——最大生命/移速/方块交互/实体交互
    按身体数均分（floor：血 1.0 / 移速 0.03 / 交互 1.5 / 1.0，防高 x 软锁）+ 经验按点数均分，
    全员满血重组；disable 时 `mergeBack()`——各活身体基值与经验求和回真身（死亡身体份额消失）。
    **cap 存在身体实体的 attribute base 上**（假人实体永不换身体、真身互换时重写）——无平行注册表。
  - **灵魂互换扩展**：attribute base 四项随互换走（先换基值再换当前血，按新上限钳制）。
  - **受伤救场（玩法 1）**：`ServerLivingEntityEvents.AFTER_DAMAGE` → 假人受伤且非致死、
    非格挡、非零伤 → 控制权跳到它身上 + 重置周期；每具 4s 触发抑制（防僵尸逐秒磨/火岩 tick 伤
    切换风暴）。`MultibodySessions.findByFake/entryOf` 反查。
  - 0.3.1（下波）：饥饿上限（比例门槛+绝对池子，三个注入点）+ 物品栏容量（槽位过滤）+ 重生点互换。

- **2026-10-24（M1 验收通过 5/5，0.1.2）**：enable/状态/被打掉血/keepalive 免疫/disable 全过。
  用户备注：创造模式也能 enable（当时无门）→ M2a 已按设计 §3 加生存/冒险硬约束。
- **2026-10-24（0.2.3 站位互斥不彻底 → 0.2.4 重写）**：0.2.3 的 taken 检查只盖环形候选、
  没盖"贴主人"兜底分支——树林里候选全被挡时多具分身都落在兜底 → 仍重叠（用户实测）。
  0.2.4 = 半径 **2 → 3 → 4 逐圈扩大重试**（每圈环形候选，全程 noCollision + taken 距离查重），
  兜底只在三圈全失败后触发。
- **2026-10-24（0.2.2 实测 2/2 通过 + 两修复）**：
  ①合成结果格 dupe（大）：清空 2x2 原料格但没通知菜单重算 → 结果格残留旧计算产物可白点
  → 修 = 归还后调 `inventoryMenu.slotsChanged(craft)` 强制重算（26.3 InventoryMenu 有此覆写）；
  ②分身生成位不查安全（卡树里）→ `pickSpawnSpot`：环形候选逐个
  `level.noCollision(null, PLAYER盒, true)`（原版 PlayerSpawnFinder 同款判定），全占满贴主人。
- **2026-10-24（M2a 实测 6/6 通过 + 四修复，0.2.1）**：
  ①切换刷物品漏洞（严重）：服务端关菜单但客户端屏没关 → 改走
  `ServerPlayer.closeContainer()`（发关屏包+拆除归还）；②光标/2x2 合成格随灵魂走 →
  切前归还进背包（Prediction.SERVER_ONLY + 光标包对齐）；③假人进度公告刷屏 →
  **项目首个 mixin**（PlayerAdvancements.award cancel，假人不参与进度）；
  ④interval 不持久 → 每世界每玩家 `multibody-settings.json`（世界根目录，手写 JSON）。
  用户定版：手动 switch **重置**轮转周期（推翻设计旧条款"防白嫖不重置"，DESIGN.md 已同步）。
  假人游戏模式对齐主人（构造器默认取世界默认值，创造世界会造出创造分身）。
- **2026-10-24（M2a 编码完成，0.2.0 实测 6/6）**：
  - 会话模型：`session/` 包（MultibodySession/Sessions/SwitchMode）——轮转计时（fixed/random）、
    3s action bar 预警、`/multibody interval fixed|random`、`/multibody switch`（不重置周期）。
  - **灵魂互换**（§5 时序 M2a 子集）：位置朝向（真身 handler.teleport / 假人 absSnapTo）、
    生命、饥饿+饱和（exhaustion 无 getter，跳过）、氧气/火/坠落距离/速度、经验（public 字段）、
    药水效果（快照→清→交叉回灌）、背包逐槽+选中槽（真身 broadcastChanges）；
    切换前 finishActiveBody（handler.handleContainerClose 关容器 / 下马 / 起床）+ 音效。
    假人实体原地持有真身旧状态（无实体重生，切换便宜）。
  - 皮肤外层修复：假人 ClientInformation 复制主人（外层显隐跟主人一致），视距压 2。
  - 简化死亡：假人死亡 → 退出轮转并 playerList.remove（物品走原版掉落；M3 换复活/残渣两路线）；
    真身死亡 → AFTER_RESPAWN 改挂引用 + 自动占据下一具。
  - enable 加游戏模式门（生存/冒险）。
  - 已知限制：分身仍不受重力（M2c 移动驱动）；均分未实现（M2b）；重生点未互换（M2b）。
- **2026-10-24（实测轮 2：enable 失败根因修复，0.1.2）**：
  0.1.1 诊断版抓到栈——炸点在**自有代码** `copySkins`：authlib 10 `PropertyMap`
  构造即 `ImmutableMultimap.copyOf`，构造后 putAll 抛 UnsupportedOperationException
  （与"单人能不能建 ServerPlayer 实体"无关——Carpet / FlashbackFakePlayer 都在单人跑假人，
  路线成立）。修复 = 先填 HashMultimap 再包 PropertyMap。
  另：命令异常自带的 try/catch 一次到位（原版默认吞栈，自有命令必须自记）。
- **2026-10-24（实测轮 1：enable 抛意外异常，0.1.1 诊断版待重测）**：
  实例加载 ✓、`/multibody status` ✓（打印"当前无分身"）、命令树 ✓；
  `enable`（可能两次）抛意外异常，latest.log 无栈（原版吞栈）。
  → 0.1.1 给 enable/disable 加 try/catch + LOGGER.error（失败时回滚已生成分身），
  重测后读栈定位。设计嫌疑集中在 Fabric addon init / JOIN 事件链。

- **2026-10-24（M0+M1 完成编码，构建通过，待实例实测）**：
  - M0 骨架（工程 + 构建链复用）54s 构建通过。
  - M1 假人核心：`MockConnection`（丢包 + keepalive 截获）+ `FakePlayerManager`
    （确定性 UUID / 皮肤复制 / placeNewPlayer 入场 / PlayerList.remove 拆除 /
    每 tick `handler.tick()` 驱动 + keepalive 应答 / SERVER_STOPPING 回收 / 注册表自愈）。
    **零 mixin**。
  - 命令：`/multibody enable <1..8>`（生成 count-1 具满属性分身，环形 2 格排布）/
    `disable` / `status`（维度/坐标/血/饥饿）。
  - 全部 API 靠 javap + genSources 实证（见上），两个编译错即时修（PropertyMap 构造 / identifier）。
- **2026-10-24（设计定版 v1.3）**：DESIGN.md 三轮迭代定版（真身换魂 / cap 统一继承 /
  受伤救场 / 死亡复活-阵亡残渣 / 饥饿比例门槛+绝对池子）。

## 待办（2026-10-28 重整，承接 DSH 维护会话的剩余功能清单）

已闭环（明细见进展区，不占编号）：M1（0.1.2，5/5）/ M2a（0.2.0–0.2.4，6/6 + 修复轮）/
M2b（0.3–0.6.3 多轮）/ M2c（0.9.0，@WrapOperation 跳过位置回滚，喂包方案已废弃）/
M3 死亡两路线（1.1.1 五项覆盖）/ 1.1.1–1.1.4 维护修复与验收（1.1.2 / 1.1.3 行为全过；
1.1.4 只消日志噪音与写盘竞争，行为零变化）。
以下按优先级：

1. ~~**§9 持久化完全体**（下线挂起 / 关服恢复）~~ → **1.1.5 落地、1.1.6 补齐移速**，
   进出世界已验收（分身位置/血/背包/饥饿/移速均保持）。
   ~~剩余小尾巴：待复活槽「挂起时物质化」~~ → **1.8.4 已改为真·冻结**（`multibody-reviving.json`）
2. ~~**§8 命令**：`/multibody count <n>`~~ → **1.2.0 实现、1.2.1/1.2.2/1.2.3 修物品搬运与容量，已验收**
3. ~~**§8 命令**：`/multibody damagepull on|off`~~ → **1.3.0 实现，2026-10-29 验收通过**；
   抑制秒数已随 1.4.0 进 config（`damage_pull_suppress_sec`）
4. ~~**§8 配置**：`config/multibody.json`~~ → **1.4.0 落地**：实装 7 组
   （default_interval / warn_seconds / damage_pull / damage_pull_suppress_sec / revive_default /
   essence_despawn_sec / attribute_floors），SERVER_STARTING 重读；其余 5 键随各自功能实装接入
5. ~~**§5 玩法**：random_order 随机切换顺序~~ → **1.5.0 已实现**（config 键 + 随机选槽排除当前）
6. ~~**§3 玩法**：split_attributes 可选属性池~~ → **1.6.0 落地**（config 数组 + 随灵魂走 + 进快照）。
   可用属性见 DESIGN §3 清单（attack_damage / attack_speed / jump_strength / block_break_speed /
   step_height / safe_fall_distance / fall_damage_multiplier / sneaking_speed / gravity / scale）
7. ~~**§3 机制**：attribute_floors 可配~~ → **1.4.0 已进 config**
8. ~~**§6/§7 边界**：idle_hunger / show_in_tab / warn_phantom / 睡觉「假人视作已睡」跳夜~~ → **1.6.0 全部落地**
   （essence_despawn_sec 已随 1.4.0 进 config，0=永不消失）
9. **M4 客户端**（分 6 项，第 1 波已落地）：
   - ~~M4-0 客户端入口骨架~~ / ~~M4-1 网络通道~~ / ~~M4-2 控制面板~~ → **1.7.0 落地**
     （形态经用户纠正：**控制面板，不是常驻 HUD**，快捷键 M + `/multibodypanel` 触发）
   - ~~M4-3 饥饿条~~ → **1.7.4–1.7.8 多轮落地**（真替换原版条：按绝对饥饿画图标 +
     照原版分层补描边；精确文字读数 1.8.0 起只在调试 HUD 打开时画）
   - ~~M4-6 调试 HUD~~ → **1.8.0 落地**（左上角精确数据，默认关，面板按钮 / `/multibodydebug`）
   - ~~M4-7 面板快捷开关~~ → **1.8.0 落地**（死亡路线 / 受伤救场 / 调试 HUD 三个按钮，转命令）
   - M4-4 锁槽 UI：**tooltip 已在 1.7.4 隐藏**；灰罩未做（用户 1.7.8 明确「不用改成灰罩，现在不难看」→ **不做**）。
     实现思路：占位符本身就是屏障物品，客户端能直接看到——在背包界面渲染时判断槽内是屏障
     就盖一层灰，**不需要任何网络数据**。代价：创造模式真拿屏障时也会变灰（可接受）。
   - ~~M4-5 假人 advancement 屏蔽的客户端侧收尾~~ → 服务端 mixin 已完全屏蔽，**客户端无残留，无需做**
