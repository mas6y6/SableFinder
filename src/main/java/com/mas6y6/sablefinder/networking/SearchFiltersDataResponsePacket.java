package com.mas6y6.sablefinder.networking;

import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.UUID;

public record SearchFiltersDataResponsePacket(UUID requestId, CompoundTag data) implements ResponsePayload {
    public static final StreamCodec<RegistryFriendlyByteBuf, SearchFiltersDataResponsePacket> STREAM_CODEC = StreamCodec.composite(
            UUIDUtil.STREAM_CODEC,
            SearchFiltersDataResponsePacket::requestId,
            ByteBufCodecs.COMPOUND_TAG,
            SearchFiltersDataResponsePacket::data,
            SearchFiltersDataResponsePacket::new
    );

    public static final Type<SearchFiltersDataResponsePacket> TYPE = new CustomPacketPayload.Type<>(
            ResourceLocation.fromNamespaceAndPath("sablefinder", "search_filters_data_response")
    );

    @Override public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handleClient(SearchFiltersDataResponsePacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            PacketRequests.complete(packet);
        });
    }
}
