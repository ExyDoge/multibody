package dev.lx.multibody.net;

import dev.lx.multibody.Multibody;
import dev.lx.multibody.fake.FakePlayerManager;
import dev.lx.multibody.session.MultibodyCapacity;
import dev.lx.multibody.session.MultibodyHunger;
import dev.lx.multibody.session.MultibodySession;
import dev.lx.multibody.session.MultibodySessions;
import dev.lx.multibody.session.RevivingBody;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;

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
            // 面板触发的命令一律静音回执（面板已经把结果显示在界面上了，聊天栏再刷一遍是噪音）
            dev.lx.multibody.command.FeedbackGate.runSilenced(() -> dispatch(player, server, payload));
        } catch (Throwable t) {
            Multibody.LOGGER.error("[multibody] panel action {} failed", payload.action(), t);
        }
        // 开关类动作**强制发一次**：它们改的是"下次 enable 才生效"的存档值，
        // 快照里除了这两个布尔没别的变化，内容去重会把整包吞掉（1.8.0 实测：按钮文字不动）。
        LAST.remove(player.getUUID());
        push(player);
    }

    private static void dispatch(ServerPlayer player, MinecraftServer server,
                                 MultibodyNetworking.ActionPayload payload) {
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
                // 两个开关同样转命令：命令是语义唯一出处，面板只是它的按钮
                case MultibodyNetworking.ActionPayload.ACTION_TOGGLE_REVIVE -> {
                    boolean next = !isReviveOn(player, server);
                    server.getCommands().performPrefixedCommand(player.createCommandSourceStack(),
                        "multibody revive " + (next ? "on" : "off"));
                }
                case MultibodyNetworking.ActionPayload.ACTION_TOGGLE_DAMAGE_PULL -> {
                    boolean next = !isDamagePullOn(player, server);
                    server.getCommands().performPrefixedCommand(player.createCommandSourceStack(),
                        "multibody damagepull " + (next ? "on" : "off"));
                }
                // 「玩法」页的周期：**不走命令**，直接调同一套会话/存档接口。
                // 为什么改：面板用 sendCommand 发命令走的是网络路径，服务端那份 ThreadLocal
                // 标记（FeedbackGate）框不到它 —— 回执照样刷屏（用户第二轮实测）。
                // 直接调 API 就从根上没有"回执"这件事。
                case MultibodyNetworking.ActionPayload.ACTION_SET_INTERVAL -> applyInterval(player, payload.arg());
                case MultibodyNetworking.ActionPayload.ACTION_SET_REVIVE -> {
                    boolean on = payload.arg() == 1;
                    MultibodySession session = MultibodySessions.get(player.getUUID());
                    if (session != null) {
                        session.setRevive(on);
                    }
                    dev.lx.multibody.session.MultibodySettings.putRevive(server, player.getUUID(), on);
                }
                case MultibodyNetworking.ActionPayload.ACTION_SET_DAMAGE_PULL -> {
                    boolean on = payload.arg() == 1;
                    MultibodySession session = MultibodySessions.get(player.getUUID());
                    if (session != null) {
                        session.setDamagePull(on);
                    }
                    dev.lx.multibody.session.MultibodySettings.putDamagePull(server, player.getUUID(), on);
                }
                // 切换顺序是**全局**键（config），不是会话级——它决定"下次换身挑哪一具"的算法
                case MultibodyNetworking.ActionPayload.ACTION_SET_ORDER -> {
                    var cfg = dev.lx.multibody.MultibodyConfig.get();
                    cfg.setBool("random_order", payload.arg() == 1);
                    Multibody.LOGGER.info("[multibody] panel: random_order={}", cfg.randomOrder());
                }
                // 「高级」页的全局整型键：arg = keyId | (delta << 8)
                case MultibodyNetworking.ActionPayload.ACTION_STEP_GLOBAL_INT -> {
                    int keyId = payload.arg() & 0xFF;
                    int delta = (payload.arg() >> 8) - 128; // 编码成 0..255 的无符号位
                    String key = MultibodyNetworking.ActionPayload.globalIntKey(keyId);
                    if (key != null && delta != 0) {
                        var cfg = dev.lx.multibody.MultibodyConfig.get();
                        cfg.setInt(key, currentGlobalInt(cfg, keyId) + delta);
                    }
                }
                // 「高级」页的全局布尔键：arg = keyId
                case MultibodyNetworking.ActionPayload.ACTION_TOGGLE_GLOBAL_BOOL -> {
                    String key = MultibodyNetworking.ActionPayload.globalBoolKey(payload.arg());
                    if (key != null) {
                        var cfg = dev.lx.multibody.MultibodyConfig.get();
                        cfg.setBool(key, !currentGlobalBool(cfg, payload.arg()));
                    }
                }
                // 客户端上报调试 HUD 开关：服务端据此决定要不要发动作提示
                case MultibodyNetworking.ActionPayload.ACTION_REPORT_CLIENT_STATE -> {
                    if (payload.arg() == 1) {
                        DEBUG_HUD.add(player.getUUID());
                    } else {
                        DEBUG_HUD.remove(player.getUUID());
                    }
                }
            default -> { /* REFRESH 与未知动作：只回推状态 */ }
        }
    }

    /**
     * 设定切换周期。
     *
     * <p>⚠ {@code payload.arg()} 用的是**编码过的**宽区间：低 16 位 = 最小值秒，高 16 位 = 最大值秒
     * （最大值 0 表示"固定"，即 min==max）。int 装两个 0..600 的值绰绰有余。
     */
    private static void applyInterval(ServerPlayer player, int arg) {
        int min = arg & 0xFFFF;
        int max = (arg >>> 16) & 0xFFFF;
        if (min < 1) {
            min = 1;
        }
        if (max < min) {
            max = min;
        }
        var mode = (min == max)
            ? dev.lx.multibody.session.SwitchMode.fixed(min)
            : dev.lx.multibody.session.SwitchMode.random(min, max);
        MinecraftServer server = player.level().getServer();
        if (server == null) {
            return;
        }
        MultibodySession session = MultibodySessions.get(player.getUUID());
        if (session != null) {
            session.setMode(mode);
        }
        dev.lx.multibody.session.MultibodySettings.putInterval(server, player.getUUID(), mode);
    }

    private static int currentGlobalInt(dev.lx.multibody.MultibodyConfig cfg, int keyId) {
        return switch (keyId) {
            case MultibodyNetworking.ActionPayload.GI_WARN_SECONDS -> cfg.warnSeconds();
            case MultibodyNetworking.ActionPayload.GI_PULL_SUPPRESS -> cfg.damagePullSuppressSec();
            case MultibodyNetworking.ActionPayload.GI_ESSENCE_DESPAWN -> cfg.essenceDespawnSec();
            default -> 0;
        };
    }

    private static boolean currentGlobalBool(dev.lx.multibody.MultibodyConfig cfg, int keyId) {
        return switch (keyId) {
            case MultibodyNetworking.ActionPayload.GB_RANDOM_ORDER -> cfg.randomOrder();
            case MultibodyNetworking.ActionPayload.GB_IDLE_HUNGER -> cfg.idleHunger();
            case MultibodyNetworking.ActionPayload.GB_SHOW_IN_TAB -> cfg.showInTab();
            case MultibodyNetworking.ActionPayload.GB_WARN_PHANTOM -> cfg.warnPhantom();
            case MultibodyNetworking.ActionPayload.GB_SLEEP_SKIP_NIGHT -> cfg.sleepSkipNight();
            default -> false;
        };
    }

    /** 当前生效的死亡路线（有会话读会话，无会话读存档/默认值） */
    private static boolean isReviveOn(ServerPlayer player, MinecraftServer server) {
        MultibodySession session = MultibodySessions.get(player.getUUID());
        return session != null
            ? session.revive()
            : dev.lx.multibody.session.MultibodySettings.loadReviveOrDefault(
                server, player.getUUID(), dev.lx.multibody.MultibodyConfig.get().reviveDefault());
    }

    private static boolean isDamagePullOn(ServerPlayer player, MinecraftServer server) {
        MultibodySession session = MultibodySessions.get(player.getUUID());
        return session != null
            ? session.damagePull()
            : dev.lx.multibody.session.MultibodySettings.loadDamagePullOrDefault(
                server, player.getUUID(), dev.lx.multibody.MultibodyConfig.get().damagePull());
    }

    /**
     * 上次推给每个玩家的快照。每 tick 都会调 {@link #push}，但只有**内容变化**时才真的发包
     * （record 的 equals 覆盖了 bodies 列表）——空闲时几乎零流量，动起来才发。
     */
    private static final java.util.Map<java.util.UUID, MultibodyNetworking.StatePayload> LAST =
        new java.util.HashMap<>();

    /**
     * 客户端调试 HUD 是否开启（客户端启动 / 切换时上报）。
     *
     * <p>为什么服务端要知道：动作类提示（"→ 已切到 m2"）平时是噪音，只在排查时才有用。
     * 开关本身存在**客户端** config 里，服务端拿不到，所以由客户端主动上报一次缓存到这里。
     */
    private static final java.util.Set<java.util.UUID> DEBUG_HUD = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public static boolean debugHudOn(java.util.UUID player) {
        return DEBUG_HUD.contains(player);
    }

    /** 把当前会话状态推给该玩家（没有会话也推一份 active=false，面板据此显示"未启用"） */
    public static void push(ServerPlayer player) {
        if (!ServerPlayNetworking.canSend(player, MultibodyNetworking.StatePayload.TYPE)) {
            return; // 原版客户端 / 尚未握手：静默跳过
        }
        MultibodyNetworking.StatePayload payload = build(player);
        if (payload.equals(LAST.put(player.getUUID(), payload))) {
            return; // 与上次完全相同：不重复发
        }
        ServerPlayNetworking.send(player, payload);
    }

    /** 玩家离开：清掉他的缓存，避免 UUID 复用时误判"没变化" */
    public static void forget(java.util.UUID player) {
        LAST.remove(player);
        DEBUG_HUD.remove(player);
    }

    /**
     * 造一条身体视图。
     *
     * <p>⚠ 这里有个容易搞错的地方：**「slot 0」那一格并不总是 self 实体**。
     * 换身是"真身与某具假人互换状态"，真身实体永远占 slot 0 的位置，
     * 但它当前携带的是**哪一份灵魂**取决于 cursor。所以：self 实体永远是 slot 0，
     * 而"现在轮到谁"由 {@code cursor} 决定，面板只负责把 self 标出来。
     */
    /**
     * 造一条身体视图。
     *
     * <p>🔴 **名字跟实体走，位置才是交换的**（用户 2026-11-01 明确指出）：
     * 换身是「真身与某具假人互换状态」，所以列表里应该是**两个标签互换位置**，
     * 而不是位置 0 永远写「你」——那会出现两个「你」。
     *
     * <pre>
     * 初始：  你   m1   m2   m3
     * 切一次：m1   你   m2   m3      ← 前后两格的名字对调
     * </pre>
     *
     * <p>所以 label 由「这个实体本身是谁」决定：真身 → 你；假人 → m{它的原始槽位}。
     * {@code slot} 只用来排序，不进标签。
     */
    private static MultibodyNetworking.BodyView viewOf(int slot, ServerPlayer body, boolean isSelfBody) {
        String label = isSelfBody ? "你" : "m" + slaveSlotOf(body);
        return new MultibodyNetworking.BodyView(slot, label,
            body.getHealth(), body.getMaxHealth(),
            body.getFoodData().getFoodLevel(), MultibodyHunger.capOf(body),
            attrOf(body, Attributes.MOVEMENT_SPEED),
            attrOf(body, Attributes.BLOCK_INTERACTION_RANGE),
            attrOf(body, Attributes.ENTITY_INTERACTION_RANGE),
            (float) MultibodyCapacity.capOf(body), false, isSelfBody);
    }

    /** 假人实体自己的原始编号（它的 UUID 派生槽位，换身不会变） */
    private static int slaveSlotOf(ServerPlayer body) {
        for (FakePlayerManager.FakeEntry e : FakePlayerManager.all()) {
            if (e.player().getUUID().equals(body.getUUID())) {
                return e.slot();
            }
        }
        return 0;
    }

    private static float attrOf(ServerPlayer body, net.minecraft.core.Holder<net.minecraft.world.entity.ai.attributes.Attribute> a) {
        AttributeInstance inst = body.getAttribute(a);
        return inst == null ? 0f : (float) inst.getBaseValue();
    }

    private static MultibodyNetworking.StatePayload build(ServerPlayer player) {
        var cfg = dev.lx.multibody.MultibodyConfig.get();
        MultibodySession session = MultibodySessions.get(player.getUUID());
        MultibodyNetworking.GlobalView global = new MultibodyNetworking.GlobalView(
            cfg.randomOrder(), cfg.warnSeconds(), cfg.damagePullSuppressSec(),
            cfg.essenceDespawnSec(), cfg.idleHunger(), cfg.showInTab(),
            cfg.warnPhantom(), cfg.sleepSkipNight());
        if (session == null) {
            // ⚠ 没有会话时**不能**报 config 默认值：面板上的「死亡路线 / 救场」开关在无会话时
            // 改的是**存档里的 per-player 选择**（下次 enable 才生效）。若这里报 cfg 默认值，
            // 开关点完内容不变 → 内容去重认为"没变化"直接不发 → 按钮文字永远不动
            // （1.8.0 实测：两个开关点了没反应，只有纯客户端的调试 HUD 会变）。
            MinecraftServer srv = player.level().getServer();
            boolean revive = srv == null ? cfg.reviveDefault()
                : dev.lx.multibody.session.MultibodySettings.loadReviveOrDefault(
                    srv, player.getUUID(), cfg.reviveDefault());
            boolean pull = srv == null ? cfg.damagePull()
                : dev.lx.multibody.session.MultibodySettings.loadDamagePullOrDefault(
                    srv, player.getUUID(), cfg.damagePull());
            // 周期显示：无会话时报"下次 enable 会用多少"（settings 里存的，没有则 config 默认）。
            // 🔴 必须把 min **和 max** 都取出来：以前这里写死成 min= max= intervalSec，
            //   于是玩家在无会话时设的「随机 90~120」推给面板时变成「固定 90」，
            //   面板据此判定"当前是固定模式"，再点随机又按固定处理 → 永远切不过去（用户实测）。
            var storedMode = srv == null
                ? dev.lx.multibody.session.SwitchMode.fixed(cfg.defaultIntervalSec())
                : dev.lx.multibody.session.MultibodySettings.loadOrDefault(
                    srv, player.getUUID(),
                    dev.lx.multibody.session.SwitchMode.fixed(cfg.defaultIntervalSec()));
            int minSec = storedMode.minTicks() / 20;
            int maxSec = storedMode.maxTicks() / 20;
            return new MultibodyNetworking.StatePayload(false, revive, pull,
                "-", minSec, maxSec, 0, null, null, global, List.of());
        }
        // ⚠ 视图列表按 **slot 固定排序**，不按「谁在操控」重排。
        //   以前第 0 项恒为 self 实体，而换身只是互换状态、实体对象不变——
        //   于是面板上的顺序永远不动，玩家看不出"现在轮到谁"。
        //   现在：每具身体按 slot 占固定位置；当前操控的那具用 self 的实时数据（并标 self=true），
        //   其余用各自实体或待复活快照的数据。这样箭头会在固定列表里跳行，一眼看出轮到谁。
        List<MultibodyNetworking.BodyView> views = new ArrayList<>();
        // 按**身体编号**排序，不按实体。「换身」是互换实体承载的编号，所以编号固定、实体跟着编号走。
        // self=true 那一行 = 当前操控的身体，面板据此画 ▶ 和「你」。
        java.util.Map<Integer, ServerPlayer> bySlot = session.bodiesBySlot();
        for (java.util.Map.Entry<Integer, ServerPlayer> en : bySlot.entrySet()) {
            ServerPlayer body = en.getValue();
            boolean isSelf = body == player;
            views.add(viewOf(en.getKey(), body, isSelf));
        }
        for (RevivingBody rb : session.revivings()) {
            // 🔴 标签用**身体编号**，不用 rb.name()（那是派生出的假人名 "ExyDoge_m3"）：
            //   ①它比 "m3" 长得多，会把面板那一行挤爆（用户截图实测）；
            //   ②面板上其它行也都是 m{槽位}，同一列必须用同一套命名，
            //      否则「你 / m1 / ExyDoge_m3」混排，读的人得在两套命名之间来回换算。
            //   rb.name() 仍然要留着——复活时要用它重建 GameProfile。
            views.add(new MultibodyNetworking.BodyView(rb.slot(), "m" + rb.slot(),
                0f, (float) rb.maxHealth(), 0, rb.hungerCap(),
                (float) rb.speed(), (float) rb.blockReach(), (float) rb.entityReach(),
                (float) rb.capacity(), true, false));
        }
        views.sort(java.util.Comparator.comparingInt(MultibodyNetworking.BodyView::slot));
        MinecraftServer srv2 = player.level().getServer();
        MultibodyNetworking.SessionDebug debug = new MultibodyNetworking.SessionDebug(
            session.cursor(), session.ticksUntilSwitch(),
            (float) session.preMaxHealth(), (float) session.preSpeed(),
            (float) session.preBlockReach(), (float) session.preEntityReach(),
            srv2 == null ? 20 : dev.lx.multibody.session.MultibodySettings.loadHungerCap(srv2, player.getUUID()),
            srv2 == null ? 36f : (float) dev.lx.multibody.session.MultibodySettings.loadCapacity(srv2, player.getUUID()));
        // 会话配置快照：面板「高级」页要显示**这个会话真正在用的**属性池与保底值，
        // 而不是 config 文件里的（改了 config 但不重新 enable 的话两者并不相同）
        double[] fl = session.floorsInUse();
        MultibodyNetworking.SessionConfig sc = new MultibodyNetworking.SessionConfig(
            session.splitAttrNamesInUse(),
            (float) fl[0], (float) fl[1], (float) fl[2], (float) fl[3]);
        return new MultibodyNetworking.StatePayload(true, session.revive(), session.damagePull(),
            session.mode().describe(),
            session.mode().minTicks() / 20, session.mode().maxTicks() / 20,
            session.secondsUntilSwitch(), debug, sc, global, views);
    }
}
