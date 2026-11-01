# multibody · 多身 mod

> 工程记忆：规则 / 判准 / 当前状态只记这里。工作区级规则见上级 AGENTS.md 与根 AGENTS.md。
> - 设计全文（玩法 / 架构 / 里程碑定版）：[DESIGN.md](DESIGN.md)，**改玩法先读它**。
> - 逐版本改动记录与真因：[docs/internal/progress-log.md](docs/internal/progress-log.md)，**查"某一版为什么改"时读它**。
> - 验收清单（A–L 74 项）：[docs/internal/acceptance-1.8.4.md](docs/internal/acceptance-1.8.4.md)。
> - 面向 GitHub 访客的说明：[README.md](README.md)（**发布前检查它是否与实际一致**）。
>
> **写进展的规矩**：**结论（可复用的判准）写本文件「可复用的判准」一节，过程写 progress-log.md。**
> 两层都写会让本文件重新长回 84 KB、超出注入预算被截断。

## 目标（一句话）

把一个玩家拆成 x 具身体（假人），原版属性均分（cap 体系），定时/受击在分身间轮转操控；
死可选复活或阵亡留残渣。**纯服务端，原版客户端可玩。**

## 版本矩阵（2026-10-24 定）

| 项 | 值 | 依据 |
|---|---|---|
| 目标 MC | **26.3**（实例 `D:\.minecraft\versions\26.3-Fabric 0.19.5`） | mod-dev-env.md |
| Java | **25**（java-runtime-epsilon） | 同上 |
| Gradle | **9.7.0**（**已带 wrapper**，`./gradlew` 可独立构建） | 2026-11-01 补 |
| Loom | **1.18.2** + `noIntermediateMappings()` + stub tiny mappings | 同上，已实测 |
| Mappings | 无（26.1+ 原版未混淆，mojmap 名直写） | 同上 |
| Loader / Fabric API | 0.19.5 / 0.165.0+26.3 | 实例 mods |
| 依赖 | **仅 Fabric API**（command-api-v2 / lifecycle-events-v1），无 Carpet / Flashback | 设计 §0 |
| mixin | **M1 = 零 mixin**（mock 子类 + 每 tick 直调全绕开） | 本文件 |

### 版本号（2026-11-01 定）

```text
<base>[-<channel>.<build>]+<minecraft_version>
  1.9.0-dev.56+26.3      调试版：build = git 提交数，自动递增，**不手工 bump**
  1.9.0-beta.1+26.3      给外部测试：channel 改 beta
  1.9.0+26.3             正式发布：channel 改 release（无后缀）
```

- 旋钮在 `gradle.properties` 的 `mod_version_base` / `mod_version_channel`；**只有这两项要手工改**。
- 实测确认（用 `fabric-loader` 的 `SemanticVersion` 跑的）：预发布后缀合法，且 **预发布 < 正式版**
  （`1.9.0-alpha.1 < 1.9.0` 返回 true），所以依赖解析不会被这些后缀弄乱。
- **判准：开发版不占用"对外有意义"的版本号**。以前一天从 1.8.1 跳到 1.8.13，既是版本号通胀，
  也让外面的人分不清哪个是稳定版。

## 构建命令（同 flashback-ext 模式）

```bash
# 本机（有预置 gradle-home 缓存，最快）
export JAVA_HOME="C:/Users/lx/AppData/Roaming/.minecraft/runtime/java-runtime-epsilon"
export GRADLE_USER_HOME="E:/edesktop/Documents/dsh/scratch/gradle-home"
./gradlew build            # 或 scratch/gradle-9.7.0/bin/gradle build

# 别人 clone 下来：只需 ./gradlew build（wrapper 会自己下分发）
# 产物：build/libs/multibody-<version>+26.3.jar
```

⚠️ 首次构建要下 150 MB 分发。本机若卡在 `Timeout waiting for exclusive access to ...gradle-9.7.0-bin.zip`，
把分发包手动放到 `$GRADLE_USER_HOME/wrapper/dists/gradle-9.7.0-bin/<hash>/` 下即可。

## 调试协议（同 flashback-ext：AI 编译，用户拷 jar，AI 读日志）

1. AI 构建 → 用户拷 `build\libs\multibody-*.jar` 进 26.3 实例 mods → 启动游戏进世界
2. 用户报告现象；**AI 直接读 `D:\.minecraft\versions\26.3-Fabric 0.19.5\logs\latest.log`**
   （沙箱外只读）定位崩溃 / mixin 失败
3. 版本号自动取 git 提交数，**不用手工 bump**（见「版本号」一节）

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

## 可复用的判准（踩出来的，改代码前先扫一遍）

> 每条都是**真实 bug 换来的**，括号里是首次踩到的版本。详细过程见 `docs/internal/progress-log.md`。

### 时序：谁先跑

