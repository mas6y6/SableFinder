package com.mas6y6.sablefinder.client.screen;

import io.wispforest.owo.ui.component.ButtonComponent;
import io.wispforest.owo.ui.component.Components;
import io.wispforest.owo.ui.component.LabelComponent;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.container.ScrollContainer;
import io.wispforest.owo.ui.core.*;
import io.wispforest.owo.ui.util.UISounds;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

final class ContraptionListSidebar {

    private static final int COLLAPSED_WIDTH = 10;
    private static final int SCROLLBAR_RIGHT_PADDING = 8;

    private final Callbacks callbacks;
    private boolean collapsed;
    private @Nullable UUID selectedUuid;
    private List<ContraptionEntry> entries = List.of();
    private FlowLayout sidebar;
    private FlowLayout list;
    private ScrollContainer<FlowLayout> listScroll;
    private ButtonComponent sortByButton;
    private ButtonComponent sortDirectionButton;
    private SortBy sortBy = SortBy.HAS_NAME;
    private SortDirection sortDirection = SortDirection.ASCENDING;
    private final List<ListItem> listItems = new java.util.ArrayList<>();

    ContraptionListSidebar(boolean collapsed, @NotNull Callbacks callbacks) {
        this.collapsed = collapsed;
        this.callbacks = callbacks;
    }

    @NotNull FlowLayout build(
            @NotNull List<ContraptionEntry> entries,
            @Nullable UUID selectedUuid,
            @NotNull SortBy sortBy,
            @NotNull SortDirection sortDirection
    ) {
        this.entries = List.copyOf(entries);
        this.selectedUuid = selectedUuid;
        this.sortBy = sortBy;
        this.sortDirection = sortDirection;

        sidebar = Containers.verticalFlow(
                collapsed ? Sizing.fixed(COLLAPSED_WIDTH) : Sizing.fill(25),
                Sizing.fill(100)
        );
        sidebar.gap(1);

        list = Containers.verticalFlow(Sizing.fill(100), Sizing.content());
        list.padding(Insets.right(SCROLLBAR_RIGHT_PADDING));
        rebuildContraptionRows();

        listScroll = Containers.verticalScroll(Sizing.fill(100), Sizing.expand(), list);
        listScroll
                .scrollbar(ScrollContainer.Scrollbar.vanillaFlat())
                .scrollbarThiccness(4);

        updateCollapsedLayout();

        return sidebar;
    }

    void updateEntries(
            @NotNull List<ContraptionEntry> entries,
            @Nullable UUID selectedUuid,
            @NotNull SortBy sortBy,
            @NotNull SortDirection sortDirection
    ) {
        this.entries = List.copyOf(entries);
        this.selectedUuid = selectedUuid;
        this.sortBy = sortBy;
        this.sortDirection = sortDirection;

        rebuildContraptionRows();
        updateSortControlButtons();
    }

    void updateSortControls(@NotNull SortBy sortBy, @NotNull SortDirection sortDirection) {
        this.sortBy = sortBy;
        this.sortDirection = sortDirection;
        updateSortControlButtons();
    }

    void updateSelection(@Nullable UUID selectedUuid) {
        this.selectedUuid = selectedUuid;
        for (ListItem item : listItems) {
            applyItemStyle(item);
        }
    }

    private @NotNull FlowLayout buildSidebarHeader() {
        FlowLayout header = Containers.horizontalFlow(Sizing.fill(100), Sizing.content());
        header.margins(Insets.bottom(3));

        ButtonComponent collapseButton = Components.button(
                Component.translatable("sablefinder.ui.button.collapse"),
                button -> toggleCollapsed()
        );
        collapseButton.tooltip(Component.translatable("sablefinder.ui.tooltip.collapse_list"));
        collapseButton.horizontalSizing(Sizing.fixed(12));
        collapseButton.verticalSizing(Sizing.fill(8));

        ButtonComponent searchButton = Components.button(
                Component.translatable("sablefinder.ui.list.search"),
                button -> callbacks.openSearch()
        );
        searchButton.horizontalSizing(Sizing.expand());
        searchButton.verticalSizing(Sizing.fill(8));

        ButtonComponent clearButton = Components.button(
                Component.translatable("sablefinder.ui.button.clear"),
                button -> callbacks.resetFilters()
        );
        clearButton.tooltip(Component.translatable("sablefinder.ui.tooltip.clear_filters"));
        clearButton.horizontalSizing(Sizing.fixed(12));
        clearButton.verticalSizing(Sizing.fill(8));

        header.child(collapseButton);
        header.child(searchButton);
        header.child(clearButton);
        return header;
    }

