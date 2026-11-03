# ui-layout-check

multibody 面板的**布局几何检查器**。

## 为什么不用「把布局算法复制一份到脚本里」

那等于两份实现，必然漂。本项目已经因为「一处算两遍」栽过两次
（`geometry()` 预判 vs 实际布局、阈值表 vs 档位表），每次表现都是
**「判定装得下、实际叠一起」**。

所以这里的做法反过来：**算法永远只有 Java 里那一份**，
游戏里按 F9 把 `layoutWidgets()` 跑完的**真实结果**导出成 JSON，
脚本只做几何检查。检查器与具体面板无关，以后写任何 Screen 都能直接套。

## 用法

1. 进游戏按 M 打开面板，切到想检查的页签
2. 按 **F9** → 导出到 `<实例目录>/multibody-layout.json`
   （默认 `D:\.minecraft\versions\26.3-Fabric 0.19.5\multibody-layout.json`）
3. 跑检查：

```powershell
node tools/ui-layout-check/check.js "D:\.minecraft\versions\26.3-Fabric 0.19.5\multibody-layout.json"
```

加 `--verbose` 会按 y 坐标列出所有可见控件（方便肉眼看排版）。

## 检查项

| 码 | 含义 |
|---|---|
| `OVERLAP` | 两个可见控件矩形相交（**完全包含不算**——那是容器包含子控件） |
| `OUT-OF-BOUNDS` | 控件超出屏幕边界 |
| `ZERO-SIZE` | 宽或高 ≤ 0 |
| `OFF-SCREEN` | 可见但完全在屏幕外 |
| `DUPLICATE` | 两个控件几何完全相同（多半叠着放了两个） |

退出码：`0` 通过 / `1` 有问题 / `2` 输入坏了。

## 已验证

用 `sample-good.json`（应通过）与 `sample-bad.json`（含真实重叠 + 越界 + 重复，应报 3 项）做过反向测试。

## 已知局限

- **只查几何，不查视觉**：颜色、字号、文字被裁、视觉层级它都看不见。
- **只查当前页签**：F9 导出的是当前渲染的那一页，另外两页要切过去再导。
- `EditBox` 的文字是否溢出框宽，这里查不到（那要靠 `font.width`）。
