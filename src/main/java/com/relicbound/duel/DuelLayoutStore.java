package com.relicbound.duel;

import com.relicbound.RelicboundMod;
import com.relicbound.util.JsonSaveQueue;
import com.relicbound.util.RelicUidIdentity;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.lang.reflect.Array;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * Per-player, per-kit inventory arrangements.
 *
 * <p>A layout is a 41-entry permutation: {@code perm[editedSlot] = baseSlot}.
 * Players may rearrange, but not add, remove or duplicate items. Layouts are
 * stored in {@code world/data/relicbound_duel_layouts.json} through the debounced
 * {@link JsonSaveQueue}, which writes via a temp file + atomic move.</p>
 */
public class DuelLayoutStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String FILE_NAME = "relicbound_duel_layouts.json";
    private static final TypeToken<Map<UUID, Map<String, int[]>>> DATA_TYPE =
            new TypeToken<>() {
            };

    private final Map<UUID, Map<String, int[]>> layouts = new LinkedHashMap<>();

    // ------------------------------------------------------------------
    // Persistence
    // ------------------------------------------------------------------

    public synchronized void load(MinecraftServer server) {
        layouts.clear();
        Path file = path(server);
        if (!Files.exists(file)) return;
        try {
            String json = Files.readString(file);
            Map<UUID, Map<String, int[]>> loaded = GSON.fromJson(json, DATA_TYPE.getType());
            if (loaded == null) return;
            for (Map.Entry<UUID, Map<String, int[]>> entry : loaded.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                Map<String, int[]> kits = new LinkedHashMap<>();
                for (Map.Entry<String, int[]> kit : entry.getValue().entrySet()) {
                    String kitId = DuelKit.normalizeId(kit.getKey());
                    if (!kitId.isBlank() && isValidPermutation(kit.getValue())) {
                        kits.put(kitId, kit.getValue().clone());
                    }
                }
                if (!kits.isEmpty()) layouts.put(entry.getKey(), kits);
            }
        } catch (Exception e) {
            RelicboundMod.LOGGER.error("[Duel] Failed to read duel layouts from {}", file, e);
            backupCorrupt(file);
        }
    }

    public synchronized void save(MinecraftServer server) {
        JsonSaveQueue.schedule(path(server), GSON.toJson(layouts));
    }

    /** Synchronous flush for server shutdown. */
    public synchronized void saveNow(MinecraftServer server) {
        JsonSaveQueue.writeNow(path(server), GSON.toJson(layouts));
    }

    public synchronized int[] getLayout(UUID playerId, String kitId) {
        if (playerId == null) return null;
        Map<String, int[]> kits = layouts.get(playerId);
        if (kits == null) return null;
        int[] layout = kits.get(DuelKit.normalizeId(kitId));
        return layout == null ? null : layout.clone();
    }

    public synchronized void saveLayout(MinecraftServer server, UUID playerId, String kitId,
                                        int[] perm) {
        if (playerId == null || !isValidPermutation(perm)) return;
        String normalized = DuelKit.normalizeId(kitId);
        if (normalized.isBlank()) return;
        layouts.computeIfAbsent(playerId, ignored -> new LinkedHashMap<>())
                .put(normalized, perm.clone());
        if (!JsonSaveQueue.writeNowChecked(path(server), GSON.toJson(layouts))) {
            RelicboundMod.LOGGER.error("[Duel] Could not write duel layout for {} kit {}",
                    playerId, normalized);
        }
    }

    public synchronized void resetLayout(MinecraftServer server, UUID playerId, String kitId) {
        if (playerId == null) return;
        Map<String, int[]> kits = layouts.get(playerId);
        if (kits == null) return;
        if (kits.remove(DuelKit.normalizeId(kitId)) != null) {
            if (kits.isEmpty()) layouts.remove(playerId);
            save(server);
        }
    }

    private static Path path(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(FILE_NAME);
    }

    private static void backupCorrupt(Path file) {
        try {
            if (!Files.exists(file)) return;
            Files.copy(file, file.resolveSibling(file.getFileName() + ".bak"),
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            RelicboundMod.LOGGER.warn("[Duel] Could not back up unreadable layout file {}", file, e);
        }
    }

    // ------------------------------------------------------------------
    // Pure permutation helpers
    // ------------------------------------------------------------------

    /** True when {@code perm} is exactly a bijection over {@code 0..40}. */
    public static boolean isValidPermutation(int[] perm) {
        if (perm == null || perm.length != DuelKit.SLOT_COUNT) return false;
        boolean[] seen = new boolean[DuelKit.SLOT_COUNT];
        for (int value : perm) {
            if (value < 0 || value >= DuelKit.SLOT_COUNT || seen[value]) return false;
            seen[value] = true;
        }
        return true;
    }

    /**
     * Reorders {@code base41} with {@code perm}. Missing/invalid permutations
     * fall back to a straight copy, and every returned slot is a fresh stack.
     */
    public static ItemStack[] applyPermutation(ItemStack[] base41, int[] perm) {
        ItemStack[] base = base41 == null ? new ItemStack[DuelKit.SLOT_COUNT] : base41;
        return applyPermutation(base, perm, ItemStack.EMPTY, ItemStack::copy);
    }

    /**
     * Derives the permutation that turns {@code base41} into {@code edited41}.
     *
     * <p>Every non-empty edited slot must match an unused base slot by item,
     * components and count. If any item was added, removed, duplicated or
     * modified the result is {@code null}. Empty edited slots receive the
     * remaining (necessarily empty) base slots.</p>
     */
    public static int[] computePermutationFromEdited(ItemStack[] base41, ItemStack[] edited41) {
        return computePermutation(base41, edited41,
                stack -> stack == null || stack.isEmpty(),
                (base, edited) -> RelicUidIdentity.sameStackIgnoringUid(base, edited));
    }

    /** Generic slot matching core, also used by unit tests without an item registry. */
    static <T> int[] computePermutation(T[] base41, T[] edited41,
                                        Predicate<T> isEmpty,
                                        BiPredicate<T, T> sameItem) {
        if (base41 == null || edited41 == null
                || base41.length != DuelKit.SLOT_COUNT
                || edited41.length != DuelKit.SLOT_COUNT) {
            return null;
        }

        int[] perm = new int[DuelKit.SLOT_COUNT];
        Arrays.fill(perm, -1);
        boolean[] used = new boolean[DuelKit.SLOT_COUNT];
        int baseNonEmpty = 0;
        for (T stack : base41) {
            if (!isEmpty.test(stack)) baseNonEmpty++;
        }

        int matched = 0;
        for (int editedSlot = 0; editedSlot < DuelKit.SLOT_COUNT; editedSlot++) {
            T edited = edited41[editedSlot];
            if (isEmpty.test(edited)) continue;
            int found = -1;
            for (int baseSlot = 0; baseSlot < DuelKit.SLOT_COUNT; baseSlot++) {
                if (!used[baseSlot] && !isEmpty.test(base41[baseSlot])
                        && sameItem.test(base41[baseSlot], edited)) {
                    found = baseSlot;
                    break;
                }
            }
            if (found < 0) return null;
            used[found] = true;
            perm[editedSlot] = found;
            matched++;
        }
        if (matched != baseNonEmpty) return null;

        int cursor = 0;
        for (int editedSlot = 0; editedSlot < DuelKit.SLOT_COUNT; editedSlot++) {
            if (perm[editedSlot] >= 0) continue;
            while (cursor < DuelKit.SLOT_COUNT && used[cursor]) cursor++;
            if (cursor >= DuelKit.SLOT_COUNT) return null;
            perm[editedSlot] = cursor;
            used[cursor] = true;
        }
        return isValidPermutation(perm) ? perm : null;
    }

    /** Generic array reorder used by tests; production uses the ItemStack overload. */
    static <T> T[] applyPermutation(T[] base41, int[] perm, T empty, UnaryOperator<T> copier) {
        boolean valid = isValidPermutation(perm);
        int size = DuelKit.SLOT_COUNT;
        @SuppressWarnings("unchecked")
        T[] result = base41 == null
                ? (T[]) new Object[size]
                : (T[]) Array.newInstance(base41.getClass().getComponentType(), size);
        for (int slot = 0; slot < size; slot++) {
            int source = valid ? perm[slot] : slot;
            T value = base41 != null && source >= 0 && source < base41.length
                    ? base41[source] : null;
            result[slot] = value == null ? empty : copier.apply(value);
        }
        return result;
    }

    /** Read-only copy of every stored layout, mainly for diagnostics and tests. */
    public synchronized Map<UUID, Map<String, int[]>> snapshot() {
        Map<UUID, Map<String, int[]>> copy = new HashMap<>();
        for (Map.Entry<UUID, Map<String, int[]>> entry : layouts.entrySet()) {
            Map<String, int[]> kits = new LinkedHashMap<>();
            for (Map.Entry<String, int[]> kit : entry.getValue().entrySet()) {
                kits.put(kit.getKey(), kit.getValue().clone());
            }
            copy.put(entry.getKey(), kits);
        }
        return copy;
    }
}
