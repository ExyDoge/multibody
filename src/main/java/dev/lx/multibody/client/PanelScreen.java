package dev.lx.multibody.client;

import dev.lx.multibody.net.MultibodyNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;

/**
 * 多身控制面板。
 *
 * <p><b>1.9.0 重写：三页签 + 作用域徽章。</b>旧版把三排按钮平铺在一起——会话操作（低频）/
 * 玩法开关（中频）/ 客户端本地（更低频）权重完全相同，而周期、顺序这些真正常改的**根本改不了**。
 * 现在按"多久改一次"分层：状态（看）/ 玩法（常改）/ 高级（基本不动）。
 *
 * <p><b>为什么用页签而不是折叠面板</b>：原版 {@code Screen} 没有滚动容器，
 * 折叠面板一旦超过屏幕高度就会溢出、没有滚动条可救。页签让每屏高度可控。
 *
 * <p><b>列表不重排</b>：当前操控的那具用箭头标出来，而不是排到第一行。
 * 重排会让整份名单在每次切换时位移，玩家得重新找眼睛落点；固定顺序 + 箭头跳行，
 * 变化本身反而最显眼。
 *
 * <p><b>排版铁律</b>（1.7.0/1.7.2 的教训，别删）：所有几何来自同一个 {@link #geometry()}；
 * 按钮文案必须短（原版只裁不换行），解释放 Tooltip；宽度一律从 {@code font.width} 反推，
 * 不写死像素——GUI scale 改的是逻辑分辨率。
 */
public final class PanelScreen extends Screen {
    private static final int PANEL_W = 348;
    private static final int PAD = 10;
    private static final int BTN_H = 20;
    private static final int STEP_H = 16;
    private static final int ROW_H = 13;
    private static final int CONTROL_H = 18;

    private static final int COLOR_BG = 0xC8101014;
    private static final int COLOR_BORDER = 0xFF5A5A66;
    private static final int COLOR_TITLE = 0xFFFFFFFF;
    private static final int COLOR_TEXT = 0xFFD0D0D0;
    private static final int COLOR_DIM = 0xFF8A8A94;
    private static final int COLOR_WARN = 0xFFFFAA55;
    private static final int COLOR_HEALTH = 0xFFCC4444;
    private static final int COLOR_GOOD = 0xFF7FD07F;
    private static final int COLOR_BAR_BG = 0xFF303036;
    /** 页签选中下划线 / 强调元素（与血条红色、成功绿区分开） */
    private static final int COLOR_ACCENT = 0xFF6AA8E0;

    private static final int TAB_STATUS = 0;
    private static final int TAB_PLAY = 1;
    private static final int TAB_ADV = 2;
    private int tab = TAB_STATUS;

    // —— 页签按钮 ——
    private final Button[] tabButtons = new Button[3];

    // —— 状态页 ——
    private Button enableButton;
    private Button switchButton;
    private Button disableButton;

    // —— 玩法页 ——
    private Button intervalFixedButton;
    private Button intervalRandomButton;
    private Button intervalMinus;
    private Button intervalPlus;
    private Button intervalMaxMinus;
    private Button intervalMaxPlus;
    private Button orderTurnButton;
    private Button orderRandomButton;
    private Button reviveOnButton;
    private Button reviveOffButton;
    private Button pullOnButton;
    private Button pullOffButton;
    private Button suppressMinus;
    private Button suppressPlus;
    private Button warnMinus;
    private Button warnPlus;

    // —— 高级页 ——
    private Button essenceMinus;
    private Button essencePlus;
    private final Button[] advancedBools = new Button[4];
    private Button debugButton;
    private Button resetButton;

    // —— 底部（每页都有）——
    private Button closeButton;

    /** 每页的 widget，切换页签时统一显示/隐藏——避免"看不见但还能点"的幽灵按钮 */
    private final List<AbstractWidget> tabStatusWidgets = new ArrayList<>();
    private final List<AbstractWidget> tabPlayWidgets = new ArrayList<>();
    private final List<AbstractWidget> tabAdvWidgets = new ArrayList<>();

    /**
     * 页签按钮：用原版的 {@code widget/tab*} sprite 画，而不是自定义方块。
     *
     * <p>为什么要包一层：原版 {@code Button} 固定画 {@code widget/button}，
     * 而 jar 里**已经有** `tab / tab_highlighted / tab_selected / tab_selected_highlighted`
     * 四张 sprite（nine_slice，border 2/2/2/0）——直接复用就和「世界类型／自定义」那种
     * 按钮长得一模一样，也不必自己凑渐变和描边。
     */
    private static final class TabButton extends Button {
        private static final Identifier TAB = Identifier.withDefaultNamespace("widget/tab");
        private static final Identifier TAB_HL = Identifier.withDefaultNamespace("widget/tab_highlighted");
        private static final Identifier TAB_SEL = Identifier.withDefaultNamespace("widget/tab_selected");
        private static final Identifier TAB_SEL_HL =
            Identifier.withDefaultNamespace("widget/tab_selected_highlighted");

        private boolean selected;

