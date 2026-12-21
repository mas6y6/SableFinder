package com.mas6y6.sablefinder;

import com.mas6y6.sablefinder.networking.CheckExistencePacket;
import com.mas6y6.sablefinder.networking.ClientScanProgressPacket;
import com.mas6y6.sablefinder.networking.ClientToastMessagePacket;
import com.mas6y6.sablefinder.networking.OpenGUIPacket;
import com.mas6y6.sablefinder.networking.PacketRequests;
import com.mas6y6.sablefinder.sable.SableContraptionData;
import com.mas6y6.sablefinder.sable.SableStorageRepair;
import com.mas6y6.sablefinder.sable.SableUtils;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static net.minecraft.commands.Commands.argument;

public class SFCommands {
    private static final long RESPONSE_TIMEOUT_SECONDS = 5;

    public static void register(@NotNull CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(
                Commands.literal("sablefinder")
                        .then(
                                Commands.literal("view_uuid")
                                        .requires(source -> source.hasPermission(Commands.LEVEL_ADMINS))
                                        .then(
                                                argument("uuid", StringArgumentType.string())
                                                        .suggests((context,builder) -> {
                                                            SableUtils.getCachedContraptionUuids(
                            context.getSource().getServer(),
                            Optional.ofNullable(context.getSource().getPlayer())
                    )
                                                                    .forEach(uuid -> builder.suggest(uuid.toString()));

                                                            return builder.buildFuture();
                                                        })
                                                        .requires(source -> source.hasPermission(Commands.LEVEL_ADMINS))
                                                        .executes(SFCommands::executeViewUuid)
                                        )
                        )
                        .then(Commands.literal("teleport")
                                .requires(source -> source.hasPermission(Commands.LEVEL_ADMINS))
                                .then(
                                        argument("uuid", StringArgumentType.string())
                                                .suggests((context, builder) -> {
                                                    SableUtils.getCachedContraptionUuids(
                                                            context.getSource().getServer(),
                                                            Optional.ofNullable(context.getSource().getPlayer())
                                                    ).forEach(uuid -> builder.suggest(uuid.toString()));
                                                    return builder.buildFuture();
                                                })
                                                .executes(SFCommands::executeTeleport)
                                ))
                        .then(Commands.literal("open")
                                .requires(source -> source.hasPermission(Commands.LEVEL_ADMINS))
                                .executes(SFCommands::executeOpenGui))
                        .then(Commands.literal("rescan")
                                .requires(source -> source.hasPermission(Commands.LEVEL_ADMINS))
                                .executes(SFCommands::executeRescan))
                        .then(Commands.literal("repair")
                                .requires(source -> source.hasPermission(Commands.LEVEL_ADMINS))
                                .then(Commands.literal("scan").executes(ctx -> executeRepair(ctx, false)))
                                .then(Commands.literal("apply").executes(ctx -> executeRepair(ctx, true)))
                                .then(Commands.literal("inspect")
                                        .then(
                                                argument("uuid", StringArgumentType.string())
                                                        .suggests((context, builder) -> {
                                                            SableUtils.getCachedContraptionUuids(
                                                                    context.getSource().getServer(),
                                                                    Optional.ofNullable(context.getSource().getPlayer())
                                                            ).forEach(uuid -> builder.suggest(uuid.toString()));
                                                            return builder.buildFuture();
                                                        })
                                                        .executes(SFCommands::executeInspect)
                                        )))
        );
    }


