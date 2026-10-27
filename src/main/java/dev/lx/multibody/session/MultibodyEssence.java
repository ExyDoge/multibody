package dev.lx.multibody.session;

import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;

import java.util.UUID;

/**
 * 属性残渣（死亡路线 N）：回响碎片 + CUSTOM_DATA 标记，承载阵亡身体全部 cap 的一半。
 *
 * <p>拾取规则（2026-10-27 用户实测后定版）：
 * <ul>
 *   <li><b>认主</b>：残渣在 tag 里记下 owner UUID。只有主人能捡，<b>会话结束后也照样能捡</b>
 *       ——1.1.1 之前只认"有会话的身体"，会话一关残渣就成了躺在地上的死物（用户反馈）。</li>
 *   <li>闲置分身 / 其他玩家碰到：既不拾取、也不消失（残渣不会被白白吞掉）。</li>
 *   <li>拾取 = 对应 cap 永久 +残渣值（current 不动），并且**永不突破原版默认值**
 *       （DESIGN.md §7 的几何收敛保证；超出部分直接丢弃，不叠加）。</li>
 * </ul>
 */
public final class MultibodyEssence {
    private static final CompoundTag MARKER = new CompoundTag();

    /** 原版默认 caps（继承上限：任何情况下都不越过它们） */
    private static final double VANILLA_MAX_HEALTH = 20.0;
    private static final double VANILLA_SPEED = 0.10;
    private static final double VANILLA_BLOCK_REACH = 4.5;
    private static final double VANILLA_ENTITY_REACH = 3.0;
    private static final int VANILLA_HUNGER = 20;
    private static final double VANILLA_CAPACITY = 36.0;

    static {
        MARKER.putBoolean("multibody_essence", true);
    }

    private MultibodyEssence() {}

    /** 按死亡身体当前的 cap 造一份残渣（自带"一半"），并记下主人 */
    public static ItemStack create(ServerPlayer dead, UUID owner) {
        ItemStack stack = new ItemStack(Items.ECHO_SHARD);
        CompoundTag tag = MARKER.copy();
        tag.putString("owner", owner.toString());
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

    /** 残渣的主人；旧版（1.1.1 及更早）残渣没有这个字段 → null */
    public static UUID ownerOf(ItemStack stack) {
        CustomData custom = stack.get(DataComponents.CUSTOM_DATA);
        if (custom == null) {
            return null;
        }
        return custom.copyTag().getString("owner")
            .map(s -> {
                try {
                    return UUID.fromString(s);
                } catch (IllegalArgumentException e) {
                    return null;
                }
            })
            .orElse(null);
    }

    /**
     * 拾取结算：全部 cap 永久 +残渣值，current 不动（DESIGN.md §7 N 路线）。
     * 每项都按「原版默认值」封顶——继承绝不突破原版，超出部分直接丢弃。
     * 会话外拾取时同步写持久化（否则下次 enable 会读到旧值）。
     *
     * @return true = 结算成功（调用方应销毁残渣实体）
     */
    public static boolean apply(ServerPlayer picker, ItemStack stack) {
        CustomData custom = stack.get(DataComponents.CUSTOM_DATA);
        if (custom == null) {
            return false;
        }
        CompoundTag tag = custom.copyTag();
        MinecraftServer server = picker.level().getServer();
        UUID id = picker.getUUID();
        boolean inSession = MultibodySessions.has(id);

        // ── 属性基值：按差额封顶 ──
        double addHealth = headroom(attr(picker, Attributes.MAX_HEALTH), VANILLA_MAX_HEALTH,
            tag.getDouble("maxHealth").orElse(0.0));
        double addSpeed = headroom(attr(picker, Attributes.MOVEMENT_SPEED), VANILLA_SPEED,
            tag.getDouble("speed").orElse(0.0));
        double addBlock = headroom(attr(picker, Attributes.BLOCK_INTERACTION_RANGE), VANILLA_BLOCK_REACH,
            tag.getDouble("blockReach").orElse(0.0));
        double addEntity = headroom(attr(picker, Attributes.ENTITY_INTERACTION_RANGE), VANILLA_ENTITY_REACH,
            tag.getDouble("entityReach").orElse(0.0));
        addAttr(picker, Attributes.MAX_HEALTH, addHealth);
        addAttr(picker, Attributes.MOVEMENT_SPEED, addSpeed);
        addAttr(picker, Attributes.BLOCK_INTERACTION_RANGE, addBlock);
        addAttr(picker, Attributes.ENTITY_INTERACTION_RANGE, addEntity);

        // ── 饥饿上限：会话内读寄存器，会话外读持久化 ──
        int hungerBase = inSession
            ? MultibodyHunger.capOf(picker)
            : MultibodySettings.loadHungerCap(server, id);
        int addHunger = Math.min(tag.getInt("hungerCap").orElse(0), Math.max(0, VANILLA_HUNGER - hungerBase));
        int hungerNew = hungerBase + addHunger;
        MultibodyHunger.set(id, hungerNew);
        if (!inSession) {
            MultibodySettings.putHungerCap(server, id, hungerNew);
        }

        // ── 背包格数：同上 ──
        double capBase = inSession
            ? MultibodyCapacity.capOf(picker)
            : MultibodySettings.loadCapacity(server, id);
        double addCapacity = Math.min(tag.getDouble("capacity").orElse(0.0),
            Math.max(0, VANILLA_CAPACITY - capBase));
        double capacityNew = capBase + addCapacity;
        MultibodyCapacity.set(id, capacityNew);
        if (!inSession) {
            MultibodySettings.putCapacity(server, id, capacityNew);
        }
        // 格数上限涨了 → 立刻撤掉锁定区占位符
        MultibodyCapacity.enforce(picker);

        boolean anyGain = addHealth > 0 || addSpeed > 0 || addBlock > 0 || addEntity > 0
            || addHunger > 0 || addCapacity > 0;
        picker.sendSystemMessage(net.minecraft.network.chat.Component.literal(anyGain
            ? String.format("✦ 拾取属性残渣：生命上限 +%.1f / 移速 +%.3f / 饥饿上限 +%d / 背包格数 +%.1f",
                addHealth, addSpeed, addHunger, addCapacity)
            : "✦ 拾取属性残渣：各项已回到原版上限，无可继承的份额"));
        return true;
    }

    /** 在残渣原生成（尸体脚下） */
    public static void spawn(ServerPlayer dead, UUID owner) {
        ItemStack stack = create(dead, owner);
        dead.level().addFreshEntity(new ItemEntity(dead.level(), dead.getX(), dead.getY() + 0.5, dead.getZ(), stack));
    }

    /** 在指定世界/坐标生成残渣（主视角阵亡：落在死亡点而不是重生点） */
    public static void dropAt(net.minecraft.server.level.ServerLevel level, net.minecraft.world.phys.Vec3 at, ItemStack stack) {
        level.addFreshEntity(new ItemEntity(level, at.x, at.y + 0.5, at.z, stack));
    }

    /** 还能涨多少（不超过原版默认值） */
    private static double headroom(double current, double vanilla, double want) {
        return Math.min(want, Math.max(0.0, vanilla - current));
    }

    private static double attr(ServerPlayer body, Holder<Attribute> attribute) {
        var instance = body.getAttribute(attribute);
        return instance == null ? 0 : instance.getBaseValue();
    }

    private static void addAttr(ServerPlayer body, Holder<Attribute> attribute, double value) {
        if (value <= 0) {
            return;
        }
        var instance = body.getAttribute(attribute);
        if (instance != null) {
            instance.setBaseValue(instance.getBaseValue() + value);
        }
    }
}
