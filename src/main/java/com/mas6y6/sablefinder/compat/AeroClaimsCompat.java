package com.mas6y6.sablefinder.compat;

import com.mapter.aeroclaims.claim.ClaimManager;
import com.mapter.aeroclaims.screen.ClaimBlockMenu;
import com.mapter.aeroclaims.sublevel.RegisteredSublevelManager;
import com.mapter.aeroclaims.sublevel.SableShipUtils;
import com.mapter.aeroclaims.sublevel.UnregisteredSublevelManager;
import com.mas6y6.sablefinder.mixin.aeroclaims.RegisteredSublevelManagerAccessor;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.NotNull;

import java.util.*;

public class AeroClaimsCompat {
    private static final AeroClaimsCompat INSTANCE = new AeroClaimsCompat();
    private final HashMap<UUID, Claim> registeredContraptions = new HashMap<>();

    public static @NotNull Optional<AeroClaimsCompat> getInstance() {
        if (!isInstalled()) {
            return Optional.empty();
        }

        return Optional.of(INSTANCE);
    }

    public static boolean isInstalled() {
        try {
            Class.forName(
                    "com.mapter.aeroclaims.Aeroclaims",
                    false,
                    AeroClaimsCompat.class.getClassLoader()
            );
        } catch (ClassNotFoundException e) {
            return false;
        }

        return true;
    }

    public void saveData() {
        RegisteredSublevelManager.saveNow();
        UnregisteredSublevelManager.saveNow(); // running this as well because the mod might want to run this as well because I am copying what the dump command does.

        Map<String, RegisteredSublevelManager.ShipRegistration> ships = RegisteredSublevelManagerAccessor.sableFinder$getShipRegistrations();

        ships.forEach((key, value) -> {
            registeredContraptions.compute(
                    UUID.fromString(key),
                    (uuid, claim) -> new Claim(saveBooleanWrap(value.active), value.blocksMax, value.blocksUsed, UUID.fromString(value.ownerUuid))
            );
        });
    }

    public @NotNull Optional<Claim> getClaim(UUID uuid) {
        return Optional.ofNullable(registeredContraptions.get(uuid));
    }


    public record Claim(boolean isActivated, int blocksMax, int blocksUsed, UUID ownerUUID) { }

    private static boolean saveBooleanWrap(Boolean value) {
        if (value == null) {
            return false;
        }
        return value;
    }
}
