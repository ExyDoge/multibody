package dev.lx.multibody.session;

import dev.lx.multibody.Multibody;
import dev.lx.multibody.fake.FakePlayerManager;
import net.minecraft.server.MinecraftServer;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 会话注册表：owner UUID -> 会话；tick 全量驱动；真身重生事件改挂真身引用 */
public final class MultibodySessions {
    private static final Map<UUID, MultibodySession> SESSIONS = new HashMap<>();

    private MultibodySessions() {}

    public static boolean has(UUID owner) {
        return SESSIONS.containsKey(owner);
    }

    public static MultibodySession get(UUID owner) {
        return SESSIONS.get(owner);
    }

    public static void create(MultibodySession session) {
        SESSIONS.put(session.self().getUUID(), session);
    }

    /** 关会话：先合并回收属性/经验到真身，再拆除全部分身 */
    public static void remove(UUID owner, MinecraftServer server) {
        MultibodySession session = SESSIONS.remove(owner);
        if (session == null) {
            return;
        }
        session.mergeBack();
        // 死亡路线 / 救场开关当前值落盘为默认值（与 interval 同待遇：关会话后仍记得你选过什么）
        MultibodySettings.putRevive(server, owner, session.revive());
        MultibodySettings.putDamagePull(server, owner, session.damagePull());
        // 显式关会话 = 不要了：顺带作废可能残留的挂起快照
        MultibodyPersist.forget(server, owner);
        for (FakePlayerManager.FakeEntry e : session.fakes()) {
            FakePlayerManager.removeOne(server, e);
        }
    }

    /** 会话登记清除（不合并、不拆分身——全灭 game over 路径用） */
    public static void removeQuietly(UUID owner) {
        SESSIONS.remove(owner);
    }

    /**
     * 会话挂起（DESIGN.md §9）：**不合并份额**，把每个身体的完整状态落到原版 playerdata
     * + 元信息 JSON，下次该玩家进世界时由 MultibodyPersist.restore 原样续上。
     * 失败时退化为旧的「完整合并回收」——宁可少一层体验，不能丢档。
     */
    public static boolean suspend(UUID owner, MinecraftServer server) {
        MultibodySession session = SESSIONS.remove(owner);
        if (session == null) {
            return false;
        }
        try {
            MultibodyPersist.suspend(session, server);
            MultibodySettings.putRevive(server, owner, session.revive());
            MultibodySettings.putDamagePull(server, owner, session.damagePull());
            return true;
        } catch (Throwable t) {
            Multibody.LOGGER.error("[multibody] suspend failed, falling back to full merge: {}", owner, t);
            MultibodyPersist.forget(server, owner);
            session.mergeBack();
            MultibodySettings.putRevive(server, owner, session.revive());
            MultibodySettings.putDamagePull(server, owner, session.damagePull());
            for (FakePlayerManager.FakeEntry e : session.fakes()) {
                try {
                    FakePlayerManager.removeOne(server, e);
                } catch (Throwable cleanup) {
                    Multibody.LOGGER.warn("[multibody] cleanup after failed suspend threw", cleanup);
                }
            }
            return false;
        }
    }

    /** owner 掉线/退世界：挂起会话（状态落盘，下次进世界恢复） */
    public static void onOwnerDisconnect(UUID owner, MinecraftServer server) {
        suspend(owner, server);
    }

    /** 关服：全部会话挂起（状态进 playerdata + JSON，下次启动可恢复），再清注册表 */
    public static void suspendAll(MinecraftServer server) {
        for (UUID owner : List.copyOf(SESSIONS.keySet())) {
            suspend(owner, server);
        }
        clear();
    }

    /** 按假人实体反查所属会话（受伤救场用） */
    public static MultibodySession findByFake(net.minecraft.world.entity.LivingEntity entity) {
        for (MultibodySession s : SESSIONS.values()) {
            for (FakePlayerManager.FakeEntry e : s.fakes()) {
                if (e.player() == entity) {
                    return s;
                }
            }
        }
        return null;
    }

    /** 取会话中某假人的条目（伤害事件回调里从 entity 反查用） */
    public static FakePlayerManager.FakeEntry entryOf(MultibodySession session, net.minecraft.world.entity.LivingEntity entity) {
        for (FakePlayerManager.FakeEntry e : session.fakes()) {
            if (e.player() == entity) {
                return e;
            }
        }
        return null;
    }

    public static void tickAll(MinecraftServer server) {
        for (MultibodySession s : List.copyOf(SESSIONS.values())) {
            s.tick(server);
        }
    }

    public static void clear() {
        SESSIONS.clear();
    }

    /** Fabric AFTER_RESPAWN：真身实例已换新，把会话指过去 */
    public static void handleRespawn(net.minecraft.server.level.ServerPlayer oldPlayer,
                                     net.minecraft.server.level.ServerPlayer newPlayer,
                                     boolean alive) {
        MultibodySession session = SESSIONS.get(oldPlayer.getUUID());
        if (session != null) {
            session.onOwnerRespawn(newPlayer);
        }
    }
}
