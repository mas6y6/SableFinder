package com.mas6y6.sablefinder.client.screen;

import com.mas6y6.sablefinder.compat.AeroClaimsCompat;
import com.mas6y6.sablefinder.compat.SimulatedCompat;
import com.mas6y6.sablefinder.sable.SableContraptionData;
import com.mas6y6.sablefinder.utils.TagFormatter;
import dev.ryanhcode.sable.companion.math.BoundingBox3d;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.sublevel.storage.holding.GlobalSavedSubLevelPointer;
import io.wispforest.owo.ui.component.ButtonComponent;
import io.wispforest.owo.ui.component.Components;
import io.wispforest.owo.ui.component.LabelComponent;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

final class ContraptionDetailsView {

    private final FlowLayout previewContainer;
    private final FlowLayout detailsContent;
    private final Callbacks callbacks;

    ContraptionDetailsView(
            @NotNull FlowLayout previewContainer,
            @NotNull FlowLayout detailsContent,
            @NotNull Callbacks callbacks
    ) {
        this.previewContainer = previewContainer;
        this.detailsContent = detailsContent;
        this.callbacks = callbacks;
    }

    void display(@NotNull SableContraptionData data) {
        previewContainer.clearChildren();
        detailsContent.clearChildren();

        Contraption3DViewComponent preview = new Contraption3DViewComponent(data);
        previewContainer.child(new PreviewToolbar().build(preview));
        previewContainer.child(preview);

        IdentityCard identityCard = new IdentityCard();

        detailsContent.child(identityCard.build(data));

        detailsContent.child(new ActionsCard(callbacks).build(data));

        detailsContent.child(new PoseCard().build(data));

        new MotionCard().build(data).ifPresent(detailsContent::child);

        if (SimulatedCompat.isInstalled()) {
            detailsContent.child(new SimulatedCompatCard().build(data, callbacks));
        }

        if (AeroClaimsCompat.isInstalled()) {
            detailsContent.child(new AeroClaimsCompatCard().build(data, callbacks));
        }

        detailsContent.child(new StorageCard().build(data));

        new DependenciesCard(callbacks).build(data).ifPresent(detailsContent::child);
        detailsContent.child(new DebugCard().build(data));
    }

    private static final class PreviewToolbar {

        private @NotNull FlowLayout build(@NotNull Contraption3DViewComponent preview) {
            FlowLayout toolbar = Containers.horizontalFlow(Sizing.fill(100), Sizing.fixed(18));
            toolbar.verticalAlignment(VerticalAlignment.CENTER);
            toolbar.gap(2);

            ButtonComponent autoRotateButton = Components.button(
                    OwoUtils.rotateLabel(preview.isAutoRotate()),
                    button -> {
                        preview.toggleAutoRotate();
                        button.setMessage(OwoUtils.rotateLabel(preview.isAutoRotate()));
                    }
            );
            autoRotateButton.horizontalSizing(Sizing.fixed(45));
            autoRotateButton.verticalSizing(Sizing.fixed(18));
            preview.setOnAutoRotateChanged(enabled -> autoRotateButton.setMessage(OwoUtils.rotateLabel(enabled)));

            ButtonComponent wireframeButton = Components.button(
                    OwoUtils.wireframeLabel(preview.isShowBoundingBox()),
                    button -> {
                        preview.toggleBoundingBox();
                        button.setMessage(OwoUtils.wireframeLabel(preview.isShowBoundingBox()));
                    }
            );
            wireframeButton.horizontalSizing(Sizing.fixed(45));
            wireframeButton.verticalSizing(Sizing.fixed(18));

            // resetView() clears auto-rotate itself and fires the listener above.
            ButtonComponent resetButton = Components.button(
                    Component.translatable("sablefinder.ui.button.reset"),
                    button -> preview.resetView()
            );
            resetButton.horizontalSizing(Sizing.fixed(40));
            resetButton.verticalSizing(Sizing.fixed(18));

            toolbar.child(autoRotateButton);
            toolbar.child(wireframeButton);
            toolbar.child(resetButton);

            preview.horizontalSizing(Sizing.fill(100));
            preview.verticalSizing(Sizing.expand());
            return toolbar;
        }
    }

    private static final class IdentityCard {

        private @Nullable LabelComponent lockedStateLabel;

