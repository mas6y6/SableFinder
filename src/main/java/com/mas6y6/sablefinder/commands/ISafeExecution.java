package com.mas6y6.sablefinder.commands;

import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.NotNull;

@FunctionalInterface
public interface ISafeExecution {
    void safeExecute(@NotNull ServerPlayer player);
}
