package dev.lx.multibody.client;

import dev.lx.multibody.net.MultibodyNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

/**
 * 饥饿精确读数：挂在饥饿条右侧，只补文字。
 *
 * <p><b>1.8.0 起只在调试 HUD 打开时画</b>——用户验收后明确「现在的显示没问题了」，
 * 这块文字属于排查用的精确数据（图标只能到"半格"精度，cap 很小时需要真值），
 * 不该常驻在玩法视野里。默认关，需要时 {@code /multibodydebug} 或面板按钮打开。
 */
public final class HungerReadoutElement implements HudElement {
    @Override
    public void extractRenderState(GuiGraphicsExtractor g, DeltaTracker deltaTracker) {
        if (!MultibodyClient.debugHudOn()) {
            return;
        }
        MultibodyNetworking.BodyView self = MultibodyClient.self();
        if (self == null || self.reviving()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        int x = g.guiWidth() / 2 + 96;
        int y = g.guiHeight() - 39;

        g.text(mc.font, Component.literal(String.format("饥饿 %d/%d", self.food(), self.foodCap())),
            x, y, 0xFFFFD070);
        g.text(mc.font, Component.literal(MultibodyClient.partsLabel()), x, y + 10, 0xFF9A9A9A);
    }
}
