package dev.lx.multibody.mixin;

import dev.lx.multibody.session.MultibodyCapacity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 死亡掉落前剥除占位符（/kill 自杀等路径的屏障爆出治理；占位符是假物品，直接消失） */
@Mixin(Inventory.class)
public abstract class MixinInventory {
    @Shadow
    public abstract ItemStack getItem(int slot);

    @Shadow
    public abstract void setItem(int slot, ItemStack stack);

    @Inject(method = "dropAll", at = @At("HEAD"))
    private void multibody$stripPlaceholders(CallbackInfo ci) {
        Inventory self = (Inventory) (Object) this;
        for (int i = 0; i < 36; i++) {
            if (MultibodyCapacity.isPlaceholder(this.getItem(i))) {
                this.setItem(i, ItemStack.EMPTY);
            }
        }
    }
}
