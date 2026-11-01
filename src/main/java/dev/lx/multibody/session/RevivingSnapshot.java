package dev.lx.multibody.session;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import dev.lx.multibody.Multibody;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * 待复活槽（{@link RevivingBody}）的落盘快照（DESIGN §9，1.8.4）。
 *
 * <p>为什么需要单独一份：待复活槽**没有实体**，它的全部状态只活在
 * {@code MultibodySession.reviving} 这个内存列表里。1.8.3 及以前，挂起时会先把它
 * **物质化**成一具假人再去存 playerdata——代价是「玩家离线的这段时间里，它其实已经
 * 在存档点复活成一个真实体了」，会挨打、会掉岩浆、会被怪磨。
 *
 * <p>现在改成：**只序列化，不物质化**。它留在死亡那一刻的状态里，直到轮转轮到它。
 * 存档位置与世界根 {@code multibody-sessions.json} 同级（{@code multibody-reviving.json}），
 * 两条挂起路径（下线 / 关服）共用同一个文件句柄语义。
 *
 * <p>顺序敏感：恢复时必须按 {@code slot} 升序还原——{@code switchToNext()} 用
 * {@code cursor} 做 {@code fakes + revivings} 的统一索引，顺序错一位就会切错身体。
 */
public final class RevivingSnapshot {
    private static final Gson GSON = new Gson();
    /** owner UUID → 该玩家的待复活槽数组 */
    private static final JsonObject ROOT = new JsonObject();
    /** 身体格数固定 41（主栏 36 + 盔甲 4 + 副手 1），与 swapPlayerState 对调的范围一致 */
    private static final int SLOTS = 41;
    private static Path file = null;
    private static boolean loaded = false;

    private RevivingSnapshot() {}

    /**
     * 写入该玩家的待复活槽快照。
     *
     * @return false = 写盘失败（调用方据此退回旧的「物质化」行为，宁可少一层体验也不能丢份额）
     */
    public static boolean write(MinecraftServer server, UUID owner, List<RevivingBody> frozen) {
        open(server);
        if (frozen == null || frozen.isEmpty()) {
            // 没有待复活槽：顺手清掉可能残留的旧条目；本来就没有就别去碰文件（少一次写盘噪音）
            if (ROOT.remove(owner.toString()) == null) {
                return true;
            }
            return save();
        }
        try {
            RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
            JsonArray arr = new JsonArray();
            int order = 0;
            for (RevivingBody rb : frozen) {
                arr.add(encode(ops, rb, order++));
            }
            ROOT.add(owner.toString(), arr);
        } catch (Throwable t) {
            Multibody.LOGGER.warn("[multibody] reviving snapshot: encode failed for {}", owner, t);
            return false;
        }
        return save();
    }

    /** 读回该玩家的待复活槽（无快照 / 文件损坏 → 空列表，不抛） */
    public static List<RevivingBody> read(MinecraftServer server, UUID owner) {
        open(server);
        List<RevivingBody> out = new ArrayList<>();
        JsonElement el = ROOT.get(owner.toString());
        if (el == null || !el.isJsonArray()) {
            return out;
        }
        RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
        List<JsonObject> entries = new ArrayList<>();
        for (JsonElement be : el.getAsJsonArray()) {
            if (be != null && be.isJsonObject()) {
                entries.add(be.getAsJsonObject());
            }
        }
        // 顺序 = **挂起时的列表顺序**（= 死亡先后），不是 slot 顺序：
        // switchToNext() 用 cursor 做「fakes + revivings」的统一索引，顺序变了就会切错身体。
        entries.sort(Comparator.comparingInt(o -> getI(o, "order")));
        for (JsonObject jo : entries) {
            try {
                out.add(decode(ops, jo));
            } catch (Throwable t) {
                Multibody.LOGGER.warn("[multibody] reviving snapshot: skip broken slot entry", t);
            }
        }
        return out;
    }

    /** 作废该玩家的待复活槽快照（恢复成功 / reset / enable 重新摊分后） */
    public static void drop(MinecraftServer server, UUID owner) {
        open(server);
        if (ROOT.remove(owner.toString()) != null) {
            save();
        }
    }

    /** 换世界（新 server 实例）清缓存 */
    public static void reset() {
        ROOT.entrySet().clear();
        file = null;
        loaded = false;
    }

    // ------------------------------------------------------------------

