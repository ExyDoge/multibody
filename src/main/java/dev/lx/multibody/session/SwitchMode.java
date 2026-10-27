package dev.lx.multibody.session;

import net.minecraft.util.RandomSource;

/** 切换周期：fixed = min==max；random = 每次切换后区间内均匀重采样 */
public record SwitchMode(int minTicks, int maxTicks) {
    public static SwitchMode fixed(int seconds) {
        return new SwitchMode(seconds * 20, seconds * 20);
    }

    public static SwitchMode random(int minSeconds, int maxSeconds) {
        return new SwitchMode(minSeconds * 20, maxSeconds * 20);
    }

    public int sample(RandomSource random) {
        int range = maxTicks - minTicks;
        return range <= 0 ? minTicks : minTicks + random.nextInt(range + 1);
    }

    public String describe() {
        return minTicks == maxTicks
            ? "固定 " + (minTicks / 20) + "s"
            : "随机 " + (minTicks / 20) + "–" + (maxTicks / 20) + "s";
    }
}
