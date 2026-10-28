package dev.lx.multibody.command;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.lx.multibody.Multibody;
import dev.lx.multibody.fake.FakePlayerManager;
import dev.lx.multibody.session.MultibodyCapacity;
import dev.lx.multibody.session.MultibodyHunger;
import dev.lx.multibody.session.MultibodySession;
import dev.lx.multibody.session.MultibodySessions;
import dev.lx.multibody.session.MultibodySettings;
import dev.lx.multibody.session.SwitchMode;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;

import java.util.List;

/** /multibody：enable / disable / interval / switch / status（M2a：满属性轮转，均分在 M2b） */
public final class MultibodyCommand {
    private static final int MAX_BODIES = 8;
    private static final int DEFAULT_INTERVAL_SEC = 15;

    private MultibodyCommand() {}

    public static void register(com.mojang.brigadier.CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("multibody")
            .then(Commands.literal("enable")
                .then(Commands.argument("count", IntegerArgumentType.integer(1, MAX_BODIES))
                    .executes(MultibodyCommand::enable)))
            .then(Commands.literal("count")
                .then(Commands.argument("count", IntegerArgumentType.integer(1, MAX_BODIES))
                    .executes(MultibodyCommand::count)))
            .then(Commands.literal("disable")
                .executes(MultibodyCommand::disable))
            .then(Commands.literal("interval")
                .then(Commands.literal("fixed")
                    .then(Commands.argument("seconds", IntegerArgumentType.integer(1, 600))
                        .executes(MultibodyCommand::intervalFixed)))
                .then(Commands.literal("random")
                    .then(Commands.argument("minSeconds", IntegerArgumentType.integer(1, 600))
                        .then(Commands.argument("maxSeconds", IntegerArgumentType.integer(1, 600))
                            .executes(MultibodyCommand::intervalRandom)))))
            .then(Commands.literal("switch")
                .executes(MultibodyCommand::switchNow))
            .then(Commands.literal("revive")
                .then(Commands.literal("on").executes(ctx -> setRevive(ctx)))
                .then(Commands.literal("off").executes(ctx -> setRevive(ctx))))
            .then(Commands.literal("damagepull")
                .then(Commands.literal("on").executes(ctx -> setDamagePull(ctx)))
                .then(Commands.literal("off").executes(ctx -> setDamagePull(ctx))))
            .then(Commands.literal("reset")
                .executes(MultibodyCommand::reset))
            .then(Commands.literal("status")
                .executes(MultibodyCommand::status)));
    }

    private static int enable(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        int count = IntegerArgumentType.getInteger(ctx, "count");
        try {
            if (!ensureSurvival(player, ctx)) {
                return 0;
            }
            if (MultibodySessions.has(player.getUUID())) {
                ctx.getSource().sendFailure(Component.literal("已有启用中的多身会话，请先 /multibody disable"));
                return 0;
            }
            if (count <= 1) {
                ctx.getSource().sendSuccess(() -> Component.literal("1 具身体 = 无分身，未启用"), false);
                return 1;
            }
            // 手动 enable = 全新会话：作废可能残留的挂起快照，免得上线时被旧会话顶掉
            dev.lx.multibody.session.MultibodyPersist.forget(ctx.getSource().getServer(), player.getUUID());
            List<FakePlayerManager.FakeEntry> fakes = FakePlayerManager.spawnBodies(player, ctx.getSource().getServer(), count - 1);
            SwitchMode mode = MultibodySettings.loadOrDefault(ctx.getSource().getServer(), player.getUUID(), SwitchMode.fixed(DEFAULT_INTERVAL_SEC));
            MultibodySession session = new MultibodySession(player, fakes, mode);
            session.setRevive(MultibodySettings.loadReviveOrDefault(ctx.getSource().getServer(), player.getUUID(), true));
            session.setDamagePull(MultibodySettings.loadDamagePullOrDefault(ctx.getSource().getServer(), player.getUUID(), true));
            MultibodySessions.create(session);
            session.split();
            ctx.getSource().sendSuccess(() -> Component.literal(
                "已生成 " + (count - 1) + " 具分身，属性已均分为 1/" + count
                    + "；周期 " + mode.describe() + "（/multibody interval 改周期，按世界记忆）"), false);
            return 1;
        } catch (Throwable t) {
            Multibody.LOGGER.error("[multibody] /multibody enable {} failed", count, t);
            ctx.getSource().sendFailure(Component.literal("enable 失败：" + t.getClass().getName() + ": " + t.getMessage()));
            return 0;
        }
    }

    /** 均分语义在创造 / 旁观下没有意义：enable 与 count 共用这道门 */
    private static boolean ensureSurvival(ServerPlayer player, CommandContext<CommandSourceStack> ctx) {
        GameType gameType = player.gameMode.getGameModeForPlayer();
        if (gameType != GameType.SURVIVAL && gameType != GameType.ADVENTURE) {
            ctx.getSource().sendFailure(Component.literal("仅生存 / 冒险模式可启用多身（均分语义在创造下无意义）"));
            return false;
        }
        return true;
    }

    /**
     * /multibody count <n>：**回收 → 重新摊分**（DESIGN §3）。
     * 与 disable + enable 的区别：周期与死亡路线保持原样，且不走「落盘成原版默认值」那一步。
     * n = 1 等价于关闭；当前没有会话时等价于 enable（照样能一把开到 n 身）。
     */
    private static int count(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        MinecraftServer server = ctx.getSource().getServer();
        int n = IntegerArgumentType.getInteger(ctx, "count");
        // carry 提到 try 外面：中途任何一步抛异常都要能把还没发下去的物品还回玩家
        List<net.minecraft.world.item.ItemStack> carry = new java.util.ArrayList<>();
        try {
            if (!ensureSurvival(player, ctx)) {
                return 0;
            }
            MultibodySession old = MultibodySessions.get(player.getUUID());
            SwitchMode mode = old != null
                ? old.mode()
                : MultibodySettings.loadOrDefault(server, player.getUUID(), SwitchMode.fixed(DEFAULT_INTERVAL_SEC));
            boolean revive = old != null
                ? old.revive()
                : MultibodySettings.loadReviveOrDefault(server, player.getUUID(), true);
            boolean damagePull = old != null
                ? old.damagePull()
                : MultibodySettings.loadDamagePullOrDefault(server, player.getUUID(), true);
            // ① 先把所有身体的主栏物品收到手里（跳过占位符）——
            //    否则 mergeBack 会把它们塞进一个临时合并的大背包，装不下的当场掉地再被捡回，
            //    多一道溢出/回捡的中间态（用户实测：count 后物品有零星丢失/错位）。
            if (old != null) {
                List<ServerPlayer> oldBodies = new java.util.ArrayList<>();
                oldBodies.add(player);
                for (FakePlayerManager.FakeEntry e : old.fakes()) {
                    oldBodies.add(e.player());
                }
                for (ServerPlayer body : oldBodies) {
                    var inv = body.getInventory();
                    for (int i = 0; i < 36; i++) {
                        net.minecraft.world.item.ItemStack s = inv.getItem(i);
                        if (s.isEmpty()) {
                            continue;
                        }
                        inv.setItem(i, net.minecraft.world.item.ItemStack.EMPTY);
                        if (!MultibodyCapacity.isPlaceholder(s)) {
                            carry.add(s);
                        }
                    }
                }
            }
            // ② 回收：合并回真身（mergeBack 用旧会话的「启用前基值」封顶，这里不能重建会话）
            if (old != null) {
                MultibodySessions.remove(player.getUUID(), server);
            } else {
                dev.lx.multibody.session.MultibodyPersist.forget(server, player.getUUID());
            }
            if (n <= 1) {
                // n=1 不走 split：carry 只活在局部变量里，必须自己放回去
                // （1.2.1 实测 bug：count 1 物品全消失，就是漏了这一步）
                restoreCarry(player, carry);
                MultibodyCapacity.enforce(player);
                ctx.getSource().sendSuccess(() -> Component.literal(
                    "已回收为 1 具身体（份额合并回原版值）"), false);
                return 1;
            }
            // ③ 重新生成 n-1 具并按新份数摊分（split 会按「当前真身值」重新算 pre 并均分）
            List<FakePlayerManager.FakeEntry> fakes = FakePlayerManager.spawnBodies(player, server, n - 1);
            MultibodySession session = new MultibodySession(player, fakes, mode);
            session.setRevive(revive);
            session.setDamagePull(damagePull);
            MultibodySessions.create(session);
            session.splitWith(carry);
            carry.clear(); // 已全部发下去，别让 catch 兜底重复发一次
            MultibodySettings.putRevive(server, player.getUUID(), revive);
            MultibodySettings.putDamagePull(server, player.getUUID(), damagePull);
            ctx.getSource().sendSuccess(() -> Component.literal(
                "已重新摊分为 " + n + " 具身体（1/" + n + " 份）；周期 " + mode.describe()), false);
            return 1;
        } catch (Throwable t) {
            // 兜底：还没发下去的物品还给玩家，宁可塞回身上也不能丢
            try {
                restoreCarry(player, carry);
                MultibodyCapacity.enforce(player);
            } catch (Throwable restore) {
                Multibody.LOGGER.error("[multibody] count: restore carry failed", restore);
            }
            Multibody.LOGGER.error("[multibody] /multibody count {} failed", n, t);
            ctx.getSource().sendFailure(Component.literal("count 失败：" + t.getClass().getName() + ": " + t.getMessage()));
            return 0;
        }
    }

    /** 把暂存物品塞回背包（走 placeItemBackInInventory：真塞不下才会掉脚下，不会凭空消失） */
    private static void restoreCarry(ServerPlayer player, List<net.minecraft.world.item.ItemStack> carry) {
        for (net.minecraft.world.item.ItemStack s : carry) {
            if (!s.isEmpty()) {
                player.getInventory().placeItemBackInInventory(s, net.minecraft.util.Prediction.SERVER_ONLY);
            }
        }
        carry.clear();
    }

    private static int disable(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        try {
            if (!MultibodySessions.has(player.getUUID())) {
                ctx.getSource().sendFailure(Component.literal("当前没有启用中的多身会话"));
                return 0;
            }
            MultibodySessions.remove(player.getUUID(), ctx.getSource().getServer());
            ctx.getSource().sendSuccess(() -> Component.literal("多身会话已关闭，分身已移除"), false);
            return 1;
        } catch (Throwable t) {
            Multibody.LOGGER.error("[multibody] /multibody disable failed", t);
            ctx.getSource().sendFailure(Component.literal("disable 失败：" + t.getClass().getName() + ": " + t.getMessage()));
            return 0;
        }
    }

    private static int intervalFixed(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        int seconds = IntegerArgumentType.getInteger(ctx, "seconds");
        SwitchMode mode = SwitchMode.fixed(seconds);
        MultibodySession session = MultibodySessions.get(player.getUUID());
        if (session != null) {
            session.setMode(mode);
        }
        MultibodySettings.putInterval(ctx.getSource().getServer(), player.getUUID(), mode);
        final boolean applied = session != null;
        ctx.getSource().sendSuccess(() -> Component.literal(
            "切换周期：" + mode.describe() + (applied ? "（已生效）" : "（已保存，enable 时生效）")), false);
        return 1;
    }

    private static int intervalRandom(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        int min = IntegerArgumentType.getInteger(ctx, "minSeconds");
        int max = IntegerArgumentType.getInteger(ctx, "maxSeconds");
        if (min > max) {
            ctx.getSource().sendFailure(Component.literal("min 必须 ≤ max"));
            return 0;
        }
        SwitchMode mode = SwitchMode.random(min, max);
        MultibodySession session = MultibodySessions.get(player.getUUID());
        if (session != null) {
            session.setMode(mode);
        }
        MultibodySettings.putInterval(ctx.getSource().getServer(), player.getUUID(), mode);
        final boolean applied = session != null;
        ctx.getSource().sendSuccess(() -> Component.literal(
            "切换周期：" + mode.describe() + (applied ? "（已生效）" : "（已保存，enable 时生效）")), false);
        return 1;
    }

    private static int switchNow(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        MultibodySession session = sessionOf(ctx);
        if (session == null) {
            return 0;
        }
        session.switchToNext();
        session.rearm();
        return 1;
    }

    /** 调试/修复用：四项属性重置原版默认 + 清除本玩家全部分身的落盘残留（仅无会话时可用） */
    private static int reset(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        MinecraftServer server = ctx.getSource().getServer();
        if (MultibodySessions.has(player.getUUID())) {
            ctx.getSource().sendFailure(Component.literal("会话启用中——先 /multibody disable 再重置（避免与均分语义打架）"));
            return 0;
        }
        player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH).setBaseValue(20.0);
        player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED).setBaseValue(0.10);
        player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.BLOCK_INTERACTION_RANGE).setBaseValue(4.5);
        player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ENTITY_INTERACTION_RANGE).setBaseValue(3.0);
        player.setHealth(player.getMaxHealth());
        MultibodyHunger.clear(player.getUUID());
        MultibodySettings.putHungerCap(server, player.getUUID(), 20);
        MultibodyCapacity.clear(player.getUUID());
        MultibodySettings.putCapacity(server, player.getUUID(), 36.0);
        MultibodyCapacity.enforce(player);
        // 挂起快照一并作废：否则下次进世界又被旧会话顶回去
        dev.lx.multibody.session.MultibodyPersist.forget(server, player.getUUID());
        int purged = purgeFakeData(server, player.getUUID());
        final int count = purged;
        ctx.getSource().sendSuccess(() -> Component.literal(
            "属性/饥饿上限/背包容量已重置为原版默认；分身残留数据清除 " + count + " 个文件"), false);
        return 1;
    }

    /** 分身 .dat 是孤儿档的源头（确定性 UUID 逐槽清除：playerdata / advancements / stats） */
    private static int purgeFakeData(MinecraftServer server, java.util.UUID owner) {
        java.nio.file.Path dataDir = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.PLAYER_DATA_DIR);
        java.nio.file.Path advDir = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.PLAYER_ADVANCEMENTS_DIR);
        java.nio.file.Path statsDir = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.PLAYER_STATS_DIR);
        int purged = 0;
        for (int slot = 1; slot <= 8; slot++) {
            java.util.UUID fake = FakePlayerManager.fakeUuidOf(owner, slot);
            purged += deleteIfExists(dataDir.resolve(fake + ".dat"));
            purged += deleteIfExists(advDir.resolve(fake + ".json"));
            purged += deleteIfExists(statsDir.resolve(fake + ".json"));
        }
        return purged;
    }

    private static int deleteIfExists(java.nio.file.Path path) {
        try {
            return java.nio.file.Files.deleteIfExists(path) ? 1 : 0;
        } catch (Exception e) {
            Multibody.LOGGER.warn("[multibody] purge failed: {}", path, e);
            return 0;
        }
    }

    /**
     * 死亡路线默认值：on=复活 / off=阵亡。
     * 与 interval 同待遇——**随时可写**（无会话则存档，enable 时生效），
     * 1.0.0 的 bug 是必须先有会话才能写，且关会话不落盘（用户 2026-10-27 指出）。
     */
    private static int setRevive(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        boolean flag = ctx.getInput().trim().endsWith(" on");
        MultibodySession session = MultibodySessions.get(player.getUUID());
        if (session != null) {
            session.setRevive(flag);
        }
        MultibodySettings.putRevive(ctx.getSource().getServer(), player.getUUID(), flag);
        final boolean applied = session != null;
        ctx.getSource().sendSuccess(() -> Component.literal(
            "死亡路线：" + (flag ? "复活（轮到它时在存档点回归）" : "阵亡（掉落属性残渣，可拾取继承一半）")
                + (applied ? "（已生效，仅影响后续死亡）" : "（已保存，enable 时生效）")), false);
        return 1;
    }

    /**
     * 受伤救场开关：on = 闲置分身受伤时把控制权拽过去（DESIGN §5 默认）/ off = 完全不拉人。
     * 与 interval / revive 同待遇——**随时可写**（无会话则存档，enable 时生效）。
     */
    private static int setDamagePull(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        boolean flag = ctx.getInput().trim().endsWith(" on");
        MultibodySession session = MultibodySessions.get(player.getUUID());
        if (session != null) {
            session.setDamagePull(flag);
        }
        MultibodySettings.putDamagePull(ctx.getSource().getServer(), player.getUUID(), flag);
        final boolean applied = session != null;
        ctx.getSource().sendSuccess(() -> Component.literal(
            (flag ? "受伤救场：开（闲置分身被攻击时把控制权拽过去）" : "受伤救场：关（被攻击不切视角，照常在计时器到点时轮转）")
                + (applied ? "（已生效）" : "（已保存，enable 时生效）")), false);
        return 1;
    }

    private static int status(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        MultibodySession session = MultibodySessions.get(player.getUUID());
        if (session == null) {
            ctx.getSource().sendSuccess(() -> Component.literal("当前无多身会话"), false);
            return 1;
        }
        ctx.getSource().sendSuccess(() -> Component.literal(String.format(
            "会话：%d 具分身 + %d 待复活 | 死亡路线：%s | 受伤救场：%s | 周期 %s | 距下次切换 %ds",
            session.fakes().size(), session.revivings().size(),
            session.revive() ? "复活" : "阵亡",
            session.damagePull() ? "开" : "关",
            session.mode().describe(), session.secondsUntilSwitch())), false);
        List<FakePlayerManager.FakeEntry> fakes = session.fakes();
        for (int i = 0; i < fakes.size(); i++) {
            final int idx = i;
            ServerPlayer f = fakes.get(i).player();
            ctx.getSource().sendSuccess(() -> Component.literal(String.format(
                "分身 %d：%s | %s (%.0f, %.0f, %.0f) | 血 %.1f/%.1f | 饥饿 %d/%d",
                idx + 1,
                f.getGameProfile().name(),
                f.level().dimension().identifier(),
                f.getX(), f.getY(), f.getZ(),
                f.getHealth(),
                f.getMaxHealth(),
                f.getFoodData().getFoodLevel(),
                dev.lx.multibody.session.MultibodyHunger.capOf(f))), false);
        }
        return fakes.size();
    }

    private static MultibodySession sessionOf(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        MultibodySession session = MultibodySessions.get(player.getUUID());
        if (session == null) {
            ctx.getSource().sendFailure(Component.literal("当前没有启用中的多身会话（/multibody enable <1-8>）"));
        }
        return session;
    }
}