    private static JsonObject encode(RegistryOps<JsonElement> ops, RevivingBody rb, int order) {
        JsonObject o = new JsonObject();
        o.addProperty("order", order);
        o.addProperty("slot", rb.slot());
        o.addProperty("uuid", rb.uuid().toString());
        o.addProperty("name", rb.name());
        o.addProperty("selectedSlot", rb.selectedSlot());
        o.addProperty("xpLevel", rb.xpLevel());
        o.addProperty("xpProgress", rb.xpProgress());
        o.addProperty("xpTotal", rb.xpTotal());
        o.addProperty("maxHealth", rb.maxHealth());
        o.addProperty("speed", rb.speed());
        o.addProperty("blockReach", rb.blockReach());
        o.addProperty("entityReach", rb.entityReach());
        o.addProperty("hungerCap", rb.hungerCap());
        o.addProperty("capacity", rb.capacity());
        // 物品：稀疏存（只存非空格），下标自己带着——41 格里大部分是空的
        JsonArray items = new JsonArray();
        List<ItemStack> inv = rb.inventory();
        for (int i = 0; i < inv.size(); i++) {
            final int index = i;
            ItemStack stack = inv.get(i);
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            ItemStack.CODEC.encodeStart(ops, stack).result().ifPresent(el -> {
                JsonObject e = new JsonObject();
                e.addProperty("slot", index);
                e.add("stack", el);
                items.add(e);
            });
        }
        o.add("items", items);
        // 重生点：RespawnConfig 优先（床 / 重生锚 / 强制重生点全在里面），缺了用坐标兜底
        if (rb.respawnConfig() != null) {
            ServerPlayer.RespawnConfig.CODEC.encodeStart(ops, rb.respawnConfig()).result()
                .ifPresent(el -> o.add("respawn", el));
        }
        o.addProperty("respawnDim", rb.respawnDimension() == null
            ? Level.OVERWORLD.identifier().toString()
            : rb.respawnDimension().identifier().toString());
        BlockPos pos = rb.respawnPos();
        o.addProperty("respawnX", pos == null ? 0 : pos.getX());
        o.addProperty("respawnY", pos == null ? 0 : pos.getY());
        o.addProperty("respawnZ", pos == null ? 0 : pos.getZ());
        return o;
    }

    @SuppressWarnings("unchecked")
    private static RevivingBody decode(RegistryOps<JsonElement> ops, JsonObject o) {
        List<ItemStack> inv = new ArrayList<>(SLOTS);
        for (int i = 0; i < SLOTS; i++) {
            inv.add(ItemStack.EMPTY);
        }
        JsonElement itemsEl = o.get("items");
        if (itemsEl != null && itemsEl.isJsonArray()) {
            for (JsonElement ie : itemsEl.getAsJsonArray()) {
                JsonObject e = ie.getAsJsonObject();
                int idx = e.get("slot").getAsInt();
                if (idx < 0 || idx >= SLOTS || e.get("stack") == null) {
                    continue;
                }
                try {
                    ItemStack stack = ItemStack.CODEC.parse(ops, e.get("stack")).getOrThrow();
                    inv.set(idx, stack);
                } catch (Throwable t) {
                    Multibody.LOGGER.warn("[multibody] reviving snapshot: bad item at slot {}", idx, t);
                }
            }
        }
        ResourceKey<Level> dim = Level.OVERWORLD;
        JsonElement dimEl = o.get("respawnDim");
        if (dimEl != null && !dimEl.isJsonNull()) {
            Identifier id = Identifier.tryParse(dimEl.getAsString());
            if (id != null) {
                ResourceKey<Level> parsed = ResourceKey.create(Registries.DIMENSION, id);
                if (parsed != null) {
                    dim = parsed;
                }
            }
        }
        BlockPos pos = new BlockPos(getI(o, "respawnX"), getI(o, "respawnY"), getI(o, "respawnZ"));
        ServerPlayer.RespawnConfig rc = null;
        JsonElement rcEl = o.get("respawn");
        if (rcEl != null && !rcEl.isJsonNull()) {
            try {
                rc = ServerPlayer.RespawnConfig.CODEC.parse(ops, rcEl).getOrThrow();
            } catch (Throwable t) {
                Multibody.LOGGER.warn("[multibody] reviving snapshot: bad respawn config, falling back to coords", t);
            }
        }
        if (rc == null) {
            rc = new ServerPlayer.RespawnConfig(LevelData.RespawnData.of(dim, pos, 0f, 0f), false);
        }
        return new RevivingBody(
            getI(o, "slot"),
            UUID.fromString(o.get("uuid").getAsString()),
            o.get("name").getAsString(),
            inv,
            getI(o, "selectedSlot"),
            getI(o, "xpLevel"),
            (float) getD(o, "xpProgress"),
            getI(o, "xpTotal"),
            getD(o, "maxHealth"),
            getD(o, "speed"),
            getD(o, "blockReach"),
            getD(o, "entityReach"),
            getI(o, "hungerCap"),
            getD(o, "capacity"),
            dim, pos, rc);
    }

    private static int getI(JsonObject o, String key) {
        JsonElement el = o.get(key);
        return el == null || el.isJsonNull() ? 0 : el.getAsInt();
    }

    private static double getD(JsonObject o, String key) {
        JsonElement el = o.get(key);
        return el == null || el.isJsonNull() ? 0 : el.getAsDouble();
    }

    private static void open(MinecraftServer server) {
        if (file == null) {
            // 与世界根 multibody-sessions.json 同级：关服那条路径上世界目录仍然可写
            file = server.getWorldPath(LevelResource.ROOT).resolve("multibody-reviving.json");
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
                ROOT.add(e.getKey(), e.getValue());
            }
        } catch (Exception ex) {
            Multibody.LOGGER.warn("[multibody] reviving snapshot load failed", ex);
        }
    }

    private static boolean save() {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(ROOT), StandardCharsets.UTF_8);
            return true;
        } catch (Exception ex) {
            Multibody.LOGGER.warn("[multibody] reviving snapshot save failed", ex);
            return false;
        }
    }
}
