package dev.lx.multibody.mixin;

import dev.lx.multibody.fake.FakePlayerManager;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 假人不参与进度系统：award 直接跳过——既不弹聊天栏公告
 * （分身持有物品触发的"达成进度"刷屏），也不给假人留独立进度树存档（M3 持久化噪音）。
 * 本 mod 第一个 mixin；M2b 的饥饿/背包容量体系会在此文件继续扩展。
 */
@Mixin(PlayerAdvancements.class)
public abstract class MixinPlayerAdvancements {
    @Shadow
    private ServerPlayer player;

    @Inject(method = "award", at = @At("HEAD"), cancellable = true)
    private void multibody$skipFakes(AdvancementHolder holder, String criterion, CallbackInfoReturnable<Boolean> cir) {
        if (FakePlayerManager.isFake(this.player)) {
            cir.setReturnValue(false);
        }
    }
}
