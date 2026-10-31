# multibody · AGENTS.md 变更日志

> 格式见全局 `~/.dsh/AGENTS.md`「多会话协作铁律」第 2 条：只写「为什么改 + 上下文影响」，
> 不抄「改了什么」（git diff 是权威）。**先写本文件，再改 AGENTS.md。**

## 2026-11-01 · 1.8.0 调试 HUD + 面板开关按钮

- **为什么**：
  ①用户要求「给 mod 提供一个 debug 模式，用于看精确的数据之类的，不是原版」——原版 F3 看不到
  均分后的属性基值、饥饿上限、容量、游标，排查时只能翻存档。
  ②用户要求「现在的显示没问题了，可以把饥饿的额外 HUD 显示关掉（或者留着，但做成 debug 模式才打开）」。
  ③用户要求「要加快捷操作的话加载面板里最方便」——常用开关一律做成面板按钮。
- **上下文影响**：
  ①**调试信息与玩法 HUD 是两类东西**：前者常驻会污染视野（1.7.x 的饥饿文字读数正是如此），
  正确形态是「默认关 + 一个开关 + 记住选择」。开关存**客户端** config
  （`config/multibody-client.json`），不进服务端 config——它是纯客户端显示偏好。
  ②**快照里带精确量比另开通道便宜**：这些值本来就每 tick 在服务端可读，塞进同一份
  `StatePayload` 只是 record 大几字节；而**内容去重**让稳态流量不变。
  `SessionDebug` 里放的是**启用前基值**——它是均分的分母，没有它就无法判断
  「当前值是不是被保底表抬过」，也就无法判断均分是否正常。
  ③**面板按钮 = 命令的快捷方式，不是第二套语义**：开关按钮统一转
  `performPrefixedCommand`，与命令永不漂移（沿用 1.7.0 的 enable/disable 做法）。
  按钮文案自带当前值（"死亡：复活"），面板上不必再去别处找状态。


## 2026-11-01 · 1.7.8 饥饿条补回描边层 + 每 tick 推送（带内容去重）

- **为什么**：
  ①用户指出「有那个框会好看一点，原版的是有的，在下层」——原版 `Hud.extractFood` 是
  **先画 `food_empty` 打底、再在上面盖彩色图标**（字节码：先 `blitSprite(empty)`，
  再条件 `blitSprite(full|half)`）。1.7.7 我只画了彩色那层，所以丢了描边。
  ②用户要求 HUD 跟手：「每 tick 更新应该都行吧？原版状态更新也接近实时」。
- **上下文影响**：
  ①**照抄原版渲染 = 照抄它的分层顺序**，不只是坐标和贴图。"先底后盖"是这类图标 HUD 的通用结构，
  少画底层会让整条发飘。
  ②**每 tick 推送是可行的**，但必须配**内容去重**（record 的 `equals` 比较整份快照）：
  空闲时一个字节都不发，动起来才发。原版血/饥饿同步本身也是每 tick 的
  （`ClientboundSetHealthPacket`），几十字节完全可忽略。
  ③**缓存要随玩家离开清掉**：`ServerPlayConnectionEvents.DISCONNECT` 里 `forget(uuid)`，
  否则 UUID 复用时会误判"内容没变"而不发第一包。
- **顺带确认**：用户反馈"饥饿不消耗"是**错觉**——给 Hunger 效果 10 秒时饱和度还没耗完，
  给 100 秒就正常掉了。饱和度先于 foodLevel 消耗，短时测试看不出来。


## 2026-11-01 · 1.7.7 饥饿条画满 10 格是错的 + HUD 更新迟滞

- **为什么**：
  ①用户截图：cap=4 的身体显示「2 格满 + 8 格空」，看上去像只剩 20% 饥饿。
  根因 = 我照抄原版**画满 10 格**（原版 10 格对应 cap=20 的 2 点/格）。分身后 cap 变小，
  但「不存在的容量」仍被画成空图标。修 = **图标个数 = ceil(cap/2)**，最多 10。
  ②HUD 数值更新迟滞——服务端原本每 20 tick（1 秒）推一次。改成每 5 tick（0.25 秒）。
