# multibody · AGENTS.md 变更日志

> 格式约定见全局 `~/.dsh/AGENTS.md`「多会话协作铁律」第 2 条：**只写「为什么改 + 上下文影响」**，
> 不抄「改了什么」（git diff 是权威）。**先写本文件，再改 AGENTS.md。**

## 2026-10-27 · 构建段补「必须完全权限 + `--stop`」

- **为什么**：此前只在进展条目里留了一句「daemon 继承令牌」，读者要翻到 1.1.0 的记录才知道；
  而 2026-10-27 实测坐实了真正机理 —— `Files.isWritable` 在 workspace-write 下对**所有路径**
  （含沙箱自己的 `%TEMP%`）都返回 false，失败点在 `tinyremapper.OutputConsumerPath` 的可写性
  预检，与工程配置无关。不写进构建段，下一个会话会继续把「构建失败」当配置问题排查。
- **上下文影响**：今后任何会话（含用户自己跑命令）想构建 jar，都必须先 `gradle --stop` 再在
  **完全权限**下 build；workspace-write 下失败是**预期行为**，不要改 build.gradle 去找原因。