        TabButton(int x, int y, int w, int h, Component msg, OnPress onPress) {
            super(x, y, w, h, msg, onPress, DEFAULT_NARRATION);
        }

        void setSelected(boolean v) {
            this.selected = v;
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            Identifier sprite = selected
                ? (isHoveredOrFocused() ? TAB_SEL_HL : TAB_SEL)
                : (isHoveredOrFocused() ? TAB_HL : TAB);
            g.blitSprite(RenderPipelines.GUI_TEXTURED, sprite, getX(), getY(), getWidth(), getHeight());
            this.extractDefaultLabel(g.textRendererForWidget(this,
                GuiGraphicsExtractor.HoveredTextEffects.NONE));
        }
    }

    PanelScreen() {
        super(Component.literal("多身控制面板"));
    }

    // ==================================================================
    // 几何
    // ==================================================================

    /** 卡片几何：{left, top, width, height}。按钮与卡片共用，改布局只改这一处。 */
    private int[] geometry() {
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        boolean active = s != null && s.active();
        int bodyRows = active ? s.bodies().size() : 1;

        int contentH = switch (tab) {
            case TAB_STATUS -> 30 + bodyRows * ROW_H + 6;
            case TAB_PLAY -> 6 * CONTROL_H + 12;
            default -> 10 * CONTROL_H + 14;
        };
        int ph = PAD + 14 + 16 + 8 + contentH + 8 + BTN_H + 8 + PAD;
        int pw = Math.min(PANEL_W, Math.max(240, this.width - 30));
        int left = (this.width - pw) / 2;
        int top = Math.max(6, (this.height - ph) / 2);
        return new int[]{left, top, pw, ph};
    }

    private static Tooltip tip(String text) {
        return Tooltip.create(Component.literal(text));
    }

    private static void place(AbstractWidget w, int x, int y, int width, int height) {
        if (w == null) {
            return;
        }
        w.setX(x);
        w.setY(y);
        w.setWidth(width);
        w.setHeight(height);
    }

    // ==================================================================
    // 构建
    // ==================================================================

