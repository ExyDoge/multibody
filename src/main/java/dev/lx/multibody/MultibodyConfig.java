package dev.lx.multibody;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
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
 * <p>载入时机：懒加载 + {@link #reload()}（SERVER_STARTING 重读并**当场落盘**）——
 * 单机改完配置重进世界即生效，不必重启游戏。
 *
 * <p>**缺键合并回写**：载入后把「内置默认 + 用户已设值」的合并结果写回文件——
 * 新版本新增的键会自动出现在已有 config 里（1.5.1 教训：模板只在文件不存在时写，
 * 老用户永远看不到新键，手动加还容易加错层级）。用户多写的未知顶层键原样保留；
 * attribute_floors 只认 4 个已知键，错位进来的顶层键迁移出去（1.5.0 用户实测踩过）。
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
    // —— 边界开关（待办 8）——
    /** 闲置分身是否照常消耗饥饿（false = 不饿，始终保持满饥饿） */
    private boolean idleHunger = true;
    /** 假人是否留在 tab 列表（false = 从 tab 摘除；皮肤需要 PlayerInfo，摘了只剩默认皮肤） */
    private boolean showInTab = true;
    /** 假人失眠是否照常累积并招幻翼（false = 每次检查把失眠清零） */
    private boolean warnPhantom = true;
    /** 主人睡觉时「假人视作已睡」：跳过夜晚直接天亮（无分身时仍走原版） */
    private boolean sleepSkipNight = true;
    /** 可选属性池（DESIGN §3）：额外参与均分的属性名，空 = 只分四项基础属性 */
    private final java.util.List<String> splitAttributes = new java.util.ArrayList<>();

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
        JsonObject user = null;
        try {
            if (Files.exists(file)) {
                user = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), JsonObject.class);
            }
        } catch (Exception ex) {
            Multibody.LOGGER.warn("[multibody] config load failed, using defaults", ex);
            user = null;
        }
        if (user != null) {
            applyValues(user);
        }
        try {
            JsonObject merged = snapshot();
            // 用户多写的未知顶层键原样保留（别吃掉手动实验的键）；floors 由 snapshot 重建
            if (user != null) {
                for (String key : user.keySet()) {
                    if (!merged.has(key)) {
                        merged.add(key, user.get(key));
                    }
                }
            }
            if (user == null || !merged.equals(user)) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, PERSIST.toJson(merged), StandardCharsets.UTF_8);
                Multibody.LOGGER.info("[multibody] config {}",
                    user == null ? "template written" : "merged missing keys: " + file);
            }
        } catch (Exception ex) {
            Multibody.LOGGER.warn("[multibody] config write failed", ex);
        }
        Multibody.LOGGER.info("[multibody] config: interval={}s warn={}s damagePull={} suppress={}s revive={} essenceDespawn={}s randomOrder={} idleHunger={} showInTab={} warnPhantom={} sleepSkipNight={} splitAttributes={}",
            defaultIntervalSec, warnSeconds, damagePull, damagePullSuppressSec, reviveDefault, essenceDespawnSec, randomOrder,
            idleHunger, showInTab, warnPhantom, sleepSkipNight, splitAttributes);
    }

    /** 从文件解析（缺键/坏键回默认并 warn；错位进 attribute_floors 的顶层键迁移出去） */
    private void applyValues(JsonObject root) {
        defaultIntervalSec = readInt(root, "default_interval", defaultIntervalSec, 1, 600);
        warnSeconds = readInt(root, "warn_seconds", warnSeconds, 0, 60);
        damagePull = readBool(root, "damage_pull", damagePull);
        damagePullSuppressSec = readInt(root, "damage_pull_suppress_sec", damagePullSuppressSec, 0, 60);
        reviveDefault = readBool(root, "revive_default", reviveDefault);
        essenceDespawnSec = readInt(root, "essence_despawn_sec", essenceDespawnSec, 0, 3600);
        randomOrder = readBool(root, "random_order", randomOrder);
        idleHunger = readBool(root, "idle_hunger", idleHunger);
        showInTab = readBool(root, "show_in_tab", showInTab);
        warnPhantom = readBool(root, "warn_phantom", warnPhantom);
        sleepSkipNight = readBool(root, "sleep_skip_night", sleepSkipNight);
        splitAttributes.clear();
        JsonElement split = root.get("split_attributes");
        if (split != null && split.isJsonArray()) {
            for (JsonElement el : split.getAsJsonArray()) {
                try {
                    String name = el.getAsString().trim();
                    if (!name.isEmpty() && !splitAttributes.contains(name)) {
                        splitAttributes.add(name);
                    }
                } catch (Exception e) {
                    Multibody.LOGGER.warn("[multibody] split_attributes 里有非字符串项，已忽略");
                }
            }
        }
        JsonObject floors = root.getAsJsonObject("attribute_floors");
        if (floors != null) {
            floorMaxHealth = readDouble(floors, "max_health", floorMaxHealth, 0.5, 20.0);
            floorSpeed = readDouble(floors, "speed", floorSpeed, 0.005, 0.10);
            floorBlockReach = readDouble(floors, "block_reach", floorBlockReach, 0.5, 4.5);
            floorEntityReach = readDouble(floors, "entity_reach", floorEntityReach, 0.5, 3.0);
            // 1.5.0 没自动补键时，用户把 random_order 写进了 floors——迁移到顶层
            if (!root.has("random_order") && floors.has("random_order")) {
                randomOrder = readBool(floors, "random_order", randomOrder);
            }
        }
    }

    /** 按当前生效值构造完整 config（回写后文件永远反映实际行为） */
    private JsonObject snapshot() {
        JsonObject root = new JsonObject();
        root.addProperty("default_interval", defaultIntervalSec);
        root.addProperty("warn_seconds", warnSeconds);
        root.addProperty("damage_pull", damagePull);
        root.addProperty("damage_pull_suppress_sec", damagePullSuppressSec);
        root.addProperty("revive_default", reviveDefault);
        root.addProperty("essence_despawn_sec", essenceDespawnSec);
        root.addProperty("random_order", randomOrder);
        root.addProperty("idle_hunger", idleHunger);
        root.addProperty("show_in_tab", showInTab);
        root.addProperty("warn_phantom", warnPhantom);
        root.addProperty("sleep_skip_night", sleepSkipNight);
        JsonArray split = new JsonArray();
        for (String name : splitAttributes) {
            split.add(name);
        }
        root.add("split_attributes", split);
        JsonObject floors = new JsonObject();
        floors.addProperty("max_health", floorMaxHealth);
        floors.addProperty("speed", floorSpeed);
        floors.addProperty("block_reach", floorBlockReach);
        floors.addProperty("entity_reach", floorEntityReach);
        root.add("attribute_floors", floors);
        return root;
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

    /** 闲置分身是否照常饿（false = 恒满饥饿） */
    public boolean idleHunger() { return idleHunger; }

    /** 假人是否留在 tab 列表 */
    public boolean showInTab() { return showInTab; }

    /** 假人是否照常累积失眠、招幻翼 */
    public boolean warnPhantom() { return warnPhantom; }

    /** 主人睡觉时视假人为已睡、直接跳过夜晚 */
    public boolean sleepSkipNight() { return sleepSkipNight; }

    /** 可选属性池（DESIGN §3 split_attributes）：额外参与均分的属性名 */
    public java.util.List<String> splitAttributes() { return java.util.List.copyOf(splitAttributes); }

    /** 高 x 均分的保底表（DESIGN §3 attribute_floors，防软锁） */
    public double floorMaxHealth() { return floorMaxHealth; }
    public double floorSpeed() { return floorSpeed; }
    public double floorBlockReach() { return floorBlockReach; }
    public double floorEntityReach() { return floorEntityReach; }

    // ------------------------------------------------------------------
    // 就地修改 + 落盘（1.9.0 面板「玩法 / 高级」页用）
    //
    // 为什么放这里而不是散在命令里：这些键是**全局**的（写 config/multibody.json），
    // 面板按钮与命令必须走同一条写入路径，否则「面板改了但命令读的是旧值」这类漂移迟早出现。
    // 每个 setter 都 clamp 到与解析时同一区间——越界值不许经由 UI 进文件。
    // ------------------------------------------------------------------

    /** 改一个整型键：按 {@link #LOAD_RANGES} 的区间 clamp，写入内存并落盘。返回实际生效值 */
    public int setInt(String key, int value) {
        int[] range = LOAD_RANGES.get(key);
        int v = range == null ? value : Math.clamp(value, range[0], range[1]);
        switch (key) {
            case "default_interval" -> defaultIntervalSec = v;
            case "warn_seconds" -> warnSeconds = v;
            case "damage_pull_suppress_sec" -> damagePullSuppressSec = v;
            case "essence_despawn_sec" -> essenceDespawnSec = v;
            default -> {
                Multibody.LOGGER.warn("[multibody] config: unknown int key {}", key);
                return v;
            }
        }
        persist();
        return v;
    }

    /** 改一个布尔键：写入内存并落盘。返回实际生效值 */
    public boolean setBool(String key, boolean value) {
        switch (key) {
            case "damage_pull" -> damagePull = value;
            case "revive_default" -> reviveDefault = value;
            case "random_order" -> randomOrder = value;
            case "idle_hunger" -> idleHunger = value;
            case "show_in_tab" -> showInTab = value;
            case "warn_phantom" -> warnPhantom = value;
            case "sleep_skip_night" -> sleepSkipNight = value;
            default -> {
                Multibody.LOGGER.warn("[multibody] config: unknown bool key {}", key);
                return value;
            }
        }
        persist();
        return value;
    }

    /** 改一个浮点键（保底值）：按 {@link #FLOOR_RANGES} clamp，写入并落盘 */
    public double setDouble(String key, double value) {
        double[] range = FLOOR_RANGES.get(key);
        double v = range == null ? value : Math.clamp(value, range[0], range[1]);
        switch (key) {
            case "max_health" -> floorMaxHealth = v;
            case "speed" -> floorSpeed = v;
            case "block_reach" -> floorBlockReach = v;
            case "entity_reach" -> floorEntityReach = v;
            default -> {
                Multibody.LOGGER.warn("[multibody] config: unknown double key {}", key);
                return v;
            }
        }
        persist();
        return v;
    }

    /** 改一个字符串列表键（目前只有 split_attributes），写入并落盘 */
    public void setList(String key, java.util.List<String> values) {
        if (!"split_attributes".equals(key)) {
            Multibody.LOGGER.warn("[multibody] config: unknown list key {}", key);
            return;
        }
        splitAttributes.clear();
        for (String s : values) {
            String t = s == null ? "" : s.trim();
            if (!t.isEmpty() && !splitAttributes.contains(t)) {
                splitAttributes.add(t);
            }
        }
        persist();
    }

    /** 保底键的合法区间（与 applyValues 里的读取区间**必须一致**） */
    private static final java.util.Map<String, double[]> FLOOR_RANGES = java.util.Map.of(
        "max_health", new double[]{0.5, 20.0},
        "speed", new double[]{0.005, 0.10},
        "block_reach", new double[]{0.5, 4.5},
        "entity_reach", new double[]{0.5, 3.0});

    /** 整型键的合法区间（解析与写入共用同一张表，**不许两边各写一份**） */
    private static final java.util.Map<String, int[]> LOAD_RANGES = java.util.Map.of(
        "default_interval", new int[]{1, 600},
        "warn_seconds", new int[]{0, 60},
        "damage_pull_suppress_sec", new int[]{0, 60},
        "essence_despawn_sec", new int[]{0, 3600});

    /** 把当前内存值写回文件（保留用户手写的未知顶层键） */
    private void persist() {
        Path file = FabricLoader.getInstance().getConfigDir().resolve("multibody.json");
        try {
            JsonObject merged = snapshot();
            JsonObject user = null;
            try {
                if (Files.exists(file)) {
                    user = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), JsonObject.class);
                }
            } catch (Exception ignored) {
                // 文件坏了：直接用内存值覆盖，至少不会把设置丢在内存里
            }
            if (user != null) {
                for (String k : user.keySet()) {
                    if (!merged.has(k)) {
                        merged.add(k, user.get(k));
                    }
                }
            }
            Files.createDirectories(file.getParent());
            Files.writeString(file, PERSIST.toJson(merged), StandardCharsets.UTF_8);
            Multibody.LOGGER.info("[multibody] config saved by UI: {}", file.getFileName());
        } catch (Exception ex) {
            Multibody.LOGGER.warn("[multibody] config write failed", ex);
        }
    }
}
