package dev.lx.multibody.fake;

import io.netty.channel.ChannelFutureListener;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 假人的网络连接：没有真正的对端，所有出站包一律丢弃。
 * 只截获 keepalive challenge（26.3 的 keepConnectionAlive 每 tick 检查、15s 超时踢出），
 * 由 FakePlayerManager 每 tick 取出并回包，假人因此免疫超时。
 *
 * 26.3 Connection 的以下公开方法在 channel == null 时会 NPE / 挂起，
 * 必须覆写：setupInboundProtocol / setupOutboundProtocol（channel.writeAndFlush）、
 * disconnect（channel.close）、flushChannel；isConnected 基类按 channel 判定恒 false。
 */
public final class MockConnection extends Connection {
    private final Deque<Long> keepAliveChallenges = new ArrayDeque<>();
    private final Deque<ClientboundPlayerPositionPacket> teleports = new ArrayDeque<>();
    private boolean disconnected = false;

    public MockConnection() {
        // 服务端连接的"接收方向"是 SERVERBOUND（getSending() 反推出 CLIENTBOUND，与 placeNewPlayer 的协议装配一致）
        super(PacketFlow.SERVERBOUND);
    }

    /** 3 参是实现真身（1 参 / 2 参重载虚分派到这里），覆写它即可拦下全部出站流量 */
    @Override
    public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
        if (packet instanceof ClientboundKeepAlivePacket keepAlive) {
            this.keepAliveChallenges.add(keepAlive.getId());
        } else if (packet instanceof ClientboundPlayerPositionPacket position) {
            // 服务端传送（入场 / 换魂 TP）：记下 id + 目标位姿，代发 accept（26.3 的 accept 必须带位置）
            this.teleports.add(position);
        }
        // 其余一律丢弃
    }

    public Long pollKeepAliveChallenge() {
        return this.keepAliveChallenges.poll();
    }

    public ClientboundPlayerPositionPacket pollTeleport() {
        return this.teleports.poll();
    }

    /**
     * 丢弃尚未处理的传送包。
     * 为什么需要：placeNewPlayer 会发一个「传送到当前位」的包，我们每 tick 代发 accept，
     * 而 accept 会走 handlePlayerPositionChange 把玩家**搬回包里的坐标**。
     * 复活/换身之后我们已用 absSnapTo 把假人挪到别处，这个滞留包会在下一 tick 把它拽回去
     * （用户实测 ①：m2 和主视角都停在存档点上）。
     */
    public void clearPendingTeleports() {
        this.teleports.clear();
    }

    @Override
    public boolean isConnected() {
        return !this.disconnected;
    }

    @Override
    public boolean isMemoryConnection() {
        // PlayerChunkSender 按它选模式；本地内存模式最安全
        return true;
    }

    @Override
    public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> protocol, T packetListener) {
        // 基类实现会写 channel，no-op；我们不依赖 Connection.tick()（packetListener 字段保持空也无妨）
    }

    @Override
    public void setupOutboundProtocol(ProtocolInfo<?> protocol) {
        // 基类实现会写 channel，no-op
    }

    @Override
    public void flushChannel() {
        // 无 channel 可 flush
    }

    @Override
    public void disconnect(DisconnectionDetails details) {
        // 基类实现会 channel.close()（NPE）；这里只记状态
        this.disconnected = true;
    }
}
