# Multibody · 多身

把**一个玩家拆成 x 具身体**的 Fabric 模组。属性均分，操控在几具身体之间定时轮转——分身会留在原地、会被怪物打、会饿、会死。

> Minecraft **26.3** · Fabric Loader 0.19.5+ · Java 25

---

## 它到底在做什么

开起来之后，你不再是一个"玩家"。你被切成 n 具完全等价的身体：

- **属性均分**：生命、移速、方块/实体交互距离、饥饿上限、背包格数全部除以 n。8 具身体时每具只有 2.5 血、2 点饥饿、4 格背包。
- **操控轮转**：每隔一段时间（默认 15 秒），控制权自动跳到下一具身体。你可以在任意一具身上继续玩，其余的留在原地。
- **受伤救场**：闲置的那具被打了，控制权立刻拽过去——等于帮你躲一下。
- **两种死亡路线**：复活（轮到它时在自己的床上满状态回归）或阵亡（那一份永久消失，原地留下"属性残渣"，捡回来能继承一半）。

核心是那句话：**所有身体完全等价，不分主次**。你此刻操控的那具死了，灵魂换到下一具，跟闲置分身死了没区别。

---

## 安装

1. 装好 **Fabric Loader**（MC 26.3）和 **Fabric API**。
2. 把 `multibody-<version>+26.3.jar` 丢进 `mods/`。

**客户端和服务端都要装**：

| 装在哪 | 你有什么 |
|---|---|
| 只装服务端 | 全部玩法功能都能用，但只能靠**命令**操作 |
| 服务端 + 客户端 | 额外获得**控制面板**（默认按 `M`）和饥饿条改造、调试 HUD |

原版客户端连进来能正常玩（面板会自动跳过），只是没有图形界面。

---

## 用法

### 快捷键

| 键 | 作用 |
|---|---|
| `M` | 打开多身控制面板（可在「按键设置 → 杂项」里改） |

### 面板

面板是主要入口：一屏看到所有身体的血、饥饿、背包格数，底部一排按钮做常用操作，每个旋钮后面标着**作用域**——

- **存档**：只影响这个世界 / 这个玩家
- **全局**：写 `config/multibody.json`，所有世界通用

### 命令

`/multibody` 下的全部子命令。面板按钮与命令**效果一致**，但面板走的是专用网络通道——高频点击不会刷聊天栏回执，命令回执只在你手打时出现。

~~~mcfunction
/multibody enable <1-8>           拆成 n 具（已有会话 = 回收后重新摊分；1 = 关闭）
/multibody disable                收回来，属性合并回你自己
/multibody switch                 立刻切到下一具
/multibody interval fixed <秒>      固定周期
/multibody interval random <最小> <最大>   随机周期
/multibody revive on|off          死亡路线：复活 / 阵亡
/multibody damagepull on|off      受伤救场：开 / 关
/multibody status                 当前状态对账
/multibody reset                  属性重置为原版 + 清除残留（需先关闭会话）
~~~

> `enable` / `interval` / `revive` / `damagepull` 这几个**没有会话也能用**——改的是"下次开启时"的默认值，会存进存档。

### 客户端命令

~~~mcfunction
/multibodypanel                   打开面板（快捷键被别的 mod 占了时的备选）
/multibodydebug                   切换调试 HUD
~~~

---

## 配置文件

### `config/multibody.json` —— 全局默认值

**随游戏目录走，与世界无关。** 这里放的是「出厂默认值」——玩家在面板/命令里改过的选择会存在世界存档里，优先于这里。

| 键 | 默认 | 说明 |
|---|---|---|
| `default_interval` | `15` | 切换周期（秒） |
| `warn_seconds` | `3` | 切换前多少秒开始提示（0 = 不提示） |
| `damage_pull` | `true` | 受伤救场默认开关 |
| `damage_pull_suppress_sec` | `4` | 每具身体的救场冷却（秒），防连打来回闪 |
| `revive_default` | `true` | 死亡路线默认值 |
| `essence_despawn_sec` | `300` | 属性残渣多久后消失（秒，0 = 永不） |
| `random_order` | `false` | 轮转顺序：`false` 轮转 / `true` 随机 |
| `split_attributes` | `[]` | 额外参与均分的属性（如 `["minecraft:attack_damage"]`） |
| `idle_hunger` | `true` | 闲置分身是否照常消耗饥饿 |
| `show_in_tab` | `true` | 分身是否出现在玩家列表（关掉就没有正版皮肤） |
| `warn_phantom` | `true` | 分身失眠是否累积并招幻翼 |
| `sleep_skip_night` | `true` | 主人睡觉时"分身视作已睡"，直接天亮 |
| `attribute_floors` | 见下 | 均分后的保底值 |

`attribute_floors` 默认值：

~~~json
{
  "max_health": 1.0,
  "speed": 0.03,
  "block_reach": 1.5,
  "entity_reach": 1.0
}
~~~

> **改完不用重启游戏**——回到主菜单重进世界就会重读。
> 新版本加的键会自动出现在老文件里，不用手动补。

### 存档内文件

| 文件 | 位置 | 内容 |
|---|---|---|
| `multibody-settings.json` | 世界根目录 | 这个世界里你的个人选择（周期、死亡路线、饥饿上限等） |
| `multibody-sessions.json` | 世界根目录 | 会话状态，用于下线/关服后恢复 |
| `multibody-reviving.json` | 世界根目录 | 待复活槽的冻结数据 |
| `multibody-client.json` | `config/` | 客户端本地设置（调试 HUD 开关等） |

**一般不用手改这些。** 出问题优先用 `/multibody reset`。

---

## 已知限制

- **创造模式不能启用**——均分语义在创造下没有意义。
- **分身是"服务端假人"**：没有客户端连接，所以不会自己走动、不会主动攻击、不会用物品。它们只是站在那儿的一具身体，等着轮到你。
- **`show_in_tab: false` 会丢皮肤**：没有 PlayerInfo 就没有正版皮肤，这是取舍不是 bug。
- **原版客户端看不到面板**：功能都在服务端，但 UI 需要客户端也装模组。
- **卸掉模组前请先 `/multibody disable`**，否则属性上限会停在分份后的值。

---

## 兼容性

- 只依赖 **Fabric API**，不需要 Carpet 或其他库。
- 与其他改动玩家属性 / 背包的模组可能冲突（本模组直接写 attribute base 与背包槽位）。

---

## 开发

- [`DESIGN.md`](DESIGN.md) —— 玩法设计（属性均分模型、死亡路线、持久化方案）
- [`docs/acceptance.md`](docs/acceptance.md) —— 功能验收清单（回归测试用）

构建：

~~~bash
./gradlew build          # Windows: gradlew.bat build
# 产物 build/libs/multibody-<version>+26.3.jar
~~~

版本号格式 `<base>[-<channel>.<build>]+26.3`：

| 形态 | 含义 |
|---|---|
| `1.9.0+26.3` | 正式发布 |
| `1.9.0-beta.3+26.3` | 公开测试 |
| `1.9.0-dev.56+26.3` | 开发快照，**build 号 = git 提交数**，不代表质量 |

---

## 许可

[MIT](LICENSE) © 2026 豆子ExyDoge

随便用、随便改、随便分发，保留版权声明即可。
