package dev.lx.multibody.client;

import dev.lx.multibody.net.MultibodyNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * 多身控制面板（M4）：一屏看全所有身体，按钮直接发动作。
 *
 * <p>布局刻意简单——26.3 的 GUI 走 `extractRenderState(GuiGraphicsExtractor,...)`（不是旧的 render），
 * 所有控件都由 Screen 的 renderables 列表自动驱动，我们只负责排版与文字。
 */
public final class PanelScreen extends Screen {
    private static final int ROW_H = 12;
    private static final int BTN_W = 96;
    private static final int BTN_H = 18;

    private Button enableButton;
    private Button disableButton;
    private Button switchButton;

    PanelScreen() {
        super(Component.literal("多身控制面板"));
    }

    @Override
    protected void init() {
        int cx = this.width / 2;
        int y = this.height - 40;
        enableButton = addRenderableWidget(Button.builder(Component.literal("开启 / 重新摊分"),
            b -> MultibodyClient.openEnablePicker()).bounds(cx - BTN_W - 4, y, BTN_W, BTN_H).build());
        switchButton = addRenderableWidget(Button.builder(Component.literal("切到下一具"),
            b -> MultibodyClient.sendAction(MultibodyNetworking.ActionPayload.ACTION_SWITCH, 0))
            .bounds(cx - BTN_W / 2, y, BTN_W, BTN_H).build());
        disableButton = addRenderableWidget(Button.builder(Component.literal("关闭会话"),
            b -> MultibodyClient.sendAction(MultibodyNetworking.ActionPayload.ACTION_DISABLE, 0))
            .bounds(cx + 4, y, BTN_W, BTN_H).build());
        addRenderableWidget(Button.builder(Component.literal("关闭面板"), b -> onClose())
            .bounds(cx - 40, y + BTN_H + 4, 80, BTN_H).build());
        onState();
    }

    /** 服务端推来新状态 / 面板刚打开：按有无会话切换按钮可用性 */
    void onState() {
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        boolean active = s != null && s.active();
        if (switchButton != null) {
            switchButton.active = active && s.bodies().size() > 1;
        }
        if (disableButton != null) {
            disableButton.active = active;
        }
        if (enableButton != null) {
            enableButton.setMessage(Component.literal(active ? "改份数…" : "开启多身…"));
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        // 半透明底：面板后面是世界，不压暗看不清字
        g.fill(0, 0, this.width, this.height, 0x80000000);
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        int cx = this.width / 2;
        int y = 32;

        g.centeredText(this.font, Component.literal("多身控制面板"), cx, y, 0xFFFFFFFF);
        y += 18;

        if (s == null) {
            g.centeredText(this.font, Component.literal("正在读取状态…"), cx, y, 0xFFAAAAAA);
            super.extractRenderState(g, mouseX, mouseY, partialTick);
            return;
        }
        if (!s.active()) {
            g.centeredText(this.font, Component.literal("当前没有启用中的多身会话"), cx, y, 0xFFFFAA55);
            y += 14;
            g.centeredText(this.font, Component.literal("点下面的「开启多身…」开始"), cx, y, 0xFFAAAAAA);
            super.extractRenderState(g, mouseX, mouseY, partialTick);
            return;
        }

        // 概要行
        String summary = String.format("身体 %d 具 | 死亡路线 %s | 救场 %s | 顺序 %s | 周期 %s | %ds 后切换",
            s.bodies().size(), s.revive() ? "复活" : "阵亡", s.damagePull() ? "开" : "关",
            s.randomOrder() ? "随机" : "轮转", s.interval(), s.secondsUntilSwitch());
        g.centeredText(this.font, Component.literal(summary), cx, y, 0xFFCCCCCC);
        y += 16;

        // 每具一行：名字 / 血条 / 饥饿
        int left = cx - 150;
        for (MultibodyNetworking.BodyView v : s.bodies()) {
            String name = v.slot() == 0 ? v.name() + "（你）" : v.name();
            int color = v.reviving() ? 0xFF888888 : 0xFFFFFFFF;
            g.text(this.font, name, left, y, color);
            if (v.reviving()) {
                g.text(this.font, "待复活", left + 110, y, 0xFF888888);
            } else {
                drawBar(g, left + 110, y - 1, 80, 7, v.health() / Math.max(1f, v.maxHealth()), 0xFFCC3333);
                g.text(this.font, String.format("%.1f/%.1f", v.health(), v.maxHealth()), left + 196, y, 0xFFAAAAAA);
                g.text(this.font, String.format("饥饿 %d/%d", v.food(), v.foodCap()), left + 252, y, 0xFFAAAAAA);
            }
            y += ROW_H;
        }

        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    /** 小血条：底 + 填充（GuiGraphicsExtractor 的 fill 是左上-右下坐标） */
    private void drawBar(GuiGraphicsExtractor g, int x, int y, int w, int h, float ratio, int color) {
        g.fill(x, y, x + w, y + h, 0xFF303030);
        int filled = Math.round(w * Math.max(0f, Math.min(1f, ratio)));
        if (filled > 0) {
            g.fill(x, y, x + filled, y + h, color);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false; // 单机也别暂停世界——切人要看世界
    }
}
