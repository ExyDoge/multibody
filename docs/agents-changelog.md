# multibody · AGENTS.md 变更日志

> 格式见全局 `~/.dsh/AGENTS.md`「多会话协作铁律」第 2 条：只写「为什么改 + 上下文影响」，
> 不抄「改了什么」（git diff 是权威）。**先写本文件，再改 AGENTS.md。**

## 2026-10-28 · 1.1.4 落条目 + 两条线程/顺序铁律进「运行期排查事实」

- **为什么**：1.1.3 实测暴露的 `FileAlreadyExistsException` 刷屏已在 1.1.4 修掉，但如果只写进
  「进展」，下一个会话（含 ZCode）翻不到——它属于「以后写假人相关代码时**必须先知道**的源码事实」，
  不是一次性的进展记录。尤其 `removeOne` 里 `FAKE_UUIDS` 的摘除时机是**顺序依赖**，
  写错了豁免会静默失效（正是本次根因）。
- **上下文影响**：今后动掉线 / 关服 / 拆假人的代码，先看这两条：①`DISCONNECT` 回调在 Netty IO 线程，
  必须 `server.execute` 切主线程；②`PlayerList.remove` 内部会 `save(fake)`，
  必须等它返回后再摘 `FAKE_UUIDS`，否则 M mixin 的存盘豁免失效。
