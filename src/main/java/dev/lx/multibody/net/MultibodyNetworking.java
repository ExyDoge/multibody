package dev.lx.multibody.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;

/**
 * 客户端 companion 的两个 payload（M4）。
 *
 * <p>为什么只有两个：控制面板要的东西就两样——**看状态**（服务端 → 客户端）和
 * **发动作**（客户端 → 服务端）。不搞每 tick 推送：面板打开时请求一次、每次动作后
 * 服务端回推一次，面板自己也按 1s 轮询，带宽与实现复杂度都最低。
 *
 * <p>⚠ 这两个类必须在**通用侧**（不在 client 包）——PayloadTypeRegistry 在
 * onInitialize 里注册，专用服务端也要能加载它们。
 */
public final class MultibodyNetworking {
    private MultibodyNetworking() {}

    /** 一具身体在面板上的展示数据 */
    public record BodyView(int slot, String name, float health, float maxHealth,
                           int food, int foodCap, boolean reviving) {
        static void write(FriendlyByteBuf buf, BodyView v) {
            buf.writeVarInt(v.slot);
            buf.writeUtf(v.name, 32);
            buf.writeFloat(v.health);
            buf.writeFloat(v.maxHealth);
            buf.writeVarInt(v.food);
            buf.writeVarInt(v.foodCap);
            buf.writeBoolean(v.reviving);
        }

        static BodyView read(FriendlyByteBuf buf) {
            return new BodyView(buf.readVarInt(), buf.readUtf(32), buf.readFloat(), buf.readFloat(),
                buf.readVarInt(), buf.readVarInt(), buf.readBoolean());
        }
    }

    /** 服务端 → 客户端：一次完整状态快照 */
    public record StatePayload(boolean active, boolean revive, boolean damagePull, boolean randomOrder,
                               String interval, int secondsUntilSwitch, List<BodyView> bodies)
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
            buf.writeBoolean(randomOrder);
            buf.writeUtf(interval, 64);
            buf.writeVarInt(secondsUntilSwitch);
            buf.writeVarInt(bodies.size());
            for (BodyView v : bodies) {
                BodyView.write(buf, v);
            }
        }

        private static StatePayload read(FriendlyByteBuf buf) {
            boolean active = buf.readBoolean();
            boolean revive = buf.readBoolean();
            boolean damagePull = buf.readBoolean();
            boolean randomOrder = buf.readBoolean();
            String interval = buf.readUtf(64);
            int seconds = buf.readVarInt();
            int n = buf.readVarInt();
            List<BodyView> bodies = new ArrayList<>(Math.min(n, 64));
            for (int i = 0; i < n && i < 64; i++) {
                bodies.add(BodyView.read(buf));
            }
            return new StatePayload(active, revive, damagePull, randomOrder, interval, seconds, bodies);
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