- **上下文影响**：
  ①**照抄原版渲染时，"画多少个"和"怎么画"是两件事**。原版的 10 格是**绑定 cap=20** 的常量，
  cap 变了就必须一起改，否则空图标会被读成"饥饿见底"。
  ②**HUD 刷新的时间尺度要按人的感知定**：饥饿条是"吃一口立刻要看到"的元素，1 秒太钝；
  0.25 秒（4 次/秒）肉眼无迟滞，包只有几十字节，代价可忽略。
  ③推送的**范围**与**频率**是两个独立决策：范围从"有会话"放宽到"所有玩家"是因为要覆盖
  reset 后的失效；频率提高是因为 HUD 要跟手。两件事都别用同一个理由糊过去。


## 2026-11-01 · 1.7.6 原版值仍显示「饥饿 3/3」+ 真替换原版饥饿条

- **为什么**：
  ①用户 reset 回原版值后，HUD 仍显示旧的「饥饿 3/3」——因为服务端**只给「有会话的玩家」推状态**，
  reset / disable 之后会话没了，客户端就永远停在最后一份快照上。修 = **给所有玩家每秒推**
  （原版客户端 `canSend=false` 自动跳过，常态只是一次空检查）。
  ②用户明确要求**改原版饥饿条的渲染**。1.7.4 我只在旁边加了文字，图标仍是「百分比」，
  cap=2 时一根鸡腿 = 0.1 点真实饥饿，视觉上完全失真。1.7.6 改成 `replaceElement`，
  **自己按绝对饥饿画图标**（1 鸡腿 = 2 点，与原版同刻度）。
- **上下文影响**：
  ①**"客户端缓存"必须有失效路径**：只要存在"只在某条件下推"的同步，就要问
  「条件不再成立时客户端怎么办」。这里的答案是**无条件推**——代价可忽略，逻辑最简单。
  ②**替换原版 HUD 元素是可行的**，关键是照抄它的坐标与贴图：
  饥饿条 x 从 `guiWidth/2 + 91` 起、每格往左 8px、每格 9×9、y = `guiHeight - 39`，
  贴图 `minecraft:hud/food_full|food_half|food_empty`（Hunger 效果另有 `_hunger` 三张），
  pipeline 用 `RenderPipelines.GUI_TEXTURED`。**这些数值全部来自 `javap -c Hud.extractFood`**。
  ③`replaceElement` 的回调拿得到**原版元素实例**（`Function<HudElement, HudElement>`），
  所以可以"有条件地转发给原版"——cap≥20 / 无会话时一字不改地交还，避免自己重画带来的行为差异。
  ④图标只能表达半格精度，所以文字读数**保留**（拆成 `HungerReadoutElement` 单独挂）。


## 2026-11-01 · 1.7.5 enable 8 时「可以无限进食但不涨饥饿」

- **为什么**：1.7.4 把饥饿值钳到 cap（8 份时 cap=2）之后，`FoodData.needsFood()` 里
  **写死的 `foodLevel < 20`** 就永远为 true → 玩家能一直吃，而吃进去的量立刻被钳回 2
  （用户实测：enable 8 可以无限进食、饥饿值不动）。这是钳制的**第二个连带面**：
  钳了值，就得把「以该值为判据」的所有阈值一起改，否则判据永远不满足。
- **上下文影响**：
  ①**钳制一个值 = 钳制它所在的所有判据**。这次两处：`needsFood()`（能否进食，常量 20）
  与 `hasEnoughFood()`（疾跑门槛，常量 6.0 = 30%）。前者改成 cap，后者改成 cap×0.3。
  ②**"改一个数"的排查顺序**：先找所有**写这个数的常量**（`javap -c` 里 `bipush 20` /
  `ldc 6.0f` 之类），再逐个问"这个阈值在 cap 变小后还成立吗"。
  ③症状学：**"能操作但没效果"** 往往是"前置判据通过、实际写入被钳"——两个地方用了不同的基准值。


## 2026-11-01 · 1.7.4 饥饿钳制漏了 setter 路径 + M4-3/M4-4

- **为什么**：用户截图显示面板里三行都是「饥饿 20/2」——**实际饥饿值远超该身体的上限**。
  追下去发现 `FoodData.add`（我原来唯一 hook 的钳制点）是**直接写字段**的，
  而原版另有 `setFoodLevel` 的调用点：最典型的是**和平模式的
  `ServerPlayer.tickRegeneration()` 每 10 tick `setFoodLevel(food+1)`**——
  和平下饥饿会一点点涨回 20，完全绕过我的钳制（用户观察"一步一步涨上去"正好对上）。
