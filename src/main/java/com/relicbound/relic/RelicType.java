package com.relicbound.relic;

import com.relicbound.util.RelicTuning;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

public enum RelicType {
    STORMCALLER_AXE(
            "stormcaller_axe",
            "Arcanite Reaper",
            "Standing next to your teammate is optional.",
            "Two-Handed (no offhand) | Storm Charge 0–3 (resets after 10s out of combat) | Full charge: 120° Arcing Cleave, 4b, +3.0 bonus | [R] 9s: Chain Tempest 10b cone, up to 3 foes, 3.0 + 1.5/charge",
            () -> RelicboundItems.STORMCALLER_AXE,
            ChatFormatting.DARK_AQUA,
            true,
            false,
            "Arcane Crescent", "",
            "Chain Tempest", "ability2_cooldown_seconds",
            "Combat Relic (1 Combat + 1 Utility max) | Enchantable"
    ),
    PHANTOM_BLADE(
            "phantom_blade",
            "Phantom Blade",
            "Marked present. Nowhere to be seen.",
            "Two-Handed (no offhand) | Rear or post-Blink hits: Shadow Strike +3.5 | [R] 8s: Shadow Blink 9b target / 6.5b forward, 4s Snapback | Kills: 2.5s Speed I + 40% cooldown refund",
            () -> RelicboundItems.PHANTOM_BLADE,
            ChatFormatting.DARK_PURPLE,
            true,
            false,
            "Shadowstep", "",
            "Shadow Blink", "shadow_blink.cooldown_seconds",
            "Combat Relic (1 Combat + 1 Utility max) | Enchantable"
    ),
    BLOODFANG_MACE(
            "bloodfang_mace",
            "Blackhand",
            "Hits harder than ISA-1 results.",
            "Two-Handed (no offhand) | Every 3 hits ignite Cinder (0.3s fuse blasts 4.0 in 2.8b) | [R] 13s: Molten Vault 8b leap (3b headroom) -> 4.0 slam in 4.5b + 7b slowing Fissure",
            () -> RelicboundItems.BLOODFANG_MACE,
            ChatFormatting.GOLD,
            true,
            false,
            "Cinder Brand", "",
            "Molten Vault", "vault.cooldown_seconds",
            "Combat Relic (1 Combat + 1 Utility max) | Enchantable"
    ),
    SOULREAPER_BOW(
            "soulreaper_bow",
            "Soulreaper Bow",
            "Goes through walls better than PESU Wi-Fi.",
            "Two-Handed bow (no offhand) | Full-draw shots apply Soul Mark 6s; 2nd mark detonates 2.5 AP + bounces 1.25 within 5b; close foes trigger Soul Repulse 12s | [R] 14s: Soul Piercer 28b beam, 5.0 + 2.0/mark, up to 2 walls",
            () -> RelicboundItems.SOULREAPER_BOW,
            ChatFormatting.LIGHT_PURPLE,
            true,
            false,
            "Soul Mark", "",
            "Soul Piercer", "piercer.cooldown_seconds",
            "Combat Relic (1 Combat + 1 Utility max) | Enchantable"
    ),
    DAWNBREAKER(
            "dawnbreaker",
            "Dawnbreaker",
            "No ID card. No entry.",
            "Two-Handed (no offhand) | Every 3rd hit triggers Radiant Strike (+2.5 + 2.5 burst, heals injured ally 4.0 or self 1.5), plus +4.0 Smite vs undead/bosses | [R] 18s: 8s Sunspire 4.5b, cleanse, Slowness II + Sunburn, right-click recall 35%",
            () -> RelicboundItems.DAWNBREAKER,
            ChatFormatting.GOLD,
            true,
            false,
            "Solar Smite", "",
            "Sanctuary", "sunspire.cooldown_seconds",
            "Combat Relic (1 Combat + 1 Utility max) | Enchantable"
    ),
    WHISPERWIND(
            "whisperwind",
            "Whisperwind",
            "Throw first, catch up later.",
            "Two-Handed (no offhand) | Tailwind 0–3 stacks: +0.6 dmg and +3% speed per stack (max +9%) | [R] 10s: Skyward Javelin 18b, pins 2s entity / 2.5s terrain; R again to zip (3.5 armor-piercing impale + 35% refund)",
            () -> RelicboundItems.WHISPERWIND,
            ChatFormatting.AQUA,
            true,
            false,
            "Slipstream", "",
            "Skyward Javelin", "r.cooldown_seconds",
            "Combat Relic (1 Combat + 1 Utility max) | Enchantable"
    ),
    BLIGHT_SCYTHE(
            "blight_scythe",
            "Blight Scythe",
            "Don't forget it comes back.",
            "Two-Handed (no offhand) | Tip hits (2.0b+ reach) deal +1.5 and apply Blight (max 3) | Execute below 25% HP (+4%/stack): 2.5–5.5, 7.0 boss cap | [R] 10s: Reaping Boomerang (2.5 out, 1.0 apex, 3.5 AP Wither return, up to 4.0 heal, 25% catch refund)",
            () -> RelicboundItems.BLIGHT_SCYTHE,
            ChatFormatting.DARK_GREEN,
            true,
            false,
            "Harvest Execute", "",
            "Reaping Boomerang", "cooldown_seconds",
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
            "Tool: does not count toward your weapon or utility limit. Free in the Chapter 1 (Nether Pioneer) quest; rebuyable if lost."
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
            "Wind Dash", "ability1_cooldown_seconds",
            "Updraft", "ability2_cooldown_seconds",
            "Utility Relic (1 Combat + 1 Utility max) | Enchantable"
    );

