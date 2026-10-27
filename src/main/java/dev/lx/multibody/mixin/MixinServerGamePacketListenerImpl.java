package dev.lx.multibody.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.lx.multibody.fake.FakePlayerManager;
import dev.lx.multibody.session.MultibodyCapacity;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 占位符交互防线（屏障占位符不可被移动 / 不可被使用 / 不可被拾取）：
 * - 容器点击：目标是占位符槽 → 拒绝（防挪走）；
 * - 使用物品（含右键放置屏障方块）：主/副手持占位符 → 拒绝（防"一不小心放下来"）。
 * 漏网的占位符由每 tick enforce 补位 / 光标清除兜底；掉落实体由 MixinItemEntity 丢弃。
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class MixinServerGamePacketListenerImpl {
    @Shadow
    public ServerPlayer player;

    @Inject(method = "handleContainerClick", at = @At("HEAD"), cancellable = true)
    private void multibody$rejectPlaceholderClick(ServerboundContainerClickPacket packet, CallbackInfo ci) {
        short slotNum = packet.slotNum();
        if (slotNum < 0) {
            return; // 拖分 / 丢出光标等负槽位
        }
        ServerPlayer player = this.player;
        var menu = player.containerMenu;
        if (slotNum >= menu.slots.size()) {
            return;
        }
        var slot = menu.slots.get(slotNum);
        if (slot.container == player.getInventory()
            && slot.getContainerSlot() < 36
            && MultibodyCapacity.isPlaceholder(slot.getItem())) {
            // 26.x 容器点击 = 客户端预测 + 服务端校验：拒绝后必须显式回滚预测。
            // 交换/快捷键/双击会同时改多个槽 → 单槽回滚不够，整包内容同步最稳。
            player.connection.send(new net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket(
                menu.containerId, menu.getStateId(), menu.getItems(), menu.getCarried()));
            player.connection.send(new net.minecraft.network.protocol.game.ClientboundSetCursorItemPacket(
                menu.getCarried()));
            ci.cancel();
        }
    }

    @Inject(method = {"handleUseItem", "handleUseItemOn"}, at = @At("HEAD"), cancellable = true)
    private void multibody$rejectPlaceholderUse(CallbackInfo ci) {
        ServerPlayer player = this.player;
        if (MultibodyCapacity.isPlaceholder(player.getMainHandItem())
            || MultibodyCapacity.isPlaceholder(player.getOffhandItem())) {
            ci.cancel();
        }
    }

    /**
     * 假人跳过移动反作弊（我们是唯一权威）：原版会把 accept 包的位置当移动校验，
     * 而 firstGood 初始为 (0,0,0) → spawn 点"77 格 too quickly" → teleport 弹回 →
     * 再 accept → 死循环（0.7.0 实测卡死，真人房主因 isSingleplayerOwner 免检所以没这坑）。
     */
    @Inject(method = "shouldCheckPlayerMovement", at = @At("HEAD"), cancellable = true)
    private void multibody$skipMoveCheck(boolean isFallFlying, CallbackInfoReturnable<Boolean> cir) {
        if (FakePlayerManager.isFake(this.player)) {
            cir.setReturnValue(false);
        }
    }

    /**
     * M2c 移动驱动（v2）：tickPlayer 末尾的 absSnapTo(firstGood) 是"客户端权威"位置回滚——
     * 假人没有客户端，服务端 doTick 物理（重力/碰撞/坠落伤害/击退）就是唯一权威，
     * 跳过回滚即全套原版物理生效。0.7.0/0.7.1 的喂移动包方案
     * （目标位在地板里触发新碰撞弹回 + knownMovement 速度反馈爆炸）已废弃。
     */
    @WrapOperation(
        method = "tickPlayer",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;absSnapTo(DDDFF)V")
    )
    private void multibody$skipPositionRevert(net.minecraft.server.level.ServerPlayer player,
                                              double x, double y, double z, float yRot, float xRot,
                                              Operation<Void> original) {
        if (!FakePlayerManager.isFake(player)) {
            original.call(player, x, y, z, yRot, xRot);
        }
        // 假人：不回滚，保留 doTick 的原版物理结果
    }
}
