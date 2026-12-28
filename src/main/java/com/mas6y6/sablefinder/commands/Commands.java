package com.mas6y6.sablefinder.commands;

import com.mas6y6.sablefinder.SableFinder;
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
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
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

public class Commands {
    private static final long RESPONSE_TIMEOUT_SECONDS = 5;

    public static void register(@NotNull CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(
                net.minecraft.commands.Commands.literal("sablefinder")
                        .then(
                                net.minecraft.commands.Commands.literal("view_uuid")
                                        .requires(source -> source.hasPermission(net.minecraft.commands.Commands.LEVEL_ADMINS))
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
                                                        .requires(source -> source.hasPermission(net.minecraft.commands.Commands.LEVEL_ADMINS))
                                                        .executes(Commands::executeViewUuid)
                                        )
                        )
                        .then(net.minecraft.commands.Commands.literal("teleport")
                                .requires(source -> source.hasPermission(net.minecraft.commands.Commands.LEVEL_ADMINS))
                                .then(
                                        argument("uuid", StringArgumentType.string())
                                                .suggests((context, builder) -> {
                                                    SableUtils.getCachedContraptionUuids(
                                                            context.getSource().getServer(),
                                                            Optional.ofNullable(context.getSource().getPlayer())
                                                    ).forEach(uuid -> builder.suggest(uuid.toString()));
                                                    return builder.buildFuture();
                                                })
                                                .executes(Commands::executeTeleport)
                                ))
                        .then(net.minecraft.commands.Commands.literal("open")
                                .requires(source -> source.hasPermission(net.minecraft.commands.Commands.LEVEL_ADMINS))
                                .executes(Commands::executeOpenGui))
                        .then(net.minecraft.commands.Commands.literal("rescan")
                                .requires(source -> source.hasPermission(net.minecraft.commands.Commands.LEVEL_ADMINS))
                                .executes(Commands::executeRescan))
                        .then(net.minecraft.commands.Commands.literal("repair")
                                .requires(source -> source.hasPermission(net.minecraft.commands.Commands.LEVEL_ADMINS))
                                .then(net.minecraft.commands.Commands.literal("scan")
                                        .executes(ctx -> executeRepair(ctx, false)))
                                .then(net.minecraft.commands.Commands.literal("apply")
                                        .executes(Commands::executeRepairPrompt)
                                        .then(net.minecraft.commands.Commands.literal("confirm")
                                                .executes(ctx -> executeRepair(ctx, true))))
                                .then(net.minecraft.commands.Commands.literal("inspect")
                                        .then(
                                                argument("uuid", StringArgumentType.string())
                                                        .suggests((context, builder) -> {
                                                            SableUtils.getCachedContraptionUuids(
                                                                    context.getSource().getServer(),
                                                                    Optional.ofNullable(context.getSource().getPlayer())
                                                            ).forEach(uuid -> builder.suggest(uuid.toString()));
                                                            return builder.buildFuture();
                                                        })
                                                        .executes(Commands::executeInspect)
                                        )))
        );
    }


    /** Clears the contraption caches and forces a full storage scan, repopulating the cache. */
    private static int executeRescan(@NotNull CommandContext<CommandSourceStack> context) {
        final MinecraftServer server = context.getSource().getServer();
        final ServerPlayer player = context.getSource().getPlayer();

        SableUtils.invalidateContraptionUuidCache();
        context.getSource().sendSystemMessage(Component.literal("§7[§6SableFinder§7]§r Rescanning... ( This may take a bit )"));

        SableUtils.getAllContraptionsAsync(server, null, player == null ? Optional.empty() : Optional.of(player))
                .whenComplete((list, error) -> server.execute(() -> {
                    ClientScanProgressPacket.send(player, false, Component.empty());

                    if (error != null) {
                        SableFinder.LOGGER.error("Failed to rescan contraptions", error);
                        context.getSource().sendFailure(Component.translatable("sablefinder.message.command_error", String.valueOf(error.getMessage())));
                        return;
                    }

                    context.getSource().sendSuccess(
                            () -> Component.literal("§7[§6SableFinder§7]§r Rescan complete: " + list.size() + " contraptions cached."),
                            false
                    );
                }));

        return 1;
    }

    private static int executeViewUuid(@NotNull CommandContext<CommandSourceStack> context) {
        safeExecution(context, player -> {
            final UUID uuid;
            try {
                uuid = UUID.fromString(context.getArgument("uuid", String.class));
            } catch (Exception e) {
                context.getSource().sendFailure(Component.translatable("sablefinder.message.invalid_uuid"));
                return;
            }

            PacketDistributor.sendToPlayer(player, new OpenGUIPacket(Optional.of(uuid)));
        });

        return 1;
    }

    private static int executeOpenGui(@NotNull CommandContext<CommandSourceStack> context) {
        safeExecution(context, player -> PacketDistributor.sendToPlayer(player, new OpenGUIPacket(Optional.empty())));

        return 1;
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

        SableUtils.getContraptionAsync(server, uuid, Optional.of(player), SableUtils.ScanMode.POINTER)
                .thenComposeAsync(contraption -> {
                    if (contraption != null) {
                        return CompletableFuture.completedFuture(contraption);
                    }
                    // Pointer mode walks the holding-chunk index. If the pointer was lost (for
                    // example after a crash that did not flush storage) the contraption will not
                    // be found, so fall back to record mode which reads every storage file
                    // independent of the index.
                    return SableUtils.getContraptionAsync(server, uuid, Optional.of(player),
                            SableUtils.ScanMode.RECORD);
                }, server)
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
                    () -> Component.literal("§7[§6SableFinder§7]§r ").append(Component.translatable("sablefinder.message.teleport.success", uuid.toString())),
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
        context.getSource().sendSystemMessage(Component.literal("§7[§6SableFinder§7]§r Inspecting contraption " + uuid + "..."));

        try {
            SableStorageRepair.InspectionReport report = SableStorageRepair.inspect(server, uuid, player);
            context.getSource().sendSystemMessage(Component.literal("=================§7[§6SableFinder§7]§r===================="));
            context.getSource().sendSystemMessage(Component.literal("Mode: Inspect"));
            context.getSource().sendSystemMessage(Component.empty());
            context.getSource().sendSystemMessage(Component.literal("Target UUID: " + report.uuid()));
            context.getSource().sendSystemMessage(Component.literal("Findings: " + report.details().size() + " finding(s)"));

            context.getSource().sendSystemMessage(Component.empty());

            for (String detail : report.details()) {
                context.getSource().sendSystemMessage(Component.literal("- " + detail));
            }

            context.getSource().sendSystemMessage(Component.literal("================================================="));

            try {
                java.nio.file.Path reportPath = com.mas6y6.sablefinder.sable.SaveReport.save(server, report);
                context.getSource().sendSystemMessage(Component.literal("§7[§6SableFinder§7]§r Report saved: " + reportPath.toAbsolutePath()));
            } catch (Exception e) {
                SableFinder.LOGGER.error("Failed to save SableFinder inspection report", e);
                context.getSource().sendSystemMessage(Component.literal("§7[§6SableFinder§7]§r Failed to save report: " + e.getMessage()));
            }
            return 1;
        } catch (Exception e) {
            SableFinder.LOGGER.error("Sable contraption inspection failed for {}", uuid, e);
            context.getSource().sendFailure(Component.literal("§7[§6SableFinder§7]§r Inspect failed: " + e.getMessage()));
            return 0;
        }
    }

    /** Warns that apply mutates storage and asks for a clickable confirmation before running. */
    private static int executeRepairPrompt(@NotNull CommandContext<CommandSourceStack> context) {
        context.getSource().sendSuccess(
                () -> Component.translatable("sablefinder.message.repair.apply_warning"),
                false
        );
        context.getSource().sendSuccess(
                () -> Component.translatable("sablefinder.message.repair.confirm_button")
                        .withStyle(style -> style
                                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/sablefinder repair apply confirm"))
                                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                                        Component.translatable("sablefinder.message.repair.confirm_hover")))),
                false
        );
        return 1;
    }

    private static int executeRepair(@NotNull CommandContext<CommandSourceStack> context, boolean apply) {
        MinecraftServer server = context.getSource().getServer();
        Optional<ServerPlayer> player = Optional.ofNullable(context.getSource().getPlayer());
        context.getSource().sendSystemMessage(Component.literal("§7[§6SableFinder§7]§r " + (apply ? "Applying" : "Scanning") + " Sable storage pointers... (backup world first)"));

        try {
            SableStorageRepair.RepairReport report = apply
                    ? SableStorageRepair.apply(server, player)
                    : SableStorageRepair.scan(server, player);

            context.getSource().sendSystemMessage(Component.literal("=================§7[§6SableFinder§7]§r===================="));
            if (apply) {
                context.getSource().sendSystemMessage(Component.literal("Mode: Apply repairs"));
            } else {
                context.getSource().sendSystemMessage(Component.literal("Mode: Scan"));
            }
            context.getSource().sendSystemMessage(Component.empty());
            context.getSource().sendSystemMessage(Component.literal("Scanned Records: " + report.scannedRecords()));
            context.getSource().sendSystemMessage(Component.literal("Scanned Pointers: " + report.scannedPointers()));
            context.getSource().sendSystemMessage(Component.literal("Skipped Loaded contraptions: " + ( report.loadedSkipped() > 0 ? "§e" : ""  ) + report.loadedSkipped()));

            context.getSource().sendSystemMessage(Component.empty());

            context.getSource().sendSystemMessage(
                    Component.literal("Dangling Pointers: "
                    + ( report.danglingPointers() > 0 ? "§c" : ""  )
                            + report.danglingPointers())
            );

            context.getSource().sendSystemMessage(
                    Component.literal("Duplicate Pointers: "
                            + ( report.duplicatePointers() > 0 ? "§c" : ""  )
                            + report.duplicatePointers())
            );

            context.getSource().sendSystemMessage(
                    Component.literal("Misplaced Pointers: "
                            + ( report.misplacedPointers() > 0 ? "§c" : ""  )
                            + report.misplacedPointers())
            );

            context.getSource().sendSystemMessage(
                    Component.literal("Unreadable Records: "
                            + ( report.unreadableRecords() > 0 ? "§c" : ""  )
                            + report.unreadableRecords())
            );

            context.getSource().sendSystemMessage(Component.empty());

            if (apply) {
                context.getSource().sendSystemMessage(Component.literal("Fixed: "
                        + ( report.fixed() > 0 ? "§a" : ""  )
                        + report.fixed()));
            }

            context.getSource().sendSystemMessage(Component.empty());

            context.getSource().sendSystemMessage(Component.literal("Findings: " + report.details().size() + " finding(s)"));

            context.getSource().sendSystemMessage(Component.empty());
            int shown = 0;
            for (String detail : report.details()) {
                if (shown++ >= 20) {
                    context.getSource().sendSystemMessage(Component.literal(" ... " + (report.details().size() - 20) + " more (see log)"));
                    break;
                }
                context.getSource().sendSystemMessage(Component.literal(" - " + detail));
            }
            for (String detail : report.details()) {
                SableFinder.LOGGER.info("§7[§6SableFinder§7]§r {}", detail);
            }

            context.getSource().sendSystemMessage(Component.literal("================================================="));
            java.nio.file.Path reportPath = null;
            try {
                reportPath = com.mas6y6.sablefinder.sable.SaveReport.save(server, report);
                context.getSource().sendSystemMessage(Component.literal("§7[§6SableFinder§7]§r Report saved: " + reportPath.toAbsolutePath()));
            } catch (Exception e) {
                SableFinder.LOGGER.error("Failed to save SableFinder repair report", e);
                context.getSource().sendSystemMessage(Component.literal("§7[§6SableFinder§7]§r Failed to save report: " + e.getMessage()));
            }
            if (apply) {
                SableUtils.invalidateContraptionUuidCache();
                context.getSource().sendSystemMessage(Component.literal("§7[§6SableFinder§7]§r Repair applied. Restart server if contraptions were still stuck."));
            } else {
                context.getSource().sendSystemMessage(Component.literal("§7[§6SableFinder§7]§r Dry run only. Use '/sablefinder repair apply' to apply fixes."));
            }
            return 1;
        } catch (Exception e) {
            SableFinder.LOGGER.error("Sable storage repair failed", e);
            context.getSource().sendFailure(Component.literal("§7[§6SableFinder§7]§r Repair failed: " + e.getMessage()));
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
            return false;
        }

        SableFinder.LOGGER.warn(
                "Refusing to open the SableFinder UI for a client running version '{}' while the server runs '{}' (lengths {} vs {})",
                clientVersion,
                serverVersion,
                clientVersion.length(),
                serverVersion.length()
        );

        return true;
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

    /**
     * Runs {@code callback} on the server thread only after confirming the player's client has
     * the SableFinder mod installed and a matching version. Otherwise, the reason is reported and
     * the callback is skipped.
     */
    private static void safeExecution(@NotNull CommandContext<CommandSourceStack> context, ISafeExecution callback) {
        try {
            var entity = context.getSource().getEntityOrException();
            if (entity instanceof ServerPlayer player) {
                MinecraftServer server = context.getSource().getServer();
                CompletableFuture.supplyAsync(() -> awaitClientResponse(player))
                        .thenAcceptAsync(response -> {
                            if (response == null) {
                                // A client without the mod cannot resolve our lang keys, so send a literal.
                                context.getSource().sendFailure(Component.literal("The client does not have the SableFinder mod installed."));
                                return;
                            }

                            if (isVersionCompatible(response)) {
                                notifyVersionMismatch(player, response);
                                return;
                            }

                            callback.safeExecute(player);
                        }, server);
            } else {
                context.getSource().sendFailure(Component.translatable("sablefinder.message.not_player"));
            }
        } catch (Exception e) {
            context.getSource().sendFailure(Component.translatable("sablefinder.message.command_error", e.getMessage()));
            SableFinder.LOGGER.error("An error occurred while executing the SableFinder command", e);
        }
    }
}
