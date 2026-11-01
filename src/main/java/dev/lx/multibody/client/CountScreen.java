package dev.lx.multibody.client;

import dev.lx.multibody.net.MultibodyNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * 份数选择界面（1.8.1）：把「改份数」从"点一下 +1"变成**一次看清全部选项再选**。
 *
 * <p><b>为什么要独立一屏</b>：1.8.0 的 {@code openEnablePicker} 是"当前份数 +1 循环"——
 * 从 2 具改到 8 具要点 6 次，而**每点一次都是一次完整的 回收→合并→重新摊分**（搬背包、
 * 重算属性、拆建假人）。既慢又容易让人误操作。这里改成：一次点击 = 一次摊分。
 *
 * <p><b>为什么每行都写结果</b>：分身的代价（生命/饥饿/背包格）是**除出来**的，不写出来
 * 新手根本不知道选 8 会发生什么。数字直接按当前启用前的值算，与真正摊分用的是同一套公式
 * （{@code max(保底, 原值/n)}、{@code floor(总格/n)}、{@code max(1, 饥饿上限/n)}）。
 */
public final class CountScreen extends Screen {
    private static final int PANEL_W = 360;
    private static final int PAD = 10;
    private static final int BTN_H = 18;
    private static final int GAP = 4;
    private static final int COLOR_BG = 0xC8101014;
    private static final int COLOR_BORDER = 0xFF5A5A66;
    private static final int COLOR_TITLE = 0xFFFFFFFF;
    private static final int COLOR_DIM = 0xFF8A8A94;
    private static final int COLOR_WARN = 0xFFFFAA55;

    private static final int MAX = 8;
    private final Button[] buttons = new Button[MAX];

    CountScreen() {
        super(Component.literal("选择份数"));
    }

    /** {left, top, width, height}：标题 + 提示两行 + 8 个按钮 + 取消 */
    private int[] geometry() {
        int ph = PAD + 16 + 22 + MAX * (BTN_H + GAP) + BTN_H + GAP + PAD;
        int pw = Math.min(PANEL_W, Math.max(220, this.width - 40));
        int left = (this.width - pw) / 2;
        int top = Math.max(8, (this.height - ph) / 2);
        return new int[]{left, top, pw, ph};
    }

    @Override
    protected void init() {
        int[] geo = geometry();
        int left = geo[0], top = geo[1], pw = geo[2];
        int inner = pw - PAD * 2;
        int y = top + PAD + 16 + 22;
        int current = currentCount();
        for (int i = 0; i < MAX; i++) {
            final int n = i + 1;
            buttons[i] = addRenderableWidget(Button.builder(
                Component.literal(label(n, n == current)), b -> apply(n)).build());
            place(buttons[i], left + PAD, y, inner);
            y += BTN_H + GAP;
        }
        Button cancel = addRenderableWidget(Button.builder(Component.literal("取消"),
            b -> back()).build());
        place(cancel, left + PAD + (inner - 100) / 2, y, 100);
    }

    private static void place(net.minecraft.client.gui.components.AbstractWidget w, int x, int y, int width) {
        w.setX(x);
        w.setY(y);
        w.setWidth(width);
        w.setHeight(BTN_H);
    }

    private static int currentCount() {
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        return s != null && s.active() ? s.bodies().size() : 1;
    }

    /** 摊分后的结果预览——与 MultibodySession.splitWith 用的是同一套公式 */
    private String label(int n, boolean current) {
        String head = (current ? "▶ " : "   ") + n + " 具";
        if (n == 1) {
            return head + " ｜ 不分身（关闭多身会话，回到原版数值）";
        }
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        MultibodyNetworking.SessionDebug d = s == null ? null : s.debug();
        // 无会话时用原版默认值当基数（20 血 / 20 饥饿 / 36 格）
        double preHealth = d == null ? 20.0 : d.preMaxHealth();
        int preHunger = d == null ? 20 : d.baseHunger();
        double preCap = d == null ? 36.0 : d.baseCapacity();
        double health = Math.max(1.0, preHealth / n);
        int hunger = Math.max(1, preHunger / n);
        int slots = (int) Math.floor(preCap / n);
        return String.format("%s ｜ 生命 %.1f · 饥饿 %d · 背包 %d 格", head, health, hunger, slots);
    }

    private void apply(int n) {
        MultibodyClient.sendAction(MultibodyNetworking.ActionPayload.ACTION_ENABLE, n);
        back();
    }

    private void back() {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        mc.gui.setScreen(new PanelScreen());
        MultibodyClient.request();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        int[] geo = geometry();
        int left = geo[0], top = geo[1], pw = geo[2], ph = geo[3];
        int cx = left + pw / 2;

        g.fill(left, top, left + pw, top + ph, COLOR_BG);
        g.outline(left, top, pw, ph, COLOR_BORDER);

        int y = top + PAD + 2;
        g.centeredText(this.font, Component.literal("要分成几具身体？"), cx, y, COLOR_TITLE);
        y += 16;
        g.text(this.font, "属性、饥饿、背包格数都会平均分给每一具——分得越多，每具越弱。",
            left + PAD, y, COLOR_DIM);
        y += 12;
        g.text(this.font, "生命/饥饿/格数是按当前启用前的值算的，选完立刻生效。",
            left + PAD, y, COLOR_WARN);

        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
