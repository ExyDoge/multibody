package dev.lx.multibody.client;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import dev.lx.multibody.Multibody;
import dev.lx.multibody.net.MultibodyNetworking;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 客户端 companion（M4）：**控制面板** + **调试模式**。
 *
 * <p>触发方式两条，等价：快捷键（默认 M，可在按键设置里改）与客户端命令 {@code /multibodypanel}。
 * 面板只做「看 + 点」：显示各身体的血/饥饿/属性/份数/倒计时，按钮发动作回服务端。
 * 服务端每 tick 构造快照、内容变化才发，所以面板与 HUD 都跟手。
 *
 * <p>调试模式（1.8.0）默认**关**：它给的是精确量（属性基值、饥饿上限、容量、游标、
 * 启用前基值），属于排查工具，不是玩法 HUD。开关在面板里，或 {@code /multibodydebug}。
 *
 * <p>⚠ 本类只能由 client entrypoint 加载（fabric.mod.json 的 {@code client} 项）。
 * 专用服务端没有这些类，混进通用侧会在类加载期炸。
 */
public final class MultibodyClient implements ClientModInitializer {
    /** 面板缓存：最近一次服务端快照（没有会话时也有一份 active=false） */
    private static MultibodyNetworking.StatePayload state = null;
    private static int pollTicks = 0;
    /** 命令 → 下一 tick 开面板（避开命令执行栈里的收屏时序） */
    private static boolean pendingOpenPanel = false;

    private static KeyMapping openPanelKey;

    /** 调试模式 开关（客户端本地，存 config/multibody-client.json，重启保持） */
    private static boolean debugHud = false;
    private static final Gson GSON = new Gson();

