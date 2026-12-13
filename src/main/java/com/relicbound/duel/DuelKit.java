package com.relicbound.duel;

import com.google.gson.annotations.SerializedName;

import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * A persisted duel loadout.
 *
 * <p>Slots are always stored in the same 41-slot order as a player inventory:
 * {@code 0..35} main inventory + hotbar, {@code 36..39} armor
 * (boots, leggings, chestplate, helmet), and {@code 40} offhand. Each slot is
 * an encoded {@link com.relicbound.tournament.TournamentVault} item string,
 * which preserves enchantments, potion contents, custom components and Relicbound
 * relics losslessly.</p>
 *
 * <p>The fields are intentionally public and mutable so Gson can round-trip
 * them without a custom adapter. {@link #normalize()} repairs data loaded from
 * an older or hand-edited file.</p>
 */
public class DuelKit {
    public static final int SLOT_COUNT = 41;
    public static final int HOTBAR_END = 8;
    public static final int MAIN_END = 35;
    public static final int BOOTS_SLOT = 36;
    public static final int LEGGINGS_SLOT = 37;
    public static final int CHESTPLATE_SLOT = 38;
    public static final int HELMET_SLOT = 39;
    public static final int OFFHAND_SLOT = 40;

    public String id;
    public String displayName;
    public String iconItemId;

    /** One encoded item per inventory slot; an empty string means an empty slot. */
    @SerializedName("encodedItems")
    public String[] encodedItems = new String[SLOT_COUNT];

    /**
     * Declared as {@link Set} (not {@link EnumSet}) so Gson can deserialize the
     * array it writes. {@link #normalize()} converts the result back to an
     * {@link EnumSet}.
     */
    public Set<DuelCharacteristic> characteristics = EnumSet.noneOf(DuelCharacteristic.class);

    public boolean arenaSpecific;
    public Set<String> boundArenas = new LinkedHashSet<>();

    /**
     * Empty/null means everyone may use the kit; otherwise this is the
     * permission node required to select it (for example
     * {@code relicbound.duel} or {@code relicbound.admin}).
     */
    public String usePermission;
    public boolean allowBuilding;
    public boolean relicKit;

    /** Gson constructor. */
    public DuelKit() {
    }

    public DuelKit(String id, String displayName, String iconItemId) {
        this.id = normalizeId(id);
        this.displayName = displayName == null || displayName.isBlank() ? this.id : displayName;
        this.iconItemId = iconItemId;
    }

    public boolean hasCharacteristic(DuelCharacteristic characteristic) {
        return characteristic != null && characteristics.contains(characteristic);
    }

    /** Adds the characteristic when absent and removes it when present. */
    public boolean toggleCharacteristic(DuelCharacteristic characteristic) {
        Objects.requireNonNull(characteristic, "characteristic");
        if (!characteristics.remove(characteristic)) {
            characteristics.add(characteristic);
            return true;
        }
        return false;
    }

    /**
     * A kit is usable in an arena when it is not arena-bound, has no explicit
     * binding, or the arena id is one of its bindings.
     */
    public boolean isArenaAllowed(String arenaId) {
        if (!arenaSpecific || boundArenas == null || boundArenas.isEmpty()) return true;
        return arenaId != null && boundArenas.contains(arenaId);
    }

    /** Lower-cases and sanitizes ids so commands, files and permissions agree. */
    public static String normalizeId(String raw) {
        if (raw == null) return "";
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return lower.replaceAll("[^a-z0-9_-]", "_");
    }

    /**
     * Repairs fields that older files (or manual edits) may have left null or
     * with the wrong shape. Call after every Gson load before the kit is used.
     */
    public void normalize() {
        id = normalizeId(id);
        if (displayName == null || displayName.isBlank()) {
            displayName = id.isBlank() ? "Unnamed Kit" : id;
        }
        if (iconItemId == null || iconItemId.isBlank()) iconItemId = "minecraft:chest";

        String[] repaired = new String[SLOT_COUNT];
        if (encodedItems != null) {
            System.arraycopy(encodedItems, 0, repaired, 0,
                    Math.min(encodedItems.length, SLOT_COUNT));
        }
        for (int i = 0; i < SLOT_COUNT; i++) {
            if (repaired[i] == null) repaired[i] = "";
        }
        encodedItems = repaired;

        EnumSet<DuelCharacteristic> chars = EnumSet.noneOf(DuelCharacteristic.class);
        if (characteristics != null) {
            for (DuelCharacteristic characteristic : characteristics) {
                if (characteristic != null) chars.add(characteristic);
            }
        }
        characteristics = chars;

        if (boundArenas == null) {
            boundArenas = new LinkedHashSet<>();
        } else {
            boundArenas.removeIf(Objects::isNull);
        }
    }

    /** Copies one kit so callers can edit it without mutating the registry. */
    public DuelKit copy() {
        DuelKit copy = new DuelKit(id, displayName, iconItemId);
        copy.encodedItems = encodedItems == null ? new String[SLOT_COUNT] : encodedItems.clone();
        copy.characteristics = EnumSet.noneOf(DuelCharacteristic.class);
        if (characteristics != null) {
            for (DuelCharacteristic characteristic : characteristics) {
                if (characteristic != null) copy.characteristics.add(characteristic);
            }
        }
        copy.arenaSpecific = arenaSpecific;
        copy.boundArenas = boundArenas == null ? new LinkedHashSet<>() : new LinkedHashSet<>(boundArenas);
        copy.usePermission = usePermission;
        copy.allowBuilding = allowBuilding;
        copy.relicKit = relicKit;
        return copy;
    }

    public Collection<String> arenaIds() {
        if (boundArenas == null) return Set.of();
        return boundArenas.stream().filter(Objects::nonNull).toList();
    }
}
