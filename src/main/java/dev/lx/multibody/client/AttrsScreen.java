package dev.lx.multibody.client;

import dev.lx.multibody.MultibodyConfig;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 「属性池与保底」子页。
 *
 * <p><b>为什么单开一页</b>：这两项是**低频但需要读写**的配置——塞进「高级」页会变成一堵墙，
 * 而它们又不像"开关"那样一眼能改。单开一页还能放说明文字。
 *
 * <p><b>作用域</b>：改的是 {@code config/multibody.json}，**只影响下次开启会话**
 * （1.8.13 定的配置语义：config 只管默认值，实际生效值在会话快照里）。
 * 所以本页顶部的说明必须写清楚这一点，否则玩家改完发现没生效会以为坏了。
 *
 * <p><b>为什么不做成"勾选属性"的多选列表</b>：原版 {@code Screen} 没有滚动容器，
 * 而 {@code BuiltInRegistries.ATTRIBUTE} 有几十项，全列出来放不下。改为
 * **在文本输入框里写属性 ID**（逗号分隔），旁边给一行常用候选按钮，覆盖 95% 的用法。
 */
public final class AttrsScreen extends Screen {
    private static final int PANEL_W = 420;
    private static final int PAD = 14;
    private static final int STEP_H = 20;
    private static final int CONTROL_H = 26;
    private static final int BTN_H = 20;
    private static final int LABEL_W = 72;

    private static final int COLOR_BG = 0xC8101014;
    private static final int COLOR_BORDER = 0xFF5A5A66;
    private static final int COLOR_TEXT = 0xFFD0D0D0;
    private static final int COLOR_DIM = 0xFF8A8A94;
    private static final int COLOR_HINT = 0xFF6A6A76;

    /**
     * 可均分的属性候选。
     *
     * <p>🔴 **判据不是「ID 存在」，是「玩家基值 ≠ 0 且不被原版覆写」**（用户 2026-11-01 纠正）：
     * armor 这类属性的玩家基值本来就是 0，护甲全靠装备的 modifier 往上加——
     * 把 0 分成 n 份还是 0，均分**没有任何意义**。luck 同理。
     *
     * <p>下面这些的基值是**游戏内 /attribute 实测**得到的（26.3）：
     * <pre>
     * jump_strength       0.42
     * gravity             0.08
     * scale               1.0
     * safe_fall_distance  3.0
     * block_break_speed   1.0
     * attack_damage       2.0
     * </pre>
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

    private net.minecraft.client.gui.components.EditBox attrBox;
    private final Button[] presetButtons = new Button[PRESETS.length];
    private final net.minecraft.client.gui.components.EditBox[] floorBoxes =
        new net.minecraft.client.gui.components.EditBox[4];
    private Button doneButton;
    private Button resetButton;

    AttrsScreen() {
        super(Component.literal("属性池与保底"));
    }

    private int[] geometry() {
        int ph = PAD + 16 + 14 + CONTROL_H + PRESETS.length * 0 + 2 * (STEP_H + 6)
            + CONTROL_H * 4 + 28 + BTN_H + PAD;
        ph = PAD + 18 + 14 + CONTROL_H + 4 * (STEP_H + 8) + CONTROL_H + 30 + BTN_H + PAD;
        int pw = Math.min(PANEL_W, Math.max(300, this.width - 30));
        return new int[]{(this.width - pw) / 2, Math.max(8, (this.height - ph) / 2), pw, ph};
    }

    @Override
    protected void init() {
        int[] geo = geometry();
        int left = geo[0], top = geo[1], pw = geo[2], ph = geo[3];
        int x0 = left + PAD + LABEL_W;
        int right = left + pw - PAD;
        int y = top + PAD + 34;

        MultibodyConfig cfg = MultibodyConfig.get();

        // ——— 属性池：一个输入框（逗号分隔）———
        attrBox = addRenderableWidget(new net.minecraft.client.gui.components.EditBox(
            this.font, x0, y, right - x0, STEP_H, Component.literal("")));
        attrBox.setMaxLength(200);
        attrBox.setValue(String.join(", ", cfg.splitAttributes()));
        attrBox.setTooltip(Tooltip.create(Component.literal(
            "参与均分的属性 ID，逗号分隔。留空 = 只均分四项基础属性。\n"
                + "四项基础（生命/移速/双方块与实体交互距离）永远均分，不用写在这里。")));
        y += STEP_H + 8;

        // ——— 常用属性快捷按钮（点击切换该属性是否在池子里）———
        int bw = (right - x0 - 2 * 6) / 3;
        for (int i = 0; i < PRESETS.length; i++) {
            final String id = PRESETS[i][1];
            final String label = PRESETS[i][0];
            presetButtons[i] = addRenderableWidget(Button.builder(
                    Component.literal(label), b -> togglePreset(id))
                .tooltip(Tooltip.create(Component.literal(id + "\n点击加入 / 移出属性池。")))
                .build());
            int bx = x0 + (i % 3) * (bw + 6);
            int by = y + (i / 3) * (STEP_H + 6);
            presetButtons[i].setX(bx);
            presetButtons[i].setY(by);
            presetButtons[i].setWidth(bw);
            presetButtons[i].setHeight(STEP_H);
        }
        y += 2 * (STEP_H + 6) + 8;

        // ——— 四项保底 ———
        double[] floors = {cfg.floorMaxHealth(), cfg.floorSpeed(),
            cfg.floorBlockReach(), cfg.floorEntityReach()};
        String[] floorLabels = {"生命保底", "移速保底", "方块距离", "实体距离"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            net.minecraft.client.gui.components.EditBox box =
                addRenderableWidget(new net.minecraft.client.gui.components.EditBox(
                    this.font, x0, y, 80, STEP_H, Component.literal("")));
            box.setMaxLength(8);
            box.setValue(trimZeros(floors[i]));
            box.setTooltip(Tooltip.create(Component.literal(
                "均分后每具身体这一项至少保留多少。\n不会超过原版默认值。")));
            box.setResponder(text -> {
                try {
                    double v = Double.parseDouble(text.trim());
                    applyFloor(idx, v);
                } catch (NumberFormatException ignored) {
                    // 输入过程中的半成品不提交
                }
            });
            floorBoxes[i] = box;
            y += STEP_H + 8;
        }

        y += 4;
        int halfW = (right - x0 - 8) / 2;
        doneButton = addRenderableWidget(Button.builder(Component.literal("返回"), b -> back())
            .build());
        doneButton.setX(x0);
        doneButton.setY(y);
        doneButton.setWidth(halfW);
        doneButton.setHeight(BTN_H);

        resetButton = addRenderableWidget(Button.builder(Component.literal("恢复默认"),
                b -> restoreDefaults())
            .tooltip(Tooltip.create(Component.literal("属性池清空、四项保底回到内置默认。")))
            .build());
        resetButton.setX(x0 + halfW + 8);
        resetButton.setY(y);
        resetButton.setWidth(halfW);
        resetButton.setHeight(BTN_H);
    }

    private void back() {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        mc.gui.setScreen(new PanelScreen());
        MultibodyClient.request();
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
        attrBox.setValue(String.join(", ", cur));
        refreshPresetMarks();
    }

    private void refreshPresetMarks() {
        List<String> cur = MultibodyConfig.get().splitAttributes();
        for (int i = 0; i < PRESETS.length; i++) {
            boolean on = cur.contains(PRESETS[i][1]);
            presetButtons[i].setMessage(Component.literal(
                (on ? "\u00a7a+ " : "\u00a77  ") + PRESETS[i][0]));
        }
    }

    /** 提交属性池文本框（失焦 / 回车） */
    private void commitAttrs() {
        String raw = attrBox.getValue().trim();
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
        attrBox.setValue(String.join(", ", out));
        refreshPresetMarks();
    }

