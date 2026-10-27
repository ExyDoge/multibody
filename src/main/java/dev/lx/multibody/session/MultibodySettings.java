package dev.lx.multibody.session;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lx.multibody.Multibody;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 每世界、每玩家设置持久化（世界根目录 multibody-settings.json）：
 * intervals（切换周期）+ hunger（饥饿上限）。
 * 26.3 的 SavedData 体系换了序列化形态（ValueInput/ValueOutput），这里直接手写 JSON——
 * 仅服务器线程读写、调用量极小。旧格式（纯 intervals 平铺）自动迁移。
 */
public final class MultibodySettings {
    private static final Gson GSON = new Gson();
    /** owner UUID -> [minTicks, maxTicks] */
    private static final Map<UUID, int[]> INTERVALS = new HashMap<>();
    /** owner UUID -> 饥饿上限（整点） */
    private static final Map<UUID, Integer> HUNGER = new HashMap<>();
    /** owner UUID -> 背包主栏容量（double） */
    private static final Map<UUID, Double> CAPACITY = new HashMap<>();
    private static Path file = null;
    private static boolean loaded = false;

    private MultibodySettings() {}

    /** enable 时取回上次保存的周期；从未改过则用默认值 */
    public static SwitchMode loadOrDefault(MinecraftServer server, UUID owner, SwitchMode fallback) {
        open(server);
        int[] v = INTERVALS.get(owner);
        return v == null ? fallback : new SwitchMode(v[0], v[1]);
    }

    public static void putInterval(MinecraftServer server, UUID owner, SwitchMode mode) {
        open(server);
        INTERVALS.put(owner, new int[]{mode.minTicks(), mode.maxTicks()});
        save();
    }

    public static int loadHungerCap(MinecraftServer server, UUID owner) {
        open(server);
        return HUNGER.getOrDefault(owner, 20);
    }

    public static void putHungerCap(MinecraftServer server, UUID owner, int cap) {
        open(server);
        if (cap >= 20) {
            HUNGER.remove(owner);
        } else {
            HUNGER.put(owner, cap);
        }
        save();
    }

    public static double loadCapacity(MinecraftServer server, UUID owner) {
        open(server);
        return CAPACITY.getOrDefault(owner, 36.0);
    }

    public static void putCapacity(MinecraftServer server, UUID owner, double capacity) {
        open(server);
        if (capacity >= 36.0) {
            CAPACITY.remove(owner);
        } else {
            CAPACITY.put(owner, capacity);
        }
        save();
    }

    /** 换世界（单机新开一局 = 新 server 实例）时清缓存 */
    public static void reset() {
        INTERVALS.clear();
        HUNGER.clear();
        CAPACITY.clear();
        file = null;
        loaded = false;
    }

    private static void open(MinecraftServer server) {
        if (file == null) {
            file = server.getWorldPath(LevelResource.ROOT).resolve("multibody-settings.json");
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
            JsonObject intervals = root.getAsJsonObject("intervals");
            if (intervals != null) {
                for (Map.Entry<String, JsonElement> e : intervals.entrySet()) {
                    com.google.gson.JsonArray arr = e.getValue().getAsJsonArray();
                    INTERVALS.put(UUID.fromString(e.getKey()), new int[]{arr.get(0).getAsInt(), arr.get(1).getAsInt()});
                }
                JsonObject hunger = root.getAsJsonObject("hunger");
                if (hunger != null) {
                    for (Map.Entry<String, JsonElement> e : hunger.entrySet()) {
                        HUNGER.put(UUID.fromString(e.getKey()), e.getValue().getAsInt());
                    }
                }
                JsonObject capacity = root.getAsJsonObject("capacity");
                if (capacity != null) {
                    for (Map.Entry<String, JsonElement> e : capacity.entrySet()) {
                        CAPACITY.put(UUID.fromString(e.getKey()), e.getValue().getAsDouble());
                    }
                }
            } else {
                // 旧格式：整个 root 就是 intervals 平铺
                for (Map.Entry<String, JsonElement> e : root.entrySet()) {
                    com.google.gson.JsonArray arr = e.getValue().getAsJsonArray();
                    INTERVALS.put(UUID.fromString(e.getKey()), new int[]{arr.get(0).getAsInt(), arr.get(1).getAsInt()});
                }
            }
        } catch (Exception ex) {
            Multibody.LOGGER.warn("[multibody] settings load failed, using defaults", ex);
        }
    }

    private static void save() {
        try {
            JsonObject root = new JsonObject();
            JsonObject intervals = new JsonObject();
            for (Map.Entry<UUID, int[]> e : INTERVALS.entrySet()) {
                intervals.add(e.getKey().toString(), GSON.toJsonTree(e.getValue()));
            }
            root.add("intervals", intervals);
            JsonObject hunger = new JsonObject();
            for (Map.Entry<UUID, Integer> e : HUNGER.entrySet()) {
                hunger.addProperty(e.getKey().toString(), e.getValue());
            }
            root.add("hunger", hunger);
            JsonObject capacity = new JsonObject();
            for (Map.Entry<UUID, Double> e : CAPACITY.entrySet()) {
                capacity.addProperty(e.getKey().toString(), e.getValue());
            }
            root.add("capacity", capacity);
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(root), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            Multibody.LOGGER.warn("[multibody] settings save failed", ex);
        }
    }
}
