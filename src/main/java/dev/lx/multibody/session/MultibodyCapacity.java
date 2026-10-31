package dev.lx.multibody.session;

import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundSetCursorItemPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Prediction;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 背包格数容量运行时注册表：body UUID -> 容量（double，主栏 0..usable 为允许区）。
 * 盔甲 4 格与副手永不拆分（DESIGN.md §3）。
 *
 * 强制手段 = **屏障占位符**（用户 0.5.1 定版）：锁定区放带标记的屏障（tooltip 不隐藏、
 * 图标即"禁止"标识）——拾取时原版把物品"吐"在原地（占位符物理占格，add 填不进去）；
 * 点击占位符在服务端拒绝（mixin）；漏网 / 容量变动由每 tick enforce 兜底：
 * 锁定区清空 + 占位符补齐，允许区移除占位符，光标上的占位符清除。
 * 注册表里的每个 UUID 都会被 tickAll 驱动（含 disable 后仍持有缩水容量的真身）。
 */
public final class MultibodyCapacity {
    /** 主栏格数（36 = 槽 0–35；36–39 盔甲与 40 副手永不拆分） */
    private static final int MAIN_SIZE = 36;
    private static final double DEFAULT_CAPACITY = 36.0;
    private static final Map<UUID, Double> CAPS = new HashMap<>();
    /** 占位符识别标记（matchedBy 子集匹配）——必须在 PLACEHOLDER 之前初始化 */
    private static final CompoundTag MARKER = createMarker();
    private static final ItemStack PLACEHOLDER = createPlaceholder();

    private MultibodyCapacity() {}

    /**
     * ⚠️ 1.1.0 的严重 bug：这个标记原本是空标签。
     * matchedBy 是**子集匹配**——空标签是任何标签的子集，于是**任意带 CUSTOM_DATA 的物品
     * 都被认成占位符**：① 属性残渣（自带 CUSTOM_DATA）一被碰到就当占位符 discard
     * （用户实测「残渣消失 / 捡了没效果」）；② enforce 会清掉背包里任何带自定义数据的物品。
     * 修 = 给标记一个真实键。
     */
    private static CompoundTag createMarker() {
        CompoundTag tag = new CompoundTag();
        tag.putBoolean("multibody_placeholder", true);
        return tag;
    }

    private static ItemStack createPlaceholder() {
        ItemStack stack = new ItemStack(Items.BARRIER);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(MARKER.copy()));
        // 隐藏 tooltip（M4-4）：占位符是屏障，鼠标悬停会弹「屏障」说明——
        // 那是纯噪音，玩家只该看到"这格锁住了"。26.3 的开关是 TOOLTIP_DISPLAY
        // （HIDE_TOOLTIP 已移除），构造一个 hideTooltip=true 的实例即可。
        stack.set(DataComponents.TOOLTIP_DISPLAY, new net.minecraft.world.item.component.TooltipDisplay(
            true, new java.util.LinkedHashSet<>()));
        return stack;
    }

    public static boolean isPlaceholder(ItemStack stack) {
        if (stack.isEmpty()) {
            return false;
        }
        CustomData custom = stack.get(DataComponents.CUSTOM_DATA);
        if (custom == null) {
            return false;
        }
        if (custom.matchedBy(MARKER)) {
            return true;
        }
        // 兼容 1.1.0 及更早写进存档的旧占位符（当时标记是空标签）：
        // 只认「屏障 + 空 CUSTOM_DATA」这一种形态，范围够窄，不会误伤别的物品。
        return stack.is(Items.BARRIER) && custom.copyTag().isEmpty();
    }

    /** 主栏可用格数（floor） */
    public static int usableOf(ServerPlayer body) {
        return (int) Math.min(DEFAULT_CAPACITY, Math.floor(capOf(body)));
    }

    public static double capOf(UUID body) {
        return CAPS.getOrDefault(body, DEFAULT_CAPACITY);
    }

    public static double capOf(net.minecraft.server.level.ServerPlayer body) {
        return capOf(body.getUUID());
    }

    public static void set(UUID body, double capacity) {
        if (capacity >= DEFAULT_CAPACITY) {
            CAPS.remove(body);
        } else {
            CAPS.put(body, capacity);
        }
    }

    public static void clear(UUID body) {
        CAPS.remove(body);
    }

    /** 换世界（新 server 实例）清空运行时注册表 */
    public static void clearAll() {
        CAPS.clear();
    }

    /** 每 tick：所有持有缩水容量的在线身体执行不变式（含 disable 后的真身） */
    public static void tickAll(MinecraftServer server) {
        if (CAPS.isEmpty()) {
            return;
        }
        for (UUID uuid : Set.copyOf(CAPS.keySet())) {
            ServerPlayer player = server.getPlayerList().getPlayer(uuid);
            if (player != null) {
                enforce(player);
            }
        }
    }

    /** 不变式执行：允许区移除占位符；锁定区归还物品 + 补占位符；光标占位符清除 */
    public static void enforce(ServerPlayer body) {
        int usable = usableOf(body);
        net.minecraft.world.entity.player.Inventory inv = body.getInventory();
        for (int i = 0; i < usable; i++) {
            if (isPlaceholder(inv.getItem(i))) {
                inv.setItem(i, ItemStack.EMPTY);
            }
        }
        for (int i = usable; i < MAIN_SIZE; i++) {
            ItemStack stack = inv.getItem(i);
            if (isPlaceholder(stack)) {
                continue;
            }
            if (!stack.isEmpty()) {
                inv.setItem(i, ItemStack.EMPTY);
                returnToAllowed(body, stack);
            }
            if (inv.getItem(i).isEmpty()) {
                inv.setItem(i, PLACEHOLDER.copy());
            }
        }
        ItemStack carried = body.containerMenu.getCarried();
        if (isPlaceholder(carried)) {
            body.containerMenu.setCarried(ItemStack.EMPTY);
            body.connection.send(new ClientboundSetCursorItemPacket(ItemStack.EMPTY));
        }
    }

    /**
     * 归还进允许区：先并入同物堆 → 再放首空格 → 仍放不下原地掉落。
     * ⚠️ 不用 placeItemBackInInventory——它走 add(-1) 会再落进锁定区/撞占位符，
     * 与自动拾取半径形成「拾取→清扫→掉落」震荡（0.5.0 实测："能捡起来"）。
     */
    private static void returnToAllowed(ServerPlayer body, ItemStack stack) {
        net.minecraft.world.entity.player.Inventory inv = body.getInventory();
        int usable = usableOf(body);
        for (int i = 0; i < usable && !stack.isEmpty(); i++) {
            ItemStack target = inv.getItem(i);
            if (!target.isEmpty() && ItemStack.isSameItemSameComponents(target, stack)) {
                int room = target.getMaxStackSize() - target.getCount();
                if (room > 0) {
                    int moved = Math.min(room, stack.getCount());
                    target.grow(moved);
                    stack.shrink(moved);
                }
            }
        }
        for (int i = 0; i < usable && !stack.isEmpty(); i++) {
            if (inv.getItem(i).isEmpty()) {
                inv.setItem(i, stack.copyAndClear());
            }
        }
        if (!stack.isEmpty()) {
            ItemEntity entity = body.drop(stack, false, Prediction.SERVER_ONLY);
            if (entity != null) {
                entity.setPickUpDelay(40);
            }
        }
    }
}