    @Override
    protected void init() {
        tabStatusWidgets.clear();
        tabPlayWidgets.clear();
        tabAdvWidgets.clear();

        // ——— 页签 ———
        String[] names = {"状态", "玩法", "高级"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TabButton tb = new TabButton(0, 0, 100, STEP_H, Component.literal(names[i]),
                b -> switchTab(idx));
            tb.setTooltip(i == 2 ? tip("改完基本不动的开关、以及需要知道但很少改的信息。")
                : tip(i == 1 ? "常改的旋钮：周期、顺序、死亡路线、救场。"
                    : "看一眼现在什么状态。"));
            tabButtons[i] = addRenderableWidget(tb);
        }

        // ——— 状态页 ———
        enableButton = addRenderableWidget(Button.builder(Component.literal("开启…"),
                b -> MultibodyClient.openEnablePicker())
            .tooltip(tip("把属性、饥饿、背包格数平均分给多具身体。\n分得越多每具越弱，但能同时出现在多个地方。"))
            .build());
        switchButton = addRenderableWidget(Button.builder(Component.literal("切下一具"),
                b -> MultibodyClient.sendAction(MultibodyNetworking.ActionPayload.ACTION_SWITCH, 0))
            .tooltip(tip("立刻把控制权换到下一具身体。\n平时不用点——到时间会自动换，被打时也会自动换（救场开）。"))
            .build());
        disableButton = addRenderableWidget(Button.builder(Component.literal("关闭会话"),
                b -> MultibodyClient.sendAction(MultibodyNetworking.ActionPayload.ACTION_DISABLE, 0))
            .tooltip(tip("把分身收回来，属性合并回你自己。\n物品、经验不会丢，背包格数会恢复。"))
            .build());
        tabStatusWidgets.add(enableButton);
        tabStatusWidgets.add(switchButton);
        tabStatusWidgets.add(disableButton);

        // ——— 玩法页 ———
        intervalFixedButton = addRenderableWidget(Button.builder(Component.literal("固定"),
                b -> setIntervalMode(false))
            .tooltip(tip("每隔固定秒数换一次。"))
            .build());
        intervalRandomButton = addRenderableWidget(Button.builder(Component.literal("随机"),
                b -> setIntervalMode(true))
            .tooltip(tip("在最小值～最大值之间随机取一个间隔。\n更像「不知道什么时候会换」，也更难被怪卡节奏。"))
            .build());
        intervalMinus = addRenderableWidget(Button.builder(Component.literal("−"),
                b -> stepInterval(-1))
            .tooltip(tip("减少切换间隔（按住 Shift 一次 5 秒）。"))
            .build());
        intervalPlus = addRenderableWidget(Button.builder(Component.literal("+"),
                b -> stepInterval(1))
            .tooltip(tip("增加切换间隔（按住 Shift 一次 5 秒）。"))
            .build());
        intervalMaxMinus = addRenderableWidget(Button.builder(Component.literal("−"),
                b -> stepIntervalMax(-1))
            .tooltip(tip("减少随机上限。仅「随机」模式下可调。"))
            .build());
        intervalMaxPlus = addRenderableWidget(Button.builder(Component.literal("+"),
                b -> stepIntervalMax(1))
            .tooltip(tip("增加随机上限。仅「随机」模式下可调。"))
            .build());
        orderTurnButton = addRenderableWidget(Button.builder(Component.literal("轮转"),
                b -> setOrder(false))
            .tooltip(tip("按固定顺序 m1 → m2 → m3 …轮换。"))
            .build());
        orderRandomButton = addRenderableWidget(Button.builder(Component.literal("随机"),
                b -> setOrder(true))
            .tooltip(tip("每次随机挑一具（不会连续挑同一具）。"))
            .build());
        reviveOnButton = addRenderableWidget(Button.builder(Component.literal("复活"),
                b -> setRevive(true))
            .tooltip(tip("阵亡的分身在轮转到它时，在自己的床/重生点满状态回归。"))
            .build());
        reviveOffButton = addRenderableWidget(Button.builder(Component.literal("阵亡"),
                b -> setRevive(false))
            .tooltip(tip("那一份永久消失，原地留下属性残渣（拾取可继承一半）。\n只影响之后的死亡。"))
            .build());
        pullOnButton = addRenderableWidget(Button.builder(Component.literal("开"),
                b -> setDamagePull(true))
            .tooltip(tip("闲置分身挨打时，控制权立刻拽过去（等于帮你躲一下）。"))
            .build());
        pullOffButton = addRenderableWidget(Button.builder(Component.literal("关"),
                b -> setDamagePull(false))
            .tooltip(tip("挨打不换视角，只在计时器到点时轮转。"))
            .build());
        suppressMinus = addRenderableWidget(Button.builder(Component.literal("−"),
                b -> stepGlobalInt(MultibodyNetworking.ActionPayload.GI_PULL_SUPPRESS, -1))
            .tooltip(tip("减少每具身体的救场冷却（防止被连打时来回闪）。"))
            .build());
        suppressPlus = addRenderableWidget(Button.builder(Component.literal("+"),
                b -> stepGlobalInt(MultibodyNetworking.ActionPayload.GI_PULL_SUPPRESS, 1))
            .tooltip(tip("增加每具身体的救场冷却。"))
            .build());
        warnMinus = addRenderableWidget(Button.builder(Component.literal("−"),
                b -> stepGlobalInt(MultibodyNetworking.ActionPayload.GI_WARN_SECONDS, -1))
            .tooltip(tip("缩短切换前的提示窗口（0 = 不提示）。"))
            .build());
        warnPlus = addRenderableWidget(Button.builder(Component.literal("+"),
                b -> stepGlobalInt(MultibodyNetworking.ActionPayload.GI_WARN_SECONDS, 1))
            .tooltip(tip("延长切换前的提示窗口（0 = 不提示）。"))
            .build());
        tabPlayWidgets.add(intervalFixedButton);
        tabPlayWidgets.add(intervalRandomButton);
        tabPlayWidgets.add(intervalMinus);
        tabPlayWidgets.add(intervalPlus);
        tabPlayWidgets.add(intervalMaxMinus);
        tabPlayWidgets.add(intervalMaxPlus);
        tabPlayWidgets.add(orderTurnButton);
        tabPlayWidgets.add(orderRandomButton);
        tabPlayWidgets.add(reviveOnButton);
        tabPlayWidgets.add(reviveOffButton);
        tabPlayWidgets.add(pullOnButton);
        tabPlayWidgets.add(pullOffButton);
        tabPlayWidgets.add(suppressMinus);
        tabPlayWidgets.add(suppressPlus);
        tabPlayWidgets.add(warnMinus);
        tabPlayWidgets.add(warnPlus);

        // ——— 高级页 ———
        essenceMinus = addRenderableWidget(Button.builder(Component.literal("−"),
                b -> stepGlobalInt(MultibodyNetworking.ActionPayload.GI_ESSENCE_DESPAWN, -30))
            .tooltip(tip("缩短属性残渣在地上的存在时间（0 = 永不消失）。"))
            .build());
        essencePlus = addRenderableWidget(Button.builder(Component.literal("+"),
                b -> stepGlobalInt(MultibodyNetworking.ActionPayload.GI_ESSENCE_DESPAWN, 30))
            .tooltip(tip("延长属性残渣在地上的存在时间。"))
            .build());
        String[] boolNames = {"闲置也掉饥饿", "分身进 tab", "分身招幻翼", "睡觉跳过夜晚"};
        String[] boolTips = {
            "开：闲置分身照常消耗饥饿（会在世界里饿着）。\n关：它们始终保持满饥饿，不会饿死。",
            "开：分身出现在玩家列表（正版皮肤需要它）。\n关：从列表摘除——代价是只剩默认皮肤。",
            "开：分身不睡觉，失眠累积后会招来幻翼。\n关：定期清零失眠，世界更安静。",
            "开：你上床睡满 1 秒直接天亮（分身从不睡觉，否则单人永远等不到早晨）。",
        };
        int[] boolIds = {
            MultibodyNetworking.ActionPayload.GB_IDLE_HUNGER,
            MultibodyNetworking.ActionPayload.GB_SHOW_IN_TAB,
            MultibodyNetworking.ActionPayload.GB_WARN_PHANTOM,
            MultibodyNetworking.ActionPayload.GB_SLEEP_SKIP_NIGHT,
        };
        for (int i = 0; i < 4; i++) {
            final int id = boolIds[i];
            advancedBools[i] = addRenderableWidget(Button.builder(Component.literal(boolNames[i]),
                    b -> toggleGlobalBool(id))
                .tooltip(tip(boolTips[i]))
                .build());
            tabAdvWidgets.add(advancedBools[i]);
        }
        debugButton = addRenderableWidget(Button.builder(Component.literal("调试 HUD"),
                b -> { MultibodyClient.toggleDebugHud(); onState(); })
            .tooltip(tip("左上角显示精确数据：每具身体的属性基值、饥饿上限、背包格数、\n"
                + "启用前的原始值（均分的分母）、会话游标与倒计时。\n"
                + "排查用，平时关着；也影响饥饿条旁那行精确读数。"))
            .build());
        resetButton = addRenderableWidget(Button.builder(Component.literal("属性重置为原版…"),
                b -> MultibodyClient.confirmReset())
            .tooltip(tip("把四项属性拨回原版默认，并清除分身残留数据。\n"
                + "⚠ 需要先关闭会话；会弹二次确认。"))
            .build());
        tabAdvWidgets.add(essenceMinus);
        tabAdvWidgets.add(essencePlus);
        tabAdvWidgets.add(debugButton);
        tabAdvWidgets.add(resetButton);

        // ——— 底部 ———
        closeButton = addRenderableWidget(Button.builder(Component.literal("关闭"), b -> onClose())
            .tooltip(tip("只是关掉这个界面，不影响多身会话。"))
            .build());

        layoutWidgets();
        switchTab(tab);
    }

