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

    /** 撤回客户端预测用的 sequence 确认（26.x 客户端预测模型的服务端回执） */
    @Shadow
    public abstract void ackBlockChangesUpTo(int sequence);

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

    /**
     * 右键使用 / 对方块使用：手持占位符 → 拒绝。
     *
     * <p>⚠️ 1.8.4 实测 C6：「屏障能被放下来」——只在客户端显示，退出重进消失（幽灵方块）。
     * 根因 = 26.x 的**客户端预测**：客户端先本地把方块放上去并记一条 sequence，
     * 服务端 cancel 后**必须回 ack**（{@code ackBlockChangesUpTo}）客户端才知道要撤回预测。
     * 只 cancel 不回 ack，预测就永远挂在客户端世界里。
     * 光靠每 tick 的 enforce 也不行——它管的是背包槽位，不管世界里那块幽灵方块。
     */
    @Inject(method = "handleUseItemOn", at = @At("HEAD"), cancellable = true)
    private void multibody$rejectPlaceholderUseOn(ServerboundUseItemOnPacket packet, CallbackInfo ci) {
        if (!multibody$holdingPlaceholder()) {
            return;
        }
        ci.cancel();
        // 撤回客户端预测：ack 让客户端丢掉这一条预测记录；
        // 再补一份真实方块状态，把已经被画上去的那一格按回原样。
        this.ackBlockChangesUpTo(packet.sequence());
        this.player.connection.send(new net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket(
            this.player.level(), packet.hitResult().getBlockPos()));
        this.multibody$resyncInventory();
    }

    @Inject(method = "handleUseItem", at = @At("HEAD"), cancellable = true)
    private void multibody$rejectPlaceholderUse(ServerboundUseItemPacket packet, CallbackInfo ci) {
        if (!multibody$holdingPlaceholder()) {
            return;
        }
        ci.cancel();
        this.ackBlockChangesUpTo(packet.sequence());
        this.multibody$resyncInventory();
    }

    private boolean multibody$holdingPlaceholder() {
        ServerPlayer player = this.player;
        return MultibodyCapacity.isPlaceholder(player.getMainHandItem())
            || MultibodyCapacity.isPlaceholder(player.getOffhandItem());
    }

    /**
     * 退回客户端预测的物品消耗（C6 第二个症状：占位符那一格"消失"，重开背包才回来）。
     * 26.x 客户端预测会先本地把手里那件吃掉；服务端拒绝后必须整包同步，
     * 否则本地槽位与服务端不一致——与 0.6.2 处理容器点击粘滞是同一套做法。
     */
    private void multibody$resyncInventory() {
        var menu = this.player.inventoryMenu;
        this.player.connection.send(new net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket(
            menu.containerId, menu.getStateId(), menu.getItems(), menu.getCarried()));
        this.player.connection.send(new net.minecraft.network.protocol.game.ClientboundSetCursorItemPacket(
            menu.getCarried()));
        this.player.inventoryMenu.broadcastChanges();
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
