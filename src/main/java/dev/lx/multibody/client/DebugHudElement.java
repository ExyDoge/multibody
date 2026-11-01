package dev.lx.multibody.client;

import dev.lx.multibody.net.MultibodyNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.ArrayList;
import java.util.List;

/**
 * 调试 HUD（1.8.0）：左上角一块**精确数据**，默认关闭。
 *
 * <p>它不是玩法 HUD——玩法看原版血条/饥饿条就够了。这块存在的理由是「数字对不上时
 * 需要一眼看到真值」：均分后的**属性基值**、饥饿上限、背包容量、会话游标与剩余 tick、
 * 以及**启用前的原始基值**（均分的分母，用来判断当前值是不是被保底表抬过）。
 *
 * <p>开关两条，等价：面板里的「调试 HUD」按钮、客户端命令 {@code /multibodydebug}。
 * 状态存 {@code config/multibody-client.json}，重启后保持。
 *
 * <p>画法照原版 debug 屏的惯例：左上角起、每行 10px、半透明深色底。
 */
public final class DebugHudElement implements HudElement {
    private static final int LINE_H = 10;
    private static final int PAD = 2;
    private static final int COLOR_BG = 0x80101014;
    private static final int COLOR_TITLE = 0xFF9FE89F;
    private static final int COLOR_TEXT = 0xFFE0E0E0;
    private static final int COLOR_DIM = 0xFF9A9A9A;
    private static final int COLOR_WARN = 0xFFFFAA55;

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, DeltaTracker deltaTracker) {
        if (!MultibodyClient.debugHudOn()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        List<String> lines = new ArrayList<>();
        lines.add("multibody DEBUG  (F3 数据仍在原版屏)");
        if (s == null) {
            lines.add("状态：尚未收到快照（服务端未握手 / 原版客户端）");
        } else if (!s.active()) {
            lines.add("会话：无（enable 后出现逐身数据）");
            lines.add(String.format("默认：死亡路线=%s 救场=%s 顺序=%s",
                s.revive() ? "复活" : "阵亡", s.damagePull() ? "开" : "关", s.global().randomOrder() ? "随机" : "轮转"));
        } else {
            MultibodyNetworking.SessionDebug d = s.debug();
            // ⚠ %.2f 不能吃 int：String.format 抛 IllegalFormatConversionException（1.8.4 实测崩在渲染线程）
            lines.add(String.format("会话：%d 具 · 周期 %s · 剩余 %.2fs · 游标 %d",
                s.bodies().size(), s.interval(), (double) s.secondsUntilSwitch(),
                d == null ? -1 : d.cursor()));
            lines.add(String.format("开关：死亡路线=%s 救场=%s 顺序=%s",
                s.revive() ? "复活" : "阵亡", s.damagePull() ? "开" : "关", s.global().randomOrder() ? "随机" : "轮转"));
            if (d != null) {
                int n = Math.max(1, s.bodies().size());
                lines.add(String.format("启用前：生命 %.2f · 速度 %.4f · 方块 %.2f · 实体 %.2f",
                    d.preMaxHealth(), d.preSpeed(), d.preBlockReach(), d.preEntityReach()));
                lines.add(String.format("理论 1/%d：生命 %.3f · 速度 %.5f · 方块 %.3f · 实体 %.3f",
                    n, d.preMaxHealth() / n, d.preSpeed() / n,
                    d.preBlockReach() / n, d.preEntityReach() / n));
            }
            lines.add("— 逐身（slot 名字 血/上限 饥饿/上限 速度 方块 实体 格数）—");
            for (MultibodyNetworking.BodyView v : s.bodies()) {
                String head = String.format("s%d %s ", v.slot(),
                    v.slot() == 0 ? v.name() + "(你)" : v.name());
                if (v.reviving()) {
                    lines.add(head + String.format("待复活 血上限%.2f 饥饿上限%d 格数%.1f",
                        v.maxHealth(), v.foodCap(), v.capacity()));
                } else {
                    lines.add(head + String.format("%.1f/%.2f %d/%d sp%.4f br%.2f er%.2f cap%.1f",
                        v.health(), v.maxHealth(), v.food(), v.foodCap(),
                        v.speed(), v.blockReach(), v.entityReach(), v.capacity()));
                }
            }
        }

        int width = 0;
        for (String line : lines) {
            width = Math.max(width, mc.font.width(line));
        }
        g.fill(0, 0, width + PAD * 2, lines.size() * LINE_H + PAD * 2, COLOR_BG);
        int y = PAD;
        for (int i = 0; i < lines.size(); i++) {
            int color = i == 0 ? COLOR_TITLE : (lines.get(i).startsWith("—") ? COLOR_WARN : COLOR_TEXT);
            g.text(mc.font, lines.get(i), PAD, y, color);
            y += LINE_H;
        }
    }
}