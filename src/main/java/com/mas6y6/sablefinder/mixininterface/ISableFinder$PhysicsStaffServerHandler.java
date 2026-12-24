package com.mas6y6.sablefinder.mixininterface;

import java.util.Set;
import java.util.UUID;

public interface ISableFinder$PhysicsStaffServerHandler {
    void sableFinder$lockContraption(UUID uuid);
    void sableFinder$unlockContraption(UUID uuid);
    boolean sableFinder$isContraptionLocked(UUID uuid);

    Set<UUID> sableFinder$lockedContraptions();
}