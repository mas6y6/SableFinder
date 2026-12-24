package com.mas6y6.sablefinder.client.screen;

import com.mas6y6.sablefinder.Keybinds;
import com.mas6y6.sablefinder.SableFinderClient;
import com.mas6y6.sablefinder.client.ClientPayloadHandler;
import com.mas6y6.sablefinder.client.SableContraptionClient;
import com.mas6y6.sablefinder.compat.AeroClaimsCompat;
import com.mas6y6.sablefinder.compat.SimulatedCompat;
import com.mas6y6.sablefinder.config.ConfigClient;
import com.mas6y6.sablefinder.networking.DeleteContraptionPacket;
import com.mas6y6.sablefinder.sable.SableContraptionData;
import io.wispforest.owo.ui.base.BaseOwoScreen;
import io.wispforest.owo.ui.component.ButtonComponent;
import io.wispforest.owo.ui.component.Components;
import io.wispforest.owo.ui.component.LabelComponent;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.container.ScrollContainer;
import io.wispforest.owo.ui.core.*;
import io.wispforest.owo.ui.util.UISounds;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.*;
import java.util.function.Consumer;

public class SableFinderScreen extends BaseOwoScreen<FlowLayout> {

    private static final int COLLAPSED_SIDEBAR_WIDTH = 10;
    private static final int SCROLLBAR_RIGHT_PADDING = 8;
    private static final SystemToast.SystemToastId RESELECTION_TOAST_ID = new SystemToast.SystemToastId();
    // Survives closing the screen so the user can come back to the contraption they were
    // last looking at. Cleared on disconnect so it never leaks across servers.
    private static @Nullable UUID lastSelectedId = null;
    // Kept in memory only so the choice survives closing and reopening the screen, but not a restart.
    private static SortBy sortBy = SortBy.HAS_NAME;
    private static SortDirection sortDirection = SortDirection.ASCENDING;
    private final List<ContraptionEntry> contraptions = new ArrayList<>();
    private final Map<UUID, Integer> contraptionIndices = new HashMap<>();
    private final @Nullable UUID initiallySelectedId;
    private final boolean refreshOnOpen;
    private boolean searchByRecord = false;
    private final boolean rightSidebarCollapsed = false;
    private @Nullable CompoundTag sableContraptionsCompoundTag;
    private boolean initialReselectionPending;
    private LabelComponent foundCountLabel;
    private LabelComponent indexString;
    private FlowLayout top3dContainer;
    private FlowLayout detailsContent;
    private FlowLayout detailsPanel;
    private ButtonComponent refreshButton;
    private @Nullable ButtonComponent reloadContraptionButton;
    private @Nullable ContraptionListSidebar listSidebar;
    private @Nullable ContraptionDetailsView detailsView;
    private boolean leftSidebarCollapsed = false;
    private @Nullable UUID selectedUuid = null;
    private int selectedContraptionIndex = 0;
    private boolean isSearchResults = false;
    private boolean reloading = false;
    private boolean initialRefreshStarted = false;

    public SableFinderScreen(@NotNull Optional<UUID> selectedContraptionID) {
        // the refreshOnOpen() function fills the sableContraptionsCompoundTag variable so the opengui packet doesnt send it anymore.

        this.initiallySelectedId = selectedContraptionID.orElse(lastSelectedId);
        this.initialReselectionPending = initiallySelectedId != null;
        this.refreshOnOpen = ConfigClient.refreshOnOpen();
        parseContraptionEntries();
    }

    public static void forgetSession() {
        lastSelectedId = null;
    }

    private static boolean isSimulatedInstalled() {
        return SimulatedCompat.isInstalled();
    }

    private static boolean isAeroClaimsInstalled() {
        return AeroClaimsCompat.isInstalled();
    }

    private static @Nullable UUID readUuid(@NotNull CompoundTag tag) {
        if (tag.hasUUID("uuid")) {
            return tag.getUUID("uuid");
        }

        if (tag.contains("uuid", Tag.TAG_STRING)) {
            try {
                return UUID.fromString(tag.getString("uuid"));
            } catch (IllegalArgumentException ignored) {
            }
        }

        return null;
    }


