package com.mas6y6.sablefinder.sable;

import com.mas6y6.sablefinder.SableFinder;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.storage.HoldingSubLevel;
import dev.ryanhcode.sable.sublevel.storage.holding.GlobalSavedSubLevelPointer;
import dev.ryanhcode.sable.sublevel.storage.holding.SavedSubLevelPointer;
import dev.ryanhcode.sable.sublevel.storage.holding.SubLevelHoldingChunk;
import dev.ryanhcode.sable.sublevel.storage.holding.SubLevelHoldingChunkMap;
import dev.ryanhcode.sable.sublevel.storage.region.SubLevelRegionFile;
import dev.ryanhcode.sable.sublevel.storage.serialization.SubLevelData;
import dev.ryanhcode.sable.sublevel.storage.serialization.SubLevelStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.*;

public final class SableStorageRepair {
    private SableStorageRepair() {
    }

    public record RepairReport(
            int scannedPointers,
            int scannedRecords,
            int loadedSkipped,
            int danglingPointers,
            int duplicatePointers,
            int misplacedPointers,
            int unreadableRecords,
            int fixed,
            List<String> details
    ) {
        public String summary() {
            return "scannedPointers=" + scannedPointers
                    + ", scannedRecords=" + scannedRecords
                    + ", loadedSkipped=" + loadedSkipped
                    + ", danglingPointers=" + danglingPointers
                    + ", duplicatePointers=" + duplicatePointers
                    + ", misplacedPointers=" + misplacedPointers
                    + ", unreadableRecords=" + unreadableRecords
                    + ", fixed=" + fixed;
        }
    }

    private record RecordRef(GlobalSavedSubLevelPointer pointer, SubLevelData data) {
    }

    public static @NotNull RepairReport scan(@NotNull MinecraftServer server, Optional<ServerPlayer> player) {
        return run(server, player, false);
    }

    public static @NotNull RepairReport apply(@NotNull MinecraftServer server, Optional<ServerPlayer> player) {
        return run(server, player, true);
    }

    private static @NotNull RepairReport run(@NotNull MinecraftServer server, Optional<ServerPlayer> player, boolean apply) {
        int scannedPointers = 0;
        int scannedRecords = 0;
        int loadedSkipped = 0;
        int danglingPointers = 0;
        int duplicatePointers = 0;
        int misplacedPointers = 0;
        int unreadableRecords = 0;
        int fixed = 0;
        List<String> details = new ArrayList<>();

        for (ServerLevel level : server.getAllLevels()) {
            ServerSubLevelContainer container = ServerSubLevelContainer.getContainer(level);
            if (container == null) continue;

            SubLevelHoldingChunkMap holdingChunkMap = container.getHoldingChunkMap();
            SubLevelStorage storage = holdingChunkMap.getStorage();
            Set<UUID> liveUuids = collectLiveUuids(container, holdingChunkMap);
            Map<Long, SubLevelHoldingChunk> loadedHoldingChunks = getLoadedHoldingChunks(holdingChunkMap);

            Map<UUID, List<RecordRef>> byUuid = new LinkedHashMap<>();

            File[] regionFiles = storage.getFolder().toFile().listFiles((dir, name) -> name.endsWith(SubLevelRegionFile.FILE_EXTENSION));
            if (regionFiles == null) continue;

            for (File regionFile : regionFiles) {
                String fileName = regionFile.getName();
                String withoutExtension = fileName.substring(0, fileName.length() - SubLevelRegionFile.FILE_EXTENSION.length());
                String[] parts = withoutExtension.split("\\.");
                if (parts.length != 3) continue;
                final int regionX;
                final int regionZ;
                try {
                    regionX = Integer.parseInt(parts[1]);
                    regionZ = Integer.parseInt(parts[2]);
                } catch (NumberFormatException e) {
                    continue;
                }

                for (int localX = 0; localX < SubLevelRegionFile.SIDE_LENGTH; localX++) {
                    for (int localZ = 0; localZ < SubLevelRegionFile.SIDE_LENGTH; localZ++) {
                        ChunkPos chunkPos = new ChunkPos(
                                regionX * SubLevelRegionFile.SIDE_LENGTH + localX,
                                regionZ * SubLevelRegionFile.SIDE_LENGTH + localZ
                        );
                        SubLevelHoldingChunk holdingChunk = loadHoldingChunk(storage, loadedHoldingChunks, chunkPos);
                        if (holdingChunk == null) continue;

                        for (SavedSubLevelPointer pointer : new ArrayList<>(holdingChunk.getSubLevelPointers())) {
                            scannedPointers++;
                            GlobalSavedSubLevelPointer global = new GlobalSavedSubLevelPointer(chunkPos, pointer.storageIndex(), pointer.subLevelIndex());
                            SubLevelData data;
                            try {
                                data = storage.attemptLoadSubLevel(chunkPos, pointer);
                            } catch (RuntimeException e) {
                                unreadableRecords++;
                                details.add("[" + level.dimension().location() + "] Unreadable record at " + global + ": " + e.getMessage());
                                continue;
                            }
                            if (data == null) {
                                danglingPointers++;
                                details.add("[" + level.dimension().location() + "] Dangling pointer (no record): " + global);
                                if (apply && removePointer(storage, loadedHoldingChunks, chunkPos, global)) fixed++;
                                continue;
                            }
                            scannedRecords++;
                            data.setOriginLoadedChunk(chunkPos);
                            byUuid.computeIfAbsent(data.uuid(), k -> new ArrayList<>()).add(new RecordRef(global, data));
                        }
                    }
                }
            }

            for (Map.Entry<UUID, List<RecordRef>> entry : byUuid.entrySet()) {
                UUID uuid = entry.getKey();
                List<RecordRef> refs = entry.getValue();
                if (liveUuids.contains(uuid)) {
                    loadedSkipped++;
                    continue;
                }

                RecordRef canonical = chooseCanonical(refs);
                ChunkPos canonicalChunk = canonicalChunk(canonical.data(), canonical.pointer().chunkPos());
                GlobalSavedSubLevelPointer canonicalPointer = canonical.pointer();

                boolean wrongChunk = !canonical.pointer().chunkPos().equals(canonicalChunk);
                boolean missingIndex = !containsPointer(storage, loadedHoldingChunks, canonicalChunk, canonical.pointer().local());
                if (wrongChunk || missingIndex) {
                    misplacedPointers++;
                    details.add("[" + level.dimension().location() + "] Misindexed " + uuid + ": " + canonical.pointer() + " -> canonical chunk " + canonicalChunk);
                    if (apply) {
                        GlobalSavedSubLevelPointer moved = reindexRecord(storage, loadedHoldingChunks, canonicalChunk, canonical.data(), canonical.pointer());
                        if (moved != null) {
                            canonicalPointer = moved;
                            fixed++;
                        }
                    }
                }

                for (RecordRef ref : refs) {
                    if (samePointer(ref.pointer(), canonicalPointer)) continue;
                    duplicatePointers++;
                    details.add("[" + level.dimension().location() + "] Duplicate/stale pointer for " + uuid + ": " + ref.pointer() + " (keep " + canonicalPointer + ")");
                    if (apply && removePointerAndClearSlot(storage, loadedHoldingChunks, ref.pointer())) fixed++;
                }

                if (apply && !samePointer(canonical.pointer(), canonicalPointer)) {
                    removePointerAndClearSlot(storage, loadedHoldingChunks, canonical.pointer());
                }
            }

            if (apply) {
                try {
                    storage.flush();
                } catch (IOException e) {
                    SableFinder.LOGGER.error("Failed to flush sub-level storage after repair for {}", level.dimension().location(), e);
                    details.add("[" + level.dimension().location() + "] Flush failed: " + e.getMessage());
                }
            }
        }

        return new RepairReport(scannedPointers, scannedRecords, loadedSkipped, danglingPointers, duplicatePointers, misplacedPointers, unreadableRecords, fixed, details);
    }

