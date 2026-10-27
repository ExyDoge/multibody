package dev.lx.multibody.mixinext;

import dev.lx.multibody.session.MultibodyCapacity;
import dev.lx.multibody.session.MultibodyEssence;
import dev.lx.multibody.session.MultibodySessions;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * 掉落实体的两道闸的判定本体（mixin 包只能放 @Mixin 类，逻辑放这里）：
 * 占位符 → 丢弃；属性残渣 → 只由当前操控的身体拾取并结算。
 */
public final class EssencePickup {
    private EssencePickup() {}

    /**
     * @return true = 已接管（调用方直接 cancel 原版拾取）；false = 交给原版
     */
    public static boolean handleTouch(ItemEntity entity, Player player) {
        ItemStack stack = entity.getItem();
        if (MultibodyCapacity.isPlaceholder(stack)) {
            entity.discard();
            return true;
        }
        if (!MultibodyEssence.isEssence(stack)) {
            return false;
        }
        // 残渣：一律不从原版拾取路径走（原版会当成普通回响碎片塞进背包）
        if (!(player instanceof ServerPlayer picker) || !MultibodySessions.has(picker.getUUID())) {
            return true; // 闲置分身 / 非本会话玩家：残渣留在地上，不消失
        }
        if (MultibodyEssence.apply(picker, stack)) {
            entity.discard();
        }
        return true;
    }
}
