package dev.lx.multibody.client;

import dev.lx.multibody.MultibodyConfig;
import dev.lx.multibody.net.MultibodyNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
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
    /** 面板宽：从「最长一行内容能放下」反推，不靠猜 */
    /** 面板宽基准（固定值，不随分辨率放大） */
    private static final int PANEL_W_BASE = 420;
    private static final int MAX_PANEL_W = 560;
    private int panelW = 420;
    /** 面板留白（固定原版值） */
    private int pad = 14;
    /** 左侧标签列宽（"切换周期" 4 字 + 余量） */
    private int labelW = 72;
        /** 底部按钮高度（随逻辑高度增长） */
    private int btnH = 20;
    /** 单行控件高度（随逻辑高度增长；用户：scale 小时按钮偏扁） */
    private int stepH = 20;
    /** 页签高度：原版 tab sprite 的 nine_slice 设计高度就是 24，给低了文字会被上边框压住 */
    /** 页签高度：受原版 tab sprite 设计高度（24）约束，不随屏幕增长 */
    private int tabH = 22;
    /** 段按钮（固定/随机/轮转…）宽度：2 字 + 边距，从 font 反推太窄，固定一个够用的值 */
    /** 段按钮宽度：只要放得下 2 个汉字 + 左右内边距 */
    private static final int SEG_W = 46;
    /** ± 小按钮宽度 */
    private static final int PM_W = 20;
    /** 数值显示区宽度（"600 秒" / "（固定）"） */
    private static final int VAL_W = 64;
    /** 数字输入框宽度：够放 4 位数 + 内边距 */
    private static final int BOX_W = 46;
    /** 控件之间的固定间距 */
    private static final int GAP = 4;
    /** 状态页每具身体一行的高度 */
    private int rowH = 13;
    /** 行高：比控件高 6px，让"间距"的观感出来（用户反馈"间距调高一点"） */
    /** 行高：比控件高 6px，让"间距"的观感出来 */
    private int controlH = 26;
    /**
     * 切换周期的上界（秒）。
     *
     * <p>🔴 原来是 600，导致「固定 600s → 想切随机」永远失败：随机要求 max &gt; min，
     * 而 600 已是上界撑不开区间（用户实测「601 超出整数上界」）。
     */
    private static final int MAX_INTERVAL = 3600;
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
    /** 页签下方分隔线：取原版 tab sprite 边框的浅灰，才与按钮同色系 */
    private static final int COLOR_TAB_LINE = 0xFF8B8B8B;
    private static final int TAB_STATUS = 0;
    private static final int TAB_PLAY = 1;
    private static final int TAB_ADV = 2;
    private int tab = TAB_STATUS;
    /** 一行临时提示（操作被拒绝时的原因）。下次成功操作自动清空 */
    private String banner;

    // ——— 高级页：双栏（左栏选分组 / 右栏出控件，用户 2026-11-02 定）———
    private static final int ADV_GROUP_WORLD = 0;
    private static final int ADV_GROUP_ATTR = 1;
    /** 左栏分组按钮宽度 */
    private static final int ADV_LEFT_W = 84;
    /** 左栏分组按钮高度：比 stepH 高 4，两行之间才有空隙 */
    /** 左栏分组按钮高度：比 stepH 高 4，两行之间才有空隙 */
    private int advTabH = 24;
    /** 控件上方一行说明文字占的高度（label() 会在 y+4 处落笔，字高 9） */
    /** 控件上方一行说明文字占的高度（label() 会在 y+4 处落笔，字高 9） */
    private int rowLabelH = 14;
    /** 高级页右栏各块之间的行距 */
    /** 高级页右栏各块之间的行距 */
    private int rowGap = 6;
    /** 属性组里「标签 + 控件」同一行时，标签占的宽度（保底 4 字 / 属性池 3 字） */
    private static final int INLINE_LABEL_W = 46;
    /** 世界行为「残渣」那一行的标签文案（宽度按 font 实测，不写死） */
    private static final String WORLD_ROW_LABEL = "残渣存在时间";
    /** 「需先关闭会话」注释行高度（跟在「属性重置」按钮下方） */
    /** 「需先关闭会话」注释行高度（跟在「属性重置」按钮下方） */
    private int resetHintH = 11;
    /**
     * 紧凑档的控件高度。
     *
     * <p>🔴 高 GUI scale 下（用户实测 2560x1440 + guiScale=6 → 逻辑高度只有 240）
     * 标准 20px 的行高根本排不下：属性组自然高度 ≈167，可用只有 ≈118，溢出 49px，
     * 表现就是「恢复默认」和「关闭」叠在一起。此时把行高降到 14、行距降到 2，
     * 属性组降到 ≈94，就装得下了。14px 仍放得下 9px 的汉字，可读性没丢。
     *
     * <p>**判准：空间不足时先压「行高」，不要只压「行距」**——行距压到 0 也省不出
     * 20px×6 的空间，而控件本身才是大头。
     */
    /** 紧凑档行距 */
    /** 紧凑档玩法页行高（标准是 controlH=26） */
    /** 当前右栏显示哪一组 */
    private int advGroup = ADV_GROUP_WORLD;
    /** 高级页右栏顶边（layout 时算，绘制共用） */
    private int advTopY;
    /** 属性组的实际底边（layout 时算，供内容高度与贴底布局用） */
    private int attrBottomY;
    /** 调试模式按钮的绘制 y（layout 时算；贴高级页版面底部，紧跟关闭按钮上方） */
    private int debugY;
    /** 世界行为组：残渣行 label 的 y、两排开关第一排的 y */
    private int worldLabelY;
    private int boolTopY;
    /** 属性组：属性池 label 的 y、候选第一排的 y、两排保底的 y、默认/重置行的 y */
    private int poolLabelY;
    private int presetTopY;
    private int floorRowY0;
    private int floorRowY1;
    private int attrBtnRowY;
    /**
     * 高级页是否走「贴底布局」。
     *
     * <p>🔴 原版 {@code Screen} 没有滚动容器，内容超出可视区**没有任何救法**——
     * 1.9.0 早期在高级页做过滚轮，结果是「滚了看不到自己在哪、一半控件被裁掉」，
     * 比溢出还难用（用户 2026-11-02 实测反馈「这个滚动怪怪的」）。
     * 现在的策略：**不滚动**，右栏控件在可用高度内等距摊开；实在装不下才压缩行距，
     * 再装不下就让最底部那个（调试模式）让位——保证「关闭」按钮永远在最下面可点。
     */
    private boolean advCompact;
    /** 调试模式按钮是否被挤到了左栏下方（高 GUI scale 时的兜底位置） */
    private boolean debugLeftColumn;
    /**
     * 整块面板是否处于紧凑档（高 GUI scale 时逻辑分辨率装不下标准尺寸）。
     *
     * <p>🔴 这不是「高级页自己的事」：{@link #layoutWidgets()} 里三页共用同一块卡片高度，
     * 只要卡片被压小，**玩法页的 6 行 × controlH 也一样会溢出**（只是用户先看到的是高级页）。
     * 所以紧凑档是**面板级**的开关，玩法页与高级页一起降级。
     */
    /**
     * 本帧的面板留白参数。紧凑档会一起缩小——**卡片边框本身也占高度**，
     * 高 GUI scale 下光压内容还不够（实测差 17px，全在边框里）。
     */
    private int padV = 14;
    private int cPadV = 8;
    private int titleHV = 14;
    private int tabGapV = 8;
    private int btnGapV = 10;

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
    /** 左栏两个分组按钮（点击切换右栏内容） */
    private Button advWorldTab;
    private Button advAttrTab;
    private Button essenceMinus;
    private Button essencePlus;
    private final Button[] advancedBools = new Button[4];
    private Button debugButton;
    private Button dumpLayoutButton;
    private Button resetButton;

    // —— 高级页 / 属性分组（内联自原 AttrsScreen，改的是 config，只影响下次开启会话）——
    /**
     * 可均分的属性候选。
     *
     * <p>🔴 **判据不是「ID 存在」，是「玩家基值 ≠ 0 且不被原版覆写」**（用户 2026-11-01 纠正）：
     * armor 这类属性的玩家基值本来就是 0，护甲全靠装备的 modifier 往上加——
     * 把 0 分成 n 份还是 0，均分**没有任何意义**。luck 同理。
     *
     * <p>⚠ movement_speed 也非 0 且有实际影响，但它属于「四项基础 cap」，
     * 已在均分范围内，不需要也不应该重复列在这里。
     */
    private static final String[][] PRESETS = {
        {"攻击伤害", "minecraft:attack_damage"},
        {"跳跃力度", "minecraft:jump_strength"},
        {"重力", "minecraft:gravity"},
        {"体型", "minecraft:scale"},
        {"安全摔落", "minecraft:safe_fall_distance"},
        {"破坏速度", "minecraft:block_break_speed"},
    };
    /** 四项保底的行名（顺序与 floorBoxes / 绘制标签一一对应） */
    private static final String[] FLOOR_NAMES = {"生命保底", "移速保底", "方块距离", "实体距离"};
    private AttrPoolBox attrPoolBox;
    private final Button[] presetButtons = new Button[PRESETS.length];
    private final FloorBox[] floorBoxes = new FloorBox[4];
    private Button attrsDefaultButton;

    // —— 底部（每页都有）——
    private Button closeButton;

    /** 每页的 widget，切换页签时统一显示/隐藏——避免"看不见但还能点"的幽灵按钮 */
    // 数值输入框（EditBox）：**直接键入**，不用一下一下点 ±。
    // 用户 2026-11-01：「最好给每一个能调数值的东西留一个手动键入数值的方法，
    // 现在这个数值控制有点反人类，太累了」。± 保留做微调。
    private NumBox intervalMinBox;
    private NumBox intervalMaxBox;
    private NumBox suppressBox;
    private NumBox warnBox;
    private NumBox essenceBox;
    private int intervalSepX;
    /** 正在向输入框回填服务端值时置位，避免 responder 又发一轮命令（自我循环） */
    private boolean syncing;

    private final List<AbstractWidget> tabStatusWidgets = new ArrayList<>();
    private final List<AbstractWidget> tabPlayWidgets = new ArrayList<>();
    private final List<AbstractWidget> tabAdvWidgets = new ArrayList<>();
    /** 高级页右栏「世界行为」组的控件（applyTabVisible 按 advGroup 过滤） */
    private final List<AbstractWidget> advWorldWidgets = new ArrayList<>();
    /** 高级页右栏「属性」组的控件 */
    private final List<AbstractWidget> advAttrWidgets = new ArrayList<>();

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
    /**
     * 卡片几何：{left, top, width, height}。按钮与卡片共用，改布局只改这一处。
     *
     * <p>🔴 **三页用同一个高度**（取各页需要量的最大值）：
     * 用户反馈「可以统一一下三个页面的大小，元素居中，这样页面关系更连续」。
     * 每页各算各的高度会让切页签时整块卡片跳一下，很散。
     */
    /**
     * 卡片几何：{left, top, width, height}。按钮与卡片共用，改布局只改这一处。
     *
     * <p>🔴 **高度必须从「每页真实需要多少」算出来，不能写常量估算。**
     * 上一版 {@code advH = controlH * 5 + 96} 是猜的，实际内容只用到 4 行，
     * 而 {@code playH} 又更大 → 卡片按玩法页高度建，高级页只占上半屏、下半屏全空
     * （用户截图指出）。
     *
     * <p>三页取最大值保证切页签时卡片不跳（连续性）；但每个值本身要算准。
     */
    private int[] geometry() {
        // 🔴 尺寸一律用原版值（用户 2026-11-03 最终裁定：宁可滚动，不压缩控件）
        stepH = VANILLA_STEP_H;
        controlH = VANILLA_CONTROL_H;
        btnH = VANILLA_BTN_H;
        rowH = VANILLA_ROW_H;
        rowLabelH = VANILLA_ROW_LABEL_H;
        resetHintH = VANILLA_HINT_H;
        pad = VANILLA_PAD;
        rowGap = ADV_GAP;
        advTabH = stepH + 4;
        panelW = PANEL_W_BASE;
        labelW = 72;
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        boolean active = s != null && s.active();
        int bodyRows = active ? s.bodies().size() : 1;

        // ① 状态页：概览 13 + 进度条 14 + 每具一行 + 底部留白
        // ⚠ 每行高度必须与 drawStatus 里的 rowH 一致；待复活行同样占一行（不换行、不撑高）。
        int statusH = 13 + 14 + bodyRows * rowH + 8;
        // ② 玩法页：6 行控件 + 一行作用域说明（11px）
        int playH = 6 * controlH + 14;
        // ③ 高级页（双栏，**固定原版尺寸**，属性组超出则滚动）：
        //    世界行为 3 行，永远装得下
        //    属性组   7 行，用 ADV_MIN_VIEW_H 作为视口下限，多出来的靠滚动
        // 🔴 关键：属性组**不把全部内容算进卡片高度**——它自己滚动，
        //   否则内容越多卡片越高，又把屏幕撑爆（这正是之前压扁按钮的起因）。
        int advWorldH = ADV_STEP_H + ADV_GAP                    // 残渣行（标签内联，无额外 label 行）
            + (ADV_STEP_H + ADV_GAP) * 2;                       // 两排开关
        int advAttrH = ADV_MIN_VIEW_H;                          // 视口下限，不是内容全高
        int advH = Math.max(advWorldH, advAttrH)
            + ADV_GAP + ADV_STEP_H                              // 贴底的调试模式一行
            + 12;                                               // 与关闭按钮之间的呼吸

        int contentH = Math.max(Math.max(statusH, playH), advH);

        // 高度 = 页签栏 + 内容 + 关闭按钮（紧跟内容，不再沉底）
        // ⚠ 这里用**标准档**的 chrome 算「理想高度」；实际档位由 layoutWidgets 的
        //   全部用原版尺寸，装不下由各页的滚动逻辑消化。
        // ⚠ 必须与 layoutWidgets 的 contentH 公式**逐项相同**（标准档参数）：
        //   padV=pad / titleHV=14 / tabGapV=8 / cPadV=8 / btnGapV=10
        int ph = pad + 14 + tabH + 8 + contentH + 8 + btnH + 10 + pad;

        // 🔴 屏幕装不下时**压回屏幕内**（关闭按钮不许跑到屏幕外）。
        //   高 GUI scale（用户实测 2560x1440 + guiScale=6 → 逻辑高度仅 240）下这是常态。
        //
        //   ⚠ 这里只负责把**外框**压进屏幕；内容怎么降级由 {@link #layoutWidgets()}
        //     的档位求解器负责（它会按最终 contentH 反推行高/行距）。
        //     早期版本在这里预判「紧凑版内容高度」再定 ph，结果预判与实际布局漂移，
        //     表现为「判定装得下、实际叠一起」——**一处算两遍就一定会漂**。
        int maxPh = this.height - 12;
        if (ph > maxPh) {
            ph = Math.max(140, maxPh);
        }
        int pw = Math.min(panelW, Math.max(260, this.width - 30));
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
        advWorldWidgets.clear();
        advAttrWidgets.clear();

        // ——— 页签 ———
        String[] names = {"状态", "玩法", "高级"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            // ⚠ 页签高度必须给足：原版 tab sprite 的 nine_slice 设计高度是 24px，
            //   上次用 stepH(18) 时上边框压到文字（用户反馈"标题字有点小问题"）。
            TabButton tb = new TabButton(0, 0, 100, tabH, Component.literal(names[i]),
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

        // ——— 数值输入框（玩法页）———
        // 🔴 下界抬高时会"撞穿"上界。用户的实例：区间 [30,40] 改成 [90,100]，
        //   先输入 90 → 90 > 40，如果直接下发就成了 [90,90] = 固定模式，随机模式当场丢失。
        //   正确行为：**自动把上界顶到 下界+1**，保住随机模式，让玩家接着改上界。
        intervalMinBox = numberBox(1, MAX_INTERVAL, v -> {
            MultibodyNetworking.StatePayload s = MultibodyClient.state();
            if (s == null) {
                return;
            }
            int curMax = s.intervalMaxSec();
            boolean random = curMax > s.intervalMinSec();
            // 随机模式下，上界必须 > 新下界；不够就顶到 v+1（不超过上限）
            int newMax = random ? Math.max(curMax, Math.min(v + 1, MAX_INTERVAL)) : v;
            if (random && newMax <= v) {
                // 下界已经顶到 MAX_INTERVAL，无法维持随机
                banner = "下界已达上限 " + MAX_INTERVAL + " 秒，无法保持「随机」——先调小间隔";
                return;
            }
            banner = null;
            MultibodyClient.sendInterval(v, newMax);
        });
        intervalMaxBox = numberBox(1, MAX_INTERVAL, v -> {
            MultibodyNetworking.StatePayload s = MultibodyClient.state();
            if (s == null) {
                return;
            }
            int curMin = s.intervalMinSec();
            // 上界不能 <= 下界；撞上就把下界压到 v-1（同样为了保住随机模式）
            int newMin = v <= curMin ? Math.max(1, v - 1) : curMin;
            if (v <= 1) {
                banner = "上界至少要 2 秒才能构成区间";
                return;
            }
            banner = null;
            MultibodyClient.sendInterval(newMin, v);
        });
        suppressBox = numberBox(0, 60,
            v -> MultibodyClient.stepGlobalInt(MultibodyNetworking.ActionPayload.GI_PULL_SUPPRESS,
                v - currentGlobalInt(MultibodyNetworking.ActionPayload.GI_PULL_SUPPRESS)));
        warnBox = numberBox(0, 60,
            v -> MultibodyClient.stepGlobalInt(MultibodyNetworking.ActionPayload.GI_WARN_SECONDS,
                v - currentGlobalInt(MultibodyNetworking.ActionPayload.GI_WARN_SECONDS)));
        tabPlayWidgets.add(intervalMinBox);
        tabPlayWidgets.add(intervalMaxBox);
        tabPlayWidgets.add(suppressBox);
        tabPlayWidgets.add(warnBox);

        // ——— 数值输入框（高级页）———
        essenceBox = numberBox(0, 3600,
            v -> MultibodyClient.stepGlobalInt(MultibodyNetworking.ActionPayload.GI_ESSENCE_DESPAWN,
                v - currentGlobalInt(MultibodyNetworking.ActionPayload.GI_ESSENCE_DESPAWN)));
        tabAdvWidgets.add(essenceBox);

        // ——— 高级页：左栏分组按钮（点击切换右栏内容）———
        advWorldTab = addRenderableWidget(Button.builder(Component.literal("世界行为"),
                b -> setAdvGroup(ADV_GROUP_WORLD))
            .tooltip(tip("残渣存在时间、四个世界行为开关。"))
            .build());
        advAttrTab = addRenderableWidget(Button.builder(Component.literal("属性"),
                b -> setAdvGroup(ADV_GROUP_ATTR))
            .tooltip(tip("哪些属性参与均分、每具身体的保底值。\n改动只影响下次开启会话。"))
            .build());
        tabAdvWidgets.add(advWorldTab);
        tabAdvWidgets.add(advAttrTab);

        // ——— 高级页 ———
        essenceMinus = addRenderableWidget(Button.builder(Component.literal("−"),
                b -> stepGlobalInt(MultibodyNetworking.ActionPayload.GI_ESSENCE_DESPAWN, -30))
            .tooltip(tip("缩短属性残渣在地上的存在时间（0 = 永不消失）。"))
            .build());
        essencePlus = addRenderableWidget(Button.builder(Component.literal("+"),
                b -> stepGlobalInt(MultibodyNetworking.ActionPayload.GI_ESSENCE_DESPAWN, 30))
            .tooltip(tip("延长属性残渣在地上的存在时间。"))
            .build());
        String[] boolNames = {"闲置掉饥饿", "进 tab", "招幻翼", "跳夜晚"};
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
        debugButton = addRenderableWidget(Button.builder(Component.literal("调试模式"),
                b -> { MultibodyClient.toggleDebugHud(); onState(); })
            .tooltip(tip("左上角显示精确数据：每具身体的属性基值、饥饿上限、背包格数、\n"
                + "启用前的原始值（均分的分母）、会话游标与倒计时。\n"
                + "排查用，平时关着；也影响饥饿条旁那行精确读数。"))
            .build());
        // 「导出布局」：F9 的替代入口（用户实测「没看到文件」，说明隐藏快捷键不可靠）
        dumpLayoutButton = addRenderableWidget(Button.builder(Component.literal("导出布局"),
                b -> dumpLayout())
            .tooltip(tip("把当前所有控件的实际位置导出成 multibody-layout.json，\n"
                + "放到游戏目录下。配合 tools/ui-layout-check/check.js 做排版自检。"))
            .build());
        tabAdvWidgets.add(dumpLayoutButton);

        resetButton = addRenderableWidget(Button.builder(Component.literal("属性重置为原版…"),
                b -> MultibodyClient.confirmReset())
            .tooltip(tip("把四项属性拨回原版默认，并清除分身残留数据。\n"
                + "⚠ 需要先关闭会话；会弹二次确认。"))
            .build());
        tabAdvWidgets.add(essenceMinus);
        tabAdvWidgets.add(essencePlus);
        tabAdvWidgets.add(debugButton);
        tabAdvWidgets.add(resetButton);

        // ——— 高级页 / 属性分组：内联自原 AttrsScreen（不再跳子页）———
        // ⚠ 这里读的是 MultibodyConfig（config 语义：只管下次开会话），**不读** StatePayload 快照。
        MultibodyConfig cfg = MultibodyConfig.get();

        attrPoolBox = addRenderableWidget(new AttrPoolBox(this.font));
        attrPoolBox.setMaxLength(200);
        attrPoolBox.setValue(String.join(", ", cfg.splitAttributes()));
        attrPoolBox.setTooltip(tip(
            "参与均分的属性 ID，逗号分隔。留空 = 只均分四项基础属性。\n"
                + "四项基础（生命/移速/双方块与实体交互距离）永远均分，不用写在这里。"));
        tabAdvWidgets.add(attrPoolBox);

        for (int i = 0; i < PRESETS.length; i++) {
            final String id = PRESETS[i][1];
            final String label = PRESETS[i][0];
            presetButtons[i] = addRenderableWidget(Button.builder(
                    Component.literal(label), b -> togglePreset(id))
                .tooltip(tip(id + "\n点击加入 / 移出属性池。"))
                .build());
            tabAdvWidgets.add(presetButtons[i]);
        }
        refreshPresetMarks();

        double[] floors = {cfg.floorMaxHealth(), cfg.floorSpeed(),
            cfg.floorBlockReach(), cfg.floorEntityReach()};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            // ⚠ 不用 AttrsScreen 的 setResponder 热提交：输入过程中的中间值非法
            //   （清空重打时先出现空串/单字符），必须「停止输入 500ms / 回车 / 失焦」才提交。
            FloorBox box = addRenderableWidget(new FloorBox(this.font, idx));
            box.setMaxLength(8);
            box.setValue(trimZeros(floors[i]));
            box.setTooltip(tip("均分后每具身体这一项至少保留多少。\n不会超过原版默认值。"));
            floorBoxes[i] = box;
            tabAdvWidgets.add(box);
        }

        attrsDefaultButton = addRenderableWidget(Button.builder(Component.literal("恢复默认"),
                b -> restoreAttrDefaults())
            .tooltip(tip("属性池清空、四项保底回到内置默认。"))
            .build());
        tabAdvWidgets.add(attrsDefaultButton);

        // —— 分组成员登记（applyTabVisible 按这个过滤）——
        advWorldWidgets.add(essenceMinus);
        advWorldWidgets.add(essencePlus);
        advWorldWidgets.add(essenceBox);
        for (Button b : advancedBools) {
            advWorldWidgets.add(b);
        }
        advAttrWidgets.add(attrPoolBox);
        for (Button b : presetButtons) {
            advAttrWidgets.add(b);
        }
        for (EditBox b : floorBoxes) {
            advAttrWidgets.add(b);
        }
        advAttrWidgets.add(attrsDefaultButton);
        advAttrWidgets.add(resetButton);
        advAttrWidgets.add(dumpLayoutButton);


        // ——— 底部 ———
        closeButton = addRenderableWidget(Button.builder(Component.literal("关闭"), b -> onClose())
            .tooltip(tip("只是关掉这个界面，不影响多身会话。"))
            .build());

        layoutWidgets();
        switchTab(tab);
    }

    /** 切换高级页右栏分组（世界行为 / 属性） */
    private void setAdvGroup(int group) {
        // 切分组前先让**所有**高级页输入框失焦：被隐藏的 EditBox 若仍持有焦点，
        // 键盘输入会继续打进看不见的框里（失焦顺带触发一次提交）。
        if (advGroup != group) {
            blurAdvBoxes();
        }
        this.advGroup = group;
        layoutWidgets();
        onState();
    }

    /** 让高级页所有输入框失焦（各自 setFocused 里会提交一次） */
    private void blurAdvBoxes() {
        if (essenceBox != null && essenceBox.isFocused()) {
            essenceBox.setFocused(false);
        }
        if (attrPoolBox != null && attrPoolBox.isFocused()) {
            attrPoolBox.setFocused(false);
        }
        for (FloorBox b : floorBoxes) {
            if (b != null && b.isFocused()) {
                b.setFocused(false);
            }
        }
    }

    private void switchTab(int idx) {
        if (tab == TAB_ADV && idx != TAB_ADV) {
            blurAdvBoxes();
        }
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
        if (!random) {
            MultibodyClient.sendInterval(min, min);
            return;
        }
        // 切随机：区间必须真的撑得开。min 已在上界时**明确告诉玩家**，而不是静默失败。
        if (min >= MAX_INTERVAL) {
            banner = "间隔已是上限 " + MAX_INTERVAL + " 秒，无法再切「随机」——先把间隔调小一点";
            return;
        }
        banner = null;
        MultibodyClient.sendInterval(min, Math.max(min + 1, max));
    }

    private void stepInterval(int dir) {
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        if (s == null) {
            return;
        }
        // 🔴 模式判据是 **intervalMax > intervalMin**，不是 global().randomOrder()——
        //   后者是「切换顺序：轮转/随机」，与「周期是固定/随机」是两个互不相干的开关。
        //   1.9.0 首测踩过：拿 randomOrder 当判据 → 顺序设成随机后，调间隔会把周期也顶成随机。
        boolean randomMode = s.intervalMaxSec() > s.intervalMinSec();
        int step = hasShiftDown() ? 5 : 1;
        int v = Math.clamp(s.intervalMinSec() + dir * step, 1, MAX_INTERVAL);
        if (randomMode) {
            int max = Math.max(v, s.intervalMaxSec());
            MultibodyClient.sendInterval(v, max);
        } else {
            MultibodyClient.sendInterval(v, v);
        }
    }

    private void stepIntervalMax(int dir) {
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        if (s == null) {
            return;
        }
        int step = hasShiftDown() ? 5 : 1;
        int max = Math.clamp(s.intervalMaxSec() + dir * step, s.intervalMinSec() + 1, MAX_INTERVAL);
        MultibodyClient.sendInterval(s.intervalMinSec(), max);
    }

    private static void setOrder(boolean random) {
        MultibodyClient.sendAction(MultibodyNetworking.ActionPayload.ACTION_SET_ORDER, random ? 1 : 0);
    }

    private static void setRevive(boolean on) {
        // 走 action 而不是命令：命令会往聊天栏回执，面板连点几下就刷屏（用户两轮实测）。
        MultibodyClient.sendAction(MultibodyNetworking.ActionPayload.ACTION_SET_REVIVE, on ? 1 : 0);
    }

    private static void setDamagePull(boolean on) {
        MultibodyClient.sendAction(MultibodyNetworking.ActionPayload.ACTION_SET_DAMAGE_PULL, on ? 1 : 0);
    }

    private static void stepGlobalInt(int keyId, int delta) {
        MultibodyClient.stepGlobalInt(keyId, delta);
    }

    private static void toggleGlobalBool(int keyId) {
        MultibodyClient.sendAction(MultibodyNetworking.ActionPayload.ACTION_TOGGLE_GLOBAL_BOOL, keyId);
    }

    /**
     * 造一个只接受数字的输入框，失焦或回车时提交。
     *
     * <p>为什么用 {@code EditBox} 而不是滑块：周期范围 1–600 秒，滑块拖不到精确值，
     * 而且纵向空间更贵。± 按钮保留做微调，输入框负责"一下跳到某个值"。
     */
    private NumBox numberBox(int min, int max, java.util.function.IntConsumer onCommit) {
        NumBox box = addRenderableWidget(new NumBox(this.font, min, max, onCommit));
        box.setMaxLength(4);
        return box;
    }

    /**
     * 数字输入框：**失焦 / 回车才提交**，输入过程中不生效。
     *
     * <p>🔴 为什么不能边打字边提交（用户实测）：把随机区间改成 90–100 时先键入 "1" ——
     * 此刻 1 &lt; 90，被立刻钳成 1 并下发，服务端快照又把它覆盖回输入框，后面的 "00" 打不进去。
     * **凡是「输入过程中间值非法」的字段，都不能热生效。**
     *
     * <p>⚠ 回车判定用 {@code InputWithModifiers.isConfirmation()}：
     * {@code org.lwjgl} 不在编译类路径上，不能比 GLFW 键码。
     */
    final class NumBox extends EditBox {
        private final int min;
        private final int max;
        private final java.util.function.IntConsumer onCommit;

        NumBox(net.minecraft.client.gui.Font font, int min, int max,
               java.util.function.IntConsumer onCommit) {
            super(font, 0, 0, BOX_W, stepH, Component.literal(""));
            this.min = min;
            this.max = max;
            this.onCommit = onCommit;
        }

        @Override
        public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
            boolean handled = super.keyPressed(event);
            // 🔴 不能只靠 isConfirmation()：它比的是 input()==40，而 input() 是**翻译后的键值**，
            //   回车在这里未必是 40（用户实测「按 enter 没反应」）。
            //   改为同时看 shortcutKey()（原始 keycode）与常见回车码，任一命中即提交。
            int sc = event.shortcutKey();
            if (event.isConfirmation() || sc == 257 || sc == 335 || sc == 40) {
                commit();
            }
            return handled;
        }

        @Override
        public void setFocused(boolean focused) {
            boolean was = isFocused();
            super.setFocused(focused);
            if (was && !focused) {
                commit();
            }
        }

        @Override
        public boolean charTyped(net.minecraft.client.input.CharacterEvent event) {
            boolean r = super.charTyped(event);
            // 记下最后一次编辑时刻：停止输入 500ms 后由 Screen.tick 自动提交。
            lastEditAt = System.currentTimeMillis();
            return r;
        }

        /** 最后一次编辑的时间戳（毫秒） */
        long lastEditAt;

        /** 停止输入超过阈值 → 该提交了 */
        boolean pendingCommit() {
            return isFocused() && lastEditAt > 0
                && System.currentTimeMillis() - lastEditAt > 500;
        }

        /** 外部可调用（Screen 在点空白 / 关屏 / 轮询时主动提交） */
        void commitNow() {
            commit();
        }

        private void commit() {
            lastEditAt = 0;
            int v;
            try {
                v = Integer.parseInt(getValue().trim());
            } catch (NumberFormatException e) {
                rollback();
                return;
            }
            v = Math.clamp(v, min, max);
            onCommit.accept(v);
            syncing = true;
            try {
                setValue(Integer.toString(v));
            } finally {
                syncing = false;
            }
        }

        private void rollback() {
            MultibodyNetworking.StatePayload st = MultibodyClient.state();
            syncBoxes(st, st == null ? null : st.global());
        }
    }

    /**
     * 属性池输入框：与 {@link FloorBox} 同一套提交时机（停止输入 500ms / 回车 / 失焦）。
     *
     * <p>为什么不用 {@code setResponder} 热提交：每敲一个字符都会把半成品写进 config，
     * 打到 "minecraft:attack_da" 时中途的非法 ID 也会被存一次；而且 {@code setValue}
     * 回填又触发 responder，容易自激。
     */
    final class AttrPoolBox extends EditBox {
        long lastEditAt;

        AttrPoolBox(net.minecraft.client.gui.Font font) {
            super(font, 0, 0, BOX_W, stepH, Component.literal(""));
        }

        @Override
        public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
            boolean handled = super.keyPressed(event);
            int sc = event.shortcutKey();
            if (event.isConfirmation() || sc == 257 || sc == 335 || sc == 40) {
                lastEditAt = 0;
                commitAttrs();
            }
            return handled;
        }

        @Override
        public void setFocused(boolean focused) {
            boolean was = isFocused();
            super.setFocused(focused);
            if (was && !focused) {
                lastEditAt = 0;
                commitAttrs();
            }
        }

        @Override
        public boolean charTyped(net.minecraft.client.input.CharacterEvent event) {
            boolean r = super.charTyped(event);
            lastEditAt = System.currentTimeMillis();
            return r;
        }

        boolean pendingCommit() {
            return isFocused() && lastEditAt > 0
                && System.currentTimeMillis() - lastEditAt > 500;
        }

        void commitNow() {
            lastEditAt = 0;
            commitAttrs();
        }
    }

    /**
     * 保底值输入框：与 {@link NumBox} 同一套提交时机（停止输入 500ms / 回车 / 失焦），
     * 但读写的是 {@link MultibodyConfig}（config 语义，只影响下次开启会话）。
     *
     * <p>🔴 为什么不能用 AttrsScreen 原来的 {@code setResponder} 热提交：
     * 清空重打时中间值先出现 ""、再出现 "1"，空串解析失败会被忽略，但 "1" 是合法值——
     * 一按下第一个字符就把保底改成 1，后面的 "2.5" 打不进去（与 NumBox 的教训同源）。
     */
    final class FloorBox extends EditBox {
        private final int idx;
        long lastEditAt;

        FloorBox(net.minecraft.client.gui.Font font, int idx) {
            super(font, 0, 0, BOX_W, stepH, Component.literal(""));
            this.idx = idx;
        }

        @Override
        public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
            boolean handled = super.keyPressed(event);
            int sc = event.shortcutKey();
            if (event.isConfirmation() || sc == 257 || sc == 335 || sc == 40) {
                commit();
            }
            return handled;
        }

        @Override
        public void setFocused(boolean focused) {
            boolean was = isFocused();
            super.setFocused(focused);
            if (was && !focused) {
                commit();
            }
        }

        @Override
        public boolean charTyped(net.minecraft.client.input.CharacterEvent event) {
            boolean r = super.charTyped(event);
            lastEditAt = System.currentTimeMillis();
            return r;
        }

        boolean pendingCommit() {
            return isFocused() && lastEditAt > 0
                && System.currentTimeMillis() - lastEditAt > 500;
        }

        void commitNow() {
            commit();
        }

        private void commit() {
            lastEditAt = 0;
            double v;
            try {
                v = Double.parseDouble(getValue().trim());
            } catch (NumberFormatException e) {
                // 打不出合法数就回填当前 config 值，别把半成品留在框里
                setValue(trimZeros(currentFloor(idx)));
                return;
            }
            applyFloor(idx, v);
            setValue(trimZeros(currentFloor(idx)));
        }
    }

    /** 当前某项保底的 config 值 */
    private static double currentFloor(int idx) {
        MultibodyConfig cfg = MultibodyConfig.get();
        return switch (idx) {
            case 0 -> cfg.floorMaxHealth();
            case 1 -> cfg.floorSpeed();
            case 2 -> cfg.floorBlockReach();
            default -> cfg.floorEntityReach();
        };
    }

    private static void applyFloor(int idx, double v) {
        MultibodyConfig cfg = MultibodyConfig.get();
        switch (idx) {
            case 0 -> cfg.setDouble("max_health", Math.clamp(v, 0.5, 20.0));
            case 1 -> cfg.setDouble("speed", Math.clamp(v, 0.005, 0.10));
            case 2 -> cfg.setDouble("block_reach", Math.clamp(v, 0.5, 4.5));
            default -> cfg.setDouble("entity_reach", Math.clamp(v, 0.5, 3.0));
        }
    }

    /** 点击候选按钮：已在池子里就移除，否则加入 */
    private void togglePreset(String id) {
        List<String> cur = new ArrayList<>(MultibodyConfig.get().splitAttributes());
        if (cur.contains(id)) {
            cur.remove(id);
        } else {
            cur.add(id);
        }
        MultibodyConfig.get().setList("split_attributes", cur);
        attrPoolBox.setValue(String.join(", ", cur));
        refreshPresetMarks();
    }

    /** 候选按钮上的 +/− 标记跟着属性池走 */
    private void refreshPresetMarks() {
        List<String> cur = MultibodyConfig.get().splitAttributes();
        for (int i = 0; i < PRESETS.length; i++) {
            if (presetButtons[i] == null) {
                continue;
            }
            boolean on = cur.contains(PRESETS[i][1]);
            presetButtons[i].setMessage(Component.literal(
                (on ? "\u00a7a+ " : "\u00a77  ") + PRESETS[i][0]));
        }
    }

    /** 提交属性池文本框（失焦 / 回车 / 停止输入） */
    private void commitAttrs() {
        String raw = attrPoolBox.getValue().trim();
        List<String> out = new ArrayList<>();
        if (!raw.isEmpty()) {
            for (String part : raw.split("[,，\\s]+")) {
                String id = part.trim();
                if (!id.isEmpty() && !out.contains(id)) {
                    // 容错：没写命名空间的补 minecraft:
                    out.add(id.contains(":") ? id : "minecraft:" + id);
                }
            }
        }
        MultibodyConfig.get().setList("split_attributes", out);
        attrPoolBox.setValue(String.join(", ", out));
        refreshPresetMarks();
    }

    /** 「恢复默认」：属性池清空、四项保底回内置默认，并把控件回填 */
    private void restoreAttrDefaults() {
        MultibodyConfig cfg = MultibodyConfig.get();
        cfg.setList("split_attributes", List.of());
        cfg.setDouble("max_health", 1.0);
        cfg.setDouble("speed", 0.03);
        cfg.setDouble("block_reach", 1.5);
        cfg.setDouble("entity_reach", 1.0);
        attrPoolBox.setValue("");
        for (int i = 0; i < 4; i++) {
            floorBoxes[i].setValue(trimZeros(currentFloor(i)));
        }
        refreshPresetMarks();
    }

    /** 去掉小数尾零（1.500 → 1.5，1.000 → 1） */
    private static String trimZeros(double v) {
        String s = String.format("%.3f", v);
        while (s.contains(".") && s.endsWith("0")) {
            s = s.substring(0, s.length() - 1);
        }
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }

    /**
     * 把服务端快照回填进输入框。
     *
     * <p>🔴 {@code syncing} 必须包住整个回填过程：{@code EditBox.setValue} 会触发 responder，
     * responder 又会发命令改服务端，服务端再推新快照 → 回填 → 无限循环。
     * 这是"UI ↔ 数据双向绑定"的经典坑。
     */
    private void syncBoxes(MultibodyNetworking.StatePayload s, MultibodyNetworking.GlobalView g) {
        if (g == null) {
            return;
        }
        syncing = true;
        try {
            setBox(intervalMinBox, s == null ? -1 : s.intervalMinSec());
            setBox(intervalMaxBox, s == null || s.intervalMaxSec() <= s.intervalMinSec()
                ? -1 : s.intervalMaxSec());
            setBox(suppressBox, g.damagePullSuppressSec());
            setBox(warnBox, g.warnSeconds());
            setBox(essenceBox, g.essenceDespawnSec());
        } finally {
            syncing = false;
        }
    }

    private void setBox(EditBox box, int value) {
        if (box == null) {
            return;
        }
        // 保持焦点时不回填：玩家可能正打到一半，被覆盖会很难受
        if (box.isFocused()) {
            return;
        }
        String text = value < 0 ? "" : Integer.toString(value);
        if (!text.equals(box.getValue())) {
            box.setValue(text);
        }
    }

    /** 当前某个全局整型键的值（用于算出"改成目标值需要 step 多少"） */
    private static int currentGlobalInt(int keyId) {
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        if (s == null) {
            return 0;
        }
        MultibodyNetworking.GlobalView g = s.global();
        return switch (keyId) {
            case MultibodyNetworking.ActionPayload.GI_WARN_SECONDS -> g.warnSeconds();
            case MultibodyNetworking.ActionPayload.GI_PULL_SUPPRESS -> g.damagePullSuppressSec();
            case MultibodyNetworking.ActionPayload.GI_ESSENCE_DESPAWN -> g.essenceDespawnSec();
            default -> 0;
        };
    }

    private static boolean hasShiftDown() {
        return net.minecraft.client.Minecraft.getInstance().hasShiftDown();
    }

    // ==================================================================
    // 排版
    // ==================================================================

    /**
     * **全部页面统一原版尺寸**（2026-11-03 用户最终裁定）。
     *
     * <p>历史：先做过「尺寸跟逻辑分辨率走的六档」，用户实测六遍后否决——
     * 「参考原版 UI 尺寸，风险最小。6 的压扁是没办法，但其它相应的其实不需要拉高高度」。
     * 随后做「原版 + 紧凑」两档，用户又补充：「另外两个面板也能改」，
     * 即**状态页与玩法页也不必压扁，装不下就滚动**。
     *
     * <p>🔴 根因：**文字高度恒定 9px**，不随分辨率变。控件被压到 14px 时
     * 「控件高 / 文字高」只剩 1.56x（原版是 2.2x），视觉上会「挤」。
     * **判准：宁可让内容滚动，也不要压缩控件尺寸。**
     *
     * <p>所以现在**没有任何尺寸档**——stepH/controlH/btnH 永远是原版值，
     * 装不下由各页自己的滚动逻辑消化。
     */
    private static final int VANILLA_STEP_H = 20;
    private static final int VANILLA_CONTROL_H = 26;
    private static final int VANILLA_BTN_H = 20;
    private static final int VANILLA_ROW_H = 13;
    private static final int VANILLA_ROW_LABEL_H = 14;
    private static final int VANILLA_HINT_H = 11;
    private static final int VANILLA_PAD = 14;

    // —— 高级页专用尺寸（用户 2026-11-03 裁定：世界行为永远装得下，属性组装不下就滚动）——
    /** 高级页单行控件高：**固定原版 20px**，不参与任何降级 */
    private static final int ADV_STEP_H = 20;
    /** 高级页行距 */
    private static final int ADV_GAP = 5;
    /** 高级页标签行高 */
    private static final int ADV_LABEL_H = 14;
    /** 高级页注脚行高 */
    private static final int ADV_HINT_H = 11;
    /**
     * 属性组视口的下限高度。低于它就没法用了，宁可让卡片高一点。
     * 118 ≈ 能显示 3.5 行（属性池 + 两排候选），刚好够看清自己在哪。
     */
    private static final int ADV_MIN_VIEW_H = 118;

    /** 属性组的滚动偏移（0 = 顶部） */
    private int attrScroll;
    /** 属性组视口高度（layout 时算） */
    private int attrViewH;
    /** 属性组内容总高度（layout 时算） */
    private int attrContentH;
    /** 玩法页滚动偏移 / 视口高度 / 内容总高 */
    private int playScroll;
    private int playViewH;
    private int playContentH;
    /** 卡片顶边（layout 时缓存，视口判据要用） */
    private int panelTop;
    /** 玩法页「预警」标签的 x（layout 时算，绘制共用） */
    private int warnLabelX;

    /**
     * 按当前几何摆好 widget。
     * ⚠ 必须能被 {@link #onState()} 再调一次：{@code init()} 跑的时候状态快照往往还没到
     * （空态卡片矮），等状态到货卡片变高，按钮若停在旧位置就会飘到卡片外面。
     */
    private void layoutWidgets() {
        int[] geo = geometry();
        int left = geo[0], top = geo[1], pw = geo[2], ph = geo[3];
        panelTop = top;
        int inner = pw - pad * 2;
        int gap = 4;

        // 🔴 不再有档位：chrome 固定用标准值
        padV = pad;
        cPadV = 8;
        titleHV = 14;
        tabGapV = 8;
        btnGapV = 10;

        // 页签
        int tabW = (inner - gap * 2) / 3;
        int tabY = top + padV;
        for (int i = 0; i < 3; i++) {
            place(tabButtons[i], left + pad + (tabW + gap) * i, tabY, tabW, tabH);
        }

        int contentTop = tabY + tabH + cPadV;
        // 🔴 关闭按钮**紧跟内容**，不再用 top+ph-btnH 沉底——否则短页会在底部留一大片空白。
        //   内容高度由 geometry() 算好，这里直接接上去。
        int contentH = ph - (padV + titleHV + tabH + tabGapV + cPadV + btnH + btnGapV + padV);
        int closeY = contentTop + contentH + cPadV;
        place(closeButton, left + pad + (inner - 84) / 2, closeY, 84, btnH);

        // ——— 状态页：三个等宽按钮（在身体列表下方，同样不沉底）———
        int bw = (inner - gap * 2) / 3;
        int statusBtnY = closeY - btnH - 8;
        place(enableButton, left + pad, statusBtnY, bw, btnH);
        place(switchButton, left + pad + bw + gap, statusBtnY, bw, btnH);
        place(disableButton, left + pad + (bw + gap) * 2, statusBtnY, bw, btnH);

        // ——— 玩法页 ———
        // 布局铁律（1.9.0 实测「字体溢出」后重定）：所有控件从 x0 起**顺序累加**，
        // 每段宽度都是常量（SEG_W / PM_W / VAL_W），绝不用「x0 + 魔法偏移」——
        // 那种写法在文案或字号变化后会立刻撞在一起。
        // —— 玩法页滚动（用户 2026-11-03：另外两个面板也能改，不必压扁）——
        //   6 行 × 原版 26px = 156，加上底部说明 170；高 scale 下装不下就滚。
        int playAvailH = Math.max(60, closeY - 8 - contentTop);
        playViewH = playAvailH;
        playContentH = 6 * controlH + 14;
        int maxPlayScroll = Math.max(0, playContentH - playViewH);
        playScroll = Math.clamp(playScroll, 0, maxPlayScroll);
        int playTop = contentTop - playScroll;

        int y = playTop;
        int x0 = left + pad + labelW;
        int rightEdge = left + pw - pad;

        // 第 1 行：周期模式（固定 / 随机）
        place(intervalFixedButton, x0, y, SEG_W, stepH);
        place(intervalRandomButton, x0 + SEG_W + GAP, y, SEG_W, stepH);
        y += controlH;

        // 第 2 行：间隔 [−] [输入框] [+]  ～  [−] [输入框] [+]
        int cx = x0;
        place(intervalMinus, cx, y, PM_W, stepH);
        cx += PM_W + 2;
        place(intervalMinBox, cx, y, BOX_W, stepH);
        cx += BOX_W + 2;
        place(intervalPlus, cx, y, PM_W, stepH);
        cx += PM_W + 8;
        intervalSepX = cx;
        cx += 12;
        place(intervalMaxMinus, cx, y, PM_W, stepH);
        cx += PM_W + 2;
        place(intervalMaxBox, cx, y, BOX_W, stepH);
        cx += BOX_W + 2;
        place(intervalMaxPlus, cx, y, PM_W, stepH);
        y += controlH;

        // 第 3~5 行：三组分段按钮
        place(orderTurnButton, x0, y, SEG_W, stepH);
        place(orderRandomButton, x0 + SEG_W + GAP, y, SEG_W, stepH);
        y += controlH;
        place(reviveOnButton, x0, y, SEG_W, stepH);
        place(reviveOffButton, x0 + SEG_W + GAP, y, SEG_W, stepH);
        y += controlH;
        place(pullOnButton, x0, y, SEG_W, stepH);
        place(pullOffButton, x0 + SEG_W + GAP, y, SEG_W, stepH);
        y += controlH;

        // 第 6 行：冷却 + 预警（两组并排）
        //
        // 🔴 三次返工换来的定案（用户 2026-11-03 逐张截图指出）：
        //   ①第一组控件**必须从 x0 起**——和上面 5 行的控件左边界对齐，
        //     否则整列是歪的（上一版把标签塞进了 x0 之后，控件整体右移）。
        //   ②两组之间要有**明显间距**，不能靠「各占一半」硬分（那会让两组等宽但贴脸）。
        //   ③第二组的标签放在自己那组控件左边，不占左列。
        // 所以：第一组 = [x0 起 90px]，第二组 = [第一组结束 + 24px] 起，标签 + 控件顺序排。
        int warnLabelW = this.font.width("预警") + 8;
        int groupCtrlW = PM_W + 2 + BOX_W + 2 + PM_W;       // 一组控件总宽 = 90
        int groupGap = 24;                                   // 两组之间的呼吸

        // 第一组：控件从 x0 起（与上面各行左对齐）
        place(suppressMinus, x0, y, PM_W, stepH);
        place(suppressBox, x0 + PM_W + 2, y, BOX_W, stepH);
        place(suppressPlus, x0 + PM_W + 2 + BOX_W + 2, y, PM_W, stepH);

        // 第二组：标签 + 控件，从第一组之后 + groupGap 起
        int warnX = x0 + groupCtrlW + groupGap;
        warnLabelX = warnX;
        int warnCtrlX = warnX + warnLabelW;
        place(warnMinus, warnCtrlX, y, PM_W, stepH);
        place(warnBox, warnCtrlX + PM_W + 2, y, BOX_W, stepH);
        place(warnPlus, warnCtrlX + PM_W + 2 + BOX_W + 2, y, PM_W, stepH);

        // ——— 高级页：双栏（左栏选分组，右栏出控件）———
        // 用户原话：「回退回双栏的结构，但是把子页的内容放进去」。
        // 左栏固定 ADV_LEFT_W，右栏吃掉剩余宽度。
        //
        // 🔴 布局原则（2026-11-02 用户反馈后重定）：
        //   ①**不滚动**。原版 Screen 没有滚动容器，自己拿 scissor 做假滚动 =
        //     「滚了不知道自己在哪、控件被裁一半」（用户：「这个滚动怪怪的」）。
        //   ②右栏控件在**可用高度内等距摊开**（参考原版 dialog 的竖向排版），
        //     多出来的高度平均分给各行，而不是全堆在顶部、底部空一大块。
        //   ③装不下才压行距（{@link #advCompact}）；再装不下让调试模式让位——
        //     保证「关闭」永远在最下面可点。
        //   ④调试模式**贴高级页版面底部**（用户：「放在『关闭』脑门上」），
        //     不再跟着右栏内容走。
        int advTop = contentTop;
        advTopY = advTop;
        int advLeftX = left + pad;
        int advRightX = advLeftX + ADV_LEFT_W + 10;
        // 🔴 右栏宽度让出 8px 给滚动条（用户反馈：内容抵到滚动条）
        int advRightW = rightEdge - advRightX - 8;

        place(advWorldTab, advLeftX, advTop, ADV_LEFT_W, advTabH);
        place(advAttrTab, advLeftX, advTop + advTabH + rowGap, ADV_LEFT_W, advTabH);

        // —— 高级页固定用原版尺寸（不跟档位走），属性组超出则滚动 ——
        final int st = ADV_STEP_H;
        final int gp = ADV_GAP;
        final int lh = ADV_LABEL_H;
        final int hint = ADV_HINT_H;

        // 关闭按钮在 closeY；调试模式贴它上方
        int closeTop = closeY;
        int availH = Math.max(60, closeTop - 6 - st - 6 - advTop);
        debugY = advTop + availH + 6;

        // —— 世界行为：只有 3 行，原版尺寸永远装得下，不做滚动 ——
        //   残渣行改成「标签在左、控件同排」（用户 2026-11-03：和第二页的显示逻辑对齐）
        // 🔴 标签宽度必须**按 font 实测**：「残渣存在时间」6 个汉字 ≈54px，
        //   而 INLINE_LABEL_W=46 是按「属性池」3 个字定的 —— 直接复用会压住控件（用户截图实测）。
        int worldLabelW = this.font.width(WORLD_ROW_LABEL) + 6;
        int cxw = advRightX + worldLabelW;
        worldLabelY = advTop;
        place(essenceMinus, cxw, advTop, PM_W, st);
        cxw += PM_W + 2;
        place(essenceBox, cxw, advTop, BOX_W, st);
        cxw += BOX_W + 2;
        place(essencePlus, cxw, advTop, PM_W, st);
        boolTopY = advTop + st + gp;
        int boolW = (advRightW - 8) / 2;
        for (int e = 0; e < 4; e++) {
            int bx = advRightX + (e % 2) * (boolW + 8);
            int by = boolTopY + (e / 2) * (st + gp);
            place(advancedBools[e], bx, by, boolW, st);
        }

        // —— 属性组：内容 7 行，装不下就滚动（照原版对话框：内容整体上移 + 裁剪）——
        //   视口 = advTop .. debugY 之间
        attrViewH = Math.max(ADV_MIN_VIEW_H, debugY - gp - advTop);

        // 内容总高度（从属性组顶边算到最后一行的底边）
        int floorRow0 = st + gp + (st + gp) * 2 + gp;          // 属性池 + 候选 2 行 + 间距
        int floorRow1 = floorRow0 + st + gp;
        int btnRow = floorRow1 + st + gp;
        // + 注脚；导出布局那一行只在调试模式下占位
        int contentBottom = btnRow + st + hint + (MultibodyClient.debugHudOn() ? gp + st : 0);
        attrContentH = contentBottom;

        int maxScroll = Math.max(0, attrContentH - attrViewH);
        attrScroll = Math.clamp(attrScroll, 0, maxScroll);
        int sy = advTop - attrScroll;                          // 内容起点（滚动后）

        poolLabelY = sy;
        // 同样按 font 实测，别用固定常量（改文案时会静默压住控件）
        int poolLabelW = this.font.width("属性池") + 6;
        place(attrPoolBox, advRightX + Math.max(INLINE_LABEL_W, poolLabelW), sy,
            advRightW - Math.max(INLINE_LABEL_W, poolLabelW), st);
        presetTopY = sy + st + gp;
        int presetW = (advRightW - 2 * gp) / 3;
        for (int i = 0; i < PRESETS.length; i++) {
            int bx = advRightX + (i % 3) * (presetW + gp);
            int by = presetTopY + (i / 3) * (st + gp);
            place(presetButtons[i], bx, by, presetW, st);
        }
        floorRowY0 = sy + floorRow0;
        floorRowY1 = sy + floorRow1;
        int floorLabelW = 0;
        for (String n : FLOOR_NAMES) {
            floorLabelW = Math.max(floorLabelW, this.font.width(n) + 6);
        }
        floorLabelW = Math.max(INLINE_LABEL_W, floorLabelW);
        int floorW = (advRightW - floorLabelW - 8) / 2;
        for (int i = 0; i < 4; i++) {
            int bx = advRightX + floorLabelW + (i % 2) * (floorW + 8);
            int by = (i / 2 == 0 ? floorRowY0 : floorRowY1);
            place(floorBoxes[i], bx, by, floorW, st);
        }
        attrBtnRowY = sy + btnRow;
        // 重置是危险操作，**缩到半个宽度**，不该和普通按钮一样大（用户要求）
        place(attrsDefaultButton, advRightX, attrBtnRowY, floorW, st);
        place(resetButton, advRightX + floorW + 8, attrBtnRowY, floorW, st);
        // 「导出布局」是调试工具，**只在调试模式下占位**（关着时挪到一个不影响布局的位置）
        if (MultibodyClient.debugHudOn()) {
            place(dumpLayoutButton, advRightX, attrBtnRowY + st + hint + gp, advRightW, st);
            attrBottomY = attrBtnRowY + st + hint + gp + st;
        } else {
            // 挪到视口外（不可见也不可点），且不计入内容高度
            place(dumpLayoutButton, advRightX, advTopY - st - 100, advRightW, st);
            attrBottomY = attrBtnRowY + st + hint;
        }

        // —— 调试模式：贴版面底部、紧跟「关闭」上方 ——
        //   🔴 现在属性组会滚动，内容不会再顶到调试模式，所以不再需要「让位到左栏」的兜底。
        int debugW = (advRightW - 8) / 2;
        int debugX = advRightX + (advRightW - debugW) / 2;
        place(debugButton, debugX, debugY, debugW, st);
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
        // 随机上限那一整块：固定模式下**连 visible 一起关**（用户要求「点选固定的时候隐藏后面的调整块」）。
        // ⚠ visible 必须和 active 一起改：AbstractWidget.mouseClicked 只看 active、不看 visible。
        for (AbstractWidget w : new AbstractWidget[]{intervalMaxMinus, intervalMaxPlus, intervalMaxBox}) {
            if (w != null) {
                w.visible = onPlay && randomMode;
                w.active = onPlay && randomMode;
            }
        }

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
        // 🔴 分组隐藏的控件必须**连 active 一起关**：{@code AbstractWidget.mouseClicked}
        //   只看 isActive()、不看 visible —— 只设 visible 的话，看不见的按钮照样能点
        //   （本项目踩过：「点空白处乱改设置」）。所以这里按分组算 active，
        //   active 仍然只由 setEnabled 写（唯一出口）。
        boolean onAdvWorld = onAdv && advGroup == ADV_GROUP_WORLD;
        boolean onAdvAttr = onAdv && advGroup == ADV_GROUP_ATTR;
        setEnabled(essenceMinus, onAdvWorld, true);
        setEnabled(essencePlus, onAdvWorld, true);
        setEnabled(essenceBox, onAdvWorld, true);
        for (Button b : advancedBools) {
            setEnabled(b, onAdvWorld, true);
        }
        // 开关按钮：左侧固定名称 + 右侧彩色「开/关」，颜色直接表达状态，不用读整句话
        if (g != null && advancedBools[0] != null) {
            advancedBools[0].setMessage(toggleLabel("闲置掉饥饿", g.idleHunger()));
            advancedBools[1].setMessage(toggleLabel("进 tab", g.showInTab()));
            advancedBools[2].setMessage(toggleLabel("招幻翼", g.warnPhantom()));
            advancedBools[3].setMessage(toggleLabel("跳夜晚", g.sleepSkipNight()));
        }
        if (debugButton != null) {
            debugButton.setMessage(toggleLabel("调试模式", MultibodyClient.debugHudOn()));
        }
        // 左栏分组按钮：选中态用 ● 前缀，可用性只看是否在高级页
        markSelected(advWorldTab, advGroup == ADV_GROUP_WORLD);
        markSelected(advAttrTab, advGroup == ADV_GROUP_ATTR);
        setEnabled(advWorldTab, onAdv, true);
        setEnabled(advAttrTab, onAdv, true);
        // 调试模式跨分组，两组都可见可点
        setEnabled(debugButton, onAdv, true);
        // 🔴「导出布局」是**调试工具**，正式版不该出现在界面上：
        //   它跟着「调试模式」开关走（用户 2026-11-03：作为正式版发布的话这个按钮不必要）。
        //   注意 visible 在 applyTabVisible 里按同一个条件算，两处必须一致。
        setEnabled(dumpLayoutButton, onAdvAttr, MultibodyClient.debugHudOn());

        // 属性组：属性池 / 候选 / 保底都是纯 config 读写，不依赖会话状态。
        // ⚠ 全部再与 inAttrViewport() 取与——滚动出视口的控件不可点（与 applyTabVisible 的 visible 判据同源）。
        setEnabled(attrPoolBox, onAdvAttr, inAttrViewport(attrPoolBox));
        for (Button b : presetButtons) {
            setEnabled(b, onAdvAttr, inAttrViewport(b));
        }
        for (FloorBox b : floorBoxes) {
            setEnabled(b, onAdvAttr, inAttrViewport(b));
        }
        setEnabled(attrsDefaultButton, onAdvAttr, inAttrViewport(attrsDefaultButton));
        // 重置要求无会话（有会话时摊分语义会打架，与 /multibody reset 的限制一致）
        setEnabled(resetButton, onAdvAttr, !active && inAttrViewport(resetButton));

        // ⚠ 输入框的值必须在这里回填，不能放绘制方法里：
        //   绘制每帧都跑、且 setValue 会触发 responder → 发命令 → 服务端推新快照 → 再绘制，
        //   既浪费带宽又可能自激。这里在状态到货 / 切页签 / 排版变化时各回填一次就够。
        syncBoxes(s, g);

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
        // 🔴 visible 的**唯一出口**。曾在 onState() 里单独给随机块设 visible，
        //   但本方法随后无条件按页签重写一遍 → 那次设置被覆盖，"固定模式隐藏"根本没生效。
        //   现在随机块的显隐也在这里统一算。
        boolean randomMode = isRandomInterval();
        for (AbstractWidget w : tabStatusWidgets) {
            w.visible = tab == TAB_STATUS;
        }
        for (AbstractWidget w : tabPlayWidgets) {
            w.visible = tab == TAB_PLAY
                && (randomMode || !isRandomOnlyWidget(w))
                && inPlayViewport(w);
        }
        for (AbstractWidget w : tabAdvWidgets) {
            if (tab != TAB_ADV) {
                w.visible = false;
                continue;
            }
            // 高级页内部再按左栏分组过滤；
            // 左栏两个分组按钮与调试模式（跨分组）不在这两个列表里，恒 visible。
            // 调试专用控件：调试模式关着时不显示
            if (w == dumpLayoutButton && !MultibodyClient.debugHudOn()) {
                w.visible = false;
                continue;
            }
            if (advWorldWidgets.contains(w)) {
                w.visible = advGroup == ADV_GROUP_WORLD;
            } else if (advAttrWidgets.contains(w)) {
                // 🔴 滚动后跑出视口的控件必须连 visible 一起关：
                //   mouseClicked 只看 isActive()，看不见的按钮照样能点。
                //   active 那边由 onState() 的 inAttrViewport() 同步兜住。
                w.visible = advGroup == ADV_GROUP_ATTR && inAttrViewport(w);
            } else {
                w.visible = true;
            }
        }
    }

    /**
     * 控件是否完整落在玩法页的视口内（滚动裁剪用）。
     * ⚠ 判据必须与 drawPlay 的 scissor 范围一致。
     */
    private boolean inPlayViewport(AbstractWidget w) {
        if (tab != TAB_PLAY) {
            return true;
        }
        int topY = panelTop + padV + tabH + cPadV;
        int bottomY = topY + playViewH;
        return w.getY() >= topY && w.getY() + w.getHeight() <= bottomY;
    }

    /**
     * 控件是否完整落在属性组的视口内（滚动裁剪用）。
     *
     * <p>只有「高级页 + 属性分组」才有视口概念；其它情况一律返回 true。
     * ⚠ 这个判据必须与 {@link #drawAdvanced} 里的 scissor 范围**一致**，
     * 否则会出现「看得见但点不到」或「看不见但能点」。
     */
    private boolean inAttrViewport(AbstractWidget w) {
        if (tab != TAB_ADV || advGroup != ADV_GROUP_ATTR) {
            return true;
        }
        int top = advTopY;
        int bottom = advTopY + attrViewH;
        return w.getY() >= top && w.getY() + w.getHeight() <= bottom;
    }

    /** 固定模式下应当整块隐藏的控件（随机上限那一组） */
    private boolean isRandomOnlyWidget(AbstractWidget w) {
        return w == intervalMaxMinus || w == intervalMaxPlus || w == intervalMaxBox;
    }

    /** 当前是否随机区间模式（判据 = max &gt; min，与服务端一致） */
    private static boolean isRandomInterval() {
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        return s != null && s.intervalMaxSec() > s.intervalMinSec();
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

    /**
     * 画一个「开 / 关」状态文字（用户建议：像数据包 dialog 那样用颜色区分，不要一律按钮）。
     *
     * <p>为什么不用按钮：布尔开关只有两个状态，做成按钮要占一整块、还得再看文字判断当前值。
     * **彩色文字 + 点击区域**信息密度更高，一屏能扫完。原版没有可点的纯文字组件，
     * 所以用 {@code Button.flat} 的样式（无背景）+ 彩色 label 实现。
     */
    /** 「名称  彩色开/关」——名称用默认色，状态用颜色，扫一眼就知道 */
    private static Component toggleLabel(String name, boolean v) {
        return Component.literal(name + "  ").append(coloredOnOff(v));
    }

    private static Component coloredOnOff(boolean v) {
        // 开 = 绿；关 = 灰（不是红色——"关"往往是有意选择，不是错误状态）
        String color = v ? "\u00a7a" : "\u00a77";
        return Component.literal(color + (v ? "开" : "关"));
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

        // 页签底部的分隔线：原版创造模式物品栏的页签下方就有这么一条，
        // 它把「页签栏」和「内容区」在视觉上切开，不然两者贴在一起显得糊。
        int tabY = top + padV;
        int innerW = pw - pad * 2;
        // 分隔线：紧贴页签底边（原版就是这么贴的），颜色取页签边框同色，
        // 不能用 COLOR_BORDER（那是卡片外框的深灰，与按钮的浅灰有明显色差）。
        // 用户要求"向两边延展出去顶到底" → 画满整个卡片内宽
        int sepY = tabY + tabH - 1;
        g.fill(left + 1, sepY, left + pw - 1, sepY + 1, COLOR_TAB_LINE);

        int contentTop = tabY + tabH + cPadV;
        switch (tab) {
            case TAB_STATUS -> drawStatus(g, left, pw, contentTop, cx);
            case TAB_PLAY -> drawPlay(g, left, pw, contentTop);
            default -> drawAdvanced(g, left, pw, top, ph, contentTop);
        }

        // 临时提示（操作被拒绝的原因）：画在关闭按钮上方，与内容区隔开
        if (banner != null) {
            int bannerY = top + ph - pad - btnH - 14;
            g.centeredText(this.font, Component.literal(banner), cx, bannerY, COLOR_WARN);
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
            left + pad, y, COLOR_TEXT);
        // 倒计时进度条（比纯文字更容易一眼看出还剩多久）
        int barY = y + 11;
        int barW = pw - pad * 2;
        int total = Math.max(1, s.intervalMaxSec() > 0 ? Math.max(s.intervalMinSec(), s.intervalMaxSec())
            : Math.max(1, s.secondsUntilSwitch()));
        float ratio = Math.clamp((float) s.secondsUntilSwitch() / total, 0f, 1f);
        String intervalLabel = s.intervalMaxSec() > s.intervalMinSec()
            ? s.intervalMinSec() + "~" + s.intervalMaxSec() + " 秒"
            : s.intervalMinSec() + " 秒/次";
        g.text(this.font, intervalLabel, left + pad, barY, COLOR_DIM);
        int barX = left + pad + 64;
        int barRight = left + pw - pad - 34;
        if (barRight > barX) {
            g.fill(barX, barY + 1, barRight, barY + 6, COLOR_BAR_BG);
            int filled = Math.round((barRight - barX) * ratio);
            if (filled > 0) {
                g.fill(barX, barY + 1, barX + filled, barY + 6, COLOR_GOOD);
            }
        }
        g.text(this.font, s.secondsUntilSwitch() + "s",
            left + pw - pad - 28, barY, COLOR_DIM);

        // 身体列表：**按 slot 固定排序**（服务端已排好），当前操控那具用 ▶ +「你」标出。
        // 顺序不动、只有箭头跳行 —— 这样每次切换的变化最容易被注意到。
        int rowY = y + 26;
        int markerW = 9;
        int nameW = 34;
        int barWid = 56;
        int hpX = left + pad + markerW + nameW + barWid + 6;
        int foodX = hpX + 44;
        int capX = left + pw - pad;
        for (MultibodyNetworking.BodyView v : s.bodies()) {
            boolean isSelf = v.self();
            if (isSelf) {
                g.text(this.font, "▶", left + pad, rowY, COLOR_GOOD);
            }
            // 标签 = **这具身体的编号**（不是行的位置）。换身后 slot 0 那行可能装着 m1，
            // 用行位置当标签会显示成 "m0"（用户实测）。
            // ⚠ 标签完全由服务端给的 name 决定（真身=你 / 假人=m{原始槽位}），
            //   客户端**不许**再按 slot 二次推断 —— 上次就是这里残留了 slot==0 就写「你」，
            //   导致换身后第 0 行那个假人也叫「你」，屏幕上出现两个「你」。
            String name = v.name();
            // 🔴 名字列**必须截断到 nameW**：待复活槽的 name 是玩家名（"ExyDoge"），
            //   比假人的 "m1" 长得多，原样画会直接压到右边的状态文字上（用户截图实测）。
            //   名字只是身份标识，截断不影响信息；完整名字在 tooltip 里也拿不到，
            //   但这一行真正要读的是右边的状态。
            g.text(this.font, trim(name, nameW - 2), left + pad + markerW, rowY,
                v.reviving() ? COLOR_DIM : (isSelf ? COLOR_GOOD : COLOR_TEXT));
            if (v.reviving()) {
                // 待复活行没有血条/饥饿/格数，用一行短标签顶替；与其它行的列起点对齐
                g.text(this.font, "待复活 · 轮到时回归",
                    left + pad + markerW + nameW, rowY, COLOR_DIM);
            } else {
                int bx = left + pad + markerW + nameW;
                drawBar(g, bx, rowY + 1, barWid, 6,
                    v.health() / Math.max(1f, v.maxHealth()), COLOR_HEALTH);
                // ⚠ 血量用整数格式：%.0f 吃 int 会抛在渲染线程把游戏炸掉（1.8.5 的教训）
                g.text(this.font, Math.round(v.health()) + "/" + Math.round(v.maxHealth()), hpX, rowY, COLOR_DIM);
                g.text(this.font, "饿" + v.food() + "/" + v.foodCap(), foodX, rowY, COLOR_DIM);
                String cap = "包" + Math.round(v.capacity()) + "格";
                g.text(this.font, cap, capX - this.font.width(cap), rowY, COLOR_DIM);
            }
            rowY += rowH;
        }
    }

    private void drawPlay(GuiGraphicsExtractor g, int left, int pw, int y) {
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        if (s == null) {
            return;
        }
        MultibodyNetworking.GlobalView gv = s.global();
        boolean random = s.intervalMaxSec() > s.intervalMinSec();
        int x = left + pad;
        // 滚动偏移（layout 时算，与控件坐标同源）
        // ⚠ scissor 顶边必须用**未滚动的内容区顶边**，不能用滚动后的 y——
        //   否则滚下去之后裁剪区上边界跟着下移，页签会被裁掉（用户实测图2）。
        int viewTop = panelTop + padV + tabH + cPadV;
        y -= playScroll;
        g.enableScissor(left + 1, viewTop, left + pw - 1, viewTop + playViewH);

        // 行标签与行 y 一一对应（与 layoutWidgets 的累加顺序一致）
        label(g, "切换周期", x, y + controlH * 0);
        label(g, "间隔", x, y + controlH * 1);
        label(g, "切换顺序", x, y + controlH * 2);
        label(g, "死亡路线", x, y + controlH * 3);
        label(g, "受伤救场", x, y + controlH * 4);
        label(g, "冷却", x, y + controlH * 5);
        label(g, "预警", warnLabelX, y + controlH * 5);

        // 数值由 EditBox 自己画，这里只画分隔符与单位
        g.centeredText(this.font, Component.literal(random ? "~" : "·"),
            intervalSepX + 4, y + controlH + 5, COLOR_DIM);

        // 输入框的值由 onState() 统一回填（不放这里：绘制每帧都跑，且 setValue 会触发 responder）

        // 作用域说明：放在内容区下方，不与控件抢位置
        scopeBadge(g, "周期与死亡路线 = 存档（只影响这个世界）；顺序 / 冷却 / 预警 = 全局",
            x, y + controlH * 6 + 2, LEFT_BOTTOM);

        g.disableScissor();
        // 滚动条画在 scissor 外面，否则会被裁掉
        drawScrollbar(g, left + pw - 6, viewTop, playViewH, playContentH, playScroll);
    }

    /**
     * 高级页的**文字层**（控件本身由 widget 层画）。
     *
     * <p>🔴 三处 2026-11-02 用户反馈后的定案：
     * ①**不再做滚动裁剪**——滚轮已去掉，这里也不需要 scissor；
     * ②**「本次会话：属性池 …」整行删掉**——只有一行、两条属性就截断，信息价值低于它占的位置；
     * ③「属性重置需先关闭会话」从「页面全局注释」改成**按钮旁边的注脚**（跟在按钮行正下方），
     *   用户原话：「应该作为『属性重置为原版』这个按钮的注释，应该放在它旁边」。
     */
    private void drawAdvanced(GuiGraphicsExtractor g, int left, int pw, int top, int ph, int y) {
        MultibodyNetworking.StatePayload s = MultibodyClient.state();
        if (s == null) {
            return;
        }
        int x = left + pad;
        int advRightX = x + ADV_LEFT_W + 10;
        int advRightW = left + pw - pad - advRightX - 8;

        if (advGroup == ADV_GROUP_WORLD) {
            // 标签与控件同排（残渣行，与玩法页一致）
            g.text(this.font, WORLD_ROW_LABEL, advRightX, worldLabelY + 6, COLOR_DIM);
        } else {
            // 🔴 属性组要滚动：文字层必须裁到视口内，否则会画到调试模式/关闭按钮上面。
            //   裁剪范围 = advTopY .. advTopY+attrViewH
            g.enableScissor(left + 1, advTopY, left + pw - 1, advTopY + attrViewH);

            // 属性池：标签在左、输入框在右（同一行）
            g.text(this.font, "属性池", advRightX, poolLabelY + 6, COLOR_DIM);
            // 四个保底的标签同样内联在框左侧，两行各两个
            int floorW = (advRightW - INLINE_LABEL_W - 8) / 2;
            for (int i = 0; i < 4; i++) {
                int lx = advRightX + (i % 2) * (floorW + INLINE_LABEL_W + 8);
                int ly = (i / 2 == 0 ? floorRowY0 : floorRowY1) + 6;
                g.text(this.font, FLOOR_NAMES[i], lx, ly, COLOR_DIM);
            }
            // 重置按钮的注脚：只在真有会话时出现
            if (s.active()) {
                g.text(this.font, "需先关闭会话",
                    advRightX + floorW + 8, attrBtnRowY + ADV_STEP_H + 2, 0xFF6A6A76);
            }

            g.disableScissor();
            // 滚动条画在卡片**内侧右边缘**——放到卡片外会超出屏幕（427 宽时 left+pw 已到边上）
            drawScrollbar(g, left + pw - 6, advTopY, attrViewH, attrContentH, attrScroll);
        }
    }

    /** 画一条细滚动条（只在内容超出时才画） */
    private void drawScrollbar(GuiGraphicsExtractor g, int x, int y, int viewH, int contentH, int scroll) {
        if (contentH <= viewH) {
            return;
        }
        g.fill(x, y, x + 2, y + viewH, 0x40FFFFFF);
        int barH = Math.max(12, viewH * viewH / contentH);
        int maxScroll = contentH - viewH;
        int barY = y + (viewH - barH) * scroll / Math.max(1, maxScroll);
        g.fill(x, barY, x + 2, barY + barH, 0xFFA0A0B0);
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

    /**
     * 每 tick 检查「停止输入够久了没」，是的话自动提交。
     *
     * <p>为什么用轮询而不是纯事件：原版回车按键码在不同键盘布局下不可靠，
     * 而 {@code setFocused} 只在焦点于控件之间转移时触发——两条路都覆盖不到
     * 「打完数字就停手」这个最常见的场景（用户实测「按 enter 没反应」）。
     */
    /**
     * 布局导出（调试用）：把当前**所有 widget 的真实几何**写成 JSON，供离线脚本检查重叠/越界。
     *
     * <p>🔴 为什么不是「把布局算法复制一份到脚本里」：那等于两份实现，必然漂
     * （本项目已因「一处算两遍」栽过两次）。这里导出的是 {@code layoutWidgets()}
     * **跑完之后**的真实结果——算法永远只有 Java 里那一份，脚本只做几何检查。
     *
     * <p>触发：面板里按 <b>F9</b>。输出到 {@code <gameDir>/multibody-layout.json}。
     * 检查脚本：{@code tools/ui-layout-check/check.js}。
     *
     * <p>导出内容：屏幕逻辑尺寸、GUI scale、当前页签、每个 widget 的
     * (类名, 文案, x, y, w, h, visible, active, 所属页签)。
     */
    /**
     * F9 = 导出当前布局（见 {@link #dumpLayout()}）。
     *
     * <p>放在 Screen 级而不是 NumBox 里：{@code Screen.keyPressed} 先于子控件收到按键？
     * 不是——原版是**先给 focused child**，所以这里只在没有输入框获得焦点时才生效，
     * 避免把 F9 打进输入框。实际做法：先调 super（它会分发给孩子），再判断。
     */
    @Override
    public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
        boolean handled = super.keyPressed(event);
        // 🔴 26.3 的 KeyEvent：key = 翻译后的键值（input() 读它），keycode = 原始键码（shortcutKey() 读它）。
        //   F9 的 GLFW 键码是 296。两个字段都试，并把收到的值打进日志——
        //   上次没生成文件时无法判断是「键没到」还是「写失败」，所以这里必须留痕。
        dev.lx.multibody.Multibody.LOGGER.info(
            "[multibody] PanelScreen keyPressed: key={} keycode={} modifiers={}",
            event.key(), event.keycode(), event.modifiers());
        if (event.keycode() == 296 || event.key() == 296) {
            dumpLayout();
            return true;
        }
        return handled;
    }

    private void dumpLayout() {
        var mc = net.minecraft.client.Minecraft.getInstance();
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"screen\": {\"width\": ").append(this.width)
          .append(", \"height\": ").append(this.height)
          .append(", \"guiScale\": ").append(mc.getWindow().getGuiScale())
          .append("},\n");
        int[] geo = geometry();
        sb.append("  \"panel\": {\"x\": ").append(geo[0])
          .append(", \"y\": ").append(geo[1])
          .append(", \"w\": ").append(geo[2])
          .append(", \"h\": ").append(geo[3])
          .append("},\n");
        sb.append("  \"tab\": ").append(tab).append(",\n");
        sb.append("  \"widgets\": [\n");

        boolean first = true;
        for (var child : this.children()) {
            if (!(child instanceof net.minecraft.client.gui.components.AbstractWidget w)) {
                continue;
            }
            if (!first) {
                sb.append(",\n");
            }
            first = false;
            String label = "";
            try {
                label = w.getMessage().getString();
            } catch (Exception ignored) {
                // 有些 widget 的 message 取不到，忽略即可
            }
            sb.append("    {\"type\": \"").append(w.getClass().getSimpleName()).append("\"")
              .append(", \"label\": \"").append(esc(label)).append("\"")
              .append(", \"x\": ").append(w.getX())
              .append(", \"y\": ").append(w.getY())
              .append(", \"w\": ").append(w.getWidth())
              .append(", \"h\": ").append(w.getHeight())
              .append(", \"visible\": ").append(w.visible)
              .append(", \"active\": ").append(w.isActive())
              .append("}");
        }
        sb.append("\n  ]\n}\n");

        try {
            java.nio.file.Path out = mc.gameDirectory.toPath().resolve("multibody-layout.json");
            java.nio.file.Files.writeString(out, sb.toString());
            // 🔴 必须打日志：用户「没看到文件」时，要能区分「没触发」「写失败」「写到别处」
            dev.lx.multibody.Multibody.LOGGER.info(
                "[multibody] layout dumped: {} (gameDir={}, widgets={})",
                out.toAbsolutePath(), mc.gameDirectory.toPath().toAbsolutePath(), sb.length());
            if (this.minecraft != null && this.minecraft.player != null) {
                // ⚠ 26.3 里 displayClientMessage(Component, boolean) 已改名：
                //   聊天 = sendSystemMessage，动作栏 = sendOverlayMessage
                this.minecraft.player.sendSystemMessage(
                    net.minecraft.network.chat.Component.literal(
                        "[multibody] 布局已导出 → " + out));
            }
        } catch (Exception ex) {
            dev.lx.multibody.Multibody.LOGGER.warn("[multibody] layout dump failed", ex);
        }
    }

    /** JSON 字符串转义（只需要处理引号、反斜杠、换行） */
    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
    }

    @Override
    public void tick() {
        super.tick();
        for (NumBox box : new NumBox[]{intervalMinBox, intervalMaxBox, suppressBox, warnBox, essenceBox}) {
            if (box != null && box.pendingCommit()) {
                box.commitNow();
            }
        }
        for (FloorBox box : floorBoxes) {
            if (box != null && box.pendingCommit()) {
                box.commitNow();
            }
        }
        if (attrPoolBox != null && attrPoolBox.pendingCommit()) {
            attrPoolBox.commitNow();
        }
    }

    /**
     * 鼠标滚轮：**只在高级页的「属性」分组里滚**。
     *
     * <p>用户 2026-11-03：「属性其实可以模仿原版对话框内容过多的时候，做相同的滚动逻辑」。
     * 原版对话框的做法是「内容整体上移 + 裁剪到视口」，这里一样——
     * 区别是只滚属性组，世界行为组只有 3 行不需要滚。
     *
     * <p>⚠ 与之前被否定的「假滚动」的区别：那次是给**整页**做滚动、且没有视口概念，
     * 滚了不知道自己在哪。这次有明确的视口边界 + 滚动条，且只作用于一个分组。
     */
    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        // 玩法页：6 行装不下时滚动
        if (tab == TAB_PLAY) {
            int maxScroll = Math.max(0, playContentH - playViewH);
            if (maxScroll > 0) {
                int next = Math.clamp(playScroll - (int) Math.round(scrollY * controlH), 0, maxScroll);
                if (next != playScroll) {
                    playScroll = next;
                    layoutWidgets();
                    applyTabVisible();
                }
                return true;
            }
        }
        if (tab == TAB_ADV && advGroup == ADV_GROUP_ATTR) {
            int maxScroll = Math.max(0, attrContentH - attrViewH);
            if (maxScroll > 0) {
                int next = Math.clamp(
                    attrScroll - (int) Math.round(scrollY * ADV_STEP_H), 0, maxScroll);
                if (next != attrScroll) {
                    attrScroll = next;
                    // 🔴 只 relayout 不刷 visible → 滚出视口的控件会「还能看见几 tick」，
                    //   因为它们的位置已经移出去、但 visible 还停在 true（用户实测：上下都会残留）。
                    //   applyTabVisible 是 visible 的唯一出口，这里必须跟着调。
                    layoutWidgets();
                    applyTabVisible();
                }
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    /**
     * 点击空白处：先提交正在编辑的输入框，再走默认逻辑。
     *
     * <p>{@code EditBox.setFocused(false)} 只在「焦点在控件之间转移」时被调用，
     * 点面板空白并不经过它——所以必须在这里主动提交（用户实测「点没有按钮的位置 没用」）。
     */
    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) {
        commitFocusedBox();
        return super.mouseClicked(event, doubleClick);
    }

    /**
     * 🔴 **高级页不再滚动**（用户 2026-11-02 实测反馈「这个滚动怪怪的」）。
     *
     * <p>原版 {@code Screen} 没有滚动容器，自己拿 scissor 裁一个「假滚动」的代价是：
     * 滚了之后不知道自己在哪、一半控件被裁掉、滚到边界还停不住——比内容溢出更难用。
     * 改为**贴底布局**（见 {@link #layoutWidgets()}）：控件在可用高度内等距摊开，
     * 装不下就压行距，再装不下让调试模式按钮让位，「关闭」永远在最下面可点。
     *
     * <p>所以这里**不覆写** {@code mouseScrolled}，交回原版默认（什么都不做）。
     */

    @Override
    public void onClose() {
        commitFocusedBox();
        super.onClose();
    }

    /** 提交当前有焦点的数字输入框（没有则什么都不做） */
    private void commitFocusedBox() {
        for (NumBox box : new NumBox[]{intervalMinBox, intervalMaxBox, suppressBox, warnBox, essenceBox}) {
            if (box != null && box.isFocused()) {
                box.commitNow();
            }
        }
        for (FloorBox box : floorBoxes) {
            if (box != null && box.isFocused()) {
                box.commitNow();
            }
        }
        if (attrPoolBox != null && attrPoolBox.isFocused()) {
            attrPoolBox.commitNow();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false; // 单机也别暂停世界——切人要看世界
    }
}