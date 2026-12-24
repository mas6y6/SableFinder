package com.mas6y6.sablefinder.networking;

import com.mas6y6.sablefinder.SableFinder;
import com.mas6y6.sablefinder.SableFinderClient;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Drives the top-of-screen progress bar. The server sends active=true when a scan or search
 * begins and active=false when it finishes; the label is shown beside the bar.
 */
public record ClientScanProgressPacket(boolean active, Component label) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<ClientScanProgressPacket> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(SableFinder.MODID, "scan_progress"));

    public static final StreamCodec<RegistryFriendlyByteBuf, ClientScanProgressPacket> STREAM_CODEC =
            StreamCodec.composite(
                    net.minecraft.network.codec.ByteBufCodecs.BOOL, ClientScanProgressPacket::active,
                    ComponentSerialization.STREAM_CODEC, ClientScanProgressPacket::label,
                    ClientScanProgressPacket::new
            );

    @Override
    public @NotNull CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void send(@Nullable ServerPlayer player, boolean active, @NotNull Component label) {
        if (player == null) {
            return;
        }
        PacketDistributor.sendToPlayer(player, new ClientScanProgressPacket(active, label));
    }

    public static void handleClient(@NotNull ClientScanProgressPacket packet, @NotNull IPayloadContext iPayloadContext) {
        iPayloadContext.enqueueWork(() -> {
            if (packet.active()) {
                SableFinderClient.setScanProgress(packet.label());
            } else {
                SableFinderClient.clearScanProgress();
            }
        });
    }
}
