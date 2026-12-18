package com.mas6y6.sablefinder.sable;

import com.mas6y6.sablefinder.SableFinder;
import com.mas6y6.sablefinder.config.ConfigServer;
import com.mas6y6.sablefinder.networking.ClientToastMessagePacket;
import com.mas6y6.sablefinder.simulated.SimulatedCompat;
import dev.ryanhcode.sable.api.SubLevelHelper;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.storage.HoldingSubLevel;
import dev.ryanhcode.sable.sublevel.storage.SubLevelOccupancySavedData;
import dev.ryanhcode.sable.sublevel.storage.SubLevelRemovalReason;
import dev.ryanhcode.sable.sublevel.storage.holding.GlobalSavedSubLevelPointer;
import dev.ryanhcode.sable.sublevel.storage.holding.SavedSubLevelPointer;
import dev.ryanhcode.sable.sublevel.storage.holding.SubLevelHoldingChunk;
import dev.ryanhcode.sable.sublevel.storage.holding.SubLevelHoldingChunkMap;
import dev.ryanhcode.sable.sublevel.storage.region.SubLevelRegionFile;
import dev.ryanhcode.sable.sublevel.storage.serialization.SubLevelData;
import dev.ryanhcode.sable.sublevel.storage.serialization.SubLevelSerializer;
import dev.ryanhcode.sable.sublevel.storage.serialization.SubLevelStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public class SableUtils {
    private static void report(@Nullable Optional<ServerPlayer> player, @NotNull Component message) {
        report(player, "sablefinder.message.warning.title", message);
    }

    private static void report(@Nullable Optional<ServerPlayer> player, @NotNull String errorKey, @NotNull Component message) {
        if (player == null) {
            return;
        }

        player.ifPresent(target -> {
            final MinecraftServer server = target.getServer();

            if (server == null) {
                return;
            }

            server.execute(() -> PacketDistributor.sendToPlayer(target, new ClientToastMessagePacket(
                    ClientToastMessagePacket.SLOT_SYSTEM,
                    Component.translatable(errorKey),
                    message
            )));
        });
    }

    private static final ExecutorService SCAN_EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        final Thread thread = new Thread(runnable, "sablefinder-scan");
        thread.setDaemon(true);
        return thread;
    });

    private static final AtomicBoolean SUGGESTION_CACHE_REFRESH_IN_FLIGHT = new AtomicBoolean(false);

    /** How often the scan reports its running count when a progress callback is supplied. */
    private static final int PROGRESS_STEP = 25;

    private static volatile @NotNull List<UUID> cachedContraptionUuids = List.of();
    private static volatile long cachedContraptionUuidsAt = 0L;

    public static void invalidateContraptionUuidCache() {
        cachedContraptionUuids = List.of();
        cachedContraptionUuidsAt = 0L;
    }

    public static @NotNull List<SableContraptionData> getAllContraptions(@NotNull MinecraftServer server, Optional<ServerPlayer> player) {
        return scanContraptions(buildScanPlan(server,player),player);
    }

    public static @NotNull CompletableFuture<List<SableContraptionData>> getAllContraptionsAsync(@NotNull MinecraftServer server, AtomicBoolean cancelled, Optional<ServerPlayer> player) {
        return getAllContraptionsAsync(server, cancelled, player, null);
    }

    public static @NotNull CompletableFuture<List<SableContraptionData>> getAllContraptionsAsync(
            @NotNull MinecraftServer server, AtomicBoolean cancelled, Optional<ServerPlayer> player,
            @Nullable Consumer<Integer> progress) {
        final List<LevelScan> plan = buildScanPlan(server, player);

        return CompletableFuture.supplyAsync(() -> scanContraptions(plan, cancelled, player, progress), SCAN_EXECUTOR);
    }

    public static List<UUID> getCachedContraptionUuids(@NotNull MinecraftServer server, Optional<ServerPlayer> player) {
        if (System.currentTimeMillis() - cachedContraptionUuidsAt > ConfigServer.suggestionCacheTtlMs()) {
            refreshContraptionUuidCache(server, player);
        }

        return cachedContraptionUuids;
    }

    private static void refreshContraptionUuidCache(@NotNull MinecraftServer server, Optional<ServerPlayer> player) {
        if (!SUGGESTION_CACHE_REFRESH_IN_FLIGHT.compareAndSet(false, true)) {
            return;
        }

        final CompletableFuture<List<SableContraptionData>> refresh;
        try {
            refresh = getAllContraptionsAsync(server, null, player);
        } catch (Exception e) {
            SUGGESTION_CACHE_REFRESH_IN_FLIGHT.set(false);
            SableFinder.LOGGER.error("Failed to start contraption UUID cache refresh", e);
            report(player, "sablefinder.message.error.title",
                    Component.translatable("sablefinder.message.uuid_cache_refresh_failed"));
            return;
        }

        refresh.whenComplete((contraptions, error) -> {
            try {
                if (error != null) {
                    SableFinder.LOGGER.error("Failed to refresh contraption UUID cache", error);
                    report(player, "sablefinder.message.error.title",
                            Component.translatable("sablefinder.message.uuid_cache_refresh_failed"));
                    return;
                }

                cachedContraptionUuids = contraptions.stream()
                        .map(SableContraptionData::uuid)
                        .toList();
                cachedContraptionUuidsAt = System.currentTimeMillis();
            } finally {
                SUGGESTION_CACHE_REFRESH_IN_FLIGHT.set(false);
            }
        });
    }

    private static @NotNull List<LevelScan> buildScanPlan(@NotNull MinecraftServer server, Optional<ServerPlayer> player) {
        final List<LevelScan> plan = new ArrayList<>();

        final Set<UUID> lockedUuids = SimulatedCompat.isSimulatedInstalled()
                ? SimulatedCompat.getInstance().orElseThrow().getLockedContraptions(server)
                : Set.of();

        for (final ServerLevel level : server.getAllLevels()) {
            final ServerSubLevelContainer container = ServerSubLevelContainer.getContainer(level);

            if (container == null) {
                continue;
            }

            final List<ServerSubLevel> subLevels = container.getAllSubLevels();
            final Set<UUID> loadedUuids = new HashSet<>(subLevels.size());
            for (final ServerSubLevel subLevel : subLevels) {
                loadedUuids.add(subLevel.getUniqueId());
            }

            final SubLevelHoldingChunkMap holdingChunkMap = container.getHoldingChunkMap();

            plan.add(new LevelScan(
                    level,
                    holdingChunkMap.getStorage(),
                    loadedUuids,
                    lockedUuids,
                    captureLiveSubLevels(subLevels, holdingChunkMap, player)
            ));
        }

        return plan;
    }

    private static @NotNull Map<UUID, SubLevelData> captureLiveSubLevels(
            @NotNull List<ServerSubLevel> subLevels,
            @NotNull SubLevelHoldingChunkMap holdingChunkMap,
            Optional<ServerPlayer> player
    ) {
        final Map<UUID, SubLevelData> live = new LinkedHashMap<>();

        for (final HoldingSubLevel holdingSubLevel : readHoldingSubLevels(holdingChunkMap, player)) {
            final SubLevelData data = holdingSubLevel.data();
            if (data.getOriginLoadedChunk() == null) {
                data.setOriginLoadedChunk(holdingSubLevel.pointer() != null
                        ? holdingSubLevel.pointer().chunkPos()
                        : chunkPosOf(data));
            }

            live.put(data.uuid(), data);
        }

        for (final ServerSubLevel subLevel : subLevels) {
            final List<UUID> dependencies = SubLevelHelper.getLoadingDependencyChain(subLevel).stream()
                    .map(SubLevel::getUniqueId)
                    .toList();

            final SubLevelData data = SubLevelSerializer.toData(subLevel, dependencies);

            final Vector3d position = subLevel.logicalPose().position();
            data.setOriginLoadedChunk(new ChunkPos(BlockPos.containing(position.x, position.y, position.z)));

            live.put(data.uuid(), data);
        }

        return live;
    }

    private static @NotNull Collection<HoldingSubLevel> readHoldingSubLevels(@NotNull SubLevelHoldingChunkMap holdingChunkMap, Optional<ServerPlayer> player) {
        try {
            final Field field = SubLevelHoldingChunkMap.class.getDeclaredField("allHoldingSubLevels");
            field.setAccessible(true);

            final Object value = field.get(holdingChunkMap);
            if (value instanceof Map<?, ?> holding) {
                final List<HoldingSubLevel> collected = new ArrayList<>(holding.size());
                for (final Object entry : holding.values()) {
                    if (entry instanceof HoldingSubLevel holdingSubLevel) {
                        collected.add(holdingSubLevel);
                    }
                }
                return collected;
            }
        } catch (final ReflectiveOperationException | RuntimeException e) {
            SableFinder.LOGGER.warn("Unable to read Sable's in-memory holding sub-levels; scans may show stale data for recently unloaded contraptions", e);
            report(player, Component.translatable("sablefinder.message.holding_scan_failed"));
        }

        return List.of();
    }

    private static @NotNull ChunkPos chunkPosOf(@NotNull SubLevelData data) {
        final Vector3d position = data.pose().position();
        return new ChunkPos(BlockPos.containing(position.x, position.y, position.z));
    }


    private static @NotNull List<SableContraptionData> scanContraptions(@NotNull List<LevelScan> plan, Optional<ServerPlayer> player) {
        return scanContraptions(plan, null, player);
    }

    private static @NotNull List<SableContraptionData> scanContraptions(@NotNull List<LevelScan> plan, AtomicBoolean cancelled, Optional<ServerPlayer> player) {
        return scanContraptions(plan, cancelled, player, null);
    }

    private static @NotNull List<SableContraptionData> scanContraptions(@NotNull List<LevelScan> plan, AtomicBoolean cancelled,
                                                                         Optional<ServerPlayer> player, @Nullable Consumer<Integer> progress) {
        final List<SableContraptionData> list = new ArrayList<>();

        for (final LevelScan scan : plan) {
            checkCancelled(cancelled, player);

            final Map<UUID, SubLevelData> live = new LinkedHashMap<>(scan.liveSubLevels());

            forEachStoredSubLevel(scan.storage(), (chunkPos, pointer, data, fileName) -> {
                checkCancelled(cancelled, player);

                final SubLevelData effective = live.remove(data.uuid());

                if (effective != null) {
                    effective.setOriginLoadedChunk(chunkPos);
                }

                final SubLevelData chosen = effective != null ? effective : data;

                list.add(SableContraptionData.parse(
                        chosen,
                        scan.level(),
                        fileName,
                        scan.loadedUuids().contains(chosen.uuid()),
                        scan.lockedUuids().contains(chosen.uuid())
                ));

                if (progress != null && list.size() % PROGRESS_STEP == 0) {
                    progress.accept(list.size());
                }

                return true;
            }, player);

            for (final SubLevelData data : live.values()) {
                checkCancelled(cancelled, player);

                list.add(SableContraptionData.parse(
                        data,
                        scan.level(),
                        null,
                        scan.loadedUuids().contains(data.uuid()),
                        scan.lockedUuids().contains(data.uuid())
                ));
            }
        }

        return list;
    }

    private static void checkCancelled(@Nullable AtomicBoolean cancelled, Optional<ServerPlayer> player) {
        if (cancelled != null && cancelled.get()) {
            throw new CancellationException("Contraption scan cancelled");
        }
    }

    public static @NotNull CompoundTag buildContraptionsTag(@NotNull MinecraftServer server, Optional<ServerPlayer> player) {
        return buildContraptionsTag(getAllContraptions(server, player), player);
    }

    public static @NotNull CompletableFuture<CompoundTag> buildContraptionsTagAsync(@NotNull MinecraftServer server, Optional<ServerPlayer> player) {
        return getAllContraptionsAsync(server, null, player)
                .thenApply(contraptions -> buildContraptionsTag(contraptions, player));
    }

    public static @NotNull CompoundTag buildContraptionsTag(@NotNull List<SableContraptionData> contraptions, Optional<ServerPlayer> player) {
        CompoundTag tag = new CompoundTag();
        var list = new net.minecraft.nbt.ListTag();

        contraptions.forEach(contraption -> {
            var contraptionTag = new CompoundTag();
            contraptionTag.putUUID("uuid", contraption.uuid());
            contraptionTag.putString("name", contraption.displayName() != null ? contraption.displayName() : "");
            contraptionTag.putString("dimension", contraption.dimension() != null ? contraption.dimension().location().toString() : "");
            contraptionTag.putBoolean("is_loaded", contraption.isLoaded());
            contraptionTag.putBoolean("is_locked", contraption.isLocked());

            list.add(contraptionTag);
        });

        tag.put("sableContraptionsUUID", list);
        return tag;
    }

    public static @Nullable SableContraptionData getContraption(@NotNull MinecraftServer server, UUID uuid, Optional<ServerPlayer> player) {
        return getAllContraptions(server, player).stream()
                .filter(contraption -> contraption.uuid().equals(uuid))
                .findFirst()
                .orElse(null);
    }

    public static @NotNull CompletableFuture<SableContraptionData> getContraptionAsync(@NotNull MinecraftServer server, UUID uuid, Optional<ServerPlayer> player) {
        return getAllContraptionsAsync(server, null, player)
                .thenApply(list -> list.stream()
                .filter(contraption -> contraption.uuid().equals(uuid))
                .findFirst()
                .orElse(null));
    }

    private record LevelScan(
            ServerLevel level,
            SubLevelStorage storage,
            Set<UUID> loadedUuids,
            Set<UUID> lockedUuids,
            Map<UUID, SubLevelData> liveSubLevels
    ) {}

    public static boolean deleteContraption(@NotNull MinecraftServer server, @NotNull UUID uuid, Optional<ServerPlayer> player) {
        // Search every level for a loaded or held contraption before falling back to storage.
        // Checking each container's storage in the same pass could delete a stale stored copy
        // while the contraption is still loaded in another level.
        for (final ServerLevel level : server.getAllLevels()) {
            final ServerSubLevelContainer container = ServerSubLevelContainer.getContainer(level);

            if (container == null) {
                continue;
            }

            if (deleteLoadedContraption(container, uuid, player)) {
                cachedContraptionUuidsAt = 0L;
                return true;
            }
        }

        // Nothing was loaded, so look through each level's storage and delete the stored data.
        for (final ServerLevel level : server.getAllLevels()) {
            final ServerSubLevelContainer container = ServerSubLevelContainer.getContainer(level);

            if (container == null) {
                continue;
            }

            if (deleteStoredContraption(container, uuid, player)) {
                cachedContraptionUuidsAt = 0L;
                return true;
            }
        }

        SableFinder.LOGGER.warn("Unable to delete contraption {}: it is not loaded and no stored data was found", uuid);
        report(player, Component.translatable("sablefinder.message.delete.not_found", uuid.toString()));
        return false;
    }

    private static boolean deleteLoadedContraption(@NotNull ServerSubLevelContainer container, @NotNull UUID uuid, Optional<ServerPlayer> player) {
        final SubLevelHoldingChunkMap holdingChunkMap = container.getHoldingChunkMap();

        final SubLevel subLevel = container.getSubLevel(uuid);
        if (subLevel != null) {
            final GlobalSavedSubLevelPointer pointer = subLevel instanceof ServerSubLevel serverSubLevel
                    ? serverSubLevel.getLastSerializationPointer()
                    : null;

            container.removeSubLevel(subLevel, SubLevelRemovalReason.REMOVED);
            // Sable only queues the storage removal for the next autosave. Clear it right away
            // so a follow-up scan cannot find the contraption again, and drop the queued entry
            // so it cannot clear a reused pointer later.
            unqueueDeletion(holdingChunkMap, pointer);
            // queueDeletion may have loaded the holding chunk and re-registered an in-memory
            // copy of the sub-level; drop it so scans cannot surface the deleted contraption.
            removeHoldingSubLevel(holdingChunkMap, uuid);
            deleteStoredSubLevels(holdingChunkMap, uuid, pointer, player);
            return true;
        }

        final HoldingSubLevel holdingSubLevel = holdingChunkMap.getHoldingSubLevel(uuid);
        if (holdingSubLevel == null) {
            return false;
        }

        final GlobalSavedSubLevelPointer pointer = holdingSubLevel.pointer();

        // Sable has no public API to drop an in-memory holding sub-level. Remove it from the
        // holding structures directly; this also covers holding sub-levels that were never
        // persisted and therefore have no storage pointer at all.
        if (!removeHoldingSubLevel(holdingChunkMap, uuid)) {
            if (pointer == null) {
                SableFinder.LOGGER.warn("Contraption {} is held in memory but could not be removed because it has no storage pointer", uuid);
                report(player, "sablefinder.message.error.title",
                        Component.translatable("sablefinder.message.delete.failed"));
                return false;
            }

            // Fall back to Sable's own loading path if the in-memory structures changed.
            holdingChunkMap.snatchAndLoad(pointer, uuid);

            final SubLevel loaded = container.getSubLevel(uuid);
            if (loaded != null) {
                container.removeSubLevel(loaded, SubLevelRemovalReason.REMOVED);
                unqueueDeletion(holdingChunkMap, pointer);
            }
        }

        // Unloaded contraptions keep their plot marked as occupied, so free it explicitly.
        clearPlotOccupancy(container, holdingSubLevel.data());
        deleteStoredSubLevels(holdingChunkMap, uuid, pointer, player);
        return true;
    }

    private static boolean deleteStoredContraption(@NotNull ServerSubLevelContainer container, @NotNull UUID uuid, Optional<ServerPlayer> player) {
        final SubLevelHoldingChunkMap holdingChunkMap = container.getHoldingChunkMap();

        // Never touch the stored copy while a live or held copy still exists; the first pass
        // handles those so we cannot free a plot that is still in use.
        if (container.getSubLevel(uuid) != null || holdingChunkMap.getHoldingSubLevel(uuid) != null) {
            return false;
        }

        final List<GlobalSavedSubLevelPointer> pointers = new ArrayList<>();

        forEachStoredSubLevel(holdingChunkMap.getStorage(), (chunkPos, pointer, data, fileName) -> {
            if (uuid.equals(data.uuid())) {
                pointers.add(new GlobalSavedSubLevelPointer(chunkPos, pointer.storageIndex(), pointer.subLevelIndex()));
                clearPlotOccupancy(container, data);
            }
            return true;
        }, player);

        boolean deleted = false;
        for (final GlobalSavedSubLevelPointer pointer : pointers) {
            if (deleteStoredSubLevel(holdingChunkMap, pointer, uuid, player)) {
                deleted = true;
            }
        }

        return deleted;
    }

    private static void deleteStoredSubLevels(@NotNull SubLevelHoldingChunkMap holdingChunkMap, @NotNull UUID uuid,
                                              @Nullable GlobalSavedSubLevelPointer knownPointer, Optional<ServerPlayer> player) {
        if (knownPointer != null) {
            deleteStoredSubLevel(holdingChunkMap, knownPointer, uuid, player);
            return;
        }

        // No pointer was known (for example a contraption that was only ever held in memory),
        // so scan storage by UUID to be sure nothing is left behind.
        for (final GlobalSavedSubLevelPointer pointer : findSubLevelPointers(holdingChunkMap.getStorage(), uuid, player)) {
            deleteStoredSubLevel(holdingChunkMap, pointer, uuid, player);
        }
    }

    private static boolean deleteStoredSubLevel(@NotNull SubLevelHoldingChunkMap holdingChunkMap, @NotNull GlobalSavedSubLevelPointer pointer, UUID uuid, Optional<ServerPlayer> player) {
        final SubLevelStorage storage = holdingChunkMap.getStorage();

        SubLevelHoldingChunk holdingChunk = getLoadedHoldingChunk(holdingChunkMap, pointer.chunkPos(), player);
        if (holdingChunk == null) {
            holdingChunk = storage.attemptLoadHoldingChunk(pointer.chunkPos());
        }

        if (holdingChunk != null) {
            // The pointer may already have been removed by Sable's own queueDeletion, which is fine.
            holdingChunk.getSubLevelPointers().remove(pointer.local());
            storage.attemptSaveHoldingChunk(pointer.chunkPos(), holdingChunk);
        }

        storage.attemptSaveSubLevel(pointer, null);

        try {
            storage.flush();
        } catch (final IOException e) {
            SableFinder.LOGGER.error("Failed to flush sub-level storage after deleting contraption {}", uuid, e);
            report(player, "sablefinder.message.error.title",
                    Component.translatable("sablefinder.message.delete.flush_failed"));
        }

        return true;
    }

    private static @Nullable SubLevelHoldingChunk getLoadedHoldingChunk(SubLevelHoldingChunkMap holdingChunkMap, @NotNull ChunkPos chunkPos, Optional<ServerPlayer> player) {
        try {
            final Field field = SubLevelHoldingChunkMap.class.getDeclaredField("loadedHoldingChunks");
            field.setAccessible(true);

            final Object value = field.get(holdingChunkMap);
            if (value instanceof Map<?, ?> loadedChunks) {
                final Object chunk = loadedChunks.get(chunkPos.toLong());
                if (chunk instanceof SubLevelHoldingChunk holdingChunk) {
                    return holdingChunk;
                }
            }
        } catch (final ReflectiveOperationException e) {
            SableFinder.LOGGER.warn("Unable to read Sable's in-memory holding chunks while deleting a contraption", e);
            report(player, Component.translatable("sablefinder.message.delete.holding_chunk_read_failed"));
        }

        return null;
    }

    private static boolean removeHoldingSubLevel(@NotNull SubLevelHoldingChunkMap holdingChunkMap, @NotNull UUID uuid) {
        try {
            final Field allField = SubLevelHoldingChunkMap.class.getDeclaredField("allHoldingSubLevels");
            allField.setAccessible(true);

            final Object allValue = allField.get(holdingChunkMap);
            if (!(allValue instanceof Map<?, ?> allHoldingSubLevels)) {
                return false;
            }

            final boolean removed = allHoldingSubLevels.remove(uuid) != null;

            final Field loadedField = SubLevelHoldingChunkMap.class.getDeclaredField("loadedHoldingChunks");
            loadedField.setAccessible(true);

            final Object loadedValue = loadedField.get(holdingChunkMap);
            if (loadedValue instanceof Map<?, ?> loadedHoldingChunks) {
                for (final Object value : loadedHoldingChunks.values()) {
                    if (value instanceof SubLevelHoldingChunk holdingChunk) {
                        removeFromHoldingChunk(holdingChunk, uuid);
                    }
                }
            }

            return removed;
        } catch (final ReflectiveOperationException | RuntimeException e) {
            SableFinder.LOGGER.warn("Unable to remove Sable's in-memory holding sub-level {} while deleting a contraption", uuid, e);
            return false;
        }
    }

    private static void removeFromHoldingChunk(@NotNull SubLevelHoldingChunk holdingChunk, @NotNull UUID uuid) {
        try {
            final Field field = SubLevelHoldingChunk.class.getDeclaredField("loadedHoldingSubLevels");
            field.setAccessible(true);

            if (field.get(holdingChunk) instanceof Map<?, ?> loadedHoldingSubLevels) {
                loadedHoldingSubLevels.remove(uuid);
            }
        } catch (final ReflectiveOperationException | RuntimeException e) {
            SableFinder.LOGGER.warn("Unable to remove Sable's in-memory holding sub-level {} from a holding chunk", uuid, e);
        }
    }

    private static void unqueueDeletion(@NotNull SubLevelHoldingChunkMap holdingChunkMap, @Nullable GlobalSavedSubLevelPointer pointer) {
        if (pointer == null) {
            return;
        }

        try {
            final Field field = SubLevelHoldingChunkMap.class.getDeclaredField("queuedDeletion");
            field.setAccessible(true);

            if (field.get(holdingChunkMap) instanceof Collection<?> queuedDeletion) {
                queuedDeletion.remove(pointer);
            }
        } catch (final ReflectiveOperationException | RuntimeException e) {
            SableFinder.LOGGER.warn("Unable to remove queued deletion entry {}; it may be processed again on the next save", pointer, e);
        }
    }

    /**
     * Frees the plot a stored or held sub-level occupied. Sable only clears occupancy when a
     * sub-level is removed while loaded, so unloaded contraptions would otherwise keep their
     * plot marked as used forever.
     */
    private static void clearPlotOccupancy(@NotNull ServerSubLevelContainer container, @NotNull SubLevelData data) {
        final CompoundTag plotTag = data.fullTag().getCompound("plot");

        if (!plotTag.contains("plot_x") || !plotTag.contains("plot_z")) {
            return;
        }

        final int plotX = plotTag.getInt("plot_x");
        final int plotZ = plotTag.getInt("plot_z");

        // A sub-level that is still loaded owns its plot, so never free it from here.
        if (container.getSubLevel(plotX, plotZ) != null) {
            return;
        }

        container.getOccupancy().clear(container.getIndex(plotX, plotZ));
        SubLevelOccupancySavedData.getOrLoad(container.getLevel()).setDirty();
    }

    private static @NotNull List<GlobalSavedSubLevelPointer> findSubLevelPointers(@NotNull SubLevelStorage storage, @NotNull UUID uuid, Optional<ServerPlayer> player) {
        final List<GlobalSavedSubLevelPointer> found = new ArrayList<>();

        forEachStoredSubLevel(storage, (chunkPos, pointer, data, fileName) -> {
            if (uuid.equals(data.uuid())) {
                found.add(new GlobalSavedSubLevelPointer(chunkPos, pointer.storageIndex(), pointer.subLevelIndex()));
            }
            return true;
        }, player);

        return found;
    }

    private static void forEachStoredSubLevel(@NotNull SubLevelStorage storage, @NotNull StoredSubLevelVisitor visitor, Optional<ServerPlayer> player) {
        final File[] regionFiles = storage.getFolder().toFile().listFiles((dir, name) -> name.endsWith(SubLevelRegionFile.FILE_EXTENSION));

        if (regionFiles == null) {
            return;
        }

        for (final File regionFile : regionFiles) {
            final String fileName = regionFile.getName();
            final String withoutExtension = fileName.substring(0, fileName.length() - SubLevelRegionFile.FILE_EXTENSION.length());
            final String[] parts = withoutExtension.split("\\.");
            if (parts.length != 3) continue;

            final int regionX, regionZ;
            try {
                regionX = Integer.parseInt(parts[1]);
                regionZ = Integer.parseInt(parts[2]);
            } catch (final NumberFormatException e) {
                continue;
            }

            for (int localX = 0; localX < SubLevelRegionFile.SIDE_LENGTH; localX++) {
                for (int localZ = 0; localZ < SubLevelRegionFile.SIDE_LENGTH; localZ++) {
                    final ChunkPos chunkPos = new ChunkPos(
                            regionX * SubLevelRegionFile.SIDE_LENGTH + localX,
                            regionZ * SubLevelRegionFile.SIDE_LENGTH + localZ
                    );

                    final SubLevelHoldingChunk holdingChunk = storage.attemptLoadHoldingChunk(chunkPos);
                    if (holdingChunk == null) continue;

                    for (final SavedSubLevelPointer pointer : holdingChunk.getSubLevelPointers()) {
                        final SubLevelData data = storage.attemptLoadSubLevel(chunkPos, pointer);
                        if (data == null) continue;

                        if (!visitor.visit(chunkPos, pointer, data, fileName)) {
                            return;
                        }
                    }
                }
            }
        }
    }

    @FunctionalInterface
    private interface StoredSubLevelVisitor {
        boolean visit(ChunkPos chunkPos, SavedSubLevelPointer pointer, SubLevelData data, String fileName);
    }

    public static boolean isSublevelLoaded(@NotNull MinecraftServer server, UUID uuid, Optional<ServerPlayer> player) {
        for (ServerLevel level : server.getAllLevels()) {
            if (Objects.requireNonNull(ServerSubLevelContainer.getContainer(level))
                    .getAllSubLevels()
                    .contains(uuid)) {
                return true;
            }
        }
        return false;
    }
}