    private void switchTab(int idx) {
        this.tab = idx;
        layoutWidgets();
        onState();
    }

    // ==================================================================
    // 动作
    // ==================================================================

    private void setIntervalMode(boolean random) {
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        int min = s == null ? 15 : Math.max(1, s.intervalMinSec());
        int max = s == null ? 30 : Math.max(min, s.intervalMaxSec());
        MultibodyClient.sendCommand(random
            ? "multibody interval random " + min + " " + Math.max(min + 1, max)
            : "multibody interval fixed " + min);
        MultibodyClient.request();
    }

    private void stepInterval(int dir) {
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        if (s == null) {
            return;
        }
        int step = Math.max(1, (hasShiftDown() ? 5 : 1));
        int base = s.global().randomOrder() ? s.intervalMinSec() : s.intervalMinSec();
        int v = Math.clamp(base + dir * step, 1, 600);
        MultibodyClient.sendCommand(s.global().randomOrder()
            ? "multibody interval random " + v + " " + Math.max(v, s.intervalMaxSec())
            : "multibody interval fixed " + v);
        MultibodyClient.request();
    }

    private void stepIntervalMax(int dir) {
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        if (s == null) {
            return;
        }
        int step = Math.max(1, (hasShiftDown() ? 5 : 1));
        int max = Math.clamp(s.intervalMaxSec() + dir * step, s.intervalMinSec(), 600);
        MultibodyClient.sendCommand("multibody interval random " + s.intervalMinSec() + " " + max);
        MultibodyClient.request();
    }

    private static void setOrder(boolean random) {
        MultibodyClient.sendAction(MultibodyNetworking.ActionPayload.ACTION_SET_ORDER, random ? 1 : 0);
    }

    private static void setRevive(boolean on) {
        MultibodyClient.sendCommand("multibody revive " + (on ? "on" : "off"));
        MultibodyClient.request();
    }

    private static void setDamagePull(boolean on) {
        MultibodyClient.sendCommand("multibody damagepull " + (on ? "on" : "off"));
        MultibodyClient.request();
    }

    private static void stepGlobalInt(int keyId, int delta) {
        MultibodyClient.stepGlobalInt(keyId, delta);
    }

    private static void toggleGlobalBool(int keyId) {
        MultibodyClient.sendAction(MultibodyNetworking.ActionPayload.ACTION_TOGGLE_GLOBAL_BOOL, keyId);
    }

    private static boolean hasShiftDown() {
        return net.minecraft.client.Minecraft.getInstance().hasShiftDown();
    }

    // ==================================================================
    // 排版
    // ==================================================================