    private @NotNull FlowLayout buildSidebarSortControls() {
        FlowLayout footer = Containers.horizontalFlow(Sizing.fill(100), Sizing.content());
        footer.margins(Insets.top(3));

        sortByButton = Components.button(sortByName(sortBy), button -> callbacks.cycleSortCriterion());
        sortByButton.tooltip(sortByTooltip(sortBy, sortDirection));
        sortByButton.horizontalSizing(Sizing.expand());
        sortByButton.verticalSizing(Sizing.fill(8));

        sortDirectionButton = Components.button(
                sortDirectionText(sortDirection),
                button -> callbacks.toggleSortDirection()
        );
        sortDirectionButton.tooltip(Component.translatable(sortDirection.translationKey()));
        sortDirectionButton.horizontalSizing(Sizing.fixed(14));
        sortDirectionButton.verticalSizing(Sizing.fill(8));

        footer.child(sortByButton);
        footer.child(sortDirectionButton);
        return footer;
    }

    private void toggleCollapsed() {
        collapsed = !collapsed;
        updateCollapsedLayout();
        callbacks.onCollapsedChanged(collapsed);
    }

    private void updateCollapsedLayout() {
        if (sidebar == null) {
            return;
        }

        sidebar.clearChildren();
        sidebar.horizontalSizing(collapsed ? Sizing.fixed(COLLAPSED_WIDTH) : Sizing.fill(25));

        if (collapsed) {
            ButtonComponent expandButton = Components.button(
                    Component.translatable("sablefinder.ui.button.expand"),
                    button -> toggleCollapsed()
            );
            expandButton.tooltip(Component.translatable("sablefinder.ui.tooltip.expand_list"));
            expandButton.horizontalSizing(Sizing.fixed(COLLAPSED_WIDTH));
            expandButton.verticalSizing(Sizing.fill(100));
            sidebar.child(expandButton);
        } else {
            sidebar.child(buildSidebarHeader());
            sidebar.child(listScroll);
            sidebar.child(buildSidebarSortControls());
        }
    }

    private void updateSortControlButtons() {
        if (sortByButton != null) {
            sortByButton.setMessage(sortByName(sortBy));
            sortByButton.tooltip(sortByTooltip(sortBy, sortDirection));
        }

        if (sortDirectionButton != null) {
            sortDirectionButton.setMessage(sortDirectionText(sortDirection));
            sortDirectionButton.tooltip(Component.translatable(sortDirection.translationKey()));
        }
    }

    private void rebuildContraptionRows() {
        if (list == null) {
            return;
        }

        list.clearChildren();
        listItems.clear();

        if (entries.isEmpty()) {
            list.child(createCenteredLabel("sablefinder.ui.list.empty"));
            return;
        }

        for (ContraptionEntry entry : entries) {
            list.child(buildListRow(entry));
        }
    }

