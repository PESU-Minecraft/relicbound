package com.relicbound.duel;

/**
 * Optional rules that can be attached to a duel kit.
 *
 * <p>The characteristic itself is only metadata: {@code DuelManager} (Wave 2)
 * is responsible for enforcing the rule while a match is running. Keeping the
 * display data on the enum means the kit UI and the match logic can never drift
 * apart.</p>
 */
public enum DuelCharacteristic {
    ROUNDS3(
            "Best of 3",
            "First to two round wins takes the duel.",
            "minecraft:totem_of_undying"),
    UHC(
            "UHC",
            "Natural regeneration is disabled. Golden apples are the only reliable heal.",
            "minecraft:golden_apple"),
    COMBO(
            "Combo",
            "Consecutive hits build bonus damage; missing a hit resets the chain.",
            "minecraft:netherite_sword"),
    SUMO(
            "Sumo",
            "No weapons. Knock your opponent out of the ring to win the round.",
            "minecraft:slime_ball"),
    SOUP(
            "Soup",
            "Mushroom stew instantly restores health while it is held.",
            "minecraft:mushroom_stew"),
    HUNGER(
            "Hunger",
            "Saturation is drained quickly; keep food in your hotbar.",
            "minecraft:cooked_beef"),
    LOKA(
            "Loka",
            "Loka rules: limited healing, no ender chests, and strict gear caps.",
            "minecraft:blaze_powder");

    public final String displayName;
    public final String description;
    public final String iconId;

    DuelCharacteristic(String displayName, String description, String iconId) {
        this.displayName = displayName;
        this.description = description;
        this.iconId = iconId;
    }

    public String displayName() {
        return displayName;
    }

    public String description() {
        return description;
    }

    /** Vanilla-style item identifier used by the kit editor icon slot. */
    public String iconId() {
        return iconId;
    }
}
