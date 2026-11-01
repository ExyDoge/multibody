package dev.lx.multibody;

import dev.lx.multibody.command.MultibodyCommand;
import dev.lx.multibody.fake.FakePlayerManager;
import dev.lx.multibody.net.MultibodyServerNet;
import dev.lx.multibody.session.MultibodyCapacity;
import dev.lx.multibody.session.MultibodySession;
import dev.lx.multibody.session.MultibodySessions;
import dev.lx.multibody.session.MultibodyFall;
import dev.lx.multibody.session.MultibodyHunger;
import dev.lx.multibody.session.MultibodyPersist;
import dev.lx.multibody.session.MultibodySettings;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class Multibody implements ModInitializer {
    public static final String MOD_ID = "multibody";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
            MultibodyCommand.register(dispatcher));
        // 客户端 companion 的 payload 注册 + 动作接收（原版客户端 canSend=false，静默跳过）
        MultibodyServerNet.register();
        // ⚠ 注册顺序即语义（1.8.8 实测 D5 第二轮）：
        //   假人的物理只在 FakePlayerManager::tick 里跑（它驱动 handler.tick → doTick → travel），
        //   travel 会把挨打那一刻写进 deltaMovement 的**击退速度当 tick 消耗成位移**。
        //   原来 tickAll 排在它后面 → 救场换身时拿到的是"已经被走掉的残速"，客户端看到的是
        //   "位移发生在分身身上，主视角没被击飞"（救场=off 时没人换身，所以击退照常）。
        //   → 会话 tick（含 pendingPull 执行）必须排在假人 tick **之前**，
        //     这样换身拿到的是完整击退速度，再由 swapPlayerState 发给客户端。
        ServerTickEvents.END_SERVER_TICK.register(MultibodySessions::tickAll);
        ServerTickEvents.END_SERVER_TICK.register(FakePlayerManager::tick);
        // **每 tick** 给所有玩家推一次状态：HUD 饥饿读数靠它刷新。
        // 原版血/饥饿同步本身就是每 tick 发的（ClientboundSetHealthPacket），几十字节的包
        // 单机/小服完全可以忽略；每秒一次会有肉眼可见的迟滞（用户实测吃东西后数字不跟手）。
        // ⚠ 不能只推「有会话的玩家」：reset / disable 之后会话没了，客户端会永远停在
        //   上一份快照上（1.7.5 实测：reset 回原版值后 HUD 仍显示旧的「饥饿 3/3」）。
        //   原版客户端 canSend=false 自动跳过，所以常态只是一次空检查；包很小（几十字节）。
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            for (ServerPlayer online : server.getPlayerList().getPlayers()) {
                MultibodyServerNet.push(online);
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(MultibodyCapacity::tickAll);
        // config 每次进世界重读：改 config/multibody.json 重进世界即生效，不必重启游戏
        ServerLifecycleEvents.SERVER_STARTING.register(server -> MultibodyConfig.reload());
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            // 逐会话挂起：状态进各身体的 playerdata + 元信息 JSON，下次启动/进世界恢复（§9）
            MultibodySessions.suspendAll(server);
            FakePlayerManager.shutdown(server);
            MultibodyPersist.reset();
            dev.lx.multibody.session.RevivingSnapshot.reset();
            MultibodySettings.reset();
            MultibodyHunger.clearAll();
            MultibodyCapacity.clearAll();
            MultibodyFall.clearAll();
            dev.lx.multibody.session.MultibodyKnockback.clearAll();
        });
        // owner 中途退出世界：会话挂起（状态落盘、下次进世界原样恢复），不留悬空引用。
        // ⚠ DISCONNECT 回调跑在 Netty IO 线程上：挂起要动实体列表 / tab / 存盘，
        //   跨线程改服务端状态会与关服的清扫并发抢同一个 .dat（1.1.3 实测刷 FileAlreadyExists）→ 切回主线程。
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            java.util.UUID owner = handler.player.getUUID();
            MultibodyServerNet.forget(owner); // 清推送缓存，防 UUID 复用时误判"没变化"
            server.execute(() -> MultibodySessions.onOwnerDisconnect(owner, server));
        });
        // owner 进世界：若有挂起的会话就重建假人续上（同样切主线程，等 placeNewPlayer 收尾）
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer player = handler.player;
            if (FakePlayerManager.isFake(player.getUUID())) {
                return;
            }
            server.execute(() -> MultibodyPersist.restore(player, server));
        });
        ServerPlayerEvents.AFTER_RESPAWN.register(MultibodySessions::handleRespawn);
        // 受伤救场（玩法 1）：闲置分身受伤 → 控制权跳过去（致死/被格挡/零伤不触发）
        ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, baseDamage, damageTaken, blocked) -> {
            if (blocked || damageTaken <= 0 || !(entity instanceof ServerPlayer fake)) {
                return;
            }
            MultibodySession session = MultibodySessions.findByFake(fake);
            if (session != null) {
                session.onFakeDamaged(MultibodySessions.entryOf(session, fake), fake.level().getServer());
            }
        });
        LOGGER.info("[multibody] initialized");
    }
}
