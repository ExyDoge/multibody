package dev.lx.multibody.session;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lx.multibody.Multibody;
import dev.lx.multibody.fake.FakePlayerManager;
import net.minecraft.core.Holder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 会话挂起 / 恢复（DESIGN.md §9）。下线或关服时**不再合并份额**，改成：
 * ①每个活身体的完整状态直接走**原版 playerdata** 落盘——假人 UUID 是 owner+slot 派生的
 *   确定性 UUID，所以天生能对得上；存盘豁免只在挂起这一刻放开（平时照旧不落 .dat）。
 * ②multibody 自己的元信息（槽位 / 名字 / 饥饿上限 / 格数 / 周期 / 游标 / 启用前基值）
 *   写世界根 multibody-sessions.json。
 * 下次该玩家进世界 → 按 JSON 重建假人、从 .dat 读回状态 → 会话原样续上。
 *
 * 待复活槽（reviving）没有实体，1.8.4 起**只序列化、不物质化**（{@link RevivingSnapshot}，
 * 世界根 multibody-reviving.json）——它留在死亡那一刻，直到轮转轮到它。
 * 快照写盘失败才退回旧的「物质化」行为：宁可少一层体验，也不能丢份额。
 */
public final class MultibodyPersist {
    private static final Gson GSON = new Gson();
    private static final JsonObject SESSIONS = new JsonObject();
    private static Path file = null;
    private static boolean loaded = false;

    private MultibodyPersist() {}

    /** 是否存有该玩家的挂起会话 */
    public static boolean has(MinecraftServer server, UUID owner) {
        open(server);
        return SESSIONS.has(owner.toString());
    }

    /** 清掉挂起快照（enable / reset / 恢复成功后）——待复活槽快照一并作废 */
    public static void forget(MinecraftServer server, UUID owner) {
        open(server);
        if (SESSIONS.remove(owner.toString()) != null) {
            save();
        }
        RevivingSnapshot.drop(server, owner);
    }

