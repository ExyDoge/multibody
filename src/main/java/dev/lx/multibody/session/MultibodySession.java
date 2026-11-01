package dev.lx.multibody.session;

import dev.lx.multibody.Multibody;
import dev.lx.multibody.fake.FakePlayerManager;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.stats.Stats;
import net.minecraft.world.clock.ClockTimeMarkers;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetCursorItemPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Prediction;
import net.minecraft.world.Container;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 一个玩家的多身会话：真身 + 若干假人分身，轮转计时与灵魂互换。
 *
 * 互换语义（DESIGN.md §5）：真身与目标假人交换全部状态；假人实体原地不动、
 * 转为持有真身旧状态——"灵魂跳进站在那里的身体，旧身体留在原地"。
 * 系统触发的切换重置周期；手动 switch 同样重置（用户定版）。
 *
 * cap 语义（DESIGN.md §3/§7）：属性类 cap（生命上限/移速/交互距离）直接存在
 * 各身体实体的 attribute base 上——假人实体永不换身体，真身每次互换重写；
 * 合并 = 各身体基值求和（几何级数性质保证 ≤ 原版默认）。
 */
public final class MultibodySession {
    /** 待执行的救场（延迟到本 tick 末尾：让 hurt 的击退先落进速度，交换才能完整继承） */
    private FakePlayerManager.FakeEntry pendingPull;

    private ServerPlayer self;
    private final List<FakePlayerManager.FakeEntry> fakes = new ArrayList<>();
    /** 死亡路线 R：待复活分身（轮到它时在存档点复活并被直接占据） */
    private final List<RevivingBody> revivings = new ArrayList<>();
    /** 死亡路线（会话级）：true=复活（默认）/ false=阵亡留残渣 */
    private boolean revive = true;
    /** 受伤救场开关（会话级）：true=闲置分身受伤把控制权拽过去（默认）/ false=不拉人 */
    private boolean damagePull = true;
    private final Map<UUID, Integer> pullCooldownUntil = new HashMap<>();
    private int cursor = -1;
    private SwitchMode mode;
    private int ticksUntilSwitch;
    /** 启用时刻的属性基值：合并回收时的封顶（保底 floor 会虚增求和，见 mergeBack） */
    private double preMaxHealth, preSpeed, preBlockReach, preEntityReach;
    /**
     * 可选属性池（config split_attributes）：本次会话额外参与均分的属性 → **启用前基值**。
     * 与四项基础 cap 同构：值存在各身体实体的 attribute base 上、随灵魂互换，
     * 启用前基值只用来做 mergeBack 的封顶（否则保底/浮点会虚增）；必须跟着快照落盘，
     * 否则「挂起恢复 → disable」的合并就没有上限依据。
     */
    private final java.util.LinkedHashMap<Holder<Attribute>, Double> preAttrs = new java.util.LinkedHashMap<>();

    /**
     * 实体 UUID → **当前承载的身体编号**（1.9.0）。
     *
     * <p>为什么需要：换身是「真身与某具假人互换状态」，实体对象本身不变。于是面板上
     * 「按实体排」会觉得顺序永远不动、「按操控者排」又会让整份名单位移。
     * 用户要的是**身体编号固定、实体跟着编号走**——所以这里记录"这个实体现在装的是第几号身体"，
     * 换身时两个实体的编号互换，面板按编号排序即可。
     *
     * <p>初始：self → 0，第 i 具假人 → i。换身 self↔k 后：self → k，该假人 → 它原来承载的那个号。
     */
    private final java.util.Map<UUID, Integer> heldSlot = new java.util.HashMap<>();
    /**
     * 本次会话的**生效配置快照**（1.8.13）：`split_attributes` 与 `attribute_floors`
     * 在启用那一刻从 config 抄进会话，之后 config 怎么改都不影响这个会话。
     *
     * <p><b>为什么改</b>：config 里别的键（`default_interval` 等）本来就只是"没被玩家改过时的初值"，
     * 而这两个键却是**直接生效**的——同一个文件里混了两种语义，面板上也没法如实显示
     * "当前会话用的是哪套"。现在统一成：<b>config 只管新会话开始时用什么，实际生效值在存档里</b>。
     * 这样面板上就能标"存档"徽章，而不会让人以为改 config 会立刻变。
     */
    private final List<String> splitAttrNames = new ArrayList<>();
    private double floorMaxHealth, floorSpeed, floorBlockReach, floorEntityReach;

    public MultibodySession(ServerPlayer self, List<FakePlayerManager.FakeEntry> fakes, SwitchMode mode) {
        this.self = self;
        this.fakes.addAll(fakes);
        this.mode = mode;
        this.ticksUntilSwitch = mode.sample(self.getRandom());
        // 死亡路线默认值按玩家持久化（与 interval 同待遇：会话关闭时写、enable 时读）；
        // 从未改过则落到 config 的 revive_default
        this.revive = MultibodySettings.loadReviveOrDefault(
            self.level().getServer(), self.getUUID(),
            dev.lx.multibody.MultibodyConfig.get().reviveDefault());
        this.preMaxHealth = attrBase(self, Attributes.MAX_HEALTH);
        this.preSpeed = attrBase(self, Attributes.MOVEMENT_SPEED);
        this.preBlockReach = attrBase(self, Attributes.BLOCK_INTERACTION_RANGE);
        this.preEntityReach = attrBase(self, Attributes.ENTITY_INTERACTION_RANGE);
        adoptConfigSnapshot();
    }

    /**
     * 把「会直接影响均分结果」的 config 项抄进会话（只在**新会话开始时**发生）。
     * 恢复挂起会话时若快照里没有这些字段（1.8.12 及以前写的），也走这里按当前 config 对账——
     * 这是 1.6.1 定下的规矩：老快照缺字段要重新对账，不能静默跳过。
     */
    private void adoptConfigSnapshot() {
        var cfg = dev.lx.multibody.MultibodyConfig.get();
        splitAttrNames.clear();
        splitAttrNames.addAll(cfg.splitAttributes());
        floorMaxHealth = cfg.floorMaxHealth();
        floorSpeed = cfg.floorSpeed();
        floorBlockReach = cfg.floorBlockReach();
        floorEntityReach = cfg.floorEntityReach();
    }

    /** 会话内生效的属性池（属性 id 字符串，用于落盘 / 面板展示） */
    public List<String> splitAttrNamesInUse() {
        return List.copyOf(splitAttrNames);
    }

    /** 会话内生效的保底值，顺序 = {生命, 移速, 方块交互, 实体交互} */
    public double[] floorsInUse() {
        return new double[]{floorMaxHealth, floorSpeed, floorBlockReach, floorEntityReach};
    }

    public ServerPlayer self() {
        return self;
    }

    public List<FakePlayerManager.FakeEntry> fakes() {
        return List.copyOf(fakes);
    }

    public SwitchMode mode() {
        return mode;
    }

    public int secondsUntilSwitch() {
        return Math.max(0, (ticksUntilSwitch + 19) / 20);
    }

    public void setMode(SwitchMode mode) {
        this.mode = mode;
        rearm();
    }