- **上下文影响**：
  ①**"钳制某个值"必须枚举它的全部写入路径再选注入点**。只 hook 一条漏斗（`add`）是典型漏法：
  字段可能被直接写、被 setter 写、被读档写、被命令写。这次漏的就是 setter。
  ②顺带补了 `setSaturation` 的钳制（饱和度不得超过 foodLevel 也不得超 cap）。
  ③**同步值是"比例"这件事有副作用**：服务端发的是 `floor(绝对量/cap×20)`，于是原版 HUD
  的鸡腿按百分比画——cap 只有 2 时一根鸡腿 = 0.1 点真实饥饿，看着"掉得极快"且读不出绝对值。
  M4-3 的做法是**不动原版条**（图标/抖动都归原版），只在旁边补一行「饥饿 3/10」+ 份数。
  ④**别用 `HudElementRegistry.replaceElement` 做"补充信息"**：那是整个替换，原版图标会消失。
  补信息一律用 `attachElementAfter(VanillaHudElements.FOOD_BAR, ...)`。
  ⑤M4-4 锁槽 tooltip：26.3 用 `DataComponents.TOOLTIP_DISPLAY`（`TooltipDisplay(hideTooltip=true, ...)`），
  旧的 `HIDE_TOOLTIP` 已不存在——占位符屏障不再弹"屏障"说明。
  ⑥服务端现在**每秒推一次**状态给有会话的玩家（`tickCount % 20`），HUD 与面板都靠它刷新；
  没会话 / 原版客户端 `canSend=false`，常态零开销。


## 2026-11-01 · 1.7.3 验收通过

- **为什么**：用户截图确认面板排版正常（三按钮等分、无重叠、卡片居中），并重新验证了一遍功能。
- **上下文影响**：M4 第一波（客户端入口 / 网络通道 / 控制面板）至此闭环。
  剩下 M4-4 锁槽 UI 与 M4-3 血条细化都是**纯视觉增强**，不影响玩法正确性，
  可以按需再做。


## 2026-11-01 · 1.7.3 面板：按钮重叠 + 开面板就崩

- **为什么**（两个独立 bug，用户两次实测分别暴露）：
  ①**按钮互相压住**——不是文字被截断（我上一版判断错了）。三个按钮分别摆在
  `cx-96-4` / `cx-48` / `cx+4`、宽都是 96：第一个右边界 `cx-4` 压进第二个左边界 `cx-48`，
  后画的把前面的盖掉，视觉上就成了「开启多」「切到下」。修 = 从左边界累加 `(bw+gap)*i`，
  且**卡片与按钮共用同一份 `geometry()`**。
  ②**打开面板直接崩**：`Can only blur once per frame`。我在 `extractRenderState` 里调了
  `extractBackground(...)`，而外层 `extractRenderStateWithTooltipAndSubtitles` **已经调过一次**
  （字节码实证：`nextStratum → extractBackground → nextStratum → extractRenderState`）。
  修 = 删掉自己那次，压暗交给原版。
- **上下文影响**：
  ①**`Screen.extractRenderState` 里绝不能再画背景**——外层已经画了。26.3 的背景是
  "blur once per frame" 的硬约束，重复调用是**崩溃**而不是叠加。
  ②**widget 坐标必须在「内容尺寸确定之后」算**：`init()` 跑的时候服务端状态往往还没到
  （空态卡片矮），状态到货后卡片变高、按钮却停在旧位置会飘出卡片。修 = 抽出 `layoutWidgets()`，
  `init()` 与 `onState()` 都调它。**凡"异步数据决定布局"的界面，都要有这样一个可重入的排版函数。**
  ③排查 UI 问题时，**先量坐标再猜文字**：这次我按"文字宽度不够"改了一轮，白改。
  重叠类 bug 的正确判据是「A 的右边界 vs B 的左边界」，不是 `font.width`。


## 2026-10-31 · 1.7.2 面板排版：按钮文字被截断

