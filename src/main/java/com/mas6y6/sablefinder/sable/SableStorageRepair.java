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
import net.minecraft.nbt.CompoundTag;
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
            boolean apply,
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

    public record InspectionReport(UUID uuid, List<String> details) {
        public String summary() {
            return "uuid=" + uuid + ", findings=" + details.size();
        }
    }

    public static @NotNull RepairReport scan(@NotNull MinecraftServer server, Optional<ServerPlayer> player) {
        return run(server, player, false);
    }

    public static @NotNull RepairReport apply(@NotNull MinecraftServer server, Optional<ServerPlayer> player) {
        return run(server, player, true);
    }

    public static @NotNull RepairReport applyLevel(@NotNull ServerLevel level, Optional<ServerPlayer> player) {
        return runForLevels(level.getServer(),List.of(level), player, true);
    }

    /** Read-only, targeted diagnostic for one contraption. Never writes Sable storage. */
    public static @NotNull InspectionReport inspect(@NotNull MinecraftServer server, @NotNull UUID uuid, Optional<ServerPlayer> player) {
        final List<String> details = new ArrayList<>();

        for (final ServerLevel level : server.getAllLevels()) {
            final ServerSubLevelContainer container = ServerSubLevelContainer.getContainer(level);
            if (container == null) continue;

            final SubLevelHoldingChunkMap holdingChunkMap = container.getHoldingChunkMap();
            final SubLevelStorage storage = holdingChunkMap.getStorage();
            final ServerSubLevel loaded = container.getSubLevel(uuid) instanceof ServerSubLevel serverSubLevel
                    ? serverSubLevel
                    : null;
            final HoldingSubLevel held = holdingChunkMap.getHoldingSubLevel(uuid);
            final Set<GlobalSavedSubLevelPointer> queuedDeletions = readQueuedDeletions(holdingChunkMap);
            final BitSet occupancy = (BitSet) container.getOccupancy().clone();

            details.add("[" + level.dimension().location() + "] loaded=" + (loaded != null)
                    + ", held=" + (held != null)
                    + ", heldPointer=" + (held != null ? held.pointer() : null)
                    + ", loadedPointer=" + (loaded != null ? loaded.getLastSerializationPointer() : null));

            if (held != null && held.pointer() != null) {
                details.add("[" + level.dimension().location() + "] heldPointerIndexedOnDisk="
                        + containsPointer(storage, Map.of(), held.pointer().chunkPos(), held.pointer().local())
                        + ", heldInRuntimeChunk=" + isHeldInRuntimeChunk(holdingChunkMap, uuid, held.pointer()));
            }

            if (held != null) {
                for (final UUID dependency : held.data().dependencies()) {
                    final HoldingSubLevel dependencyHeld = holdingChunkMap.getHoldingSubLevel(dependency);
                    details.add("[" + level.dimension().location() + "] dependency=" + dependency
                            + ", loaded=" + (container.getSubLevel(dependency) != null)
                            + ", held=" + (dependencyHeld != null)
                            + ", heldPointer=" + (dependencyHeld != null ? dependencyHeld.pointer() : null));
                }
            }

            final List<RecordRef> refs = collectStoredRefs(holdingChunkMap.getStorage(), uuid);
            if (refs.isEmpty()) {
                details.add("[" + level.dimension().location() + "] No stored record for " + uuid);
                continue;
            }

            for (final RecordRef ref : refs) {
                final CompoundTag plot = ref.data().fullTag().getCompound("plot");
                final int plotX = plot.getInt("plot_x");
                final int plotZ = plot.getInt("plot_z");
                final int index = container.getIndex(plotX, plotZ);
                final boolean occupied = occupancy.get(index);
                final boolean queued = queuedDeletions.contains(ref.pointer());

                details.add("[" + level.dimension().location() + "] pointer=" + ref.pointer()
                        + ", plot=(" + plotX + "," + plotZ + ")"
                        + ", occupancyIndex=" + index + ", occupied=" + occupied
                        + ", queuedDeletion=" + queued
                        + ", biome=" + plot.getString("biome")
                        + ", displayName=" + ref.data().fullTag().getString("display_name")
                        + ", dependencies=" + ref.data().dependencies());
            }
        }

        return new InspectionReport(uuid, details);
    }

    private static @NotNull List<RecordRef> collectStoredRefs(@NotNull SubLevelStorage storage, @NotNull UUID uuid) {
        final List<RecordRef> found = new ArrayList<>();
        final File[] regionFiles = storage.getFolder().toFile().listFiles((dir, name) -> name.endsWith(SubLevelRegionFile.FILE_EXTENSION));
        if (regionFiles == null) return found;

        for (final File regionFile : regionFiles) {
            final String fileName = regionFile.getName();
            final String withoutExtension = fileName.substring(0, fileName.length() - SubLevelRegionFile.FILE_EXTENSION.length());
            final String[] parts = withoutExtension.split("\\.");
            if (parts.length != 3) continue;

            final int regionX, regionZ;
            try {
                regionX = Integer.parseInt(parts[1]);
                regionZ = Integer.parseInt(parts[2]);
            } catch (NumberFormatException e) {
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
                        if (data == null || !uuid.equals(data.uuid())) continue;
                        found.add(new RecordRef(new GlobalSavedSubLevelPointer(chunkPos, pointer.storageIndex(), pointer.subLevelIndex()), data));
                    }
                }
            }
        }

        return found;
    }

    private static @NotNull Set<GlobalSavedSubLevelPointer> readQueuedDeletions(@NotNull SubLevelHoldingChunkMap holdingChunkMap) {
        try {
            final Field field = SubLevelHoldingChunkMap.class.getDeclaredField("queuedDeletion");
            field.setAccessible(true);
            if (field.get(holdingChunkMap) instanceof Collection<?> collection) {
                final Set<GlobalSavedSubLevelPointer> pointers = new HashSet<>();
                for (final Object value : collection) {
                    if (value instanceof GlobalSavedSubLevelPointer pointer) {
                        pointers.add(pointer);
                    }
                }
                return pointers;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return Set.of();
    }

    private static @NotNull RepairReport run(@NotNull MinecraftServer server, Optional<ServerPlayer> player, boolean apply) {
        List<ServerLevel> levels = new ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) {
            levels.add(level);
        }
        return runForLevels(server,levels, player, apply);
    }

    private static @NotNull RepairReport runForLevels(MinecraftServer server,@NotNull Iterable<ServerLevel> levels, Optional<ServerPlayer> player, boolean apply) {
        int scannedPointers = 0;
        int scannedRecords = 0;
        int loadedSkipped = 0;
        int danglingPointers = 0;
        int duplicatePointers = 0;
        int misplacedPointers = 0;
        int unreadableRecords = 0;
        int fixed = 0;
        List<String> details = new ArrayList<>();

        for (ServerLevel level : levels) {
            ServerSubLevelContainer container = ServerSubLevelContainer.getContainer(level);
            if (container == null) continue;

            SubLevelHoldingChunkMap holdingChunkMap = container.getHoldingChunkMap();
            SubLevelStorage storage = holdingChunkMap.getStorage();
            Set<UUID> liveUuids = collectLiveUuids(container, holdingChunkMap);
            Map<Long, SubLevelHoldingChunk> loadedHoldingChunks = getLoadedHoldingChunks(holdingChunkMap);

            // uuid -> refs (all pointers that resolved to a record)
            Map<UUID, List<RecordRef>> byUuid = new LinkedHashMap<>();
            // (region-chunkPosLong|storageIndex<<16|subLevelIndex) identity tracked via pointer list per record slot
            Map<String, List<GlobalSavedSubLevelPointer>> pointersBySlot = new LinkedHashMap<>();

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
                            String slotKey = slotKey(global);
                            pointersBySlot.computeIfAbsent(slotKey, k -> new ArrayList<>()).add(global);

                            SubLevelData data;
                            try {
                                // IMPORTANT: load using the pointer's own chunkPos (region/file identity), not the holding-chunk index location.
                                data = storage.attemptLoadSubLevel(global.chunkPos(), pointer);
                            } catch (RuntimeException e) {
                                unreadableRecords++;
                                details.add("[" + level.dimension().location() + "] Unreadable record at " + global + ": " + e.getMessage());
                                continue;
                            }
                            if (data == null) {
                                danglingPointers++;
                                details.add("[" + level.dimension().location() + "] Dangling pointer (no record): " + global + " (indexed in holding chunk " + chunkPos + ")");
                                if (apply && removePointerOnly(storage, loadedHoldingChunks, chunkPos, global)) fixed++;
                                continue;
                            }
                            scannedRecords++;
                            data.setOriginLoadedChunk(global.chunkPos());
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

                // Group refs by actual slot identity (same region/chunkPos+storageIndex+subLevelIndex).
                Map<String, List<RecordRef>> refsBySlot = new LinkedHashMap<>();
                for (RecordRef ref : refs) {
                    refsBySlot.computeIfAbsent(slotKey(ref.pointer()), k -> new ArrayList<>()).add(ref);
                }

                // Choose a canonical SLOT (never move record data across chunks based on pose).
                RecordRef canonical = chooseCanonical(refs);
                String canonicalSlotKey = slotKey(canonical.pointer());
                GlobalSavedSubLevelPointer canonicalPointer = canonical.pointer();

                // If UUID has multiple different record slots, keep the canonical one and remove
                // the others on apply (record + index); report-only when not applying.
                if (refsBySlot.size() > 1) {
                    duplicatePointers++;
                    details.add("[" + level.dimension().location() + "] Duplicate RECORD SLOTS for " + uuid
                            + (apply ? " (removing non-canonical slots)." : " (manual review; no slots deleted).")
                            + " Keeping pointer " + canonicalPointer);
                    for (String sk : refsBySlot.keySet()) {
                        if (sk.equals(canonicalSlotKey)) continue;
                        RecordRef other = refsBySlot.get(sk).get(0);
                        details.add("  - other slot: " + other.pointer());
                        // Only drop the extra index entry. Different chunkPos with the same
                        // storageIndex/subLevelIndex in one region share a single physical record,
                        // so clearing the record here would destroy the canonical copy too.
                        if (apply && removePointerOnly(storage, loadedHoldingChunks, other.pointer().chunkPos(), other.pointer())) fixed++;
                    }
                }

                // Fix index placement for the canonical pointer: ensure it is indexed in its own pointer chunk.
                boolean missingIndex = !containsPointer(storage, loadedHoldingChunks, canonicalPointer.chunkPos(), canonicalPointer.local());
                // Also remove stale index entries for the same slot from other holding chunks.
                List<GlobalSavedSubLevelPointer> slotPointers = pointersBySlot.getOrDefault(canonicalSlotKey, List.of());
                for (GlobalSavedSubLevelPointer p : slotPointers) {
                    if (p.chunkPos().equals(canonicalPointer.chunkPos())) continue;
                    misplacedPointers++;
                    details.add("[" + level.dimension().location() + "] Misindexed pointer for " + uuid + ": indexed in " + p.chunkPos() + " but slot belongs to " + canonicalPointer);
                    if (apply && removePointerOnly(storage, loadedHoldingChunks, p.chunkPos(), p)) fixed++;
                }
                if (missingIndex) {
                    misplacedPointers++;
                    details.add("[" + level.dimension().location() + "] Missing pointer index for " + uuid + ": " + canonicalPointer);
                    if (apply && ensurePointerIndexed(storage, loadedHoldingChunks, canonicalPointer.chunkPos(), canonicalPointer.local())) fixed++;
                }

                // Remove duplicate pointer INDEX entries that point to the SAME slot as canonical (safe: pointer-only).
                for (RecordRef ref : refs) {
                    if (samePointer(ref.pointer(), canonicalPointer)) continue;
                    if (!slotKey(ref.pointer()).equals(canonicalSlotKey)) {
                        // Different slot for same UUID: never auto-delete slot data.
                        continue;
                    }
                    duplicatePointers++;
                    details.add("[" + level.dimension().location() + "] Duplicate pointer index for " + uuid + ": " + ref.pointer() + " (keep " + canonicalPointer + ")");
                    if (apply && removePointerOnly(storage, loadedHoldingChunks, ref.pointer().chunkPos(), ref.pointer())) fixed++;
                }
            }

            // Held sub-levels are skipped by the record-based pass above. Check their runtime
            // attachment and pointer index separately, but never write record data.
            final Set<GlobalSavedSubLevelPointer> queuedDeletions = readQueuedDeletions(holdingChunkMap);
            for (final HoldingSubLevel held : readHoldingSubLevels(holdingChunkMap)) {
                final UUID heldUuid = held.data().uuid();
                if (container.getSubLevel(heldUuid) != null) continue;

                final GlobalSavedSubLevelPointer pointer = held.pointer();
                if (pointer == null || queuedDeletions.contains(pointer)) continue;

                if (!isHeldInRuntimeChunk(holdingChunkMap, heldUuid, pointer)) {
                    misplacedPointers++;
                    details.add("[" + level.dimension().location() + "] Held sub-level " + heldUuid
                            + " is desynchronized from its in-memory holding chunk at " + pointer
                            + " (teleport can load it directly from Sable's held map)");
                }

                final SubLevelData diskData;
                try {
                    diskData = storage.attemptLoadSubLevel(pointer.chunkPos(), pointer.local());
                } catch (RuntimeException e) {
                    unreadableRecords++;
                    details.add("[" + level.dimension().location() + "] Unreadable record for held sub-level "
                            + heldUuid + " at " + pointer + ": " + e.getMessage());
                    continue;
                }

                if (diskData == null) {
                    danglingPointers++;
                    details.add("[" + level.dimension().location() + "] Held pointer has no record: " + pointer);
                    continue;
                }

                if (!heldUuid.equals(diskData.uuid())) {
                    misplacedPointers++;
                    details.add("[" + level.dimension().location() + "] Held pointer " + pointer
                            + " resolves to " + diskData.uuid() + " instead of " + heldUuid);
                    continue;
                }

                if (!containsPointer(storage, Map.of(), pointer.chunkPos(), pointer.local())) {
                    misplacedPointers++;
                    details.add("[" + level.dimension().location() + "] Missing disk pointer index for held sub-level "
                            + heldUuid + ": " + pointer);
                    if (apply && ensurePointerIndexed(storage, loadedHoldingChunks, pointer.chunkPos(), pointer.local())) fixed++;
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

        return new RepairReport(scannedPointers, scannedRecords, loadedSkipped, danglingPointers, duplicatePointers, misplacedPointers, unreadableRecords, fixed, apply, details);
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
        // Prefer a pointer that is indexed in its own slot chunk (consistent indexing) over pose-derived guesses.
        score += 1;
        if (ref.data().fullTag() != null && !ref.data().fullTag().isEmpty()) score += 2;
        return score;
    }

    private static String slotKey(@NotNull GlobalSavedSubLevelPointer p) {
        return p.chunkPos().x + ":" + p.chunkPos().z + ":" + p.storageIndex() + ":" + p.subLevelIndex();
    }

    private static boolean removePointerOnly(@NotNull SubLevelStorage storage,
                                             @NotNull Map<Long, SubLevelHoldingChunk> loadedHoldingChunks,
                                             @NotNull ChunkPos chunkPos,
                                             @NotNull GlobalSavedSubLevelPointer pointer) {
        // Remove only the holding-chunk index entry. NEVER clear the slot record.
        return removePointer(storage, loadedHoldingChunks, chunkPos, pointer);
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

    /** True when Sable's in-memory holding chunk actually owns this held sub-level. */
    private static boolean isHeldInRuntimeChunk(@NotNull SubLevelHoldingChunkMap holdingChunkMap,
                                                @NotNull UUID uuid,
                                                @Nullable GlobalSavedSubLevelPointer pointer) {
        final Map<Long, SubLevelHoldingChunk> loadedHoldingChunks = getLoadedHoldingChunks(holdingChunkMap);

        if (pointer != null) {
            final SubLevelHoldingChunk chunk = loadedHoldingChunks.get(pointer.chunkPos().toLong());
            if (chunk != null) {
                for (final HoldingSubLevel held : chunk.getLoadedHoldingSubLevels()) {
                    if (uuid.equals(held.data().uuid())) return true;
                }
            }
        }

        for (final SubLevelHoldingChunk chunk : loadedHoldingChunks.values()) {
            for (final HoldingSubLevel held : chunk.getLoadedHoldingSubLevels()) {
                if (uuid.equals(held.data().uuid())) return true;
            }
        }
        return false;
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

}