- **tick 末尾是一个队列，不是一个时间点**（1.8.8）：救场换身（`pendingPull`）与假人物理
  （`FakePlayerManager::tick → handler.tick → doTick → travel`）**都在 `END_SERVER_TICK`**，
  谁注册得早谁先跑。凡「延迟到 tick 末尾执行」的逻辑，都要确认它排在被延迟对象的物理更新之前还是之后。
- **假人不在 `ServerConnectionListener` 里，但它在 `PlayerList` 里**（1.8.12）：
  `MinecraftServer.tickChildren` 每 tick 都替它跑 `connection.tick()`（→ `doTick` → `travel`）。
  `FakePlayerManager::tick` 那次"手动驱动"只是**重复驱动**，不是唯一驱动源。
  → 推论：**击退/惯性这类瞬时速度会被 travel 积分成位移**，等到"稍后"再读就只剩残值。
- **近战 vs 投射物的击退时机不同**（1.8.12）：近战在处理攻击包时写入（早于 `PlayerList.tick`）→ 被 travel 吃掉；
  弓的命中在关卡 tick 里的箭更新（晚于 `PlayerList.tick`）→ 速度还在。
  **"某类攻击正常、某类不正常"往往是同一个时序差在两条路径上的表现，不是两个 bug。**

### 值的生命周期：什么时候读，读到的是不是你要的

- **跨步骤用它之前先快照**（1.8.11）：函数中途若调用了会改动 X 的操作，就别在它之后读 X。
- **"换身继承速度"不能读"当时的速度"**（1.8.12）：那个速度可能已被物理跑掉，
  要读"**事件发生那一刻记下来的**速度"（`MultibodyKnockback`，在 `LivingEntity.knockback` TAIL 存档）。
- **位置同步与速度同步若分两条包，后发的永远可能被前一条的清零覆盖**（1.8.9）：
  `teleport(x,y,z,yaw,pitch)` 内部构造 `new PositionMoveRotation(pos, **Vec3.ZERO**, yaw, pitch)`。
  **凡是"换位置"的 API，先 `javap -c` 看它构造的 deltaMovement 是不是 `Vec3.ZERO`。**
- **"从有到无" vs "从强到弱"**（1.8.9）：前者是**值被覆盖**，后者是**逻辑没生效**。症状描述决定搜索方向。
- **一个"行为没生效"可能是多条独立时序链同时有问题**（1.8.4→1.8.12）：
  修好一条不会让现象消失，只会让它**变个形态**（"完全没有" → "偏小" → "某类攻击不对"）。
  **「现象变了但没修好」不是失败信号，是又排除了一条**——顺着变化方向走能收敛。

### 钳制与判据

- **钳制一个值 = 钳制它所在的所有判据**（1.7.5）：钳了 `foodLevel` 不改 `needsFood()` 里写死的 20，
  判据就永远满足。排查顺序是先找所有**写这个数的常量**，再逐个问"cap 变小后它还成立吗"。
- **钳制一个值，先枚举它的全部写入路径**（1.7.4）：字段直写 / setter / 读档 / 命令 / 每 tick 的再生逻辑，
  只 hook 一条漏斗必然漏（和平模式 `tickRegeneration` 绕过 `FoodData.add`）。
- **把多个条件 OR 成一个布尔再用，先问它们的"后果"是否相同**（1.8.6）：
  「重置计数器」与「消费计数器」是两种语义，混一起必然错（`onGround || isInWater` 的坠落伤害）。
- **均分不能让总量变少**（1.2.3）：离散资源（格数）必须摊余数，浮点资源才可以无脑除。

### 渲染与 UI

- **照抄原版渲染 = 照抄它的分层顺序**（1.7.8）：先画 `food_empty` 打底、再盖彩色图标，不只是坐标与贴图。
- **"画多少个"与"怎么画"是两件事**（1.7.7）：原版 10 格是绑定 cap=20 的常量，cap 变小要重算个数。
- **客户端排版一律从 `font.width` / 容器宽度反推**（1.7.2）：不写死像素常量，GUI scale 改的是逻辑分辨率。
- **位置/尺寸混在一起的多参 API，先 `javap -c` 看它内部调 `setSize` 还是 `setPosition`**（1.8.3）：
  `setRectangle` 是 **(w,h,x,y)** 不是 (x,y,w,h)。能分开写就分开写。
- **`String.format` 的格式串是编译期不校验的契约**（1.8.5）：改字段类型它不报错，
  只在运行到那一行把游戏炸掉（`%.2f` 吃 int → 渲染线程崩）。