- **为什么**：用户截图显示按钮只剩「开启多」「切到下」——不是 GUI scale 没适配，
  是**我把按钮宽度写死 96px、而中文文案比它长**，原版按钮不会自动换行只会裁。
  顺带：首版把整屏填满 0x80000000 的纯黑，压暗得太狠、也没跟原版风格一致。
- **上下文影响**：
  ①**客户端排版一律「从文字宽度/容器宽度反推」，不要写死像素常量**——`font.width(text)`
  是唯一可靠依据；卡片宽度 → 内宽 → 三等分按钮宽 → 文字放不下就截断加省略号（`trim()`）。
  这条与 GUI scale 无关：GUI scale 改的是**逻辑分辨率**，我们拿到的 width/height 已经是缩放后的
  逻辑坐标，写死常量在任何 scale 下都会错，只是错法不同。
  ②**压暗用原版 `extractBackground(...)`**，不要自己 `fill` 满屏黑——原版会按设置处理
  模糊/暗度，自绘会显得又黑又廉价，而且不吃"减少动态效果"之类的无障碍设置。
  ③面板高度现在按**内容行数**算（份数越多卡片越高），不再是固定值——加内容时记得同步改 `contentH`。


## 2026-10-31 · 1.7.1 首测启动炸：payload id 用了 `createType("multibody:state")`

- **为什么**：`CustomPacketPayload.createType(String)` 收的是 **path**，内部走
  `Identifier.withDefaultNamespace(path)` → 拼成 `minecraft:multibody:state`，冒号是非法字符，
  类静态初始化直接抛 `IdentifierException` → `ExceptionInInitializerError` → **整个 main entrypoint 失败、游戏启动即崩**。
  修 = 自己拼 `new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath("multibody","state"))`。
- **上下文影响**：
  ①**`createType` 的签名看着像收完整 id，实际只收 path**——凡遇到「把 `ns:path` 字符串塞进
  `Identifier` 家族 API」的地方，先确认对方要的是 path 还是完整 id；26.x 里这类方法名歧义不止一处。
  ②**静态初始化里的错误会把 entrypoint 整段带崩**：报错栈看起来指向 `MultibodyServerNet.register`，
  真凶却在 `MultibodyNetworking$StatePayload.<clinit>`。看到 `ExceptionInInitializerError` 要顺着
  `Caused by` 往下找**第一个不是 loader 的帧**。
  ③这类错误**编译期完全不报**（字符串是运行时才校验），所以「构建成功」不等于「能启动」——
  新增 payload / 注册表键这类字符串常量时，要专门想到"它什么时候被校验"。


## 2026-10-31 · 1.7.0 M4 第一波：客户端 companion = **控制面板**，不是 HUD

- **为什么**：用户纠正了 M4 的形态——「HUD？啊，可能是我之前描述的问题，其实想要的是控制面板，
  用快捷键/命令触发就行」。所以不做常驻 HUD，做成**按需弹出的面板**：快捷键（默认 M）+ 客户端命令
  `/multibodypanel` 两条入口，面板里看全所有身体并直接点按钮发动作。
- **上下文影响**：
  ①**26.3 的 GUI 是"抽取渲染状态"模型**：`Screen.extractRenderState(GuiGraphicsExtractor,int,int,float)`，
  没有旧的 `render(GuiGraphics,...)`，也没有 `GuiGraphics` 这个类（`javap` 直接找不到）。
  绘制 API 在 `GuiGraphicsExtractor`：`fill / text / centeredText / blit / blitSprite`。
  **以后写任何客户端界面，先 javap 这个类**，照旧版记忆写必然编译不过。
  ②**屏幕容器也换了**：`Minecraft` 上没有 `screen`/`setScreen` 字段与方法，改用
  `client.gui.screen()` 读、`client.gui.setScreen(s)` 写（`Minecraft.setScreenAndShow` 也在，
  但它有额外副作用，面板用 `gui.setScreen` 最稳）。
  ③**HUD 侧的 Fabric API 也换代了**：`HudRenderCallback` 已不存在，现在是
  `HudElementRegistry` + `HudElement.extractRenderState`（这次没用到，但记下来）。
  ④**面板动作一律走命令实现**（`performPrefixedCommand("multibody enable N")`），
  不另写一套逻辑——否则「enable = 回收→重新摊分」这种语义迟早和命令漂移。
  ⑤**网络回调不在主线程**（和 DISCONNECT 同一个坑）：收到动作先 `context.server().execute(...)`。
  ⑥两个 payload 类必须放**通用侧**（`net/` 包，不在 `client/`）——PayloadTypeRegistry 在
  `onInitialize` 注册，专用服务端也要能加载；只有真正碰客户端类的代码才进 client entrypoint。


