package dev.lx.multibody.client;

import dev.lx.multibody.net.MultibodyNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * 份数选择界面（1.8.1 列表版 → 1.8.2 滑块版）。
 *
 * <p><b>为什么改滑块</b>：用户「改成滑块控制更直观一点？然后在下面放动态更新的数据」。
 * 列表要竖排 8 行才能看全，滑块把"选几份"变成一个连续的量，下面的数据行随拖动实时重算，
 * 一眼就能看出「8 份会变成什么」。列表版的问题不是不准确，是**要读 8 行才能比较**。
 *
 * <p><b>拖动不摊分</b>：{@link #applyValue()} 只更新本地预览，**真正摊分只在点「确定」时发生**。
 * 摊分是一整套 回收→合并→重分（搬背包、重算属性、拆建假人），绝不能跟着滑块每帧跑。
 *
 * <p><b>预览公式与 `MultibodySession.splitWith` 一致</b>：{@code max(保底, 原值/n)} /
 * {@code max(1, 饥饿/n)} / {@code floor(格/n)}，基数取 {@link MultibodyNetworking.SessionDebug}
 * 里的**启用前**值——那是均分的分母，不是当前分份后的值。
 */
public final class CountScreen extends Screen {
    private static final int PANEL_W = 340;
    private static final int PAD = 12;
    private static final int BTN_H = 20;
    private static final int SLIDER_H = 20;
    private static final int LINE_H = 12;
    private static final int COLOR_BG = 0xC8101014;
    private static final int COLOR_BORDER = 0xFF5A5A66;
    private static final int COLOR_TITLE = 0xFFFFFFFF;
    private static final int COLOR_TEXT = 0xFFE0E0E0;
    private static final int COLOR_DIM = 0xFF8A8A94;
    private static final int COLOR_GOOD = 0xFF7FD07F;
    private static final int COLOR_WARN = 0xFFFFAA55;

    private static final int MIN = 1;
    private static final int MAX = 8;

    /** 默认保底（与 MultibodyConfig 的内置默认一致）——预览用，真正的保底在服务端 */
    private static final double FLOOR_HEALTH = 1.0;
    private static final double FLOOR_SPEED = 0.03;

    private int selected = 1;
    private CountSlider slider;

    CountScreen() {
        super(Component.literal("选择份数"));
    }

    private int[] geometry() {
        // 标题 16 + 副标题 24 + 滑块 20 + 间距 8 + 数据 6 行 + 间距 8 + 按钮 20
        int ph = PAD + 16 + 24 + SLIDER_H + 10 + LINE_H * 6 + 10 + BTN_H + PAD;
        int pw = Math.min(PANEL_W, Math.max(240, this.width - 40));
        int left = (this.width - pw) / 2;
        int top = Math.max(8, (this.height - ph) / 2);
        return new int[]{left, top, pw, ph};
    }

    @Override
    protected void init() {
        selected = currentCount();
        int[] geo = geometry();
        int left = geo[0], top = geo[1], pw = geo[2], ph = geo[3];
        int inner = pw - PAD * 2;
        int sliderY = top + PAD + 16 + 24;

        slider = addRenderableWidget(new CountSlider(left + PAD, sliderY, inner, SLIDER_H, selected));
        slider.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(
            "左右拖动选择要分成几具身体。\n数字越大，每具越弱，但能同时出现在越多地方。")));

        int by = top + ph - PAD - BTN_H;
        int bw = (inner - 8) / 2;
        Button ok = addRenderableWidget(Button.builder(Component.literal("确定"),
                b -> apply(selected))
            .tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(
                "按当前份数立刻重新摊分。\n物品、经验不会丢；属性、饥饿、背包格会重新平均分。")))
            .build());
        // ⚠ setRectangle 的参数顺序是 (width, height, x, y)——不是 (x, y, w, h)！
        // 传错会把坐标当尺寸，按钮被撑成几百像素盖满整屏（1.8.2 首测就是这个）。用显式 setter。
        place(ok, left + PAD, by, bw, BTN_H);

        Button cancel = addRenderableWidget(Button.builder(Component.literal("取消"), b -> back())
            .build());
        place(cancel, left + PAD + bw + 8, by, bw, BTN_H);
    }

    private static void place(net.minecraft.client.gui.components.AbstractWidget w,
                             int x, int y, int width, int height) {
        w.setX(x);
        w.setY(y);
        w.setWidth(width);
        w.setHeight(height);
    }

    private static int currentCount() {
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        return s != null && s.active() ? s.bodies().size() : 1;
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
        int inner = pw - PAD * 2;

        g.fill(left, top, left + pw, top + ph, COLOR_BG);
        g.outline(left, top, pw, ph, COLOR_BORDER);

        int y = top + PAD + 2;
        g.centeredText(this.font, Component.literal("分成几具身体？"), cx, y, COLOR_TITLE);
        y += 16;
        g.centeredText(this.font, Component.literal("属性、饥饿、背包格会平均分给每一具"),
            cx, y, COLOR_DIM);
        y += 24;

        // 滑块由 super.extractRenderState 画，这里只画它下面的数据
        y += SLIDER_H + 10;

        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        MultibodyNetworking.SessionDebug d = s == null ? null : s.debug();
        // 无会话 / 旧快照：用原版默认值当基数
        double preHealth = d == null ? 20.0 : d.preMaxHealth();
        double preSpeed = d == null ? 0.10 : d.preSpeed();
        int preHunger = d == null ? 20 : d.baseHunger();
        double preCap = d == null ? 36.0 : d.baseCapacity();

        int n = Math.max(MIN, Math.min(MAX, selected));
        if (n == 1) {
            g.text(this.font, "不分身 —— 关闭多身会话，所有数值回到原版", left + PAD, y, COLOR_WARN);
            y += LINE_H * 2;
        } else {
            double health = Math.max(FLOOR_HEALTH, preHealth / n);
            double speed = Math.max(FLOOR_SPEED, preSpeed / n);
            int hunger = Math.max(1, preHunger / n);
            int slots = (int) Math.floor(preCap / n);

            y = row(g, left + PAD, y, inner, "每具生命上限", String.format("%.1f", health),
                health >= 10 ? COLOR_GOOD : (health >= 5 ? COLOR_TEXT : COLOR_WARN));
            y = row(g, left + PAD, y, inner, "每具饥饿上限", hunger + " 点",
                hunger >= 8 ? COLOR_GOOD : (hunger >= 4 ? COLOR_TEXT : COLOR_WARN));
            y = row(g, left + PAD, y, inner, "每具背包格数", slots + " 格",
                slots >= 18 ? COLOR_GOOD : (slots >= 9 ? COLOR_TEXT : COLOR_WARN));
            y = row(g, left + PAD, y, inner, "每具移速", String.format("%.3f", speed), COLOR_TEXT);
            y += 2;
            g.text(this.font, String.format("合计：生命 %.0f · 饥饿 %d · 背包 %d 格（与原版相同，不会少）",
                    preHealth, preHunger, (int) Math.floor(preCap)),
                left + PAD, y, COLOR_DIM);
        }

        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    /** 一行「标签 …… 值」，值右对齐 */
    private int row(GuiGraphicsExtractor g, int x, int y, int inner, String label, String value, int valueColor) {
        g.text(this.font, label, x, y, COLOR_DIM);
        int vw = this.font.width(value);
        g.text(this.font, value, x + inner - vw, y, valueColor);
        return y + LINE_H;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /** 1..8 的整数滑块。拖动只改预览，不触发摊分。 */
    private final class CountSlider extends AbstractSliderButton {
        CountSlider(int x, int y, int width, int height, int initial) {
            super(x, y, width, height, Component.empty(), toFraction(initial));
            updateMessage();
        }

        private static double toFraction(int n) {
            return (double) (Math.max(MIN, Math.min(MAX, n)) - MIN) / (MAX - MIN);
        }

        private int count() {
            return (int) Math.round(MIN + this.value * (MAX - MIN));
        }

        @Override
        protected void updateMessage() {
            int n = count();
            setMessage(Component.literal(n == 1 ? "1 具（不分身）" : n + " 具身体"));
        }

        @Override
        protected void applyValue() {
            // 只更新预览——真正摊分在「确定」按钮里。绝不能跟着拖动跑。
            selected = count();
        }
    }
}