    /** Clears the contraption caches and forces a full storage scan, repopulating the cache. */
    private static int executeRescan(@NotNull CommandContext<CommandSourceStack> context) {
        final MinecraftServer server = context.getSource().getServer();
        final ServerPlayer player = context.getSource().getPlayer();

        SableUtils.invalidateContraptionUuidCache();
        ClientScanProgressPacket.send(player, true, Component.translatable("sablefinder.message.search.starting"));

        SableUtils.getAllContraptionsAsync(server, null, player == null ? Optional.empty() : Optional.of(player))
                .whenComplete((list, error) -> server.execute(() -> {
                    ClientScanProgressPacket.send(player, false, Component.empty());

                    if (error != null) {
                        SableFinder.LOGGER.error("Failed to rescan contraptions", error);
                        context.getSource().sendFailure(Component.translatable("sablefinder.message.command_error", String.valueOf(error.getMessage())));
                        return;
                    }

                    context.getSource().sendSuccess(
                            () -> Component.literal("[SableFinder] Rescan complete: " + list.size() + " contraptions cached."),
                            false
                    );
                }));

        return 1;
    }

    private static int executeViewUuid(@NotNull CommandContext<CommandSourceStack> context) {
        if (!context.getSource().isPlayer()) {
            context.getSource().sendFailure(Component.translatable("sablefinder.message.not_player"));
            return 1;

        }

        try {
            var entity = context.getSource().getEntityOrException();
            if (entity instanceof ServerPlayer player) {
                MinecraftServer server = context.getSource().getServer();
                CompletableFuture.supplyAsync(() -> awaitClientResponse(player))
                        .thenAcceptAsync(response -> {
                            if (response == null) {
                                context.getSource().sendFailure(Component.translatable("sablefinder.message.client_mod_missing"));
                                return;
                            }

                            if (!isVersionCompatible(response)) {
                                notifyVersionMismatch(player, response);
                                return;
                            }

                            final Optional<UUID> selectedUuid;
                            try {
                                selectedUuid = Optional.of(UUID.fromString(context.getArgument("uuid", String.class)));
                            } catch (Exception e) {
                                context.getSource().sendFailure(Component.translatable("sablefinder.message.invalid_uuid"));
                                return;
                            }

                            server.execute(() -> PacketDistributor.sendToPlayer(player, new OpenGUIPacket(selectedUuid)));
                        }, server);
            } else {
                context.getSource().sendFailure(Component.translatable("sablefinder.message.not_player"));
                return 0;
            }
        } catch (Exception e) {
            context.getSource().sendFailure(Component.translatable("sablefinder.message.command_error", e.getMessage()));
            SableFinder.LOGGER.error("An error occurred while executing the SableFinder command", e);
        }

        return 0;
    }

    private static int executeOpenGui(@NotNull CommandContext<CommandSourceStack> context) {
        if (!context.getSource().isPlayer()) {
            context.getSource().sendFailure(Component.translatable("sablefinder.message.not_player"));
            return 1;
        }

        try {
            var entity = context.getSource().getEntityOrException();
            if (entity instanceof ServerPlayer player) {
                MinecraftServer server = context.getSource().getServer();
                CompletableFuture.supplyAsync(() -> awaitClientResponse(player))
                        .thenAcceptAsync(response -> {
                            if (response == null) {
                                context.getSource().sendFailure(Component.literal("Client does not have the SableFinder mod installed."));
                                return;
                            }

                            if (!isVersionCompatible(response)) {
                                notifyVersionMismatch(player, response);
                                return;
                            }

                            server.execute(() -> PacketDistributor.sendToPlayer(player, new OpenGUIPacket(Optional.empty())));
                        }, server);
            } else {
                context.getSource().sendFailure(Component.translatable("sablefinder.message.not_player"));
                return 0;
            }
        } catch (Exception e) {
            context.getSource().sendFailure(Component.translatable("sablefinder.message.command_error", e.getMessage()));
            SableFinder.LOGGER.error("An error occurred while executing the SableFinder command", e);
        }

        return 0;
    }

