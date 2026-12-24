package com.mas6y6.sablefinder.networking.simulated;

import com.mas6y6.sablefinder.SableFinder;
import com.mas6y6.sablefinder.mixininterface.ISableFinder$PhysicsStaffServerHandler;
import com.mas6y6.sablefinder.networking.RequestPayload;
import com.mas6y6.sablefinder.networking.SableContraptionResponsePacket;
import com.mas6y6.sablefinder.sable.ExtraSableContraptionData;
import com.mas6y6.sablefinder.sable.SableContraptionData;
import com.mas6y6.sablefinder.sable.SableUtils;
import com.mas6y6.sablefinder.compat.SimulatedCompat;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public record SetContraptionLockPacket(UUID requestId, UUID contraptionId, boolean locked)
        implements RequestPayload<SableContraptionResponsePacket> {

    public static final CustomPacketPayload.Type<SetContraptionLockPacket> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(SableFinder.MODID, "simulated_compact_set_contraption_lock"));

    public static final StreamCodec<ByteBuf, SetContraptionLockPacket> STREAM_CODEC =
            StreamCodec.composite(
                    UUIDUtil.STREAM_CODEC,
                    SetContraptionLockPacket::requestId,
                    UUIDUtil.STREAM_CODEC,
                    SetContraptionLockPacket::contraptionId,
                    ByteBufCodecs.BOOL,
                    SetContraptionLockPacket::locked,
                    SetContraptionLockPacket::new
            );

    @Override
    public @NotNull CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    @Override
    public CustomPacketPayload.@NotNull Type<SableContraptionResponsePacket> responseType() {
        return SableContraptionResponsePacket.TYPE;
    }

    public static void handleServer(@NotNull SetContraptionLockPacket packet, @NotNull IPayloadContext iPayloadContext) {
        iPayloadContext.enqueueWork(() -> {
            if (!(iPayloadContext.player() instanceof ServerPlayer player)) {
                return;
            }

            final MinecraftServer server = player.serverLevel().getServer();

            if (!SimulatedCompat.isInstalled()) {
                SableFinder.LOGGER.warn("Cannot {} contraption {}: Simulated is not installed on this server",
                        packet.locked() ? "lock" : "unlock", packet.contraptionId());
            } else {
                final ISableFinder$PhysicsStaffServerHandler handler = SimulatedCompat.getInstance()
                        .orElseThrow()
                        .getPhysicsStaffServerHandler(server);

                if (handler == null) {
                    SableFinder.LOGGER.warn("Cannot {} contraption {}: no physics staff handler for this server",
                            packet.locked() ? "lock" : "unlock", packet.contraptionId());
                } else if (packet.locked()) {
                    handler.sableFinder$lockContraption(packet.contraptionId());
                } else {
                    handler.sableFinder$unlockContraption(packet.contraptionId());
                }
            }

            SableUtils.getContraptionAsync(server, packet.contraptionId(), Optional.of(player)).whenComplete((contraption, error) -> {
                if (error != null) {
                    SableFinder.LOGGER.error("An error occurred while loading contraption {} after a lock change for player {}",
                            packet.contraptionId(), player.getName().getString(), error);
                    return;
                }

                if (contraption != null && server.isRunning()) {
                    // Lock only flips the locked flag; everything else stays the same. Override the
                    // cached value so the reply (and the server record cache) stay current without
                    // rescanning storage.
                    final ExtraSableContraptionData extraData = contraption.extraData();
                    final ExtraSableContraptionData updatedExtraData = extraData.withSimulatedData(
                            Objects.requireNonNull(extraData.simulatedData())
                                    .withLocked(packet.locked())
                    );
                    final SableContraptionData updated = contraption.withExtraData(updatedExtraData);
                    SableUtils.updateCachedContraption(updated);

                    server.execute(() -> iPayloadContext.reply(new SableContraptionResponsePacket(packet.requestId(), updated)));
                }
            });
        });
    }
}