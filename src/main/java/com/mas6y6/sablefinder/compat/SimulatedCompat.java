package com.mas6y6.sablefinder.compat;

import com.mas6y6.sablefinder.SableFinder;
import com.mas6y6.sablefinder.mixininterface.ISableFinder$PhysicsStaffServerHandler;
import dev.simulated_team.simulated.content.physics_staff.PhysicsStaffServerHandler;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public class SimulatedCompat {
    private static final SimulatedCompat INSTANCE = new SimulatedCompat();

    private SimulatedCompat() {

    }

    public static @NotNull Optional<SimulatedCompat> getInstance() {
        if (!isInstalled()) {
            return Optional.empty();
        }

        return Optional.of(INSTANCE);
    }

    public static boolean isInstalled() {
        try {
            Class.forName(
                    "dev.simulated_team.simulated.Simulated",
                    false,
                    SimulatedCompat.class.getClassLoader()
            );
        } catch (ClassNotFoundException e) {
            return false;
        }

        return true;
    }


    public @Nullable ISableFinder$PhysicsStaffServerHandler getPhysicsStaffServerHandler(MinecraftServer server) {
        var level = server.overworld();

        if (PhysicsStaffServerHandler.get(level) instanceof ISableFinder$PhysicsStaffServerHandler handler) {
            return handler;
        }

        return null;
    }
    public @NotNull Set<UUID> getLockedContraptions(@Nullable MinecraftServer server) {
        final ISableFinder$PhysicsStaffServerHandler handler = getPhysicsStaffServerHandler(server);

        return handler == null ? Set.of() : handler.sableFinder$lockedContraptions();
    }
}