    /**
     * 按当前几何摆好 widget。
     * ⚠ 必须能被 {@link #onState()} 再调一次：{@code init()} 跑的时候状态快照往往还没到
     * （空态卡片矮），等状态到货卡片变高，按钮若停在旧位置就会飘到卡片外面。
     */
    private void layoutWidgets() {
        int[] geo = geometry();
        int left = geo[0], top = geo[1], pw = geo[2], ph = geo[3];
        int inner = pw - PAD * 2;
        int gap = 4;

        // 页签
        int tabW = (inner - gap * 2) / 3;
        int tabY = top + PAD;
        for (int i = 0; i < 3; i++) {
            place(tabButtons[i], left + PAD + (tabW + gap) * i, tabY, tabW, STEP_H);
        }

        int contentTop = tabY + STEP_H + 10;
        int bottomY = top + ph - PAD - BTN_H;
        place(closeButton, left + PAD + (inner - 84) / 2, bottomY, 84, BTN_H);

        // ——— 状态页：三个等宽按钮 ———
        int bw = (inner - gap * 2) / 3;
        place(enableButton, left + PAD, bottomY - BTN_H - 6, bw, BTN_H);
        place(switchButton, left + PAD + bw + gap, bottomY - BTN_H - 6, bw, BTN_H);
        place(disableButton, left + PAD + (bw + gap) * 2, bottomY - BTN_H - 6, bw, BTN_H);

        // ——— 玩法页：全宽行，每行一个控件组 ———
        int y = contentTop;
        int lblW = 62;
        int segW = 40;
        int stepW = 16;
        int valW = 42;
        int x0 = left + PAD + lblW;
        // 1 周期模式
        place(intervalFixedButton, x0, y, segW, STEP_H);
        place(intervalRandomButton, x0 + segW + 3, y, segW, STEP_H);
        y += CONTROL_H;
        // 2 周期值
        place(intervalMinus, x0, y, stepW, STEP_H);
        place(intervalPlus, x0 + stepW + valW + 3, y, stepW, STEP_H);
        // 随机上限的两个步进放在右边
        int rx = x0 + stepW * 2 + valW + 26;
        place(intervalMaxMinus, rx, y, stepW, STEP_H);
        place(intervalMaxPlus, rx + stepW + valW + 3, y, stepW, STEP_H);
        y += CONTROL_H;
        // 3 顺序
        place(orderTurnButton, x0, y, segW, STEP_H);
        place(orderRandomButton, x0 + segW + 3, y, segW, STEP_H);
        y += CONTROL_H;
        // 4 死亡路线
        place(reviveOnButton, x0, y, segW, STEP_H);
        place(reviveOffButton, x0 + segW + 3, y, segW, STEP_H);
        y += CONTROL_H;
        // 5 救场
        place(pullOnButton, x0, y, segW, STEP_H);
        place(pullOffButton, x0 + segW + 3, y, segW, STEP_H);
        y += CONTROL_H;
        // 6 救场冷却 + 预警（两列）
        place(suppressMinus, x0, y, stepW, STEP_H);
        place(suppressPlus, x0 + stepW + valW + 3, y, stepW, STEP_H);
        place(warnMinus, x0 + stepW * 2 + valW + 26, y, stepW, STEP_H);
        place(warnPlus, x0 + stepW * 3 + valW * 2 + 29, y, stepW, STEP_H);

        // ——— 高级页 ———
        y = contentTop;
        place(essenceMinus, left + PAD + lblW, y, stepW, STEP_H);
        place(essencePlus, left + PAD + lblW + stepW + valW + 3, y, stepW, STEP_H);
        y += CONTROL_H;
        int boolW = 96;
        for (int i = 0; i < 4; i++) {
            place(advancedBools[i], left + PAD + lblW, y, boolW, STEP_H);
            y += CONTROL_H;
        }
        place(debugButton, left + PAD + lblW, y, boolW, STEP_H);
        y += CONTROL_H;
        place(resetButton, left + PAD, y + 6, 132, STEP_H);
    }