    @Override
    public void onInitializeClient() {
        loadClientConfig();

        openPanelKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "key.multibody.panel", InputConstants.Type.KEYBOARD, InputConstants.KEY_M, KeyMapping.Category.MISC));

        ClientPlayNetworking.registerGlobalReceiver(MultibodyNetworking.StatePayload.TYPE,
            (payload, context) -> context.client().execute(() -> {
                state = payload;
                if (Minecraft.getInstance().gui.screen() instanceof PanelScreen panel) {
                    panel.onState();
                }
            }));

        // 断线清空快照：否则退回主菜单后 HUD 还挂着上一局的数字
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> state = null);

        // 进世界后把本地状态同步给服务端一次（否则服务端不知道调试模式 开没开）
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            // 稍等一下再报：JOIN 时 payload 通道可能还没完全就绪
            client.execute(() -> reportClientState());
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (pendingOpenPanel) {
                pendingOpenPanel = false;
                openPanel(client);
            }
            while (openPanelKey.consumeClick()) {
                openPanel(client);
            }
            // 面板开着时每秒拉一次（倒计时是服务端算的，本地不自己倒数）
            if (client.gui.screen() instanceof PanelScreen && ++pollTicks >= 20) {
                pollTicks = 0;
                request();
            }
        });

        // 命令入口：快捷键被别的 mod 占了也能开。
        // ⚠ 1.8.4 实测 K2：`/multibodypanel` 不生效而快捷键生效。原因是这里在回调里直接
        //   `gui.setScreen(...)`——回调跑在**命令执行的调用栈里**，原版执行完客户端命令后
        //   会把 chat screen 重开一遍（关屏逻辑在自己之后跑，等于立刻被顶掉）。
        //   修法 = 推迟到**下一 tick** 再开屏，跳出那个调用栈。
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> {
            dispatcher.register(ClientCommands.literal("multibodypanel").executes(ctx -> {
                deferOpenPanel();
                return 1;
            }));
            dispatcher.register(ClientCommands.literal("multibodydebug").executes(ctx -> {
                toggleDebugHud();
                return 1;
            }));
        });

        // 饥饿条（M4-3）：分身后每具身体的饥饿上限只有 20/n，原版鸡腿画的是**百分比**
        // （同步值 = 绝对量/cap×20），份数一多看着掉得飞快、也读不出自己这一份还剩多少。
        // 这里按**绝对饥饿**画图标（cap 小的时候一眼看出份小），cap≥20 时转发给原版元素。
        HudElementRegistry.replaceElement(VanillaHudElements.FOOD_BAR, HungerBarElement::new);
        // 精确读数（"饥饿 3/2" 那种文字）只在调试模式 打开时才画——它是排查数据，不是玩法信息
        HudElementRegistry.attachElementAfter(VanillaHudElements.FOOD_BAR, id("hunger_readout"),
            new HungerReadoutElement());
        // 调试模式：左上角一块精确数据，默认关
        HudElementRegistry.attachElementAfter(VanillaHudElements.MISC_OVERLAYS, id("debug_hud"),
            new DebugHudElement());

        Multibody.LOGGER.info("[multibody] client initialized (debugHud={})", debugHud);
    }

    static void openPanel(Minecraft client) {
        if (client.player == null) {
            return; // 不在世界里
        }
        client.gui.setScreen(new PanelScreen());
        request();
    }

    /**
     * 下一 tick 再开面板（命令 / 聊天框关闭之后）。
     * 直接在命令回调里 setScreen 会被原版的"执行完命令后收屏"覆盖掉——K2 实测。
     */
    private static void deferOpenPanel() {
        pendingOpenPanel = true;
    }

    static void request() {
        if (ClientPlayNetworking.canSend(MultibodyNetworking.ActionPayload.TYPE)) {
            ClientPlayNetworking.send(new MultibodyNetworking.ActionPayload(
                MultibodyNetworking.ActionPayload.ACTION_REFRESH, 0));
        }
    }

    /**
     * 面板上的「开启多身 / 改份数」：开一个**份数选择屏**，一次看清全部选项再选。
     *
     * <p>1.8.0 是"点一下 +1"循环——从 2 改到 8 要点 6 次，而每点一次都是一整套
     * 回收→合并→重新摊分（搬背包、重算属性、拆建假人），既慢又容易误操作。
     * 现在一次点击 = 一次摊分，且每行都写明"选这个会变成多少血/饥饿/格"。
     */
    static void openEnablePicker() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        mc.gui.setScreen(new CountScreen());
        request(); // 拿一份最新快照，好按当前启用前基值算预览
    }

    static void sendAction(int action, int arg) {
        if (ClientPlayNetworking.canSend(MultibodyNetworking.ActionPayload.TYPE)) {
            ClientPlayNetworking.send(new MultibodyNetworking.ActionPayload(action, arg));
        }
    }

    /**
     * 执行一条客户端命令。
     * 面板里凡是**已有命令**的旋钮都走这里，而不是另开一套网络动作——
     * 命令是语义唯一出处，面板只是它的按钮（1.9.0 之前就是这么定的，别推翻）。
     */
    static void sendCommand(String command) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.player.connection == null) {
            return;
        }
        mc.player.connection.sendCommand(command);
    }

    /**
     * 设置切换周期。
     *
     * <p>⚠ **min == max 就发 fixed，min < max 才发 random** —— 服务端据此决定是否走随机分支。
     * 这样「固定/随机」不需要一个额外布尔，避免它和「切换顺序」那个同名概念搞混（1.9.0 踩过）。
     */
    /** 切换周期上界（秒）。与 {@code PanelScreen.MAX_INTERVAL} 必须一致 —— 面板只是入口，这里是出口 */
    static final int MAX_INTERVAL_SEC = 3600;

    static void sendInterval(int minSec, int maxSec) {
        // ⚠ 上界必须与 PanelScreen.MAX_INTERVAL 一致（这里是真正的出口，改了那边不改这里等于没改）
        int lo = Math.clamp(minSec, 1, MAX_INTERVAL_SEC);
        int hi = Math.clamp(Math.max(lo, maxSec), lo, MAX_INTERVAL_SEC);
        // 编码：低 16 位 = min，高 16 位 = max。不走命令——命令会往聊天栏回执，面板连点几下就刷屏。
        sendAction(MultibodyNetworking.ActionPayload.ACTION_SET_INTERVAL, lo | (hi << 16));
    }

    /**
     * 步进一个全局整型键。
     * ⚠ delta 编进 arg 的高位（0..255 无符号），不走字符串——协议里只有 int arg 这一条通道。
     */
    static void stepGlobalInt(int keyId, int delta) {
        int encoded = (keyId & 0xFF) | (((delta + 128) & 0xFF) << 8);
        sendAction(MultibodyNetworking.ActionPayload.ACTION_STEP_GLOBAL_INT, encoded);
    }

    /** 「属性重置为原版」的二次确认——放在面板里做，不跳新屏 */
    /** 打开「属性池与保底」子页（从高级页进入，不走命令栈所以可以直接 setScreen） */
    static void openAttrsPage() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        mc.gui.setScreen(new AttrsScreen());
        request();
    }

    static void confirmReset() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        mc.gui.setScreen(new ConfirmResetScreen());
    }

    static MultibodyNetworking.StatePayload state() {
        return state;
    }

    /** 供状态栏 / 其他客户端代码判断是否装了 companion */
    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath("multibody", path);
    }

    // —— 调试模式 开关 ——

    static boolean debugHudOn() {
        return debugHud;
    }

    static void toggleDebugHud() {
        debugHud = !debugHud;
        saveClientConfig();
        reportClientState();
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.sendOverlayMessage(net.minecraft.network.chat.Component.literal(
                "multibody 调试模式：" + (debugHud ? "开" : "关")));
        }
    }

    /** 「N 份」标签（饥饿上限换算回份数，用于 HUD 提示） */
    static String partsLabel() {
        MultibodyNetworking.StatePayload s = state;
        return s == null || !s.active() ? "" : (s.bodies().size() + " 份");
    }

    /** 当前操控的那具身体（快照第 0 项 = 你自己），没会话返回 null */
    static MultibodyNetworking.BodyView self() {
        MultibodyNetworking.StatePayload s = state;
        return s != null && s.active() && !s.bodies().isEmpty() ? s.bodies().get(0) : null;
    }

    /**
     * 把纯客户端的状态上报给服务端（目前只有调试模式 开关）。
     *
     * <p>用途：动作提示（"→ 已切到 m2"）平时是噪音，只在排查时有用。
     * 开关存在客户端 config 里，服务端拿不到，所以主动上报一次让它缓存。
     */
    static void reportClientState() {
        sendAction(MultibodyNetworking.ActionPayload.ACTION_REPORT_CLIENT_STATE,
            debugHud ? 1 : 0);
    }

    private static Path clientConfigFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("multibody-client.json");
    }

    private static void loadClientConfig() {
        try {
            Path file = clientConfigFile();
            if (!Files.exists(file)) {
                return;
            }
            JsonObject root = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), JsonObject.class);
            if (root != null && root.has("debug_hud")) {
                debugHud = root.get("debug_hud").getAsBoolean();
            }
        } catch (Exception ex) {
            Multibody.LOGGER.warn("[multibody] client config load failed, using defaults", ex);
        }
    }

    private static void saveClientConfig() {
        try {
            JsonObject root = new JsonObject();
            root.addProperty("debug_hud", debugHud);
            Path file = clientConfigFile();
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(root), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            Multibody.LOGGER.warn("[multibody] client config save failed", ex);
        }
    }
}