package dev.lx.multibody.net;

import dev.lx.multibody.Multibody;
import dev.lx.multibody.fake.FakePlayerManager;
import dev.lx.multibody.session.MultibodyHunger;
import dev.lx.multibody.session.MultibodySession;
import dev.lx.multibody.session.MultibodySessions;
import dev.lx.multibody.session.RevivingBody;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;

/** 服务端侧的网络接线：注册 payload + 收到动作后改会话 + 回推状态 */
public final class MultibodyServerNet {
    private MultibodyServerNet() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay().register(MultibodyNetworking.StatePayload.TYPE,
            MultibodyNetworking.StatePayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(MultibodyNetworking.ActionPayload.TYPE,
            MultibodyNetworking.ActionPayload.CODEC);

        ServerPlayNetworking.registerGlobalReceiver(MultibodyNetworking.ActionPayload.TYPE,
            (payload, context) -> {
                ServerPlayer player = context.player();
                // ⚠ 网络回调不保证在主线程：改会话 = 动实体列表 / 背包 / 存盘，必须切回主线程
                context.server().execute(() -> handle(player, payload));
            });
    }

    private static void handle(ServerPlayer player, MultibodyNetworking.ActionPayload payload) {
        MinecraftServer server = player.level().getServer();
        if (server == null) {
            return;
        }
        try {
            switch (payload.action()) {
                case MultibodyNetworking.ActionPayload.ACTION_SWITCH -> {
                    MultibodySession session = MultibodySessions.get(player.getUUID());
                    if (session != null) {
                        session.switchToNext();
                        session.rearm();
                    }
                }
                // 面板的开启/关闭**走同一条命令实现**（performPrefixedCommand），
                // 这样「enable = 回收→重新摊分」「disable = 合并回收」的语义永远不会与命令漂移
                case MultibodyNetworking.ActionPayload.ACTION_ENABLE -> server.getCommands()
                    .performPrefixedCommand(player.createCommandSourceStack(), "multibody enable " + payload.arg());
                case MultibodyNetworking.ActionPayload.ACTION_DISABLE -> server.getCommands()
                    .performPrefixedCommand(player.createCommandSourceStack(), "multibody disable");
                default -> { /* REFRESH 与未知动作：只回推状态 */ }
            }
        } catch (Throwable t) {
            Multibody.LOGGER.error("[multibody] panel action {} failed", payload.action(), t);
        }
        push(player);
    }

    /** 把当前会话状态推给该玩家（没有会话也推一份 active=false，面板据此显示"未启用"） */
    public static void push(ServerPlayer player) {
        if (!ServerPlayNetworking.canSend(player, MultibodyNetworking.StatePayload.TYPE)) {
            return; // 原版客户端 / 尚未握手：静默跳过
        }
        ServerPlayNetworking.send(player, build(player));
    }

    private static MultibodyNetworking.StatePayload build(ServerPlayer player) {
        var cfg = dev.lx.multibody.MultibodyConfig.get();
        MultibodySession session = MultibodySessions.get(player.getUUID());
        if (session == null) {
            return new MultibodyNetworking.StatePayload(false, cfg.reviveDefault(), cfg.damagePull(),
                cfg.randomOrder(), "-", 0, List.of());
        }
        List<MultibodyNetworking.BodyView> views = new ArrayList<>();
        // 第 0 项 = 你自己（主视角那具），名字用玩家本名
        views.add(new MultibodyNetworking.BodyView(0, player.getGameProfile().name(),
            player.getHealth(), player.getMaxHealth(),
            player.getFoodData().getFoodLevel(), MultibodyHunger.capOf(player), false));
        for (FakePlayerManager.FakeEntry e : session.fakes()) {
            ServerPlayer fake = e.player();
            views.add(new MultibodyNetworking.BodyView(e.slot(), fake.getGameProfile().name(),
                fake.getHealth(), fake.getMaxHealth(),
                fake.getFoodData().getFoodLevel(), MultibodyHunger.capOf(fake), false));
        }
        for (RevivingBody rb : session.revivings()) {
            views.add(new MultibodyNetworking.BodyView(rb.slot(), rb.name(),
                0f, (float) rb.maxHealth(), 0, rb.hungerCap(), true));
        }
        return new MultibodyNetworking.StatePayload(true, session.revive(), session.damagePull(),
            cfg.randomOrder(), session.mode().describe(), session.secondsUntilSwitch(), views);
    }
}
