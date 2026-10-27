package dev.lx.multibody.session;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;

/**
 * 属性残渣（死亡路线 N）：回响碎片 + CUSTOM_DATA 标记，承载阵亡分身全部 cap 的一半。
 * 只有当前操控的身体（会话真身）碰到才拾取（MixinItemEntity 拦截）；
 * 拾取 = 对应 cap 永久 +残渣值（current 不动）；5 分钟无人拾取自然消失（物品语义）。
 */
public final class MultibodyEssence {
    private static final CompoundTag MARKER = new CompoundTag();

    static {
        MARKER.putBoolean("multibody_essence", true);
    }

    private MultibodyEssence() {}

    public static ItemStack create(ServerPlayer dead) {
        ItemStack stack = new ItemStack(Items.ECHO_SHARD);
        CompoundTag tag = MARKER.copy();
        tag.putDouble("maxHealth", attr(dead, Attributes.MAX_HEALTH) / 2.0);
        tag.putDouble("speed", attr(dead, Attributes.MOVEMENT_SPEED) / 2.0);
        tag.putDouble("blockReach", attr(dead, Attributes.BLOCK_INTERACTION_RANGE) / 2.0);
        tag.putDouble("entityReach", attr(dead, Attributes.ENTITY_INTERACTION_RANGE) / 2.0);
        tag.putInt("hungerCap", Math.max(1, MultibodyHunger.capOf(dead) / 2));
        tag.putDouble("capacity", MultibodyCapacity.capOf(dead) / 2.0);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        return stack;
    }

    public static boolean isEssence(ItemStack stack) {
        if (stack.isEmpty()) {
            return false;
        }
        CustomData custom = stack.get(DataComponents.CUSTOM_DATA);
        return custom != null && custom.matchedBy(MARKER);
    }

    /**
     * 拾取结算：全部 cap 永久 +残渣值，current 不动（DESIGN.md §7 N 路线）。
     * current 不涨，但可能超过**新**上限的情况不存在（上限只增），故无需钳制血量；
     * 背包容量增加后锁定区自动解锁由 MultibodyCapacity.enforce 完成。
     *
     * @return true = 结算成功（调用方应销毁残渣实体）
     */
    public static boolean apply(ServerPlayer picker, ItemStack stack) {
        CustomData custom = stack.get(DataComponents.CUSTOM_DATA);
        if (custom == null) {
            return false;
        }
        CompoundTag tag = custom.copyTag();
        // 26.3 CompoundTag 数值读取返回 Optional
        addAttr(picker, Attributes.MAX_HEALTH, tag.getDouble("maxHealth").orElse(0.0));
        addAttr(picker, Attributes.MOVEMENT_SPEED, tag.getDouble("speed").orElse(0.0));
        addAttr(picker, Attributes.BLOCK_INTERACTION_RANGE, tag.getDouble("blockReach").orElse(0.0));
        addAttr(picker, Attributes.ENTITY_INTERACTION_RANGE, tag.getDouble("entityReach").orElse(0.0));
        MultibodyHunger.set(picker.getUUID(), MultibodyHunger.capOf(picker) + tag.getInt("hungerCap").orElse(1));
        MultibodyCapacity.set(picker.getUUID(), MultibodyCapacity.capOf(picker) + tag.getDouble("capacity").orElse(0.0));
        // 格数上限涨了 → 立刻把锁定区的占位符撤掉（同一 tick 内看到新格位）
        MultibodyCapacity.enforce(picker);
        picker.sendSystemMessage(net.minecraft.network.chat.Component.literal(String.format(
            "✦ 拾取属性残渣：生命上限 +%.1f / 饥饿上限 +%d / 背包格数 +%.1f",
            tag.getDouble("maxHealth").orElse(0.0),
            tag.getInt("hungerCap").orElse(0),
            tag.getDouble("capacity").orElse(0.0))));
        return true;
    }

    public static void spawn(ServerPlayer dead) {
        ItemStack stack = create(dead);
        dead.level().addFreshEntity(new ItemEntity(dead.level(), dead.getX(), dead.getY() + 0.5, dead.getZ(), stack));
    }

    /** 在指定世界/坐标生成残渣（主视角阵亡：落在死亡点而不是重生点） */
    public static void dropAt(net.minecraft.server.level.ServerLevel level, net.minecraft.world.phys.Vec3 at, ItemStack stack) {
        level.addFreshEntity(new ItemEntity(level, at.x, at.y + 0.5, at.z, stack));
    }

    private static double attr(ServerPlayer body, Holder<Attribute> attribute) {
        var instance = body.getAttribute(attribute);
        return instance == null ? 0 : instance.getBaseValue();
    }

    private static void addAttr(ServerPlayer body, Holder<Attribute> attribute, double value) {
        var instance = body.getAttribute(attribute);
        if (instance != null) {
            instance.setBaseValue(instance.getBaseValue() + value);
        }
    }
}
