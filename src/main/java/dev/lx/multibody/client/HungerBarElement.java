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
 * 原版饥饿条的替代品（M4-3，1.7.8 起照原版**分层绘制**）。
 *
 * <p><b>为什么必须换</b>：服务端把饥饿同步成**比例**（绝对量 / cap × 20），原版鸡腿就按
 * 「x/20」画。分身后每具身体 cap 只有 20/n，于是 cap=2 时**一根鸡腿 = 0.1 点真实饥饿**，
 * 掉得飞快、也读不出自己这一份还剩多少。
 *
 * <p><b>分层（关键）</b>：原版 `Hud.extractFood` 是**先画空图标打底、再在上面盖彩色图标**——
 * 那层"描边/黑框"就是底图，缺了它整条看着发飘。所以这里也照做：
 * 每格先 `food_empty`，再按饥饿值盖 `food_full` / `food_half`。
 *
 * <p><b>格数</b>：`ceil(cap / 2)`，最多 10。原版的 10 格是**绑定 cap=20** 的常量；
 * cap 变小后多画出来的空格是"根本不存在的容量"，会让人误以为饥饿见底（1.7.6 实测）。
 *
 * <p>坐标照抄原版：x 从 `guiWidth/2 + 91` 起、每格往左 8px、每格 9×9、y = `guiHeight - 39`。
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
        int food = self.food();                        // **绝对值**，不是缩放值
        int cap = Math.min(20, self.foodCap());
        int icons = Math.min(10, (cap + 1) / 2);       // ceil(cap/2)：不画不存在的容量

        for (int i = 0; i < icons; i++) {
            int x = right - i * 8 - 9;
            // ① 打底：空图标（那层"描边"）
            g.blitSprite(RenderPipelines.GUI_TEXTURED, empty, x, y, 9, 9);
            // ② 覆盖：该格前半对应的饥饿点
            int points = i * 2 + 1;
            if (points < food) {
                g.blitSprite(RenderPipelines.GUI_TEXTURED, full, x, y, 9, 9);
            } else if (points == food) {
                g.blitSprite(RenderPipelines.GUI_TEXTURED, half, x, y, 9, 9);
            }
        }
    }
}