    private static int executeTeleport(@NotNull CommandContext<CommandSourceStack> context) {
        if (!context.getSource().isPlayer()) {
            context.getSource().sendFailure(Component.translatable("sablefinder.message.not_player"));
            return 1;
        }

        final UUID uuid;
        try {
            uuid = UUID.fromString(context.getArgument("uuid", String.class));
        } catch (Exception e) {
            context.getSource().sendFailure(Component.translatable("sablefinder.message.invalid_uuid"));
            return 0;
        }

        final var entity = context.getSource().getEntity();
        if (!(entity instanceof ServerPlayer player)) {
            context.getSource().sendFailure(Component.translatable("sablefinder.message.not_player"));
            return 1;
        }

        final MinecraftServer server = context.getSource().getServer();

        // Loaded and held contraptions can be resolved immediately. Only fall back to the
        // batched full-storage scan when Sable has no in-memory copy of the UUID.
        final SableContraptionData direct = SableUtils.findTeleportTarget(server, uuid);
        if (direct != null) {
            completeTeleport(context, server, player, uuid, direct);
            return 1;
        }

        SableUtils.getContraptionAsync(server, uuid, Optional.of(player))
                .whenComplete((contraption, error) -> {
                    if (error != null) {
                        server.execute(() -> {
                            SableFinder.LOGGER.error("Failed to look up contraption {} for teleport", uuid, error);
                            context.getSource().sendFailure(Component.translatable("sablefinder.message.command_error", String.valueOf(error.getMessage())));
                        });
                        return;
                    }

                    if (contraption == null) {
                        server.execute(() -> context.getSource().sendFailure(
                                Component.translatable("sablefinder.message.teleport.not_found", uuid.toString())));
                        return;
                    }

                    completeTeleport(context, server, player, uuid, contraption);
                });

        return 1;
    }

    private static void completeTeleport(@NotNull CommandContext<CommandSourceStack> context,
                                         @NotNull MinecraftServer server,
                                         @NotNull ServerPlayer player,
                                         @NotNull UUID uuid,
                                         @NotNull SableContraptionData contraption) {
        server.execute(() -> {
            if (!SableUtils.loadAndTeleport(server, player, contraption)) {
                context.getSource().sendFailure(Component.translatable("sablefinder.message.teleport.failed", uuid.toString()));
                return;
            }

            context.getSource().sendSuccess(
                    () -> Component.translatable("sablefinder.message.teleport.success", uuid.toString()),
                    false
            );
        });
    }

    private static int executeInspect(@NotNull CommandContext<CommandSourceStack> context) {
        final UUID uuid;
        try {
            uuid = UUID.fromString(context.getArgument("uuid", String.class));
        } catch (Exception e) {
            context.getSource().sendFailure(Component.translatable("sablefinder.message.invalid_uuid"));
            return 0;
        }

        final MinecraftServer server = context.getSource().getServer();
        Optional<ServerPlayer> player = Optional.ofNullable(context.getSource().getPlayer());
        context.getSource().sendSystemMessage(Component.literal("[SableFinder] Inspecting contraption " + uuid + "..."));

        try {
            SableStorageRepair.InspectionReport report = SableStorageRepair.inspect(server, uuid, player);
            context.getSource().sendSystemMessage(Component.literal("[SableFinder] Inspect: " + report.summary()));
            for (String detail : report.details()) {
                context.getSource().sendSystemMessage(Component.literal("[SableFinder] - " + detail));
            }

            try {
                java.nio.file.Path reportPath = com.mas6y6.sablefinder.sable.SaveReport.save(server, report);
                context.getSource().sendSystemMessage(Component.literal("[SableFinder] Report saved: " + reportPath.toAbsolutePath()));
            } catch (Exception e) {
                SableFinder.LOGGER.error("Failed to save SableFinder inspection report", e);
                context.getSource().sendSystemMessage(Component.literal("[SableFinder] Failed to save report: " + e.getMessage()));
            }
            return 1;
        } catch (Exception e) {
            SableFinder.LOGGER.error("Sable contraption inspection failed for {}", uuid, e);
            context.getSource().sendFailure(Component.literal("[SableFinder] Inspect failed: " + e.getMessage()));
            return 0;
        }
    }

