package com.mas6y6.sablefinder;

import com.mas6y6.sablefinder.client.ClientPayloadHandler;
import com.mas6y6.sablefinder.client.SableFinderScreen;
import com.mas6y6.sablefinder.config.ConfigClient;
import com.mas6y6.sablefinder.networking.PacketRequests;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.commands.Commands;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;

import java.io.IOException;

@Mod(value = SableFinder.MODID, dist = Dist.CLIENT)
public class SableFinderClient {
    public static final Logger LOGGER = LogUtils.getLogger();
    public static final SystemToast.SystemToastId SYSTEM_TOAST_ID = new SystemToast.SystemToastId();
    public static final SystemToast.SystemToastId PROGRESS_TOAST_ID = new SystemToast.SystemToastId();

    // Top-of-screen scan/search progress bar state, driven by ClientScanProgressPacket.
    private static volatile boolean scanProgressActive = false;
    private static volatile @NotNull net.minecraft.network.chat.Component scanProgressLabel = net.minecraft.network.chat.Component.empty();

    public static void setScanProgress(@NotNull net.minecraft.network.chat.Component label) {
        scanProgressLabel = label;
        scanProgressActive = true;
    }

    public static void clearScanProgress() {
        scanProgressActive = false;
    }

    private static @NotNull ModContainer modContainer;

    public SableFinderClient(@NotNull IEventBus modEventBus, @NotNull ModContainer modContainer) {
        SableFinderClient.modContainer = modContainer;

        modContainer.registerConfig(ModConfig.Type.CLIENT, ConfigClient.SPEC);
        modEventBus.register(this);
        NeoForge.EVENT_BUS.addListener(this::onLoggingOut);
        NeoForge.EVENT_BUS.addListener(this::onRegisterClientCommands);
        NeoForge.EVENT_BUS.addListener(this::onRenderGui);

        modContainer.registerExtensionPoint(
                IConfigScreenFactory.class,
                ConfigurationScreen::new
        );
    }

    private void onRegisterClientCommands(@NotNull RegisterClientCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("sablefinder")
                        .then(Commands.literal("config").executes(context -> {
                            final Minecraft minecraft = Minecraft.getInstance();
                            assert minecraft.screen != null;
                            minecraft.setScreen(new ConfigurationScreen(modContainer, minecraft.screen));
                            return 0;
                        }))
        );
    }

    @SubscribeEvent
    public void registerKeybinds(@NotNull RegisterKeyMappingsEvent event) {
        event.register(Keybinds.REFRESH_KEY.get());
        event.register(Keybinds.GO_TO_NEXT_CONTRAPTION_KEY.get());
        event.register(Keybinds.GO_TO_PREVIOUS_CONTRAPTION_KEY.get());
    }

    private void onRenderGui(RenderGuiEvent.Post event) {
        if (!scanProgressActive) {
            return;
        }

        final var graphics = event.getGuiGraphics();
        final int screenWidth = graphics.guiWidth();
        final int barWidth = Math.min(220, screenWidth - 40);
        final int barX = (screenWidth - barWidth) / 2;
        final int barY = 6;
        final int barHeight = 4;

        // Track.
        graphics.fill(barX, barY, barX + barWidth, barY + barHeight, 0xCC101216);

        // Animated indeterminate fill so progress is visible even without a known total.
        final long now = System.currentTimeMillis();
        final int cycle = 1600;
        final double phase = (now % cycle) / (double) cycle;
        final int fillWidth = (int) (barWidth * 0.35);
        final int fillX = barX + (int) ((barWidth - fillWidth) * phase);
        graphics.fill(fillX, barY, fillX + fillWidth, barY + barHeight, 0xFF7FB4FF);

        graphics.drawString(
                Minecraft.getInstance().font,
                scanProgressLabel,
                barX,
                barY + barHeight + 2,
                0xFFFFFFFF,
                true
        );
    }

    private void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        PacketRequests.failAll(new IOException("Client disconnected"));
        ClientPayloadHandler.setServerVersion(null);
        SableFinderScreen.forgetSession();
    }
}