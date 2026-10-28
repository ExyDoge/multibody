package dev.lx.multibody.session;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 坠落峰值注册表：body UUID -> 本次滞空以来的最高 Y。
 * 为什么不依赖原版 fallDistance 链：ServerPlayer 覆写的 checkFallDamage 只做粒子 +
 * super 调用，但对无客户端的假人实测不结算伤害（0.7.5 实测）——mod 侧自管峰值，
 * 落地时按「峰值 - 落点」走 causeFallDamage（含保护/计算与原版一致）。
 * 峰值随灵魂互换（换进下落中的身体 = 掉落高度继承）。
 */
public final class MultibodyFall {
    private static final Map<UUID, Double> PEAKS = new HashMap<>();
    /** causeFallDamage 重入标记：mod 钩子调用时放行，原版 fallOn 链路对会话身体屏蔽 */
    private static final ThreadLocal<Boolean> APPLYING = ThreadLocal.withInitial(() -> false);

    private MultibodyFall() {}

    public static boolean isApplying() {
        return APPLYING.get();
    }

    public static void setApplying(boolean applying) {
        APPLYING.set(applying);
    }

    public static Double peakOrNull(UUID body) {
        return PEAKS.get(body);
    }

    public static void update(UUID body, double y) {
        PEAKS.merge(body, y, Math::max);
    }

    public static void clear(UUID body) {
        PEAKS.remove(body);
    }

    /** 换世界（新 server 实例）清空运行时注册表 */
    public static void clearAll() {
        PEAKS.clear();
    }

    public static void swap(UUID a, UUID b) {
        Double pa = PEAKS.get(a), pb = PEAKS.get(b);
        if (pb != null) {
            PEAKS.put(a, pb);
        } else {
            PEAKS.remove(a);
        }
        if (pa != null) {
            PEAKS.put(b, pa);
        } else {
            PEAKS.remove(b);
        }
    }
}
