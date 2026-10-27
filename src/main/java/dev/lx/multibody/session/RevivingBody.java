package dev.lx.multibody.session;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.UUID;

/**
 * 待复活分身快照（死亡路线 R）：死亡瞬间的份额状态。
 * 物品/经验按 keepInventory 语义快照（保留则随快照回归，掉落则快照为空）；
 * 峰值/容量/属性基值随快照；重生点 = 该身体自己睡出的床。
 */
public record RevivingBody(
    int slot,
    UUID uuid,
    String name,
    List<ItemStack> inventory,
    int selectedSlot,
    int xpLevel,
    float xpProgress,
    int xpTotal,
    double maxHealth,
    double speed,
    double blockReach,
    double entityReach,
    int hungerCap,
    double capacity,
    ResourceKey<Level> respawnDimension,
    BlockPos respawnPos,
    ServerPlayer.RespawnConfig respawnConfig
) {}