    private static boolean samePointer(GlobalSavedSubLevelPointer a, GlobalSavedSubLevelPointer b) {
        return a.chunkPos().equals(b.chunkPos())
                && a.storageIndex() == b.storageIndex()
                && a.subLevelIndex() == b.subLevelIndex();
    }

    private static @NotNull RecordRef chooseCanonical(@NotNull List<RecordRef> refs) {
        RecordRef best = refs.get(0);
        for (RecordRef ref : refs) {
            if (score(ref) > score(best)) best = ref;
        }
        return best;
    }

    private static int score(@NotNull RecordRef ref) {
        int score = 0;
        ChunkPos canonical = canonicalChunk(ref.data(), ref.pointer().chunkPos());
        if (ref.pointer().chunkPos().equals(canonical)) score += 10;
        if (ref.data().fullTag() != null && !ref.data().fullTag().isEmpty()) score += 2;
        return score;
    }

    private static @NotNull ChunkPos canonicalChunk(@NotNull SubLevelData data, @NotNull ChunkPos fallback) {
        try {
            Vector3d pos = data.pose().position();
            if (Double.isFinite(pos.x) && Double.isFinite(pos.y) && Double.isFinite(pos.z)) {
                return new ChunkPos(BlockPos.containing(pos.x, pos.y, pos.z));
            }
        } catch (RuntimeException ignored) {
        }
        ChunkPos origin = data.getOriginLoadedChunk();
        return origin != null ? origin : fallback;
    }

    private static @NotNull Set<UUID> collectLiveUuids(@NotNull ServerSubLevelContainer container, @NotNull SubLevelHoldingChunkMap holdingChunkMap) {
        Set<UUID> uuids = new HashSet<>();
        for (ServerSubLevel subLevel : container.getAllSubLevels()) {
            uuids.add(subLevel.getUniqueId());
        }
        for (HoldingSubLevel holding : readHoldingSubLevels(holdingChunkMap)) {
            uuids.add(holding.data().uuid());
        }
        return uuids;
    }

    private static @NotNull Collection<HoldingSubLevel> readHoldingSubLevels(@NotNull SubLevelHoldingChunkMap holdingChunkMap) {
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
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return List.of();
    }