    private void applyFloor(int idx, double v) {
        MultibodyConfig cfg = MultibodyConfig.get();
        switch (idx) {
            case 0 -> cfg.setDouble("max_health", Math.clamp(v, 0.5, 20.0));
            case 1 -> cfg.setDouble("speed", Math.clamp(v, 0.005, 0.10));
            case 2 -> cfg.setDouble("block_reach", Math.clamp(v, 0.5, 4.5));
            default -> cfg.setDouble("entity_reach", Math.clamp(v, 0.5, 3.0));
        }
    }

    private void restoreDefaults() {
        MultibodyConfig.get().setList("split_attributes", List.of());
        MultibodyConfig cfg = MultibodyConfig.get();
        cfg.setDouble("max_health", 1.0);
        cfg.setDouble("speed", 0.03);
        cfg.setDouble("block_reach", 1.5);
        cfg.setDouble("entity_reach", 1.0);
        attrBox.setValue("");
        double[] d = {1.0, 0.03, 1.5, 1.0};
        for (int i = 0; i < 4; i++) {
            floorBoxes[i].setValue(trimZeros(d[i]));
        }
        refreshPresetMarks();
    }

    private static String trimZeros(double v) {
        String s = String.format("%.3f", v);
        while (s.contains(".") && (s.endsWith("0"))) {
            s = s.substring(0, s.length() - 1);
        }
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        int[] geo = geometry();
        int left = geo[0], top = geo[1], pw = geo[2], ph = geo[3];
        g.fill(left, top, left + pw, top + ph, COLOR_BG);
        g.outline(left, top, pw, ph, COLOR_BORDER);

        int x = left + PAD;
        int y = top + PAD;
        g.text(this.font, "属性池与保底", x, y, COLOR_TEXT);
        y += 14;
        g.text(this.font, "改这里是改 config —— 只影响下次开启会话", x, y, COLOR_HINT);

        // 行标签（与 init 的坐标对应）
        int labelY = top + PAD + 34;
        g.text(this.font, "属性池", x, labelY + 6, COLOR_DIM);
        int floorStart = labelY + STEP_H + 8 + 2 * (STEP_H + 6) + 8;
        String[] names = {"生命保底", "移速保底", "方块距离", "实体距离"};
        for (int i = 0; i < 4; i++) {
            g.text(this.font, names[i], x, floorStart + i * (STEP_H + 8) + 6, COLOR_DIM);
        }

        refreshPresetMarks();
        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
        boolean handled = super.keyPressed(event);
        // ⚠ 用 isConfirmation()，不要比 GLFW 键码：org.lwjgl 不在编译类路径上
        if (event.isConfirmation()) {
            commitAttrs();
        }
        return handled;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
