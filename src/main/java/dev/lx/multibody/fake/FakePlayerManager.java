package dev.lx.multibody.fake;

import com.google.common.collect.HashMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import dev.lx.multibody.Multibody;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 假人实体生命周期：创建 / 驱动 / 移除（会话与玩法逻辑在 session 包）。
 *
 * 创建 = new ServerPlayer + MockConnection + placeNewPlayer（原版完整入场流程：
 * handler 装配、tab 列表广播、tracker 入场、实体入世界）。
 * 驱动 = 每 tick 手动 fake.connection.tick()（handler.tick → player.doTick：
 * 物理 / 药水 / 饥饿 / 生命同步），并应答 keepalive challenge——
 * mock 连接未注册进 ServerConnectionListener，Connection.tick() 不会自动跑。
 * 移除 = PlayerList.remove（原版完整拆除：存盘 / 下线广播 / 实体移除 / tab 摘除）。
 */
public final class FakePlayerManager {
    /** 全部分身，tick 驱动用 */
    private static final List<FakeEntry> ALL = new ArrayList<>();

    /** 当前全部假人（只读快照）。面板要按实体反查"第几号假人"用它。 */
    public static List<FakeEntry> all() {
        return List.copyOf(ALL);
    }
    /** 假人 UUID 集（isFake 判定用：进度屏蔽 / 存盘豁免等） */
    private static final Set<UUID> FAKE_UUIDS = new HashSet<>();
    /** 临时放开存盘的假人（只用于会话挂起：那一刻我们要它们的 playerdata 落盘） */
    private static final Set<UUID> SAVE_ALLOWED = new HashSet<>();

    public record FakeEntry(ServerPlayer player, MockConnection connection, int slot) {}

    private FakePlayerManager() {}

    public static boolean isFake(ServerPlayer player) {
        return FAKE_UUIDS.contains(player.getUUID());
    }

    public static boolean isFake(java.util.UUID uuid) {
        return FAKE_UUIDS.contains(uuid);
    }

    /** 确定性假人 UUID（owner+slot 派生）——reset 清分身落盘数据用 */
    public static UUID fakeUuidOf(UUID owner, int slot) {
        return UUID.nameUUIDFromBytes(
            ("multibody:" + owner + ":" + slot).getBytes(StandardCharsets.US_ASCII));
    }

    /** 生成 count 具假人（环形排布在 owner 周围），返回条目；失败回滚已生成者 */
    public static List<FakeEntry> spawnBodies(ServerPlayer owner, MinecraftServer server, int count) {
        ServerLevel level = owner.level();
        List<FakeEntry> created = new ArrayList<>();
        List<Vec3> taken = new ArrayList<>();
        try {
            for (int slot = 1; slot <= count; slot++) {
                FakeEntry e = spawnOne(server, level, owner, slot, count, taken);
                taken.add(new Vec3(e.player().getX(), e.player().getY(), e.player().getZ()));
                created.add(e);
            }
        } catch (Throwable t) {
            for (FakeEntry e : List.copyOf(created)) {
                try {
                    removeOne(server, e);
                } catch (Throwable cleanup) {
                    Multibody.LOGGER.warn("[multibody] cleanup after failed spawn threw", cleanup);
                }
            }
            throw t;
        }
        ALL.addAll(created);
        return created;
    }

