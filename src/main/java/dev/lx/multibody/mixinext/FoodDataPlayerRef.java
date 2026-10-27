package dev.lx.multibody.mixinext;

import net.minecraft.world.entity.player.Player;

/**
 * FoodData 的 player 反向引用（26.3 FoodData 本身不持有 player）——由 MixinPlayer 在构造器注入。
 * ⚠️ 必须放在 mixin 包之外：mixins.json 声明的包里的类会被 mixin 子系统接管，
 * 直接引用会抛 IllegalClassLoadError（0.4.0 实测踩过）。
 */
public interface FoodDataPlayerRef {
    void multibody$setPlayer(Player player);

    Player multibody$player();
}