## 2026-10-31 · 1.6.1 验收通过（用户实测 /attribute ... base get = 0.5 = 1/2）

- **为什么**：用户一度以为「攻击伤害不是 1/6」，游戏内 `/attribute ... base get` 得 0.5 —— 因为
  当时的会话是 **enable 2**（日志 `session restored: bodies=2`），1/2 = 0.5 正确；1/6 是更早
  那次 6 具身体会话的印象。**不是 bug，是份数不同**。
- **上下文影响**：①排查"数值不对"时，**先确认当时的身体数**（`/multibody status` 或日志的
  `bodies=N`），再谈均分对不对——份数是分母，记错分母会让一切看起来都错。
  ②`splitBases` 里 `attack_damage` 存成 `0.9999999999999999` 是正常的 double 表示
  （原版默认 1.0 经一次读写），**不是精度 bug**，不要为它加舍入。


## 2026-10-31 · 1.6.1 属性池在「恢复挂起会话」这条路上没生效

- **为什么**：用户实测「全对，不过一开始 attack_damage 好像溢出了，后面正常了」。
  根因不是溢出，是**没摊**：`preAttrs` 只在 `applySplitPool`（split/enable 那一刻）里填，
  而恢复挂起会话走的是 `restored()` —— 它读 `splitBases`，但**老快照里根本没有这个字段**
  （1.5.1 时代写的），于是 preAttrs 空 → 池里的属性完全不参与均分，玩家看到的还是满值。
  用户"重新 enable 一次就正常"，正是因为那条路走了 `applySplitPool`。
- **上下文影响**：
  ①**这是「会话级状态在恢复路径上必须对账」的第三个实例**（前两个：revive/damagePull 没读回、
  移速 base 被原版覆盖）。凡"只在某一条入口写入、恢复时只读快照"的状态，都要问一句：
  老快照没有这个字段时会发生什么？答案应该是**按当前 config 重新对账**，而不是静默跳过。
  ②对账规则刻意不对称：**config 新增 → 补进 pre 并当场摊分；config 删除 → 保留不动**。
  后者因为值已经摊在各身体 .dat 里了，删掉 pre 就等于合并时没有封顶依据、永久缩水。
  ③`pre <= 0` / 非有限的属性直接跳过并 warn：属性 id 写错会解析成 null（已有 warn），
  但"解析成功而基值异常"是新的一类静默失败，得当场拦住。


## 2026-10-31 · 1.6.0 待办 6 + 8 一起做（split_attributes 属性池 + 四个边界开关）

- **为什么**：这两件事改的是同一层「均分范围」与「假人行为边界」，拆成两轮会把 config 键、
  session 字段、快照字段各改两遍，合并做省一轮实测（用户直接问「6 和 8 要不一起做」）。
- **上下文影响**：
  ①**属性池的启用前基值必须跟快照走**（`multibody-sessions.json` 的 `splitBases`）。
  四项基础 cap 早就有 `preMaxHealth/preSpeed/...`，属性池是同一性质的东西——
  少了它，「挂起 → 恢复 → disable」的合并就没有封顶依据，属性会越合越多。
  凡新增「参与均分的资源」，都要同时问三句：存在哪、怎么随灵魂走、快照里有没有。
  ②属性池里的属性**不吃 `attribute_floors`**：保底表只有四项基础 cap 的语义（防软锁），
  给攻击力/跳跃也套保底等于把「更狠」直接抹平。DESIGN §3 里这句话现在有代码对应。
  ③`sleep_skip_night` 的实现踩到 26.3 的**日夜系统重构**：`Level.setDayTime` 已经不存在，
  时间是 `ServerClockManager` + `WorldClocks.OVERWORLD` + `ClockTimeMarkers` 的标记制。
  以后凡是「改时间 / 读时间」的活，一律先 javap 这三个类，别照抄旧版记忆。
  ④`show_in_tab=false` 不只是「不发 PlayerInfo」：摘掉 PlayerInfo 时部分客户端会连玩家实体一起
  丢掉，所以同时补发一次 `ClientboundAddEntityPacket`，让身体仍在（退化为默认皮肤）。
  **皮肤依赖 PlayerInfo 这条事实仍然成立**——关掉 tab 就必然没有正版皮肤，这是取舍不是 bug。
  ⑤`idle_hunger=false` 的实现是「每 tick 补满」而不是「跳过 foodData.tick」：
  后者要 mixin 进原版 tick，且会让饥饿同步包停在旧值；补满对原版完全无侵入。


