package dev.lx.multibody;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * mod 级配置（config/multibody.json，随游戏目录走，与世界无关）：
 * 只承载「出厂默认值的旋钮」——per-player 的选择仍在世界根 multibody-settings.json，
 * 这里是它们没被玩家改过时的初值。解析失败 / 缺键 → 该项用内置默认值，绝不抛到玩法层。
 *
 * <p>载入时机：懒加载 + {@link #reload()}（SERVER_STARTING 重读）——单机改完配置
 * 重进世界即生效，不必重启游戏。首次运行会写出一份模板方便改。
 *
 * <p>DESIGN §8 的 12 个配置项里，本类现接 8 组；split_attributes /
 * idle_hunger / show_in_tab / warn_phantom 等各自的功能实装时再接（键名沿用 DESIGN）。
 */
public final class MultibodyConfig {
    private static final Gson GSON = new Gson();
    private static final Gson PERSIST = new GsonBuilder().setPrettyPrinting().create();

    private int defaultIntervalSec = 15;
    private int warnSeconds = 3;
    private boolean damagePull = true;
    private int damagePullSuppressSec = 4;
    private boolean reviveDefault = true;
    private int essenceDespawnSec = 300;
    private boolean randomOrder = false;
    private double floorMaxHealth = 1.0;
    private double floorSpeed = 0.03;
    private double floorBlockReach = 1.5;
    private double floorEntityReach = 1.0;

    private static MultibodyConfig INSTANCE = null;

    private MultibodyConfig() {}

    public static MultibodyConfig get() {
        if (INSTANCE == null) {
            INSTANCE = new MultibodyConfig();
            INSTANCE.load();
        }
        return INSTANCE;
    }

    /** SERVER_STARTING：进世界立即读盘 / 写模板（懒到第一个旋钮被读才落盘，用户会以为没生效） */
    public static void reload() {
        INSTANCE = null;
        get();
    }

    private void load() {
        Path file = FabricLoader.getInstance().getConfigDir().resolve("multibody.json");
        try {
            if (Files.exists(file)) {
                JsonObject root = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), JsonObject.class);
                if (root != null) {
                    defaultIntervalSec = readInt(root, "default_interval", defaultIntervalSec, 1, 600);
                    warnSeconds = readInt(root, "warn_seconds", warnSeconds, 0, 60);
                    damagePull = readBool(root, "damage_pull", damagePull);
                    damagePullSuppressSec = readInt(root, "damage_pull_suppress_sec", damagePullSuppressSec, 0, 60);
                    reviveDefault = readBool(root, "revive_default", reviveDefault);
                    essenceDespawnSec = readInt(root, "essence_despawn_sec", essenceDespawnSec, 0, 3600);
                    randomOrder = readBool(root, "random_order", randomOrder);
                    JsonObject floors = root.getAsJsonObject("attribute_floors");
                    if (floors != null) {
                        floorMaxHealth = readDouble(floors, "max_health", floorMaxHealth, 0.5, 20.0);
                        floorSpeed = readDouble(floors, "speed", floorSpeed, 0.005, 0.10);
                        floorBlockReach = readDouble(floors, "block_reach", floorBlockReach, 0.5, 4.5);
                        floorEntityReach = readDouble(floors, "entity_reach", floorEntityReach, 0.5, 3.0);
                    }
                }
            } else {
                writeTemplate(file);
            }
        } catch (Exception ex) {
            Multibody.LOGGER.warn("[multibody] config load failed, using defaults", ex);
        }
        Multibody.LOGGER.info("[multibody] config: interval={}s warn={}s damagePull={} suppress={}s revive={} essenceDespawn={}s",
            defaultIntervalSec, warnSeconds, damagePull, damagePullSuppressSec, reviveDefault, essenceDespawnSec);
    }

    private static void writeTemplate(Path file) {
        try {
            JsonObject root = new JsonObject();
            root.addProperty("default_interval", 15);
            root.addProperty("warn_seconds", 3);
            root.addProperty("damage_pull", true);
            root.addProperty("damage_pull_suppress_sec", 4);
            root.addProperty("revive_default", true);
            root.addProperty("essence_despawn_sec", 300);
            root.addProperty("random_order", false);
            JsonObject floors = new JsonObject();
            floors.addProperty("max_health", 1.0);
            floors.addProperty("speed", 0.03);
            floors.addProperty("block_reach", 1.5);
            floors.addProperty("entity_reach", 1.0);
            root.add("attribute_floors", floors);
            Files.createDirectories(file.getParent());
            Files.writeString(file, PERSIST.toJson(root), StandardCharsets.UTF_8);
            Multibody.LOGGER.info("[multibody] config template written: {}", file);
        } catch (Exception ex) {
            Multibody.LOGGER.warn("[multibody] config template write failed", ex);
        }
    }

    private static int readInt(JsonObject root, String key, int def, int min, int max) {
        try {
            return root.has(key) ? Math.clamp(root.get(key).getAsInt(), min, max) : def;
        } catch (Exception e) {
            Multibody.LOGGER.warn("[multibody] config key {} unreadable, using {}", key, def);
            return def;
        }
    }

    private static double readDouble(JsonObject root, String key, double def, double min, double max) {
        try {
            return root.has(key) ? Math.clamp(root.get(key).getAsDouble(), min, max) : def;
        } catch (Exception e) {
            Multibody.LOGGER.warn("[multibody] config key {} unreadable, using {}", key, def);
            return def;
        }
    }

    private static boolean readBool(JsonObject root, String key, boolean def) {
        try {
            return root.has(key) ? root.get(key).getAsBoolean() : def;
        } catch (Exception e) {
            Multibody.LOGGER.warn("[multibody] config key {} unreadable, using {}", key, def);
            return def;
        }
    }

    /** 无会话 / 从未改过周期时的默认切换周期（秒） */
    public int defaultIntervalSec() { return defaultIntervalSec; }

    /** 切换预警窗口（秒，0 = 不预警） */
    public int warnSeconds() { return warnSeconds; }

    /** 从未改过救场开关时的默认值 */
    public boolean damagePull() { return damagePull; }

    /** 受伤救场的每具触发抑制（秒） */
    public int damagePullSuppressSec() { return damagePullSuppressSec; }

    /** 从未改过死亡路线时的默认值 */
    public boolean reviveDefault() { return reviveDefault; }

    /** 属性残渣消失时间（秒；0 = 永不消失） */
    public int essenceDespawnSec() { return essenceDespawnSec; }

    /** 切换顺序：true = 每次随机挑下一具（排除当前，重复即空切）；false = 固定轮转 */
    public boolean randomOrder() { return randomOrder; }

    /** 高 x 均分的保底表（DESIGN §3 attribute_floors，防软锁） */
    public double floorMaxHealth() { return floorMaxHealth; }
    public double floorSpeed() { return floorSpeed; }
    public double floorBlockReach() { return floorBlockReach; }
    public double floorEntityReach() { return floorEntityReach; }
}