    private static FakeEntry spawnOne(MinecraftServer server, ServerLevel level, ServerPlayer owner, int slot, int total, List<Vec3> taken) {
        // 确定性 UUID（owner + slot 派生）：跨会话稳定，且绝不与真玩家冲突
        UUID fakeUuid = fakeUuidOf(owner.getUUID(), slot);
        String fakeName = deriveName(owner.getGameProfile().name(), slot);
        GameProfile fakeProfile = new GameProfile(fakeUuid, fakeName, copySkins(owner.getGameProfile()));

        // 复制主人的 ClientInformation：皮肤外层显隐 / 主手等设置跟主人一致（外层不复制会被关掉）；
        // 但视距压回 2，防假人在远处加载大半径区块
        ClientInformation fakeClientInfo = withMinimalViewDistance(owner.clientInformation());
        ServerPlayer fake = new ServerPlayer(server, level, fakeProfile, fakeClientInfo);
        Vec3 spot = pickSpawnSpot(level, owner, slot, total, taken);
        fake.absSnapTo(spot.x, spot.y, spot.z, owner.getYRot(), owner.getXRot());

        MockConnection connection = new MockConnection();
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(fakeProfile, false);
        // 先登记 UUID 再入场：placeNewPlayer 内部会触发 JOIN 事件，回调里要认得出这是假人
        FAKE_UUIDS.add(fakeUuid);
        // 原版完整入场：内部重建 handler、广播 tab 列表（皮肤渲染的前提）、level.addNewPlayer 入世界
        server.getPlayerList().placeNewPlayer(connection, fake, cookie);
        // 构造器默认取世界默认游戏模式（可能为创造）——对齐主人当前模式
        fake.setGameMode(owner.gameMode.getGameModeForPlayer());
        // 移动校验基准对齐出生位（handler 的 firstGood/lastGood 默认 (0,0,0)，
        // 不对齐的话首个 accept 会被"moved too quickly"弹回成死循环）
        fake.connection.resetPosition();
        applyTabVisibility(server, fake);
        Multibody.LOGGER.info("[multibody] fake spawned: slot={} uuid={} name={}", slot, fakeUuid, fakeName);
        return new FakeEntry(fake, connection, slot);
    }

    private static ClientInformation withMinimalViewDistance(ClientInformation info) {
        return new ClientInformation(info.language(), 2, info.chatVisibility(), info.chatColors(),
            info.modelCustomisation(), info.mainHand(), info.textFilteringEnabled(), info.allowsListing(),
            info.particleStatus());
    }

    /**
     * 选分身站位：环形候选（半径 2 → 3 → 4 逐圈扩大重试）逐个做碰撞检查
     * （原版 PlayerSpawnFinder 同款 noCollision 判定，卡树/卡墙在这里拦下），
     * 并与本批已占位保持 1 格间距（防让位后重叠）；全部失败才贴着主人生成。
     * 只查方块碰撞——分身之间靠 taken 间距兜底。
     */
    private static Vec3 pickSpawnSpot(ServerLevel level, ServerPlayer owner, int slot, int total, List<Vec3> taken) {
        int slots = Math.max(total, 1);
        for (int ring = 0; ring < 3; ring++) {
            double radius = 2.0 + ring;
            for (int attempt = 0; attempt < slots; attempt++) {
                int idx = (slot - 1 + attempt) % slots;
                double angle = Math.PI * 2 * idx / slots;
                Vec3 candidate = new Vec3(
                    owner.getX() + Math.cos(angle) * radius,
                    owner.getY(),
                    owner.getZ() + Math.sin(angle) * radius);
                AABB box = EntityTypes.PLAYER.getDimensions().makeBoundingBox(candidate);
                boolean clear = level.noCollision(null, box, true)
                    && taken.stream().noneMatch(v -> v.distanceToSqr(candidate) < 1.0);
                if (clear) {
                    return candidate;
                }
            }
        }
        return owner.position();
    }

