package com.mas6y6.sablefinder.client;

import com.mas6y6.sablefinder.networking.SableContraptionListResponsePacket;
import com.mas6y6.sablefinder.networking.SableContraptionResponsePacket;
import com.mas6y6.sablefinder.networking.PacketRequests;
import com.mas6y6.sablefinder.networking.SableContraptionListRequestPacket;
import com.mas6y6.sablefinder.networking.SableContraptionRequestPacket;
import com.mas6y6.sablefinder.networking.SearchForContraptionsRequestPacket;
import com.mas6y6.sablefinder.networking.SearchForContraptionsResponsePacket;
import com.mas6y6.sablefinder.networking.SearchFiltersDataRequestPacket;
import com.mas6y6.sablefinder.networking.SearchFiltersDataResponsePacket;
import com.mas6y6.sablefinder.networking.simulated.SetContraptionLockPacket;
import com.mas6y6.sablefinder.sable.SableContraptionData;
import com.mas6y6.sablefinder.search.SearchFilters;
import net.minecraft.nbt.CompoundTag;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;


public final class SableContraptionClient {
    private static final String VERSION_MISMATCH_MESSAGE =
            "Refusing to contact the server: client and server SableFinder versions differ";

    private SableContraptionClient() {
    }

    private static @NotNull <T> CompletableFuture<T> blocked() {
        final CompletableFuture<T> future = new CompletableFuture<>();
        future.completeExceptionally(new IllegalStateException(VERSION_MISMATCH_MESSAGE));
        return future;
    }

    public static @NotNull CompletableFuture<SableContraptionData> requestContraption(UUID contraptionId) {
        return requestContraption(contraptionId, false);
    }

    /**
     * Forces a fresh storage scan for a single contraption (bypasses the record cache). Used by
     * the dedicated "reload contraption" button.
     */
    public static @NotNull CompletableFuture<SableContraptionData> requestContraptionFresh(UUID contraptionId) {
        return requestContraption(contraptionId, true);
    }

    private static @NotNull CompletableFuture<SableContraptionData> requestContraption(UUID contraptionId, boolean forceFresh) {
        if (!ClientPayloadHandler.allowOperation()) {
            return blocked();
        }

        return PacketRequests.sendToServer(new SableContraptionRequestPacket(PacketRequests.newId(), contraptionId, forceFresh))
                .thenApply(SableContraptionResponsePacket::contraption);
    }

    public static @NotNull CompletableFuture<CompoundTag> requestContraptionList() {
        return requestContraptionList(false);
    }

    public static @NotNull CompletableFuture<CompoundTag> requestContraptionList(boolean byRecord) {
        if (!ClientPayloadHandler.allowOperation()) {
            return blocked();
        }

        return PacketRequests.sendToServer(new SableContraptionListRequestPacket(PacketRequests.newId(), byRecord))
                .thenApply(SableContraptionListResponsePacket::sableContraptions);
    }

    public static @NotNull CompletableFuture<SableContraptionData> setLocked(UUID contraptionId, boolean locked) {
        if (!ClientPayloadHandler.allowOperation()) {
            return blocked();
        }

        return PacketRequests.sendToServer(new SetContraptionLockPacket(PacketRequests.newId(), contraptionId, locked))
                .thenApply(SableContraptionResponsePacket::contraption);
    }

    /**
     * Runs a filtered search on the server and returns a handle for the result.
     * The handle keeps the request id so the search can be cancelled.
     */
    public static @NotNull SearchRequest search(SearchFilters filters) {
        return search(filters, false);
    }

    public static @NotNull SearchRequest search(SearchFilters filters, boolean byRecord) {
        final UUID requestId = PacketRequests.newId();

        final CompletableFuture<CompoundTag> future = ClientPayloadHandler.allowOperation()
                ? PacketRequests.sendToServer(new SearchForContraptionsRequestPacket(requestId, filters, byRecord))
                        .thenApply(SearchForContraptionsResponsePacket::contraptions)
                : blocked();

        return new SearchRequest(requestId, future);
    }

    public static @NotNull CompletableFuture<SearchFiltersDataResponsePacket> requestSearchFilters() {
        if (!ClientPayloadHandler.allowOperation()) {
            return blocked();
        }

        return PacketRequests.sendToServer(new SearchFiltersDataRequestPacket(PacketRequests.newId()));
    }
}
