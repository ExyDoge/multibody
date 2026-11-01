package dev.lx.multibody.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * 「属性重置为原版」的二次确认屏。
 *
 * <p>为什么要单独一屏而不是 {@code Screen} 里弹个框：原版没有通用对话框组件，
 * 自绘弹层的"点外面关不掉 / ESC 行为不一致"这些细节比单开一屏更容易做错。
 * 单开一屏还天然拿到 ESC = 取消。
 */
public final class ConfirmResetScreen extends Screen {
    private static final int PANEL_W = 300;
    private static final int PAD = 12;
    private static final int BTN_H = 20;
    private static final int COLOR_BG = 0xC8101014;
    private static final int COLOR_BORDER = 0xFF5A5A66;
    private static final int COLOR_TITLE = 0xFFFFFFFF;
    private static final int COLOR_TEXT = 0xFFD0D0D0;
    private static final int COLOR_DIM = 0xFF8A8A94;
    private static final int COLOR_WARN = 0xFFFFAA55;

    ConfirmResetScreen() {
        super(Component.literal("确认重置"));
    }

    private int[] geometry() {
        int ph = PAD + 16 + 11 * 4 + 10 + BTN_H + PAD;
        int pw = Math.min(PANEL_W, Math.max(220, this.width - 40));
        return new int[]{(this.width - pw) / 2, Math.max(8, (this.height - ph) / 2), pw, ph};
    }

    @Override
    protected void init() {
        int[] geo = geometry();
        int left = geo[0], top = geo[1], pw = geo[2], ph = geo[3];
        int inner = pw - PAD * 2;
        int bw = (inner - 8) / 2;
        int by = top + ph - PAD - BTN_H;

        Button ok = addRenderableWidget(Button.builder(Component.literal("确认重置"),
                b -> {
                    MultibodyClient.sendCommand("multibody reset");
                    back();
                })
            .tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(
                "把四项属性拨回原版默认，并清除分身的残留存档。")))
            .build());
        ok.setX(left + PAD);
        ok.setY(by);
        ok.setWidth(bw);
        ok.setHeight(BTN_H);

        Button cancel = addRenderableWidget(Button.builder(Component.literal("取消"), b -> back()).build());
        cancel.setX(left + PAD + bw + 8);
        cancel.setY(by);
        cancel.setWidth(bw);
        cancel.setHeight(BTN_H);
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
        g.centeredText(this.font, Component.literal("属性重置为原版？"), cx, y, COLOR_TITLE);
        y += 16;
        g.centeredText(this.font, Component.literal("会把四项属性拨回原版默认值，"), cx, y, COLOR_TEXT);
        y += 11;
        g.centeredText(this.font, Component.literal("并删除本玩家所有分身的残留存档。"), cx, y, COLOR_TEXT);
        y += 11;
        g.centeredText(this.font, Component.literal("物品与经验不受影响。"), cx, y, COLOR_DIM);
        y += 11;
        g.centeredText(this.font, Component.literal("⚠ 需要先关闭会话"), cx, y, COLOR_WARN);

        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