        private @NotNull FlowLayout build(@NotNull SableContraptionData data) {
            Component name = data.displayName() != null && !data.displayName().isEmpty()
                    ? Component.literal(data.displayName())
                    : Component.translatable("sablefinder.ui.untitled", data.uuid().toString().substring(0, 8));

            FlowLayout card = OwoUtils.createSectionCard(Component.literal("§e").append(name));
            card.child(OwoUtils.createCopyButton(name));

            FlowLayout rows = Containers.verticalFlow(Sizing.fill(100), Sizing.content());
            rows.gap(2);
            addValue(rows, "sablefinder.ui.uuid", Component.literal("§f" + data.uuid()),
                    OwoUtils.createCopyButton(Component.literal(data.uuid().toString())));

            Component dimensionValue = data.dimension() != null
                    ? Component.literal(data.dimension().location().toString())
                    : Component.translatable("sablefinder.ui.list.unknown_dimension");
            if (data.dimension() != null) {
                addValue(rows, "sablefinder.ui.dimension", Component.literal("§f").append(dimensionValue),
                        OwoUtils.createCopyButton(Component.literal(data.dimension().location().toString())));
            } else {
                addValue(rows, "sablefinder.ui.dimension", Component.literal("§f").append(dimensionValue));
            }

            addValue(rows, "sablefinder.ui.loaded", Component.translatable(
                    data.isLoaded() ? "sablefinder.ui.true" : "sablefinder.ui.false"
            ));

            card.child(rows);
            return card;
        }

        @Nullable LabelComponent lockedStateLabel() {
            return lockedStateLabel;
        }

        private static void addValue(FlowLayout rows, String key, Component value) {
            rows.child(Components.label(Component.translatable(key)));
            rows.child(Components.label(value));
        }

        private static void addValue(
                FlowLayout rows,
                String key,
                Component value,
                io.wispforest.owo.ui.core.Component extraComponent
        ) {
            addValue(rows, key, value);
            rows.child(extraComponent);
        }

        private static void addCopiedValue(FlowLayout rows, String key, String value) {
            addCopiedValue(rows, key, value, value);
        }

        private static void addCopiedValue(FlowLayout rows, String key, String value, String copyValue) {
            rows.child(Components.label(Component.translatable(key)));
            rows.child(Components.label(Component.literal("§f" + value)));
            rows.child(OwoUtils.createCopyButton(Component.literal(copyValue)));
        }
    }

    private static final class ActionsCard {

        private final Callbacks callbacks;

        private ActionsCard(Callbacks callbacks) {
            this.callbacks = callbacks;
        }

        private @NotNull FlowLayout build(
                @NotNull SableContraptionData data
        ) {
            FlowLayout card = OwoUtils.createSectionCard(Component.translatable("sablefinder.ui.section.actions"));

            card.child(OwoUtils.fullWidthButton(
                    Component.translatable("sablefinder.ui.button.teleport"),
                    button -> {
                        Minecraft minecraft = Minecraft.getInstance();
                        minecraft.setScreen(null);
                        if (minecraft.getConnection() != null) {
                            // Let the server load the contraption before moving the player.
                            minecraft.getConnection().sendCommand("sablefinder teleport " + data.uuid());
                        }
                    }
            ));

            card.child(OwoUtils.fullWidthButton(
                    Component.translatable("sablefinder.ui.button.reload_contraption"),
                    button -> callbacks.reloadSelectedContraption()
            ));

            AtomicBoolean confirmDelete = new AtomicBoolean(false);
            card.child(OwoUtils.fullWidthButton(
                    Component.translatable("sablefinder.ui.button.delete"),
                    button -> {
                        if (!confirmDelete.get()) {
                            confirmDelete.set(true);
                            button.setMessage(Component.translatable("sablefinder.ui.delete_confirm"));
                            return;
                        }

                        if (!callbacks.deleteContraption(data.uuid())) {
                            confirmDelete.set(false);
                            button.setMessage(Component.translatable("sablefinder.ui.button.delete"));
                            return;
                        }

                        button.active = false;
                        button.setMessage(Component.translatable("sablefinder.ui.button.deleting"));
                    }
            ));

            return card;
        }
    }

    private static final class SimulatedCompatCard {
        private @NotNull FlowLayout build(@NotNull SableContraptionData data, @NotNull Callbacks callbacks) {
            FlowLayout card = OwoUtils.createSectionCard(
                    Component.translatable("sablefinder.ui.simulated")
            );
            card.child(Components.label(Component.translatable("sablefinder.ui.islocked")));
            var lockedStateLabel = Components.label(Component.translatable(
                    data.extraData().simulatedData().locked() ? "sablefinder.ui.true" : "sablefinder.ui.false"
            ));
            card.child(lockedStateLabel);

            card.child(Components.spacer(2));
            card.child(OwoUtils.wrappingLabel(Component.translatable("sablefinder.ui.simulated_actions")));

            AtomicBoolean lockedState = new AtomicBoolean(data.extraData().simulatedData().locked());
            ButtonComponent lockButton = OwoUtils.fullWidthButton(
                    Component.translatable(lockedState.get()
                            ? "sablefinder.ui.button.unlock_contraption"
                            : "sablefinder.ui.button.lock_contraption"),
                    button -> callbacks.simulatedCompat$requestContraptionLockState(
                            data.uuid(), !lockedState.get(), button, nowLocked -> {
                                lockedState.set(nowLocked);
                                lockedStateLabel.text(Component.translatable(
                                        nowLocked ? "sablefinder.ui.true" : "sablefinder.ui.false"
                                ));
                                button.setMessage(Component.translatable(
                                        nowLocked
                                                ? "sablefinder.ui.button.unlock_contraption"
                                                : "sablefinder.ui.button.lock_contraption"
                                ));
                            })
            );
            card.child(lockButton);

            return card;
        }
    }

