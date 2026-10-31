package dev.lx.multibody.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.lx.multibody.mixinext.FoodDataPlayerRef;
import dev.lx.multibody.session.MultibodyHunger;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 饥饿「比例门槛 + 绝对池子」（DESIGN.md §3 v1.3）：
 * - add（两条 eat 重载的共同漏斗）TAIL：进食封顶到 body 上限，饱和度钳到 foodLevel；
 * - **setFoodLevel / setSaturation 入口处钳制**（1.7.4 补）：`add` 是**直接写字段**的，
 *   而原版还有别的路径走 setter —— 最典型的是**和平模式的 `ServerPlayer.tickRegeneration()`**
 *   每 10 tick `setFoodLevel(food+1)` 把饥饿一点点顶回 20（用户实测：面板显示「饥饿 20/2」，
 *   而且是"一步一步涨上去的"）。只堵 `add` 等于漏掉所有 setter 路径。
 * - tick 两个回血门槛常量按 cap 缩放：快回血 20 → capInt（满池），慢回血 18 → capInt×0.9。
 * 无条目（cap=20）时全部恒等返回，vanilla 行为不变。
 */
@Mixin(FoodData.class)
public abstract class MixinFoodData implements FoodDataPlayerRef {
    @Unique
    private Player multibody$player;

    @Override
    public void multibody$setPlayer(Player player) {
        this.multibody$player = player;
    }

    @Override
    public Player multibody$player() {
        return this.multibody$player;
    }

    @Shadow
    public abstract int getFoodLevel();

    @Shadow
    public abstract void setFoodLevel(int foodLevel);

    @Shadow
    public abstract float getSaturationLevel();

    @Shadow
    public abstract void setSaturation(float saturationLevel);

    @Inject(method = "add", at = @At("TAIL"))
    private void multibody$clampToCap(int food, float saturation, CallbackInfo ci) {
        if (this.multibody$player == null) {
            return;
        }
        int cap = MultibodyHunger.capOf(this.multibody$player.getUUID());
        if (this.getFoodLevel() > cap) {
            this.setFoodLevel(cap);
        }
        if (this.getSaturationLevel() > this.getFoodLevel()) {
            this.setSaturation(this.getFoodLevel());
        }
    }

    /**
     * 钳制**所有** setFoodLevel 写入（不止 `add`）。
     * ⚠ 教训：`add` 内部直接写字段，原版另有 setter 调用点（和平模式回血、读档、命令），
     * 只 hook 一个入口必然漏。凡"钳制某个值"，先枚举它的**全部写入路径**再选注入点。
     */
    @ModifyVariable(method = "setFoodLevel", at = @At("HEAD"), argsOnly = true)
    private int multibody$clampSetFoodLevel(int foodLevel) {
        if (this.multibody$player == null) {
            return foodLevel;
        }
        return Math.min(foodLevel, MultibodyHunger.capOf(this.multibody$player.getUUID()));
    }

    /** 饱和度同样钳制：不能超过当前 foodLevel，也不能超过 cap */
    @ModifyVariable(method = "setSaturation", at = @At("HEAD"), argsOnly = true)
    private float multibody$clampSetSaturation(float saturation) {
        if (this.multibody$player == null) {
            return saturation;
        }
        int cap = MultibodyHunger.capOf(this.multibody$player.getUUID());
        return Math.min(saturation, Math.min(this.getFoodLevel(), cap));
    }

    /**
     * `needsFood()` 是「还能不能吃」的判据，原版写死 `foodLevel < 20`。
     * 分身后 cap 可能只有 2，foodLevel 被钳在 2 → 原版判据永远为 true →
     * **玩家可以无限进食，但吃进去的饥饿立刻被钳回去**（用户 1.7.4 实测：enable 8 时无限吃、饥饿不涨）。
     * 修 = 把常量 20 换成该身体的 cap。
     */
    @ModifyExpressionValue(method = "needsFood", at = @At(value = "CONSTANT", args = "intValue=20"))
    private int multibody$needsFoodCap(int original) {
        return this.multibody$player == null
            ? original
            : MultibodyHunger.capOf(this.multibody$player.getUUID());
    }

    /**
     * `hasEnoughFood()` 是疾跑/跳跃的门槛（原版写死 `foodLevel > 6`，即 30%），
     * 同样按 cap 比例缩放——否则 cap=2 时永远不够、cap=20 时又太松。
     */
    @ModifyExpressionValue(method = "hasEnoughFood", at = @At(value = "CONSTANT", args = "floatValue=6.0"))
    private float multibody$hasEnoughFoodThreshold(float original) {
        if (this.multibody$player == null) {
            return original;
        }
        int cap = MultibodyHunger.capOf(this.multibody$player.getUUID());
        return cap >= 20 ? original : cap * 0.3f;
    }

    @ModifyExpressionValue(method = "tick", at = @At(value = "CONSTANT", args = "intValue=20"))
    private int multibody$fastRegenThreshold(int original) {
        return this.multibody$player == null
            ? original
            : MultibodyHunger.capOf(this.multibody$player.getUUID());
    }

    @ModifyExpressionValue(method = "tick", at = @At(value = "CONSTANT", args = "intValue=18"))
    private int multibody$slowRegenThreshold(int original) {
        return this.multibody$player == null
            ? original
            : (int) Math.floor(MultibodyHunger.capOf(this.multibody$player.getUUID()) * 0.9);
    }
}