    @Override
    protected void init() {
        super.init();

        if (refreshOnOpen && !initialRefreshStarted) {
            initialRefreshStarted = true;
            refreshContraptionList();
        }
    }

    @Override
    protected @NotNull OwoUIAdapter<FlowLayout> createAdapter() {
        return OwoUIAdapter.create(this, Containers::verticalFlow);
    }

    // Gets normal contraptions from the server
    private void refreshContraptionList() {
        if (!ClientPayloadHandler.allowOperation()) {
            return;
        }

        this.isSearchResults = false;
        setListRefreshInProgress(true);

        SableContraptionClient.requestContraptionList(searchByRecord).whenComplete((tag, error) ->
                executeOnClientThread(() -> {
                    setListRefreshInProgress(false);

                    if (error != null || tag == null) {
                        showRequestError("sablefinder.ui.error.reload_contraptions", error);
                        if (selectedUuid == null) {
                            showReselectionFailedToast();
                        }
                    } else {
                        updateContraptionListFromPayload(tag);
                    }
                }));
    }

    public void showSearchResults(@Nullable CompoundTag tag) {
        this.isSearchResults = true;
        updateRefreshButtonLabelAndTooltip();
        updateContraptionListFromPayload(tag);
    }

    private void updateContraptionListFromPayload(@Nullable CompoundTag tag) {
        this.sableContraptionsCompoundTag = tag;
        parseContraptionEntries();
        updateContraptionHeader();
        refreshSidebarEntries();

        UUID preferredUuid = selectedUuid != null ? selectedUuid : initiallySelectedId;
        if (preferredUuid != null && hasContraption(preferredUuid)) {
            loadContraptionByUuid(preferredUuid);
        } else {
            if (!isSearchResults && initialReselectionPending
                    && Objects.equals(preferredUuid, initiallySelectedId)) {
                showReselectionFailedToast();
            }

            if (!contraptions.isEmpty()) {
                loadContraptionByUuid(contraptions.getFirst().uuid());
            } else {
                selectedUuid = null;
                updateSidebarSelection();
                showNoSelectionState();
            }
        }
    }

    private void selectContraptionAtIndex(int index) {
        if (index < 0 || index >= contraptions.size()) {
            return;
        }

        selectedContraptionIndex = index;
        loadContraptionByUuid(contraptions.get(index).uuid());
    }

    private void loadContraptionByUuid(UUID uuid) {
        if (!ClientPayloadHandler.isCompatible()) {
            return;
        }

        if (!Objects.equals(uuid, initiallySelectedId)) {
            initialReselectionPending = false;
        }

        this.selectedUuid = uuid;
        this.selectedContraptionIndex = findContraptionIndex(uuid);
        // Remember it so reopening the browser lands on the same contraption.
        lastSelectedId = uuid;
        updateContraptionHeader();
        updateSidebarSelection();

        clearPreviewPanel();
        displayDetailsContent(createCenteredLabel("sablefinder.ui.list.loading_detail"));

        SableContraptionClient.requestContraption(uuid).whenComplete((data, error) ->
                executeOnClientThread(() -> {
                    // The user may have clicked something else while this was in flight.
                    if (!Objects.equals(selectedUuid, uuid)) {
                        return;
                    }

                    if (error != null || data == null) {
                        if (initialReselectionPending && Objects.equals(uuid, initiallySelectedId)) {
                            showReselectionFailedToast();
                        }
                        showRequestError("sablefinder.ui.error.load_contraption", error);
                    } else {
                        if (Objects.equals(uuid, initiallySelectedId)) {
                            initialReselectionPending = false;
                        }
                        detailsContent.clearChildren();
                        displayContraptionDetails(data);
                    }
                }));
    }

    // ============================================================
    // PAYLOAD PARSING
    // ============================================================

