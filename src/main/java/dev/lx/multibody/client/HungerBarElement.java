package dev.lx.multibody.client;

import dev.lx.multibody.net.MultibodyNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

/**
 * 饥饿绝对读数（M4-3）：挂在原版 FOOD_BAR 之后，只补文字，不动原版鸡腿。
 *
 * <p><b>为什么需要</b>：服务端把饥饿同步成**缩放值**（绝对量 / cap × 20），原版 HUD 就按
 * 「x/20」画鸡腿。分身后每具身体 cap 只有 20/n，于是同样的真实饥饿在屏幕上缩得很快，
 * 玩家既看不出"我这具还剩几点"，也看不出"我的池子有多大"。
 *
 * <p><b>做法</b>：原版条保留（图标/低饥饿抖动/闪烁全归原版），在它右下方补一行
 * 「饥饿 3/10」的绝对值，再补一行当前份数。没有会话时什么都不画。
 */
public final class HungerBarElement implements HudElement {
    @Override
    public void extractRenderState(GuiGraphicsExtractor g, DeltaTracker deltaTracker) {
        MultibodyNetworking.BodyView self = MultibodyClient.self();
        if (self == null || self.reviving()) {
            return; // 没会话 / 待复活：不画
        }
        Minecraft mc = Minecraft.getInstance();
        // 原版饥饿条在底部中央偏右（hotbar 之上）；文字摆在它右侧空档
        int x = g.guiWidth() / 2 + 96;
        int y = g.guiHeight() - 39;

        g.text(mc.font, Component.literal(String.format("饥饿 %d/%d", self.food(), self.foodCap())),
            x, y, 0xFFFFD070);
        g.text(mc.font, Component.literal(MultibodyClient.partsLabel()),
            x, y + 10, 0xFF9A9A9A);
    }
}
