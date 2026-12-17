package com.relicbound.util;
import com.relicbound.RelicboundMod;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.component.DataComponentGetter;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Reflection-only access to Traveler's Backpack inventories.
 *
 * <p>Backpack contents live in three custom {@link ItemContainerContents}
 * components, in the worn attachment, and in placed backpack block entities.
 * Vanilla component scans cannot see the custom components, so this bridge
 * binds them by name. It is inert when Traveler's Backpack is absent.</p>
 *
 * <p>Placed backpacks are searched in the loaded chunks around each online
 * player (not every loaded chunk in the world) to keep the once-per-second
 * anti-dupe sweep cheap. Backpacks in unloaded chunks remain unscanned until
 * a player comes near them.</p>
 */
public final class BackpackSupport {
    public static final int KEEP = 0;
    public static final int REMOVE = 1;
    public static final int CHANGED = 2;

    private static final int SCAN_RADIUS_CHUNKS = 2;

    @FunctionalInterface
    public interface ItemVisitor {
        /** Return {@link #REMOVE} and/or {@link #CHANGED} for this stack. */
        int visit(ItemStack stack);
    }

    public record ComponentSlot(DataComponentType<ItemContainerContents> type, List<ItemStack> items) {
    }

    /**
     * Read-only view of one backpack component. We keep the component's
     * {@link ItemStackTemplate}s instead of materializing/copying ItemStacks so
     * hot read-only scans are allocation-light.
     */
    public record ComponentTemplateSlot(DataComponentType<ItemContainerContents> type,
                                        Iterable<ItemStackTemplate> items) {
    }

    private static volatile boolean bindAttempted = false;
    private static volatile boolean bound = false;
    private static volatile String bindError = "";

    private static DataComponentType<ItemContainerContents> backpackContainer;
    private static DataComponentType<ItemContainerContents> upgradesContainer;
    private static DataComponentType<ItemContainerContents> toolsContainer;

    private static Method getBackpackWrapper;
    private static Method getPlacedWrapper;
    private static Method getStorage;
    private static Method getTools;
    private static Method getUpgrades;
    private static Method getBackpackStack;
    private static Method synchronise;
    private static Method getSlots;
    private static Method getStackInSlot;
    private static Method setStackInSlot;
    private static Field saveHandler;
    private static Class<?> placedBackpackClass;

    private BackpackSupport() {
    }

    public static boolean isAvailable() {
        return FabricLoader.getInstance().isModLoaded("travelersbackpack") && bind();
    }

    /** True when the stack carries at least one Traveler's Backpack component. */
    private static boolean isBackpackStack(ItemStack stack) {
        return stack != null && !stack.isEmpty() && isBackpackHolder(stack);
    }

    private static boolean isBackpackHolder(DataComponentGetter holder) {
        return (backpackContainer != null && holder.get(backpackContainer) != null)
                || (upgradesContainer != null && holder.get(upgradesContainer) != null)
                || (toolsContainer != null && holder.get(toolsContainer) != null);
    }

    /** Reads the three backpack content components from a backpack ItemStack. */
    public static List<ComponentSlot> read(ItemStack stack) {
        if (!isAvailable() || !isBackpackStack(stack)) return List.of();
        List<ComponentSlot> slots = new ArrayList<>(3);
        addComponent(stack, backpackContainer, slots);
        addComponent(stack, upgradesContainer, slots);
        addComponent(stack, toolsContainer, slots);
        return slots;
    }

    /**
     * Read-only variant of {@link #read(ItemStack)} that exposes the component
     * templates directly instead of copying every stored ItemStack.
     */
    public static List<ComponentTemplateSlot> readNonCopy(ItemStack stack) {
        return readNonCopy((ItemInstance) stack);
    }

    public static List<ComponentTemplateSlot> readNonCopy(ItemInstance instance) {
        if (!isAvailable() || instance == null || instance.count() <= 0
                || !isBackpackHolder(instance)) {
            return List.of();
        }
        List<ComponentTemplateSlot> slots = new ArrayList<>(3);
        addComponentNonCopy(instance, backpackContainer, slots);
        addComponentNonCopy(instance, upgradesContainer, slots);
        addComponentNonCopy(instance, toolsContainer, slots);
        return slots;
    }

