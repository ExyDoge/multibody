package dev.lx.multibody.mixin;

import dev.lx.multibody.fake.FakePlayerManager;
import dev.lx.multibody.session.MultibodyKnockback;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 假人挨击退时把那一刻的速度存一份（见 {@link MultibodyKnockback} 的说明）。
 *
 * <p>5 参重载会委托到 6 参，所以只 hook 6 参即可覆盖「默认击退 + 附魔加成」两条路径
 * （近战 `dealDefaultKnockback` / `causeExtraKnockback`、投射物 `doKnockback` 都走这里）。
 */
@Mixin(LivingEntity.class)
public abstract class MixinLivingEntityKnockback {
    @Inject(method = "knockback(DDDLnet/minecraft/world/damagesource/DamageSource;FZ)V", at = @At("TAIL"))
    private void multibody$stashKnockback(double strength, double dx, double dz,
                                          DamageSource source, float damageAmount, boolean noEffect,
                                          CallbackInfo ci) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (FakePlayerManager.isFake(self.getUUID())) {
            MultibodyKnockback.record(self.getUUID(), self.getDeltaMovement());
        }
    }
}