    /**
     * 挂起会话：写 JSON + 让每个假人的 playerdata 落盘 + 移除实体。
     * **不合并份额**——真身自己的 .dat 此刻就带着它那份 cap，原样留着。
     */
    public static void suspend(MultibodySession session, MinecraftServer server) {
        UUID owner = session.self().getUUID();
        List<FakePlayerManager.FakeEntry> bodies = new ArrayList<>(session.fakes());
        // 待复活槽：优先「冻结」（只写快照，不叫成实体）。
        // 写盘失败才退回物质化——物质化的代价是离线期间它变成真实体、会挨打会掉岩浆，
        // 但至少份额不丢；两害相权取其轻。
        if (!RevivingSnapshot.write(server, owner, session.revivings())) {
            Multibody.LOGGER.warn("[multibody] suspend: reviving snapshot failed, falling back to materialize");
            for (RevivingBody rb : session.revivings()) {
                try {
                    bodies.add(FakePlayerManager.reviveBody(session.self(), rb, server));
                } catch (Throwable t) {
                    Multibody.LOGGER.warn("[multibody] suspend: materialize reviving slot {} failed (dropped)", rb.slot(), t);
                }
            }
        }
        JsonObject o = new JsonObject();
        o.addProperty("modeMin", session.mode().minTicks());
        o.addProperty("modeMax", session.mode().maxTicks());
        o.addProperty("cursor", session.cursor());
        o.addProperty("ticks", Math.max(1, session.ticksUntilSwitch()));
        o.addProperty("preMaxHealth", session.preMaxHealth());
        o.addProperty("preSpeed", session.preSpeed());
        o.addProperty("preBlockReach", session.preBlockReach());
        o.addProperty("preEntityReach", session.preEntityReach());
        o.addProperty("selfHunger", MultibodyHunger.capOf(owner));
        o.addProperty("selfCapacity", MultibodyCapacity.capOf(owner));
        // 四项属性基值必须自己存：原版 Player.readAdditionalSaveData 在 load 时会把
        // movement_speed 的 base **强制改回 abilities.walkingSpeed**（Player.java:633），
        // 于是 .dat 里存的速度回到存档也没用——这是 1.1.5 实测「速度被打回原版默认」的根因。
        putCaps(o, "self", session.self());
        // 属性池的启用前基值（mergeBack 的封顶依据）：各身体的当前值随 .dat 走，这份只有会话知道
        JsonObject splitBases = new JsonObject();
        for (var entry : session.preSplitBases().entrySet()) {
            splitBases.addProperty(entry.getKey(), entry.getValue());
        }
        if (!splitBases.isEmpty()) {
            o.add("splitBases", splitBases);
        }
        // 会话自己的配置快照（1.8.13）：属性池名单 + 四项保底值。
        // 存了它，config 之后怎么改都不影响这个会话；不存就只能按 config 重新猜。
        JsonArray splitNames = new JsonArray();
        for (String name : session.splitAttrNamesInUse()) {
            splitNames.add(name);
        }
        o.add("splitAttrs", splitNames);
        double[] fl = session.floorsInUse();
        o.addProperty("floorMaxHealth", fl[0]);
        o.addProperty("floorSpeed", fl[1]);
        o.addProperty("floorBlockReach", fl[2]);
        o.addProperty("floorEntityReach", fl[3]);
        JsonArray arr = new JsonArray();
        for (FakePlayerManager.FakeEntry e : bodies) {
            JsonObject b = new JsonObject();
            b.addProperty("slot", e.slot());
            b.addProperty("uuid", e.player().getUUID().toString());
            b.addProperty("name", e.player().getGameProfile().name());
            b.addProperty("hunger", MultibodyHunger.capOf(e.player()));
            b.addProperty("capacity", MultibodyCapacity.capOf(e.player()));
            putCaps(b, "", e.player());
            arr.add(b);
        }
        o.add("bodies", arr);
        SESSIONS.add(owner.toString(), o);
        save();
        // 元信息先落盘，再让实体退出：中途崩也留得下可恢复的记录
        for (FakePlayerManager.FakeEntry e : bodies) {
            try {
                FakePlayerManager.saveAndRemove(server, e);
            } catch (Throwable t) {
                Multibody.LOGGER.warn("[multibody] suspend: remove fake {} failed", e.player().getUUID(), t);
            }
        }
        Multibody.LOGGER.info("[multibody] session suspended: owner={} bodies={}", owner, bodies.size());
    }