    @SuppressWarnings("unchecked")
    private static @NotNull Map<Long, SubLevelHoldingChunk> getLoadedHoldingChunks(@NotNull SubLevelHoldingChunkMap holdingChunkMap) {
        try {
            final Field field = SubLevelHoldingChunkMap.class.getDeclaredField("loadedHoldingChunks");
            field.setAccessible(true);
            final Object value = field.get(holdingChunkMap);
            if (value instanceof Map<?, ?> map) {
                return (Map<Long, SubLevelHoldingChunk>) map;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return Map.of();
    }

    private static @Nullable SubLevelHoldingChunk loadHoldingChunk(@NotNull SubLevelStorage storage,
                                                                   @NotNull Map<Long, SubLevelHoldingChunk> loadedHoldingChunks,
                                                                   @NotNull ChunkPos chunkPos) {
        SubLevelHoldingChunk loaded = loadedHoldingChunks.get(chunkPos.toLong());
        if (loaded != null) return loaded;
        return storage.attemptLoadHoldingChunk(chunkPos);
    }

    private static boolean containsPointer(@NotNull SubLevelStorage storage,
                                           @NotNull Map<Long, SubLevelHoldingChunk> loadedHoldingChunks,
                                           @NotNull ChunkPos chunkPos,
                                           @NotNull SavedSubLevelPointer pointer) {
        SubLevelHoldingChunk chunk = loadHoldingChunk(storage, loadedHoldingChunks, chunkPos);
        if (chunk == null) return false;
        for (SavedSubLevelPointer p : chunk.getSubLevelPointers()) {
            if (p.storageIndex() == pointer.storageIndex() && p.subLevelIndex() == pointer.subLevelIndex()) return true;
        }
        return false;
    }

    private static boolean ensurePointerIndexed(@NotNull SubLevelStorage storage,
                                                @NotNull Map<Long, SubLevelHoldingChunk> loadedHoldingChunks,
                                                @NotNull ChunkPos chunkPos,
                                                @NotNull SavedSubLevelPointer pointer) {
        SubLevelHoldingChunk chunk = loadHoldingChunk(storage, loadedHoldingChunks, chunkPos);
        if (chunk == null) chunk = new SubLevelHoldingChunk(chunkPos);
        for (SavedSubLevelPointer p : chunk.getSubLevelPointers()) {
            if (p.storageIndex() == pointer.storageIndex() && p.subLevelIndex() == pointer.subLevelIndex()) {
                return false;
            }
        }
        chunk.getSubLevelPointers().add(pointer);
        storage.attemptSaveHoldingChunk(chunkPos, chunk);
        return true;
    }

    private static boolean removePointer(@NotNull SubLevelStorage storage,
                                         @NotNull Map<Long, SubLevelHoldingChunk> loadedHoldingChunks,
                                         @NotNull ChunkPos chunkPos,
                                         @NotNull GlobalSavedSubLevelPointer pointer) {
        SubLevelHoldingChunk chunk = loadHoldingChunk(storage, loadedHoldingChunks, chunkPos);
        if (chunk == null) return false;
        boolean removed = chunk.getSubLevelPointers().removeIf(p -> p.storageIndex() == pointer.storageIndex() && p.subLevelIndex() == pointer.subLevelIndex());
        if (removed) {
            storage.attemptSaveHoldingChunk(chunkPos, chunk);
        }
        return removed;
    }

    private static boolean removePointerAndClearSlot(@NotNull SubLevelStorage storage,
                                                     @NotNull Map<Long, SubLevelHoldingChunk> loadedHoldingChunks,
                                                     @NotNull GlobalSavedSubLevelPointer pointer) {
        boolean removed = removePointer(storage, loadedHoldingChunks, pointer.chunkPos(), pointer);
        storage.attemptSaveSubLevel(pointer, null);
        return removed;
    }

    private static @Nullable GlobalSavedSubLevelPointer reindexRecord(@NotNull SubLevelStorage storage,
                                                                      @NotNull Map<Long, SubLevelHoldingChunk> loadedHoldingChunks,
                                                                      @NotNull ChunkPos canonicalChunk,
                                                                      @NotNull SubLevelData data,
                                                                      @NotNull GlobalSavedSubLevelPointer oldPointer) {
        if (canonicalChunk.equals(oldPointer.chunkPos()) && containsPointer(storage, loadedHoldingChunks, canonicalChunk, oldPointer.local())) {
            return oldPointer;
        }
        if (canonicalChunk.equals(oldPointer.chunkPos())) {
            ensurePointerIndexed(storage, loadedHoldingChunks, canonicalChunk, oldPointer.local());
            return oldPointer;
        }
        GlobalSavedSubLevelPointer newPointer = storage.attemptSaveSubLevel(canonicalChunk, data);
        if (newPointer == null) return null;
        ensurePointerIndexed(storage, loadedHoldingChunks, canonicalChunk, newPointer.local());
        if (!samePointer(oldPointer, newPointer)) {
            removePointer(storage, loadedHoldingChunks, oldPointer.chunkPos(), oldPointer);
            storage.attemptSaveSubLevel(oldPointer, null);
        }
        return newPointer;
    }
}
