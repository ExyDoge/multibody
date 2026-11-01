package dev.lx.multibody;

import net.minecraft.server.level.ServerPlayer;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 「调试模式」下的诊断日志。
 *
 * <p><b>为什么不用 log4j 的运行时级别切换</b>：那会影响**所有 mod**（全局 root logger），
 * 而调试开关是 per-player 的。这里用一个薄包装：先判断玩家自己的开关，再决定要不要
 * {@code LOGGER.info}。效果等价，但只影响本 mod。
 *
 * <p>开关本身存在**客户端** config 里，由客户端 JOIN / 切换时上报，服务端缓存在
 * {@code MultibodyServerNet} —— 见 {@code debugHudOn(UUID)}。
 */
public final class Debug {
    private Debug() {}

    /** 该玩家的调试模式是否开启（由客户端上报的缓存决定） */
    public static boolean on(UUID player) {
        return dev.lx.multibody.net.MultibodyServerNet.debugHudOn(player);
    }

    public static boolean on(ServerPlayer player) {
        return player != null && on(player.getUUID());
    }

    /**
     * 诊断日志：只有该玩家开了调试模式才写 INFO。
     *
     * <p>用法与 {@code LOGGER.info} 一致（SLF4J 的 {} 占位符）。
     */
    public static void info(ServerPlayer player, String fmt, Object... args) {
        if (on(player)) {
            Multibody.LOGGER.info("[multibody][debug] " + fmt, args);
        }
    }
}