    /** 进世界时恢复挂起会话；没快照 / 已在会话中则 no-op */
    public static boolean restore(ServerPlayer owner, MinecraftServer server) {
        UUID ownerId = owner.getUUID();
        open(server);
        JsonElement el = SESSIONS.get(ownerId.toString());
        if (el == null || !el.isJsonObject()) {
            // 会话快照没了却还剩待复活快照（reset 清一半 / 手改文件）：顺手清掉，别留幽灵
            RevivingSnapshot.drop(server, ownerId);
            return false;
        }
        if (MultibodySessions.has(ownerId)) {
            // 会话还活着（不该发生）：以活的为准，快照作废
            forget(server, ownerId);
            return false;
        }
        JsonObject o = el.getAsJsonObject();
        List<FakePlayerManager.FakeEntry> fakes = new ArrayList<>();
        JsonArray arr = o.getAsJsonArray("bodies");
        if (arr != null) {
            for (JsonElement be : arr) {
                JsonObject b = be.getAsJsonObject();
                try {
                    fakes.add(FakePlayerManager.restoreFromPlayerData(owner, server,
                        b.get("slot").getAsInt(),
                        UUID.fromString(b.get("uuid").getAsString()),
                        b.get("name").getAsString(),
                        b.get("hunger").getAsInt(),
                        b.get("capacity").getAsDouble(),
                        getD(b, "maxHealth", -1), getD(b, "speed", -1),
                        getD(b, "blockReach", -1), getD(b, "entityReach", -1)));
                } catch (Throwable t) {
                    Multibody.LOGGER.error("[multibody] restore: rebuild fake failed", t);
                }
            }
        }
        // 真身自己那份 cap 注册表也丢了（运行时表），从快照补回
        MultibodyHunger.set(ownerId, o.get("selfHunger").getAsInt());
        MultibodyCapacity.set(ownerId, o.get("selfCapacity").getAsDouble());
        // 待复活槽：1.8.4 起是冻结快照（没有实体、不占 playerdata）；
        // 1.8.3 及以前它们被物质化成了 .dat，所以旧档这里读到空列表也完全正常。
        List<RevivingBody> frozen = RevivingSnapshot.read(server, ownerId);
        if (fakes.isEmpty() && frozen.isEmpty()) {
            // .dat 全丢（被 reset 清过 / 存盘失败）：如实告知，别造一个 1 身会话出来
            forget(server, ownerId);
            owner.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                "⚠ 多身会话恢复失败（分身存档已丢失），属性按当前值保留——/multibody reset 可回到原版默认"));
            return false;
        }
        SwitchMode mode = new SwitchMode(o.get("modeMin").getAsInt(), o.get("modeMax").getAsInt());
        java.util.Map<String, Double> splitBases = new java.util.LinkedHashMap<>();
        JsonElement sb = o.get("splitBases");
        if (sb != null && sb.isJsonObject()) {
            for (var entry : sb.getAsJsonObject().entrySet()) {
                try {
                    splitBases.put(entry.getKey(), entry.getValue().getAsDouble());
                } catch (Exception ignored) {
                    Multibody.LOGGER.warn("[multibody] restore: bad splitBases entry {}", entry.getKey());
                }
            }
        }
        // 会话配置快照（1.8.13）：老快照没有这两个字段 → 传 null，让会话保留构造器按当前 config 抄的那份
        List<String> splitAttrs = null;
        JsonElement sa = o.get("splitAttrs");
        if (sa != null && sa.isJsonArray()) {
            splitAttrs = new ArrayList<>();
            for (JsonElement e : sa.getAsJsonArray()) {
                try {
                    splitAttrs.add(e.getAsString());
                } catch (Exception ignored) {
                    Multibody.LOGGER.warn("[multibody] restore: bad splitAttrs entry");
                }
            }
        }
        double[] floors = null;
        if (o.has("floorMaxHealth") && o.has("floorSpeed")
            && o.has("floorBlockReach") && o.has("floorEntityReach")) {
            floors = new double[]{
                o.get("floorMaxHealth").getAsDouble(), o.get("floorSpeed").getAsDouble(),
                o.get("floorBlockReach").getAsDouble(), o.get("floorEntityReach").getAsDouble()};
        }
        MultibodySession session = MultibodySession.restored(owner, fakes, mode,
            o.get("preMaxHealth").getAsDouble(), o.get("preSpeed").getAsDouble(),
            o.get("preBlockReach").getAsDouble(), o.get("preEntityReach").getAsDouble(),
            o.get("cursor").getAsInt(), o.get("ticks").getAsInt(), splitBases,
            splitAttrs, floors, frozen);
        // 会话级开关不在快照里（settings 已经存了）——恢复时必须读回来，
        // 否则 session 用默认值，下一次挂起就把玩家选的 off 覆盖掉。
        // 从未改过的项落到 config 的出厂默认（1.3.0 的教训：读漏字段会静默覆盖玩家选择）。
        var cfg = dev.lx.multibody.MultibodyConfig.get();
        session.setRevive(MultibodySettings.loadReviveOrDefault(server, ownerId, cfg.reviveDefault()));
        session.setDamagePull(MultibodySettings.loadDamagePullOrDefault(server, ownerId, cfg.damagePull()));
        // config 的 split_attributes 可能在挂起期间被改过（或快照来自没有 splitBases 的旧版本）：
        // 不补这一步，池里的属性就不参与均分，玩家看到的是满值（1.6.0 实测「一开始攻击力溢出」）。
        session.reconcileSplitPool();
        MultibodySessions.create(session);
        forget(server, ownerId);
        // 真身自己那份属性基值：原版 load 已把速度打回 0.1，这里按快照补回（其余三项无害重写）
        applyCaps(owner, getD(o, "selfMaxHealth", -1), getD(o, "selfSpeed", -1),
            getD(o, "selfBlockReach", -1), getD(o, "selfEntityReach", -1));
        MultibodyCapacity.enforce(owner);
        for (FakePlayerManager.FakeEntry e : fakes) {
            MultibodyCapacity.enforce(e.player());
        }
        owner.sendSystemMessage(net.minecraft.network.chat.Component.literal(
            "✦ 多身会话已恢复：" + (fakes.size() + frozen.size() + 1) + " 具身体（存活 " + (fakes.size() + 1)
                + (frozen.isEmpty() ? "" : " / 待复活 " + frozen.size() + "，轮到它才在存档点归来")
                + "），周期 " + mode.describe()));
        Multibody.LOGGER.info("[multibody] session restored: owner={} bodies={} frozen={}",
            ownerId, fakes.size() + 1, frozen.size());
        return true;
    }

    /** 把四项属性基值写进 JSON（prefix 为空 = 假人条目；"self" = 真身） */
    private static void putCaps(JsonObject o, String prefix, ServerPlayer body) {
        String p = prefix.isEmpty() ? "" : prefix;
        o.addProperty(p + (p.isEmpty() ? "maxHealth" : "MaxHealth"), attr(body, Attributes.MAX_HEALTH));
        o.addProperty(p + (p.isEmpty() ? "speed" : "Speed"), attr(body, Attributes.MOVEMENT_SPEED));
        o.addProperty(p + (p.isEmpty() ? "blockReach" : "BlockReach"), attr(body, Attributes.BLOCK_INTERACTION_RANGE));
        o.addProperty(p + (p.isEmpty() ? "entityReach" : "EntityReach"), attr(body, Attributes.ENTITY_INTERACTION_RANGE));
    }

    private static double attr(ServerPlayer body, Holder<Attribute> attribute) {
        var instance = body.getAttribute(attribute);
        return instance == null ? 0 : instance.getBaseValue();
    }

    /** 读 double，缺字段（1.1.5 写的旧快照）返回 fallback */
    private static double getD(JsonObject o, String key, double fallback) {
        JsonElement el = o.get(key);
        return el == null || el.isJsonNull() ? fallback : el.getAsDouble();
    }

    /** 按快照重写四项属性基值；<0 表示快照里没有（旧格式），跳过 */
    public static void applyCaps(ServerPlayer body, double maxHealth, double speed,
                          double blockReach, double entityReach) {
        if (maxHealth >= 0) {
            MultibodySession.setAttrBase(body, Attributes.MAX_HEALTH, maxHealth);
        }
        if (speed >= 0) {
            MultibodySession.setAttrBase(body, Attributes.MOVEMENT_SPEED, speed);
        }
        if (blockReach >= 0) {
            MultibodySession.setAttrBase(body, Attributes.BLOCK_INTERACTION_RANGE, blockReach);
        }
        if (entityReach >= 0) {
            MultibodySession.setAttrBase(body, Attributes.ENTITY_INTERACTION_RANGE, entityReach);
        }
        body.setHealth(Math.min(body.getHealth(), body.getMaxHealth()));
    }

    /** 换世界（新 server 实例）清缓存 */
    public static void reset() {
        SESSIONS.entrySet().clear();
        file = null;
        loaded = false;
    }

    private static void open(MinecraftServer server) {
        if (file == null) {
            file = server.getWorldPath(LevelResource.ROOT).resolve("multibody-sessions.json");
        }
        loadIfPresent();
    }

    private static void loadIfPresent() {
        if (loaded) {
            return;
        }
        loaded = true;
        try {
            if (!Files.exists(file)) {
                return;
            }
            JsonObject root = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), JsonObject.class);
            if (root == null) {
                return;
            }
            for (var e : root.entrySet()) {
                SESSIONS.add(e.getKey(), e.getValue());
            }
        } catch (Exception ex) {
            Multibody.LOGGER.warn("[multibody] sessions load failed", ex);
        }
    }

    private static void save() {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(SESSIONS), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            Multibody.LOGGER.warn("[multibody] sessions save failed", ex);
        }
    }
}
