package com.mas6y6.sablefinder.networking;

import com.mas6y6.sablefinder.SableFinder;
import com.mas6y6.sablefinder.sable.SableUtils;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import com.mas6y6.sablefinder.sable.SableContraptionData;

public record SableContraptionRequestPacket(UUID requestId, UUID contraptionId, boolean forceFresh)
        implements RequestPayload<SableContraptionResponsePacket> {
    public static final CustomPacketPayload.Type<SableContraptionRequestPacket> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(SableFinder.MODID, "request_contraption"));

    public static final StreamCodec<ByteBuf, SableContraptionRequestPacket> STREAM_CODEC = StreamCodec.composite(
            UUIDUtil.STREAM_CODEC,
            SableContraptionRequestPacket::requestId,
            UUIDUtil.STREAM_CODEC,
            SableContraptionRequestPacket::contraptionId,
            ByteBufCodecs.BOOL,
            SableContraptionRequestPacket::forceFresh,
            SableContraptionRequestPacket::new
    );

    @Override
    public @NotNull CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    @Override
    public CustomPacketPayload.@NotNull Type<SableContraptionResponsePacket> responseType() {
        return SableContraptionResponsePacket.TYPE;
    }

    public static void handleServer(@NotNull SableContraptionRequestPacket packet, @NotNull IPayloadContext iPayloadContext) {
        iPayloadContext.enqueueWork(() -> {
            if (!(iPayloadContext.player() instanceof ServerPlayer player)) {
                return;
            }

            final MinecraftServer server = player.serverLevel().getServer();
            final Optional<ServerPlayer> requester = Optional.of(player);

            final CompletableFuture<SableContraptionData> future;
            if (packet.forceFresh()) {
                // Dedicated reload: bypass the record cache and scan storage for the latest data.
                future = SableUtils.getContraptionFresh(server, packet.contraptionId(), requester);
            } else {
                future = SableUtils.getContraptionAsync(server, packet.contraptionId(), requester);
            }

            future.whenComplete((contraption, error) -> {
                if (error != null) {
                    SableFinder.LOGGER.error("An error occurred while loading contraption {} for player {}",
                            packet.contraptionId(), player.getName().getString(), error);
                    return;
                }

                if (contraption != null && server.isRunning()) {
                    server.execute(() -> iPayloadContext.reply(new SableContraptionResponsePacket(packet.requestId(), contraption)));
                }
            });
        });
    }
}