## 2026-10-28 · 1.3.1 换身后的护甲/副手不再蒸发；`enable` 并入 `count`

- **为什么**：①`swapPlayerState` 是对调 **41 格**（主栏 + 盔甲 + 副手），所以「你在某具分身上穿过的
  护甲 / 副手」确实躺在它的盔甲槽里；而 `mergeBack` 只收 0..35，`PlayerList.remove` 又**不丢包**——
  那几格就是当场蒸发（用户实测：switch 之后 disable，物品会少）。
  ②`count` 已经能覆盖「没会话时开起来 / 有会话时改份数」两种情况，`enable` 成了纯冗余入口。
- **上下文影响**：①凡「把一具身体的物品交还另一具」的路径，都要想清楚**41 格还是 36 格**——
  主栏是分份资源，盔甲/副手是随身资源，回收时必须一并收，否则静默丢。
  ②`enable` 现在是 `count` 的别名（存在会话时不再报错，而是改份数），文档与提示语同步；
  给 `count` 加新参数时要记得 `enable` 会跟着变。


- **为什么**：DESIGN §5 把「受伤救场」定为玩法 1，但一直是写死常开、无从关闭——玩家想安安稳稳按计时器轮转时没法选。
  开关与 interval / revive 同待遇（随时可写、无会话则存档、enable 时读回）。
- **上下文影响**：①修掉一个**顺带发现的旧 bug**——恢复挂起会话时没把 `revive` 读回 session，
  于是 session 用默认值 true，下一次挂起就把玩家选的 off 覆盖掉。现在 restore 会读回 revive 与 damagePull，
  **以后给会话加任何「开关型」字段，都要同时补 restore 的读取**，否则会被默认值抹掉。
  ②救场抑制窗口写死 4s（`PULL_COOLDOWN_TICKS=80`），那是待办 4「config/multibody.json」的
  `damage_pull_suppress_sec`，本轮没动。


- **为什么**：之前每具身体容量 = owner/n（double，usable=floor），36/8 = 4.5 → 每具 4 格 = 32，
  **凭空少 4 格**；背包塞满时 `/multibody enable 8` 当场把物品吐到地上（用户实测爆仓）。
  修 = 容量按 `floor(总/n)` 摊、**余数逐具补 1 格**（前 rem 具有多一格），小数尾巴挂第 0 具，
  使 Σ 恰好等于 owner 总量；mergeBack 求和因此能原样还回（36.5 也回 36.5）。
- **上下文影响**：①身体之间容量**不再完全相等**（差 ±1 格）——凡假设「每具可行格数相同」的代码/文案都要复核；
  ②这是「均分不能改变总量」原则在离散资源（格数）上的落法，后续给饥饿上限 / 属性分配做余数时照此办理。


- **为什么**：两处都是**占位符与回收顺序**的坑，且都会让玩家丢东西，必须记住：
  ①`mergeBack` 搬物品时真身还保持分份时的锁位（屏障占格）→ `placeItemBackInInventory`
  找不到空格，物品全部掉脚下。用户实测「物品总数没超也会爆仓」。修 = 先按新容量 `enforce(self)`
  腾出可用格，再把假人物品搬过来；同时**跳过占位符**（占位符是假物品，不能当物品搬）。
  ②`count 1` 先把物品收进 carry 再回收，但 n=1 分支不进 split → carry 随局部变量消失（物品全没）。
  修 = n=1 与异常兜底都调 `restoreCarry` 放回背包。
