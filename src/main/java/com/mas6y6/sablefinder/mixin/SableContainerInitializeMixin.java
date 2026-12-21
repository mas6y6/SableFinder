package com.mas6y6.sablefinder.mixin;

import com.mas6y6.sablefinder.SableFinder;
import com.mas6y6.sablefinder.config.ConfigServer;
import com.mas6y6.sablefinder.sable.SableStorageRepair;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Optional;

@Mixin(value = ServerSubLevelContainer.class, remap = false)
public class SableContainerInitializeMixin {
    @Inject(method = "initialize", at = @At(value = "INVOKE", target = "Ldev/ryanhcode/sable/api/sublevel/ServerSubLevelContainer;loadForceLoadedSubLevels()V"), require = 0)
    private void sablefinder$repairBeforeForceLoad(CallbackInfo ci) {
        if (!ConfigServer.repairOnServerStart()) {
            return;
        }

        final ServerSubLevelContainer self = (ServerSubLevelContainer) (Object) this;
        final ServerLevel level = self.getLevel();
        SableFinder.LOGGER.info("[SableFinder] Running Sable storage pointer SCAN for {} before Sable force-load (config enabled; not applying fixes)...", level.dimension().location());
        try {
            final SableStorageRepair.RepairReport report = SableStorageRepair.scan(level.getServer(), Optional.empty());
            SableFinder.LOGGER.info("[SableFinder] Startup scan complete for {}: {}", level.dimension().location(), report.summary());
            for (String detail : report.details()) {
                SableFinder.LOGGER.info("[SableRepair] {}", detail);
            }
            try {
                final java.nio.file.Path reportPath = com.mas6y6.sablefinder.sable.SaveReport.save(level.getServer(), report);
                SableFinder.LOGGER.info("[SableFinder] Startup scan report saved: {}", reportPath.toAbsolutePath());
            } catch (Exception e) {
                SableFinder.LOGGER.error("[SableFinder] Failed to save startup scan report", e);
            }
        } catch (Exception e) {
            SableFinder.LOGGER.error("[SableFinder] Startup Sable storage scan failed for {}", level.dimension().location(), e);
        }
    }
}