    /** Text shown under a collapsed relic tooltip. */
    public static final String HOLD_SHIFT_HINT = "Hold [Shift] for exact numbers & controls";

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

    /** Backwards-compatible long description accessor (base stats only, never Mythic). */
    public String description() {
        return description;
    }

    /** Backwards-compatible lore accessor (the cleaned detailed base stats line). */
    public String lore() {
        return description;
    }

    /** True only for relics that actually have a 1-of-1 Mythic variant. */
    public boolean hasRealMythic() {
        return this == STORMCALLER_AXE || this == PHANTOM_BLADE
                || this == BLOODFANG_MACE || this == SOULREAPER_BOW;
    }

    /** Compact role badge for the collapsed tooltip header. */
    public String roleSummary() {
        return switch (this) {
            case STORMCALLER_AXE, PHANTOM_BLADE, BLOODFANG_MACE, SOULREAPER_BOW,
                 DAWNBREAKER, WHISPERWIND, BLIGHT_SCYTHE -> "Two-Handed Combat Relic (no offhand)";
            case FORGEHEART, ZEPHYR_BOOTS -> "Utility Relic • 1 Combat + 1 Utility";
            case ARCHITECT_SCEPTER -> "Builder Tool Relic • Free Slot (no cap)";
        };
    }

    /** Clean unlock path text for the Codex UI. */
    public String unlockSummary() {
        return switch (this) {
            case ARCHITECT_SCEPTER -> "Quest reward: complete the Chapter 1 (Nether Pioneer) quest (free; rebuyable if lost).";
            default -> "Unlocked via Relic Shards, Bosses, or the Grand Tourney.";
        };
    }

    /** Backwards-compatible base passive summary (never mentions Mythic). */
    public String passiveSummary() {
        return passiveSummary(false);
    }

    /** Plain-English passive summary; mythic=true shows only the Mythic variant's stats. */
    public String passiveSummary(boolean mythic) {
        if (mythic && hasRealMythic()) {
            return switch (this) {
                case STORMCALLER_AXE -> "0–4 Storm Charges; full charge Cleaves 4.5b (+3.5).";
                case PHANTOM_BLADE -> "Shadow Strike deals +4.0 from behind or post-Blink.";
                case BLOODFANG_MACE -> "Every 3 hits Cinder 4.5 blast + Slag Pool.";
                case SOULREAPER_BOW -> "Full-draw marks last 8s; 2nd mark detonates 3.5.";
                default -> "";
            };
        }
        return switch (this) {
            case STORMCALLER_AXE -> "Melee builds Storm Charge; full charge Cleaves 120°.";
            case PHANTOM_BLADE -> "Rear or post-Blink hits deal +3.5 damage.";
            case BLOODFANG_MACE -> "Every 3 hits ignite Cinder: 0.3s fuse, 4.0 blast.";
            case SOULREAPER_BOW -> "Full-draw shots apply Soul Mark; 2nd mark detonates 2.5.";
            case DAWNBREAKER -> "3rd hit Radiant Strike +2.5; heals ally 4.0 or self 1.5.";
            case WHISPERWIND -> "Tailwind 0–3: +0.6 dmg and +3% speed per stack.";
            case BLIGHT_SCYTHE -> "Tip hits +1.5 and Blight; Execute under 25%.";
            case FORGEHEART -> "Axe fells trees; pickaxe auto-smelts ores.";
            case ARCHITECT_SCEPTER -> "Right-click builds; middle-click picks blocks.";
            case ZEPHYR_BOOTS -> "Speed I, no fall damage; double-jump Wind Dash.";
        };
    }

