package com.mas6y6.sablefinder.compat;

import com.mas6y6.sablefinder.SableFinder;
import org.jetbrains.annotations.NotNull;

import java.util.Optional;

public class AeroClaimsCompat {
    private static AeroClaimsCompat INSTANCE;

    public static void test() {

    }

    public static @NotNull Optional<AeroClaimsCompat> getInstance() {
        try {
            Class.forName("com.mapter.aeroclaims.Aeroclaims");
        } catch (ClassNotFoundException e) {
            SableFinder.LOGGER.error("AeroClaims not found");

            return Optional.empty();
        }

        if (INSTANCE == null) {
            INSTANCE = new AeroClaimsCompat();
        }

        return Optional.of(INSTANCE);
    }

    public static boolean isInstalled() {
        try {
            Class.forName("com.mapter.aeroclaims.Aeroclaims");
        } catch (ClassNotFoundException e) {
            return false;
        }

        return true;
    }


}
