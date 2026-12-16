package com.relicbound.duel;

import com.relicbound.RelicboundMod;

import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Vanilla-client-safe chest-menu GUIs.
 *
 * <p>Every screen is a server-side {@link ChestMenu}; clients need no mod. Top
 * inventory slots are locked unless a screen explicitly owns them. The betting
 * screen is the only mutable one and enforces a strict half-ownership model:
 * player A can only touch A's 4x4 half, player B only B's half, and any edit
 * resets both ready flags.</p>
 */
public final class DuelGuis {

    public static final int ROWS = 6;
    public static final int SIZE = ROWS * 9;

    private final DuelManager manager;
    private final Map<UUID, RequestDraft> drafts = new HashMap<>();
    private static final Map<UUID, BettingSession> BETTING_BY_PLAYER = new HashMap<>();
    private static final Map<UUID, BettingSession> BETTING_BY_ID = new HashMap<>();

    public DuelGuis(DuelManager manager) {
        this.manager = manager;
    }

    // ==================================================================
    // Menu plumbing
    // ==================================================================

    /**
     * A chest menu that owns its display container and can never leak icon
     * items. All clicks on the top 54 slots are intercepted; the player
     * inventory below behaves normally.
     */
    public static class DuelMenu extends ChestMenu {
        private final SimpleContainer container;
        private final int menuSize;
        private final Map<Integer, Consumer<ServerPlayer>> actions;
        private final Runnable onClose;
        private final BettingSession betting;

        DuelMenu(int containerId, Inventory inventory, Component title, SimpleContainer container,
                 Map<Integer, Consumer<ServerPlayer>> actions, Runnable onClose, BettingSession betting) {
            super(typeFor(ROWS), containerId, inventory, container, ROWS);
            this.container = container;
            this.menuSize = container.getContainerSize();
            this.actions = actions == null ? Map.of() : actions;
            this.onClose = onClose;
            this.betting = betting;
            if (betting == null) {
                // Read-only screens: replace every top display slot so vanilla
                // PICKUP_ALL / drag / swap / quick-move can never extract icons.
                for (int i = 0; i < menuSize && i < slots.size(); i++) {
                    Slot old = slots.get(i);
                    slots.set(i, new ReadOnlySlot(container, i, old.x, old.y));
                }
            }
        }

        /** Slot that can never be picked up from, placed into, or modified. */
        private static final class ReadOnlySlot extends Slot {
            ReadOnlySlot(net.minecraft.world.Container container, int index, int x, int y) {
                super(container, index, x, y);
            }

            @Override
            public boolean mayPickup(Player player) {
                return false;
            }

            @Override
            public boolean mayPlace(ItemStack stack) {
                return false;
            }

            @Override
            public boolean allowModification(Player player) {
                return false;
            }
        }

        private static MenuType<?> typeFor(int rows) {
            return switch (rows) {
                case 1 -> MenuType.GENERIC_9x1;
                case 2 -> MenuType.GENERIC_9x2;
                case 3 -> MenuType.GENERIC_9x3;
                case 4 -> MenuType.GENERIC_9x4;
                case 5 -> MenuType.GENERIC_9x5;
                default -> MenuType.GENERIC_9x6;
            };
        }

        @Override
        public void clicked(int slotId, int button, ContainerInput input, Player player) {
            if (betting != null) {
                betting.handleClick(this, slotId, button, input, player);
                return;
            }
            if (slotId < 0) {
                // Outside-click would normally throw the carried stack. This
                // screen is read-only, so cancel it and resync the authoritative
                // server state (never a client-side ghost cursor stack).
                resyncIfOpen(player);
                return;
            }
            if (input == ContainerInput.PICKUP_ALL
                    || input == ContainerInput.CLONE
                    || input == ContainerInput.QUICK_CRAFT) {
                // Never let a read-only menu bulk-move, clone, or drag items,
                // including on the player-inventory side.
                resyncIfOpen(player);
                return;
            }
            if (slotId >= menuSize) {
                super.clicked(slotId, button, input, player);
                return;
            }
            // Resync BEFORE running an action: actions commonly close this menu
            // or open another one. Once the close packet is queued there is no
            // later chance to correct the client's predicted pickup, which is
            // what leaves ghost icons in the player inventory.
            resyncIfOpen(player);
            if (input == ContainerInput.PICKUP && button == 0) {
                Consumer<ServerPlayer> action = actions.get(slotId);
                if (action != null && player instanceof ServerPlayer sp) {
                    action.accept(sp);
                }
            }
            // Resync again if the action kept this menu open (toggle buttons).
            resyncIfOpen(player);
        }

        @Override
        public boolean canTakeItemForPickAll(ItemStack stack, Slot slot) {
            if (betting == null) return false;
            if (slot != null && slot.index < menuSize) return false;
            return super.canTakeItemForPickAll(stack, slot);
        }

        @Override
        public boolean canDragTo(Slot slot) {
            if (betting == null) return false;
            return super.canDragTo(slot);
        }

        @Override
        public ItemStack quickMoveStack(Player player, int index) {
            if (betting != null) {
                ItemStack moved = betting.quickMove(this, player, index);
                // Shift-click predictions are client-side; force the server's
                // real container/carried state back to the client.
                resyncIfOpen(player);
                return moved;
            }
            // Neither direction: no shift-click theft and no inventory dumping.
            resyncIfOpen(player);
            return ItemStack.EMPTY;
        }

        /** Full slot + carried resync; clears any client-side ghost item. */
        void resync() {
            sendAllDataToRemote();
        }

        void resyncIfOpen(Player player) {
            if (player instanceof ServerPlayer serverPlayer && serverPlayer.containerMenu == this) {
                resync();
            }
        }

        @Override
        public void removed(Player player) {
            if (betting != null) {
                betting.onMenuClosed(player, this);
            }
            if (onClose != null) onClose.run();
            super.removed(player);
        }

        @Override
        public boolean stillValid(Player player) {
            return true;
        }

        void defaultClick(int slotId, int button, ContainerInput input, Player player) {
            super.clicked(slotId, button, input, player);
        }

        void sync() {
            broadcastChanges();
        }

        boolean moveToPlayer(ItemStack stack) {
            return moveItemStackTo(stack, menuSize, slots.size(), true);
        }

        SimpleContainer container() {
            return container;
        }
    }

    private void open(ServerPlayer player, Component title, SimpleContainer container,
                      Map<Integer, Consumer<ServerPlayer>> actions, Runnable onClose) {
        player.openMenu(new SimpleMenuProvider(
                (id, inv, p) -> new DuelMenu(id, inv, title, container, actions, onClose, null),
                title));
    }

    private static SimpleContainer displayContainer() {
        return new SimpleContainer(SIZE);
    }

    // ==================================================================
    // Request settings
    // ==================================================================

    public static final class RequestDraft {
        public final UUID sender;
        public final UUID target;
        public String kitId;
        public String arenaId;
        public boolean bo3;
        public boolean betting;

        RequestDraft(UUID sender, UUID target, String kitId) {
            this.sender = sender;
            this.target = target;
            this.kitId = kitId;
        }
    }

