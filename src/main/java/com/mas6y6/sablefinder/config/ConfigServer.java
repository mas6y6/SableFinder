package com.mas6y6.sablefinder.config;

import net.neoforged.neoforge.common.ModConfigSpec;

public class ConfigServer {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    public static final ModConfigSpec.IntValue SUGGESTION_CACHE_TTL_MS = BUILDER
            .comment(
                    "How long (in milliseconds) the cached list of contraption UUIDs stays fresh.",
                    "This only feeds the argument suggestions for /sablefinder view_uuid.",
                    "Every refresh scans every stored sub-level on disk, so a larger value trades",
                    "stale suggestions for far less IO."
            )
            .translation("sablefinder.configuration.suggestion_cache_ttl_ms")
            .defineInRange("suggestions.cacheTtlMs", 30_000, 0, 3_600_000);

    public static final ModConfigSpec.IntValue CONTRAPTION_DATA_CACHE_TTL_MS = BUILDER
            .comment(
                    "How long (in milliseconds) cached contraption records stay fresh for single-contraption lookups.",
                    "A fresh cache lets the UI and /sablefinder resolve one contraption without rescanning storage.",
                    "Set to 0 to always rescan."
            )
            .translation("sablefinder.configuration.contraption_data_cache_ttl_ms")
            .defineInRange("cache.contraptionDataTtlMs", 30_000, 0, 3_600_000);

    public static final ModConfigSpec.BooleanValue REPAIR_ON_SERVER_START = BUILDER
            .comment(
                    "Run Sable sub-level storage pointer repair (apply) automatically when the server starts.",
                    "This runs before Sable loads its force-loaded sub-levels, so stale pointers are fixed early.",
                    "It scans storage on the server thread and may add startup time on large worlds.",
                    "Back up your world before enabling this on an important save."
            )
            .translation("sablefinder.configuration.repair_on_server_start")
            .define("storage.repairOnServerStart", false);

    public static final ModConfigSpec SPEC = BUILDER.build();

    public static long suggestionCacheTtlMs() {
        return clamp(SUGGESTION_CACHE_TTL_MS.get());
    }

    public static long contraptionDataCacheTtlMs() {
        return clamp(CONTRAPTION_DATA_CACHE_TTL_MS.get());
    }

    public static boolean repairOnServerStart() {
        return REPAIR_ON_SERVER_START.get();
    }

    private static long clamp(int value) {
        return Math.max(0L, value);
    }
}