    private static void addComponent(ItemStack stack, DataComponentType<ItemContainerContents> type,
                                     List<ComponentSlot> out) {
        if (type == null) return;
        ItemContainerContents contents = stack.get(type);
        if (contents == null) return;
        // allItemsCopyStream keeps empty slots so a scan that removes one relic
        // cannot shift every later storage/tool/upgrade slot.
        List<ItemStack> items = new ArrayList<>(contents.allItemsCopyStream().toList());
        out.add(new ComponentSlot(type, items));
    }

    private static void addComponentNonCopy(DataComponentGetter holder,
                                            DataComponentType<ItemContainerContents> type,
                                            List<ComponentTemplateSlot> out) {
        if (type == null) return;
        ItemContainerContents contents = holder.get(type);
        if (contents == null) return;
        out.add(new ComponentTemplateSlot(type, contents.nonEmptyItems()));
    }

    public static void write(ItemStack stack, ComponentSlot slot, List<ItemStack> kept) {
        if (stack == null || slot == null) return;
        stack.set(slot.type(), ItemContainerContents.fromItems(kept));
    }

    /**
     * Exact slot-preserving contents of a worn backpack. Unlike
     * {@link #read(ItemStack)} this keeps empty slots, so restoring cannot
     * shift upgrades/tools into different slots.
     */
    public record WornSnapshot(List<ItemStack> storage, List<ItemStack> upgrades, List<ItemStack> tools) {
    }

    /**
     * Flushes live wrapper handler edits into the attachment ItemStack before
     * a snapshot, so an open backpack container cannot leave the snapshot stale.
     */
    public static void flushWorn(Player player) {
        if (!isAvailable() || player == null) return;
        try {
            Object wrapper = getBackpackWrapper.invoke(null, player);
            if (wrapper != null) refreshWorn(player, wrapper);
        } catch (Throwable t) {
            noteBindError(t);
        }
    }

    /** Snapshots the worn backpack (if any) for the tournament vault. */
    public static WornSnapshot snapshotWorn(Player player) {
        if (!isAvailable() || player == null) return null;
        try {
            return snapshotFromStack(wornBackpack(player));
        } catch (Throwable t) {
            noteBindError(t);
            return null;
        }
    }

    private static WornSnapshot snapshotFromStack(ItemStack backpack) throws Exception {
        if (backpack == null || backpack.isEmpty()) return null;
        return new WornSnapshot(readExact(backpack, backpackContainer),
                readExact(backpack, upgradesContainer),
                readExact(backpack, toolsContainer));
    }

    private static List<ItemStack> readExact(ItemStack stack, DataComponentType<ItemContainerContents> type) {
        if (type == null) return new ArrayList<>();
        ItemContainerContents contents = stack.get(type);
        if (contents == null) return new ArrayList<>();
        return new ArrayList<>(contents.allItemsCopyStream().toList());
    }

    /** Empties the worn backpack before a tournament match. */
    public static void clearWorn(Player player) {
        if (!isAvailable() || player == null) return;
        try {
            Object wrapper = getBackpackWrapper.invoke(null, player);
            if (wrapper == null) return;
            writeHandler(getStorage.invoke(wrapper), List.of());
            writeHandler(getUpgrades.invoke(wrapper), List.of());
            writeHandler(getTools.invoke(wrapper), List.of());
            refreshWorn(player, wrapper);
        } catch (Throwable t) {
            noteBindError(t);
        }
    }

    /** Restores previously snapshotted worn-backpack contents. */
    public static void restoreWorn(Player player, WornSnapshot snapshot) {
        if (!isAvailable() || player == null || snapshot == null) return;
        try {
            Object wrapper = getBackpackWrapper.invoke(null, player);
            if (wrapper == null) return;
            writeHandler(getStorage.invoke(wrapper), snapshot.storage());
            writeHandler(getUpgrades.invoke(wrapper), snapshot.upgrades());
            writeHandler(getTools.invoke(wrapper), snapshot.tools());
            refreshWorn(player, wrapper);
        } catch (Throwable t) {
            noteBindError(t);
        }
    }

    /** Restores from an encoded backpack ItemStack (crash vault path). */
    public static void restoreWornFromStack(Player player, ItemStack source) {
        if (!isAvailable() || player == null || source == null || source.isEmpty()) return;
        try {
            restoreWorn(player, snapshotFromStack(source));
        } catch (Throwable t) {
            noteBindError(t);
        }
    }