    /** Backwards-compatible base R-active summary (never mentions Mythic). */
    public String activeSummary() {
        return activeSummary(false);
    }

    /** Plain-English R-active summary (without the "Press R:" prefix). */
    public String activeSummary(boolean mythic) {
        if (mythic && hasRealMythic()) {
            return switch (this) {
                case STORMCALLER_AXE -> "8s Chain Tempest: 4 foes + 3s Afterstorm (50%).";
                case PHANTOM_BLADE -> "7s Shadow Blink + 0.3s Judgement + 3s Cut Scar.";
                case BLOODFANG_MACE -> "11s Molten Vault: 5.0 slam in 5.0b + ring Fissure.";
                case SOULREAPER_BOW -> "12s Soul Piercer 34b + 4s Licht Regen (3 arrows).";
                default -> "";
            };
        }
        return switch (this) {
            case STORMCALLER_AXE -> "9s Chain Tempest: 10b cone, 3 foes, 60% chain.";
            case PHANTOM_BLADE -> "8s Shadow Blink behind foe + 4s Snapback.";
            case BLOODFANG_MACE -> "13s Molten Vault: leap 8b, 4.0 slam in 4.5b + Fissure.";
            case SOULREAPER_BOW -> "14s Soul Piercer: 28b beam, 5.0 + 2.0/mark.";
            case DAWNBREAKER -> "18s Sunspire 8s, 4.5b; right-click recalls (35%).";
            case WHISPERWIND -> "10s Skyward Javelin 18b; R again to zip (35%).";
            case BLIGHT_SCYTHE -> "10s Reaping Boomerang; catch it for 25% refund.";
            case FORGEHEART -> "No R active — Sneak to mine normally.";
            case ARCHITECT_SCEPTER -> "R opens the radial build menu (shape/size/mode).";
            case ZEPHYR_BOOTS -> "R or Shift+R casts Updraft.";
        };
    }

    /** One-line Mythic twist ONLY for the 4 real 1-of-1 Mythics. */
    public String mythicSummary() {
        return switch (this) {
            case STORMCALLER_AXE -> "0–4 charges, 4.5b Cleave +3.5, 4 foes, 3s Afterstorm.";
            case PHANTOM_BLADE -> "7s Blink 10.0b/7.5b, +4.0 Strike, 3.5s kill, 60% refund.";
            case BLOODFANG_MACE -> "3-hit Cinder 4.5 + Slag, 11s Vault, 5.0b Slam 5.0.";
            case SOULREAPER_BOW -> "8s marks 3.5, 12s 34b Piercer 6.0 + 4s Licht.";
            default -> "";
        };
    }

    /** Backwards-compatible base detail list (never mentions Mythic). */
    public List<String> shiftDetails() {
        return shiftDetails(false);
    }

