#!/usr/bin/env node
/**
 * multibody 面板布局检查器
 *
 * 输入：游戏里按 F9 导出的 multibody-layout.json
 *       （默认在实例目录：D:\.minecraft\versions\26.3-Fabric 0.19.5\multibody-layout.json）
 *
 * 检查项：
 *   OVERLAP     两个可见控件的矩形相交（允许「完全包含」，那是容器包含子控件）
 *   OUT-OF-BOUNDS  控件超出屏幕
 *   ZERO-SIZE   宽或高 <= 0
 *   OFF-SCREEN  可见但完全在屏幕外
 *   DUPLICATE   两个控件几何完全相同（多半是叠着放了两个）
 *
 * 用法：
 *   node check.js <path-to-json> [--verbose]
 * 退出码：0 = 通过；1 = 有问题；2 = 输入坏了
 *
 * ⚠ 本脚本**不含任何布局算法**——它只读 Java 侧 layoutWidgets() 跑完的真实结果。
 *   「把算法复制一份到脚本里」是错的（两份实现必然漂）。
 */

const fs = require('node:fs');

const args = process.argv.slice(2);
const file = args.find(a => !a.startsWith('--'));
const verbose = args.includes('--verbose');

if (!file) {
  console.error('用法: node check.js <multibody-layout.json> [--verbose]');
  process.exit(2);
}

let data;
try {
  data = JSON.parse(fs.readFileSync(file, 'utf8'));
} catch (e) {
  console.error('读取/解析失败:', e.message);
  process.exit(2);
}

const { screen, tab, compactUi, metricTier, widgets } = data;
if (!screen || !Array.isArray(widgets)) {
  console.error('JSON 结构不对：缺少 screen 或 widgets');
  process.exit(2);
}

const TAB_NAMES = ['状态', '玩法', '高级'];
const problems = [];

const vis = widgets.filter(w => w.visible);

// —— 1. 零尺寸 / 完全在屏幕外 ——
for (const w of vis) {
  if (w.w <= 0 || w.h <= 0) {
    problems.push({ code: 'ZERO-SIZE', a: w, msg: `尺寸为零 ${w.w}x${w.h}` });
  }
  if (w.x + w.w <= 0 || w.y + w.h <= 0 || w.x >= screen.width || w.y >= screen.height) {
    problems.push({ code: 'OFF-SCREEN', a: w, msg: '完全在屏幕外' });
  }
}

// —— 2. 越界（超出屏幕边界）——
for (const w of vis) {
  if (w.x < 0 || w.y < 0 || w.x + w.w > screen.width || w.y + w.h > screen.height) {
    problems.push({
      code: 'OUT-OF-BOUNDS', a: w,
      msg: `矩形 (${w.x},${w.y},${w.w}x${w.h}) 超出屏幕 ${screen.width}x${screen.height}`,
    });
  }
}

// —— 3. 重叠（完全包含视为正常，比如按钮在卡片里）——
const contains = (o, i) =>
  o.x <= i.x && o.y <= i.y && o.x + o.w >= i.x + i.w && o.y + o.h >= i.y + i.h;
const intersect = (a, b) =>
  a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h;

for (let i = 0; i < vis.length; i++) {
  for (let j = i + 1; j < vis.length; j++) {
    const a = vis[i], b = vis[j];
    if (!intersect(a, b)) continue;
    if (contains(a, b) || contains(b, a)) continue;   // 容器包含，正常
    problems.push({
      code: 'OVERLAP', a, b,
      msg: `「${a.label || a.type}」(${a.x},${a.y},${a.w}x${a.h}) 与 「${b.label || b.type}」(${b.x},${b.y},${b.w}x${b.h}) 相交`,
    });
  }
}

// —— 3b. 控件溢出卡片（卡片外的东西画不出来也点不到）——
const panel = data.panel;
if (panel) {
  for (const w of vis) {
    if (w.x < panel.x || w.y < panel.y ||
        w.x + w.w > panel.x + panel.w || w.y + w.h > panel.y + panel.h) {
      problems.push({
        code: 'OUT-OF-PANEL', a: w,
        msg: `「${w.label || w.type}」(${w.x},${w.y},${w.w}x${w.h}) 超出卡片 (${panel.x},${panel.y},${panel.w}x${panel.h})`,
      });
    }
  }
}

// —— 4. 几何完全重复 ——
const seen = new Map();
for (const w of vis) {
  const key = `${w.x},${w.y},${w.w},${w.h}`;
  if (seen.has(key)) {
    const prev = seen.get(key);
    problems.push({
      code: 'DUPLICATE', a: w, b: prev,
      msg: `「${w.label || w.type}」与「${prev.label || prev.type}」几何完全相同`,
    });
  } else {
    seen.set(key, w);
  }
}

// —— 输出 ——
console.log(`屏幕 ${screen.width}x${screen.height} (guiScale ${screen.guiScale}) · 页签 ${TAB_NAMES[tab] ?? tab}` +
  ` · ${compactUi ? '紧凑档' : '标准档'} (tier ${metricTier})`);
console.log(`控件 ${widgets.length} 个，可见 ${vis.length} 个`);
if (data.panel) {
  const p = data.panel;
  const bottomGap = screen.height - (p.y + p.h);
  console.log(`卡片 ${p.w}x${p.h} @ (${p.x},${p.y})，下边距 ${bottomGap}px`);
  // 卡片下方剩余空间过大 = 布局没吃满（不是错误，但值得看一眼）
  if (bottomGap > 40) console.log(`  ⚠ 卡片下方还剩 ${bottomGap}px，可能是高度没算准`);
}

if (verbose) {
  console.log('\n--- 可见控件 ---');
  for (const w of vis.sort((a, b) => a.y - b.y || a.x - b.x)) {
    console.log(`  ${String(w.y).padStart(4)},${String(w.x).padStart(4)}  ${String(w.w).padStart(4)}x${String(w.h).padStart(3)}  ${w.active ? 'A' : '-'}  ${w.label || w.type}`);
  }
}

if (problems.length === 0) {
  console.log('\n✓ 无问题');
  process.exit(0);
}

console.log(`\n✗ ${problems.length} 个问题：`);
const byCode = {};
for (const p of problems) (byCode[p.code] ||= []).push(p);
for (const [code, list] of Object.entries(byCode)) {
  console.log(`\n[${code}] x${list.length}`);
  for (const p of list.slice(0, 20)) console.log('  ' + p.msg);
  if (list.length > 20) console.log(`  …还有 ${list.length - 20} 个`);
}
process.exit(1);
