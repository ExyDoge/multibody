package dev.lx.multibody.command;

/**
 * 「面板触发的命令要不要回执」的开关。
 *
 * <p>面板上每点一次旋钮都会 {@code performPrefixedCommand} 一条命令，而命令会往聊天栏回一句
 * 「切换周期：固定 78s（已生效）」。点几下就刷屏（用户实测）。
 * 但**玩家手打命令时必须回应**——他要知道成没成。
 *
 * <p>用 {@link ThreadLocal}：命令执行是同步的（面板动作已经切回主线程），
 * 包一层 try/finally 就能精确框住"这一条命令"。
 */
public final class FeedbackGate {
    private static final ThreadLocal<Boolean> PANEL = ThreadLocal.withInitial(() -> false);

    private FeedbackGate() {}

    /** 执行一段命令，期间的回执被静音 */
    public static void runSilenced(Runnable body) {
        Boolean prev = PANEL.get();
        PANEL.set(true);
        try {
            body.run();
        } finally {
            PANEL.set(prev);
        }
    }

    /** 当前是否处于"面板触发"上下文 */
    public static boolean silentForPanel() {
        return Boolean.TRUE.equals(PANEL.get());
    }
}
