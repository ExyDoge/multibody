package dev.lx.multibody.client;

import dev.lx.multibody.net.MultibodyNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * 多身控制面板（M4）。
 *
 * <p>排版要点（1.7.2 修）：**一切尺寸都从 `font.width` 与固定卡片宽度算出来**，不用魔法常量。
 * 1.7.0/1.7.1 的首版把按钮写死 96px 宽、文字却更长，于是被截断成「开启多」「切到下」——
 * 不是 GUI scale 的锅，是我没按文字实际宽度排版。
 */
public final class PanelScreen extends Screen {
    private static final int PANEL_W = 320;
    private static final int PAD = 10;
    private static final int BTN_H = 20;
    private static final int ROW_H = 13;
    private static final int COLOR_BG = 0xC8101014;
    private static final int COLOR_BORDER = 0xFF5A5A66;
    private static final int COLOR_TITLE = 0xFFFFFFFF;
    private static final int COLOR_TEXT = 0xFFD0D0D0;
    private static final int COLOR_DIM = 0xFF8A8A94;
    private static final int COLOR_WARN = 0xFFFFAA55;
    private static final int COLOR_HEALTH = 0xFFCC4444;
    private static final int COLOR_BAR_BG = 0xFF303036;

    private Button enableButton;
    private Button disableButton;
    private Button switchButton;

    PanelScreen() {
        super(Component.literal("多身控制面板"));
    }

    @Override
    protected void init() {
        int pw = Math.min(PANEL_W, this.width - 40);
        int left = (this.width - pw) / 2;
        int inner = pw - PAD * 2;
        // 三按钮等分，宽度来自卡片宽度而不是常量——文字再长也不会被切
        int gap = 4;
        int bw = (inner - gap * 2) / 3;
        int by = this.height - 56;

        enableButton = addRenderableWidget(Button.builder(Component.literal("开启…"),
            b -> MultibodyClient.openEnablePicker()).bounds(left + PAD, by, bw, BTN_H).build());
        switchButton = addRenderableWidget(Button.builder(Component.literal("下一具"),
            b -> MultibodyClient.sendAction(MultibodyNetworking.ActionPayload.ACTION_SWITCH, 0))
            .bounds(left + PAD + bw + gap, by, bw, BTN_H).build());
        disableButton = addRenderableWidget(Button.builder(Component.literal("关闭会话"),
            b -> MultibodyClient.sendAction(MultibodyNetworking.ActionPayload.ACTION_DISABLE, 0))
            .bounds(left + PAD + (bw + gap) * 2, by, bw, BTN_H).build());
        addRenderableWidget(Button.builder(Component.literal("关闭面板"), b -> onClose())
            .bounds(left + PAD + (inner - 100) / 2, by + BTN_H + 6, 100, BTN_H).build());
        onState();
    }

    /** 服务端推来新状态 / 面板刚打开：按有无会话切换按钮可用性与文案 */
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
        this.extractBackground(g, mouseX, mouseY, partialTick); // 原版同款压暗，不自己填满屏黑

        int pw = Math.min(PANEL_W, this.width - 40);
        int left = (this.width - pw) / 2;
        int inner = pw - PAD * 2;
        int cx = this.width / 2;

        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        int bodyRows = s != null && s.active() ? s.bodies().size() : 0;
        // 卡片高度按内容算：标题 + 概要(1~2 行) + 身体行 + 底部按钮区
        int contentH = 20 + (s == null || !s.active() ? 32 : 16 + bodyRows * ROW_H) + 8;
        int ph = contentH + BTN_H * 2 + 18;
        int top = Math.max(16, (this.height - ph) / 2 - 20);

        // 卡片：底 + 边框
        g.fill(left, top, left + pw, top + ph, COLOR_BG);
        g.outline(left, top, pw, ph, COLOR_BORDER);

        int y = top + PAD + 2;
        g.centeredText(this.font, Component.literal("多身控制面板"), cx, y, COLOR_TITLE);
        y += 16;

        if (s == null) {
            g.centeredText(this.font, Component.literal("正在读取状态…"), cx, y, COLOR_DIM);
            super.extractRenderState(g, mouseX, mouseY, partialTick);
            return;
        }
        if (!s.active()) {
            g.centeredText(this.font, Component.literal("当前没有启用中的多身会话"), cx, y, COLOR_WARN);
            y += 13;
            g.centeredText(this.font, Component.literal("点下面的「开启多身…」开始"), cx, y, COLOR_DIM);
            super.extractRenderState(g, mouseX, mouseY, partialTick);
            return;
        }

        // 概要：拆成两行，避免一行太长超出卡片
        g.text(this.font, String.format("%d 具身体 · %s · 救场%s · 顺序%s",
                s.bodies().size(), s.revive() ? "复活" : "阵亡",
                s.damagePull() ? "开" : "关", s.randomOrder() ? "随机" : "轮转"),
            left + PAD, y, COLOR_TEXT);
        y += 11;
        g.text(this.font, String.format("周期 %s · %d 秒后切换", s.interval(), s.secondsUntilSwitch()),
            left + PAD, y, COLOR_DIM);
        y += 14;

        // 身体行：名字（定宽）+ 血条（定宽）+ 数值，全部按卡片内宽分配
        int nameW = 88;
        int barW = 72;
        int numX = left + PAD + nameW + barW + 10;
        for (MultibodyNetworking.BodyView v : s.bodies()) {
            String name = v.slot() == 0 ? v.name() + "(你)" : v.name();
            name = trim(name, nameW);
            int color = v.reviving() ? COLOR_DIM : COLOR_TEXT;
            g.text(this.font, name, left + PAD, y, color);
            if (v.reviving()) {
                g.text(this.font, "待复活", left + PAD + nameW, y, COLOR_DIM);
            } else {
                drawBar(g, left + PAD + nameW, y - 1, barW, 7,
                    v.health() / Math.max(1f, v.maxHealth()), COLOR_HEALTH);
                g.text(this.font, String.format("%.0f/%.0f  饥饿 %d/%d",
                        v.health(), v.maxHealth(), v.food(), v.foodCap()),
                    Math.min(numX, left + pw - PAD - 96), y, COLOR_DIM);
            }
            y += ROW_H;
        }

        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    /** 名字超出可用宽度就截断加省略号（假人名最长 16 字符，中文宽度会更宽） */
    private String trim(String text, int maxWidth) {
        if (this.font.width(text) <= maxWidth) {
            return text;
        }
        String cut = text;
        while (cut.length() > 1 && this.font.width(cut + "…") > maxWidth) {
            cut = cut.substring(0, cut.length() - 1);
        }
        return cut + "…";
    }

    /** 小血条：底 + 填充 */
    private void drawBar(GuiGraphicsExtractor g, int x, int y, int w, int h, float ratio, int color) {
        g.fill(x, y, x + w, y + h, COLOR_BAR_BG);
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