    /**
     * Exact numbers/controls, revealed only while holding Shift. The base
     * variant never contains any Mythic stat; the Mythic variant contains only
     * the Mythic item's own stats.
     */
    public List<String> shiftDetails(boolean mythic) {
        List<String> out = new ArrayList<>();
        boolean realMythic = mythic && hasRealMythic();
        if (realMythic) {
            switch (this) {
                case STORMCALLER_AXE -> {
                    out.add("Cooldown: 8s • Mythic 1-of-1 • Two-Handed (no offhand)");
                    out.add("");
                    out.add("Storm Charge: 0–4 stacks; melee hits add 1; resets after 10s out of combat.");
                    out.add("Full charge Arcing Cleave: 120°, 4.5b reach, +3.5 bonus damage.");
                    out.add("Active [R] (8s): Chain Tempest hits up to 4 foes in a 10b cone for 3.0 + 1.5 per charge (60% chain).");
                    out.add("3s Afterstorm grants a free recast that deals 50% of the Tempest primary.");
                    out.add("No Tempest Slow or action lock; a full whiff refunds the entire cooldown.");
                }
                case PHANTOM_BLADE -> {
                    out.add("Cooldown: 7s • Mythic 1-of-1 • Two-Handed (no offhand)");
                    out.add("");
                    out.add("Shadow Strike: rear hits or hits within 1.5s after Blink deal +4.0 damage.");
                    out.add("Active [R] (7s): Shadow Blink behind your foe (10.0b target / 7.5b forward).");
                    out.add("4s Snapback marker (0.1s recast). Adds a 0.3s delayed Judgement Slash (4.0 AP).");
                    out.add("Snapback also leaves a 3s Cut Scar (1.0 AP).");
                    out.add("Kill: 3.5s Speed I and 60% cooldown refund, floored at 2.5s.");
                    out.add("Hostile Sunspire refuses Blink and adds a 2s cooldown penalty.");
                }
                case BLOODFANG_MACE -> {
                    out.add("Cooldown: 11s • Mythic 1-of-1 • Two-Handed (no offhand)");
                    out.add("");
                    out.add("Every 3 hits ignite Cinder: a 0.3s fuse blasts for 4.5 in 3.2b (shield-blockable).");
                    out.add("Detonation also leaves a burning Slag Pool.");
                    out.add("Active [R] (11s): Molten Vault leaps 8b (needs 3b headroom) and slams for 5.0 in 5.0b.");
                    out.add("The slam leaves a ring Fissure around the crater.");
                    out.add("Facing shield halves slam damage. Zephyr Boots Updraft cancels Vault for a 50% refund.");
                }
                case SOULREAPER_BOW -> {
                    out.add("Cooldown: 12s • Mythic 1-of-1 • Two-Handed bow (no offhand)");
                    out.add("");
                    out.add("Full-draw shots (85%+) apply Soul Mark for 8s.");
                    out.add("A 2nd mark detonates for 3.5 AP and bounces for 1.75 within 5b.");
                    out.add("Close attackers within 4.5b trigger Soul Repulse (12s).");
                    out.add("Active [R] (12s): Soul Piercer beam reaches 34b for 6.0 + 2.5 per mark.");
                    out.add("Pierces up to 2 walls; wallbang splash deals 3.0 in 2.5b. Obsidian stops the beam.");
                    out.add("Also fires 4s Licht Regen: 3 piercing arrows.");
                }
                default -> {
                }
            }
            return out;
        }
        switch (this) {
            case STORMCALLER_AXE -> {
                out.add("Cooldown: 9s • Two-Handed (no offhand)");
                out.add("");
                out.add("Storm Charge: 0–3 stacks; melee hits add 1; resets after 10s out of combat.");
                out.add("Full charge Arcing Cleave: 120° arc, 4b reach, +3.0 bonus damage.");
                out.add("Active [R] (9s): Chain Tempest hits up to 3 foes in a 10b cone for 3.0 + 1.5 per charge (60% chain).");
                out.add("A full whiff refunds the entire cooldown.");
                out.add("Chain Tempest has no Slow and no action lock.");
            }
            case PHANTOM_BLADE -> {
                out.add("Cooldown: 8s • Two-Handed (no offhand)");
                out.add("");
                out.add("Shadow Strike: rear hits or hits within 1.5s after Blink deal +3.5 damage.");
                out.add("Active [R] (8s): Shadow Blink lands behind your foe (9b target / 6.5b forward).");
                out.add("4s Snapback marker lets you recast after 0.1s to return.");
                out.add("Kill: 2.5s Speed I and 40% cooldown refund, floored at 2.5s.");
                out.add("Hostile Sunspire refuses Blink and adds a 2s cooldown penalty.");
            }
            case BLOODFANG_MACE -> {
                out.add("Cooldown: 13s • Two-Handed (no offhand)");
                out.add("");
                out.add("Every 3 hits ignite Cinder: a 0.3s fuse blasts for 4.0 in 2.8b (shield-blockable).");
                out.add("Active [R] (13s): Molten Vault leaps 8b (needs 3b headroom) and slams for 4.0 in 4.5b.");
                out.add("The slam leaves a 7b slowing Fissure. A facing shield halves slam damage.");
                out.add("Fissure pulses 1.0 damage every 0.5s with Slowness I and no fire.");
                out.add("Zephyr Boots Updraft cancels Vault for a 50% cooldown refund.");
            }
            case SOULREAPER_BOW -> {
                out.add("Cooldown: 14s • Two-Handed bow (no offhand)");
                out.add("");
                out.add("Full-draw shots (85%+) apply Soul Mark for 6s.");
                out.add("A 2nd mark detonates for 2.5 AP and bounces for 1.25 within 5b.");
                out.add("Close attackers within 4.5b trigger Soul Repulse (12s) for 1.0 damage.");
                out.add("Active [R] (14s): Soul Piercer beam reaches 28b for 5.0 + 2.0 per mark.");
                out.add("Pierces up to 2 walls; each wall weakens the beam. Obsidian stops it.");
                out.add("Shields block 60% of Soul Piercer damage.");
            }
            case DAWNBREAKER -> {
                out.add("Cooldown: 18s • Two-Handed (no offhand)");
                out.add("");
                out.add("Every 3rd hit triggers Radiant Strike: +2.5 in the swing and a 2.5 burst in 2.5b.");
                out.add("Radiant Strike heals an injured ally for 4.0 or self for 1.5.");
                out.add("Smite adds +4.0 damage vs undead and bosses.");
                out.add("Active [R] (18s): Plants an 8s Sunspire (4.5b radius, 0.3s windup).");
                out.add("Entry cleanses allies; allies gain +2 damage and +1 armor.");
                out.add("Enemies suffer Slowness II + Glowing and ramping Sunburn (1/2/3 each second).");
                out.add("Right-click recalls for a 35% refund + 3s Speed I; 3 enemy hits shatter it (+4s cooldown).");
            }
            case WHISPERWIND -> {
                out.add("Cooldown: 10s • Two-Handed (no offhand)");
                out.add("");
                out.add("Tailwind stacks 0–3: each stack gives +0.6 damage and +3% speed (max +9%).");
                out.add("Active [R] (10s): Throws a Skyward Javelin up to 18b.");
                out.add("Pins entities for 2s and terrain for 2.5s; press R again to zip to it.");
                out.add("Zip impales for 3.5 armor-piercing damage and refunds 35% cooldown.");
                out.add("Taking 4.0+ damage or Slowness II interrupts the zip.");
            }
            case BLIGHT_SCYTHE -> {
                out.add("Cooldown: 10s • Two-Handed (no offhand)");
                out.add("");
                out.add("Tip hits (2.0b+ reach) deal +1.5 damage and apply Blight (max 3).");
                out.add("Harvest Execute below 25% HP (+4% per stack) deals 2.5–5.5, capped at 7.0 vs bosses (1.5s cooldown per target).");
                out.add("Active [R] (10s): Reaping Boomerang deals 2.5 out and 1.0 at the apex.");
                out.add("On return it deals 3.5 AP damage, applies Wither, and heals up to 4.0.");
                out.add("Catch it on return for a 25% refund; pressing R at the apex recalls it faster.");
            }
            case FORGEHEART -> {
                out.add("No ability cooldown • Utility Relic (1 Combat + 1 Utility cap)");
                out.add("");
                out.add("Axe: fells connected trees up to 32 logs.");
                out.add("Pickaxe: auto-smelts iron, copper, and gold ore drops.");
                out.add("Sneak: mine normally (disables fell tree and auto-smelt).");
            }
            case ARCHITECT_SCEPTER -> {
                out.add("Builder Tool • Free slot (does not count toward loadout limits)");
                out.add("");
                out.add("Right-click: Build.");
                out.add("Press [R]: Radial build menu.");
                out.add("Middle-click: Pick block.");
                out.add("Radial menu: shapes, sizes, modes (place/erase/replace), undo/redo, corner fill.");
                out.add("Free in the Chapter 1 (Nether Pioneer) quest; rebuyable if lost.");
            }
            case ZEPHYR_BOOTS -> {
                out.add("Cooldowns: Wind Dash 15s • Updraft 12s • Utility Relic");
                out.add("");
                out.add("Passive: Speed I and full fall-damage immunity.");
                out.add("Double-jump in mid-air (release Space first) for Wind Dash.");
                out.add("Press [R] or [Shift+R] for Updraft.");
                out.add("Updraft works while holding a combat relic and cancels Molten Vault for a 50% refund.");
                out.add("Movement bursts share a 1.5s displacement cooldown.");
            }
        }
        return out;
    }