    /**
     * Dedicated reload: force-fresh a single contraption from storage without rescanning the
     * whole list. Only the selected contraption's details are replaced.
     */
    private void reloadSelectedContraption() {
        if (selectedUuid == null || !ClientPayloadHandler.isCompatible()) {
            return;
        }

        displayDetailsContent(createCenteredLabel("sablefinder.ui.list.loading_detail"));

        SableContraptionClient.requestContraptionFresh(selectedUuid).whenComplete((data, error) ->
                executeOnClientThread(() -> {
                    if (error != null || data == null || !Objects.equals(selectedUuid, data.uuid())) {
                        if (error != null) {
                            showRequestError("sablefinder.ui.error.load_contraption", error);
                        } else if (data == null) {
                            showRequestError("sablefinder.ui.error.load_contraption", null);
                        }
                        return;
                    }

                    detailsContent.clearChildren();
                    displayContraptionDetails(data);
                }));
    }

    /**
     * Removes the selected contraption from the local list only (the server already deleted it),
     * then re-selects the next row so the screen stays populated without a full storage re-scan.
     */
    private void removeSelectedContraptionFromList() {
        if (selectedUuid == null) {
            return;
        }

        contraptions.removeIf(entry -> entry.uuid().equals(selectedUuid));
        rebuildContraptionIndex();
        refreshSidebarEntries();
        updateContraptionHeader();

        if (contraptions.isEmpty()) {
            selectedUuid = null;
            selectedContraptionIndex = 0;
            updateSidebarSelection();
            showNoSelectionState();
        } else {
            final int nextIndex = Math.min(selectedContraptionIndex, contraptions.size() - 1);
            selectContraptionAtIndex(nextIndex);
        }
    }

    private void rebuildContraptionIndex() {
        contraptionIndices.clear();
        for (int i = 0; i < contraptions.size(); i++) {
            contraptionIndices.putIfAbsent(contraptions.get(i).uuid(), i);
        }
    }

    /**
     * Updates a single list row's locked state without reloading the contraption list.
     */
    private void updateContraptionLockStateInList(@NotNull UUID uuid, boolean locked) {
        for (int i = 0; i < contraptions.size(); i++) {
            final ContraptionEntry entry = contraptions.get(i);
            if (entry.uuid().equals(uuid) && entry.isLocked() != locked) {
                contraptions.set(i, new ContraptionEntry(
                        uuid,
                        entry.name(),
                        entry.nameEmpty(),
                        entry.isLoaded(),
                        locked,
                        entry.isClaimActive(),
                        entry.dimension()
                ));
                refreshSidebarEntries();
                updateContraptionHeader();
                break;
            }
        }
    }

    private void updateContraptionClaimActiveStateInList(@NotNull UUID uuid, boolean active) {
        for (int i = 0; i < contraptions.size(); i++) {
            final ContraptionEntry entry = contraptions.get(i);
            if (entry.uuid().equals(uuid) && entry.isClaimActive() != active) {
                contraptions.set(i, new ContraptionEntry(
                        uuid,
                        entry.name(),
                        entry.nameEmpty(),
                        entry.isLoaded(),
                        entry.isLocked(),
                        active,
                        entry.dimension()
                ));
                refreshSidebarEntries();
                updateContraptionHeader();
                break;
            }
        }
    }

    private void executeOnClientThread(@NotNull Runnable action) {
        if (this.minecraft != null) {
            this.minecraft.execute(action);
        }
    }

    private void showRequestError(@NotNull String translationKey, @Nullable Throwable error) {
        showDetailsErrorState(Component.translatable(
                translationKey,
                error != null && error.getMessage() != null
                        ? Component.literal(error.getMessage())
                        : Component.translatable("sablefinder.ui.error.unknown")
        ));
    }

    private void setListRefreshInProgress(boolean reloading) {
        this.reloading = reloading;

        if (refreshButton != null) {
            refreshButton.active = !reloading;
            updateRefreshButtonLabelAndTooltip();
        }
    }