    public void openRequestSettingsGui(DuelManager manager, ServerPlayer sender, ServerPlayer target) {
        if (sender == null || target == null) return;
        if (sender.isDeadOrDying() || target.isDeadOrDying()) return;
        String defaultKit = manager.availableKitIds().isEmpty() ? "sword" : manager.availableKitIds().get(0);
        RequestDraft draft = drafts.get(sender.getUUID());
        if (draft == null || !target.getUUID().equals(draft.target)) {
            // Opening a request for a different target must never reuse the
            // previous target's selected kit/arena/betting draft.
            draft = new RequestDraft(sender.getUUID(), target.getUUID(), defaultKit);
            drafts.put(sender.getUUID(), draft);
        } else if (draft.kitId == null) {
            draft.kitId = defaultKit;
        }
        renderRequestSettings(sender, target, draft);
    }

    private void renderRequestSettings(ServerPlayer sender, ServerPlayer target, RequestDraft draft) {
        drafts.put(sender.getUUID(), draft);
        SimpleContainer c = displayContainer();
        Map<Integer, Consumer<ServerPlayer>> actions = new LinkedHashMap<>();
        DuelKit kit = DuelKitRegistry.OWN_INVENTORY_ID.equals(draft.kitId)
                ? null : manager.kits.getKitOrDefault(draft.kitId);
        String kitName = kit == null ? "Own Inventory" : kit.displayName;
        if (draft.arenaId != null) {
            DuelArenaSpec arenaSpec = manager.arenas.getArena(draft.arenaId);
            if (kit != null && (arenaSpec == null || !kit.isArenaAllowed(draft.arenaId))) {
                draft.arenaId = null;
            }
        }
        int senderElo = manager.stats.getRating(sender.getUUID(), draft.kitId);
        int targetElo = manager.stats.getRating(target.getUUID(), draft.kitId);
        String senderBadge = manager.stats.placementBadge(sender.getUUID(), draft.kitId);
        String targetBadge = manager.stats.placementBadge(target.getUUID(), draft.kitId);
        String senderEloLine = "Your Elo: " + senderElo
                + (senderBadge == null ? "" : " (" + senderBadge + ")");
        String targetEloLine = target.getName().getString() + " Elo: " + targetElo
                + (targetBadge == null ? "" : " (" + targetBadge + ")");

        c.setItem(4, item(Items.WRITABLE_BOOK, "Duel Request: " + target.getName().getString(),
                ChatFormatting.GOLD,
                "Kit: " + kitName,
                senderEloLine,
                targetEloLine,
                "Arena: " + (draft.arenaId == null ? "Any" : manager.arenaDisplayName(draft.arenaId)),
                "Rounds: " + (draft.bo3 ? "Best of 3" : "Single"),
                "Item betting: " + (draft.betting ? "ON" : "OFF")));

        c.setItem(10, item(iconFor(draft.kitId), "Select Kit", ChatFormatting.AQUA,
                "Current: " + kitName, "Click to choose a kit"));
        actions.put(10, sp -> openKitSelectGui(manager, sp, id -> {
            draft.kitId = id;
            DuelKit nextKit = DuelKitRegistry.OWN_INVENTORY_ID.equals(id)
                    ? null : manager.kits.getKitOrDefault(id);
            if (draft.arenaId != null && nextKit != null
                    && !nextKit.isArenaAllowed(draft.arenaId)) {
                draft.arenaId = null;
            }
            renderRequestSettings(sp, target, draft);
        }));

        c.setItem(12, item(DuelKitRegistry.OWN_INVENTORY_ID.equals(draft.kitId)
                        ? Items.CHEST : Items.ENDER_CHEST,
                DuelKitRegistry.OWN_INVENTORY_ID.equals(draft.kitId)
                        ? "Own Inventory: ON" : "Own Inventory: OFF",
                ChatFormatting.LIGHT_PURPLE,
                "Fight with a clone of your own gear.",
                "Click to " + (DuelKitRegistry.OWN_INVENTORY_ID.equals(draft.kitId) ? "disable" : "enable")));
        actions.put(12, sp -> {
            if (RelicboundMod.CONFIG != null && !RelicboundMod.CONFIG.duelOwnInventoryEnabled) {
                sp.sendSystemMessage(Component.literal("[Duel] Own-inventory duels are disabled.")
                        .withStyle(ChatFormatting.RED));
                return;
            }
            if (DuelKitRegistry.OWN_INVENTORY_ID.equals(draft.kitId)) {
                draft.kitId = manager.availableKitIds().isEmpty() ? "sword" : manager.availableKitIds().get(0);
            } else {
                draft.kitId = DuelKitRegistry.OWN_INVENTORY_ID;
            }
            renderRequestSettings(sp, target, draft);
        });

        c.setItem(14, item(Items.COMPASS, "Select Arena", ChatFormatting.GREEN,
                "Current: " + (draft.arenaId == null ? "Any" : manager.arenaDisplayName(draft.arenaId)),
                "Click to choose an arena"));
        actions.put(14, sp -> openArenaSelectGui(manager, sp, draft.kitId, id -> {
            draft.arenaId = id;
            renderRequestSettings(sp, target, draft);
        }));

        c.setItem(19, item(draft.bo3 ? Items.DIAMOND_SWORD : Items.IRON_SWORD,
                "Rounds: " + (draft.bo3 ? "Best of 3" : "Single"), ChatFormatting.YELLOW,
                "Click to toggle Bo1 / Bo3"));
        actions.put(19, sp -> {
            draft.bo3 = !draft.bo3;
            renderRequestSettings(sp, target, draft);
        });

        boolean party = manager.parties.getParty(sender.getUUID()) != null
                || manager.parties.getParty(target.getUUID()) != null;
        boolean bettingAllowed = RelicboundMod.CONFIG == null
                || RelicboundMod.CONFIG.duelItemBettingEnabled;
        boolean wagerEligible = manager.meetsWagerRequirement(sender.getUUID())
                && manager.meetsWagerRequirement(target.getUUID());
        if (party || !bettingAllowed || !wagerEligible) draft.betting = false;
        int senderMatches = manager.stats.getStats(sender.getUUID()) == null
                ? 0 : manager.stats.getStats(sender.getUUID()).totalMatches();
        int targetMatches = manager.stats.getStats(target.getUUID()) == null
                ? 0 : manager.stats.getStats(target.getUUID()).totalMatches();
        String bettingStatus = !bettingAllowed ? "DISABLED (server)"
                : party ? "DISABLED (party)"
                : !wagerEligible ? "LOCKED (" + senderMatches + "/" + DuelManager.WAGER_MIN_MATCHES
                        + " and " + targetMatches + "/" + DuelManager.WAGER_MIN_MATCHES + " matches)"
                : draft.betting ? "ON" : "OFF";
        ChatFormatting bettingColor = (!bettingAllowed || party || !wagerEligible)
                ? ChatFormatting.DARK_GRAY
                : draft.betting ? ChatFormatting.GOLD : ChatFormatting.GRAY;
        c.setItem(21, item(draft.betting ? Items.GOLD_INGOT : Items.GOLD_NUGGET,
                "Item Betting: " + bettingStatus, bettingColor,
                "Winner takes all (uses the trade-style GUI).",
                !bettingAllowed ? "Disabled by the server configuration."
                        : party ? "Disabled while either player is in a party."
                        : !wagerEligible ? "Both players need "
                                + DuelManager.WAGER_MIN_MATCHES + " completed duels to wager."
                        : "Click to toggle."));
        actions.put(21, sp -> {
            if (!bettingAllowed) {
                sp.sendSystemMessage(Component.literal("[Duel] Item betting is disabled on this server.")
                        .withStyle(ChatFormatting.RED));
                return;
            }
            if (party) {
                sp.sendSystemMessage(Component.literal("[Duel] Item betting is disabled for party duels.")
                        .withStyle(ChatFormatting.RED));
                return;
            }
            if (!wagerEligible) {
                sp.sendSystemMessage(Component.literal(
                        "[Duel] Both players need at least " + DuelManager.WAGER_MIN_MATCHES
                                + " completed duels before item betting is enabled.")
                        .withStyle(ChatFormatting.RED));
                return;
            }
            draft.betting = !draft.betting;
            renderRequestSettings(sp, target, draft);
        });

        c.setItem(23, item(Items.CONCRETE.lime(), "Send Duel Request", ChatFormatting.GREEN,
                "Send the offer to " + target.getName().getString(),
                "They can Accept or Deny from chat."));
        actions.put(23, sp -> {
            drafts.remove(sp.getUUID());
            sp.closeContainer();
            manager.sendDuelRequest(sp, target.getUUID(), draft.kitId, draft.arenaId,
                    draft.bo3, draft.betting);
        });

        c.setItem(25, item(Items.BARRIER, "Cancel", ChatFormatting.RED, "Close without sending"));
        actions.put(25, sp -> {
            drafts.remove(sp.getUUID());
            sp.closeContainer();
        });

        open(sender, Component.literal("Duel Request"), c, actions,
                () -> drafts.remove(sender.getUUID(), draft));
    }