    private static int executeRepair(@NotNull CommandContext<CommandSourceStack> context, boolean apply) {
        MinecraftServer server = context.getSource().getServer();
        Optional<ServerPlayer> player = Optional.ofNullable(context.getSource().getPlayer());
        context.getSource().sendSystemMessage(Component.literal("[SableFinder] " + (apply ? "Applying" : "Scanning") + " Sable storage pointer repair... (backup world first)"));

        try {
            SableStorageRepair.RepairReport report = apply
                    ? SableStorageRepair.apply(server, player)
                    : SableStorageRepair.scan(server, player);

            context.getSource().sendSystemMessage(Component.literal("[SableFinder] Repair " + (apply ? "apply" : "scan") + ": " + report.summary()));
            int shown = 0;
            for (String detail : report.details()) {
                if (shown++ >= 20) {
                    context.getSource().sendSystemMessage(Component.literal("[SableFinder] ... " + (report.details().size() - 20) + " more (see log)"));
                    break;
                }
                context.getSource().sendSystemMessage(Component.literal("[SableFinder] - " + detail));
            }
            for (String detail : report.details()) {
                SableFinder.LOGGER.info("[SableRepair] {}", detail);
            }
            java.nio.file.Path reportPath = null;
            try {
                reportPath = com.mas6y6.sablefinder.sable.SaveReport.save(server, report);
                context.getSource().sendSystemMessage(Component.literal("[SableFinder] Report saved: " + reportPath.toAbsolutePath()));
            } catch (Exception e) {
                SableFinder.LOGGER.error("Failed to save SableFinder repair report", e);
                context.getSource().sendSystemMessage(Component.literal("[SableFinder] Failed to save report: " + e.getMessage()));
            }
            if (apply) {
                SableUtils.invalidateContraptionUuidCache();
                context.getSource().sendSystemMessage(Component.literal("[SableFinder] Repair applied. Restart server if contraptions were still stuck."));
            } else {
                context.getSource().sendSystemMessage(Component.literal("[SableFinder] Dry run only. Use '/sablefinder repair apply' to apply fixes."));
            }
            return 1;
        } catch (Exception e) {
            SableFinder.LOGGER.error("Sable storage repair failed", e);
            context.getSource().sendFailure(Component.literal("[SableFinder] Repair failed: " + e.getMessage()));
            return 0;
        }
    }

    private static @Nullable CheckExistencePacket awaitClientResponse(@NotNull ServerPlayer player) {
        final UUID requestId = PacketRequests.newId();
        try {
            final CheckExistencePacket response = PacketRequests
                    .sendToPlayer(player, new CheckExistencePacket(requestId, true, false, SableFinder.getVersion(), ""))
                    .get(RESPONSE_TIMEOUT_SECONDS, TimeUnit.SECONDS);

            return response.isClientHasMod() ? response : null;
        } catch (TimeoutException e) {
            PacketRequests.cancel(requestId);
            return null;
        } catch (Exception e) {
            PacketRequests.cancel(requestId);
            SableFinder.LOGGER.error("An error occurred while verifying that the client has the SableFinder mod installed", e);
            return null;
        }
    }

    private static boolean isVersionCompatible(@NotNull CheckExistencePacket response) {
        final String serverVersion = SableFinder.getVersion();
        final String clientVersion = response.clientVersion();

        if (serverVersion.equals(clientVersion)) {
            return true;
        }

        SableFinder.LOGGER.warn(
                "Refusing to open the SableFinder UI for a client running version {} while the server runs {}",
                clientVersion,
                serverVersion
        );

        return false;
    }

    private static void notifyVersionMismatch(@NotNull ServerPlayer player, @NotNull CheckExistencePacket response) {
        PacketDistributor.sendToPlayer(player, new ClientToastMessagePacket(ClientToastMessagePacket.SLOT_SYSTEM,
                Component.translatable("sablefinder.message.version_mismatch.title"),
                Component.translatable(
                        "sablefinder.message.version_mismatch.body",
                        response.clientVersion(),
                        SableFinder.getVersion()
                )
        ));
    }
}