- **`Screen.extractRenderState` 里不画背景**（1.7.3）：外层已经调过，再调一次 = "Can only blur once per frame"。
- **"异步数据决定布局"的界面必须有可重入排版函数**（1.7.3）：状态到货后卡片变高，按钮不重摆会飘出去。
- **连续调节类 UI，调节过程只允许改预览**（1.8.2）：有副作用的操作放在"确定"时。
- **快照每个字段必须来自「它被写入的那个源」**（1.8.1）：写入源 ≠ 读取源，内容去重就会判成没变化。
- **只要存在"只在某条件下推"的同步，就要问"条件不再成立时客户端怎么办"**（1.7.6）。
- 🔴 **`AbstractWidget.mouseClicked` 只看 `isActive()`，不看 `visible`**（1.9.0，javap 实证）：
  想「隐藏一整组控件」必须**连 active 一起关**，只设 visible 的话看不见的按钮照样能点——
  症状是「点空白处乱改设置」，比崩溃难查得多。
  **推论：分页签的界面里，`applyTabVisibility()` 必须放在 `onState()` 最后**，
  否则前面的状态计算会把 active 重新打开。
- **原版没有通用对话框组件**（1.9.0）：二次确认单开一屏（`ConfirmResetScreen`）比自己画弹层省事，
  而且天然拿到 ESC = 取消。别在 `extractRenderState` 里手搓 modal。

### 配置语义

- **config 只管「新会话开始时用什么」，实际生效的值一律在会话/存档里**（1.8.13）：
  同一个 config 文件里混两种语义（"默认值" vs "直接生效"）会让人无法在 UI 上如实标注，
  也会让「改配置 + 重新摊分」出现一半新一半旧的混合状态。
  **判准：凡是影响运行结果的配置项，都要在会话开始时快照一份，之后只读快照。**
- **快照加了字段，恢复路径必须对账**（1.8.13，与 1.6.1 同源）：老快照没有新字段 →
  按当前 config 补，不是静默跳过。

### 持久化与恢复

- **凡「会跨挂起 / 重启 / 加载恢复」的状态对象，每个字段都要在恢复路径里显式读回**（1.3.0）：
  漏一个就被构造器默认值静默覆盖。默认值只允许有**一个出处**（配置文件/存档）。
- **把 X 从实体降级成数据时，凡是"遍历实体求和/搬运"的代码都要重新点一遍**（1.8.4）。
- **会话级状态必须在恢复路径上对账**（1.6.1）：老快照没有这个字段会怎样？答案是按当前 config 对账，不是静默跳过。
- **任何「读不到就新建」的路径都要显式给合法出生位**（1.8.6）：别吃实体构造器的 (0,0,0) 默认值。
- **原版每次加载玩家数据都会强写移速 base**（1.1.6）：`Player.readAdditionalSaveData` 里
  `setBaseValue(abilities.getWalkingSpeed())`，`.dat` 存了也白存 → 自己存一份、load 后重写。

### 顺序与线程

- **`PlayerList.remove(player)` 内部会先 `save(player)`**（1.1.4）：假人存盘豁免靠 `FAKE_UUIDS`，
  所以 `removeOne` 必须**等 remove 返回之后**才摘 UUID；提前摘 = 豁免失效。
- **`ServerPlayConnectionEvents.DISCONNECT` 跑在 Netty IO 线程**（1.1.4）：动世界前先 `server.execute(...)`。
- **给假人喂移动包后，服务端速度状态必须当场消费**（0.7.1）：它是"客户端权威"模型的残留。
- **静态 final 的依赖顺序 = 声明顺序**（0.6.0）：被工厂方法引用的常量必须声明在前。
- **mixin 声明的包里只能放 @Mixin 类**（0.4.0）：支持接口一律放 `dev.lx.multibody.mixinext`。

### 排查方法

- **卡到第三轮就停止读代码推理，改埋探针 + 让用户按对照跑**（1.8.10）：
  一次性打印关键入参与前后值，比继续猜快一个数量级。
- **用户给的「对照组」比「再试一次」值钱得多**（1.8.8）：「救场为关时击退正常」一句
  就把搜索空间砍掉一半。遇到「某功能在某些条件下正常」，**先问清那几个条件**。
- **优先找「多个症状共同的开关」**（1.8.7）：用户报的"击退不生效 + 切不了身"，
  实际开关在同一处（切不了身 → 换身继承击退那条路径根本没跑）。

## 当前状态与方向（2026-11-01）

- **基础功能全部验收通过**：`docs/internal/acceptance-1.8.4.md` 的 A–L 共 74 项全过
  （中途修了 C6 幽灵屏障 / D5 击退 / K2 面板命令 / K8-K9 崩溃 四处）。
- **最终版 `1.8.12+26.3`**，已装进实例 `D:\.minecraft\versions\26.3-Fabric 0.19.5`；
  `1.8.13` 起做 config 语义统一（见下）与面板改版。
- **下一步方向（用户 2026-11-01 定）**：基础功能已完整，后续主要往
  **控制面板 / 显示逻辑等易用性方向**走，不再新增大功能。
- **预期改动落点**：`client/PanelScreen`（面板布局与信息层级）、`client/CountScreen`、
  `client/DebugHudElement`、`client/HungerBarElement` + `HungerReadoutElement`（HUD）、
  `net/MultibodyNetworking`（快照字段）。
- **临时诊断代码已清**：1.8.10 的 `MixinKnockbackDiag` 与 `SWAP-DIAG` 日志均已删除。
