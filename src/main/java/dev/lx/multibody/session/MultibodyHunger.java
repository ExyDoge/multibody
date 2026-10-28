package dev.lx.multibody.session;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 饥饿上限运行时注册表：body UUID -> 上限（整点，floor）；无条目 = 原版 20。
 * cap 跟身体走（假人实体持有自己的份，真身互换时重写）——与属性 cap 同语义。
 * mixin（FoodData 进食封顶 / tick 门槛 / 血包同步缩放）从这里读。
 */
public final class MultibodyHunger {
    private static final Map<UUID, Integer> CAPS = new HashMap<>();

    private MultibodyHunger() {}

    public static int capOf(UUID body) {
        return CAPS.getOrDefault(body, 20);
    }

    public static int capOf(net.minecraft.server.level.ServerPlayer body) {
        return capOf(body.getUUID());
    }

    public static void set(UUID body, int cap) {
        if (cap >= 20) {
            CAPS.remove(body);
        } else {
            CAPS.put(body, cap);
        }
    }

    public static void clear(UUID body) {
        CAPS.remove(body);
    }

    /** 换世界（新 server 实例）清空运行时注册表 */
    public static void clearAll() {
        CAPS.clear();
    }
}