    /**
     * 死亡路线 R：按快照在**它自己的存档点**重生分身（原 UUID/名字/份额/物品/重生点）。
     *
     * 1.0.0 的 bug：这里用的是快照里的 blockPosition（= 死亡地点）当重生位，
     * 于是"复活"落在死亡点、真身 swap 过去也停在死亡点（用户实测复现）。
     * 正确做法 = 用该身体的 RespawnConfig 走原版 findRespawnPositionAndUseSpawnBlock：
     * 床 / 重生锚的站立位、被挡住时的 missingRespawnBlock 兜底全由原版判定，
     * 维度也取自配置（存档点可能在别的维度）。
     */
    public static FakeEntry reviveBody(ServerPlayer self, dev.lx.multibody.session.RevivingBody rb, MinecraftServer server) {
        ServerPlayer.RespawnConfig rc = rb.respawnConfig();
        ServerLevel level = resolveLevel(server, rb, self);
        UUID uuid = rb.uuid();
        GameProfile profile = new GameProfile(uuid, rb.name(), copySkins(self.getGameProfile()));
        ServerPlayer fake = new ServerPlayer(server, level, profile, withMinimalViewDistance(self.clientInformation()));
        // 先挂回它自己的床，再由原版解算站立位（不消耗重生锚电荷：假人复活不该吃主人的锚）
        fake.setRespawnPosition(rc, false);
        Vec3 spawn = null;
        float yaw = self.getYRot(), pitch = self.getXRot();
        try {
            net.minecraft.world.level.portal.TeleportTransition tt =
                fake.findRespawnPositionAndUseSpawnBlock(false, net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING);
            if (tt.newLevel() == level) {
                spawn = tt.position();
                yaw = tt.yRot();
                pitch = tt.xRot();
            }
        } catch (Throwable t) {
            Multibody.LOGGER.warn("[multibody] revive: respawn resolve failed, using snapshot pos", t);
        }
        if (spawn == null) {
            // 床被拆 / 无重生点：退回快照记录的位置坐标
            net.minecraft.core.BlockPos rp = rb.respawnPos();
            spawn = new Vec3(rp.getX() + 0.5, rp.getY() + 1.0, rp.getZ() + 0.5);
        }
        fake.absSnapTo(spawn.x, spawn.y, spawn.z, yaw, pitch);
        MockConnection connection = new MockConnection();
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
        server.getPlayerList().placeNewPlayer(connection, fake, cookie);
        fake.setGameMode(self.gameMode.getGameModeForPlayer());
        fake.connection.resetPosition();
        applyTabVisibility(server, fake);
        // 恢复份额：cap 注册表 + 属性基值 + 满血满饥饿 + 物品/经验 + 重生点
        dev.lx.multibody.session.MultibodyHunger.set(uuid, rb.hungerCap());
        dev.lx.multibody.session.MultibodyCapacity.set(uuid, rb.capacity());
        dev.lx.multibody.session.MultibodySession.setAttrBase(fake, Attributes.MAX_HEALTH, rb.maxHealth());
        dev.lx.multibody.session.MultibodySession.setAttrBase(fake, Attributes.MOVEMENT_SPEED, rb.speed());
        dev.lx.multibody.session.MultibodySession.setAttrBase(fake, Attributes.BLOCK_INTERACTION_RANGE, rb.blockReach());
        dev.lx.multibody.session.MultibodySession.setAttrBase(fake, Attributes.ENTITY_INTERACTION_RANGE, rb.entityReach());
        fake.setHealth((float) rb.maxHealth());
        fake.getFoodData().setFoodLevel(rb.hungerCap());
        fake.experienceLevel = rb.xpLevel();
        fake.experienceProgress = rb.xpProgress();
        fake.totalExperience = rb.xpTotal();
        net.minecraft.world.entity.player.Inventory inv = fake.getInventory();
        for (int i = 0; i < inv.getContainerSize() && i < rb.inventory().size(); i++) {
            inv.setItem(i, rb.inventory().get(i).copy());
        }
        inv.setSelectedSlot(rb.selectedSlot());
        FAKE_UUIDS.add(uuid);
        Multibody.LOGGER.info("[multibody] fake revived: slot={} uuid={} name={} at=({}, {}, {})",
            rb.slot(), uuid, rb.name(), fake.getX(), fake.getY(), fake.getZ());
        FakeEntry entry = new FakeEntry(fake, connection, rb.slot());
        ALL.add(entry);
        return entry;
    }

