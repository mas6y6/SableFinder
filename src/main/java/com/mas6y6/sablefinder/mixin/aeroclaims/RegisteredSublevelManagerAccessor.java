package com.mas6y6.sablefinder.mixin.aeroclaims;

import com.mapter.aeroclaims.sublevel.RegisteredSublevelManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

@Mixin(
        targets = "com.mapter.aeroclaims.sublevel.RegisteredSublevelManager"
)
public interface RegisteredSublevelManagerAccessor {
    @Accessor("registeredShips")
    static Map<String, RegisteredSublevelManager.ShipRegistration> sableFinder$getShipRegistrations() {
        throw new AssertionError();
    }
}
