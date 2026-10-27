package dev.lx.multibody;

import dev.lx.multibody.command.MultibodyCommand;
import dev.lx.multibody.fake.FakePlayerManager;
import dev.lx.multibody.session.MultibodyCapacity;
import dev.lx.multibody.session.MultibodySession;
import dev.lx.multibody.session.MultibodySessions;
import dev.lx.multibody.session.MultibodySettings;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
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
            FakePlayerManager.shutdown(server);
            MultibodySessions.clear();
            MultibodySettings.reset();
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