    /**
     * Server-unique Mythic perk line for this relic. Kept here (not in
     * {@link RelicManager}) so the default item lore baked into
     * {@link RelicboundItems} and the runtime {@code createMythicStack(...)} lore
     * share one source of truth. Returns an empty string for relics without a
     * real 1-of-1 Mythic variant.
     */
    public String mythicPerkLine() {
        return switch (this) {
            case STORMCALLER_AXE -> "Mythic Perk: Charges 0–4 | 120° Arcing Cleave 4.5b (+3.5) | [R] 8s 4-foe Chain Tempest | 3s Afterstorm free recast (50%)";
            case PHANTOM_BLADE -> "Mythic Perk: [R] 7s Shadow Blink (10.0b / 7.5b) | Shadow Strike +4.0 | 3.5s Speed I + 60% refund | 0.3s Judgement Slash (4.0 AP) + 3s Cut Scar (1.0 AP)";
            case BLOODFANG_MACE -> "Mythic Perk: Every 3 hits Cinder 4.5 in 3.2b + Slag Pool | [R] 11s Molten Vault 5.0 in 5.0b + ring Fissure";
            case SOULREAPER_BOW -> "Mythic Perk: Marks 8s (3.5 AP, 1.75 bounce) | [R] 12s Soul Piercer 34b (6.0 + 2.5/mark) + 3.0 wallbang splash + 4s Licht Regen (3 arrows)";
            default -> "";
        };
    }

