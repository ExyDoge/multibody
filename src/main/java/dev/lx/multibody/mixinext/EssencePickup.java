package dev.lx.multibody.mixinext;

import dev.lx.multibody.session.MultibodyCapacity;
import dev.lx.multibody.session.MultibodyEssence;
import dev.lx.multibody.session.MultibodySessions;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import java.util.UUID;

/**
 * 掉落实体的两道闸（mixin 包只能放 @Mixin 类，判定本体放这里）：
 * 占位符 → 丢弃；属性残渣 → 只由**它的主人**拾取并结算。
 *
 * <p>2026-10-27 用户实测后修正：原来要求"主人当前有会话"，
 * 会话一关残渣就永远躺在地上捡不起来。改成认主（tag 里的 owner UUID），
 * 有会话没会话都能捡；闲置分身 / 其他玩家碰到既不拾取也不消失。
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
        if (!(player instanceof ServerPlayer picker)) {
            return true;
        }
        UUID owner = MultibodyEssence.ownerOf(stack);
        boolean isOwner = owner != null
            ? owner.equals(picker.getUUID())
            // 旧版残渣没有 owner 字段：退化为"只有本会话主视角能捡"，避免被闲置分身误吞
            : MultibodySessions.has(picker.getUUID());
        if (!isOwner) {
            return true; // 不是主人 / 闲置分身：残渣留在地上，不消失
        }
        if (MultibodyEssence.apply(picker, stack)) {
            entity.discard();
        }
        return true;
    }

    /**
     * 残渣定时消失（config essence_despawn_sec，默认 300 = 原版 5 分钟同款；
     * 0 = 永不消失）。@return true = 已 discard（调用方 cancel 原版 tick）
     */
    public static boolean handleDespawn(ItemEntity entity) {
        if (entity.level().isClientSide()) {
            return false;
        }
        if (!MultibodyEssence.isEssence(entity.getItem())) {
            return false;
        }
        int seconds = dev.lx.multibody.MultibodyConfig.get().essenceDespawnSec();
        if (seconds <= 0 || entity.getAge() < seconds * 20) {
            return false;
        }
        entity.discard();
        return true;
    }
}
