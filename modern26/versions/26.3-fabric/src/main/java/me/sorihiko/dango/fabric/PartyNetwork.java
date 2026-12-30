package me.sorihiko.dango.fabric;

import me.sorihiko.dango.party.PartyNet;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * 一起听歌网络通道（兼容纯客户端、纯服务端、局域网与独立专服）：
 * 通道是可选的，未安装本 Mod 的玩家照常进服，完全不受影响。
 */
final class PartyNetwork {
    private PartyNetwork() {}

    record Frame(String data) implements CustomPacketPayload {
        static final Type<Frame> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dangomusic", "party"));
        static final StreamCodec<RegistryFriendlyByteBuf, Frame> CODEC = StreamCodec.of(
            (buf, frame) -> buf.writeUtf(frame.data(), 32767), buf -> new Frame(buf.readUtf(32767)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static boolean payloadRegistered;
    private static boolean serverRegistered;
    private static boolean clientRegistered;
    private static volatile MinecraftServer activeServer;

    private static void ensurePayload() {
        if (payloadRegistered) return;
        payloadRegistered = true;
        PayloadTypeRegistry.serverboundPlay().register(Frame.TYPE, Frame.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Frame.TYPE, Frame.CODEC);
    }

    static void registerServer() {
        if (serverRegistered) return;
        serverRegistered = true;
        ensurePayload();
        ServerLifecycleEvents.SERVER_STARTING.register(server -> activeServer = server);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            activeServer = null;
            PartyNet.serverStopped();
        });
        ServerPlayNetworking.registerGlobalReceiver(Frame.TYPE, (frame, context) ->
            PartyNet.serverReceived(context.player().getUUID(), frame.data()));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
            PartyNet.playerLeft(handler.getPlayer().getUUID()));

        // 确保纯服务端也能向玩家下发听歌房消息
        if (PartyNet.INSTANCE.getLink() == null) {
            PartyNet.INSTANCE.setLink(new PartyNet.Link() {
                @Override
                public boolean toServer(String frame) {
                    return false;
                }

                @Override
                public void toPlayer(UUID player, String frame) {
                    sendToPlayer(player, frame);
                }
            });
        }
    }

    static void registerClient() {
        if (clientRegistered) return;
        clientRegistered = true;
        registerServer();
        ClientPlayNetworking.registerGlobalReceiver(Frame.TYPE, (frame, context) ->
            PartyNet.clientReceived(frame.data()));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) ->
            PartyNet.clientDisconnected());
        PartyNet.INSTANCE.setLink(new PartyNet.Link() {
            @Override
            public boolean toServer(String frame) {
                if (!ClientPlayNetworking.canSend(Frame.TYPE)) return false;
                ClientPlayNetworking.send(new Frame(frame));
                return true;
            }

            @Override
            public void toPlayer(UUID player, String frame) {
                sendToPlayer(player, frame);
            }
        });
    }

    private static void sendToPlayer(UUID player, String frame) {
        MinecraftServer server = activeServer;
        if (server == null) return;
        ServerPlayer p = server.getPlayerList().getPlayer(player);
        if (p != null && ServerPlayNetworking.canSend(p, Frame.TYPE)) {
            ServerPlayNetworking.send(p, new Frame(frame));
        }
    }
}