    /** Plain-text lines for the normal relic lore component (server-side). */
    public List<String> defaultLoreLines() {
        List<String> out = new ArrayList<>();
        out.add(flavor);
        out.add(description);
        out.add("Passive: " + passiveSummary(false));
        out.add("Press R: " + activeSummary(false));
        out.add(tradeoff);
        out.add("1 Weapon + 1 Utility | No Ender Chests");
        return out;
    }

    /** Plain-text lines for the Mythic relic lore component (server-side). */
    public List<String> mythicLoreLines() {
        List<String> out = new ArrayList<>();
        out.add("1-of-1 Server-Unique Mythic Relic");
        out.add(flavor);
        out.add(description);
        out.add("Passive: " + passiveSummary(true));
        out.add("Press R: " + activeSummary(true));
        if (hasRealMythic() && !mythicSummary().isEmpty()) {
            out.add("Mythic: " + mythicSummary());
        }
        if (hasRealMythic() && !mythicPerkLine().isEmpty()) {
            out.add(mythicPerkLine());
        }
        out.add(tradeoff);
        out.add("Stealable in PvP | No Ender Chests | 10-Day Inactivity Reclaim");
        return out;
    }

    /**
     * Pure plain-text tooltip content (used by the client formatter and unit
     * tests). Collapsed = role + Passive + Press R (+ Mythic twist).
     * Expanded = role + exact shift details.
     */
    public List<String> compactTooltipLines(boolean mythic, boolean shiftDown) {
        List<String> out = new ArrayList<>();
        boolean realMythic = mythic && hasRealMythic();
        out.add(realMythic ? "MYTHIC • 1-of-1" : roleSummary());
        if (shiftDown) {
            out.addAll(shiftDetails(realMythic));
        } else {
            out.add("Passive: " + passiveSummary(realMythic));
            out.add("Press R: " + activeSummary(realMythic));
            if (realMythic && !mythicSummary().isEmpty()) {
                out.add("Mythic: " + mythicSummary());
            }
        }
        return out;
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
        lore.add(Component.literal("Passive: " + passiveSummary(false)).withStyle(ChatFormatting.GRAY));
        lore.add(Component.literal("Press R: " + activeSummary(false)).withStyle(ChatFormatting.AQUA));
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
        lore.add(Component.literal("Passive: " + passiveSummary(true)).withStyle(ChatFormatting.GRAY));
        lore.add(Component.literal("Press R: " + activeSummary(true)).withStyle(ChatFormatting.AQUA));
        if (hasRealMythic() && !mythicSummary().isEmpty()) {
            lore.add(Component.literal("Mythic: " + mythicSummary()).withStyle(ChatFormatting.LIGHT_PURPLE));
        }
        if (hasRealMythic() && !mythicPerkLine().isEmpty()) {
            lore.add(Component.literal(mythicPerkLine()).withStyle(ChatFormatting.LIGHT_PURPLE));
        }
        lore.add(Component.literal(tradeoff).withStyle(ChatFormatting.RED));
        lore.add(Component.literal("Stealable in PvP | No Ender Chests | 10-Day Inactivity Reclaim")
                .withStyle(ChatFormatting.DARK_GRAY));
        return new ItemLore(lore);
    }