    // ==================================================================
    // Kit / arena selectors
    // ==================================================================

    public void openKitSelectGui(DuelManager manager, ServerPlayer player) {
        openKitSelectGui(manager, player, id -> openKitPreviewGui(manager, player, id));
    }

    public void openKitSelectGui(DuelManager manager, ServerPlayer player, Consumer<String> onSelect) {
        openKitSelectPage(manager, player, onSelect, 0);
    }

    private void openKitSelectPage(DuelManager manager, ServerPlayer player,
                                   Consumer<String> onSelect, int page) {
        SimpleContainer c = displayContainer();
        Map<Integer, Consumer<ServerPlayer>> actions = new LinkedHashMap<>();
        List<String> ids = new ArrayList<>(manager.availableKitIds());
        if (!ids.contains(DuelKitRegistry.OWN_INVENTORY_ID)) {
            ids.add(0, DuelKitRegistry.OWN_INVENTORY_ID);
        }
        int perPage = 45;
        int pages = Math.max(1, (ids.size() + perPage - 1) / perPage);
        int start = Math.max(0, Math.min(page, pages - 1)) * perPage;
        for (int i = 0; i < perPage && start + i < ids.size(); i++) {
            String id = ids.get(start + i);
            DuelKit kit = DuelKitRegistry.OWN_INVENTORY_ID.equals(id) ? null : manager.kits.getKitOrDefault(id);
            String name = kit == null ? "Own Inventory" : kit.displayName;
            Item icon = kit == null ? Items.CHEST : iconForKit(kit);
            List<String> lore = new ArrayList<>();
            lore.add(kit == null ? "Fight with a clone of your gear." : "Kit: " + id);
            int elo = manager.stats.getRating(player.getUUID(), id);
            String badge = manager.stats.placementBadge(player.getUUID(), id);
            lore.add("Elo: " + elo + (badge == null ? "" : " — " + badge));
            if (kit != null) {
                lore.add("Characteristics: " + kit.characteristics.size());
                lore.add("Arena specific: " + (kit.arenaSpecific ? "yes" : "no"));
            }
            lore.add("Click to select");
            c.setItem(i, item(icon, name, ChatFormatting.AQUA, lore.toArray(String[]::new)));
            actions.put(i, sp -> {
                sp.closeContainer();
                onSelect.accept(id);
            });
        }
        int current = start / perPage;
        if (current > 0) {
            c.setItem(45, item(Items.ARROW, "Previous Page", ChatFormatting.YELLOW));
            actions.put(45, sp -> openKitSelectPage(manager, sp, onSelect, current - 1));
        }
        c.setItem(49, item(Items.BARRIER, "Close", ChatFormatting.RED));
        actions.put(49, ServerPlayer::closeContainer);
        if (current + 1 < pages) {
            c.setItem(53, item(Items.ARROW, "Next Page", ChatFormatting.YELLOW));
            actions.put(53, sp -> openKitSelectPage(manager, sp, onSelect, current + 1));
        }
        open(player, Component.literal("Select Kit (" + (current + 1) + "/" + pages + ")"), c, actions, null);
    }

    public void openArenaSelectGui(DuelManager manager, ServerPlayer player) {
        openArenaSelectGui(manager, player, id -> player.sendSystemMessage(
                Component.literal("[Duel] Arena: " + manager.arenaDisplayName(id))
                        .withStyle(ChatFormatting.GRAY)));
    }

    public void openArenaSelectGui(DuelManager manager, ServerPlayer player, Consumer<String> onSelect) {
        openArenaSelectGui(manager, player, null, onSelect);
    }

    public void openArenaSelectGui(DuelManager manager, ServerPlayer player, String kitId,
                                   Consumer<String> onSelect) {
        DuelKit kit = kitId == null || DuelKitRegistry.OWN_INVENTORY_ID.equals(kitId)
                ? null : manager.kits.getKit(kitId);
        SimpleContainer c = displayContainer();
        Map<Integer, Consumer<ServerPlayer>> actions = new LinkedHashMap<>();
        List<String> allowed = new ArrayList<>();
        for (String id : manager.availableArenaIds()) {
            DuelArenaSpec spec = manager.arenas.getArena(id);
            if (spec == null) continue;
            if (kit != null && !kit.isArenaAllowed(spec.id)) continue;
            allowed.add(id);
        }
        for (int i = 0; i < Math.min(45, allowed.size()); i++) {
            String id = allowed.get(i);
            c.setItem(i, item(Items.COMPASS, manager.arenaDisplayName(id), ChatFormatting.GREEN,
                    "Arena id: " + id, "Click to select"));
            actions.put(i, sp -> {
                sp.closeContainer();
                onSelect.accept(id);
            });
        }
        c.setItem(45, item(Items.MAP, "Any Arena", ChatFormatting.AQUA,
                "Let the arena pool choose.", "Click to select"));
        actions.put(45, sp -> {
            sp.closeContainer();
            onSelect.accept(null);
        });
        c.setItem(49, item(Items.BARRIER, "Close", ChatFormatting.RED));
        actions.put(49, ServerPlayer::closeContainer);
        open(player, Component.literal("Select Arena"), c, actions, null);
    }

    // ==================================================================
    // Queue GUI
    // ==================================================================