    private void updateRefreshButtonLabelAndTooltip() {
        if (refreshButton == null) {
            return;
        }

        if (reloading) {
            refreshButton.setMessage(Component.translatable("sablefinder.ui.button.refreshing"));
        } else {
            refreshButton.setMessage(Component.translatable(
                    isSearchResults ? "sablefinder.ui.button.reset" : "sablefinder.ui.button.refresh"
            ));
        }

        refreshButton.tooltip(Component.translatable(
                isSearchResults
                        ? "sablefinder.ui.tooltip.clear_filters"
                        : "sablefinder.ui.tooltip.refreshButton"
        ));
    }

    private void parseContraptionEntries() {
        contraptions.clear();
        contraptionIndices.clear();

        ensureSortCriterionAvailable();

        if (sableContraptionsCompoundTag == null) {
            return;
        }

        ListTag list = null;

        // The v1 payload ("contraptions") names unnamed contraptions differently.
        boolean prefixNameWithContraption = false;

        if (sableContraptionsCompoundTag.contains("sableContraptionsUUID", Tag.TAG_LIST)) {
            list = sableContraptionsCompoundTag.getList("sableContraptionsUUID", Tag.TAG_COMPOUND);
        } else if (sableContraptionsCompoundTag.contains("contraptions", Tag.TAG_LIST)) {
            list = sableContraptionsCompoundTag.getList("contraptions", Tag.TAG_COMPOUND);
            prefixNameWithContraption = true;
        }

        if (list == null) {
            return;
        }

        for (int i = 0; i < list.size(); i++) {
            CompoundTag tag = list.getCompound(i);
            UUID uuid = readUuid(tag);

            if (uuid == null) {
                continue;
            }

            String rawName = tag.getString("name");
            boolean nameEmpty = rawName.isEmpty();

            String name = nameEmpty
                    ? (prefixNameWithContraption ? "Contraption " : "")
                    + uuid.toString().substring(0, 8)
                    : rawName;

            contraptions.add(new ContraptionEntry(uuid, name, nameEmpty, tag.getBoolean("is_loaded"), tag.getBoolean("is_locked"), tag.getBoolean("is_claim_active"), tag.getString("dimension")));
        }

        sortContraptionEntries();
    }

    /**
     * Orders the list by the active sort. Name is always the tie-breaker so equal keys keep a stable,
     * predictable order instead of whatever order the server happened to send.
     */
    private void sortContraptionEntries() {
        contraptions.sort((a, b) -> {
            int result = switch (sortBy) {
                case LOADED -> Boolean.compare(a.isLoaded(), b.isLoaded());
                // Ascending here means named-first, matching the "Has Name" label.
                case HAS_NAME -> Boolean.compare(a.nameEmpty(), b.nameEmpty());
                case IS_LOCKED -> Boolean.compare(a.isLocked(), b.isLocked());
                case IS_CLAIM_ACTIVE -> Boolean.compare(a.isClaimActive(), b.isClaimActive());
            };

            if (result == 0) {
                result = a.name().compareToIgnoreCase(b.name());
            }

            if (result == 0) {
                result = a.uuid().compareTo(b.uuid());
            }

            return sortDirection == SortDirection.DESCENDING ? -result : result;
        });

        contraptionIndices.clear();
        for (int i = 0; i < contraptions.size(); i++) {
            contraptionIndices.putIfAbsent(contraptions.get(i).uuid(), i);
        }
    }

    // ============================================================
    // LAYOUT
    // ============================================================

    private void applySortAndRefreshList() {
        sortContraptionEntries();
        refreshSidebarSortControls();
        updateSelectedIndexAfterSort();
        refreshSidebarEntries();
        updateSidebarSelection();
        updateContraptionHeader();
    }

    private void cycleSortCriterion() {
        sortBy = sortBy.next(isSimulatedInstalled(), isAeroClaimsInstalled());
        applySortAndRefreshList();
    }