    private static final class AeroClaimsCompatCard {
        private @NotNull FlowLayout build(@NotNull SableContraptionData data, @NotNull Callbacks callbacks) {
            FlowLayout card = OwoUtils.createSectionCard(
                    Component.translatable("sablefinder.ui.aeroclaims")
            );
            IdentityCard.addValue(card, "sablefinder.ui.isclaimed", Component.translatable(
                    data.extraData().aeroClaimsData().claimed() ? "sablefinder.ui.true" : "sablefinder.ui.false"
            ));

            if (data.extraData().aeroClaimsData().claimed()) {
                IdentityCard.addValue(card, "sablefinder.ui.isactivated", Component.translatable(
                        data.extraData().aeroClaimsData().activated() ? "sablefinder.ui.true" : "sablefinder.ui.false"
                ));
                IdentityCard.addCopiedValue(card, "sablefinder.ui.aeroclaims.blocksused",
                        String.valueOf(data.extraData().aeroClaimsData().blocksUsed()));
                IdentityCard.addCopiedValue(card, "sablefinder.ui.aeroclaims.blocksmax",
                        String.valueOf(data.extraData().aeroClaimsData().blocksMax()));
                IdentityCard.addCopiedValue(card, "sablefinder.ui.aeroclaims.owner",
                        data.extraData().aeroClaimsData().username());
                IdentityCard.addCopiedValue(card, "sablefinder.ui.aeroclaims.owner_uuid",
                        data.uuid().toString(), data.extraData().aeroClaimsData().ownerUUID().toString());
            }

            return card;
        }
    }

    private static final class PoseCard {

        private @NotNull FlowLayout build(@NotNull SableContraptionData data) {
            FlowLayout card = OwoUtils.createSectionCard(
                    Component.translatable("sablefinder.ui.section.position_pose")
            );

            Pose3d pose = data.pose();
            if (pose != null) {
                Vector3d position = pose.position();
                Vector3d scale = pose.scale();
                card.child(OwoUtils.createDataRow(
                        Component.translatable("sablefinder.ui.data.position"),
                        Component.literal(String.format(Locale.ROOT, "§c%.2f, §a%.2f, §b%.2f",
                                position.x, position.y, position.z))
                ));
                card.child(OwoUtils.createDataRow(
                        Component.translatable("sablefinder.ui.data.scale"),
                        Component.literal(String.format(Locale.ROOT, "%.2f × %.2f × %.2f",
                                scale.x, scale.y, scale.z))
                ));
            }

            BoundingBox3d bounds = data.bounds();
            if (bounds != null) {
                card.child(OwoUtils.createDataRow(
                        Component.translatable("sablefinder.ui.data.bounds_min"),
                        Component.literal(String.format(Locale.ROOT, "%.1f, %.1f, %.1f",
                                bounds.minX, bounds.minY, bounds.minZ))
                ));
                card.child(OwoUtils.createDataRow(
                        Component.translatable("sablefinder.ui.data.bounds_max"),
                        Component.literal(String.format(Locale.ROOT, "%.1f, %.1f, %.1f",
                                bounds.maxX, bounds.maxY, bounds.maxZ))
                ));
                card.child(OwoUtils.createDataRow(
                        Component.translatable("sablefinder.ui.data.dimensions"),
                        Component.literal(String.format(Locale.ROOT, "%.1f × %.1f × %.1f",
                                bounds.maxX - bounds.minX, bounds.maxY - bounds.minY, bounds.maxZ - bounds.minZ))
                ));
            }

            if (data.originChunk() != null) {
                card.child(OwoUtils.createDataRow(
                        Component.translatable("sablefinder.ui.data.origin_chunk"),
                        Component.literal(data.originChunk().x + ", " + data.originChunk().z)
                ));
            }

            return card;
        }
    }

    private static final class StorageCard {

