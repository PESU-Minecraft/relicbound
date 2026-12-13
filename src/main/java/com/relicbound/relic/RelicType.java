package com.relicbound.relic;

import com.relicbound.util.RelicTuning;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.component.ItemLore;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

public enum RelicType {
    STORMCALLER_AXE(
            "stormcaller_axe",
            "Arcanite Reaper",
            "A fallen star hammered into an edge that drinks the souls of the unworthy.",
            "Every 3rd hit: 5.5 Arcane Crescent Wave (10b) | Press R: Chain Tempest (4 targets, 6.5)",
            () -> RelicboundItems.STORMCALLER_AXE,
            ChatFormatting.DARK_AQUA,
            true,
            false,
            "Arcane Crescent", "",
            "Chain Tempest", "arcanite_reap",
            "Combat Relic (1 Combat + 1 Utility max) | Enchantable"
    ),
    PHANTOM_BLADE(
            "phantom_blade",
            "Phantom Blade",
            "A cursed edge that drinks shadows and leaves no witnesses.",
            "Kill: 3s Invis + 50% Blink reset | Press R: Blink behind enemy (primed +5 Backstab)",
            () -> RelicboundItems.PHANTOM_BLADE,
            ChatFormatting.DARK_PURPLE,
            true,
            false,
            "Shadowstep", "",
            "Shadow Blink", "phantom_dash",
            "Combat Relic (1 Combat + 1 Utility max) | Enchantable"
    ),
    BLOODFANG_MACE(
            "bloodfang_mace",
            "Blackhand",
            "The last thing a traitor feels is the heat of the forge.",
            "3-hit Cinder explosion (5.0) | Press R: Launch skyward -> Seismic Crater Slam (5.5, 4.5b fall cap) + Fissure",
            () -> RelicboundItems.BLOODFANG_MACE,
            ChatFormatting.GOLD,
            true,
            false,
            "Cinder Brand", "",
            "Molten Vault", "blackhand_quake",
            "Combat Relic (1 Combat + 1 Utility max) | Enchantable"
    ),
    SOULREAPER_BOW(
            "soulreaper_bow",
            "Soulreaper Bow",
            "Strung with soulfire — once marked, your prey can't hide.",
            "Arrows Soul Mark & ricochet | Press R: Thick Soul Piercer beam pierces walls & enemies (detonates Marks)",
            () -> RelicboundItems.SOULREAPER_BOW,
            ChatFormatting.LIGHT_PURPLE,
            true,
            false,
            "Soul Mark", "",
            "Soul Piercer", "soul_volley",
            "Combat Relic (1 Combat + 1 Utility max) | Enchantable"
    ),
    DAWNBREAKER(
            "dawnbreaker",
            "Dawnbreaker",
            "A paladin's sunblade forged to hold the line against the dark.",
            "+5 vs Undead/Bosses, 4th hit wave | Press R: Plant Sanctuary Sword (18s CD, 6s Regen I + Strength)",
            () -> RelicboundItems.DAWNBREAKER,
            ChatFormatting.GOLD,
            true,
            false,
            "Solar Smite", "",
            "Sanctuary", "dawnbreaker_daybreak",
            "Combat Relic (1 Combat + 1 Utility max) | Enchantable"
    ),
    WHISPERWIND(
            "whisperwind",
            "Whisperwind",
            "A duellist's spear. The wind tells it where the gap in the guard is.",
            "Momentum wind dmg | Press R: Throw 3D Javelin (18b) -> Press R again to zip to it",
            () -> RelicboundItems.WHISPERWIND,
            ChatFormatting.AQUA,
            true,
            false,
            "Slipstream", "",
            "Skyward Javelin", "whisperwind_gale",
            "Combat Relic (1 Combat + 1 Utility max) | Enchantable"
    ),
    BLIGHT_SCYTHE(
            "blight_scythe",
            "Blight Scythe",
            "It does not cut the harvest. It cuts everything around the harvest.",
            "Execute <25% HP | Press R: Throw spinning 3D Boomerang Scythe (slices both ways + heals)",
            () -> RelicboundItems.BLIGHT_SCYTHE,
            ChatFormatting.DARK_GREEN,
            true,
            false,
            "Harvest Execute", "",
            "Reaping Boomerang", "blight_reap",
            "Combat Relic (1 Combat + 1 Utility max) | Enchantable"
    ),
    FORGEHEART(
            "forgeheart",
            "Forgeheart",
            "A pick and an axe bound around one stubborn, still-warm core.",
            "Axe: fells up to 32 logs | Pickaxe: auto-smelts iron/copper/gold | Sneak: mine normally",
            () -> RelicboundItems.FORGEHEART,
            ChatFormatting.YELLOW,
            false,
            true,
            "Fell Tree", "",
            "Auto-Smelt", "",
            "Utility Relic (1 Combat + 1 Utility max) | Enchantable"
    ),
    ARCHITECT_SCEPTER(
            "architect_scepter",
            "Architect's Scepter",
            "A relic of the old builders. Shape the world one click at a time.",
            "Right-Click: Build | Press R: Radial Menu | Middle-Click: Pick Block",
            () -> RelicboundItems.ARCHITECTS_SCEPTER,
            ChatFormatting.AQUA,
            false,
            true,
            "Builder", "",
            "", "",
            "Tool: does not count toward your weapon or utility limit. Free in the Competitor quest; rebuyable if lost."
    ),
    ZEPHYR_BOOTS(
            "zephyr_boots",
            "Zephyr Boots",
            "Lighter than air, faster than a pearl. Gravity is optional.",
            "Speed I + No Fall Damage | Double-Jump: Wind Dash | Shift+R (or R): Updraft",
            () -> RelicboundItems.ZEPHYR_BOOTS,
            ChatFormatting.GREEN,
            false,
            true,
            "Wind Dash", "zephyr_dash",
            "Updraft", "zephyr_updraft",
            "Utility Relic (1 Combat + 1 Utility max) | Enchantable"
    );