    /** 每 tick：清尸（M2a 简化死亡，M3 换两路线）→ 倒计时/预警 → 到点切换 */
    public void tick(MinecraftServer server) {
        Iterator<FakePlayerManager.FakeEntry> it = fakes.iterator();
        while (it.hasNext()) {
            FakePlayerManager.FakeEntry e = it.next();
            if (e.player().isRemoved()) {
                it.remove();
                FakePlayerManager.forget(e);
            } else if (e.player().isDeadOrDying()) {
                it.remove();
                FakePlayerManager.forget(e);
                if (revive) {
                    // 路线 R：份额快照进待复活列表（物品/经验按 keepInventory 语义已在 die() 处理）
                    revivings.add(snapshot(e));
                    self.sendSystemMessage(Component.literal("⚠ 分身死亡——轮到它时将在存档点复活"));
                } else {
                    // 路线 N：属性残渣掉落在死亡地点（拾取继承一半 cap）
                    MultibodyEssence.spawn(e.player(), self.getUUID());
                    self.sendSystemMessage(Component.literal("⚠ 分身阵亡——属性残渣已掉落（其饥饿份额随之消失）"));
                }
                FakePlayerManager.removeOne(server, e);
            }
        }
        // 待执行救场：此刻击退已落进分身速度（hurt 管线在本 tick 早段完成），交换完整继承
        if (pendingPull != null) {
            FakePlayerManager.FakeEntry pull = pendingPull;
            pendingPull = null;
            dev.lx.multibody.Debug.info(self, "damage-pull: target slot={} held={}",
                pull.slot(), slotOf(pull.player().getUUID()));
            if (fakes.contains(pull) && !pull.player().isDeadOrDying() && self.isAlive()) {
                switchTo(pull);
                rearm();
            }
        }
        // 睡觉「假人视作已睡」（config sleep_skip_night）：原版要凑够睡眠占比才天亮，
        // 分身从不睡觉 → 单人永远等不到早晨。这里睡满 1s 就直接拨到 WAKE_UP_FROM_SLEEP
        // 时间标记再唤醒（26.3 的日夜已经改成 clock 系统，旧的 setDayTime 不再存在）。
        if (!fakes.isEmpty() && self.isSleeping() && self.getSleepTimer() >= 20
            && dev.lx.multibody.MultibodyConfig.get().sleepSkipNight()) {
            skipNight(server);
        }
        if (fakes.isEmpty() && revivings.isEmpty() && self.isAlive()) {
            // 分身清零（你还活着）：自动关闭会话，保留自己的存活份额（死亡代价，reset 可重开）
            MultibodySettings.putHungerCap(server, self.getUUID(), MultibodyHunger.capOf(self));
            MultibodySettings.putCapacity(server, self.getUUID(), MultibodyCapacity.capOf(self));
            MultibodyHunger.clear(self.getUUID());
            MultibodyCapacity.clear(self.getUUID());
            MultibodyFall.clear(self.getUUID());
            MultibodySessions.removeQuietly(self.getUUID());
            self.sendSystemMessage(Component.literal("⚠ 最后一具分身死亡——会话关闭，你只剩自己的身体（/multibody reset 可重开）"));
            return;
        }
        // ⚠ 这里不能是 fakes.isEmpty()：只剩待复活槽时（活身体全灭、玩家还活着）
        // 倒计时必须继续走，否则玩家得手动 /multibody switch 才能把那一具叫回来。
        // switchToNext() 本来就支持这种情况（total = fakes + revivings）。
        if (!self.isAlive()) {
            return;
        }

        ticksUntilSwitch--;
        int warnTicks = dev.lx.multibody.MultibodyConfig.get().warnSeconds() * 20;
        if (warnTicks > 0 && ticksUntilSwitch > 0 && ticksUntilSwitch <= warnTicks && ticksUntilSwitch % 20 == 0) {
            notifyDebug("↻ " + (ticksUntilSwitch / 20) + "s 后切换分身");
        }
        if (ticksUntilSwitch <= 0) {
            switchToNext();
            rearm();
        }
    }