    public void openQueueSelectGui(DuelManager manager, ServerPlayer player) {
        SimpleContainer c = displayContainer();
        Map<Integer, Consumer<ServerPlayer>> actions = new LinkedHashMap<>();
        List<DuelQueueManager.QueueConfig> queues = manager.queues.allQueues();
        for (int i = 0; i < Math.min(45, queues.size()); i++) {
            DuelQueueManager.QueueConfig queue = queues.get(i);
            boolean queued = manager.queues.isQueued(player.getUUID(), queue.name);
            List<String> lore = new ArrayList<>();
            lore.add("Kit: " + queue.kitId);
            lore.add("Team size: " + queue.teamSize + "v" + queue.teamSize);
            lore.add(queue.rated ? "Ranked (Elo applies)" : "Unranked");
            lore.add("In Queue: " + manager.queues.queuedCount(queue.name));
            lore.add("Active: " + manager.activeMatchCount(queue.kitId));
            lore.add(queued ? "Click to LEAVE" : "Click to JOIN");
            c.setItem(i, item(queued ? Items.CONCRETE.lime() : Items.COMPASS,
                    queue.displayName, queued ? ChatFormatting.GREEN : ChatFormatting.AQUA,
                    lore.toArray(String[]::new)));
            actions.put(i, sp -> {
                if (manager.queues.isQueued(sp.getUUID(), queue.name)) {
                    manager.queues.leaveQueue(sp.level().getServer(), sp, queue.name);
                } else {
                    manager.queues.joinQueue(sp.level().getServer(), sp, queue.name);
                }
                sp.closeContainer();
            });
        }
        c.setItem(49, item(Items.BARRIER, "Leave All Queues", ChatFormatting.RED));
        actions.put(49, sp -> {
            manager.queues.leaveQueue(sp.level().getServer(), sp, null);
            sp.closeContainer();
        });
        c.setItem(53, item(Items.ARROW, "Refresh", ChatFormatting.YELLOW));
        actions.put(53, sp -> {
            sp.closeContainer();
            openQueueSelectGui(manager, sp);
        });
        open(player, Component.literal("Duel Queues"), c, actions, null);
    }

    // ==================================================================
    // Kit preview / post-match inventory viewer
    // ==================================================================

    public void openKitPreviewGui(DuelManager manager, ServerPlayer player, String kitId) {
        SimpleContainer c = displayContainer();
        Map<Integer, Consumer<ServerPlayer>> actions = new LinkedHashMap<>();
        DuelKit kit = DuelKitRegistry.OWN_INVENTORY_ID.equals(kitId) ? null : manager.kits.getKitOrDefault(kitId);
        String name = kit == null ? "Own Inventory" : kit.displayName;
        ItemStack[] items = kit == null
                ? new ItemStack[0]
                : manager.kits.resolveKitItems(player.level().getServer(), kit);
        for (int i = 0; i < Math.min(41, items.length); i++) {
            c.setItem(i, items[i].copy());
        }
        c.setItem(45, item(kit == null ? Items.CHEST : iconForKit(kit), name, ChatFormatting.AQUA,
                kit == null ? "Clone of each player's own gear."
                        : "Characteristics: " + kit.characteristics.size(),
                "Building: " + (kit != null && kit.allowBuilding ? "allowed" : "blocked")));
        c.setItem(49, item(Items.BARRIER, "Close", ChatFormatting.RED));
        actions.put(49, ServerPlayer::closeContainer);
        open(player, Component.literal("Kit Preview: " + name), c, actions, null);
    }

