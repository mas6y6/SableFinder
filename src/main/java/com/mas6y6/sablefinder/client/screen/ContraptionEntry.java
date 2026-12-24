package com.mas6y6.sablefinder.client.screen;

import java.util.UUID;

public record ContraptionEntry(
        UUID uuid,
        String name,
        boolean nameEmpty,
        boolean isLoaded,
        boolean isLocked,
        boolean isClaimActive,
        String dimension
) {
}