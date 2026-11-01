package dev.lx.multibody.mixin;

import dev.lx.multibody.Multibody;
import dev.lx.multibody.session.MultibodySessions;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 临时诊断（1.8.10，验证完就删）：击退到底有没有被算出来。
 *
 * <p>原版 `LivingEntity.knockback(strength, x, z, source, damageAmount)` 第一件事就是
 * `strength *= (1 - knockback_resistance)`，**结果 ≤ 0 直接 return**——所以只要抗性被搞成 1，
 * 击退就是彻底没有（不是变弱）。这条日志能一眼看出是"没算"还是"算了但被抹掉"。
 */
@Mixin(LivingEntity.class)
public abstract class MixinKnockbackDiag {
    @Inject(method = "knockback(DDDLnet/minecraft/world/damagesource/DamageSource;F)V", at = @At("HEAD"))
    private void multibody$diagKnockback(double strength, double dx, double dz,
                                         DamageSource source, float damageAmount, CallbackInfo ci) {
        LivingEntity self = (LivingEntity) (Object) this;
        double resist = self.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE);
        Multibody.LOGGER.info("[multibody] KB-DIAG knockback target={} strength={} resist={} eff={} dmg={} vec=({}, {}) inSession={}",
            self.getName().getString(), strength, resist, strength * (1.0 - resist), damageAmount, dx, dz,
            MultibodySessions.has(self.getUUID()));
    }
}
