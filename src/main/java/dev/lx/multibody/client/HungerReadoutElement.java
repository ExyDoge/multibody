package dev.lx.multibody.client;

import dev.lx.multibody.net.MultibodyNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

/**
 * 饥饿精确读数（M4-3）：挂在饥饿条之后，只补文字。
 *
 * <p>图标只能表达"半格"精度，分身后 cap 很小时（8 份 → cap=2）半格 = 1 点，
 * 所以额外把绝对量与份数写在旁边。没有会话时什么都不画。
 */
public final class HungerReadoutElement implements HudElement {
    @Override
    public void extractRenderState(GuiGraphicsExtractor g, DeltaTracker deltaTracker) {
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
