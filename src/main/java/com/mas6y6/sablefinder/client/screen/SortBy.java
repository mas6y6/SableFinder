package com.mas6y6.sablefinder.client.screen;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.NotNull;

public enum SortBy {
    LOADED(1),
    HAS_NAME(2),
    IS_LOCKED(3),
    IS_CLAIM_ACTIVE(4);

    public static final StreamCodec<ByteBuf, SortBy> STREAM_CODEC =
            ByteBufCodecs.idMapper(SortBy::byId, SortBy::getId);

    private final int id;

    SortBy(int i) {
        this.id = i;
    }

    public static @NotNull SortBy byId(int id) {
        for (SortBy value : values()) {
            if (value.id == id) {
                return value;
            }
        }
        return LOADED;
    }

    public int getId() {
        return id;
    }

    /**
     * Steps to the next option that is actually usable, wrapping around.
     *
     * <p>IS_LOCKED is only meaningful when Create Aeronautics: Simulated is installed, since that is what
     * populates the locked set; without it every contraption would report unlocked.
     * IS_CLAIM_ACTIVE is only meaningful when Create Aeronautics: Claims is installed, since that is what
     * populates the claim activation state; without it every contraption would report inactive.
     */
    public @NotNull SortBy next(boolean simulatedInstalled, boolean aeroClaimsInstalled) {
        final SortBy[] options = values();

        for (int i = 1; i <= options.length; i++) {
            final SortBy candidate = options[(ordinal() + i) % options.length];
            if (candidate.isAvailable(simulatedInstalled, aeroClaimsInstalled)) {
                return candidate;
            }
        }

        return this;
    }

    public boolean isAvailable(boolean simulatedInstalled, boolean aeroClaimsInstalled) {
        return (this != IS_LOCKED || simulatedInstalled) && (this != IS_CLAIM_ACTIVE || aeroClaimsInstalled);
    }

    public @NotNull String translationKey() {
        return switch (this) {
            case LOADED -> "sablefinder.ui.sortby.loaded";
            case HAS_NAME -> "sablefinder.ui.sortby.has_name";
            case IS_LOCKED -> "sablefinder.ui.sortby.is_locked";
            case IS_CLAIM_ACTIVE -> "sablefinder.ui.sortby.is_claim_active";
        };
    }
}