    private static void writeHandler(Object handler, List<ItemStack> items) throws Exception {
        if (handler == null) return;
        int slots = (int) getSlots.invoke(handler);
        for (int i = 0; i < slots; i++) {
            ItemStack stack = i < items.size() && items.get(i) != null
                    ? items.get(i).copy() : ItemStack.EMPTY;
            setStackInSlot.invoke(handler, i, stack);
        }
    }

    private static void refreshWorn(Player player, Object wrapper) throws Exception {
        if (wrapper == null) return;
        if (saveHandler != null) {
            Object runnable = saveHandler.get(wrapper);
            if (runnable instanceof Runnable r) r.run();
        }
        if (synchronise != null) synchronise.invoke(null, player);
    }

    /** Visits every stored item in the worn backpack (if any). */
    public static void scanWorn(Player player, ItemVisitor visitor) {
        if (!isAvailable() || player == null) return;
        try {
            Object wrapper = getBackpackWrapper.invoke(null, player);
            if (wrapper == null) return;
            if (!scanWrapper(wrapper, visitor)) return;
            if (synchronise != null) synchronise.invoke(null, player);
        } catch (Throwable t) {
            noteBindError(t);
        }
    }

    /** Visits every stored item in placed backpacks in nearby loaded chunks. */
    public static void scanPlacedNear(ServerPlayer player,
                                      Map<ResourceKey<Level>, LongOpenHashSet> scanned,
                                      ItemVisitor visitor) {
        scanPlacedNear(player, scanned, null, visitor);
    }

    /**
     * @param scannedChunks optional per-scan set of already-inspected chunks;
     *                      the anti-dupe ledger is shared across players, so a
     *                      chunk never needs to be walked once per player.
     */
    public static void scanPlacedNear(ServerPlayer player,
                                      Map<ResourceKey<Level>, LongOpenHashSet> scanned,
                                      Map<ResourceKey<Level>, LongOpenHashSet> scannedChunks,
                                      ItemVisitor visitor) {
        if (!isAvailable() || player == null) return;
        if (!(player.level() instanceof ServerLevel level)) return;
        ResourceKey<Level> dimension = level.dimension();
        int centerX = player.chunkPosition().x();
        int centerZ = player.chunkPosition().z();
        for (int dx = -SCAN_RADIUS_CHUNKS; dx <= SCAN_RADIUS_CHUNKS; dx++) {
            for (int dz = -SCAN_RADIUS_CHUNKS; dz <= SCAN_RADIUS_CHUNKS; dz++) {
                int cx = centerX + dx;
                int cz = centerZ + dz;
                if (scannedChunks != null) {
                    LongOpenHashSet seenChunks = scannedChunks.computeIfAbsent(
                            dimension, ignored -> new LongOpenHashSet());
                    if (!seenChunks.add(ChunkPos.pack(cx, cz))) continue;
                }
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                for (BlockEntity blockEntity : chunk.getBlockEntities().values()) {
                    if (!placedBackpackClass.isInstance(blockEntity)) continue;
                    if (scanned != null) {
                        LongOpenHashSet seenBlocks = scanned.computeIfAbsent(
                                dimension, ignored -> new LongOpenHashSet());
                        if (!seenBlocks.add(blockEntity.getBlockPos().asLong())) continue;
                    }
                    try {
                        Object wrapper = getPlacedWrapper.invoke(blockEntity);
                        if (wrapper != null && scanWrapper(wrapper, visitor)) {
                            blockEntity.setChanged();
                        }
                    } catch (Throwable t) {
                        noteBindError(t);
                    }
                }
            }
        }
    }

    /** Scans storage + tool + upgrade handlers. Returns true when anything changed. */
    private static boolean scanWrapper(Object wrapper, ItemVisitor visitor) throws Exception {
        boolean changed = false;
        changed |= scanHandler(getStorage.invoke(wrapper), visitor);
        changed |= scanHandler(getTools.invoke(wrapper), visitor);
        changed |= scanHandler(getUpgrades.invoke(wrapper), visitor);
        if (changed && saveHandler != null) {
            Object runnable = saveHandler.get(wrapper);
            if (runnable instanceof Runnable r) r.run();
        }
        return changed;
    }

