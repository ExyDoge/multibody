package dev.lx.multibody;

import dev.lx.multibody.command.MultibodyCommand;
import dev.lx.multibody.fake.FakePlayerManager;
import dev.lx.multibody.session.MultibodyCapacity;
import dev.lx.multibody.session.MultibodySession;
import dev.lx.multibody.session.MultibodySessions;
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
        ServerTickEvents.END_SERVER_TICK.register(FakePlayerManager::tick);
        ServerTickEvents.END_SERVER_TICK.register(MultibodySessions::tickAll);
        ServerTickEvents.END_SERVER_TICK.register(MultibodyCapacity::tickAll);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            // 逐会话走 disable 同款回收（mergeBack → 真身带合并态存盘），再兜底清扫漏网假人
            MultibodySessions.closeAll(server);
            FakePlayerManager.shutdown(server);
            MultibodySettings.reset();
        });
        // owner 中途退出世界：会话完整回收（合并回真身后随原版存盘），不留悬空引用。
        // ⚠ DISCONNECT 回调跑在 Netty IO 线程上：拆会话要动实体列表 / tab / 存盘，
        //   跨线程改服务端状态会与关服的清扫并发抢同一个 .dat（1.1.3 实测刷 FileAlreadyExists）→ 切回主线程。
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            java.util.UUID owner = handler.player.getUUID();
            server.execute(() -> MultibodySessions.onOwnerDisconnect(owner, server));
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
