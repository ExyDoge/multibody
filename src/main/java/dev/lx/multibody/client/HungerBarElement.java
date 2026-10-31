package dev.lx.multibody.client;

import dev.lx.multibody.net.MultibodyNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.world.effect.MobEffects;

/**
 * 原版饥饿条的替代品（M4-3，1.7.6 起是**真替换**）。
 *
 * <p><b>为什么必须换</b>：服务端把饥饿同步成**比例**（绝对量 / cap × 20），原版鸡腿就按
 * 「x/20」画。分身后每具身体 cap 只有 20/n，于是 cap=2 时**一根鸡腿 = 0.1 点真实饥饿**，
 * 掉得飞快、也读不出自己这一份还剩多少。
 *
 * <p><b>换成什么</b>：图标数量改按**绝对饥饿**画（1 个鸡腿 = 2 点真实饥饿，与原版同一刻度），
 * 于是 cap=2 的身体看上去就是"短短两格"——一眼就知道自己这份很小。
 * 无会话 / cap≥20 时**完全交还原版**（连抖动、饥饿效果贴图都是原版行为）。
 *
 * <p>贴图直接复用原版的 `minecraft:hud/food_full|food_half|food_empty`（以及 Hunger 效果版），
 * 坐标也照抄原版：x 从 `width/2 + 91` 起、每格 8px 往左、y = `height - 39`、每格 9×9。
 */
public final class HungerBarElement implements HudElement {
    private static final Identifier FOOD_FULL = Identifier.withDefaultNamespace("hud/food_full");
    private static final Identifier FOOD_HALF = Identifier.withDefaultNamespace("hud/food_half");
    private static final Identifier FOOD_EMPTY = Identifier.withDefaultNamespace("hud/food_empty");
    private static final Identifier FOOD_FULL_HUNGER = Identifier.withDefaultNamespace("hud/food_full_hunger");
    private static final Identifier FOOD_HALF_HUNGER = Identifier.withDefaultNamespace("hud/food_half_hunger");
    private static final Identifier FOOD_EMPTY_HUNGER = Identifier.withDefaultNamespace("hud/food_empty_hunger");

    /** 原版元素：cap≥20 或没有会话时直接转发给它 */
    private final HudElement original;

    public HungerBarElement(HudElement original) {
        this.original = original;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, DeltaTracker deltaTracker) {
        MultibodyNetworking.BodyView self = MultibodyClient.self();
        if (self == null || self.reviving() || self.foodCap() >= 20) {
            original.extractRenderState(g, deltaTracker); // 原版行为，一字不改
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        boolean hungerEffect = mc.player.hasEffect(MobEffects.HUNGER);
        Identifier full = hungerEffect ? FOOD_FULL_HUNGER : FOOD_FULL;
        Identifier half = hungerEffect ? FOOD_HALF_HUNGER : FOOD_HALF;
        Identifier empty = hungerEffect ? FOOD_EMPTY_HUNGER : FOOD_EMPTY;

        int right = g.guiWidth() / 2 + 91;
        int y = g.guiHeight() - 39;
        int food = self.food(); // **绝对值**，不是缩放值
        int cap = Math.min(20, self.foodCap());

        // ★ 图标个数 = ceil(cap / 2)，不是恒 10。
        //   1.7.6 的首版画满 10 格，于是 cap=4 的身体显示成「2 格满 + 8 格空」，
        //   看起来像只剩 20% 饥饿（用户实测截图）。**空图标应该只表示 cap 内没吃饱的部分**，
        //   超出 cap 的容量根本不存在，不该画出来。
        int icons = Math.min(10, (cap + 1) / 2);

        for (int i = 0; i < icons; i++) {
            int x = right - i * 8 - 9;
            int points = i * 2 + 1; // 该图标"前半"对应的饥饿点
            Identifier sprite;
            if (points < food) {
                sprite = full;
            } else if (points == food) {
                sprite = half;
            } else {
                sprite = empty;
            }
            g.blitSprite(RenderPipelines.GUI_TEXTURED, sprite, x, y, 9, 9);
        }
    }
}
