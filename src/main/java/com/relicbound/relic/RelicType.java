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
            "Standing next to your teammate is optional.",
            "Two-Handed (no offhand) | Melee hits build Storm Charge (max 5) | 3+ charges swing 120° Arcing Cleave (outer 2.2-4.0b sweetspot +4.4) | Press R: 4t Chain Tempest (10b cone, 3 targets, no Slowness)",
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
            "Marked present. Nowhere to be seen.",
            "Two-Handed (no offhand) | Rear hits +3 & build Focus (3 stacks, consume +3.5) | Press R: 5t Blink behind target, 3t materialise lock; 4s Snapback marker | Kill: Flicker invis + 25% Blink refund (3s floor)",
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
            "Hits harder than ISA-1 results.",
            "Two-Handed (no offhand) | 3-hit Cinder brand explodes (4.0, +10% Maim risk) | Press R: Vault skyward (players) -> Seismic Slam (4.0, 4.5b radius, 1.8b vertical, 9t recovery) + fireless fissure",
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
            "Goes through walls better than PESU Wi-Fi.",
            "Two-Handed bow (no offhand) | Full-draw arrows Soul Mark (1.5s) & cross-archer ricochet | Press R: 8t Soul Piercer beam (6.0, 55% per wall, 60% shield block) detonates Marks",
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
            "No ID card. No entry.",
            "Two-Handed (no offhand) | 3rd hit Radiant Brand (2.0, heals allies 4.0) + Smite | Press R: Plant 8s Sunspire (4.5b, ramping Sunburn, no Blindness) | Recall with R (35% refund); enemies Desecrate in 3 hits (+4s)",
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
            "Throw first, catch up later.",
            "Two-Handed (no offhand) | Horizontal Momentum (3 stacks, +0.5/hit) | Press R: 6t throw Gae Bolg (pins entities 1.5s / terrain 2.5s) -> R to zip with 1b step-assist",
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
            "Don't forget it comes back.",
            "Two-Handed (no offhand) | Tip hits (≥2.2b) apply Blight (up to 3) & Execute <25% (+4%/stack) | Press R: Boomerang Scythe (outbound hits, return-only heal up to 4.0; catch with timing for 35% refund)",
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
            "Furnace sold separately.",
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
            "CTRL+Z. (Doesn't work on ISA-1.)",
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
            "Mind the low ceilings.",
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
            case STORMCALLER_AXE -> "Mythic Perk: Two-Handed (no offhand) | 6-charge cap, 4.5b full-charge arc | 8s Chain Tempest (4 targets, 2-charge whiff floor) + 40t Afterstorm recast";
            case PHANTOM_BLADE -> "Mythic Perk: Two-Handed (no offhand) | 7s Blink (9.5b, 7.5b forward) | +4.0 backstab, 4.5 Focus consume | Flicker 3s + 50% refund";
            case BLOODFANG_MACE -> "Mythic Perk: Two-Handed (no offhand) | Cinder at 2 hits (5.0, 9t fuse) | 12s Vault (higher jump) | 5.0b Slam (1.8b vertical)";
            case SOULREAPER_BOW -> "Mythic Perk: Two-Handed bow (no offhand) | 3 Soul Mark stacks (8s) | 12s Soul Piercer (34b, 7.0, 3.0/stack) + 3.0 wallbang splash";
            case DAWNBREAKER -> "Mythic Perk: Two-Handed (no offhand) | Sunspire 20s CD (ally anchors +2 dmg/+1 armor) | Stronger Radiant Brand burst";
            case WHISPERWIND -> "Mythic Perk: Two-Handed (no offhand) | Gae Bolg pin + 35% impale refund | 12s zip (3s whiff / 8s combat / 12s escape)";
            case BLIGHT_SCYTHE -> "Mythic Perk: Two-Handed (no offhand) | 9s Boomerang | Blight +2%/stack (25%→37%) | 8.0 HP Execute cap | 4.0 max return heal";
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