        private @NotNull FlowLayout build(@NotNull SableContraptionData data) {
            FlowLayout card = OwoUtils.createSectionCard(
                    Component.translatable("sablefinder.ui.section.sublevel_storage")
            );
            card.child(OwoUtils.createDataRow(
                    Component.translatable("sablefinder.ui.data.plot_coordinates"),
                    Component.translatable("sablefinder.ui.data.plot_coordinates_value", data.plotX(), data.plotZ())
            ));
            card.child(OwoUtils.createDataRow(
                    Component.translatable("sablefinder.ui.data.log_size"),
                    Component.literal(String.valueOf(data.logSize()))
            ));
            card.child(OwoUtils.createDataRow(
                    Component.translatable("sablefinder.ui.data.loaded_chunks"),
                    Component.literal(String.valueOf(data.chunkCount()))
            ));

            if (data.biome() != null) {
                card.child(OwoUtils.createDataRow(
                        Component.translatable("sablefinder.ui.data.biome"),
                        Component.literal(data.biome().location().toString())
                ));
            }
            card.child(OwoUtils.createDataRow(
                    Component.translatable("sablefinder.ui.data.data_version"),
                    Component.literal(String.valueOf(data.dataVersion()))
            ));
            if (data.fileName() != null) {
                card.child(OwoUtils.createDataRow(
                        Component.translatable("sablefinder.ui.data.region_file"),
                        Component.literal(data.fileName())
                ));
            }
            if (data.storagePointer() != null) {
                GlobalSavedSubLevelPointer pointer = data.storagePointer();
                assert pointer != null;
                card.child(OwoUtils.createDataRow(
                        Component.translatable("sablefinder.ui.data.storage_pointer"),
                        Component.literal(String.format(Locale.ROOT,
                                "chunk %d, %d; storage %d; sub-level %d",
                                pointer.chunkPos().x, pointer.chunkPos().z,
                                pointer.storageIndex(), pointer.subLevelIndex()))
                ));
            }
            return card;
        }
    }

    private static final class MotionCard {

        private @NotNull Optional<FlowLayout> build(@NotNull SableContraptionData data) {
            if (data.linearVelocity() == null && data.angularVelocity() == null) {
                return Optional.empty();
            }

            FlowLayout card = OwoUtils.createSectionCard(Component.translatable("sablefinder.ui.section.motion"));
            if (data.linearVelocity() != null) {
                card.child(OwoUtils.createDataRow(
                        Component.translatable("sablefinder.ui.data.linear_velocity"),
                        formatVelocity(data.linearVelocity())
                ));
            }
            if (data.angularVelocity() != null) {
                card.child(OwoUtils.createDataRow(
                        Component.translatable("sablefinder.ui.data.angular_velocity"),
                        formatVelocity(data.angularVelocity())
                ));
            }
            return Optional.of(card);
        }

        private static @NotNull Component formatVelocity(@NotNull Vector3d velocity) {
            return Component.literal(String.format(Locale.ROOT, "%.3f, %.3f, %.3f",
                    velocity.x, velocity.y, velocity.z));
        }
    }

    private static final class DependenciesCard {

        private final Callbacks callbacks;

        private DependenciesCard(Callbacks callbacks) {
            this.callbacks = callbacks;
        }

        private @NotNull Optional<FlowLayout> build(@NotNull SableContraptionData data) {
            if (data.dependencies() == null || data.dependencies().isEmpty()) {
                return Optional.empty();
            }

            FlowLayout card = OwoUtils.createSectionCard(
                    Component.translatable("sablefinder.ui.section.dependencies", data.dependencies().size())
            );

            for (UUID dependency : data.dependencies()) {
                FlowLayout row = Containers.verticalFlow(Sizing.fill(100), Sizing.content());
                row.padding(Insets.of(2));
                row.child(Components.label(Component.literal("§f" + dependency)));

                ButtonComponent openButton = Components.button(
                        Component.translatable("sablefinder.ui.button.open"),
                        button -> callbacks.selectContraptionByUuid(dependency)
                );
                openButton.horizontalSizing(Sizing.fixed(30));
                openButton.verticalSizing(Sizing.fixed(10));
                row.child(openButton);
                card.child(row);
            }
            return Optional.of(card);
        }
    }

    private static final class DebugCard {

        private @NotNull FlowLayout build(@NotNull SableContraptionData data) {
            FlowLayout card = OwoUtils.createSectionCard(
                    Component.translatable("sablefinder.ui.section.debug_actions")
            );
            card.child(OwoUtils.fullWidthButton(
                    Component.translatable("sablefinder.ui.button.copy_raw"),
                    button -> {
                        button.setMessage(Component.translatable("sablefinder.ui.copied_exclaim"));
                        Minecraft.getInstance().keyboardHandler.setClipboard(TagFormatter.format(data.fullTag()));
                    }
            ));
            return card;
        }
    }

    interface Callbacks {
        void reloadSelectedContraption();

        boolean deleteContraption(UUID uuid);

        void selectContraptionByUuid(UUID uuid);

        void simulatedCompat$requestContraptionLockState(UUID uuid, boolean locked, ButtonComponent button, Consumer<Boolean> onSuccess);
    }
}