    /**
     * 服务端推来新状态 / 面板刚打开 / 切页签：刷新文案与可用性。
     *
     * <p>🔴 **本方法必须给每一个控件调用一次 {@link #setEnabled}。**
     * 上一版只给 5 个按钮重算 active，其余直接 {@code active=false} 关掉就不再打开——
     * 表现为「切到别的页签再切回来，按钮全变成灰的」（用户实测）。
     * **漏掉任何一个控件 = 它就永久禁用。**
     */
    void onState() {
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        boolean active = s != null && s.active();
        MultibodyNetworking.GlobalView g = s == null ? null : s.global();
        boolean randomMode = s != null && s.intervalMaxSec() > s.intervalMinSec();
        boolean onPlay = tab == TAB_PLAY;
        boolean onAdv = tab == TAB_ADV;
        boolean onStatus = tab == TAB_STATUS;

        // ——— 页签本身永远可点 ———
        for (Button b : tabButtons) {
            setEnabled(b, true, true);
        }
        // 页签的选中态走 sprite（tab_selected），不用 ● 前缀
        for (int i = 0; i < 3; i++) {
            if (tabButtons[i] instanceof TabButton tb) {
                tb.setSelected(i == tab);
            }
        }
        setEnabled(closeButton, true, true);

        // ——— 状态页 ———
        if (enableButton != null) {
            enableButton.setMessage(Component.literal(active ? "改份数…" : "开启多身…"));
        }
        setEnabled(enableButton, onStatus, true);
        setEnabled(switchButton, onStatus, active && s != null && s.bodies().size() > 1);
        setEnabled(disableButton, onStatus, active);

        // ——— 玩法页 ———
        // 分段按钮用"● "前缀表示选中，不用 active（active 已经被"是否本页"占用了）
        markSelected(intervalFixedButton, !randomMode);
        markSelected(intervalRandomButton, randomMode);
        setEnabled(intervalFixedButton, onPlay, true);
        setEnabled(intervalRandomButton, onPlay, true);
        setEnabled(intervalMinus, onPlay, true);
        setEnabled(intervalPlus, onPlay, true);
        // 随机上限只在随机模式有意义
        setEnabled(intervalMaxMinus, onPlay, randomMode);
        setEnabled(intervalMaxPlus, onPlay, randomMode);

        if (g != null) {
            markSelected(orderTurnButton, !g.randomOrder());
            markSelected(orderRandomButton, g.randomOrder());
            markSelected(reviveOnButton, s.revive());
            markSelected(reviveOffButton, !s.revive());
            markSelected(pullOnButton, s.damagePull());
            markSelected(pullOffButton, !s.damagePull());
        }
        setEnabled(orderTurnButton, onPlay, true);
        setEnabled(orderRandomButton, onPlay, true);
        setEnabled(reviveOnButton, onPlay, true);
        setEnabled(reviveOffButton, onPlay, true);
        setEnabled(pullOnButton, onPlay, true);
        setEnabled(pullOffButton, onPlay, true);
        setEnabled(suppressMinus, onPlay, true);
        setEnabled(suppressPlus, onPlay, true);
        setEnabled(warnMinus, onPlay, true);
        setEnabled(warnPlus, onPlay, true);

        // ——— 高级页 ———
        setEnabled(essenceMinus, onAdv, true);
        setEnabled(essencePlus, onAdv, true);
        for (Button b : advancedBools) {
            setEnabled(b, onAdv, true);
        }
        if (g != null && advancedBools[0] != null) {
            advancedBools[0].setMessage(Component.literal("闲置掉饥饿 " + onOff(g.idleHunger())));
            advancedBools[1].setMessage(Component.literal("进 tab " + onOff(g.showInTab())));
            advancedBools[2].setMessage(Component.literal("招幻翼 " + onOff(g.warnPhantom())));
            advancedBools[3].setMessage(Component.literal("跳夜晚 " + onOff(g.sleepSkipNight())));
        }
        if (debugButton != null) {
            debugButton.setMessage(Component.literal("调试 HUD " + onOff(MultibodyClient.debugHudOn())));
        }
        setEnabled(debugButton, onAdv, true);
        // 重置要求无会话（有会话时摊分语义会打架，与 /multibody reset 的限制一致）
        setEnabled(resetButton, onAdv, !active);

        if (this.minecraft != null) {
            layoutWidgets();
        }
        applyTabVisible();
    }

    /**
     * 按当前页签显示/隐藏 widget —— **只管 visible，不管 active**。
     *
     * <p>active 全部由 {@link #setEnabled} 负责（"本页 && 业务条件"一次算完）。
     * 分成两步是因为 {@code AbstractWidget.mouseClicked} 只看 {@code isActive()}、
     * **不看 visible**（javap 实证），所以"隐藏"必须靠 active=false 兜住，
     * 而 active 的取值又必须同时考虑页签与业务条件——一处算清才不会被后面的覆盖。
     */
    private void applyTabVisible() {
        for (AbstractWidget w : tabStatusWidgets) {
            w.visible = tab == TAB_STATUS;
        }
        for (AbstractWidget w : tabPlayWidgets) {
            w.visible = tab == TAB_PLAY;
        }
        for (AbstractWidget w : tabAdvWidgets) {
            w.visible = tab == TAB_ADV;
        }
    }

    /**
     * 设置某个控件的"启用态"。
     *
     * <p>🔴 **这是唯一允许写 {@code active} 的地方。** 上一版直接
     * {@code w.active = false} 把非当前页签的控件关掉，而 {@link #onState()} 只给少数几个
     * 按钮重算 active —— 结果**离开一次页签，那些按钮就永久禁用**（用户实测：
     * 从别的面板切回来，连「开启多身」都点不了了）。
     *
     * <p>正确做法：启用态 = 本页签 && 业务条件。两个条件都集中在这里算，
     * 业务代码只声明"我这条在什么条件下可用"。
     */
    private void setEnabled(AbstractWidget w, boolean onTab, boolean businessOk) {
        if (w == null) {
            return;
        }
        w.active = onTab && businessOk;
    }

    /** 选中态只改颜色语义——不影响点击（点已选中的仍是幂等写回） */
    private static void markSelected(Button b, boolean selected) {
        if (b == null) {
            return;
        }
        b.setMessage(Component.literal(
            (selected ? "● " : "") + stripMark(b.getMessage().getString())));
    }

    private static String stripMark(String s) {
        return s.startsWith("● ") ? s.substring(2) : s;
    }

    private static String onOff(boolean v) {
        return v ? "开" : "关";
    }

    // ==================================================================
    // 绘制
    // ==================================================================

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        // 压暗由外层 extractRenderStateWithTooltipAndSubtitles 负责，这里不要再调 extractBackground
        int[] geo = geometry();
        int left = geo[0], top = geo[1], pw = geo[2], ph = geo[3];
        int cx = left + pw / 2;

