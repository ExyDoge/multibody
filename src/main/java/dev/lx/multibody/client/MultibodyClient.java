package dev.lx.multibody.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.lx.multibody.Multibody;
import dev.lx.multibody.net.MultibodyNetworking;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

/**
 * 客户端 companion（M4）：**控制面板**，不是 HUD。
 *
 * <p>触发方式两条，等价：快捷键（默认 M，可在按键设置里改）与客户端命令 `/multibodypanel`。
 * 面板只做「看 + 点」：显示各身体的血/饥饿/份数/倒计时，按钮发动作回服务端。
 * 服务端不主动推送——打开时请求一次、每次动作后服务端回推一次、面板每秒轮询一次。
 *
 * <p>⚠ 本类只能由 client entrypoint 加载（fabric.mod.json 的 `client` 项）。
 * 专用服务端没有这些类，混进通用侧会在类加载期炸。
 */
public final class MultibodyClient implements ClientModInitializer {
    /** 面板缓存：最近一次服务端快照（没有会话时也有一份 active=false） */
    private static MultibodyNetworking.StatePayload state = null;
    private static int pollTicks = 0;

    private static KeyMapping openPanelKey;

    @Override
    public void onInitializeClient() {
        openPanelKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "key.multibody.panel", InputConstants.Type.KEYBOARD, InputConstants.KEY_M, KeyMapping.Category.MISC));

        ClientPlayNetworking.registerGlobalReceiver(MultibodyNetworking.StatePayload.TYPE,
            (payload, context) -> context.client().execute(() -> {
                state = payload;
                if (Minecraft.getInstance().gui.screen() instanceof PanelScreen panel) {
                    panel.onState();
                }
            }));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openPanelKey.consumeClick()) {
                openPanel(client);
            }
            // 面板开着时每秒拉一次（倒计时是服务端算的，本地不自己倒数）
            if (client.gui.screen() instanceof PanelScreen && ++pollTicks >= 20) {
                pollTicks = 0;
                request();
            }
        });

        // 命令入口：快捷键被别的 mod 占了也能开
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) ->
            dispatcher.register(ClientCommands.literal("multibodypanel").executes(ctx -> {
                openPanel(Minecraft.getInstance());
                return 1;
            })));

        // 饥饿读数（M4-3）：分身后每具身体的饥饿上限只有 20/n，原版鸡腿画的是**百分比**
        // （同步值 = 绝对量/cap×20），份数一多看着掉得飞快、也读不出自己这一份还剩多少。
        // 这里**不动原版条**（图标/抖动/闪烁都留给原版），只在它右边补一行绝对读数 + 份数。
        // ⚠ 别用 replaceElement——那会把原版图标整个换掉，我画的只有文字。
        // ① 图标换成"按绝对饥饿画"（cap 小的时候一眼看出份小）
        HudElementRegistry.replaceElement(VanillaHudElements.FOOD_BAR, HungerBarElement::new);
        // ② 右边补一行精确读数（绝对量 + 份数）——图标只能到"半格"精度
        HudElementRegistry.attachElementAfter(VanillaHudElements.FOOD_BAR, id("hunger_readout"),
            new HungerReadoutElement());

        Multibody.LOGGER.info("[multibody] client initialized");
    }

    static void openPanel(Minecraft client) {
        if (client.player == null) {
            return; // 不在世界里
        }
        client.gui.setScreen(new PanelScreen());
        request();
    }

    static void request() {
        if (ClientPlayNetworking.canSend(MultibodyNetworking.ActionPayload.TYPE)) {
            ClientPlayNetworking.send(new MultibodyNetworking.ActionPayload(
                MultibodyNetworking.ActionPayload.ACTION_REFRESH, 0));
        }
    }

    /** 面板上的「改份数」：在当前份数与 1..8 之间循环，点一次发一次（简单但够用） */
    static void openEnablePicker() {
        MultibodyNetworking.StatePayload s = state;
        int current = s != null && s.active() ? s.bodies().size() : 1;
        int next = current >= 8 ? 1 : current + 1;
        sendAction(MultibodyNetworking.ActionPayload.ACTION_ENABLE, next);
    }

    static void sendAction(int action, int arg) {
        if (ClientPlayNetworking.canSend(MultibodyNetworking.ActionPayload.TYPE)) {
            ClientPlayNetworking.send(new MultibodyNetworking.ActionPayload(action, arg));
        }
    }

    static MultibodyNetworking.StatePayload state() {
        return state;
    }

    /** 供状态栏 / 其他客户端代码判断是否装了 companion */
    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath("multibody", path);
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
}
