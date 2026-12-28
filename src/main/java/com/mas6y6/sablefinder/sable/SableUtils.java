package com.mas6y6.sablefinder.sable;

import com.mas6y6.sablefinder.SableFinder;
import com.mas6y6.sablefinder.compat.AeroClaimsCompat;
import com.mas6y6.sablefinder.config.ConfigServer;
import com.mas6y6.sablefinder.networking.ClientToastMessagePacket;
import com.mas6y6.sablefinder.compat.SimulatedCompat;
import dev.ryanhcode.sable.api.SubLevelHelper;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.companion.math.Pose3d;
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
import dev.ryanhcode.sable.sublevel.storage.region.SubLevelStorageFile;
import dev.ryanhcode.sable.sublevel.storage.serialization.SubLevelData;
import dev.ryanhcode.sable.sublevel.storage.serialization.SubLevelSerializer;
import dev.ryanhcode.sable.sublevel.storage.serialization.SubLevelStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.GameProfileCache;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public class SableUtils {
    private static void report(@Nullable Optional<ServerPlayer> player, @NotNull Component message) {
        report(player, "sablefinder.message.warning.title", message);
    }

    private static void report(@Nullable Optional<ServerPlayer> player, @NotNull String errorKey, @NotNull Component message) {
        assert Objects.requireNonNull(player).isPresent();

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

    /**
     * How a scan enumerates contraptions.
     * {@link #POINTER} walks the holding-chunk index (fast, but misses un-indexed records and can
     * duplicate when several chunks index the same record). {@link #RECORD} reads every record in
     * every storage file, so lost/un-indexed contraptions are found and each physical record is
     * read exactly once.
     */
    public enum ScanMode { POINTER, RECORD }

    private static final AtomicBoolean SUGGESTION_CACHE_REFRESH_IN_FLIGHT = new AtomicBoolean(false);

    /** How often the scan reports its running count when a progress callback is supplied. */
    private static final int PROGRESS_STEP = 25;

    private static volatile @NotNull List<UUID> cachedContraptionUuids = List.of();
    private static volatile long cachedContraptionUuidsAt = 0L;

    private static volatile @NotNull List<SableContraptionData> cachedContraptionsPointer = List.of();
    private static volatile long cachedContraptionsPointerAt = 0L;
    private static volatile @NotNull List<SableContraptionData> cachedContraptionsRecord = List.of();
    private static volatile long cachedContraptionsRecordAt = 0L;

    public static void invalidateContraptionUuidCache() {
        cachedContraptionUuids = List.of();
        cachedContraptionUuidsAt = 0L;
        cachedContraptionsPointer = List.of();
        cachedContraptionsPointerAt = 0L;
        cachedContraptionsRecord = List.of();
        cachedContraptionsRecordAt = 0L;
    }

    /** Returns the record cache for {@code mode} while it is still fresh, otherwise null. */
    private static @Nullable List<SableContraptionData> freshContraptionCache(@NotNull ScanMode mode) {
        final long at = mode == ScanMode.RECORD ? cachedContraptionsRecordAt : cachedContraptionsPointerAt;
        if (System.currentTimeMillis() - at > ConfigServer.contraptionDataCacheTtlMs()) {
            return null;
        }
        return mode == ScanMode.RECORD ? cachedContraptionsRecord : cachedContraptionsPointer;
    }

    /** Replaces (or adds) a single record in both mode caches so lock/delete updates stay fresh. */
    public static void updateCachedContraption(@NotNull SableContraptionData data) {
        cachedContraptionsPointer = upsert(cachedContraptionsPointer, data);
        cachedContraptionsRecord = upsert(cachedContraptionsRecord, data);
    }

    /** Removes a single record from both mode caches (e.g. after deletion). */
    public static void removeCachedContraption(@NotNull UUID uuid) {
        cachedContraptionsPointer = removeFrom(cachedContraptionsPointer, uuid);
        cachedContraptionsRecord = removeFrom(cachedContraptionsRecord, uuid);
    }

    private static @NotNull List<SableContraptionData> upsert(@NotNull List<SableContraptionData> current, @NotNull SableContraptionData data) {
        for (int i = 0; i < current.size(); i++) {
            if (current.get(i).uuid().equals(data.uuid())) {
                final List<SableContraptionData> updated = new ArrayList<>(current);
                updated.set(i, data);
                return List.copyOf(updated);
            }
        }
        final List<SableContraptionData> updated = new ArrayList<>(current);
        updated.add(data);
        return List.copyOf(updated);
    }

    private static @NotNull List<SableContraptionData> removeFrom(@NotNull List<SableContraptionData> current, @NotNull UUID uuid) {
        if (current.stream().noneMatch(c -> c.uuid().equals(uuid))) {
            return current;
        }
        final List<SableContraptionData> updated = new ArrayList<>(current);
        updated.removeIf(c -> c.uuid().equals(uuid));
        return List.copyOf(updated);
    }

    /**
     * Looks up one contraption by scanning storage (bypasses the record cache). Used by the
     * dedicated "reload contraption" button so the user can force-fresh a single contraption
     * without reloading the whole list.
     */
    public static @NotNull CompletableFuture<SableContraptionData> getContraptionFresh(
            @NotNull MinecraftServer server, UUID uuid, @Nullable Optional<ServerPlayer> player) {
        // Pointer mode walks the holding-chunk index. If the pointer was lost (for example after
        // a crash that did not flush storage) the contraption will not be found, so fall back to
        // record mode which reads every storage file independent of the index.
        return getContraptionAsync(server, uuid, player, ScanMode.POINTER)
                .thenComposeAsync(found -> found != null
                        ? CompletableFuture.completedFuture(found)
                        : getContraptionAsync(server, uuid, player, ScanMode.RECORD),
                server);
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
        return getAllContraptionsAsync(server, cancelled, player, progress, ScanMode.POINTER);
    }

    public static @NotNull CompletableFuture<List<SableContraptionData>> getAllContraptionsAsync(
            @NotNull MinecraftServer server, AtomicBoolean cancelled, Optional<ServerPlayer> player,
            @Nullable Consumer<Integer> progress, @NotNull ScanMode mode) {
        // Sable's SubLevelStorage caches are not thread-safe, so the disk read runs on a worker
        // thread using its own file handles; plan capture and result merging stay on the server thread.
        final CompletableFuture<List<SableContraptionData>> future = new CompletableFuture<>();
        server.execute(() -> {
            try {
                compatPreScanInit();
                final List<LevelScan> plan = buildScanPlan(server, player);
                SCAN_EXECUTOR.submit(() -> {
                    try {
                        final List<List<StoredSubLevelRecord>> perLevel = new ArrayList<>(plan.size());
                        for (final LevelScan scan : plan) {
                            checkCancelled(cancelled, player);
                            perLevel.add(mode == ScanMode.RECORD
                                    ? readStoredRecordsByRecord(scan.storage(), cancelled, player, progress)
                                    : readStoredSubLevels(scan.storage(), cancelled, player, progress));
                        }
                        server.execute(() -> {
                            try {
                                future.complete(mergeScanned(perLevel, plan, cancelled, player, progress));
                            } catch (Throwable t) {
                                future.completeExceptionally(t);
                            }
                        });
                    } catch (Throwable t) {
                        future.completeExceptionally(t);
                    }
                });
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        // Cache the completed scan per mode so single-contraption lookups do not rescan storage.
        future.whenComplete((list, error) -> {
            if (error == null && list != null) {
                final List<SableContraptionData> copy = List.copyOf(list);
                final long now = System.currentTimeMillis();
                if (mode == ScanMode.RECORD) {
                    cachedContraptionsRecord = copy;
                    cachedContraptionsRecordAt = now;
                } else {
                    cachedContraptionsPointer = copy;
                    cachedContraptionsPointerAt = now;
                }
            }
        });
        return future;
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

        final Set<UUID> lockedUuids = SimulatedCompat.isInstalled()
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
            final SubLevelStorage storage = holdingChunkMap.getStorage();

            // Sable removes a contraption from its container immediately but only clears the
            // stored record on the next save. Capture both the queued pointers and a snapshot
            // of the occupancy bits so stale records can be hidden until that save happens.
            final Set<GlobalSavedSubLevelPointer> queuedDeletions = readQueuedDeletions(holdingChunkMap, player);
            final Set<UUID> removedUuids = removedUuidsFor(queuedDeletions, holdingChunkMap, storage);
            final BitSet occupiedPlots = (BitSet) container.getOccupancy().clone();

            plan.add(new LevelScan(
                    level,
                    storage,
                    loadedUuids,
                    lockedUuids,
                    captureLiveSubLevels(subLevels, holdingChunkMap, player),
                    removedUuids,
                    queuedDeletions,
                    occupiedPlots,
                    occupiedPlots.cardinality() > 0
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

    /**
     * Reads Sable's private pending-deletion set. Entries are pointers whose storage slot will
     * be cleared on the next save; until then the record is still visible on disk.
     */
    private static @NotNull Set<GlobalSavedSubLevelPointer> readQueuedDeletions(
            @NotNull SubLevelHoldingChunkMap holdingChunkMap, Optional<ServerPlayer> player) {
        try {
            final Field field = SubLevelHoldingChunkMap.class.getDeclaredField("queuedDeletion");
            field.setAccessible(true);

            if (field.get(holdingChunkMap) instanceof Collection<?> queued) {
                final Set<GlobalSavedSubLevelPointer> deletions = new HashSet<>();
                for (final Object entry : queued) {
                    if (entry instanceof GlobalSavedSubLevelPointer pointer) {
                        deletions.add(pointer);
                    }
                }
                return deletions;
            }
        } catch (final ReflectiveOperationException | RuntimeException e) {
            SableFinder.LOGGER.warn("Unable to read Sable's queued deletions; removed contraptions may appear until the next save", e);
            report(player, Component.translatable("sablefinder.message.holding_scan_failed"));
        }

        return Set.of();
    }

    /** Maps queued deletion pointers back to the UUIDs that must be hidden from scans. */
    private static @NotNull Set<UUID> removedUuidsFor(
            @NotNull Set<GlobalSavedSubLevelPointer> queuedDeletions,
            @NotNull SubLevelHoldingChunkMap holdingChunkMap,
            @NotNull SubLevelStorage storage) {
        if (queuedDeletions.isEmpty()) {
            return Set.of();
        }

        final Set<UUID> removed = new HashSet<>();
        for (final GlobalSavedSubLevelPointer pointer : queuedDeletions) {
            try {
                final SubLevelData data = storage.attemptLoadSubLevel(pointer.chunkPos(), pointer.local());
                if (data != null) {
                    removed.add(data.uuid());
                }
            } catch (final RuntimeException e) {
                SableFinder.LOGGER.warn("Unable to read the queued deletion record at {}", pointer, e);
            }
        }

        // The storage slot may already be cleared while the in-memory holding copy survives.
        for (final HoldingSubLevel holding : readHoldingSubLevels(holdingChunkMap, Optional.empty())) {
            if (holding.pointer() != null && queuedDeletions.contains(holding.pointer())) {
                removed.add(holding.data().uuid());
            }
        }

        return removed;
    }

    /**
     * A removed sub-level has its plot bit cleared by Sable; unloaded ones deliberately keep it
     * set. Only trust the occupancy snapshot when it actually contains data, so a test world
     * without Sable's occupancy .dat does not hide every contraption.
     */
    private static boolean isRemovedByOccupancy(@NotNull LevelScan scan, @NotNull SubLevelData data) {
        if (!scan.occupancyReliable()) {
            return false;
        }

        final CompoundTag plot = data.fullTag().getCompound("plot");
        if (!plot.contains("plot_x") || !plot.contains("plot_z")) {
            return false;
        }

        try {
            final ServerSubLevelContainer container = ServerSubLevelContainer.getContainer(scan.level());
            if (container == null) {
                return false;
            }
            final int index = container.getIndex(plot.getInt("plot_x"), plot.getInt("plot_z"));
            return index >= 0 && index < scan.occupiedPlots().size() && !scan.occupiedPlots().get(index);
        } catch (final RuntimeException e) {
            return false;
        }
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
            final Set<UUID> removed = new HashSet<>(scan.removedUuids());

            forEachStoredSubLevel(scan.storage(), (chunkPos, pointer, data, fileName) -> {
                checkCancelled(cancelled, player);
                appendStoredRecord(list, scan, live, removed, chunkPos, pointer, data, fileName, progress);
                return true;
            }, player);

            appendRemainingLive(list, scan, live, removed, cancelled, player);
        }

        return list;
    }

    /** Builds the extra data for a scanned contraption; lock lives in SimulatedData and must not be null. */
    private static ExtraSableContraptionData extraDataFor(final LevelScan scan, final UUID contraptionUUID) {
        AtomicReference<ExtraSableContraptionData.AeroClaimsData> aeroClaimsData = new AtomicReference<>(new ExtraSableContraptionData.AeroClaimsData(
                false, false,0,0, "unknown", "unknown"));

        AeroClaimsCompat.getInstance().flatMap(compat -> compat.getClaim(contraptionUUID)).ifPresent((claim) -> {
            var claimOwnerUsername = "unknown";

            assert SableFinder.getServer() != null;
            GameProfileCache profileCache = SableFinder.getServer().getProfileCache();
            assert profileCache != null;

            if (!Objects.equals(claim.ownerUUID(), "unknown")) {
                if (profileCache.get(UUID.fromString(claim.ownerUUID())).isPresent()) {
                    claimOwnerUsername = SableFinder.getServer().getProfileCache().get(UUID.fromString(claim.ownerUUID())).get().getName();
                }
            }

            aeroClaimsData.set(new ExtraSableContraptionData.AeroClaimsData(true, true, claim.blocksMax(), claim.blocksUsed(), claim.ownerUUID(), claimOwnerUsername));
        });

        return ExtraSableContraptionData.create()
                .withSimulatedData(new ExtraSableContraptionData.SimulatedData(scan.lockedUuids().contains(contraptionUUID)))
                .withAeroClaimsData(aeroClaimsData.get());
    }

    private static void appendStoredRecord(@NotNull List<SableContraptionData> list,
                                           @NotNull LevelScan scan,
                                           @NotNull Map<UUID, SubLevelData> live,
                                           @NotNull Set<UUID> removed,
                                           @NotNull ChunkPos chunkPos,
                                           @NotNull SavedSubLevelPointer pointer,
                                           @NotNull SubLevelData data,
                                           @NotNull String fileName,
                                           @Nullable Consumer<Integer> progress) {
        final GlobalSavedSubLevelPointer global = new GlobalSavedSubLevelPointer(
                chunkPos, pointer.storageIndex(), pointer.subLevelIndex());

        // Deleted by Sable, but the storage slot has not been flushed yet.
        if (removed.contains(data.uuid())
                || scan.queuedDeletions().contains(global)
                || (!scan.loadedUuids().contains(data.uuid()) && isRemovedByOccupancy(scan, data))) {
            removed.add(data.uuid());
            live.remove(data.uuid());
            return;
        }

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
                true,
                extraDataFor(scan,chosen.uuid()),
                global
        ));

        if (progress != null && list.size() % PROGRESS_STEP == 0) {
            progress.accept(list.size());
        }
    }

    private static void appendRemainingLive(@NotNull List<SableContraptionData> list,
                                            @NotNull LevelScan scan,
                                            @NotNull Map<UUID, SubLevelData> live,
                                            @NotNull Set<UUID> removed,
                                            @Nullable AtomicBoolean cancelled,
                                            Optional<ServerPlayer> player) {
        for (final SubLevelData data : live.values()) {
            checkCancelled(cancelled, player);
            if (removed.contains(data.uuid())) {
                continue;
            }
            list.add(SableContraptionData.parse(
                    data,
                    scan.level(),
                    null,
                    scan.loadedUuids().contains(data.uuid()),
                    true,
                    extraDataFor(scan,data.uuid()),
                    null
            ));
        }
    }

    private record StoredSubLevelRecord(@NotNull ChunkPos chunkPos, @NotNull SavedSubLevelPointer pointer,
                                        @NotNull SubLevelData data, @NotNull String fileName) {}

    /**
     * Reads every stored sub-level of one level's storage on the calling (worker) thread using its
     * own file handles, so Sable's non-thread-safe SubLevelStorage caches are never touched.
     */
    private static @NotNull List<StoredSubLevelRecord> readStoredSubLevels(
            @NotNull SubLevelStorage storage,
            @Nullable AtomicBoolean cancelled,
            Optional<ServerPlayer> player,
            @Nullable Consumer<Integer> progress) {
        final Path folder = storage.getFolder();
        final File[] regionFiles = folder.toFile().listFiles((dir, name) -> name.endsWith(SubLevelRegionFile.FILE_EXTENSION));
        final List<StoredSubLevelRecord> records = new ArrayList<>();

        if (regionFiles == null) {
            return records;
        }

        for (final File regionFile : regionFiles) {
            checkCancelled(cancelled, player);

            final String fileName = regionFile.getName();
            final String withoutExtension = fileName.substring(0, fileName.length() - SubLevelRegionFile.FILE_EXTENSION.length());
            final String[] parts = withoutExtension.split("\\.");
            if (parts.length != 3) {
                continue;
            }

            final int regionX;
            final int regionZ;
            try {
                regionX = Integer.parseInt(parts[1]);
                regionZ = Integer.parseInt(parts[2]);
            } catch (final NumberFormatException e) {
                continue;
            }

            final String regionPrefix = "r." + regionX + "." + regionZ;
            final Map<Short, SubLevelStorageFile> openStorage = new HashMap<>();

            try (final SubLevelRegionFile region = new SubLevelRegionFile(
                    folder.resolve(fileName), folder.resolve(regionPrefix + ".r"))) {
                for (int localX = 0; localX < SubLevelRegionFile.SIDE_LENGTH; localX++) {
                    for (int localZ = 0; localZ < SubLevelRegionFile.SIDE_LENGTH; localZ++) {
                        final ChunkPos chunkPos = new ChunkPos(
                                regionX * SubLevelRegionFile.SIDE_LENGTH + localX,
                                regionZ * SubLevelRegionFile.SIDE_LENGTH + localZ
                        );

                        final SubLevelHoldingChunk holdingChunk = region.read(chunkPos);
                        if (holdingChunk == null) {
                            continue;
                        }

                        for (final SavedSubLevelPointer pointer : holdingChunk.getSubLevelPointers()) {
                            SubLevelStorageFile storageFile = openStorage.get(pointer.storageIndex());
                            if (storageFile == null) {
                                try {
                                    storageFile = new SubLevelStorageFile(
                                            folder.resolve(regionPrefix + "." + pointer.storageIndex() + SubLevelStorageFile.FILE_EXTENSION),
                                            folder.resolve(regionPrefix + "." + pointer.storageIndex() + ".s"));
                                    openStorage.put(pointer.storageIndex(), storageFile);
                                } catch (final IOException e) {
                                    SableFinder.LOGGER.warn("Failed to open sub-level storage file for {} in {}", pointer, fileName, e);
                                    continue;
                                }
                            }
                            readStoredRecord(records, storageFile, pointer, chunkPos, fileName, progress);
                        }
                    }
                }
            } catch (final IOException e) {
                SableFinder.LOGGER.warn("Failed to read sub-level region file {}", regionFile, e);
            } finally {
                for (final SubLevelStorageFile storageFile : openStorage.values()) {
                    try {
                        storageFile.close();
                    } catch (final IOException ignored) {
                    }
                }
            }
        }

        return records;
    }

    private static void readStoredRecord(@NotNull List<StoredSubLevelRecord> records, @NotNull SubLevelStorageFile storageFile,
                                         @NotNull SavedSubLevelPointer pointer, @NotNull ChunkPos chunkPos,
                                         @NotNull String fileName, @Nullable Consumer<Integer> progress) {
        try {
            final CompoundTag tag = storageFile.read(pointer.subLevelIndex());
            if (tag == null) {
                return;
            }
            final SubLevelData data = SubLevelSerializer.fromData(tag);
            if (data == null) {
                return;
            }
            records.add(new StoredSubLevelRecord(chunkPos, pointer, data, fileName));
            if (progress != null) {
                progress.accept(records.size());
            }
        } catch (final IOException e) {
            SableFinder.LOGGER.warn("Failed to read stored sub-level {} in {}", pointer, fileName, e);
        }
    }

    /**
     * RECORD mode: reads every record in every storage file of one level, independent of the
     * holding-chunk index. Each physical record is read once, so un-indexed (lost) contraptions are
     * found and pointer duplicates cannot occur. The chunkPos is derived from the record's pose.
     */
    private static @NotNull List<StoredSubLevelRecord> readStoredRecordsByRecord(
            @NotNull SubLevelStorage storage,
            @Nullable AtomicBoolean cancelled,
            Optional<ServerPlayer> player,
            @Nullable Consumer<Integer> progress) {
        final Path folder = storage.getFolder();
        final File[] storageFiles = folder.toFile().listFiles((dir, name) -> name.endsWith(SubLevelStorageFile.FILE_EXTENSION));
        final List<StoredSubLevelRecord> records = new ArrayList<>();
        if (storageFiles == null) {
            return records;
        }

        for (final File storageFile : storageFiles) {
            checkCancelled(cancelled, player);

            final String fileName = storageFile.getName();
            final String withoutExtension = fileName.substring(0, fileName.length() - SubLevelStorageFile.FILE_EXTENSION.length());
            final String[] parts = withoutExtension.split("\\.");
            // r.X.Z.<storageIndex>.slvls
            if (parts.length != 4) {
                continue;
            }

            final short storageIndex;
            try {
                storageIndex = Short.parseShort(parts[3]);
            } catch (final NumberFormatException e) {
                continue;
            }

            final String regionFileName = "r." + parts[1] + "." + parts[2] + SubLevelRegionFile.FILE_EXTENSION;

            try (final SubLevelStorageFile sf = new SubLevelStorageFile(
                    folder.resolve(fileName),
                    folder.resolve("r." + parts[1] + "." + parts[2] + "." + storageIndex + ".s"))) {
                final int capacity = sf.getTotalIndexCapacity();
                for (int index = 0; index < capacity; index++) {
                    checkCancelled(cancelled, player);
                    final CompoundTag tag = sf.read(index);
                    if (tag == null) {
                        continue;
                    }
                    final SubLevelData data = SubLevelSerializer.fromData(tag);
                    if (data == null) {
                        continue;
                    }
                    records.add(new StoredSubLevelRecord(
                            chunkPosOf(data),
                            new SavedSubLevelPointer(storageIndex, (short) index),
                            data,
                            regionFileName
                    ));
                    if (progress != null) {
                        progress.accept(records.size());
                    }
                }
            } catch (final IOException e) {
                SableFinder.LOGGER.warn("Failed to read sub-level storage file {}", storageFile, e);
            }
        }

        return records;
    }

    /** Merges the worker-thread read records with the server-thread plan snapshots. */
    private static @NotNull List<SableContraptionData> mergeScanned(
            @NotNull List<List<StoredSubLevelRecord>> perLevel,
            @NotNull List<LevelScan> plan,
            @Nullable AtomicBoolean cancelled,
            Optional<ServerPlayer> player,
            @Nullable Consumer<Integer> progress) {
        final List<SableContraptionData> list = new ArrayList<>();

        for (int i = 0; i < plan.size(); i++) {
            final LevelScan scan = plan.get(i);
            checkCancelled(cancelled, player);

            final Map<UUID, SubLevelData> live = new LinkedHashMap<>(scan.liveSubLevels());
            final Set<UUID> removed = new HashSet<>(scan.removedUuids());

            for (final StoredSubLevelRecord rec : perLevel.get(i)) {
                checkCancelled(cancelled, player);
                appendStoredRecord(list, scan, live, removed, rec.chunkPos(), rec.pointer(), rec.data(), rec.fileName(), progress);
            }

            appendRemainingLive(list, scan, live, removed, cancelled, player);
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
        return buildContraptionsTagAsync(server, player, ScanMode.POINTER);
    }

    public static @NotNull CompletableFuture<CompoundTag> buildContraptionsTagAsync(@NotNull MinecraftServer server, Optional<ServerPlayer> player, @NotNull ScanMode mode) {
        return getAllContraptionsAsync(server, null, player, null, mode)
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
            contraptionTag.putBoolean("is_locked", contraption.extraData() != null && contraption.extraData().simulatedData() != null && contraption.extraData().simulatedData().locked());
            contraptionTag.putBoolean("is_claim_active", contraption.extraData() != null && contraption.extraData().aeroClaimsData() != null && contraption.extraData().aeroClaimsData().activated());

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
        // Serve from a fresh record cache (either mode) when it contains the UUID, so a
        // single-contraption ping never triggers a full storage scan. A cache miss falls through.
        for (final ScanMode mode : ScanMode.values()) {
            final List<SableContraptionData> cached = freshContraptionCache(mode);
            if (cached == null) {
                continue;
            }
            final SableContraptionData hit = cached.stream()
                    .filter(contraption -> contraption.uuid().equals(uuid))
                    .findFirst()
                    .orElse(null);
            if (hit != null) {
                return CompletableFuture.completedFuture(hit);
            }
        }

        return getAllContraptionsAsync(server, null, player)
                .thenApply(list -> list.stream()
                .filter(contraption -> contraption.uuid().equals(uuid))
                .findFirst()
                .orElse(null));
    }

    public static @NotNull CompletableFuture<SableContraptionData> getContraptionAsync(
            @NotNull MinecraftServer server, UUID uuid, @Nullable Optional<ServerPlayer> player,
            @NotNull ScanMode mode) {
        // Serve from a fresh record cache of the requested mode when it contains the UUID, so a
        // single-contraption ping never triggers a full storage scan. A cache miss falls through.
        final List<SableContraptionData> cached = freshContraptionCache(mode);
        if (cached != null) {
            final SableContraptionData hit = cached.stream()
                    .filter(contraption -> contraption.uuid().equals(uuid))
                    .findFirst()
                    .orElse(null);
            if (hit != null) {
                return CompletableFuture.completedFuture(hit);
            }
        }

        return getAllContraptionsAsync(server, null, player, null, mode)
                .thenApply(list -> list.stream()
                        .filter(contraption -> contraption.uuid().equals(uuid))
                        .findFirst()
                        .orElse(null));
    }

    /**
     * Resolves a loaded or held contraption without scanning Sable storage. Teleport only needs
     * the UUID, dimension and pose, so this is dramatically faster than the normal search scan.
     */
    public static @Nullable SableContraptionData findTeleportTarget(@NotNull MinecraftServer server, @NotNull UUID uuid) {
        for (final ServerLevel level : server.getAllLevels()) {
            final ServerSubLevelContainer container = ServerSubLevelContainer.getContainer(level);
            if (container == null) {
                continue;
            }

            final SubLevel loaded = container.getSubLevel(uuid);
            if (loaded != null) {
                final GlobalSavedSubLevelPointer pointer = loaded instanceof ServerSubLevel serverSubLevel
                        ? serverSubLevel.getLastSerializationPointer()
                        : null;
                return SableContraptionData.forTeleport(
                        uuid,
                        new Pose3d(loaded.logicalPose()),
                        level.dimension(),
                        true,
                        pointer
                );
            }

            final HoldingSubLevel held = container.getHoldingChunkMap().getHoldingSubLevel(uuid);
            if (held != null) {
                return SableContraptionData.forTeleport(
                        uuid,
                        held.data().pose(),
                        level.dimension(),
                        false,
                        held.pointer()
                );
            }
        }

        return null;
    }

    /**
     * Loads a contraption through Sable's own holding-chunk path. This is deliberately
     * pointer-only: no records are moved or overwritten, and Sable still loads dependencies.
     */
    public static boolean loadContraption(@NotNull MinecraftServer server, @NotNull SableContraptionData contraption,
                                          Optional<ServerPlayer> player) {
        if (contraption.dimension() == null) {
            return false;
        }

        final ServerLevel level = server.getLevel(contraption.dimension());
        if (level == null) {
            return false;
        }

        final ServerSubLevelContainer container = ServerSubLevelContainer.getContainer(level);
        if (container == null) {
            return false;
        }

        if (container.getSubLevel(contraption.uuid()) != null) {
            return true;
        }

        final SubLevelHoldingChunkMap holdingChunkMap = container.getHoldingChunkMap();

        // Sable can desync its global held-sublevel map from the in-memory holding chunk. In
        // that state snatchAndLoad() cannot find the sub-level even though Sable still holds it.
        // Loading the held object directly uses Sable's own deserializer and never edits storage.
        if (loadHeldContraption(container, holdingChunkMap, contraption.uuid())) {
            return true;
        }

        final List<GlobalSavedSubLevelPointer> pointers = new ArrayList<>();

        if (contraption.storagePointer() != null) {
            pointers.add(contraption.storagePointer());
        }

        final HoldingSubLevel held = holdingChunkMap.getHoldingSubLevel(contraption.uuid());
        if (held != null && held.pointer() != null && !pointers.contains(held.pointer())) {
            pointers.add(held.pointer());
        }

        if (pointers.isEmpty()) {
            pointers.addAll(findSubLevelPointers(holdingChunkMap.getStorage(), contraption.uuid(), player));
        }

        for (final GlobalSavedSubLevelPointer pointer : pointers) {
            try {
                holdingChunkMap.snatchAndLoad(pointer, contraption.uuid());
            } catch (RuntimeException e) {
                SableFinder.LOGGER.warn("Sable failed to load contraption {} from pointer {}", contraption.uuid(), pointer, e);
            }

            if (container.getSubLevel(contraption.uuid()) != null) {
                return true;
            }
        }

        // Pointer-based loading failed. The pointer may be broken or missing (for example after
        // a crash that did not flush the holding-chunk index to disk). Fall back to reading the
        // stored record directly, reinstating a valid pointer, and loading the contraption along
        // with its dependencies.
        return loadContraptionAndDepsFromRecord(server, level, container, holdingChunkMap, contraption.uuid(), player);
    }

    /**
     * Loads a contraption that Sable already has in its global holding map. This also loads
     * held dependencies first, in dependency order, because Sable normally loads them as a chain.
     */
    private static boolean loadHeldContraption(@NotNull ServerSubLevelContainer container,
                                               @NotNull SubLevelHoldingChunkMap holdingChunkMap,
                                               @NotNull UUID uuid) {
        if (holdingChunkMap.getHoldingSubLevel(uuid) == null) {
            return false;
        }

        final LinkedHashSet<UUID> chain = new LinkedHashSet<>();
        collectHeldDependencyChain(holdingChunkMap, uuid, new HashSet<>(), chain);

        for (final UUID id : chain) {
            if (container.getSubLevel(id) != null) {
                continue;
            }

            final HoldingSubLevel held = holdingChunkMap.getHoldingSubLevel(id);
            if (held == null) {
                continue;
            }

            try {
                holdingChunkMap.loadHoldingSubLevel(held);
            } catch (RuntimeException e) {
                SableFinder.LOGGER.warn("Sable failed to load held sub-level {} for contraption {}", id, uuid, e);
            }
        }

        return container.getSubLevel(uuid) != null;
    }

    private static void collectHeldDependencyChain(@NotNull SubLevelHoldingChunkMap holdingChunkMap,
                                                   @NotNull UUID uuid,
                                                   @NotNull Set<UUID> visited,
                                                   @NotNull LinkedHashSet<UUID> ordered) {
        if (!visited.add(uuid)) {
            return;
        }

        final HoldingSubLevel held = holdingChunkMap.getHoldingSubLevel(uuid);
        if (held == null) {
            return;
        }

        for (final UUID dependency : held.data().dependencies()) {
            collectHeldDependencyChain(holdingChunkMap, dependency, visited, ordered);
        }

        ordered.add(uuid);
    }

    /** Loads (if needed) then teleports the player to the contraption's saved position. */
    public static boolean loadAndTeleport(@NotNull MinecraftServer server, @NotNull ServerPlayer player,
                                          @NotNull SableContraptionData contraption) {
        final ServerLevel level = contraption.dimension() == null ? null : server.getLevel(contraption.dimension());
        if (level == null) {
            report(Optional.of(player), "sablefinder.message.error.title",
                    Component.translatable("sablefinder.message.teleport.no_dimension", contraption.uuid().toString()));
            return false;
        }

        if (!loadContraption(server, contraption, Optional.of(player))) {
            report(Optional.of(player), "sablefinder.message.error.title",
                    Component.translatable("sablefinder.message.teleport.load_failed", contraption.uuid().toString()));
            return false;
        }

        final Vector3d position = contraption.pose().position();
        player.teleportTo(level, position.x, position.y, position.z, Set.of(), player.getYRot(), player.getXRot());
        return true;
    }

    private record LevelScan(
            ServerLevel level,
            SubLevelStorage storage,
            Set<UUID> loadedUuids,
            Set<UUID> lockedUuids,
            Map<UUID, SubLevelData> liveSubLevels,
            Set<UUID> removedUuids,
            Set<GlobalSavedSubLevelPointer> queuedDeletions,
            BitSet occupiedPlots,
            boolean occupancyReliable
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
                invalidateContraptionUuidCache();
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
                invalidateContraptionUuidCache();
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

    /**
     * Finds a stored contraption record by UUID by reading every storage file on disk,
     * independent of the holding-chunk index. This can find contraptions whose pointer
     * index entry was lost (for example after a crash that did not flush storage).
     * Returns a valid {@link GlobalSavedSubLevelPointer} for the record, or null if no
     * record exists on disk.
     */
    private static @Nullable GlobalSavedSubLevelPointer findStoredPointerByRecord(
            @NotNull SubLevelStorage storage, @NotNull UUID uuid, @Nullable Optional<ServerPlayer> player) {
        final Path folder = storage.getFolder();
        final File[] storageFiles = folder.toFile().listFiles((dir, name) -> name.endsWith(SubLevelStorageFile.FILE_EXTENSION));
        if (storageFiles == null) {
            return null;
        }

        for (final File storageFile : storageFiles) {
            final String fileName = storageFile.getName();
            final String withoutExtension = fileName.substring(0, fileName.length() - SubLevelStorageFile.FILE_EXTENSION.length());
            final String[] parts = withoutExtension.split("\\.");
            // r.X.Z.<storageIndex>.slvls
            if (parts.length != 4) {
                continue;
            }
            final short storageIndex;
            try {
                storageIndex = Short.parseShort(parts[3]);
            } catch (final NumberFormatException e) {
                continue;
            }

            try (final SubLevelStorageFile sf = new SubLevelStorageFile(
                    folder.resolve(fileName),
                    folder.resolve("r." + parts[1] + "." + parts[2] + "." + storageIndex + ".s"))) {
                final int capacity = sf.getTotalIndexCapacity();
                for (int index = 0; index < capacity; index++) {
                    final CompoundTag tag = sf.read(index);
                    if (tag == null) {
                        continue;
                    }
                    final SubLevelData data = SubLevelSerializer.fromData(tag);
                    if (data == null || !uuid.equals(data.uuid())) {
                        continue;
                    }
                    return new GlobalSavedSubLevelPointer(chunkPosOf(data), storageIndex, (short) index);
                }
            } catch (final IOException e) {
                SableFinder.LOGGER.warn("Failed to read sub-level storage file {} while searching for contraption {}", storageFile, uuid, e);
            }
        }
        return null;
    }

    /**
     * Reinstates a pointer in Sable's holding-chunk index so that {@link SubLevelHoldingChunkMap#snatchAndLoad}
     * can find and load the stored record. Creates the holding chunk if it is not already in memory or on disk.
     * Never touches the record data itself - only the index entry is added.
     *
     * @return true if a new pointer index entry was added, false if it was already indexed.
     */
    private static boolean reinstatePointer(
            @NotNull SubLevelHoldingChunkMap holdingChunkMap,
            @NotNull SubLevelStorage storage,
            @NotNull GlobalSavedSubLevelPointer pointer) {
        final ChunkPos chunkPos = pointer.chunkPos();
        final SavedSubLevelPointer local = pointer.local();

        SubLevelHoldingChunk chunk = storage.attemptLoadHoldingChunk(chunkPos);
        if (chunk == null) {
            chunk = new SubLevelHoldingChunk(chunkPos);
        }

        for (final SavedSubLevelPointer p : chunk.getSubLevelPointers()) {
            if (p.storageIndex() == local.storageIndex() && p.subLevelIndex() == local.subLevelIndex()) {
                return false; // already indexed
            }
        }

        chunk.getSubLevelPointers().add(local);
        storage.attemptSaveHoldingChunk(chunkPos, chunk);
        return true;
    }

    /**
     * Loads {@code uuid} and all of its dependencies from their stored records on disk.
     * This is used when the contraption's pointer is broken or missing and Sable cannot
     * load it through the normal holding-chunk path (for example after a crash that did
     * not save the holding-chunk index).
     *
     * Dependencies are loaded depth-first so that a contraption is only loaded after its
     * own dependencies are present.
     *
     * @return true if the contraption was successfully loaded.
     */
    private static boolean loadContraptionAndDepsFromRecord(
            @NotNull MinecraftServer server,
            @NotNull ServerLevel level,
            @NotNull ServerSubLevelContainer container,
            @NotNull SubLevelHoldingChunkMap holdingChunkMap,
            @NotNull UUID uuid,
            @Nullable Optional<ServerPlayer> player) {

        return loadContraptionAndDepsFromRecord(server, level, container, holdingChunkMap,
                holdingChunkMap.getStorage(), uuid, player, new HashSet<>());
    }

    private static boolean loadContraptionAndDepsFromRecord(
            @NotNull MinecraftServer server,
            @NotNull ServerLevel level,
            @NotNull ServerSubLevelContainer container,
            @NotNull SubLevelHoldingChunkMap holdingChunkMap,
            @NotNull SubLevelStorage storage,
            @NotNull UUID uuid,
            @Nullable Optional<ServerPlayer> player,
            @NotNull Set<UUID> visited) {

        if (!visited.add(uuid)) {
            return container.getSubLevel(uuid) != null;
        }

        if (container.getSubLevel(uuid) != null) {
            return true; // already loaded
        }

        // Find the stored record on disk and reinstate its pointer in the holding-chunk index.
        final GlobalSavedSubLevelPointer pointer = findStoredPointerByRecord(storage, uuid, player);
        if (pointer == null) {
            SableFinder.LOGGER.warn("No stored record found on disk for contraption {} in {}",
                    uuid, level.dimension().location());
            return false;
        }

        reinstatePointer(holdingChunkMap, storage, pointer);

        // Read the record to get its dependencies, then load them depth-first.
        final SubLevelData data = storage.attemptLoadSubLevel(pointer.chunkPos(), pointer.local());
        if (data != null) {
            for (final UUID dependency : data.dependencies()) {
                loadContraptionAndDepsFromRecord(server, level, container, holdingChunkMap,
                        storage, dependency, player, visited);
            }
        }

        // Now load this contraption itself.
        try {
            holdingChunkMap.snatchAndLoad(pointer, uuid);
        } catch (RuntimeException e) {
            SableFinder.LOGGER.warn("Sable failed to load contraption {} from reinstated pointer {}", uuid, pointer, e);
        }

        return container.getSubLevel(uuid) != null;
    }

    private static void compatPreScanInit() {
        AeroClaimsCompat.getInstance().ifPresent((compat) -> {
            compat.saveData();
            // more compatibles might come soon
        });
    }
}


