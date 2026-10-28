# multibody · AGENTS.md 变更日志

> 格式见全局 `~/.dsh/AGENTS.md`「多会话协作铁律」第 2 条：只写「为什么改 + 上下文影响」，
> 不抄「改了什么」（git diff 是权威）。**先写本文件，再改 AGENTS.md。**

## 2026-10-28 · 1.2.2 修「回收时爆仓 / count 1 物品消失」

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