    /**
     * 会话恢复：按确定性 UUID 从**原版 playerdata** 读回这份身体，重建假人并入场。
     * 属性基值（LivingEntity 会把 attributes 一起存）/ 血 / 饥饿 / 经验 / 效果 / 背包 /
     * 重生点 / 位置维度全在 .dat 里；这里只补 multibody 自己的两份 registry。
     */
    public static FakeEntry restoreFromPlayerData(ServerPlayer owner, MinecraftServer server,
                                                  int slot, UUID uuid, String name,
                                                  int hungerCap, double capacity,
                                                  double maxHealth, double speed,
                                                  double blockReach, double entityReach) {
        ServerLevel level = owner.level();
        java.util.Optional<CompoundTag> tag = server.getPlayerList().loadPlayerData(new NameAndId(uuid, name));
        if (tag.isPresent()) {
            try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(Multibody.LOGGER)) {
                ValueInput input = TagValueInput.create(reporter, server.registryAccess(), tag.get());
                ResourceKey<Level> dim = input.read(ServerPlayer.SavedPosition.MAP_CODEC)
                    .flatMap(ServerPlayer.SavedPosition::dimension).orElse(null);
                ServerLevel resolved = dim == null ? null : server.getLevel(dim);
                if (resolved != null) {
                    level = resolved;
                }
            } catch (Throwable t) {
                Multibody.LOGGER.warn("[multibody] restore: read dimension failed for {}", name, t);
            }
        } else {
            // ⚠ 1.8.5 实测：.dat 丢了时这里会把它建在 (0,0,0) 出生点，然后
            // 「在墙里窒息而亡」——真人还在原地，分身全死在半空/墙里，玩家看起来像"游戏坏了"。
            // 兜底 = 落到主人身边（不带方向也安全：主人一定在一个合法位置上）。
            Multibody.LOGGER.warn("[multibody] restore: playerdata missing for fake {} ({}), falling back to owner position", name, uuid);
            level = owner.level();
        }
        GameProfile profile = new GameProfile(uuid, name, copySkins(owner.getGameProfile()));
        ServerPlayer fake = new ServerPlayer(server, level, profile, withMinimalViewDistance(owner.clientInformation()));
        if (tag.isPresent()) {
            try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(Multibody.LOGGER)) {
                fake.load(TagValueInput.create(reporter, server.registryAccess(), tag.get()));
            } catch (Throwable t) {
                Multibody.LOGGER.warn("[multibody] restore: load playerdata failed for {}", name, t);
            }
        }
        if (!tag.isPresent()) {
            // 没有 .dat 就没有坐标：直接贴到主人所在地（同样的 Y，稍偏一点防叠人）
            double angle = Math.toRadians(90.0 * ((slot % 4) + 1));
            fake.absSnapTo(owner.getX() + Math.cos(angle) * 1.6, owner.getY(),
                owner.getZ() + Math.sin(angle) * 1.6, owner.getYRot(), owner.getXRot());
        }
        MockConnection connection = new MockConnection();
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
        FAKE_UUIDS.add(uuid);
        server.getPlayerList().placeNewPlayer(connection, fake, cookie);
        fake.setGameMode(owner.gameMode.getGameModeForPlayer());
        fake.connection.resetPosition();
        applyTabVisibility(server, fake);
        dev.lx.multibody.session.MultibodyHunger.set(uuid, hungerCap);
        dev.lx.multibody.session.MultibodyCapacity.set(uuid, capacity);
        // ⚠ 必须在 setGameMode / load 之后再写属性基值：原版 Player.readAdditionalSaveData
        // 用 abilities.walkingSpeed 强写 movement_speed（Player.java:633），setGameMode 也会走
        // onUpdateAbilities 再写一次——所以 .dat 里的速度靠不住，一律以本 mod 的快照为准。
        dev.lx.multibody.session.MultibodyPersist.applyCaps(fake, maxHealth, speed, blockReach, entityReach);
        dev.lx.multibody.session.MultibodyCapacity.enforce(fake);
        FakeEntry entry = new FakeEntry(fake, connection, slot);
        ALL.add(entry);
        Multibody.LOGGER.info("[multibody] fake restored: slot={} uuid={} name={} at=({}, {}, {})",
            slot, uuid, name, fake.getX(), fake.getY(), fake.getZ());
        return entry;
    }

    /** 快照里床所在维度优先；床被拆/维度没了退回主人当前维度 */
    private static ServerLevel resolveLevel(MinecraftServer server, dev.lx.multibody.session.RevivingBody rb, ServerPlayer self) {
        ServerPlayer.RespawnConfig rc = rb.respawnConfig();
        net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dim =
            rc != null ? rc.respawnData().dimension() : rb.respawnDimension();
        ServerLevel level = server.getLevel(dim);
        return level != null ? level : self.level();
    }

    /** 名字 ≤16 字符、限 [A-Za-z0-9_]，真名 + _m<槽位> 后缀保证不与真玩家重名 */
    public static String deriveName(String ownerName, int slot) {
        String suffix = "_m" + slot;
        String base = ownerName.length() + suffix.length() > 16
            ? ownerName.substring(0, 16 - suffix.length())
            : ownerName;
        StringBuilder sb = new StringBuilder(base.length());
        for (char c : base.toCharArray()) {
            boolean legal = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
            sb.append(legal ? c : '_');
        }
        return sb + suffix;
    }

    /**
     * 复制真玩家的 textures property（客户端渲染皮肤不验签名，NPC 插件同款做法）。
     * 坑：authlib 10 的 PropertyMap 构造器第一步就 ImmutableMultimap.copyOf——
     * 构造后恒不可变，必须先填好 HashMultimap 再包。
     */
    private static PropertyMap copySkins(GameProfile ownerProfile) {
        HashMultimap<String, Property> delegate = HashMultimap.create();
        delegate.putAll("textures", ownerProfile.properties().get("textures"));
        return new PropertyMap(delegate);
    }

    /**
     * tab 列表可见性（config show_in_tab）。默认留在 tab——客户端没有 PlayerInfo 条目就渲染不出皮肤。
     * 关掉 = 广播 PlayerInfoRemove；但**同时补发一次实体 spawn**：部分客户端在摘 PlayerInfo 时
     * 会把该 UUID 的玩家实体一并丢掉，补发保证身体仍然看得见（退化为默认皮肤）。
     */
    private static void applyTabVisibility(MinecraftServer server, ServerPlayer fake) {
        if (dev.lx.multibody.MultibodyConfig.get().showInTab()) {
            return;
        }
        server.getPlayerList().broadcastAll(new ClientboundPlayerInfoRemovePacket(List.of(fake.getUUID())));
        server.getPlayerList().broadcastAll(new ClientboundAddEntityPacket(fake, 0, fake.blockPosition()));
    }

    /**
     * 假人位置被外部改写后（灵魂互换的 absSnapTo）对齐内部状态：
     * 丢掉滞留传送包（否则下一 tick 代发 accept 会把它搬回旧坐标）+ 重置移动校验基准。
     * 非假人调用是 no-op。
     */
    public static void syncPositionAfterSnap(ServerPlayer player) {
        for (FakeEntry e : ALL) {
            if (e.player() == player) {
                // ①丢掉滞留包（placeNewPlayer 那个指向复活点、方向已错的传送）
                e.connection().clearPendingTeleports();
                player.connection.resetPosition();
                // ②按当前位置补发一个**坐标正确**的传送包，让 handler 的
                //   awaitingPositionFromClient 与队列回到一致状态（下 tick accept 即原地确认）。
                player.connection.teleport(player.getX(), player.getY(), player.getZ(),
                    player.getYRot(), player.getXRot());
                return;
            }
        }
    }

    /** 该假人此刻是否允许写 playerdata（平时恒 false，只有挂起那一下放开） */
    public static boolean isSaveAllowed(UUID uuid) {
        return SAVE_ALLOWED.contains(uuid);
    }

    /**
     * 会话挂起专用：允许这一次存盘 → 走原版 remove（内部先 save(player) 写 .dat）→ 摘注册表。
     * 平时假人不落盘（MixinPlayerList 豁免），只有挂起时要把它们的完整状态留给下次登录。
     */
    public static void saveAndRemove(MinecraftServer server, FakeEntry e) {
        UUID uuid = e.player().getUUID();
        SAVE_ALLOWED.add(uuid);
        try {
            removeOne(server, e);
        } finally {
            SAVE_ALLOWED.remove(uuid);
        }
    }

    /** 仅从注册表摘除（实体拆除由调用方负责） */
    public static void forget(FakeEntry e) {
        ALL.remove(e);
        FAKE_UUIDS.remove(e.player().getUUID());
    }

    public static void removeOne(MinecraftServer server, FakeEntry e) {
        ServerPlayer fake = e.player();
        ALL.remove(e);
        if (fake.isRemoved()) {
            // 幂等：会话关闭 / 关服清扫 / 掉线回收可能对同一假人各来一次，
            // 重复走 PlayerList.remove 会二次写盘，并与另一线程抢同一个 .dat（1.1.3 实测报错）
            FAKE_UUIDS.remove(fake.getUUID());
            return;
        }
        dev.lx.multibody.session.MultibodyHunger.clear(fake.getUUID());
        dev.lx.multibody.session.MultibodyCapacity.clear(fake.getUUID());
        dev.lx.multibody.session.MultibodyFall.clear(fake.getUUID());
        dev.lx.multibody.session.MultibodyKnockback.clear(fake.getUUID());
        // ⚠ 顺序铁律：PlayerList.remove 内部会 save(fake)，MixinPlayerList 靠 isFake 跳过假人存盘。
        // 必须等 remove 返回后再摘 FAKE_UUIDS；调用方若已 forget 提前摘过，这里补回来。
        FAKE_UUIDS.add(fake.getUUID());
        // 原版完整拆除：存盘（假人豁免）/ 实体移除 / tab 摘除 / 广播下线
        server.getPlayerList().remove(fake);
        FAKE_UUIDS.remove(fake.getUUID());
        Multibody.LOGGER.info("[multibody] fake removed: uuid={}", fake.getUUID());
    }

    /** 关服回收 */
    public static void shutdown(MinecraftServer server) {
        if (ALL.isEmpty()) {
            return;
        }
        for (FakeEntry e : List.copyOf(ALL)) {
            removeOne(server, e);
        }
    }

    /**
     * 边界开关（config，待办 8）：
     * ①idle_hunger=false → 闲置分身不消耗饥饿（每 tick 把饥饿补回上限；真身是自控的，不受影响）；
     * ②warn_phantom=false → 假人不累积失眠、不招幻翼（每 5s 一次把 time_since_rest 清零，
     *   原版幻翼生成读的就是这个统计值）。
     */
    private static void applyBoundarySwitches(MinecraftServer server, ServerPlayer fake) {
        var cfg = dev.lx.multibody.MultibodyConfig.get();
        if (!cfg.idleHunger()) {
            int cap = dev.lx.multibody.session.MultibodyHunger.capOf(fake);
            var food = fake.getFoodData();
            if (food.getFoodLevel() < cap) {
                food.setFoodLevel(cap);
            }
            if (food.getSaturationLevel() > cap) {
                food.setSaturation(cap);
            }
        }
        if (!cfg.warnPhantom() && server.getTickCount() % 100 == 0) {
            fake.getStats().setValue(fake,
                net.minecraft.stats.Stats.CUSTOM.get(net.minecraft.stats.Stats.TIME_SINCE_REST), 0);
        }
    }

    /** 每 tick：keepalive 应答 + 驱动玩家主 tick（doTick：物理 / 药水 / 饥饿 / 同步） */
    public static void tick(MinecraftServer server) {
        if (ALL.isEmpty()) {
            return;
        }
        for (FakeEntry e : List.copyOf(ALL)) {
            ServerPlayer fake = e.player();
            if (fake.isRemoved()) {
                // 意外路径的实体移除：注册表自愈
                ALL.remove(e);
                continue;
            }
            // 先应答上一 tick 的 keepalive challenge（先于 tick 内的 15s 判定），再驱动
            Long id;
            while ((id = e.connection().pollKeepAliveChallenge()) != null) {
                fake.connection.handleKeepAlive(new ServerboundKeepAlivePacket(id));
            }
            // 传送确认：截获服务端传送包，代发 accept（26.3 的 accept 必须回带位置反作弊值）——
            // 不确认的话 handleMovePlayer 会被 awaiting 门控永久挂起
            ClientboundPlayerPositionPacket teleport;
            while ((teleport = e.connection().pollTeleport()) != null) {
                PositionMoveRotation pmr = teleport.change();
                fake.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(
                    teleport.id(),
                    pmr.position().x, pmr.position().y, pmr.position().z,
                    pmr.yRot(), pmr.xRot()));
            }
            // Connection.tick() 不会自动跑（mock 未注册进 ServerConnectionListener），
            // 直接驱动 handler.tick()：内部 = player.doTick() + keepConnectionAlive
            fake.connection.tick();
            applyBoundarySwitches(server, fake);
            // 移动驱动（M2c v2）：不喂移动包——doTick 的原版物理（重力/碰撞/坠落/击退）
            // 已经完整跑过，只是被 tickPlayer 末尾的 absSnapTo(firstGood) 回滚抹掉
            // （客户端权威机制）。回滚由 mixin 按假人跳过（MixinServerGamePacketListenerImpl），
            // 服务端物理即唯一权威，无需移动包 / 速度消费 / knownMovement 补丁。
        }
    }
}