    /** 睡到天亮：把主世界 clock 拨到「起床」时间标记，然后唤醒（分身在旁也算睡了） */
    private void skipNight(MinecraftServer server) {
        try {
            var clocks = server.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.WORLD_CLOCK);
            var clock = clocks.getValue(WorldClocks.OVERWORLD);
            if (clock != null) {
                server.clockManager().moveToTimeMarker(clocks.wrapAsHolder(clock), ClockTimeMarkers.WAKE_UP_FROM_SLEEP);
            }
        } catch (Throwable t) {
            Multibody.LOGGER.warn("[multibody] sleep skip failed", t);
        }
        self.stopSleeping();
        notifyDebug("✦ 分身视作已睡——天亮了");
    }

    public void rearm() {
        this.ticksUntilSwitch = mode.sample(self.getRandom());
    }

    /** 启用/重新分份：把真身当前属性 cap 摊到所有身体（满血重组）；饥饿上限按身体数 floor；经验不参与（各身体独立计算，用户定版） */
    public void split() {
        splitWith(java.util.List.of());
    }

    /**
     * 带「手里已收下的物品」重新摊分（`/multibody count` 用）。
     * 为什么需要：count 如果先 mergeBack 再 split，物品会先被塞进一个临时合并的大背包、
     * 装不下的当场掉地上，随后又被自动拾取——多一道溢出/回捡的中间态，容易掉东西。
     * 改成调用方先把各身体的物品收到 carry 里（跳过占位符），再一次性按新份数发放。
     */
    public void splitWith(java.util.List<ItemStack> carry) {
        preMaxHealth = attrBase(self, Attributes.MAX_HEALTH);
        preSpeed = attrBase(self, Attributes.MOVEMENT_SPEED);
        preBlockReach = attrBase(self, Attributes.BLOCK_INTERACTION_RANGE);
        preEntityReach = attrBase(self, Attributes.ENTITY_INTERACTION_RANGE);
        int n = fakes.size() + 1;
        // 保底值取**会话内快照**（1.8.13）：config 只在会话开始时抄一次，之后改 config 不影响本会话。
        // 好处是「重新摊分」和「首次摊分」用同一套参数——否则改 config 后 count 一下，
        // 一半身体按新保底、一半按旧的，合并时对不上账。
        double maxHealth = Math.max(floorMaxHealth, preMaxHealth / n);
        double speed = Math.max(floorSpeed, preSpeed / n);
        double blockReach = Math.max(floorBlockReach, preBlockReach / n);
        double entityReach = Math.max(floorEntityReach, preEntityReach / n);
        applyCaps(self, maxHealth, speed, blockReach, entityReach);
        for (FakePlayerManager.FakeEntry e : fakes) {
            applyCaps(e.player(), maxHealth, speed, blockReach, entityReach);
        }
        // 可选属性池（config split_attributes）：四项基础 cap 之外，按同一个 n 均分
        dev.lx.multibody.Debug.info(self,
            "split n={} base=[{} hp, {} spd, {} blk, {} ent] -> per-body [{} hp, {} spd, {} blk, {} ent]",
            n, preMaxHealth, preSpeed, preBlockReach, preEntityReach,
            maxHealth, speed, blockReach, entityReach);
        applySplitPool(n);
        // 饥饿上限：owner 持久 cap ÷ n（floor，≥1），注册到运行时表并钳制现有值
        int ownerHungerCap = MultibodySettings.loadHungerCap(self.level().getServer(), self.getUUID());
        int bodyHungerCap = Math.max(1, ownerHungerCap / n);
        MultibodyHunger.set(self.getUUID(), bodyHungerCap);
        for (FakePlayerManager.FakeEntry e : fakes) {
            MultibodyHunger.set(e.player().getUUID(), bodyHungerCap);
            clampFood(e.player());
        }
        clampFood(self);
        // 背包容量：owner 持久 cap 按 n 摊开，**余数逐具补 1 格**，总和必须等于 owner 总量。
        // ⚠ 早期是每具 owner/n（double，usable=floor）：36/8 → 每具 4 格 = 32 < 36，
        //   凭空蒸发的 4 格会让「背包塞满时 enable」当场把物品吐到地上（用户实测爆仓）。
        //   小数尾巴挂到第 0 具身上，这样 mergeBack 求和能原样还回 ownerCapacity（36.5 → 36.5）。
        double ownerCapacity = MultibodySettings.loadCapacity(self.level().getServer(), self.getUUID());
        int usableTotal = (int) Math.floor(ownerCapacity);
        int base = usableTotal / n;
        int rem = usableTotal % n;
        double frac = ownerCapacity - usableTotal;
        List<ServerPlayer> allBodies = new ArrayList<>();
        allBodies.add(self);
        for (FakePlayerManager.FakeEntry e : fakes) {
            allBodies.add(e.player());
        }
        for (int i = 0; i < allBodies.size(); i++) {
            double cap = base + (i < rem ? 1 : 0) + (i == 0 ? frac : 0);
            MultibodyCapacity.set(allBodies.get(i).getUUID(), cap);
        }
        redistributeItems(allBodies, n, carry);
    }

    /** 关会话合并回收：全部活身体的 cap 求和回真身；以启用前值封顶（保底 floor 会虚增求和），死亡份额损失保留 */
    public void mergeBack() {
        double maxHealth = 0, speed = 0, blockReach = 0, entityReach = 0;
        int hungerTotal = 0;
        List<ServerPlayer> bodies = new ArrayList<>();
        bodies.add(self);
        for (FakePlayerManager.FakeEntry e : fakes) {
            ServerPlayer fake = e.player();
            if (!fake.isRemoved() && !fake.isDeadOrDying()) {
                bodies.add(fake);
            }
        }
        for (ServerPlayer body : bodies) {
            maxHealth += attrBase(body, Attributes.MAX_HEALTH);
            speed += attrBase(body, Attributes.MOVEMENT_SPEED);
            blockReach += attrBase(body, Attributes.BLOCK_INTERACTION_RANGE);
            entityReach += attrBase(body, Attributes.ENTITY_INTERACTION_RANGE);
            hungerTotal += MultibodyHunger.capOf(body);
        }
        // 待复活槽不在 bodies 里，但它们的份额同样是这个会话的资产：
        // 漏掉 = disable / enable 重新摊分时那几份 cap 凭空蒸发（1.8.4 修，
        // 之前冻结槽根本没进快照，所以问题被「物质化」掩盖了）。
        for (RevivingBody rb : revivings) {
            maxHealth += rb.maxHealth();
            speed += rb.speed();
            blockReach += rb.blockReach();
            entityReach += rb.entityReach();
            hungerTotal += rb.hungerCap();
        }
        applyCaps(self,
            Math.min(maxHealth, preMaxHealth),
            Math.min(speed, preSpeed),
            Math.min(blockReach, preBlockReach),
            Math.min(entityReach, preEntityReach));
        // 可选属性池：求和回真身，同样以启用前基值封顶
        for (var entry : preAttrs.entrySet()) {
            double sum = 0;
            for (ServerPlayer body : bodies) {
                sum += attrBase(body, entry.getKey());
            }
            setAttrBase(self, entry.getKey(), Math.min(sum, entry.getValue()));
        }
        self.setHealth((float) Math.min(self.getHealth(), self.getMaxHealth()));
        // 背包容量求和持久化（double 无 floor 损耗）+ 物品并回真身 + 清注册表
        double capacityTotal = 0;
        for (ServerPlayer body : bodies) {
            capacityTotal += MultibodyCapacity.capOf(body);
        }
        for (RevivingBody rb : revivings) {
            capacityTotal += rb.capacity();
        }
        MultibodyCapacity.set(self.getUUID(), capacityTotal);
        // ★ 先把真身自己那批旧占位符按**新容量**梳理一遍，腾出可用格再搬物品。
        //   不这么做的话：搬运时真身还保持着分份时的锁位（屏障），placeItemBackInInventory
        //   找不到空格 → 全部掉脚下。用户实测「物品总数没超也会爆仓」就是这个（1.2.2 修）。
        MultibodyCapacity.enforce(self);
        for (FakePlayerManager.FakeEntry e : fakes) {
            ServerPlayer fake = e.player();
            Inventory inv = fake.getInventory();
            // ★ 收 0..40（主栏 + 盔甲 36–39 + 副手 40）：换魂会把 41 格整体对调，
            //   于是「你在某具分身身上穿过的护甲 / 副手」确实躺在它的盔甲槽里；
            //   而 PlayerList.remove 不丢包，只合 0..35 就等于当场蒸发（用户 1.3.0 实测）。
            int slots = inv.getContainerSize();
            for (int i = 0; i < slots; i++) {
                ItemStack s = inv.getItem(i);
                if (s.isEmpty()) {
                    continue;
                }
                inv.setItem(i, ItemStack.EMPTY);
                if (MultibodyCapacity.isPlaceholder(s)) {
                    continue; // 占位符不是物品，别塞进真身背包（否则又占格又得再清）
                }
                // 落到主栏（放不下才掉脚下）；护甲槽已归真身自己，不能顶替
                self.getInventory().placeItemBackInInventory(s, Prediction.SERVER_ONLY);
            }
            MultibodyCapacity.clear(fake.getUUID());
        }
        // 待复活槽的物品也要回来（路线 R 的语义是「全量回归」，关会话时同样不能丢）。
        // snapshotBody 收集时已剔除占位符，这里只需跳过空栈。
        for (RevivingBody rb : revivings) {
            for (ItemStack s : rb.inventory()) {
                if (!s.isEmpty() && !MultibodyCapacity.isPlaceholder(s)) {
                    self.getInventory().placeItemBackInInventory(s, Prediction.SERVER_ONLY);
                }
            }
        }
        revivings.clear();
        MultibodyCapacity.enforce(self);
        MultibodySettings.putCapacity(self.level().getServer(), self.getUUID(), capacityTotal);        // 饥饿上限求和持久化（floor 只减不增，无需封顶）；清运行时注册表
        MultibodySettings.putHungerCap(self.level().getServer(), self.getUUID(), hungerTotal);
        MultibodyHunger.clear(self.getUUID());
        for (FakePlayerManager.FakeEntry e : fakes) {
            MultibodyHunger.clear(e.player().getUUID());
        }
        // 经验独立计算，不合并；分身移除时其经验随之消失（独立的代价）
    }

    /**
     * 摊分物品：收齐所有身体主栏物品 → 第 k 个发到身体 k mod n 的第 k/n 格
     * （DESIGN.md §3 压缩发放）；越界/撞位回退到该身体首个空允许格，仍放不下经 sweep 掉落。
     */
    private static void redistributeItems(List<ServerPlayer> bodies, int n, java.util.List<ItemStack> carry) {
        List<ItemStack> items = new ArrayList<>();
        for (ServerPlayer body : bodies) {
            Inventory inv = body.getInventory();
            for (int i = 0; i < 36; i++) {
                ItemStack s = inv.getItem(i);
                if (s.isEmpty()) {
                    continue;
                }
                if (MultibodyCapacity.isPlaceholder(s)) {
                    // 占位符不是物品：清掉，最后由 enforce 按新容量重新铺
                    inv.setItem(i, ItemStack.EMPTY);
                    continue;
                }
                items.add(s);
                inv.setItem(i, ItemStack.EMPTY);
            }
        }
        items.addAll(carry);
        int k = 0;
        for (ItemStack s : items) {
            ServerPlayer body = bodies.get(k % n);
            int idx = k / n;
            Inventory inv = body.getInventory();
            int usable = MultibodyCapacity.usableOf(body);
            if (idx >= usable || !inv.getItem(idx).isEmpty()) {
                idx = -1;
                for (int i = 0; i < usable && idx < 0; i++) {
                    if (inv.getItem(i).isEmpty()) {
                        idx = i;
                    }
                }
            }
            if (idx >= 0) {
                inv.setItem(idx, s);
            } else {
                inv.placeItemBackInInventory(s, Prediction.SERVER_ONLY);
            }
            k++;
        }
        for (ServerPlayer body : bodies) {
            MultibodyCapacity.enforce(body);
        }
    }

    /** 受伤救场（玩法 1）：闲置分身受伤 → 控制权跳到它身上（DESIGN.md §5）；关掉则完全不拉人 */
    public void onFakeDamaged(FakePlayerManager.FakeEntry entry, MinecraftServer server) {
        if (!damagePull) {
            return;
        }
        ServerPlayer fake = entry.player();
        if (fake.isDeadOrDying() || !self.isAlive()) {
            return; // 致死一击走死亡流程；真身不在场不拉
        }
        if (fakes.stream().noneMatch(e -> e == entry)) {
            return; // 防御：非本会话分身
        }
        int now = server.getTickCount();
        if (now < pullCooldownUntil.getOrDefault(fake.getUUID(), 0)) {
            return; // 每具抑制窗（config damage_pull_suppress_sec，默认 4s：僵尸磨同具分身 / 火岩逐 tick 伤害防风暴）
        }
        pullCooldownUntil.put(fake.getUUID(), now
            + dev.lx.multibody.MultibodyConfig.get().damagePullSuppressSec() * 20);
        // ★ 延迟到本 tick 末尾执行：AFTER_DAMAGE 触发时击退尚未写入速度，
        //   立即换身会换到"挨打前"的速度（0.8.0 实测：KB 变成普通拳击力度）
        this.pendingPull = entry;
    }

    /** 受伤救场开关（/multibody damagepull）：true = 闲置分身受伤把控制权拽过去（DESIGN §5 默认） */
    public boolean damagePull() {
        return damagePull;
    }

    public void setDamagePull(boolean flag) {
        this.damagePull = flag;
    }

    private static void applyCaps(ServerPlayer body, double maxHealth, double speed, double blockReach, double entityReach) {
        setAttrBase(body, Attributes.MAX_HEALTH, maxHealth);
        setAttrBase(body, Attributes.MOVEMENT_SPEED, speed);
        setAttrBase(body, Attributes.BLOCK_INTERACTION_RANGE, blockReach);
        setAttrBase(body, Attributes.ENTITY_INTERACTION_RANGE, entityReach);
        body.setHealth((float) body.getMaxHealth()); // 启用视为满血重组
    }

    /** 调试/修复：四项属性基值重置为原版默认（reset 命令与 game-over 路径共用） */
    public static void applyVanillaDefaults(ServerPlayer body) {
        setAttrBase(body, Attributes.MAX_HEALTH, 20.0);
        setAttrBase(body, Attributes.MOVEMENT_SPEED, 0.10);
        setAttrBase(body, Attributes.BLOCK_INTERACTION_RANGE, 4.5);
        setAttrBase(body, Attributes.ENTITY_INTERACTION_RANGE, 3.0);
        body.setHealth(body.getMaxHealth());
    }

    private static void clampFood(ServerPlayer body) {
        int cap = MultibodyHunger.capOf(body);
        net.minecraft.world.food.FoodData food = body.getFoodData();
        if (food.getFoodLevel() > cap) {
            food.setFoodLevel(cap);
        }
        if (food.getSaturationLevel() > food.getFoodLevel()) {
            food.setSaturation(food.getFoodLevel());
        }
    }

    private static double attrBase(ServerPlayer body, Holder<Attribute> attribute) {
        net.minecraft.world.entity.ai.attributes.AttributeInstance instance = body.getAttribute(attribute);
        return instance == null ? 0 : instance.getBaseValue();
    }

    public void setRevive(boolean flag) {
        this.revive = flag;
    }

    public boolean revive() {
        return revive;
    }

    // —— 挂起 / 恢复（MultibodyPersist）用的读写口 ——

    public int cursor() {
        return cursor;
    }

    public int ticksUntilSwitch() {
        return ticksUntilSwitch;
    }

    public double preMaxHealth() {
        return preMaxHealth;
    }

    public double preSpeed() {
        return preSpeed;
    }

    public double preBlockReach() {
        return preBlockReach;
    }

    public double preEntityReach() {
        return preEntityReach;
    }

    /**
     * 从挂起快照重建会话。各身体的实体状态都在它们自己的 .dat 里，
     * 这里只回填轮转游标 / 剩余计时 / **启用前基值**——后者是 mergeBack 的封顶依据，
     * 丢了会把「合并上限」当成当前分份值，一合并就永久缩水。
     * {@code preSplitBases} = 属性池的启用前基值（属性 id → 值），同理必须回填。
     */
    public static MultibodySession restored(ServerPlayer self, List<FakePlayerManager.FakeEntry> fakes,
                                            SwitchMode mode, double preMaxHealth, double preSpeed,
                                            double preBlockReach, double preEntityReach,
                                            int cursor, int ticksUntilSwitch,
                                            java.util.Map<String, Double> preSplitBases,
                                            List<String> splitAttrs, double[] floors,
                                            List<RevivingBody> frozen) {
        MultibodySession session = new MultibodySession(self, fakes, mode);
        // 待复活槽按 slot 升序接在活身体之后——switchToNext() 用 cursor 做
        // 「fakes + revivings」的统一索引，顺序错一位就会切错身体（RevivingSnapshot.read 已排序）。
        if (frozen != null) {
            session.revivings.addAll(frozen);
        }
        session.preMaxHealth = preMaxHealth;
        session.preSpeed = preSpeed;
        session.preBlockReach = preBlockReach;
        session.preEntityReach = preEntityReach;
        session.cursor = cursor;
        session.ticksUntilSwitch = Math.max(1, ticksUntilSwitch);
        // 会话自己的配置快照：老快照（1.8.12 及以前）没有这两个字段 → null，保留构造器按当前 config 抄的那份
        if (splitAttrs != null) {
            session.splitAttrNames.clear();
            session.splitAttrNames.addAll(splitAttrs);
        }
        if (floors != null && floors.length == 4) {
            session.floorMaxHealth = floors[0];
            session.floorSpeed = floors[1];
            session.floorBlockReach = floors[2];
            session.floorEntityReach = floors[3];
        }
        if (preSplitBases != null) {
            for (var entry : preSplitBases.entrySet()) {
                Holder<Attribute> holder = holderOf(entry.getKey());
                if (holder != null) {
                    session.preAttrs.put(holder, entry.getValue());
                }
            }
        }
        return session;
    }

    /** 属性 id（"minecraft:attack_damage"）→ 注册表 holder；未知返回 null */
    public static Holder<Attribute> holderOf(String name) {
        Identifier id = Identifier.tryParse(name);
        net.minecraft.world.entity.ai.attributes.Attribute attr =
            id == null ? null : BuiltInRegistries.ATTRIBUTE.getValue(id);
        return attr == null ? null : BuiltInRegistries.ATTRIBUTE.wrapAsHolder(attr);
    }

    /** 属性池的启用前基值（挂起快照用；属性 id → 值） */
    public java.util.Map<String, Double> preSplitBases() {
        java.util.LinkedHashMap<String, Double> out = new java.util.LinkedHashMap<>();
        for (var entry : preAttrs.entrySet()) {
            Identifier id = BuiltInRegistries.ATTRIBUTE.getKey(entry.getKey().value());
            if (id != null) {
                out.put(id.toString(), entry.getValue());
            }
        }
        return out;
    }

    /** 当前会话参与的属性池（status 显示 / reset 用） */
    public java.util.Set<Holder<Attribute>> splitPoolInUse() {
        return java.util.Collections.unmodifiableSet(preAttrs.keySet());
    }

    /** 会话内 split_attributes 快照 → 已注册属性（未知名字 warn 后忽略，去重且排除四项基础 cap） */
    private List<Holder<Attribute>> splitPool() {
        List<Holder<Attribute>> out = new ArrayList<>();
        for (String name : splitAttrNames) {
            Holder<Attribute> holder = holderOf(name);
            if (holder == null) {
                Multibody.LOGGER.warn("[multibody] split_attributes: 未知属性 {}（已忽略）", name);
                continue;
            }
            if (isCoreAttr(holder)) {
                continue;
            }
            if (!out.contains(holder)) {
                out.add(holder);
            }
        }
        return out;
    }

    private static boolean isCoreAttr(Holder<Attribute> holder) {
        return holder.equals(Attributes.MAX_HEALTH)
            || holder.equals(Attributes.MOVEMENT_SPEED)
            || holder.equals(Attributes.BLOCK_INTERACTION_RANGE)
            || holder.equals(Attributes.ENTITY_INTERACTION_RANGE);
    }

    /**
     * 恢复挂起会话后，把「会话自己的属性池快照」与 `preAttrs` 对账。
     *
     * <p><b>1.8.13 语义变化</b>：属性池不再是"每次读 config"，而是启用时抄进会话。
     * 所以这里对账的是「**会话快照里说要用哪些属性**」vs「恢复出来的 preAttrs 里实际有哪些」。
     *
     * <p>为什么仍然需要：`splitBases` 只在挂起那一刻写。若快照来自 1.5.1 时代、压根没有
     * `splitBases`，恢复出来的 `preAttrs` 是空的 → 那些属性**根本不参与均分**，
     * 玩家看到的仍是满值（1.6.0 实测：「一开始 attack_damage 好像溢出了，重新 enable 后才正常」）。
     * 老快照还会缺 `split_attributes` 本身——那时会话构造器已经按当前 config 补过了。
     *
     * <p>对账规则：**会话名单里有、preAttrs 里没有** → 以当前基值为 pre 补进来并当场摊分；
     * **preAttrs 里有、名单里已经没有** → **保留**（它已经在各身体 .dat 里被摊薄了，
     * 留着才能在 mergeBack 时原样还回去，删了就是永久缩水）。
     */
    public void reconcileSplitPool() {
        List<Holder<Attribute>> pool = splitPool();
        if (pool.isEmpty()) {
            return;
        }
        int n = fakes.size() + 1;
        List<ServerPlayer> bodies = new ArrayList<>();
        bodies.add(self);
        for (FakePlayerManager.FakeEntry e : fakes) {
            bodies.add(e.player());
        }
        for (Holder<Attribute> holder : pool) {
            if (preAttrs.containsKey(holder)) {
                continue; // 快照里已有，各身体的 .dat 就带着自己那份，不必重摊
            }
            if (self.getAttribute(holder) == null) {
                continue;
            }
            double pre = attrBase(self, holder);
            if (!Double.isFinite(pre) || pre <= 0) {
                Multibody.LOGGER.warn("[multibody] split_attributes: {} 当前基值异常（{}），跳过",
                    holder.value().getDescriptionId(), pre);
                continue;
            }
            preAttrs.put(holder, pre);
            double share = pre / n;
            for (ServerPlayer body : bodies) {
                setAttrBase(body, holder, share);
            }
            Multibody.LOGGER.info("[multibody] split_attributes: 恢复时补入 {}（pre={}, 每具={}）",
                holder.value().getDescriptionId(), pre, share);
        }
    }

    /** 属性池均分：记录启用前基值 → 各身体 base = pre/n（保底只覆盖四项基础，DESIGN §3） */
    private void applySplitPool(int n) {
        preAttrs.clear();
        List<Holder<Attribute>> pool = splitPool();
        if (pool.isEmpty()) {
            return;
        }
        List<ServerPlayer> bodies = new ArrayList<>();
        bodies.add(self);
        for (FakePlayerManager.FakeEntry e : fakes) {
            bodies.add(e.player());
        }
        for (Holder<Attribute> holder : pool) {
            if (self.getAttribute(holder) == null) {
                Multibody.LOGGER.warn("[multibody] split_attributes: 实体上没有该属性，已跳过");
                continue;
            }
            double base = attrBase(self, holder);
            if (!Double.isFinite(base) || base < 0) {
                Multibody.LOGGER.warn("[multibody] split_attributes: {} 基值非法（{}），跳过",
                    holder.value().getDescriptionId(), base);
                continue;
            }
            preAttrs.put(holder, base);
            double share = base / n;
            for (ServerPlayer body : bodies) {
                setAttrBase(body, holder, share);
            }
        }
    }

    /** game over：属性池回到原版默认（会话结束，属性不再分份） */
    public void resetSplitPool(ServerPlayer body) {
        for (Holder<Attribute> holder : preAttrs.keySet()) {
            if (body.getAttribute(holder) != null) {
                setAttrBase(body, holder, holder.value().getDefaultValue());
            }
        }
        preAttrs.clear();
    }

    public List<RevivingBody> revivings() {
        return List.copyOf(revivings);
    }


    /** 均分/残渣/复活共用的属性写入（reviveBody 复原份额也走这里） */
    public static void setAttrBase(ServerPlayer body, Holder<Attribute> attribute, double value) {
        net.minecraft.world.entity.ai.attributes.AttributeInstance instance = body.getAttribute(attribute);
        if (instance != null) {
            instance.setBaseValue(value);
        }
    }

    private static void swapAttrBase(ServerPlayer a, ServerPlayer b, Holder<Attribute> attribute) {
        double va = attrBase(a, attribute), vb = attrBase(b, attribute);
        setAttrBase(a, attribute, vb);
        setAttrBase(b, attribute, va);
    }

    /** 立即切到下一具：活身体 → 灵魂互换；待复活槽 → 存档点复活并直接占据（轮到它） */
    /** 下一具活槽：默认顺序游标（fakes+待复活统一编号）；config random_order = 均匀随机挑一具 */
    public void switchToNext() {
        // total = 活槽数（含 self 自己占的那格）+ 待复活槽。self 永远在，所以至少 1。
        int total = liveSlotsAscending().size();
        if (total <= 1 || !self.isAlive()) {
            // 只剩自己一具：没有"下一具"可切。早点返回，别让下面的派发逻辑空转。
            return;
        }
        // 🔴 轮转模式的起点必须**每次现算**，不能信 cursor：
        //   随机模式会把 cursor 丢到任意值，之后切回轮转就从那个值继续 +1，
        //   于是跳跃变成 1→4→2→3 这种乱序（用户实测）。
        //   现算 = 找到「当前操控的那具身体」排在它自己 slot 顺序里的位置。
        // ⚠ 下面所有的下标都是**在 slotList 里的位置**，不是槽位编号本身。
        //   slotList 按身体编号升序，含 self 自己占的那格。
        int[] slotList = liveSlotsAscending().stream().mapToInt(Integer::intValue).toArray();
        int selfIdx = sequentialIndexOf(self);
        boolean randomOrder = dev.lx.multibody.MultibodyConfig.get().randomOrder();
        if (randomOrder) {
            // 随机模式：从全部槽位里挑，排除当前操控的那格（再换一次等于空切）
            List<Integer> candidates = new ArrayList<>(total);
            for (int i = 0; i < total; i++) {
                if (i != selfIdx) {
                    candidates.add(i);
                }
            }
            cursor = candidates.isEmpty() ? 0 : candidates.get(self.getRandom().nextInt(candidates.size()));
        } else {
            // 轮转：从当前操控那格往回走一格
            cursor = selfIdx < 0 ? 0 : (selfIdx + 1) % total;
        }
        if (cursor < 0 || cursor >= slotList.length) {
            cursor = 0;
        }
        int wantSlot = slotList[cursor];
        // 算出来的是「自己当前承载的那格」= 空切，直接不动（随机模式已排除，轮转在只剩一格时也可能撞上）
        if (wantSlot == slotOf(self.getUUID())) {
            return;
        }
        FakePlayerManager.FakeEntry alive = null;
        for (FakePlayerManager.FakeEntry e : fakes) {
            if (slotOf(e.player().getUUID()) == wantSlot) {
                alive = e;
                break;
            }
        }
        if (alive != null) {
            switchTo(alive);
        } else {
            for (RevivingBody rb : List.copyOf(revivings)) {
                if (rb.slot() == wantSlot) {
                    reviveAndPossess(rb);
                    break;
                }
            }
        }
    }

    /** 死亡路线 R 落地：在存档点复活并直接占据（份额/物品/重生点全量回归） */
    private void reviveAndPossess(RevivingBody rb) {
        MinecraftServer server = self.level().getServer();
        FakePlayerManager.FakeEntry entry = FakePlayerManager.reviveBody(self, rb, server);
        revivings.remove(rb);
        finishActiveBody();
        swapPlayerState(self, entry.player());
        fakes.add(entry);
        self.level().playSound(null, self.getX(), self.getY(), self.getZ(),
            SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.PLAYERS, 1.0f, 1.0f);
        notifyDebug("✦ 分身已在存档点复活");
    }

    private RevivingBody snapshot(FakePlayerManager.FakeEntry e) {
        return snapshotBody(e.slot(), e.player(), e.player().getUUID(), e.player().getGameProfile().name());
    }

    /** 任意身体的份额快照（假人 / 主视角共用：所有身体等价，死亡结算同一套账） */
    private RevivingBody snapshotBody(int slot, ServerPlayer fake) {
        return snapshotBody(slot, fake, fake.getUUID(), fake.getGameProfile().name());
    }

    /**
     * 份额快照。uuid/name 可显式指定：主视角槽位不能复用 owner UUID
     * （真实玩家还占着它），要用槽 0 的确定性假人身份。
     */
    private RevivingBody snapshotBody(int slot, ServerPlayer fake, UUID uuid, String name) {
        Inventory inv = fake.getInventory();
        List<ItemStack> items = new ArrayList<>();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            items.add(MultibodyCapacity.isPlaceholder(s) ? ItemStack.EMPTY : s.copy());
        }
        return new RevivingBody(
            slot, uuid, name,
            items, inv.getSelectedSlot(),
            fake.experienceLevel, fake.experienceProgress, fake.totalExperience,
            attrBase(fake, Attributes.MAX_HEALTH), attrBase(fake, Attributes.MOVEMENT_SPEED),
            attrBase(fake, Attributes.BLOCK_INTERACTION_RANGE), attrBase(fake, Attributes.ENTITY_INTERACTION_RANGE),
            MultibodyHunger.capOf(fake), MultibodyCapacity.capOf(fake),
            fake.level().dimension(), fake.blockPosition(), fake.getRespawnConfig());
    }

    private void switchTo(FakePlayerManager.FakeEntry target) {
        ServerPlayer fake = target.player();
        dev.lx.multibody.Debug.info(self, "switchTo: self held={} target held={} fakeSlot={} cursor={}",
            slotOf(self.getUUID()), slotOf(fake.getUUID()), target.slot(), cursor);
        finishActiveBody();
        swapHeldSlot(self.getUUID(), fake.getUUID());
        swapPlayerState(self, fake);
        transferAggro(self, fake);
        self.level().playSound(null, self.getX(), self.getY(), self.getZ(),
            SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.PLAYERS, 1.0f, 1.0f);
        // 切换提示只在调试 HUD 打开时显示：平时每 N 秒弹一次 action bar 是噪音
        // （用户 2026-11-01：「每调整一次左下角都会有提示，有点吵」）。
        // 客户端是否开调试 HUD 由 MultibodyServerNet 缓存（客户端启动时上报一次）。
        // ⚠ 读 **self 切换后**承载的号（= 你现在这具），不能读 fake 的号
        //   （fake 拿到的是 self 的旧号，直接用它打会显示成上一具 —— 日志实测出现过 "已切到 m0"）
        int nowHeld = slotOf(self.getUUID());
        notifyDebug("→ 已切到 " + (nowHeld == 0 ? "你" : "m" + nowHeld));
    }

    /**
     * 当前操控的实体在「按身体编号排序的活槽列表」里的下标。
     *
     * <p>轮转模式的唯一起点。**每次现算**，不缓存——随机模式会把 cursor 改乱，
     * 缓存的 cursor 一旦被随机模式污染，切回轮转就不再是顺序跳跃。
     */
    private int sequentialIndexOf(ServerPlayer body) {
        int mine = slotOf(body.getUUID());
        int idx = 0;
        for (int s : liveSlotsAscending()) {
            if (s == mine) {
                return idx;
            }
            idx++;
        }
        return -1;
    }

    /**
     * 全部活槽（**含 self** + 待复活）的身体编号，升序。
     *
     * <p>🔴 1.0.0-dev.61 实测 bug：这里原先只遍历 {@code fakes}，**漏了 self**。
     * 换身后 self 承载的编号（比如 1）根本不在列表里 → {@link #sequentialIndexOf} 返回 -1
     * → cursor 归 0 → 又切回第一个。表现为「轮转时"你"只在 1、2 两个位置来回跳」。
     *
     * <p>判准：**凡「枚举所有槽位」的方法，都要问一句「当前操控的那具在里面吗」**——
     * 它由 self 承载，不在 fakes 里。
     */
    private List<Integer> liveSlotsAscending() {
        List<Integer> out = new ArrayList<>();
        out.add(slotOf(self.getUUID()));
        for (FakePlayerManager.FakeEntry e : fakes) {
            out.add(slotOf(e.player().getUUID()));
        }
        for (RevivingBody rb : revivings) {
            out.add(rb.slot());
        }
        java.util.Collections.sort(out);
        return out;
    }

    /**
     * 动作类 action-bar 提示的**唯一出口**。
     *
     * <p>用户 2026-11-01：「改切换周期的间隔、死亡路线、受伤救场仍然会显示，
     * 让这些提示在调试 HUD 打开的时候再出现比较好，不然常规情况下日志里也会有很多噪声」。
     *
     * <p>所以：**平时一条都不弹**，只有调试模式才输出。调试模式 = 客户端 config 里的
     * debug_hud 开关，由客户端 JOIN / 切换时上报，服务端缓存（见 MultibodyServerNet）。
     *
     * <p>「到点切换前 N 秒」的提示也走这里——它同样只在排查时序问题时才有用。
     */
    private void notifyDebug(String text) {
        if (dev.lx.multibody.net.MultibodyServerNet.debugHudOn(self.getUUID())) {
            self.sendOverlayMessage(Component.literal(text));
            // 调试模式下同时写一行日志 —— 玩家看到提示，开发者事后能对着时间轴查
            dev.lx.multibody.Debug.info(self, "{}", text);
        }
    }

    /** 交换两个实体"承载的身体编号"：换身后 self 拿分身那份、分身拿 self 那份 */
    private void swapHeldSlot(UUID a, UUID b) {
        int sa = slotOf(a);
        int sb = slotOf(b);
        heldSlot.put(a, sb);
        heldSlot.put(b, sa);
    }

    /** 实体当前承载的身体编号（没登记过就按 slot 推算：self=0，假人取它自己的 slot） */
    public int slotOf(UUID body) {
        Integer v = heldSlot.get(body);
        if (v != null) {
            return v;
        }
        if (self != null && body.equals(self.getUUID())) {
            return 0;
        }
        for (FakePlayerManager.FakeEntry e : fakes) {
            if (e.player().getUUID().equals(body)) {
                return e.slot();
            }
        }
        return 0;
    }

    /** 面板用：全部活身体的 (身体编号 → 实体)，按编号升序 */
    public java.util.Map<Integer, ServerPlayer> bodiesBySlot() {
        java.util.TreeMap<Integer, ServerPlayer> out = new java.util.TreeMap<>();
        out.put(slotOf(self.getUUID()), self);
        for (FakePlayerManager.FakeEntry e : fakes) {
            out.put(slotOf(e.player().getUUID()), e.player());
        }
        return out;
    }

    /** 怪物仇恨按 UUID 锁实体——换魂后把周围以真身为目标的怪改写到留在原地的分身 */
    private void transferAggro(ServerPlayer oldTarget, ServerPlayer newTarget) {
        List<Mob> mobs = self.level().getEntitiesOfClass(Mob.class, oldTarget.getBoundingBox().inflate(32));
        for (Mob mob : mobs) {
            if (mob.getTarget() == oldTarget) {
                mob.setTarget(newTarget);
            }
        }
    }

    private void finishActiveBody() {
        // 外部容器：ServerPlayer.closeContainer（public）= 先发关屏包（防幽灵 UI 刷物品），
        // 再服务端拆除（removed() 归还光标与合成格、transferState、换回 inventoryMenu）
        if (self.containerMenu != self.inventoryMenu) {
            self.closeContainer();
        }
        // 光标物品与 2x2 合成格挂在 inventoryMenu 上、随灵魂走——切前归还进当前身体背包
        ItemStack carried = self.containerMenu.getCarried();
        if (!carried.isEmpty()) {
            self.containerMenu.setCarried(ItemStack.EMPTY);
            self.getInventory().placeItemBackInInventory(carried, Prediction.SERVER_ONLY);
        }
        Container craft = self.inventoryMenu.getCraftSlots();
        for (int i = 0; i < craft.getContainerSize(); i++) {
            ItemStack s = craft.removeItemNoUpdate(i);
            if (!s.isEmpty()) {
                self.getInventory().placeItemBackInInventory(s, Prediction.SERVER_ONLY);
            }
        }
        // 关键：通知菜单重算结果格——否则结果格里留着旧计算产物，空格也能点出产物（刷物品）
        self.inventoryMenu.slotsChanged(craft);
        // 客户端光标与槽位对齐（服务端权威）
        self.connection.send(new ClientboundSetCursorItemPacket(self.containerMenu.getCarried()));
        self.inventoryMenu.broadcastChanges();
        self.stopRiding();
        if (self.isSleeping()) {
            self.stopSleeping();
        }
    }

    private void swapPlayerState(ServerPlayer a, ServerPlayer b) {
        // 位置与朝向：真身走 handler.teleport（同步客户端）；假人 absSnapTo
        double ax = a.getX(), ay = a.getY(), az = a.getZ();
        float aYaw = a.getYRot(), aPitch = a.getXRot();
        // ⚠ 1.8.9：**击退速度必须随传送包一起发出**。
        //   5 参 teleport() 内部构造的是 new PositionMoveRotation(pos, Vec3.ZERO, yaw, pitch)
        //   （字节码实证），客户端 handleMovePlayer 会照着把 deltaMovement 设成 **零**；
        //   我们再补发 SetEntityMotionPacket 只能算"事后找补"，一旦两条包之间
        //   客户端跑了一帧预测，击退就彻底没了（用户实测：1.8.8 完全没击退）。
        //   → 直接把速度塞进传送包本身，不给依赖包序的机会。
        // ★ 速度快照必须在**任何位置同步之前**取。
        //   下面两处同步都会把速度清零：带速度的 teleport 会把 a 设成 b 的速度，
        //   而 syncPositionAfterSnap 内部用 5 参 teleport（= PositionMoveRotation(pos, Vec3.ZERO)）
        //   会把 b 清成 0。中途重新读 b.getDeltaMovement() 只会读到 0——
        //   1.8.10 的日志实测：击退速度 (-1.6, 0.46, 0.017) 到第 836 行就被抹平了。
        Vec3 snapVelA = a.getDeltaMovement();
        // 目标身体的击退速度：优先取「击退刚生效那一刻」的存档。
        // 假人排在 PlayerList 里，每 tick 会被 travel() 跑一次，把击退速度积分成位移——
        // 到 END_SERVER_TICK 换身时读到的往往只剩残值（近战尤其明显，弓的命中晚于 PlayerList.tick 所以躲过了）。
        Vec3 stashed = MultibodyKnockback.take(b.getUUID());
        Vec3 snapVelB = stashed != null && stashed.lengthSqr() > b.getDeltaMovement().lengthSqr()
            ? stashed
            : b.getDeltaMovement();
        a.connection.teleport(new net.minecraft.world.entity.PositionMoveRotation(
            new Vec3(b.getX(), b.getY(), b.getZ()), snapVelB, b.getYRot(), b.getXRot()),
            java.util.Set.of());
        b.absSnapTo(ax, ay, az, aYaw, aPitch);
        // 假人一侧：丢掉滞留传送包并重置校验基准。
        // 不做的话下一 tick 代发 accept 会把按旧包（复活点坐标）把它搬回去——
        // 用户实测 ①：m2 和主视角都停在存档点上。
        FakePlayerManager.syncPositionAfterSnap(b);

        // 属性基值互换（cap 跟身体走：假人身上存的就是它那份，真身每次重写）
        swapAttrBase(a, b, Attributes.MAX_HEALTH);
        swapAttrBase(a, b, Attributes.MOVEMENT_SPEED);
        swapAttrBase(a, b, Attributes.BLOCK_INTERACTION_RANGE);
        swapAttrBase(a, b, Attributes.ENTITY_INTERACTION_RANGE);
        // 可选属性池同样随灵魂走（每具身体持有自己那份）
        for (Holder<Attribute> h : preAttrs.keySet()) {
            swapAttrBase(a, b, h);
        }

        // 饥饿上限随身体走（真身重写；cap 先换，随后的食物互换天然落在新上限内）
        int capA = MultibodyHunger.capOf(a), capB = MultibodyHunger.capOf(b);
        MultibodyHunger.set(a.getUUID(), capB);
        MultibodyHunger.set(b.getUUID(), capA);
        // 背包容量随身体走
        double capacityA = MultibodyCapacity.capOf(a), capacityB = MultibodyCapacity.capOf(b);
        MultibodyCapacity.set(a.getUUID(), capacityB);
        MultibodyCapacity.set(b.getUUID(), capacityA);
        // 坠落峰值随灵魂走（换进下落中的身体 = 掉落高度继承）

        // 生命（先换基值再换当前值，按各自新上限钳制）
        float healthA = a.getHealth(), healthB = b.getHealth();
        a.setHealth(Math.min(healthB, a.getMaxHealth()));
        b.setHealth(Math.min(healthA, b.getMaxHealth()));

        // 饥饿（26.3 FoodData 无 exhaustion getter/setter，M2a 不换，误差可忽略）
        int foodA = a.getFoodData().getFoodLevel(), foodB = b.getFoodData().getFoodLevel();
        float satA = a.getFoodData().getSaturationLevel(), satB = b.getFoodData().getSaturationLevel();
        a.getFoodData().setFoodLevel(foodB);
        a.getFoodData().setSaturation(satB);
        b.getFoodData().setFoodLevel(foodA);
        b.getFoodData().setSaturation(satA);

        // 氧气 / 火焰 / 坠落距离 / 速度
        int airA = a.getAirSupply(), airB = b.getAirSupply();
        a.setAirSupply(airB);
        b.setAirSupply(airA);
        int fireA = a.getRemainingFireTicks(), fireB = b.getRemainingFireTicks();
        a.setRemainingFireTicks(fireB);
        b.setRemainingFireTicks(fireA);
        double fallA = a.fallDistance, fallB = b.fallDistance;
        a.fallDistance = fallB;
        b.fallDistance = fallA;
        // ★ 用开头那份快照，不重新读：位置同步已经把两侧的速度都动过了
        a.setDeltaMovement(snapVelB);
        b.setDeltaMovement(snapVelA);

        // 经验（26.3 三个字段全 public）
        int lvlA = a.experienceLevel, lvlB = b.experienceLevel;
        float progA = a.experienceProgress, progB = b.experienceProgress;
        int totalA = a.totalExperience, totalB = b.totalExperience;
        a.experienceLevel = lvlB;
        a.experienceProgress = progB;
        a.totalExperience = totalB;
        b.experienceLevel = lvlA;
        b.experienceProgress = progA;
        b.totalExperience = totalA;

        // 药水效果（先快照，再清，再交叉回灌；剩余 tick 随实例走）
        List<MobEffectInstance> effectsA = List.copyOf(a.getActiveEffects());
        List<MobEffectInstance> effectsB = List.copyOf(b.getActiveEffects());
        a.removeAllEffects();
        b.removeAllEffects();
        for (MobEffectInstance e : effectsB) {
            a.addEffect(new MobEffectInstance(e));
        }
        for (MobEffectInstance e : effectsA) {
            b.addEffect(new MobEffectInstance(e));
        }

        // 背包逐槽互换（主栏+盔甲+副手同容器）+ 选中槽；真身客户端刷新
        Inventory invA = a.getInventory(), invB = b.getInventory();
        int size = invA.getContainerSize();
        for (int i = 0; i < size; i++) {
            ItemStack stackA = invA.getItem(i), stackB = invB.getItem(i);
            invA.setItem(i, stackB);
            invB.setItem(i, stackA);
        }
        int selA = invA.getSelectedSlot(), selB = invB.getSelectedSlot();
        invA.setSelectedSlot(selB);
        invB.setSelectedSlot(selA);
        a.inventoryMenu.broadcastChanges();

        // 速度互换后给真身发运动同步包（原版击退同款机制）——
        // 没有它，客户端感知不到换身继承的击退/下落动量（0.7.5 实测：击飞体感丢失）
        if (snapVelB.lengthSqr() > 1.0E-8) {
            a.connection.send(new net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket(a));
            // 标记 needsSync 让 tracker 下一 tick 再重发一次运动（兜底；主通道是上面那个带速度的传送包）
            a.needsSync = true;
        }

        // 重生点互换（每具身体自己睡的床；DESIGN.md §5）
        ServerPlayer.RespawnConfig rcA = a.getRespawnConfig(), rcB = b.getRespawnConfig();
        a.setRespawnPosition(rcB, false);
        b.setRespawnPosition(rcA, false);

        // 容量互换后物品可能越界（背包互换进了新上限外的格子）→ 双向不变式执行
        MultibodyCapacity.enforce(a);
        MultibodyCapacity.enforce(b);
        // 坠落峰值随灵魂互换（换进下落中的身体 = 掉落高度继承）
        MultibodyFall.swap(a.getUUID(), b.getUUID());
    }

    /**
     * 真身死亡重生后：**换一具身体继续**（不是原地重生，也不是销毁一具分身）。
     *
     * 用户 2026-10-27 定版：会话内所有身体完全等价，不分主次——
     * 「主视角死亡 = 这具身体死了，灵魂换到下一具」，与闲置分身死亡同权；
     * 只有 revive=off（阵亡路线）时死亡才消耗份额。
     *
     * 1.0.0 的 bug：这里走"单向占据一具分身并销毁它"，每死一次就少一具身体 = 凭空吃掉一份份额。
     *
     * 正确做法 = 与普通切换同一套灵魂互换，但**谁都不退场**：
     * swapPlayerState 把位置/血/背包/属性基值/重生点整体对调，
     * 于是真身接管了那具分身，而那具分身留在**真身自己的重生点**上、持有真身那份份额——
     * 它就是"主视角那具身体"。轮转回到它时再换回去 = 玩家体感「轮回主视角复活」。
     * 身体总数恒定，份额总量守恒。
     */
    public void onOwnerRespawn(ServerPlayer newSelf) {
        this.self = newSelf;
        MinecraftServer server = newSelf.level().getServer();
        // 死亡瞬间还挂着的分身条目：实体已死/已移除 → 走各自的死亡路线结算
        Iterator<FakePlayerManager.FakeEntry> it = fakes.iterator();
        while (it.hasNext()) {
            FakePlayerManager.FakeEntry e = it.next();
            if (e.player().isRemoved() || e.player().isDeadOrDying()) {
                it.remove();
                FakePlayerManager.forget(e);
                FakePlayerManager.removeOne(server, e);
            }
        }
        // 双空 = 全灭 game over（与 tick 里的判定同语义，这里补一次立即收口）
        if (fakes.isEmpty() && revivings.isEmpty()) {
            MultibodySessions.removeQuietly(newSelf.getUUID());
            MultibodySession.applyVanillaDefaults(newSelf);
            resetSplitPool(newSelf);
            MultibodyHunger.clear(newSelf.getUUID());
            MultibodySettings.putHungerCap(server, newSelf.getUUID(), 20);
            MultibodyCapacity.clear(newSelf.getUUID());
            MultibodySettings.putCapacity(server, newSelf.getUUID(), 36.0);
            newSelf.sendSystemMessage(Component.literal("⚠ 多身会话已关闭（全部身体阵亡）——属性、饥饿上限与背包容量已恢复原版默认"));
            return;
        }
        // 阵亡路线：残渣按**死亡前份额**先造好（此刻 newSelf 的 cap 还是死亡前的值），
        // 换身之后再折半那具被留下的身体。
        ItemStack essence = revive ? null : MultibodyEssence.create(newSelf, newSelf.getUUID());
        net.minecraft.core.GlobalPos deathPos = newSelf.getLastDeathLocation().orElse(null);

        // 活分身全灭、只剩待复活槽：先把第一具在存档点叫回来，凑出可换的对象（不丢份额）
        if (fakes.isEmpty()) {
            fakes.add(FakePlayerManager.reviveBody(self, revivings.remove(0), server));
        }

        FakePlayerManager.FakeEntry target = fakes.get(Math.floorMod(cursor + 1, fakes.size()));
        cursor = fakes.indexOf(target);
        finishActiveBody();
        swapPlayerState(self, target.player());
        // ★ 这里**不** removeOne：target 现在就是"主视角那具身体"，留在自己的重生点上待轮转

        if (essence != null) {
            // 阵亡路线：主视角的死**要**消耗份额（用户定版：只有 off 才消耗）。
            // 语义与闲置分身阵亡一致 —— 那具身体**整具消失**，它的 cap 折半凝成残渣：
            // 一半可拾回、一半真损失。换身后 target 实体正持有死亡前那具身体的份额，
            // 所以把它移出轮转（而不是像 1.1.0 那样「折半后留下」——那等于一点没消耗）。
            fakes.remove(target);
            FakePlayerManager.forget(target);
            FakePlayerManager.removeOne(server, target);
            net.minecraft.server.level.ServerLevel dropLevel = deathPos == null
                ? newSelf.level()
                : server.getLevel(deathPos.dimension());
            if (dropLevel == null) {
                dropLevel = newSelf.level();
            }
            Vec3 at = deathPos == null ? newSelf.position() : Vec3.atCenterOf(deathPos.pos());
            MultibodyEssence.dropAt(dropLevel, at, essence);
            newSelf.sendSystemMessage(Component.literal("⚠ 主视角阵亡——身体消散，份额的一半凝成属性残渣留在死亡点"));
        }
        // 原版重生在 keepInventory=off 时给的是新鲜默认状态（foodData 20/20），
        // 对分过份的身体来说 20 已超上限 → 钳制。
        clampFood(self);
        MultibodyCapacity.enforce(self);
        if (essence == null) {
            // 复活路线：那具被换下来的身体还在轮转里（它就是「主视角那具身体」）
            clampFood(target.player());
            MultibodyCapacity.enforce(target.player());
            notifyDebug("→ 身体已死，换到下一具（原身体留在你的重生点）");
        } else {
            notifyDebug("→ 身体已死，换到下一具（阵亡路线：原身体消散）");
        }
        rearm();
    }
}

