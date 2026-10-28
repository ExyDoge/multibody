package dev.lx.multibody.mixin;

import dev.lx.multibody.fake.FakePlayerManager;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 假人 playerdata 豁免：save（含 stats / advancements）对假人跳过——
 * 不落 .dat 就没有孤儿档（reset 的逐槽清扫只兜历史残留）。
 * 唯一例外 = 会话挂起那一刻（MultibodyPersist.suspend）：那时要的正是假人的完整状态，
 * 由 FakePlayerManager.saveAndRemove 临时放开（SAVE_ALLOWED）。
 */
@Mixin(PlayerList.class)
public abstract class MixinPlayerList {
    @Inject(method = "save", at = @At("HEAD"), cancellable = true)
    private void multibody$skipFakeSave(ServerPlayer player, CallbackInfo ci) {
        if (FakePlayerManager.isFake(player) && !FakePlayerManager.isSaveAllowed(player.getUUID())) {
            ci.cancel();
        }
    }
}