    private static boolean scanHandler(Object handler, ItemVisitor visitor) throws Exception {
        if (handler == null) return false;
        boolean changed = false;
        int slots = (int) getSlots.invoke(handler);
        for (int i = 0; i < slots; i++) {
            ItemStack stack = (ItemStack) getStackInSlot.invoke(handler, i);
            if (stack == null || stack.isEmpty()) continue;
            int result = visitor.visit(stack);
            if ((result & REMOVE) != 0) {
                setStackInSlot.invoke(handler, i, ItemStack.EMPTY);
                changed = true;
            } else if ((result & CHANGED) != 0) {
                setStackInSlot.invoke(handler, i, stack);
                changed = true;
            }
        }
        return changed;
    }

    private static boolean bind() {
        if (bindAttempted) return bound;
        synchronized (BackpackSupport.class) {
            if (bindAttempted) return bound;
            bindAttempted = true;
            try {
                backpackContainer = component("BACKPACK_CONTAINER");
                upgradesContainer = component("UPGRADES");
                toolsContainer = component("TOOLS_CONTAINER");

                Class<?> attachment = Class.forName(
                        "com.tiviacz.travelersbackpack.attachment.AttachmentUtils",
                        false, BackpackSupport.class.getClassLoader());
                getBackpackWrapper = attachment.getMethod("getBackpackWrapper", Player.class);
                synchronise = attachment.getMethod("synchronise", Player.class);

                Class<?> wrapperClass = Class.forName(
                        "com.tiviacz.travelersbackpack.inventory.BackpackWrapper",
                        false, BackpackSupport.class.getClassLoader());
                getStorage = wrapperClass.getMethod("getStorage");
                getTools = wrapperClass.getMethod("getTools");
                getUpgrades = wrapperClass.getMethod("getUpgrades");
                getBackpackStack = wrapperClass.getMethod("getBackpackStack");
                saveHandler = wrapperClass.getField("saveHandler");

                Class<?> handlerClass = Class.forName(
                        "com.tiviacz.travelersbackpack.inventory.handler.ItemStackHandler",
                        false, BackpackSupport.class.getClassLoader());
                getSlots = handlerClass.getMethod("getSlots");
                getStackInSlot = handlerClass.getMethod("getStackInSlot", int.class);
                setStackInSlot = handlerClass.getMethod("setStackInSlot", int.class, ItemStack.class);

                placedBackpackClass = Class.forName(
                        "com.tiviacz.travelersbackpack.blockentity.BackpackBlockEntity",
                        false, BackpackSupport.class.getClassLoader());
                getPlacedWrapper = placedBackpackClass.getMethod("getWrapper");
                bound = backpackContainer != null && upgradesContainer != null && toolsContainer != null;
            } catch (Throwable t) {
                bound = false;
                noteBindError(t);
            }
        }
        return bound;
    }

    @SuppressWarnings("unchecked")
    private static DataComponentType<ItemContainerContents> component(String field) throws Exception {
        Class<?> components = Class.forName("com.tiviacz.travelersbackpack.init.ModDataComponents",
                false, BackpackSupport.class.getClassLoader());
        Object value = components.getField(field).get(null);
        return (DataComponentType<ItemContainerContents>) value;
    }

    private static void noteBindError(Throwable t) {
        String message = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
        if (!message.equals(bindError)) {
            bindError = message;
            RelicboundMod.LOGGER.warn("[Backpack] Scan bridge unavailable: {}", message);
        }
    }

    /** The backpack item itself, mainly for diagnostics. */
    public static ItemStack wornBackpack(Player player) {
        if (!isAvailable() || player == null) return ItemStack.EMPTY;
        try {
            Object wrapper = getBackpackWrapper.invoke(null, player);
            return wrapper == null ? ItemStack.EMPTY : (ItemStack) getBackpackStack.invoke(wrapper);
        } catch (Throwable ignored) {
            return ItemStack.EMPTY;
        }
    }

    public static String selfTest() {
        if (!FabricLoader.getInstance().isModLoaded("travelersbackpack")) {
            return "SKIP backpack scan (Traveler's Backpack not installed)";
        }
        if (!bind()) {
            return "FAIL backpack scan (" + (bindError.isBlank() ? "bridge not found" : bindError) + ")";
        }
        return "PASS backpack scan (3 components, worn+placed, placed radius="
                + SCAN_RADIUS_CHUNKS + " chunks)";
    }
}