    /** Resolves the relic type carried by an item stack (base or Mythic). */
    public static RelicType fromStack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        if (RelicboundItems.MYTHIC_ARCANITE_REAPER != null
                && stack.is(RelicboundItems.MYTHIC_ARCANITE_REAPER)) return STORMCALLER_AXE;
        if (RelicboundItems.MYTHIC_PHANTOM_BLADE != null
                && stack.is(RelicboundItems.MYTHIC_PHANTOM_BLADE)) return PHANTOM_BLADE;
        if (RelicboundItems.MYTHIC_BLACKHAND != null
                && stack.is(RelicboundItems.MYTHIC_BLACKHAND)) return BLOODFANG_MACE;
        if (RelicboundItems.MYTHIC_SOULREAPER_BOW != null
                && stack.is(RelicboundItems.MYTHIC_SOULREAPER_BOW)) return SOULREAPER_BOW;
        for (RelicType type : values()) {
            Item item = type.itemSupplier.get();
            if (item != null && stack.is(item)) return type;
        }
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data != null) {
            String raw = data.copyTag().getStringOr("relicbound_relic_id", "");
            if (!raw.isEmpty()) return byId(raw);
        }
        return null;
    }

    /** True when the stack is one of the 4 server-unique Mythic items. */
    public static boolean isMythicStack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        return (RelicboundItems.MYTHIC_ARCANITE_REAPER != null
                && stack.is(RelicboundItems.MYTHIC_ARCANITE_REAPER))
                || (RelicboundItems.MYTHIC_PHANTOM_BLADE != null
                && stack.is(RelicboundItems.MYTHIC_PHANTOM_BLADE))
                || (RelicboundItems.MYTHIC_BLACKHAND != null
                && stack.is(RelicboundItems.MYTHIC_BLACKHAND))
                || (RelicboundItems.MYTHIC_SOULREAPER_BOW != null
                && stack.is(RelicboundItems.MYTHIC_SOULREAPER_BOW));
    }

    /** ARGB accent for HUD borders/headers derived from this relic's color. */
    public int argbColor() {
        int rgb = switch (color) {
            case DARK_AQUA -> 0x00AAAA;
            case DARK_PURPLE -> 0xAA00AA;
            case GOLD -> 0xFFAA00;
            case LIGHT_PURPLE -> 0xFF55FF;
            case AQUA -> 0x55FFFF;
            case DARK_GREEN -> 0x00AA00;
            case YELLOW -> 0xFFFF55;
            case GREEN -> 0x55FF55;
            default -> 0xBB66FF;
        };
        return 0xFF000000 | rgb;
    }

    /**
     * Ability 1 cooldown in seconds. Read from the live tuning file so
     * {@code /relics reload} updates the HUD without restarting.
     */
    public int ability1CooldownSec() {
        return abilityCooldownFor(ability1CooldownKey, 1, false);
    }

    /** Ability 2 cooldown in seconds, mythic variant when configured. */
    public int ability2CooldownSec() {
        return ability2CooldownSec(false);
    }

    public int ability2CooldownSec(boolean mythic) {
        return abilityCooldownFor(ability2CooldownKey, 2, mythic);
    }

    /**
     * Reads the exact same tuning path the handlers use (for example
     * {@code shadow_blink.cooldown_seconds} or {@code vault.cooldown_seconds})
     * and resolves its {@code mythic_*} sibling automatically.
     */
    private int abilityCooldownFor(String key, int slot, boolean mythic) {
        if (key == null || key.isEmpty()) return 0;
        try {
            RelicTuning.View view = RelicTuning.w(id);
            if (view.has(key)) return view.i(key, mythic);
        } catch (RuntimeException ignored) {
            // Fall through to the legacy generic abilityN key below.
        }
        return RelicTuning.abilityCooldown(id, slot, mythic);
    }

    /** Player-facing command id (display-name based) while {@link #id} stays stable for saves. */
    public String commandId() {
        return displayName.toLowerCase().replace(' ', '_').replace("'", "");
    }

    public static RelicType byId(String id) {
        if (id == null) return null;
        String normalized = id.toLowerCase().replace(' ', '_').replace("'", "");
        for (RelicType t : values()) {
            String displayKey = t.displayName.toLowerCase().replace(' ', '_').replace("'", "");
            if (t.id.equalsIgnoreCase(id) || displayKey.equals(normalized)) return t;
        }
        return null;
    }
}