    /**
     * IS_LOCKED is only offered when Simulated is installed. IS_CLAIM_ACTIVE is only offered when
     * AeroClaims is installed. The state is static so it can outlive the screen, which means it can
     * survive into a session where the relevant mod is gone; fall back if so.
     */
    private void ensureSortCriterionAvailable() {
        if (!sortBy.isAvailable(isSimulatedInstalled(), isAeroClaimsInstalled())) {
            sortBy = SortBy.LOADED;
        }
    }

    private void toggleSortDirection() {
        sortDirection = sortDirection.toggled();
        applySortAndRefreshList();
    }

    /**
     * Re-points the selection at the index the entry now sits at, so sorting does not appear to jump the
     * highlight onto a different contraption.
     */
    private void updateSelectedIndexAfterSort() {
        if (selectedUuid == null) {
            return;
        }

        int index = findContraptionIndex(selectedUuid);
        if (index >= 0) {
            selectedContraptionIndex = index;
        }
    }

    private void refreshSidebarSortControls() {
        if (listSidebar != null) {
            listSidebar.updateSortControls(sortBy, sortDirection);
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            this.onClose();
            return true;
        }

        if (Keybinds.REFRESH_KEY.get().matches(keyCode, scanCode)) {
            refreshContraptionList();
            return true;
        }

        if (Keybinds.GO_TO_NEXT_CONTRAPTION_KEY.get().matches(keyCode, scanCode)) {
            UISounds.playInteractionSound();
            selectContraptionAtIndex(selectedContraptionIndex + 1);
            return true;
        }

        if (Keybinds.GO_TO_PREVIOUS_CONTRAPTION_KEY.get().matches(keyCode, scanCode)) {
            UISounds.playInteractionSound();
            selectContraptionAtIndex(selectedContraptionIndex - 1);
            return true;
        }

        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    protected void build(@NotNull FlowLayout rootComponent) {
        rootComponent
                .surface(Surface.VANILLA_TRANSLUCENT)
                .horizontalAlignment(HorizontalAlignment.CENTER)
                .verticalAlignment(VerticalAlignment.CENTER);

        // Main window
        FlowLayout mainContainer = Containers.verticalFlow(
                Sizing.fill(96),
                Sizing.fill(94)
        );
        mainContainer.surface(Surface.BLANK);
        mainContainer.gap(3);

        mainContainer.child(buildHeader());

        // Three columns: list | preview | details
        FlowLayout content = Containers.horizontalFlow(
                Sizing.fill(100),
                Sizing.expand()
        );
        content.gap(4);

        content.child(buildContraptionListSidebar());
        content.child(buildPreviewPanel());
        content.child(buildDetailsPanel());

        mainContainer.child(content);
        mainContainer.child(buildFooter());

        rootComponent.child(mainContainer);
        detailsView = new ContraptionDetailsView(top3dContainer, detailsContent, createDetailsCallbacks());

        if (contraptions.isEmpty()) {
            // With nothing cached the list is about to be replaced by a refresh, so say
            // "loading" instead of "none found" or the empty state flashes by.
            if (refreshOnOpen) {
                showListLoadingState();
            } else {
                showReselectionFailedToast();
                showNoSelectionState();
            }
            return;
        }

        // Prefer whatever is selected, then the id we were asked for, then the first row.
        // initiallySelectedId already falls back to the remembered one when the server
        // didn't name a specific contraption.
        UUID initialUuid = findFirstExistingContraptionUuid(selectedUuid, initiallySelectedId);
        if (initialUuid == null && initiallySelectedId != null) {
            showReselectionFailedToast();
        }
        loadContraptionByUuid(initialUuid != null ? initialUuid : contraptions.getFirst().uuid());
    }

    private @NotNull FlowLayout buildHeader() {
        FlowLayout header = Containers.horizontalFlow(
                Sizing.fill(100),
                Sizing.fixed(20)
        );
        header.surface(Surface.DARK_PANEL);
        header.verticalAlignment(VerticalAlignment.CENTER);
        header.padding(Insets.horizontal(6));
        header.gap(3);

        header.child(Components.label(Component.translatable("sablefinder.ui.title")));
        header.child(Components.label(Component.translatable("sablefinder.ui.subtitle")));
        header.child(Components.spacer());

        indexString = Components.label(Component.empty());
        foundCountLabel = Components.label(Component.empty());
        header.child(indexString);
        header.child(foundCountLabel);

        updateContraptionHeader();

        return header;
    }

    private @NotNull FlowLayout buildFooter() {
        FlowLayout footer = Containers.horizontalFlow(
                Sizing.fill(100),
                Sizing.fixed(24)
        );
        footer.surface(Surface.DARK_PANEL);
        footer.verticalAlignment(VerticalAlignment.CENTER);
        footer.padding(Insets.horizontal(8));
        footer.gap(4);

        refreshButton = Components.button(
                Component.translatable("sablefinder.ui.button.refresh"),
                button -> refreshContraptionList()
        );
        updateRefreshButtonLabelAndTooltip();
        refreshButton.horizontalSizing(Sizing.fixed(70));
        refreshButton.verticalSizing(Sizing.fixed(17));
        footer.child(refreshButton);

        ButtonComponent closeButton = Components.button(
                Component.translatable("sablefinder.ui.button.close"),
                button -> onClose()
        );
        closeButton.horizontalSizing(Sizing.fixed(40));
        closeButton.verticalSizing(Sizing.fixed(17));
        footer.child(closeButton);

        ButtonComponent scanModeButton = Components.button(
                Component.translatable(searchByRecord ? "sablefinder.ui.button.scan_record" : "sablefinder.ui.button.scan_pointer"),
                button -> {
                    searchByRecord = !searchByRecord;
                    button.setMessage(Component.translatable(
                            searchByRecord ? "sablefinder.ui.button.scan_record" : "sablefinder.ui.button.scan_pointer"));
                }
        );
        scanModeButton.setTooltip(
                Tooltip.create(
                        Component.translatable("sablefinder.ui.tooltip.scan_mode")
                )
        );
        scanModeButton.horizontalSizing(Sizing.fixed(80));
        scanModeButton.verticalSizing(Sizing.fixed(17));
        footer.child(scanModeButton);

        return footer;
    }

    private FlowLayout buildContraptionListSidebar() {
        listSidebar = new ContraptionListSidebar(leftSidebarCollapsed, new ContraptionListSidebar.Callbacks() {
            @Override
            public void selectContraptionByUuid(UUID uuid) {
                SableFinderScreen.this.loadContraptionByUuid(uuid);
            }

            @Override
            public void resetFilters() {
                refreshContraptionList();
            }

            @Override
            public void openSearch() {
                SableContraptionClient.requestSearchFilters().whenComplete((data, error) ->
                        executeOnClientThread(() -> {
                            if (error != null || data == null) {
                                showRequestError("sablefinder.ui.error.load_contraption", error);
                                return;
                            }
                            Minecraft.getInstance().setScreen(new SearchScreen(SableFinderScreen.this, data));
                        }));
            }

            @Override
            public void cycleSortCriterion() {
                SableFinderScreen.this.cycleSortCriterion();
            }

            @Override
            public void toggleSortDirection() {
                SableFinderScreen.this.toggleSortDirection();
            }

            @Override
            public void onCollapsedChanged(boolean collapsed) {
                leftSidebarCollapsed = collapsed;
                if (detailsPanel != null) {
                    detailsPanel.horizontalSizing(calculateDetailsPanelSizing());
                }
            }
        });
        return listSidebar.build(contraptions, selectedUuid, sortBy, sortDirection);
    }

    private @NotNull FlowLayout buildPreviewPanel() {
        FlowLayout previewPanel = Containers.verticalFlow(
                Sizing.expand(),
                Sizing.fill(100)
        );
        previewPanel.surface(Surface.DARK_PANEL);
        previewPanel.padding(Insets.of(4));
        previewPanel.gap(3);

        top3dContainer = Containers.verticalFlow(
                Sizing.fill(100),
                Sizing.expand()
        );
        top3dContainer.gap(3);

        previewPanel.child(top3dContainer);

        return previewPanel;
    }

    private FlowLayout buildDetailsPanel() {
        detailsPanel = Containers.verticalFlow(
                calculateDetailsPanelSizing(),
                Sizing.fill(100)
        );
        detailsPanel.gap(3);

        detailsContent = Containers.verticalFlow(
                Sizing.fill(100),
                Sizing.content()
        );
        detailsContent.gap(4);
        detailsContent.padding(Insets.right(SCROLLBAR_RIGHT_PADDING));

        ScrollContainer<FlowLayout> detailsScroll = Containers.verticalScroll(
                Sizing.fill(100),
                Sizing.expand(),
                detailsContent
        );
        detailsScroll
                .scrollbar(ScrollContainer.Scrollbar.vanillaFlat())
                .scrollbarThiccness(4);

        if (!rightSidebarCollapsed) {
            detailsPanel.child(detailsScroll);
        }

        return detailsPanel;
    }

    // ============================================================
    // EMPTY AND ERROR STATES
    // ============================================================

    private @NotNull Sizing calculateDetailsPanelSizing() {
        if (rightSidebarCollapsed) {
            return Sizing.fixed(COLLAPSED_SIDEBAR_WIDTH);
        }

        return leftSidebarCollapsed ? Sizing.fill(53) : Sizing.fill(38);
    }

    private void updateContraptionHeader() {
        if (indexString != null) {
            indexString.text(Component.translatable(
                    "sablefinder.ui.index",
                    contraptions.isEmpty() ? 0 : selectedContraptionIndex + 1,
                    contraptions.size()
            ));
        }

        if (foundCountLabel != null) {
            foundCountLabel.text(Component.translatable(
                    "sablefinder.ui.found",
                    contraptions.size()
            ));
        }
    }

    private void refreshSidebarEntries() {
        if (listSidebar != null) {
            listSidebar.updateEntries(contraptions, selectedUuid, sortBy, sortDirection);
        }
    }

    private void updateSidebarSelection() {
        if (listSidebar != null) {
            listSidebar.updateSelection(selectedUuid);
        }
    }

    // ============================================================
    // DETAILS VIEW
    // ============================================================

    private void clearPreviewPanel() {
        if (top3dContainer != null) {
            top3dContainer.clearChildren();
        }
    }

    private void displayDetailsContent(FlowLayout content) {
        if (detailsContent == null) {
            return;
        }

        detailsContent.clearChildren();
        detailsContent.child(content);
    }

    private void showListLoadingState() {
        clearPreviewPanel();

        if (detailsContent == null) {
            return;
        }

        displayDetailsContent(createCenteredLabel("sablefinder.ui.list.loading_list"));
    }

    private void showNoSelectionState() {
        clearPreviewPanel();

        if (detailsContent == null) {
            return;
        }

        FlowLayout placeholder = Containers.verticalFlow(
                Sizing.fill(100),
                Sizing.content()
        );
        placeholder.padding(Insets.of(6));
        placeholder.gap(4);
        placeholder.child(OwoUtils.wrappingLabel(Component.translatable("sablefinder.ui.details.none")));
        placeholder.child(OwoUtils.wrappingLabel(Component.translatable("sablefinder.ui.details.none_hint")));

        displayDetailsContent(placeholder);
    }

    private void showDetailsErrorState(@NotNull Component message) {
        clearPreviewPanel();

        if (detailsContent == null) {
            return;
        }

        FlowLayout errorBox = Containers.verticalFlow(
                Sizing.fill(100),
                Sizing.content()
        );
        errorBox.padding(Insets.of(6));
        errorBox.gap(4);
        errorBox.child(OwoUtils.wrappingLabel(Component.translatable("sablefinder.ui.error.title")));
        errorBox.child(OwoUtils.wrappingLabel(Component.literal("§c").append(message)));

        if (selectedUuid != null) {
            ButtonComponent retryButton = Components.button(
                    Component.translatable("sablefinder.ui.button.retry"),
                    button -> loadContraptionByUuid(selectedUuid)
            );
            retryButton.horizontalSizing(Sizing.fixed(64));
            retryButton.verticalSizing(Sizing.fixed(18));
            errorBox.child(retryButton);
        }

        displayDetailsContent(errorBox);
    }

    private @NotNull FlowLayout createCenteredLabel(@NotNull String translationKey) {
        FlowLayout wrapper = Containers.verticalFlow(
                Sizing.fill(100),
                Sizing.content()
        );
        wrapper.padding(Insets.of(4));
        wrapper.horizontalAlignment(HorizontalAlignment.CENTER);

        // fill(100) so the text can actually wrap inside the wrapper - a content-sized label
        // would sit at its full width and overflow instead.
        LabelComponent label = OwoUtils.wrappingLabel(Component.translatable(translationKey));
        label.horizontalTextAlignment(HorizontalAlignment.CENTER);
        wrapper.child(label);

        return wrapper;
    }

    private void displayContraptionDetails(@NotNull SableContraptionData data) {
        if (detailsView != null) {
            detailsView.display(data);
        }
    }

    private @NotNull ContraptionDetailsView.Callbacks createDetailsCallbacks() {
        return new ContraptionDetailsView.Callbacks() {
            @Override public void reloadSelectedContraption() {
                SableFinderScreen.this.reloadSelectedContraption();
            }

            @Override public boolean deleteContraption(UUID uuid) {
                return SableFinderScreen.this.deleteContraptionAndUpdateList(uuid);
            }

            @Override public void selectContraptionByUuid(UUID uuid) {
                SableFinderScreen.this.loadContraptionByUuid(uuid);
            }

            @Override public void simulatedCompat$requestContraptionLockState(
                    UUID uuid,
                    boolean locked,
                    ButtonComponent button,
                    Consumer<Boolean> onSuccess
            ) {
                SableFinderScreen.this.requestContraptionLockState(uuid, locked, button, onSuccess);
            }
        };
    }

    private boolean deleteContraptionAndUpdateList(@NotNull UUID uuid) {
        if (!ClientPayloadHandler.allowOperation()) {
            return false;
        }

        initialReselectionPending = false;
        PacketDistributor.sendToServer(new DeleteContraptionPacket(uuid));
        removeSelectedContraptionFromList();
        return true;
    }

    private void requestContraptionLockState(
            @NotNull UUID uuid,
            boolean locked,
            @NotNull ButtonComponent button,
            @NotNull Consumer<Boolean> onSuccess
    ) {
        if (!ClientPayloadHandler.allowOperation()) {
            return;
        }

        button.active = false;
        SableContraptionClient.setLocked(uuid, locked).whenComplete((updated, error) ->
                executeOnClientThread(() -> {
                    button.active = true;
                    if (error != null || updated == null || !Objects.equals(selectedUuid, uuid)) {
                        return;
                    }

                    boolean nowLocked = updated.extraData().simulatedData().locked();
                    onSuccess.accept(nowLocked);
                    updateContraptionLockStateInList(uuid, nowLocked);
                }));
    }

    private int findContraptionIndex(@Nullable UUID uuid) {
        if (uuid == null) {
            return -1;
        }

        return contraptionIndices.getOrDefault(uuid, -1);
    }

    private boolean hasContraption(UUID uuid) {
        return contraptionIndices.containsKey(uuid);
    }

    private @Nullable UUID findFirstExistingContraptionUuid(UUID @NotNull ... candidates) {
        for (UUID candidate : candidates) {
            if (candidate != null && hasContraption(candidate)) {
                return candidate;
            }
        }

        return null;
    }

    private void showReselectionFailedToast() {
        if (!initialReselectionPending) {
            return;
        }

        initialReselectionPending = false;
        SystemToast.addOrUpdate(
                Minecraft.getInstance().getToasts(),
                RESELECTION_TOAST_ID,
                Component.translatable("sablefinder.message.reselection_failed.title"),
                Component.translatable("sablefinder.message.reselection_failed.body")
        );
    }

}