- **上下文影响**：凡「把物品从 A 搬到 B」的路径，都要先确保 B 的**锁定区已经按目标容量梳理过**，
  并且跳过占位符；凡「先把物品腾出来再决定怎么发」的路径，**每条 return 分支都必须负责发放**。


- **为什么**：1.2.0 实测 count 后物品会零星丢失/错位——因为 count 复用 mergeBack，物品先被塞进
  一个临时合并的大背包，装不下的当场掉地上、随后又被自动拾取，多了一道溢出/回捡的中间态。
  这条也是**以后改 split/merge 的通用约束**：凡「先合并再重分」的路径，物品都该先收进 carry 再发，
  不要让它们经过真实背包。
- **上下文影响**：①`MultibodySession.split()` 现在委托给 `splitWith(carry)`，新命令/新路径要用带 carry 的版本；
  ②`redistributeItems` 起手会把**占位符也清掉**（原来会被当物品收集），占位符统一由 `enforce` 重新铺；
  ③`mergeBack` 本身的溢出行为没变（disable 仍走它），只是 count 前已把物品腾空。


- **为什么**：待办 2 空着时，改份数只能 `disable` + `enable`，中间那步会把「启用前基值」写成原版默认、
  周期与死亡路线也要重新设一遍。count 是设计 §8 本来就有的一条，补上才不别扭。
- **上下文影响**：①count 必须走**旧会话的 mergeBack**（它握着启用前基值做封顶），不能先重建会话，
  否则合并上限会变成当前分份值 → 一合并就缩水；顺序在命令实现里写死了，别调换。
  ②`enable` 的生存/冒险门槛抽成了 `ensureSurvival`，两条命令共用——加新命令时记得也过这道门。
  ③无会话时 count 等价于 enable（照样一把开到 n 身），n=1 等价于关闭。


- **为什么**：1.1.5 实测「重进世界后移速回到原版默认」，用户先确认是**原版行为**、不是新 bug：
  `Player.readAdditionalSaveData` 每次加载玩家数据都无条件
  `getAttribute(MOVEMENT_SPEED).setBaseValue(abilities.getWalkingSpeed())`（Player.java:633），
  所以**移速 base 根本不会被 playerdata 还原**，任何改过移速的 mod / 命令都躲不掉。
  这条必须进 AGENTS：以后谁再改移速 cap，不知道这条就会以为自己的存档逻辑写错了。
- **上下文影响**：①四项属性基值的权威副本从「各身体 .dat」改为 `multibody-sessions.json`
  （.dat 只作兜底），restore 在 `setGameMode` 之后统一重写，顺序不能提前；
  ②1.1.5 写的旧快照没有这四个字段 → 读不到就跳过重写（向后兼容），表现为那一次恢复仍在原版速度。


- **为什么**：§9 一直是「下线/关服 = 自动 disable」的保守语义，玩家每次开游戏都得重开多身；
  现在改成真挂起。这条改动**改变了关闭路径的语义**（不再 mergeBack），后续任何会话看到
  「关服会把份额合并回去」的旧描述都必须当过期信息处理——所以先在这里说清。
- **上下文影响**：①`MultibodySessions.remove()` 只剩 `/multibody disable` 一个调用者，
  下线/关服走 `suspend()`；②假人 playerdata 默认仍不落盘，唯一例外是挂起那一下
  （`SAVE_ALLOWED`）——排查「playerdata 里为什么多了假人 .dat」时先想到它；
  ③待复活槽在挂起时会被物质化成假人（已知简化），不要当成 bug 报。

## 2026-10-28 · 1.1.4 落条目 + 两条线程/顺序铁律进「运行期排查事实」

- **为什么**：1.1.3 实测暴露的 `FileAlreadyExistsException` 刷屏虽已修，但它属于「以后写假人相关代码
  时必须先知道的源码事实」，不是一次性进展。尤其 `removeOne` 里 `FAKE_UUIDS` 的摘除时机是顺序依赖的，
  写错了存盘豁免会静默失效（正是那次根因）。
- **上下文影响**：动掉线 / 关服 / 拆假人的代码前先看这两条：①`DISCONNECT` 回调在 Netty IO 线程；
  ②`PlayerList.remove` 内部会 `save(fake)`，必须等它返回后再摘 `FAKE_UUIDS`。