        g.fill(left, top, left + pw, top + ph, COLOR_BG);
        g.outline(left, top, pw, ph, COLOR_BORDER);

        // 选中态由 TabButton 的 tab_selected sprite 表达，这里不再额外画下划线
        int tabY = top + PAD;

        int contentTop = tabY + STEP_H + 10;
        switch (tab) {
            case TAB_STATUS -> drawStatus(g, left, pw, contentTop, cx);
            case TAB_PLAY -> drawPlay(g, left, pw, contentTop);
            default -> drawAdvanced(g, left, pw, top, ph, contentTop);
        }

        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    private void drawStatus(GuiGraphicsExtractor g, int left, int pw, int y, int cx) {
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        if (s == null) {
            g.centeredText(this.font, Component.literal("正在读取状态…"), cx, y, COLOR_DIM);
            return;
        }
        if (!s.active()) {
            g.centeredText(this.font, Component.literal("当前没有启用中的多身会话"), cx, y, COLOR_WARN);
            g.centeredText(this.font, Component.literal("点下面的「开启多身…」开始"), cx, y + 13, COLOR_DIM);
            return;
        }

        // 概览行
        g.text(this.font, s.bodies().size() + " 具 · " + (s.revive() ? "复活" : "阵亡")
                + " · 救场" + onOff(s.damagePull()),
            left + PAD, y, COLOR_TEXT);
        // 倒计时进度条（比纯文字更容易一眼看出还剩多久）
        int barY = y + 11;
        int barW = pw - PAD * 2;
        int total = Math.max(1, s.intervalMaxSec() > 0 ? Math.max(s.intervalMinSec(), s.intervalMaxSec())
            : Math.max(1, s.secondsUntilSwitch()));
        float ratio = Math.clamp((float) s.secondsUntilSwitch() / total, 0f, 1f);
        String intervalLabel = s.intervalMaxSec() > s.intervalMinSec()
            ? s.intervalMinSec() + "~" + s.intervalMaxSec() + " 秒"
            : s.intervalMinSec() + " 秒/次";
        g.text(this.font, intervalLabel, left + PAD, barY, COLOR_DIM);
        int barX = left + PAD + 64;
        int barRight = left + pw - PAD - 34;
        if (barRight > barX) {
            g.fill(barX, barY + 1, barRight, barY + 6, COLOR_BAR_BG);
            int filled = Math.round((barRight - barX) * ratio);
            if (filled > 0) {
                g.fill(barX, barY + 1, barX + filled, barY + 6, COLOR_GOOD);
            }
        }
        g.text(this.font, s.secondsUntilSwitch() + "s",
            left + pw - PAD - 28, barY, COLOR_DIM);

        // 身体列表：**按 slot 固定排序**（服务端已排好），当前操控那具用 ▶ +「你」标出。
        // 顺序不动、只有箭头跳行 —— 这样每次切换的变化最容易被注意到。
        int rowY = y + 26;
        int markerW = 9;
        int nameW = 34;
        int barWid = 56;
        int hpX = left + PAD + markerW + nameW + barWid + 6;
        int foodX = hpX + 44;
        int capX = left + pw - PAD;
        for (MultibodyNetworking.BodyView v : s.bodies()) {
            boolean isSelf = v.self();
            if (isSelf) {
                g.text(this.font, "▶", left + PAD, rowY, COLOR_GOOD);
            }
            String name = isSelf ? "你" : "m" + v.slot();
            g.text(this.font, name, left + PAD + markerW, rowY,
                v.reviving() ? COLOR_DIM : (isSelf ? COLOR_GOOD : COLOR_TEXT));
            if (v.reviving()) {
                g.text(this.font, "待复活 · 轮到时回归",
                    left + PAD + markerW + nameW, rowY, COLOR_DIM);
            } else {
                int bx = left + PAD + markerW + nameW;
                drawBar(g, bx, rowY + 1, barWid, 6,
                    v.health() / Math.max(1f, v.maxHealth()), COLOR_HEALTH);
                // ⚠ 血量用整数格式：%.0f 吃 int 会抛在渲染线程把游戏炸掉（1.8.5 的教训）
                g.text(this.font, Math.round(v.health()) + "/" + Math.round(v.maxHealth()), hpX, rowY, COLOR_DIM);
                g.text(this.font, "饿" + v.food() + "/" + v.foodCap(), foodX, rowY, COLOR_DIM);
                String cap = "包" + Math.round(v.capacity()) + "格";
                g.text(this.font, cap, capX - this.font.width(cap), rowY, COLOR_DIM);
            }
            rowY += ROW_H;
        }
    }

