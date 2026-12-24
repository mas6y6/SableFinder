package com.mas6y6.sablefinder.networking;

import com.mas6y6.sablefinder.SableFinder;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.Objects;
import java.util.UUID;

public record SearchFiltersDataRequestPacket(UUID requestId) implements RequestPayload<SearchFiltersDataResponsePacket> {
    public static final Type<SearchFiltersDataRequestPacket> TYPE = new CustomPacketPayload.Type<>(
            ResourceLocation.fromNamespaceAndPath("sablefinder", "search_filters_data_request")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, SearchFiltersDataRequestPacket> STREAM_CODEC = StreamCodec.composite(
            UUIDUtil.STREAM_CODEC,
            SearchFiltersDataRequestPacket::requestId,
            SearchFiltersDataRequestPacket::new
    );

    @Override public Type<SearchFiltersDataResponsePacket> responseType() {
        return SearchFiltersDataResponsePacket.TYPE;
    }

    @Override public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handleServer(SearchFiltersDataRequestPacket packet,IPayloadContext context) {
        context.enqueueWork(() -> {
            var data = new CompoundTag();

            var dimensionList = new ListTag();
            Objects.requireNonNull(SableFinder.getServer())
                    .getAllLevels()
                    .forEach(level -> {
                        dimensionList.add(
                                StringTag.valueOf(level.dimension().location().toString())
                        );
                    });
            data.put("dimensions", dimensionList);

            context.reply(new SearchFiltersDataResponsePacket(packet.requestId, data));
        });
    }
}
