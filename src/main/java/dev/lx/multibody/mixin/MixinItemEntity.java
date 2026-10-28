package dev.lx.multibody.mixin;

import dev.lx.multibody.mixinext.EssencePickup;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 掉落实体三道闸（判断本体在 mixinext.EssencePickup）：
 * 屏障占位符碰到即丢弃；属性残渣只由当前操控的身体拾取并结算；残渣按 config 定时消失。
 */
@Mixin(ItemEntity.class)
public abstract class MixinItemEntity {
    @Inject(method = "playerTouch", at = @At("HEAD"), cancellable = true)
    private void multibody$handleItemTouch(Player player, CallbackInfo ci) {
        if (EssencePickup.handleTouch((ItemEntity) (Object) this, player)) {
            ci.cancel();
        }
    }

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void multibody$essenceDespawn(CallbackInfo ci) {
        if (EssencePickup.handleDespawn((ItemEntity) (Object) this)) {
            ci.cancel();
        }
    }
}