    public void openInventoryViewerGui(DuelManager manager, ServerPlayer player, String snapshotId) {
        DuelMatch.PostMatchSnapshot snapshot = manager.snapshot(snapshotId);
        if (snapshot == null) {
            player.sendSystemMessage(Component.literal("[Duel] That inventory snapshot expired.")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        SimpleContainer c = displayContainer();
        Map<Integer, Consumer<ServerPlayer>> actions = new LinkedHashMap<>();
        for (int i = 0; i < Math.min(41, snapshot.items.size()); i++) {
            c.setItem(i, snapshot.items.get(i).copy());
        }
        c.setItem(45, item(Items.GOLDEN_APPLE,
                "HP " + String.format("%.1f", snapshot.health) + " / "
                        + String.format("%.1f", snapshot.maxHealth),
                ChatFormatting.RED,
                "Food: " + snapshot.food + " (" + String.format("%.1f", snapshot.saturation) + " saturation)"));
        c.setItem(46, item(Items.POTION, "Health Potions: " + snapshot.healthPotions,
                ChatFormatting.LIGHT_PURPLE,
                "Regeneration / instant health items"));
        c.setItem(47, item(Items.ENCHANTED_GOLDEN_APPLE,
                "Golden Apples: " + snapshot.goldenApples, ChatFormatting.GOLD));
        List<String> effects = snapshot.effects.isEmpty()
                ? List.of("No active effects") : snapshot.effects;
        c.setItem(48, item(Items.BREWING_STAND, "Effects (" + snapshot.effects.size() + ")",
                ChatFormatting.AQUA, effects.toArray(String[]::new)));
        c.setItem(49, item(Items.BARRIER, "Close", ChatFormatting.RED));
        actions.put(49, ServerPlayer::closeContainer);
        open(player, Component.literal(snapshot.playerName + "'s Final Inventory"), c, actions, null);
    }

    // ==================================================================
    // Admin kit GUIs
    // ==================================================================

    public void openKitOptionsGui(DuelManager manager, ServerPlayer admin, String kitId) {
        DuelKit kit = manager.kits.getKitOrDefault(kitId);
        if (kit == null) {
            admin.sendSystemMessage(Component.literal("[Duel] Unknown kit: " + kitId)
                    .withStyle(ChatFormatting.RED));
            return;
        }
        MinecraftServer server = admin.level().getServer();
        SimpleContainer c = displayContainer();
        Map<Integer, Consumer<ServerPlayer>> actions = new LinkedHashMap<>();
        c.setItem(4, item(iconForKit(kit), kit.displayName, ChatFormatting.GOLD,
                "Kit id: " + kit.id,
                "Click a toggle below to save immediately."));
        DuelCharacteristic[] characteristics = DuelCharacteristic.values();
        for (int i = 0; i < characteristics.length && i < 7; i++) {
            DuelCharacteristic characteristic = characteristics[i];
            boolean enabled = kit.hasCharacteristic(characteristic);
            c.setItem(10 + i, item(enabled ? Items.DYE.lime() : Items.DYE.gray(),
                    characteristic.name(), enabled ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                    enabled ? "Enabled" : "Disabled", "Click to toggle"));
            actions.put(10 + i, sp -> {
                kit.toggleCharacteristic(characteristic);
                manager.kits.save(server);
                sp.closeContainer();
                openKitOptionsGui(manager, sp, kitId);
            });
        }
        c.setItem(19, item(kit.allowBuilding ? Items.BRICKS : Items.BARRIER,
                "Allow Building: " + (kit.allowBuilding ? "ON" : "OFF"),
                kit.allowBuilding ? ChatFormatting.GREEN : ChatFormatting.RED,
                "Click to toggle"));
        actions.put(19, sp -> {
            kit.allowBuilding = !kit.allowBuilding;
            manager.kits.save(server);
            sp.closeContainer();
            openKitOptionsGui(manager, sp, kitId);
        });

        String permission = kit.usePermission == null || kit.usePermission.isBlank()
                ? "everyone" : kit.usePermission;
        c.setItem(21, item(Items.NAME_TAG, "Use Permission: " + permission, ChatFormatting.YELLOW,
                "Click to cycle: everyone -> duel -> admin"));
        actions.put(21, sp -> {
            if (kit.usePermission == null || kit.usePermission.isBlank()) {
                kit.usePermission = "relicbound.duel";
            } else if ("relicbound.duel".equals(kit.usePermission)) {
                kit.usePermission = "relicbound.admin";
            } else {
                kit.usePermission = "";
            }
            manager.kits.save(server);
            sp.closeContainer();
            openKitOptionsGui(manager, sp, kitId);
        });

        c.setItem(23, item(kit.arenaSpecific ? Items.COMPASS : Items.MAP,
                "Arena Specific: " + (kit.arenaSpecific ? "ON" : "OFF"),
                ChatFormatting.AQUA, "Click to toggle"));
        actions.put(23, sp -> {
            kit.arenaSpecific = !kit.arenaSpecific;
            manager.kits.save(server);
            sp.closeContainer();
            openKitOptionsGui(manager, sp, kitId);
        });

        c.setItem(25, item(kit.relicKit ? Items.NETHER_STAR : Items.GLASS_BOTTLE,
                "Relic Kit: " + (kit.relicKit ? "ON" : "OFF"),
                ChatFormatting.LIGHT_PURPLE,
                "Preserves relic loadout rules during the duel.",
                "Click to toggle"));
        actions.put(25, sp -> {
            kit.relicKit = !kit.relicKit;
            manager.kits.save(server);
            sp.closeContainer();
            openKitOptionsGui(manager, sp, kitId);
        });

        c.setItem(27, item(Items.IRON_BARS, "Arena Bindings", ChatFormatting.GREEN,
                "Bind/unbind arenas for this kit."));
        actions.put(27, sp -> {
            sp.closeContainer();
            openArenaBindGui(manager, sp, kitId);
        });

        c.setItem(31, item(Items.CONCRETE.lime(), "Save & Close", ChatFormatting.GREEN));
        actions.put(31, sp -> {
            manager.kits.save(server);
            sp.closeContainer();
        });
        c.setItem(49, item(Items.ARROW, "Back", ChatFormatting.YELLOW));
        actions.put(49, sp -> {
            sp.closeContainer();
            openKitSelectGui(manager, sp);
        });
        open(admin, Component.literal("Kit Options: " + kit.displayName), c, actions, null);
    }

    public void openArenaBindGui(DuelManager manager, ServerPlayer admin, String kitId) {
        DuelKit kit = manager.kits.getKitOrDefault(kitId);
        if (kit == null) return;
        MinecraftServer server = admin.level().getServer();
        SimpleContainer c = displayContainer();
        Map<Integer, Consumer<ServerPlayer>> actions = new LinkedHashMap<>();
        List<String> arenaIds = manager.availableArenaIds();
        for (int i = 0; i < Math.min(45, arenaIds.size()); i++) {
            String id = arenaIds.get(i);
            boolean bound = kit.boundArenas.contains(id);
            c.setItem(i, item(bound ? Items.CONCRETE.lime() : Items.CONCRETE.gray(),
                    manager.arenaDisplayName(id), bound ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                    "Arena id: " + id,
                    bound ? "Bound to this kit" : "Not bound",
                    "Click to toggle"));
            actions.put(i, sp -> {
                if (kit.boundArenas.contains(id)) {
                    kit.boundArenas.remove(id);
                } else {
                    kit.boundArenas.add(id);
                    kit.arenaSpecific = true;
                }
                manager.kits.save(server);
                sp.closeContainer();
                openArenaBindGui(manager, sp, kitId);
            });
        }
        c.setItem(49, item(Items.ARROW, "Back", ChatFormatting.YELLOW));
        actions.put(49, sp -> {
            sp.closeContainer();
            openKitOptionsGui(manager, sp, kitId);
        });
        open(admin, Component.literal("Arena Bindings: " + kit.displayName), c, actions, null);
    }

    // ==================================================================
    // Betting GUI ("Winner Takes All!")
    // ==================================================================

    public boolean isInBetting(UUID playerId) {
        return BETTING_BY_PLAYER.containsKey(playerId);
    }

    public void openBettingGui(DuelManager manager, ServerPlayer a, ServerPlayer b,
                               String kitId, String arenaId, boolean bo3) {
        if (a == null || b == null || a.getUUID().equals(b.getUUID())) return;
        if (a.isRemoved() || b.isRemoved() || a.isDeadOrDying() || b.isDeadOrDying()) return;
        if (RelicboundMod.CONFIG != null && !RelicboundMod.CONFIG.duelItemBettingEnabled) {
            a.sendSystemMessage(Component.literal("[Duel] Item betting is disabled on this server.")
                    .withStyle(ChatFormatting.RED));
            b.sendSystemMessage(Component.literal("[Duel] Item betting is disabled on this server.")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        if (RelicboundMod.TOURNAMENTS.isParticipant(a.getUUID())
                || RelicboundMod.TOURNAMENTS.isParticipant(b.getUUID())) {
            a.sendSystemMessage(Component.literal(
                    "[Duel] Finish the tournament before betting.").withStyle(ChatFormatting.RED));
            return;
        }
        if (!manager.meetsWagerRequirement(a.getUUID())
                || !manager.meetsWagerRequirement(b.getUUID())) {
            String msg = "[Duel] Both players need at least " + DuelManager.WAGER_MIN_MATCHES
                    + " completed duels before item betting is enabled.";
            a.sendSystemMessage(Component.literal(msg).withStyle(ChatFormatting.RED));
            b.sendSystemMessage(Component.literal(msg).withStyle(ChatFormatting.RED));
            return;
        }
        String aDeny = com.relicbound.util.SessionLock.canEnterExclusiveSession(
                a, false, "a wager session");
        if (aDeny != null) {
            a.sendSystemMessage(Component.literal("[Duel] " + aDeny).withStyle(ChatFormatting.RED));
            return;
        }
        String bDeny = com.relicbound.util.SessionLock.canEnterExclusiveSession(
                b, false, "a wager session");
        if (bDeny != null) {
            b.sendSystemMessage(Component.literal("[Duel] " + bDeny).withStyle(ChatFormatting.RED));
            a.sendSystemMessage(Component.literal("[Duel] " + bDeny).withStyle(ChatFormatting.RED));
            return;
        }
        if (BETTING_BY_PLAYER.containsKey(a.getUUID()) || BETTING_BY_PLAYER.containsKey(b.getUUID())) {
            a.sendSystemMessage(Component.literal("[Duel] One of you is already in a betting session.")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        BettingSession session = new BettingSession(manager, a, b, kitId, arenaId, bo3);
        BETTING_BY_ID.put(session.id, session);
        BETTING_BY_PLAYER.put(a.getUUID(), session);
        BETTING_BY_PLAYER.put(b.getUUID(), session);
        session.refreshButtons();
        session.openMenus();
        if (session.menus.size() < 2) {
            session.cancelAndRefund("could not open both menus");
        }
    }

    public void cancelBetting(MinecraftServer server, ServerPlayer player) {
        BettingSession session = BETTING_BY_PLAYER.get(player.getUUID());
        if (session != null) session.cancelAndRefund("disconnect");
    }

    /** Called from the server tick. */
    public void tick(MinecraftServer server) {
        long now = server.getTickCount();
        for (BettingSession session : new ArrayList<>(BETTING_BY_ID.values())) {
            if (session.started) continue;
            if (session.readyA && session.readyB && !session.locked) {
                session.locked = true;
                session.lockTick = now + 60;
                session.refreshButtons();
                session.broadcast(Component.literal("Both players ready — locking in 3...")
                        .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
                session.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 1.0f, 1.2f);
            }
            if (session.locked && now >= session.lockTick) {
                session.startMatch();
            } else if (now % 10 == 0) {
                session.refreshButtons();
                session.syncMenus();
            }
        }
    }

    /** Cancels every session a player is part of (disconnect / shutdown). */
    public void cancelAllFor(UUID playerId) {
        BettingSession session = BETTING_BY_PLAYER.get(playerId);
        if (session != null) session.cancelAndRefund("disconnect");
    }

    /** Forgets stale sessions from a previous integrated-server run. */
    public void clearSessions() {
        clearSessions(null);
    }

    public void clearSessions(MinecraftServer server) {
        for (BettingSession session : new ArrayList<>(BETTING_BY_ID.values())) {
            try {
                session.cancelAndRefund("server restart");
            } catch (RuntimeException e) {
                RelicboundMod.LOGGER.warn("[Duel] Failed to cancel stale betting session: {}",
                        e.getMessage());
            }
        }
        drafts.clear();
        BETTING_BY_PLAYER.clear();
        BETTING_BY_ID.clear();
        // Convert any orphaned staged wagers back to pending payouts even when
        // clearSessions() is called without a server handle.
        manager.vault.recoverStagedWagers(server);
    }

    /** Called from DuelManager.onPlayerDisconnect. */
    public void onPlayerDisconnect(UUID playerId) {
        if (playerId == null) return;
        drafts.remove(playerId);
        BettingSession session = BETTING_BY_PLAYER.get(playerId);
        if (session != null) session.cancelAndRefund("disconnect");
    }

    public boolean hasActiveBetting() {
        return !BETTING_BY_ID.isEmpty();
    }

    /** Refunds every open betting GUI; used on server shutdown. */
    public void cancelAllSessions() {
        for (BettingSession session : new ArrayList<>(BETTING_BY_ID.values())) {
            session.cancelAndRefund("shutdown");
        }
        drafts.clear();
        BETTING_BY_PLAYER.clear();
        BETTING_BY_ID.clear();
    }

    public static final class BettingSession {
        private static final int[] CENTER = {4, 13, 22, 31};
        private static final int READY_A = 45;
        private static final int CANCEL = 49;
        private static final int READY_B = 53;

        final UUID id = UUID.randomUUID();
        final DuelManager manager;
        final MinecraftServer server;
        final ServerPlayer a;
        final ServerPlayer b;
        final String kitId;
        final String arenaId;
        final boolean bo3;
        final SimpleContainer container = new SimpleContainer(SIZE);
        final Map<UUID, DuelMenu> menus = new LinkedHashMap<>();
        boolean readyA;
        boolean readyB;
        boolean locked;
        boolean started;
        boolean refunded;
        long lockTick;

        BettingSession(DuelManager manager, ServerPlayer a, ServerPlayer b,
                       String kitId, String arenaId, boolean bo3) {
            this.manager = manager;
            this.server = a.level().getServer();
            this.a = a;
            this.b = b;
            this.kitId = kitId;
            this.arenaId = arenaId;
            this.bo3 = bo3;
        }

        void openMenus() {
            openFor(a, "Wager — " + a.getName().getString());
            openFor(b, "Wager — " + b.getName().getString());
        }

        private void openFor(ServerPlayer player, String titleText) {
            Component title = Component.literal(titleText);
            player.openMenu(new SimpleMenuProvider((id, inv, p) ->
                    new DuelMenu(id, inv, title, container, Map.of(), null, this), title));
            if (player.containerMenu instanceof DuelMenu menu) {
                menus.put(player.getUUID(), menu);
            }
        }

        void handleClick(DuelMenu menu, int slotId, int button, ContainerInput input, Player raw) {
            if (!(raw instanceof ServerPlayer player)) return;
            // Check locked/started BEFORE touching either side of the menu,
            // including bottom-inventory clicks, so a lock-in cannot be raced.
            if (locked || started) {
                menu.resyncIfOpen(player);
                return;
            }
            if (input == ContainerInput.PICKUP_ALL
                    || input == ContainerInput.CLONE
                    || input == ContainerInput.QUICK_CRAFT) {
                // Rejected on both the wager grid and the bottom inventory.
                menu.resyncIfOpen(player);
                return;
            }
            if (slotId < 0 || slotId >= SIZE) {
                if (slotId >= SIZE) {
                    menu.defaultClick(slotId, button, input, player);
                    resetReady();
                    refreshButtons();
                    syncMenus();
                } else {
                    // Outside click: cancel the implicit throw and resync.
                    menu.resyncIfOpen(player);
                }
                return;
            }
            int owner = wagerOwner(slotId);
            if (owner >= 0) {
                if (!ownsHalf(player, owner)) {
                    menu.resyncIfOpen(player);
                    return;
                }
                // PICKUP_ALL scans the whole container and would let a player
                // pull matching stacks out of the opponent's half. CLONE is a
                // creative-mode dupe vector and THROW can lose a wager item.
                if (input == ContainerInput.PICKUP_ALL
                        || input == ContainerInput.CLONE
                        || input == ContainerInput.THROW) {
                    menu.resyncIfOpen(player);
                    return;
                }
                if (isBanned(player.containerMenu.getCarried())) {
                    menu.resyncIfOpen(player);
                    return;
                }
                if (input == ContainerInput.SWAP) {
                    // Number-key / offhand swap: inspect the exact inventory
                    // slot being swapped in, not just hotbar 0..8.
                    int source = button;
                    if (source >= 0 && source < player.getInventory().getContainerSize()
                            && isBanned(player.getInventory().getItem(source))) {
                        menu.resyncIfOpen(player);
                        return;
                    }
                }
                menu.defaultClick(slotId, button, input, player);
                resetReady();
                persistStagedWager();
                refreshButtons();
                syncMenus();
                return;
            }
            if ((slotId == READY_A && isA(player)) || (slotId == READY_B && isB(player))) {
                if (!player.containerMenu.getCarried().isEmpty()) {
                    player.sendSystemMessage(Component.literal(
                            "[Duel] Place the item in your wager slots before readying.")
                            .withStyle(ChatFormatting.RED), true);
                    menu.resyncIfOpen(player);
                    return;
                }
            }
            if (slotId == READY_A && isA(player)) {
                readyA = !readyA;
                refreshButtons();
                syncMenus();
                return;
            }
            if (slotId == READY_B && isB(player)) {
                readyB = !readyB;
                refreshButtons();
                syncMenus();
                return;
            }
            if (slotId == CANCEL) {
                // Correct the client's predicted icon pickup before the close
                // packet ends this menu.
                menu.resyncIfOpen(player);
                cancelAndRefund("cancelled");
                return;
            }
            // Center divider / info / countdown glass is inert. A click still
            // needs a full resync so it cannot leave a ghost stack behind.
            menu.resyncIfOpen(player);
        }

        ItemStack quickMove(DuelMenu menu, Player raw, int index) {
            if (!(raw instanceof ServerPlayer player)) return ItemStack.EMPTY;
            if (locked || started) return ItemStack.EMPTY;
            if (index < SIZE) {
                int owner = wagerOwner(index);
                if (owner >= 0 && ownsHalf(player, owner)) {
                    ItemStack stack = menu.getSlot(index).getItem();
                    if (stack.isEmpty()) return ItemStack.EMPTY;
                    ItemStack copy = stack.copy();
                    if (menu.moveToPlayer(copy)) {
                        menu.getSlot(index).set(copy.isEmpty() ? ItemStack.EMPTY : copy);
                        resetReady();
                        persistStagedWager();
                        refreshButtons();
                        syncMenus();
                        return ItemStack.EMPTY;
                    }
                }
                return ItemStack.EMPTY;
            }
            int owner = isA(player) ? 0 : isB(player) ? 1 : -1;
            if (owner < 0) return ItemStack.EMPTY;
            ItemStack stack = menu.getSlot(index).getItem();
            if (stack.isEmpty() || isBanned(stack)) return ItemStack.EMPTY;
            ItemStack remaining = stack.copy();
            for (int target : slotsFor(owner)) {
                if (remaining.isEmpty()) break;
                ItemStack existing = container.getItem(target);
                if (existing.isEmpty()) {
                    container.setItem(target, remaining.copy());
                    remaining = ItemStack.EMPTY;
                } else if (ItemStack.isSameItemSameComponents(existing, remaining)
                        && existing.getCount() < existing.getMaxStackSize()) {
                    int room = existing.getMaxStackSize() - existing.getCount();
                    int moved = Math.min(room, remaining.getCount());
                    existing.grow(moved);
                    remaining.shrink(moved);
                    container.setItem(target, existing);
                }
            }
            if (remaining.isEmpty()) {
                menu.getSlot(index).set(ItemStack.EMPTY);
            } else {
                menu.getSlot(index).set(remaining);
            }
            resetReady();
            persistStagedWager();
            refreshButtons();
            syncMenus();
            return ItemStack.EMPTY;
        }

        private void persistStagedWager() {
            manager.vault.saveStagedWager(server, id.toString(), a.getUUID(), collect(0),
                    b.getUUID(), collect(1));
        }

        void onMenuClosed(Player raw, DuelMenu menu) {
            if (!(raw instanceof ServerPlayer player)) return;
            menus.remove(player.getUUID(), menu);
            if (!started && !refunded) {
                cancelAndRefund("closed");
            }
        }

        void resetReady() {
            readyA = false;
            readyB = false;
        }

        boolean isA(ServerPlayer player) {
            return player.getUUID().equals(a.getUUID());
        }

        boolean isB(ServerPlayer player) {
            return player.getUUID().equals(b.getUUID());
        }

        boolean ownsHalf(ServerPlayer player, int owner) {
            return owner == 0 ? isA(player) : isB(player);
        }

        static int wagerOwner(int slot) {
            int row = slot / 9;
            int col = slot % 9;
            if (row < 0 || row > 3) return -1;
            if (col <= 3) return 0;
            if (col >= 5) return 1;
            return -1;
        }

        static List<Integer> slotsFor(int owner) {
            List<Integer> out = new ArrayList<>(16);
            for (int row = 0; row < 4; row++) {
                for (int col = owner == 0 ? 0 : 5; col < (owner == 0 ? 4 : 9); col++) {
                    out.add(row * 9 + col);
                }
            }
            return out;
        }

        private static boolean isBanned(ItemStack stack) {
            if (stack == null || stack.isEmpty()) return false;
            Identifier id = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (id == null) return false;
            String path = id.getPath();
            return "travelersbackpack".equals(id.getNamespace())
                    || path.contains("backpack")
                    || path.contains("shulker")
                    || path.contains("bundle")
                    || path.contains("ender_chest");
        }

        void refreshButtons() {
            int aItems = countItems(0);
            int bItems = countItems(1);
            container.setItem(CENTER[0], item(Items.STAINED_GLASS_PANE.gray(), " ", ChatFormatting.DARK_GRAY));
            container.setItem(CENTER[1], item(readyA ? Items.WOOL.lime() : Items.WOOL.red(),
                    "A: " + (readyA ? "READY" : "NOT READY"),
                    readyA ? ChatFormatting.GREEN : ChatFormatting.RED));
            container.setItem(CENTER[2], item(Items.BOOK, "Winner Takes All!",
                    ChatFormatting.GOLD,
                    "Kit: " + kitId,
                    "Arena: " + (arenaId == null ? "Any" : arenaId),
                    "Rounds: " + (bo3 ? "Bo3" : "Bo1"),
                    "A items: " + aItems + " | B items: " + bItems));
            container.setItem(CENTER[3], item(readyB ? Items.WOOL.lime() : Items.WOOL.red(),
                    "B: " + (readyB ? "READY" : "NOT READY"),
                    readyB ? ChatFormatting.GREEN : ChatFormatting.RED));

            long now = server.getTickCount();
            int seconds = locked ? Math.max(0, (int) Math.ceil((lockTick - now) / 20.0)) : 0;
            ItemStack countdown = item(locked ? Items.STAINED_GLASS_PANE.yellow()
                            : Items.STAINED_GLASS_PANE.gray(),
                    locked ? "Locking in " + seconds + "..." : "Both players must ready up",
                    locked ? ChatFormatting.YELLOW : ChatFormatting.GRAY);
            for (int slot = 45; slot <= 53; slot++) {
                if (slot == READY_A || slot == READY_B || slot == CANCEL) continue;
                container.setItem(slot, countdown.copy());
            }
            container.setItem(READY_A, item(readyA ? Items.CONCRETE.lime() : Items.CONCRETE.white(),
                    "Player A: " + (readyA ? "Ready" : "Click to Ready"),
                    readyA ? ChatFormatting.GREEN : ChatFormatting.WHITE));
            container.setItem(READY_B, item(readyB ? Items.CONCRETE.lime() : Items.CONCRETE.white(),
                    "Player B: " + (readyB ? "Ready" : "Click to Ready"),
                    readyB ? ChatFormatting.GREEN : ChatFormatting.WHITE));
            container.setItem(CANCEL, item(Items.BARRIER, "Cancel & Refund", ChatFormatting.RED,
                    "Returns every item to its owner."));
        }

        private int countItems(int owner) {
            int count = 0;
            for (int slot : slotsFor(owner)) {
                count += container.getItem(slot).getCount();
            }
            return count;
        }

        void syncMenus() {
            for (DuelMenu menu : new ArrayList<>(menus.values())) {
                menu.sync();
            }
        }

        void broadcast(Component component) {
            a.sendSystemMessage(component);
            b.sendSystemMessage(component);
        }

        void playSound(net.minecraft.sounds.SoundEvent sound, float volume, float pitch) {
            a.level().playSound(null, a.blockPosition(), sound, SoundSource.PLAYERS, volume, pitch);
            b.level().playSound(null, b.blockPosition(), sound, SoundSource.PLAYERS, volume, pitch);
        }

        void cancelAndRefund(String reason) {
            if (refunded || started) return;
            refunded = true;
            started = true;
            returnCursorItems();
            refundWagerItems();
            manager.vault.clearStagedWager(server, id.toString());
            closeMenus();
            removeSession();
            broadcast(Component.literal("[Duel] Betting session " + reason
                    + " — all wager items were returned.").withStyle(ChatFormatting.YELLOW));
        }

        private void returnCursorItems() {
            for (ServerPlayer player : List.of(a, b)) {
                if (!(player.containerMenu instanceof DuelMenu)) continue;
                ItemStack carried = player.containerMenu.getCarried();
                if (carried.isEmpty()) continue;
                player.containerMenu.setCarried(ItemStack.EMPTY);
                if (!player.getInventory().add(carried.copy())) {
                    player.drop(carried.copy(), false);
                }
            }
        }

        private void refundWagerItems() {
            for (int owner = 0; owner < 2; owner++) {
                ServerPlayer player = owner == 0 ? a : b;
                for (int slot : slotsFor(owner)) {
                    ItemStack stack = container.getItem(slot);
                    if (stack.isEmpty()) continue;
                    ItemStack copy = stack.copy();
                    container.setItem(slot, ItemStack.EMPTY);
                    if (!player.getInventory().add(copy)) {
                        player.drop(copy, false);
                    }
                }
            }
            container.clearContent();
        }

        private List<ItemStack> collect(int owner) {
            List<ItemStack> out = new ArrayList<>();
            for (int slot : slotsFor(owner)) {
                ItemStack stack = container.getItem(slot);
                if (!stack.isEmpty()) out.add(stack.copy());
            }
            return out;
        }

        void startMatch() {
            if (started) return;
            started = true;
            List<ItemStack> itemsA = collect(0);
            List<ItemStack> itemsB = collect(1);
            container.clearContent();
            String matchId = UUID.randomUUID().toString();
            boolean escrowed = false;
            try {
                // Atomically promote the persisted staging record to a real
                // match escrow so a crash cannot both refund and pay out.
                escrowed = manager.vault.escrowStagedWager(server, id.toString(), matchId,
                        a.getUUID(), itemsA, b.getUUID(), itemsB);
            } catch (RuntimeException e) {
                RelicboundMod.LOGGER.warn("[Duel] Wager escrow failed: {}", e.getMessage());
            }
            closeMenus();
            removeSession();
            if (!escrowed) {
                manager.vault.clearStagedWager(server, id.toString());
                refundItems(itemsA, itemsB);
                a.sendSystemMessage(Component.literal("[Duel] Wager escrow failed; items returned.")
                        .withStyle(ChatFormatting.RED));
                b.sendSystemMessage(Component.literal("[Duel] Wager escrow failed; items returned.")
                        .withStyle(ChatFormatting.RED));
                return;
            }
            DuelMatch match = null;
            try {
                match = manager.beginWagerMatch(server, matchId, kitId, arenaId, bo3, a, b);
            } catch (RuntimeException e) {
                RelicboundMod.LOGGER.error("[Duel] Failed to start wager match", e);
            }
            if (match == null) {
                manager.vault.refundWager(server, matchId);
                a.sendSystemMessage(Component.literal("[Duel] No arena available; wagers refunded.")
                        .withStyle(ChatFormatting.RED));
                b.sendSystemMessage(Component.literal("[Duel] No arena available; wagers refunded.")
                        .withStyle(ChatFormatting.RED));
            }
        }

        private void refundItems(List<ItemStack> itemsA, List<ItemStack> itemsB) {
            for (ItemStack stack : itemsA) {
                if (!a.getInventory().add(stack.copy())) a.drop(stack.copy(), false);
            }
            for (ItemStack stack : itemsB) {
                if (!b.getInventory().add(stack.copy())) b.drop(stack.copy(), false);
            }
        }

        private void closeMenus() {
            for (Map.Entry<UUID, DuelMenu> entry : new ArrayList<>(menus.entrySet())) {
                ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
                if (player != null && player.containerMenu == entry.getValue()) {
                    player.closeContainer();
                }
            }
            menus.clear();
        }

        private void removeSession() {
            BETTING_BY_PLAYER.remove(a.getUUID(), this);
            BETTING_BY_PLAYER.remove(b.getUUID(), this);
            BETTING_BY_ID.remove(id, this);
        }
    }

    // ==================================================================
    // Helpers
    // ==================================================================

    public static ItemStack item(Item item, String name, ChatFormatting color, String... lore) {
        ItemStack stack = new ItemStack(item);
        stack.set(DataComponents.CUSTOM_NAME,
                Component.literal(name).withStyle(color));
        if (lore.length > 0) {
            List<Component> lines = new ArrayList<>(lore.length);
            for (String line : lore) {
                lines.add(Component.literal(line).withStyle(ChatFormatting.GRAY));
            }
            stack.set(DataComponents.LORE, new ItemLore(lines));
        }
        return stack;
    }

    public static ItemStack item(ItemsLike like, String name, ChatFormatting color, String... lore) {
        return item(like.item(), name, color, lore);
    }

    public static Item iconFor(String kitId) {
        return iconForStatic(kitId);
    }

    private static Item iconForKit(DuelKit kit) {
        if (kit != null && kit.iconItemId != null && !kit.iconItemId.isBlank()) {
            Identifier id = Identifier.tryParse(kit.iconItemId);
            if (id != null) {
                Item item = BuiltInRegistries.ITEM.getValue(id);
                if (item != null) return item;
            }
        }
        return iconForStatic(kit == null ? null : kit.id);
    }

    private static Item iconForStatic(String kitId) {
        if (kitId == null || kitId.isBlank()) return Items.PAPER;
        if (DuelKitRegistry.OWN_INVENTORY_ID.equals(kitId)) return Items.CHEST;
        String path = kitId.contains(":") ? kitId : "relicbound:" + kitId;
        Identifier id = Identifier.tryParse(path);
        if (id == null) return Items.PAPER;
        Item item = BuiltInRegistries.ITEM.getValue(id);
        if (item != null) return item;
        // Kit ids are logical, not item ids: fall back to a recognizable icon.
        return switch (kitId.toLowerCase(java.util.Locale.ROOT)) {
            case "sword" -> Items.DIAMOND_SWORD;
            case "nethpot" -> Items.SPLASH_POTION;
            case "axe" -> Items.DIAMOND_AXE;
            case "uhc" -> Items.GOLDEN_APPLE;
            case "mace" -> Items.MACE;
            case "crystal" -> Items.END_CRYSTAL;
            case "sumo" -> Items.LEATHER_BOOTS;
            case "relics" -> Items.NETHER_STAR;
            default -> Items.PAPER;
        };
    }

    /** Small adapter so callers can pass an {@link ItemStack}-producing icon. */
    public interface ItemsLike {
        Item item();
    }
}
