package com.relicbound.util;

import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Relic instance UID normalization for inventory comparisons.
 *
 * <p>Every owned relic is stamped with a random {@code relicbound_relic_uid}
 * inside {@link DataComponents#CUSTOM_DATA} by the anti-dupe ledger. The UID is
 * an identity token, not kit content: two diamond swords that differ only by
 * that stamp are still the same kit item. Vault/multiset/layout comparisons
 * must therefore ignore the UID key or a legitimate kit rearrange fails with a
 * false "contents changed" error.</p>
 *
 * <p>The tag helpers are pure and registry-free so JUnit can test them without
 * bootstrapping Minecraft's item registry; the {@link ItemStack} helpers are
 * thin wrappers used by the live duel code.</p>
 */
public final class RelicUidIdentity {

    /** NBT key stamped by {@code RelicManager.ensureRelicUid}. */
    public static final String UID_KEY = "relicbound_relic_uid";

    /** Registry ids of the two purely cosmetic reskin components. */
    public static final String EQUIPPABLE_COMPONENT_ID = "minecraft:equippable";
    public static final String CUSTOM_MODEL_DATA_COMPONENT_ID = "minecraft:custom_model_data";

    private RelicUidIdentity() {
    }

    /** True for components that only change a relic's appearance. */
    public static boolean isCosmeticReskinComponentId(String componentId) {
        return EQUIPPABLE_COMPONENT_ID.equals(componentId)
                || CUSTOM_MODEL_DATA_COMPONENT_ID.equals(componentId);
    }

    /**
     * Registry-free mirror of {@link #withoutRelicUid(ItemStack)} for tests and
     * callers that already have a component-id map: strips the Terraspark
     * EQUIPPABLE asset and model override without mutating the input.
     */
    public static Map<String, String> withoutCosmeticReskinComponents(Map<String, String> components) {
        if (components == null || components.isEmpty()) return Map.of();
        Map<String, String> copy = new LinkedHashMap<>(components);
        copy.keySet().removeIf(RelicUidIdentity::isCosmeticReskinComponentId);
        return copy;
    }

    /** Component-map equality that ignores the cosmetic reskin components. */
    public static boolean sameCosmeticNormalizedComponents(Map<String, String> a,
                                                          Map<String, String> b) {
        return withoutCosmeticReskinComponents(a).equals(withoutCosmeticReskinComponents(b));
    }

    /**
     * Copy of {@code tag} with the relic UID removed.
     *
     * @return {@code null} when {@code tag} is {@code null}, otherwise a fresh
     *         tag (the input is never mutated)
     */
    public static CompoundTag withoutUid(CompoundTag tag) {
        if (tag == null) return null;
        CompoundTag copy = tag.copy();
        copy.remove(UID_KEY);
        // Provenance is player history, not kit content. A /kit edit or layout
        // comparison must never fail because a relic carries "Forged by",
        // PvP-kill, theft or last-owner metadata.
        copy.remove(RelicPersonality.FORGED_BY_KEY);
        copy.remove(RelicPersonality.PVP_KILLS_KEY);
        copy.remove(RelicPersonality.STOLEN_COUNT_KEY);
        copy.remove(RelicPersonality.LAST_TAKEN_FROM_KEY);
        return copy;
    }

    /**
     * Compares custom-data tags while ignoring the relic UID key.
     * {@code null} is treated as an empty tag, so a stack with no custom data
     * equals one whose only custom entry is the UID.
     */
    public static boolean sameTagIgnoringUid(CompoundTag a, CompoundTag b) {
        CompoundTag left = a == null ? new CompoundTag() : withoutUid(a);
        CompoundTag right = b == null ? new CompoundTag() : withoutUid(b);
        return left.equals(right);
    }

    /**
     * Returns a copy of {@code stack} with the relic UID stripped from its
     * custom data. If custom data becomes empty it is removed entirely so the
     * normalized stack matches a pristine, never-stamped stack.
     *
     * <p>Secret anvil reskins are cosmetic too: the Terraspark reskin swaps
     * {@link DataComponents#CUSTOM_MODEL_DATA} and
     * {@link DataComponents#EQUIPPABLE} (asset id only) without changing the
     * actual kit item, so both components are removed from the temporary copy
     * as well. The caller's stack is never touched.</p>
     */
    public static ItemStack withoutRelicUid(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return stack == null ? ItemStack.EMPTY : stack;
        ItemStack copy = stack.copy();
        // Cosmetic reskin state: model override + armor asset id.
        copy.remove(DataComponents.CUSTOM_MODEL_DATA);
        copy.remove(DataComponents.EQUIPPABLE);
        CustomData data = copy.get(DataComponents.CUSTOM_DATA);
        if (data == null) return copy;
        CompoundTag tag = withoutUid(data.copyTag());
        if (tag == null || tag.isEmpty()) {
            copy.remove(DataComponents.CUSTOM_DATA);
        } else {
            copy.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        }
        return copy;
    }

    /**
     * Item + component equality that ignores the relic instance UID. Counts are
     * intentionally not compared here so callers can still check stacks.
     */
    public static boolean sameItemSameComponentsIgnoringUid(ItemStack a, ItemStack b) {
        if (a == null || b == null) return false;
        if (a.isEmpty() || b.isEmpty()) return a.isEmpty() && b.isEmpty();
        return ItemStack.isSameItemSameComponents(withoutRelicUid(a), withoutRelicUid(b));
    }

    /** Item + components + count equality that ignores the relic instance UID. */
    public static boolean sameStackIgnoringUid(ItemStack a, ItemStack b) {
        if (a == null || b == null) return false;
        if (a.getCount() != b.getCount()) return false;
        return sameItemSameComponentsIgnoringUid(a, b);
    }

    /** Reads the raw UID string from a stack's custom data (empty when absent). */
    public static String uidOf(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "";
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return "";
        CompoundTag tag = data.copyTag();
        Tag uid = tag.get(UID_KEY);
        return uid == null ? "" : tag.getStringOr(UID_KEY, "");
    }
}