    private void drawPlay(GuiGraphicsExtractor g, int left, int pw, int y) {
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        if (s == null) {
            return;
        }
        MultibodyNetworking.GlobalView gv = s.global();
        boolean random = s.intervalMaxSec() > s.intervalMinSec();
        int x = left + PAD;
        // 每行左侧标签，右侧宽度刚好留到卡片内边界
        label(g, "切换周期", x, y + CONTROL_H * 0);
        label(g, random ? "  范围" : "  间隔", x, y + CONTROL_H * 1);
        label(g, "切换顺序", x, y + CONTROL_H * 2);
        label(g, "死亡路线", x, y + CONTROL_H * 3);
        label(g, "受伤救场", x, y + CONTROL_H * 4);
        label(g, "冷却", x, y + CONTROL_H * 5 - 2);

        // 数值文本（按钮之间的空隙）
        int lblW = 62;
        int x0 = left + PAD + lblW;
        int stepW = 16, valW = 42;
        g.centeredText(this.font, Component.literal(s.intervalMinSec() + " 秒"),
            x0 + stepW + valW / 2 + 1, y + CONTROL_H + 4, COLOR_TEXT);
        int rx = x0 + stepW * 2 + valW + 26;
        if (random) {
            g.centeredText(this.font, Component.literal("~"),
                (x0 + stepW + valW + rx) / 2, y + CONTROL_H + 4, COLOR_DIM);
            g.centeredText(this.font, Component.literal(s.intervalMaxSec() + " 秒"),
                rx + stepW + valW / 2 + 1, y + CONTROL_H + 4, COLOR_TEXT);
        } else {
            g.centeredText(this.font, Component.literal("（固定）"),
                rx + stepW + valW / 2, y + CONTROL_H + 4, COLOR_DIM);
        }
        // 冷却 + 预警的数值
        g.centeredText(this.font, Component.literal(gv.damagePullSuppressSec() + " 秒"),
            x0 + stepW + valW / 2 + 1, y + CONTROL_H * 5 + 4, COLOR_TEXT);
        int wx = x0 + stepW * 2 + valW + 26;
        g.text(this.font, "预警", wx + stepW + valW + 12, y + CONTROL_H * 5 + 2, COLOR_DIM);
        g.centeredText(this.font, Component.literal(gv.warnSeconds() + " 秒"),
            wx + stepW * 2 + valW + 22, y + CONTROL_H * 5 + 4, COLOR_TEXT);

        // 作用域徽章：右下角统一说明，避免每个控件旁边都堆一个框
        scopeBadge(g, "周期 / 死亡路线 = 存档；顺序 / 冷却 / 预警 = 全局",
            left + PAD, y + CONTROL_H * 6 - 4, LEFT_BOTTOM);
    }

    private void drawAdvanced(GuiGraphicsExtractor g, int left, int pw, int top, int ph, int y) {
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        if (s == null) {
            return;
        }
        MultibodyNetworking.GlobalView gv = s.global();
        int x = left + PAD;
        label(g, "残渣存在", x, y);
        int lblW = 62;
        int x0 = left + PAD + lblW;
        int stepW = 16, valW = 42;
        g.centeredText(this.font, Component.literal(
                gv.essenceDespawnSec() == 0 ? "永不消失" : gv.essenceDespawnSec() + " 秒"),
            x0 + stepW + valW / 2 + 1, y + 4, COLOR_TEXT);

        // 属性池 / 保底（只读，指向 config）
        int infoY = y + CONTROL_H * 6 - 2;
        MultibodyNetworking.SessionConfig sc = s.sessionConfig();
        if (sc == null) {
            g.text(this.font, "属性池：无会话（按 config 下次生效）", x, infoY, COLOR_DIM);
            g.text(this.font, "保底：无会话", x, infoY + 11, COLOR_DIM);
        } else {
            String attrs = sc.splitAttrs().isEmpty() ? "无" : String.join(", ", sc.splitAttrs());
            g.text(this.font, "属性池：" + trim(attrs, pw - PAD * 2 - 40), x, infoY, COLOR_DIM);
            g.text(this.font, String.format("保底：血%.1f 速%.3f 块%.1f 实%.1f",
                    sc.floorMaxHealth(), sc.floorSpeed(), sc.floorBlockReach(), sc.floorEntityReach()),
                x, infoY + 11, COLOR_DIM);
        }
        scopeBadge(g, "以上「属性池 / 保底」是会话值，改 config 只影响下次开启",
            x, infoY + 24, LEFT_BOTTOM);
    }

    private static final int LEFT_BOTTOM = 0;

    private void label(GuiGraphicsExtractor g, String text, int x, int y) {
        g.text(this.font, text, x, y + 4, COLOR_DIM);
    }

    /** 作用域说明：一行小字，比每个控件旁边挂个框省地方，也更不容易看漏 */
    private void scopeBadge(GuiGraphicsExtractor g, String text, int x, int y, int align) {
        g.text(this.font, trim(text, 300), x, y, 0xFF6A6A76);
    }

    private void drawBar(GuiGraphicsExtractor g, int x, int y, int w, int h, float ratio, int color) {
        g.fill(x, y, x + w, y + h, COLOR_BAR_BG);
        int filled = Math.round(w * Math.clamp(ratio, 0f, 1f));
        if (filled > 0) {
            g.fill(x, y, x + filled, y + h, color);
        }
    }

    /** 文本超出可用宽度就截断加省略号 */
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

    @Override
    public boolean isPauseScreen() {
        return false; // 单机也别暂停世界——切人要看世界
    }
}