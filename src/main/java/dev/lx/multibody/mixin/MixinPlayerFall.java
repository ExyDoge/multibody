package dev.lx.multibody.mixin;

import dev.lx.multibody.fake.FakePlayerManager;
import dev.lx.multibody.session.MultibodyFall;
import dev.lx.multibody.session.MultibodySessions;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 会话身体（真身+假人）的坠落伤害由 mod 峰值钩子独家结算（掉落高度随灵魂互换，
 * 原版链读不到换身前高度）——原版 fallOn → causeFallDamage 对会话身体屏蔽，防双份。
 * 非会话玩家不受影响。
 */
@Mixin(Player.class)
public abstract class MixinPlayerFall {
    @Inject(method = "causeFallDamage", at = @At("HEAD"), cancellable = true)
    private void multibody$suppressVanillaFall(double fallDistance, float multiplier, DamageSource source, CallbackInfoReturnable<Boolean> cir) {
        Player self = (Player) (Object) this;
        if (!MultibodyFall.isApplying()
            && (MultibodySessions.has(self.getUUID()) || FakePlayerManager.isFake(self.getUUID()))) {
            cir.setReturnValue(false);
        }
    }
}
