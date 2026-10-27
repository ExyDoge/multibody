package dev.lx.multibody.mixin;

import dev.lx.multibody.session.MultibodyCapacity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 掉落实体的占位符不可拾取：碰到即丢弃实体（死亡掉落 / 异常路径漏出的占位符收敛） */
@Mixin(ItemEntity.class)
public abstract class MixinItemEntity {
    @Inject(method = "playerTouch", at = @At("HEAD"), cancellable = true)
    private void multibody$discardPlaceholder(Player player, CallbackInfo ci) {
        ItemEntity self = (ItemEntity) (Object) this;
        if (MultibodyCapacity.isPlaceholder(self.getItem())) {
            self.discard();
            ci.cancel();
        }
    }
}
