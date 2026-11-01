package dev.lx.multibody.session;

import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 击退速度的「瞬时存档」（1.8.12）。
 *
 * <p>为什么需要它：假人虽然不注册进 ServerConnectionListener，但它**在 PlayerList 里**，
 * 于是 `MinecraftServer.tickChildren` 每一 tick 都会替它跑一次 `connection.tick()`
 * → `tickPlayer()` → `doTick()` → `travel()`，把刚写进 deltaMovement 的**击退速度
 * 积分成位移**。等到 `END_SERVER_TICK` 里救场换身去读速度时，只剩下一个趋近 0 的残值。
 *
 * <p>症状正好对上实测：**近战没击退、投射物有击退**——
 * 近战的击退在「处理攻击包」时就写进去了（早于 PlayerList.tick），必然被 travel 吃掉；
 * 弓的命中发生在关卡 tick 里的箭实体更新（晚于 PlayerList.tick），速度还留着。
 *
 * <p>做法：`LivingEntity.knockback` 一结束就把该实体的速度存一份，
 * 换身时优先用这份存档（取较大者），用过即清。
 */
public final class MultibodyKnockback {
    private static final Map<UUID, Vec3> STASH = new HashMap<>();

    private MultibodyKnockback() {}

    /** 记下击退刚生效那一刻的速度（覆盖式，取最后一次）。 */
    public static void record(UUID body, Vec3 velocity) {
        if (velocity == null || velocity.lengthSqr() < 1.0E-8) {
            return;
        }
        STASH.put(body, velocity);
    }

    /** 取走存档（用过即清，避免下一 tick 拿旧值）。没有则返回 null。 */
    public static Vec3 take(UUID body) {
        return STASH.remove(body);
    }

    public static void clear(UUID body) {
        STASH.remove(body);
    }

    public static void clearAll() {
        STASH.clear();
    }
}