    private @NotNull FlowLayout buildListRow(@NotNull ContraptionEntry entry) {
        FlowLayout item = Containers.verticalFlow(Sizing.fill(100), Sizing.content());
        item.padding(Insets.of(3));
        item.gap(1);

        boolean hasDimension = entry.dimension() != null && !entry.dimension().isEmpty();
        item.tooltip(Component.translatable(
                "sablefinder.ui.tooltip.contraption",
                Component.literal(entry.name()),
                Component.literal(entry.uuid().toString()),
                hasDimension
                        ? Component.literal(entry.dimension())
                        : Component.translatable("sablefinder.ui.list.unknown_dimension"),
                buildStatusTooltip(entry)
        ));

        String displayName = entry.name().length() > 19
                ? entry.name().substring(0, 16) + "..."
                : entry.name();

        LabelComponent nameLabel = Components.label(Component.literal(
                (entry.nameEmpty() ? "§f" : "§6") + displayName
        ));
        item.child(nameLabel);
        item.child(Components.label(Component.literal("§8" + entry.uuid().toString().substring(0, 15) + "...")));

        if (hasDimension) {
            item.child(Components.label(Component.literal("§8" + entry.dimension())));
        }

        item.mouseDown().subscribe((mouseX, mouseY, button) -> {
            if (button != 0) {
                return false;
            }

            UISounds.playInteractionSound();
            callbacks.selectContraptionByUuid(entry.uuid());
            return true;
        });

        ListItem listItem = new ListItem(entry.uuid(), displayName, entry.nameEmpty(), item, nameLabel);
        listItems.add(listItem);
        applyItemStyle(listItem);
        return item;
    }

    private void applyItemStyle(@NotNull ListItem item) {
        boolean selected = item.uuid().equals(selectedUuid);
        item.root().surface(selected
                ? Surface.outline(0xFF8AB4F8)
                : Surface.outline(0xFF5F6368).and(Surface.flat(0xFF30343B)));

        String nameColor = item.nameEmpty() ? "§f" : "§6";
        item.nameLabel().text(Component.literal((selected ? "§l" : "") + nameColor + item.displayName()));
    }

    private @NotNull FlowLayout createCenteredLabel(@NotNull String translationKey) {
        FlowLayout wrapper = Containers.verticalFlow(Sizing.fill(100), Sizing.content());
        wrapper.padding(Insets.of(4));
        wrapper.horizontalAlignment(HorizontalAlignment.CENTER);

        LabelComponent label = OwoUtils.wrappingLabel(Component.translatable(translationKey));
        label.horizontalTextAlignment(HorizontalAlignment.CENTER);
        wrapper.child(label);
        return wrapper;
    }

    private static @NotNull Component buildStatusTooltip(@NotNull ContraptionEntry entry) {
        if (!entry.isLoaded() && !entry.isLocked() && !entry.isClaimActive()) {
            return Component.empty();
        }

        MutableComponent status = Component.empty();
        if (entry.isLoaded()) {
            status.append("\n").append(
                    Component.translatable("sablefinder.ui.tooltip.loaded").withStyle(ChatFormatting.GREEN)
            );
        }
        if (entry.isLocked()) {
            status.append("\n").append(Component.translatable("sablefinder.ui.tooltip.locked"));
        }
        if (entry.isClaimActive()) {
            status.append("\n").append(Component.translatable("sablefinder.ui.tooltip.claim_active"));
        }
        return status;
    }

    private static @NotNull Component sortByName(@NotNull SortBy sortBy) {
        return Component.translatable(sortBy.translationKey());
    }

    private static @NotNull Component sortByTooltip(@NotNull SortBy sortBy, @NotNull SortDirection direction) {
        return Component.translatable(
                "sablefinder.ui.sortby.tooltip",
                Component.translatable(sortBy.translationKey()),
                Component.translatable(direction.translationKey())
        );
    }

    private static @NotNull Component sortDirectionText(@NotNull SortDirection direction) {
        return Component.literal(switch (direction) {
            case ASCENDING -> "▲";
            case DESCENDING -> "▼";
        });
    }

    interface Callbacks {
        void selectContraptionByUuid(UUID uuid);

        void resetFilters();

        void openSearch();

        void cycleSortCriterion();

        void toggleSortDirection();

        void onCollapsedChanged(boolean collapsed);
    }

    private record ListItem(
            UUID uuid,
            String displayName,
            boolean nameEmpty,
            FlowLayout root,
            LabelComponent nameLabel
    ) {
    }
}