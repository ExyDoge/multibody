package dev.lx.multibody.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;

/**
 * 客户端 companion 的 payload（M4）。
 *
 * <p>看状态（服务端 → 客户端）+ 发动作（客户端 → 服务端）。服务端**每 tick 构造**一份快照，
 * 但只在**内容变化**时才真发（{@code record.equals} 逐字段比较）——空闲零流量、动起来才发。
 *
 * <p>1.8.0 起快照带上**调试所需的精确量**：每具身体的属性基值/容量、会话游标与剩余 tick、
 * 启用前的原始基值。它们本来就每 tick 在服务端可读，塞进同一份快照比另开通道简单；
 * 代价只是 record 变大几字节，而 dedup 让稳态流量不变。
 *
 * <p>⚠ 这两个类必须在**通用侧**（不在 client 包）——PayloadTypeRegistry 在
 * onInitialize 里注册，专用服务端也要能加载它们。
 */
public final class MultibodyNetworking {
    private MultibodyNetworking() {}

    /**
     * 一具身体在面板 / 调试 HUD 上的展示数据。
     *
     * <p>{@code food} 是**绝对饥饿值**（不是原版那种 /20 的比例值），{@code foodCap} 是这具
     * 身体自己的上限——面板要能直接显示「2/2」而不是「20/2」。
     */
    public record BodyView(int slot, String name, float health, float maxHealth,
                           int food, int foodCap, float speed, float blockReach, float entityReach,
                           float capacity, boolean reviving, boolean self) {
        static void write(FriendlyByteBuf buf, BodyView v) {
            buf.writeVarInt(v.slot);
            buf.writeUtf(v.name, 32);
            buf.writeFloat(v.health);
            buf.writeFloat(v.maxHealth);
            buf.writeVarInt(v.food);
            buf.writeVarInt(v.foodCap);
            buf.writeFloat(v.speed);
            buf.writeFloat(v.blockReach);
            buf.writeFloat(v.entityReach);
            buf.writeFloat(v.capacity);
            buf.writeBoolean(v.reviving);
            buf.writeBoolean(v.self);
        }

        static BodyView read(FriendlyByteBuf buf) {
            return new BodyView(buf.readVarInt(), buf.readUtf(32), buf.readFloat(), buf.readFloat(),
                buf.readVarInt(), buf.readVarInt(), buf.readFloat(), buf.readFloat(),
                buf.readFloat(), buf.readFloat(), buf.readBoolean(), buf.readBoolean());
        }
    }

    /**
     * 调试用会话细节（无会话时为 null）。
     *
     * <p>{@code pre*} = **启用前**真身的四项属性基值。这是均分的分母：想知道「1/8 份应该是多少」，
     * 拿它除份数就是答案；面板/调试 HUD 靠它判断当前值是不是被保底表抬过。
     */
    public record SessionDebug(int cursor, int ticksUntilSwitch,
                               float preMaxHealth, float preSpeed,
                               float preBlockReach, float preEntityReach,
                               int baseHunger, float baseCapacity) {
        static void write(FriendlyByteBuf buf, SessionDebug d) {
            buf.writeVarInt(d.cursor);
            buf.writeVarInt(d.ticksUntilSwitch);
            buf.writeFloat(d.preMaxHealth);
            buf.writeFloat(d.preSpeed);
            buf.writeFloat(d.preBlockReach);
            buf.writeFloat(d.preEntityReach);
            buf.writeVarInt(d.baseHunger);
            buf.writeFloat(d.baseCapacity);
        }

        static SessionDebug read(FriendlyByteBuf buf) {
            return new SessionDebug(buf.readVarInt(), buf.readVarInt(), buf.readFloat(),
                buf.readFloat(), buf.readFloat(), buf.readFloat(),
                buf.readVarInt(), buf.readFloat());
        }
    }

    /**
     * 全局旋钮（`config/multibody.json`）的当前值，面板「玩法 / 高级」页要用。
     *
     * <p>为什么不放在 {@link SessionConfig} 里：这些键**没有会话也能改**，而且改的是"所有世界通用"，
     * 与会话生命周期无关。两者混在一条通道里会让"没会话时面板显示什么"变得含糊。
     */
    public record GlobalView(boolean randomOrder, int warnSeconds, int damagePullSuppressSec,
                             int essenceDespawnSec, boolean idleHunger, boolean showInTab,
                             boolean warnPhantom, boolean sleepSkipNight) {
        static void write(FriendlyByteBuf buf, GlobalView g) {
            buf.writeBoolean(g.randomOrder);
            buf.writeVarInt(g.warnSeconds);
            buf.writeVarInt(g.damagePullSuppressSec);
            buf.writeVarInt(g.essenceDespawnSec);
            buf.writeBoolean(g.idleHunger);
            buf.writeBoolean(g.showInTab);
            buf.writeBoolean(g.warnPhantom);
            buf.writeBoolean(g.sleepSkipNight);
        }

        static GlobalView read(FriendlyByteBuf buf) {
            return new GlobalView(buf.readBoolean(), buf.readVarInt(), buf.readVarInt(),
                buf.readVarInt(), buf.readBoolean(), buf.readBoolean(),
                buf.readBoolean(), buf.readBoolean());
        }
    }

