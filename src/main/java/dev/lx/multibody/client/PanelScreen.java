package dev.lx.multibody.client;

import dev.lx.multibody.net.MultibodyNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * 多身控制面板（M4）。
 *
 * <p><b>排版铁律</b>：所有几何都来自同一个 {@link #geometry()}，按钮与卡片用同一份坐标——
 * 1.7.0/1.7.1 的真实毛病不是文字截断，而是**三个按钮的坐标互相重叠**：
 * 分别摆在 {@code cx-96-4} / {@code cx-48} / {@code cx+4}、宽都是 96，
 * 第一个的右边界（{@code cx-4}）压进了第二个的左边界（{@code cx-48}），
 * 于是前两个按钮被后面的盖掉，看起来像文字被截断。现在从左边界累加 {@code (bw+gap)*i}。
 *
 * <p><b>压暗交给原版</b>：外层 {@code extractRenderStateWithTooltipAndSubtitles} 已经调过
 * {@code extractBackground}（字节码实证），这里再调一次会 "Can only blur once per frame" 直接崩。
 *
 * <p><b>1.8.0</b>：第二排按钮放三个**开关**（死亡路线 / 受伤救场 / 调试 HUD）。
 * 用户定版「加快捷操作的话加载面板里最方便」——所以常用切换一律做成面板按钮，
 * 按钮文案自带当前值（"死亡路线：复活"），点一下就翻，不必记命令。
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
    private Button switchButton;
    private Button disableButton;
    private Button reviveButton;
    private Button pullButton;
    private Button debugButton;
    private Button closeButton;

    PanelScreen() {
        super(Component.literal("多身控制面板"));
    }

    /** 卡片几何：{left, top, width, height}。按钮与卡片共用，改布局只改这一处。 */
    private int[] geometry() {
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        boolean active = s != null && s.active();
        int bodyRows = active ? s.bodies().size() : 0;
        // 标题(16) + 内容(空态 32 / 有会话 25 + 行数) + 调试附加行 + 底部按钮区
        int contentH = active ? 25 + bodyRows * ROW_H : 32;
        if (active && MultibodyClient.debugHudOn() && s.debug() != null) {
            contentH += ROW_H * 2; // 启用前基值 + 理论 1/n
        }
        int ph = PAD + 16 + contentH + 8 + BTN_H * 3 + 12 + PAD;
        int pw = Math.min(PANEL_W, Math.max(200, this.width - 40));
        int left = (this.width - pw) / 2;
        int top = Math.max(8, (this.height - ph) / 2);
        return new int[]{left, top, pw, ph};
    }

    /** 悬停提示：按钮文字必须短，解释放这儿——新手不会去翻文档 */
    private static net.minecraft.client.gui.components.Tooltip tip(String text) {
        return net.minecraft.client.gui.components.Tooltip.create(Component.literal(text));
    }

    @Override
    protected void init() {
        enableButton = addRenderableWidget(Button.builder(Component.literal("开启…"),
                b -> MultibodyClient.openEnablePicker())
            .tooltip(tip("把属性、饥饿、背包格数平均分给多具身体。\n分得越多每具越弱，但能同时出现在多个地方。"))
            .build());
        switchButton = addRenderableWidget(Button.builder(Component.literal("下一具"),
                b -> MultibodyClient.sendAction(MultibodyNetworking.ActionPayload.ACTION_SWITCH, 0))
            .tooltip(tip("立刻把控制权换到下一具身体。\n平时不用点——到时间会自动换，被打时也会自动换（救场开）。"))
            .build());
        disableButton = addRenderableWidget(Button.builder(Component.literal("关闭会话"),
                b -> MultibodyClient.sendAction(MultibodyNetworking.ActionPayload.ACTION_DISABLE, 0))
            .tooltip(tip("把分身收回来，属性合并回你自己。\n物品、经验不会丢，背包格数会恢复。"))
            .build());
        // 第二排：三个开关。开关本身不需要会话（无会话时改的是"下次 enable 的默认值"），
        // 所以永远可点——只有调试 HUD 是纯客户端本地状态。
        reviveButton = addRenderableWidget(Button.builder(Component.literal("死亡路线"),
                b -> MultibodyClient.sendAction(MultibodyNetworking.ActionPayload.ACTION_TOGGLE_REVIVE, 0))
            .tooltip(tip("复活：阵亡的分身在轮转到它时，在自己的床/重生点满状态回归。\n"
                + "阵亡：那一份永久消失，原地留下属性残渣（拾取可继承一半）。\n"
                + "只影响之后的死亡；没有会话时改的是「下次开启」的默认值。"))
            .build());
        pullButton = addRenderableWidget(Button.builder(Component.literal("受伤救场"),
                b -> MultibodyClient.sendAction(MultibodyNetworking.ActionPayload.ACTION_TOGGLE_DAMAGE_PULL, 0))
            .tooltip(tip("开：闲置分身挨打时，控制权立刻拽过去（等于帮你躲一下）。\n"
                + "关：挨打不换视角，只在计时器到点时轮转。\n"
                + "每具身体有 4 秒抑制窗口，防止被连续攻击时来回闪。"))
            .build());
        debugButton = addRenderableWidget(Button.builder(Component.literal("调试 HUD"),
                b -> { MultibodyClient.toggleDebugHud(); onState(); })
            .tooltip(tip("左上角显示精确数据：每具身体的属性基值、饥饿上限、背包格数、\n"
                + "启用前的原始值（均分的分母）、会话游标与倒计时。\n"
                + "排查用，平时关着；也影响饥饿条旁那行精确读数。"))
            .build());
        closeButton = addRenderableWidget(Button.builder(Component.literal("关闭面板"), b -> onClose())
            .tooltip(tip("只是关掉这个界面，不影响多身会话。"))
            .build());
        layoutWidgets();
        onState();
    }

    /**
     * 按当前几何摆好按钮。
     * ⚠ 必须能被 {@link #onState()} 再调一次：{@code init()} 跑的时候状态快照往往还没到
     * （空态卡片矮），等状态到货卡片变高，按钮若停在旧位置就会飘到卡片外面。
     */
    private void layoutWidgets() {
        int[] geo = geometry();
        int left = geo[0], top = geo[1], pw = geo[2], ph = geo[3];
        int inner = pw - PAD * 2;
        int gap = 4;
        int bw = (inner - gap * 2) / 3;
        int row1 = top + ph - PAD - BTN_H * 3 - 12;
        int row2 = row1 + BTN_H + 6;
        int row3 = row2 + BTN_H + 6;

        place(enableButton, left + PAD, row1, bw);
        place(switchButton, left + PAD + (bw + gap), row1, bw);
        place(disableButton, left + PAD + (bw + gap) * 2, row1, bw);

        place(reviveButton, left + PAD, row2, bw);
        place(pullButton, left + PAD + (bw + gap), row2, bw);
        place(debugButton, left + PAD + (bw + gap) * 2, row2, bw);

        place(closeButton, left + PAD + (inner - 100) / 2, row3, 100);
    }

    private static void place(net.minecraft.client.gui.components.AbstractWidget w, int x, int y, int width) {
        if (w == null) {
            return;
        }
        w.setX(x);
        w.setY(y);
        w.setWidth(width);
        w.setHeight(BTN_H);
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
        // 开关按钮的文案就是当前值——面板上不用再找状态行。
        // 无会话时服务端报的是**存档里的 per-player 选择**（下次 enable 生效），所以照样能显示。
        if (reviveButton != null) {
            reviveButton.setMessage(Component.literal(s == null ? "死亡：…"
                : "死亡：" + (s.revive() ? "复活" : "阵亡")));
        }
        if (pullButton != null) {
            pullButton.setMessage(Component.literal(s == null ? "救场：…"
                : "救场：" + (s.damagePull() ? "开" : "关")));
        }
        if (debugButton != null) {
            debugButton.setMessage(Component.literal("调试HUD：" + (MultibodyClient.debugHudOn() ? "开" : "关")));
        }
        // 状态到货 / 份数变化 / 调试开关变化 → 卡片高度变了，按钮要跟着重新摆
        if (this.minecraft != null) {
            layoutWidgets();
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        // 压暗由外层 extractRenderStateWithTooltipAndSubtitles 负责，这里不要再调 extractBackground
        int[] geo = geometry();
        int left = geo[0], top = geo[1], pw = geo[2], ph = geo[3];
        int cx = left + pw / 2;

        g.fill(left, top, left + pw, top + ph, COLOR_BG);
        g.outline(left, top, pw, ph, COLOR_BORDER);

        int y = top + PAD + 2;
        g.centeredText(this.font, Component.literal("多身控制面板"), cx, y, COLOR_TITLE);
        y += 16;

        MultibodyNetworking.StatePayload s = MultibodyClient.state();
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

        g.text(this.font, String.format("%d 具身体 · %s · 救场%s · 顺序%s",
                s.bodies().size(), s.revive() ? "复活" : "阵亡",
                s.damagePull() ? "开" : "关", s.randomOrder() ? "随机" : "轮转"),
            left + PAD, y, COLOR_TEXT);
        y += 11;
        g.text(this.font, String.format("周期 %s · %d 秒后切换",
                s.interval(), s.secondsUntilSwitch()),
            left + PAD, y, COLOR_DIM);
        y += 14;

        int nameW = 88;
        int barW = 72;
        int numX = left + PAD + nameW + barW + 10;
        for (MultibodyNetworking.BodyView v : s.bodies()) {
            String name = trim(v.slot() == 0 ? v.name() + "(你)" : v.name(), nameW);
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

        // 调试模式：把均分前后的关键数字摊在面板上（不开调试 HUD 时不占地方）
        MultibodyNetworking.SessionDebug d = s.debug();
        if (MultibodyClient.debugHudOn() && d != null) {
            int n = Math.max(1, s.bodies().size());
            g.text(this.font, String.format("启用前 生命%.2f 速度%.4f 方块%.2f 实体%.2f",
                    d.preMaxHealth(), d.preSpeed(), d.preBlockReach(), d.preEntityReach()),
                left + PAD, y, COLOR_DIM);
            y += ROW_H;
            g.text(this.font, String.format("理论 1/%d 生命%.3f 速度%.5f 方块%.3f 实体%.3f",
                    n, d.preMaxHealth() / n, d.preSpeed() / n,
                    d.preBlockReach() / n, d.preEntityReach() / n),
                left + PAD, y, COLOR_DIM);
            y += ROW_H;
        }

        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    /** 名字超出可用宽度就截断加省略号 */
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
