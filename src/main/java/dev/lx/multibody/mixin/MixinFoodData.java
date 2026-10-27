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
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 饥饿「比例门槛 + 绝对池子」（DESIGN.md §3 v1.3）：
 * - add（两条 eat 重载的共同漏斗）TAIL：进食封顶到 body 上限，饱和度钳到 foodLevel；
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
