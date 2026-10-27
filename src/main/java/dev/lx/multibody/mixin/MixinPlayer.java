package dev.lx.multibody.mixin;

import com.mojang.authlib.GameProfile;
import dev.lx.multibody.mixinext.FoodDataPlayerRef;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodData;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 给每个 Player 的 FoodData 挂上 player 反向引用（饥饿 cap 查表用） */
@Mixin(Player.class)
public abstract class MixinPlayer {
    @Shadow
    public abstract FoodData getFoodData();

    @Inject(method = "<init>", at = @At("RETURN"))
    private void multibody$linkFoodData(Level level, GameProfile gameProfile, CallbackInfo ci) {
        ((FoodDataPlayerRef) this.getFoodData()).multibody$setPlayer((Player) (Object) this);
    }
}