    public final String id;
    public final String displayName;
    public final String flavor;
    public final String description;
    private final Supplier<Item> itemSupplier;
    public final ChatFormatting color;
    public final boolean isCombat;
    public final boolean isUtility;

    public final String ability1Name;
    public final String ability1CooldownKey;
    public final String ability2Name;
    public final String ability2CooldownKey;
    public final String tradeoff;

    RelicType(String id, String displayName, String flavor, String description, Supplier<Item> itemSupplier,
              ChatFormatting color, boolean isCombat, boolean isUtility,
              String ability1Name, String ability1CooldownKey,
              String ability2Name, String ability2CooldownKey,
              String tradeoff) {
        this.id = id;
        this.displayName = displayName;
        this.flavor = flavor;
        this.description = description;
        this.itemSupplier = itemSupplier;
        this.color = color;
        this.isCombat = isCombat;
        this.isUtility = isUtility;
        this.ability1Name = ability1Name;
        this.ability1CooldownKey = ability1CooldownKey;
        this.ability2Name = ability2Name;
        this.ability2CooldownKey = ability2CooldownKey;
        this.tradeoff = tradeoff;
    }

    public Item getItem() {
        return itemSupplier.get();
    }

    /**
     * Server-unique Mythic perk line for this relic. Kept here (not in
     * {@link RelicManager}) so the default item lore baked into
     * {@link RelicboundItems} and the runtime {@code createMythicStack(...)} lore
     * share one source of truth.
     */
    public String mythicPerkLine() {
        return switch (this) {
            case STORMCALLER_AXE -> "Mythic Perk: Arcane Crescent every 2nd hit (7.0) | Chain Tempest 6 targets (8.0, 9s)";
            case PHANTOM_BLADE -> "Mythic Perk: 7s Shadow Blink (12b) | +6.5 Backstab | Shadowstep 4.5s + full reset";
            case BLOODFANG_MACE -> "Mythic Perk: Cinder at 2 hits (6.5) | 10s Molten Vault (6.5b slam)";
            case SOULREAPER_BOW -> "Mythic Perk: Soul Piercer 34b (8.0) | Mark burst +6.0 + 3.5b splash";
            default -> "";
        };
    }

    /**
     * Default lore for a normal relic stack. The same builder feeds both the
     * item's registration defaults (so vanilla {@code /give}, Creative, and REI
     * show tooltips without NBT) and {@code RelicManager.createRelicStack}.
     */
    public ItemLore defaultLore() {
        List<Component> lore = new ArrayList<>();
        lore.add(Component.literal(flavor).withStyle(ChatFormatting.ITALIC, ChatFormatting.GRAY));
        lore.add(Component.literal(description).withStyle(ChatFormatting.YELLOW));
        lore.add(Component.literal(tradeoff).withStyle(ChatFormatting.RED));
        lore.add(Component.literal("1 Weapon + 1 Utility | No Ender Chests").withStyle(ChatFormatting.DARK_GRAY));
        return new ItemLore(lore);
    }

    /**
     * Default lore for a 1-of-1 Mythic item stack, including its Mythic perk
     * line. Used by the mythic item registration defaults and
     * {@code RelicManager.createMythicStack}.
     */
    public ItemLore mythicLore() {
        List<Component> lore = new ArrayList<>();
        lore.add(Component.literal("1-of-1 Server-Unique Mythic Relic")
                .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        lore.add(Component.literal(flavor).withStyle(ChatFormatting.ITALIC, ChatFormatting.GRAY));
        lore.add(Component.literal(description).withStyle(ChatFormatting.YELLOW));
        lore.add(Component.literal(mythicPerkLine()).withStyle(ChatFormatting.LIGHT_PURPLE));
        lore.add(Component.literal(tradeoff).withStyle(ChatFormatting.RED));
        lore.add(Component.literal("Stealable in PvP | No Ender Chests | 4-Day Inactivity Reclaim")
                .withStyle(ChatFormatting.DARK_GRAY));
        return new ItemLore(lore);
    }

    /**
     * Ability 1 cooldown in seconds. Read from the live tuning file so
     * {@code /relic reload} updates the HUD without restarting.
     */
    public int ability1CooldownSec() {
        return RelicTuning.abilityCooldown(id, 1, false);
    }

    /** Ability 2 cooldown in seconds, mythic variant when configured. */
    public int ability2CooldownSec() {
        return RelicTuning.abilityCooldown(id, 2, false);
    }

    public int ability2CooldownSec(boolean mythic) {
        return RelicTuning.abilityCooldown(id, 2, mythic);
    }

    /** Player-facing command id (display-name based) while {@link #id} stays stable for saves. */
    public String commandId() {
        return displayName.toLowerCase().replace(' ', '_').replace("'", "");
    }

    public static RelicType byId(String id) {
        String normalized = id.toLowerCase().replace(' ', '_').replace("'", "");
        for (RelicType t : values()) {
            String displayKey = t.displayName.toLowerCase().replace(' ', '_').replace("'", "");
            if (t.id.equalsIgnoreCase(id) || displayKey.equals(normalized)) return t;
        }
        return null;
    }
}