    /**
     * 会话自己的配置快照（1.8.13）：面板「高级」页显示的是**这个会话真正在用的**值，
     * 不是 config 文件里的值。null = 没有会话。
     */
    public record SessionConfig(List<String> splitAttrs, float floorMaxHealth, float floorSpeed,
                                float floorBlockReach, float floorEntityReach) {
        static void write(FriendlyByteBuf buf, SessionConfig c) {
            buf.writeVarInt(c.splitAttrs.size());
            for (String s : c.splitAttrs) {
                buf.writeUtf(s, 96);
            }
            buf.writeFloat(c.floorMaxHealth);
            buf.writeFloat(c.floorSpeed);
            buf.writeFloat(c.floorBlockReach);
            buf.writeFloat(c.floorEntityReach);
        }

        static SessionConfig read(FriendlyByteBuf buf) {
            int n = buf.readVarInt();
            List<String> attrs = new ArrayList<>(Math.min(n, 64));
            for (int i = 0; i < n && i < 64; i++) {
                attrs.add(buf.readUtf(96));
            }
            return new SessionConfig(attrs, buf.readFloat(), buf.readFloat(),
                buf.readFloat(), buf.readFloat());
        }
    }

    /** 服务端 → 客户端：一次完整状态快照 */
    public record StatePayload(boolean active, boolean revive, boolean damagePull,
                               String interval, int intervalMinSec, int intervalMaxSec,
                               int secondsUntilSwitch, SessionDebug debug,
                               SessionConfig sessionConfig, GlobalView global, List<BodyView> bodies)
        implements CustomPacketPayload {

        // ⚠ 不能用 CustomPacketPayload.createType("multibody:state")：那个方法把字符串当 **path**，
        // 走 Identifier.withDefaultNamespace 拼成 "minecraft:multibody:state" → 含非法字符直接炸
        // （1.7.0 首测 ExceptionInInitializerError）。必须自己拼带命名空间的 Identifier。
        public static final CustomPacketPayload.Type<StatePayload> TYPE = new CustomPacketPayload.Type<>(
            Identifier.fromNamespaceAndPath("multibody", "state"));

        public static final StreamCodec<FriendlyByteBuf, StatePayload> CODEC =
            CustomPacketPayload.codec(StatePayload::write, StatePayload::read);

        private void write(FriendlyByteBuf buf) {
            buf.writeBoolean(active);
            buf.writeBoolean(revive);
            buf.writeBoolean(damagePull);
            buf.writeUtf(interval, 64);
            buf.writeVarInt(intervalMinSec);
            buf.writeVarInt(intervalMaxSec);
            buf.writeVarInt(secondsUntilSwitch);
            buf.writeBoolean(debug != null);
            if (debug != null) {
                SessionDebug.write(buf, debug);
            }
            buf.writeBoolean(sessionConfig != null);
            if (sessionConfig != null) {
                SessionConfig.write(buf, sessionConfig);
            }
            GlobalView.write(buf, global);
            buf.writeVarInt(bodies.size());
            for (BodyView v : bodies) {
                BodyView.write(buf, v);
            }
        }

        private static StatePayload read(FriendlyByteBuf buf) {
            boolean active = buf.readBoolean();
            boolean revive = buf.readBoolean();
            boolean damagePull = buf.readBoolean();
            String interval = buf.readUtf(64);
            int intervalMin = buf.readVarInt();
            int intervalMax = buf.readVarInt();
            int seconds = buf.readVarInt();
            SessionDebug debug = buf.readBoolean() ? SessionDebug.read(buf) : null;
            SessionConfig sessionConfig = buf.readBoolean() ? SessionConfig.read(buf) : null;
            GlobalView global = GlobalView.read(buf);
            int n = buf.readVarInt();
            List<BodyView> bodies = new ArrayList<>(Math.min(n, 64));
            for (int i = 0; i < n && i < 64; i++) {
                bodies.add(BodyView.read(buf));
            }
            return new StatePayload(active, revive, damagePull, interval, intervalMin, intervalMax,
                seconds, debug, sessionConfig, global, bodies);
        }

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** 客户端 → 服务端：面板动作 */
    public record ActionPayload(int action, int arg) implements CustomPacketPayload {
        /** 只请求状态（打开面板 / 轮询） */
        public static final int ACTION_REFRESH = 0;
        /** 立即切到下一具 */
        public static final int ACTION_SWITCH = 1;
        /** 重新摊分为 arg 具（1 = 关闭） */
        public static final int ACTION_ENABLE = 2;
        /** 合并回收并关闭会话 */
        public static final int ACTION_DISABLE = 3;
        /** 翻转死亡路线（复活 ↔ 阵亡） */
        public static final int ACTION_TOGGLE_REVIVE = 4;
        /** 翻转受伤救场 */
        public static final int ACTION_TOGGLE_DAMAGE_PULL = 5;
        /** 设切换周期（秒）：arg = 秒；min 由服务端的 mode 语义决定 */
        public static final int ACTION_SET_INTERVAL = 6;
        /** 设切换顺序：arg = 1 随机 / 0 轮转 */
        public static final int ACTION_SET_ORDER = 7;
        /** 设一个**全局整型键**：arg 低 16 位存步进方向（0 = 读，非 0 = 改），统一走 SET_GLOBAL_INT */
        public static final int ACTION_STEP_GLOBAL_INT = 8;
        /** 设一个**全局布尔键**：arg = 键 id，值取反 */
        public static final int ACTION_TOGGLE_GLOBAL_BOOL = 9;
        /** 客户端上报本地状态（调试 HUD 开关）：arg = 1 开 / 0 关 */
        public static final int ACTION_REPORT_CLIENT_STATE = 10;
        /** 设定死亡路线：arg = 1 复活 / 0 阵亡（面板用；与 TOGGLE 区分，避免"面板发命令"这条路径） */
        public static final int ACTION_SET_REVIVE = 11;
        /** 设定受伤救场：arg = 1 开 / 0 关 */
        public static final int ACTION_SET_DAMAGE_PULL = 12;

        /** 可经 {@link #ACTION_STEP_GLOBAL_INT} 调整的整型键（id 与 {@link GlobalView} 字段一一对应） */
        public static final int GI_WARN_SECONDS = 0;
        public static final int GI_PULL_SUPPRESS = 1;
        public static final int GI_ESSENCE_DESPAWN = 2;

        /** 可经 {@link #ACTION_TOGGLE_GLOBAL_BOOL} 翻转的布尔键 */
        public static final int GB_RANDOM_ORDER = 0;
        public static final int GB_IDLE_HUNGER = 1;
        public static final int GB_SHOW_IN_TAB = 2;
        public static final int GB_WARN_PHANTOM = 3;
        public static final int GB_SLEEP_SKIP_NIGHT = 4;

        /** 整型键 id → config 键名（**唯一出处**，服务端写入与客户端展示都查这里） */
        public static String globalIntKey(int id) {
            return switch (id) {
                case GI_WARN_SECONDS -> "warn_seconds";
                case GI_PULL_SUPPRESS -> "damage_pull_suppress_sec";
                case GI_ESSENCE_DESPAWN -> "essence_despawn_sec";
                default -> null;
            };
        }

        /** 布尔键 id → config 键名 */
        public static String globalBoolKey(int id) {
            return switch (id) {
                case GB_RANDOM_ORDER -> "random_order";
                case GB_IDLE_HUNGER -> "idle_hunger";
                case GB_SHOW_IN_TAB -> "show_in_tab";
                case GB_WARN_PHANTOM -> "warn_phantom";
                case GB_SLEEP_SKIP_NIGHT -> "sleep_skip_night";
                default -> null;
            };
        }

        /** 整型键的步进量（秒）：预警 1、救场冷却 1、残渣 30 */
        public static int globalIntStep(int id) {
            return id == GI_ESSENCE_DESPAWN ? 30 : 1;
        }

        public static final CustomPacketPayload.Type<ActionPayload> TYPE = new CustomPacketPayload.Type<>(
            Identifier.fromNamespaceAndPath("multibody", "action"));

        public static final StreamCodec<FriendlyByteBuf, ActionPayload> CODEC =
            CustomPacketPayload.codec(
                (ActionPayload p, FriendlyByteBuf buf) -> {
                    buf.writeVarInt(p.action);
                    buf.writeVarInt(p.arg);
                },
                buf -> new ActionPayload(buf.readVarInt(), buf.readVarInt()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
