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
            "Two-Handed (no offhand) | Melee builds Storm Charge (0-3; Mythic 0-4, 10s decay) | Full charge: 120° Arcing Cleave +3.0 (+3.5 Mythic) | Press R: 2t 10b Chain Tempest 3.0 + 1.5/charge, no Slow",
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
            "Two-Handed (no offhand) | Rear or post-Blink hits: Shadow Strike +3.5 (+4.5 Mythic) | Press R: 4t Shadow Blink 9b target / 6.5b forward (Mythic 10.5b / 8b), 4s Snapback | Kill: Speed I 2.5s + 40% refund (Mythic 3.5s / 60%)",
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
            "Two-Handed (no offhand) | 3 hits (Mythic 2) brand Cinder -> 6t fuse blast 4.0 (5.0 Mythic) | Press R: Molten Vault 8b leap (3b headroom) -> 4.5b Seismic Slam 4.0 (Mythic 5.0b / 5.0) + Fissure",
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
            "Two-Handed bow (no offhand) | Full-draw arrows apply 1 Soul Mark (6s; Mythic 8s) | 2nd mark detonates 3.0 (+4.0 Mythic) & bounces | Press R: 6t Soul Piercer 28b (34b), 6.0 (+7.0), 0.55x/wall, 60% shield block",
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
            "Two-Handed (no offhand) | 3rd hit Radiant Brand +2.5 + burst 2.5; heals ally 4.0 (self 1.5) | Press R: 6t plant 8s Sunspire 4.5b, entry cleanse, Slowness II, Sunburn | Right-click to recall (35%); 3 enemy hits shatter (+4s)",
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
            "Two-Handed (no offhand) | Tailwind 0-3 stacks: +0.6 dmg/stack, +9% speed | Press R: 3t Skyward Javelin (18b) pins 2.0s entity / 2.5s terrain | R again to zip (1b step-assist); impale 35% refund",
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
            "Two-Handed (no offhand) | Tip hits (>=2.0b) +1.5 & apply Blight (max 3) | Execute <25% (+4%/stack): 3.0 + 1.5/stack, 8.0 boss cap | Press R: 4t Reaping Boomerang, return-only heal up to 4.0, catch 30% refund",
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

    /** Backwards-compatible long description accessor. */
    public String description() {
        return description;
    }

    /** Backwards-compatible lore accessor (the cleaned detailed stats line). */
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

    /** One-line, plain-English passive summary (tooltip 5-second rule). */
    public String passiveSummary() {
        return switch (this) {
            case STORMCALLER_AXE -> "Melee builds Storm Charge; full charge Cleaves 120°.";
            case PHANTOM_BLADE -> "Rear or post-Blink hits deal +3.5 (+4.5 Mythic).";
            case BLOODFANG_MACE -> "3 hits (Mythic 2) brand Cinder; 6t fuse blast 4.0.";
            case SOULREAPER_BOW -> "Full-draw arrows apply 1 Soul Mark; 2nd hit detonates.";
            case DAWNBREAKER -> "3rd hit Radiant Brand +2.5 burst; heals ally 4.0.";
            case WHISPERWIND -> "Tailwind 0-3: +0.6 dmg and +3% speed per stack.";
            case BLIGHT_SCYTHE -> "Tip hits (2.0b+) +1.5 and Blight; Execute under 25%.";
            case FORGEHEART -> "Axe fells trees; pickaxe auto-smelts ores.";
            case ARCHITECT_SCEPTER -> "Right-click builds; middle-click picks blocks.";
            case ZEPHYR_BOOTS -> "Speed I and no fall damage; double-jump Wind Dash.";
        };
    }

    /** One-line, plain-English R-active summary (without the "Press R:" prefix). */
    public String activeSummary() {
        return switch (this) {
            case STORMCALLER_AXE -> "2t Chain Tempest: 10b cone, 3.0 + 1.5/charge, no Slow.";
            case PHANTOM_BLADE -> "4t Shadow Blink behind target; 4s Snapback marker.";
            case BLOODFANG_MACE -> "Vault up, then Seismic Slam 4.0 in 4.5b + Fissure.";
            case SOULREAPER_BOW -> "6t Soul Piercer: 6.0 (+7.0), 28b, pierces walls.";
            case DAWNBREAKER -> "Plant 8s Sunspire 4.5b; right-click to recall.";
            case WHISPERWIND -> "3t Skyward Javelin; press R again to zip to it.";
            case BLIGHT_SCYTHE -> "4t Reaping Boomerang; catch it for 30% refund.";
            case FORGEHEART -> "No R active — Sneak to mine normally.";
            case ARCHITECT_SCEPTER -> "Press R for radial build menu (shape/size/mode).";
            case ZEPHYR_BOOTS -> "Press R or Shift+R for Updraft.";
        };
    }

    /** One-line Mythic twist ONLY for the 4 real 1-of-1 Mythics. */
    public String mythicSummary() {
        return switch (this) {
            case STORMCALLER_AXE -> "4 charges, +3.5 Cleave, 4-target Tempest, 3s Afterstorm.";
            case PHANTOM_BLADE -> "7s Blink 10.5b, +4.5 Strike, 3.5s kill, 60% refund.";
            case BLOODFANG_MACE -> "Cinder at 2 hits (5.0), 11s Vault, 5.0b Slam (5.0).";
            case SOULREAPER_BOW -> "8s Marks, 11s 34b 7.0 Piercer + 3.0 wallbang splash.";
            default -> "";
        };
    }

    /** Exact numbers/controls, revealed only while holding Shift. */
    public List<String> shiftDetails() {
        List<String> out = new ArrayList<>();
        switch (this) {
            case STORMCALLER_AXE -> {
                out.add("Cooldown: 9s base / 8s Mythic • Two-Handed (no offhand)");
                out.add("Storm Charge: 0-3 (Mythic 0-4); melee adds 1; resets after 10s out of combat.");
                out.add("Arcing Cleave at full charge: 120°, 4.0b (Mythic 4.5b), +3.0 (+3.5 Mythic) in the same swing.");
                out.add("R: 2t cast, 10b cone, 3 targets (Mythic 4), 3.0 + 1.5/charge, 60% chain falloff.");
                out.add("No Tempest Slow or action lock; whiff refunds 100% cooldown.");
                out.add("Mythic 3.0s Afterstorm recast deals 50% of the Tempest primary.");
            }
            case PHANTOM_BLADE -> {
                out.add("Cooldown: 8s base / 7s Mythic • Two-Handed (no offhand)");
                out.add("Shadow Strike: rear or 1.5s post-Blink hit adds +3.5 (+4.5 Mythic) in the same swing.");
                out.add("R: 4t Shadow Blink, 9b target / 6.5b forward (Mythic 10.5b / 8b), lands 1.3b behind.");
                out.add("4s Snapback marker (2t recast); hostile Sunspire refuses Blink (+2s penalty).");
                out.add("Kill: Speed I 2.5s + 40% refund (Mythic 3.5s / 60%), floored at 2.5s.");
                out.add("Mythic: 6t Judgement Slash (2.5b, 4.0 AP) + 3s Cut Scar (1.0 AP) on Snapback.");
            }
            case BLOODFANG_MACE -> {
                out.add("Cooldown: 13s base / 11s Mythic • Two-Handed (no offhand)");
                out.add("3 hits (Mythic 2) brand Cinder; 6t fuse blast 4.0 (5.0 Mythic) in 2.8b (3.2b).");
                out.add("R: 5t Vault telegraph, 8b leap preview, 3.0b headroom; slam 4.5b/5.0b, 4.0/5.0, 1.8b vertical.");
                out.add("Facing shield halves slam damage and zeros push/fire; no post-slam lock.");
                out.add("Fissure 1.0 AP/10t, Slowness I, no fire; Zephyr Updraft cancels Vault for 50% refund.");
                out.add("Mythic adds a Slag Pool on detonation and a ring Fissure around the crater.");
            }
            case SOULREAPER_BOW -> {
                out.add("Cooldown: 13s base / 11s Mythic • Two-Handed bow (no offhand)");
                out.add("Full-draw arrows (>=85%) apply 1 Soul Mark (6s; Mythic 8s, 1.5s Glow, 2s Wither).");
                out.add("2nd mark detonates 3.0 (4.0 Mythic) AP and bounces 1.5 (2.0) within 5b.");
                out.add("R: 6t Soul Piercer windup, 28b (34b), 6.0 (7.0) + 2.5 (3.0)/mark, 0.55x/wall (max 2).");
                out.add("Shields block 60%; obsidian stops; wallbang splash 2.5 (3.0); Mythic Licht Regen x3.");
            }
            case DAWNBREAKER -> {
                out.add("Cooldown: 18s • Two-Handed (no offhand)");
                out.add("3rd hit Radiant Brand: +2.5 in swing, 2.5 burst; heals ally 4.0 or self 1.5.");
                out.add("Smite: +4.0 on undead/bosses; qualifying hit gate 85% and 8t.");
                out.add("R: 6t Sunspire windup, 8s active 4.5b; entry cleanse, ally +2 dmg/+1 armor, bearer +1 armor.");
                out.add("Enemies: 1.5s Slowness II + Glowing, ramping Sunburn 1/2/3 each second.");
                out.add("Right-click to recall (35% refund + 60t Speed I); 3 enemy hits shatter (+4s cooldown).");
            }
            case WHISPERWIND -> {
                out.add("Cooldown: 10s • Two-Handed (no offhand)");
                out.add("Tailwind 0-3: +0.6 dmg and +3% speed per stack (speed capped at +9%).");
                out.add("R: 3t throw Skyward Javelin (18b, 8t flight); entity pin 2.0s / terrain 2.5s.");
                out.add("R again: zip to javelin (1b step-assist); impale 3.5 + 35% cooldown refund.");
                out.add(">=4.0 damage or cobweb/Slowness II interrupts zip; Better Combat range +0.55b.");
                out.add("No 3rd-hit teleport or melee dead zone; zipping is always player-driven.");
            }
            case BLIGHT_SCYTHE -> {
                out.add("Cooldown: 9s • Two-Handed (no offhand)");
                out.add("Tip hits (>=2.0b eye-to-AABB) add +1.5 in the same swing and 1 Blight (max 3).");
                out.add("Harvest Execute under 25% (+4%/stack): 3.0 + 1.5/stack, 8.0 boss cap, 1.5s ICD.");
                out.add("R: 4t windup -> 9t outbound 3.5 -> 5t apex 1.5 -> accelerating return 4.5 AP.");
                out.add("Return applies Wither and Blight; return-only heal 1.5 + 0.75/extra (cap 4.0).");
                out.add("Catch within 1.6b for a flat 30% refund; early R at apex recalls at 1.5x speed.");
            }
            case FORGEHEART -> {
                out.add("No ability cooldown • Utility Relic (1 Combat + 1 Utility cap)");
                out.add("Axe: fells connected trees up to 32 logs.");
                out.add("Pickaxe: auto-smelts iron, copper, and gold ore drops.");
                out.add("Sneak: mine normally (disables fell tree and auto-smelt).");
            }
            case ARCHITECT_SCEPTER -> {
                out.add("Builder tool: does not count toward weapon or utility limit.");
                out.add("Right-Click: Build • Press R: radial menu • Middle-Click: pick block.");
                out.add("Radial menu: shape, size, mode (place/erase/replace), undo/redo, fill corners.");
                out.add("Free in the Competitor quest; rebuyable if lost.");
            }
            case ZEPHYR_BOOTS -> {
                out.add("Cooldowns: Wind Dash 15s (double-jump) • Updraft 12s (R or Shift+R).");
                out.add("Passive: Speed I + full fall-damage immunity.");
                out.add("Double-jump in mid-air (release Space first) for Wind Dash.");
                out.add("Updraft works with a combat relic in main hand; cancels Vault for 50% refund.");
                out.add("Movement bursts share a 1.5s displacement lockout.");
            }
        }
        out.add("Controls: R ability • Shift+R boots/mode • J quests • M map/claims • V voice.");
        out.add("Loadout cap: 1 Combat + 1 Utility • No Ender Chests.");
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
            case STORMCALLER_AXE -> "Mythic Perk: Two-Handed (no offhand) | Charges 0-4 | +3.5 Cleave | 4-target Tempest (3.0 + 1.5/charge) | 3s Afterstorm recast at 50%";
            case PHANTOM_BLADE -> "Mythic Perk: Two-Handed (no offhand) | 7s Shadow Blink (10.5b / 8b forward) | Shadow Strike +4.5 | 3.5s Speed I + 60% refund | 6t Judgement Slash + 3s Cut Scar";
            case BLOODFANG_MACE -> "Mythic Perk: Two-Handed (no offhand) | Cinder at 2 hits (5.0, 6t fuse, 3.2b blast) | 11s Vault | 5.0b Slam (5.0) | Slag Pool + 80t ring Fissure";
            case SOULREAPER_BOW -> "Mythic Perk: Two-Handed bow (no offhand) | Marks last 8s | 11s Soul Piercer (34b, 7.0, 3.0/stack) | 3.0 wallbang splash | Licht Regen x3 arrows";
            default -> "";
        };
    }

    /** Plain-text lines for the normal relic lore component (server-side). */
    public List<String> defaultLoreLines() {
        List<String> out = new ArrayList<>();
        out.add(flavor);
        out.add(description);
        out.add("Passive: " + passiveSummary());
        out.add("Press R: " + activeSummary());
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
        out.add("Passive: " + passiveSummary());
        out.add("Press R: " + activeSummary());
        if (hasRealMythic() && !mythicSummary().isEmpty()) {
            out.add("Mythic: " + mythicSummary());
        }
        if (hasRealMythic() && !mythicPerkLine().isEmpty()) {
            out.add(mythicPerkLine());
        }
        out.add(tradeoff);
        out.add("Stealable in PvP | No Ender Chests | 4-Day Inactivity Reclaim");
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
            out.addAll(shiftDetails());
        } else {
            out.add("Passive: " + passiveSummary());
            out.add("Press R: " + activeSummary());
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
        lore.add(Component.literal("Passive: " + passiveSummary()).withStyle(ChatFormatting.GRAY));
        lore.add(Component.literal("Press R: " + activeSummary()).withStyle(ChatFormatting.AQUA));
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
        lore.add(Component.literal("Passive: " + passiveSummary()).withStyle(ChatFormatting.GRAY));
        lore.add(Component.literal("Press R: " + activeSummary()).withStyle(ChatFormatting.AQUA));
        if (hasRealMythic() && !mythicSummary().isEmpty()) {
            lore.add(Component.literal("Mythic: " + mythicSummary()).withStyle(ChatFormatting.LIGHT_PURPLE));
        }
        if (hasRealMythic() && !mythicPerkLine().isEmpty()) {
            lore.add(Component.literal(mythicPerkLine()).withStyle(ChatFormatting.LIGHT_PURPLE));
        }
        lore.add(Component.literal(tradeoff).withStyle(ChatFormatting.RED));
        lore.add(Component.literal("Stealable in PvP | No Ender Chests | 4-Day Inactivity Reclaim")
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
        if (id == null) return null;
        String normalized = id.toLowerCase().replace(' ', '_').replace("'", "");
        for (RelicType t : values()) {
            String displayKey = t.displayName.toLowerCase().replace(' ', '_').replace("'", "");
            if (t.id.equalsIgnoreCase(id) || displayKey.equals(normalized)) return t;
        }
        return null;
    }
}
