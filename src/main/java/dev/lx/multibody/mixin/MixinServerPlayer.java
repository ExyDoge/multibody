package dev.lx.multibody.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.lx.multibody.fake.FakePlayerManager;
import dev.lx.multibody.session.MultibodyFall;
import dev.lx.multibody.session.MultibodyHunger;
import dev.lx.multibody.session.MultibodySessions;
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 血/饥饿同步包缩放（DESIGN.md §3 比例门槛的客户端半边）：
 * 同步给客户端的 food/saturation = floor(绝对值 / cap × 20)——
 * 客户端疾跑门槛（读同步值 >6 = 池子 30%）自动按比例，HUD 显示"填充百分比"。
 * cap=20（无条目）恒等返回。
 *
 * 假人坠落伤害（M2c）：26.3 的 ServerPlayer.checkFallDamage 只做粒子 + super
 * （累积/结算链对无客户端假人实测不生效——真玩家的坠落伤害走客户端权威），
 * 故 mod 侧自管滞空峰值（MultibodyFall），落地时按「峰值-落点」走 causeFallDamage。
 */
@Mixin(ServerPlayer.class)
public abstract class MixinServerPlayer {
    @ModifyExpressionValue(
        method = "doTick",
        at = @At(value = "NEW", target = "Lnet/minecraft/network/protocol/game/ClientboundSetHealthPacket;")
    )
    private ClientboundSetHealthPacket multibody$scaleFoodSync(ClientboundSetHealthPacket original) {
        ServerPlayer self = (ServerPlayer) (Object) this;
        int cap = MultibodyHunger.capOf(self);
        if (cap >= 20) {
            return original;
        }
        int food = self.getFoodData().getFoodLevel();
        float saturation = self.getFoodData().getSaturationLevel();
        int scaledFood = (int) Math.floor(food * 20.0 / cap);
        float scaledSaturation = Math.min(20.0f, saturation * 20.0f / cap);
        return new ClientboundSetHealthPacket(original.getHealth(), Math.min(scaledFood, 20), scaledSaturation);
    }

    @Inject(method = "doTick", at = @At("TAIL"))
    private void multibody$fakeFallDamage(CallbackInfo ci) {
        ServerPlayer self = (ServerPlayer) (Object) this;
        // 会话内所有身体（真身 + 假人）统一走 mod 峰值结算（掉落高度随灵魂互换）
        if (!FakePlayerManager.isFake(self) && !MultibodySessions.has(self.getUUID())) {
            return; // 非会话玩家走客户端权威路径
        }
        // ⚠ 1.8.5 实测反馈：「分身在碰到水时似乎会受到掉落伤害」——这条坐实了。
        //   原来把 onGround / isInWater / onClimbable / isFallFlying 混成一个 grounded，
        //   于是「从高处砸进水里」也算"落地"，峰值差直接结算伤害；原版里水/梯子/鞘翅都会
        //   重置坠落高度，根本不该受伤。修 = 分两类：真落地才结算，其余一律只清峰值。
        boolean landed = self.onGround();
        boolean fallCancelled = self.isInWater() || self.onClimbable() || self.isFallFlying();
        if (fallCancelled) {
            MultibodyFall.clear(self.getUUID());
            return;
        }
        if (landed) {
            Double peak = MultibodyFall.peakOrNull(self.getUUID());
            if (peak != null) {
                double fall = peak - self.getY();
                if (fall > 3.0) {
                    MultibodyFall.setApplying(true);
                    try {
                        self.causeFallDamage(fall, 1.0f, self.damageSources().fall());
                    } finally {
                        MultibodyFall.setApplying(false);
                    }
                }
                MultibodyFall.clear(self.getUUID());
            }
        } else {
            MultibodyFall.update(self.getUUID(), self.getY());
        }
    }
}
