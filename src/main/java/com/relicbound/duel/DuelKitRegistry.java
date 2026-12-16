package com.relicbound.duel;

import com.relicbound.RelicboundMod;
import com.relicbound.relic.RelicboundItems;
import com.relicbound.tournament.TournamentVault;
import com.relicbound.util.JsonSaveQueue;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Unit;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Persists and resolves all duel kits.
 *
 * <p>Custom kits live in {@code config/relicbound/duel_kits.json}. The ten
 * built-in kits are code-generated on first load (and re-added when missing)
 * so a server operator cannot accidentally lose the default ladder, while a
 * customized built-in kit in the file always wins over the generated one.</p>
 *
 * <p>All item data is encoded with {@link TournamentVault}, so a kit can carry
 * enchantments, potions, custom data components, and Relicbound relics without loss.
 * {@link #resolveKitItems(MinecraftServer, DuelKit)} always returns fresh
 * stacks so applying a kit can never hand a player a reference into the
 * registry's cached data.</p>
 */
public class DuelKitRegistry {
    /** Sentinel kit id meaning "keep the player's own inventory". */
    public static final String OWN_INVENTORY_ID = "-";

    public static final String FALLBACK_KIT_ID = "sword";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String CONFIG_FOLDER = "relicbound";
    private static final String FILE_NAME = "duel_kits.json";

    private final Map<String, DuelKit> kits = new LinkedHashMap<>();

    // ------------------------------------------------------------------
    // Persistence
    // ------------------------------------------------------------------

    public synchronized void load(MinecraftServer server) {
        kits.clear();
        Path file = configPath(server);
        boolean seedAll = !Files.exists(file);

        if (!seedAll) {
            try {
                String json = Files.readString(file);
                DuelKit[] loaded = GSON.fromJson(json, DuelKit[].class);
                if (loaded != null) {
                    for (DuelKit kit : loaded) {
                        if (kit == null) continue;
                        kit.normalize();
                        if (!kit.id.isBlank()) kits.put(kit.id, kit);
                    }
                }
                if (kits.isEmpty()) seedAll = true;
            } catch (Exception e) {
                RelicboundMod.LOGGER.error("[Duel] Failed to read duel kits from {}", file, e);
                backupCorrupt(file);
                seedAll = true;
            }
        }

        boolean changed = seedAll;
        for (DuelKit builtIn : buildDefaultKits(server)) {
            if (!kits.containsKey(builtIn.id)) {
                kits.put(builtIn.id, builtIn);
                changed = true;
            }
        }
        if (changed) save(server);
        RelicboundMod.LOGGER.info("[Duel] Loaded {} duel kit(s)", kits.size());
    }

    public synchronized void save(MinecraftServer server) {
        Path file = configPath(server);
        List<DuelKit> ordered = new ArrayList<>(kits.values());
        ordered.sort(Comparator.comparing(k -> k.id));
        if (!JsonSaveQueue.writeNowChecked(file, GSON.toJson(ordered))) {
            RelicboundMod.LOGGER.error("[Duel] Could not write duel kits to {}", file);
        }
    }

    private static Path configPath(MinecraftServer server) {
        try {
            return FabricLoader.getInstance().getConfigDir()
                    .resolve(CONFIG_FOLDER).resolve(FILE_NAME);
        } catch (Throwable ignored) {
            // Unit tests / non-Fabric launchers have no initialized loader.
            return server.getServerDirectory().resolve("config")
                    .resolve(CONFIG_FOLDER).resolve(FILE_NAME);
        }
    }

    private static void backupCorrupt(Path file) {
        try {
            if (!Files.exists(file)) return;
            Files.copy(file, file.resolveSibling(file.getFileName() + ".bak"),
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            RelicboundMod.LOGGER.warn("[Duel] Could not back up unreadable kit file {}", file, e);
        }
    }

    // ------------------------------------------------------------------
    // Lookup
    // ------------------------------------------------------------------

    public synchronized DuelKit getKit(String id) {
        if (id == null) return null;
        return kits.get(DuelKit.normalizeId(id));
    }

    /** Returns the requested kit, or the classic sword kit when it is missing. */
    public synchronized DuelKit getKitOrDefault(String id) {
        DuelKit kit = getKit(id);
        if (kit != null) return kit;
        kit = kits.get(FALLBACK_KIT_ID);
        if (kit != null) return kit;
        return kits.values().stream().findFirst().orElse(null);
    }

    public synchronized Collection<DuelKit> allKits() {
        return List.copyOf(kits.values());
    }

    public synchronized List<String> allKitIds() {
        return kits.keySet().stream().sorted().toList();
    }

    public static boolean isOwnInventory(String kitId) {
        return OWN_INVENTORY_ID.equals(kitId);
    }

    // ------------------------------------------------------------------
    // Mutations
    // ------------------------------------------------------------------

    /**
     * Snapshots the player's full 41-slot inventory. When {@code ownInv} is
     * true the snapshot is stored under {@link #OWN_INVENTORY_ID}; otherwise
     * it becomes a named kit. The same encoded format as built-in kits is used,
     * so armor, offhand and relic components survive a round trip.
     */
    public synchronized DuelKit saveKitFromPlayer(MinecraftServer server, ServerPlayer player,
                                                  String id, boolean ownInv) {
        String requestedId = DuelKit.normalizeId(id);
        boolean own = ownInv || isOwnInventory(requestedId);
        String kitId = own
                ? OWN_INVENTORY_ID
                : (requestedId.isBlank() ? "custom" : requestedId);

        DuelKit kit = new DuelKit(kitId, own ? "Own Inventory" : kitId, iconFor(player));
        for (int slot = 0; slot < DuelKit.SLOT_COUNT; slot++) {
            kit.encodedItems[slot] = TournamentVault.encodeItem(server,
                    player.getInventory().getItem(slot));
        }
        kit.normalize();
        kits.put(kitId, kit);
        save(server);
        return kit;
    }

    public synchronized boolean deleteKit(MinecraftServer server, String id) {
        String kitId = DuelKit.normalizeId(id);
        if (kitId.isBlank() || isOwnInventory(kitId)) return false;
        if (kits.remove(kitId) == null) return false;
        save(server);
        return true;
    }

    private static String iconFor(ServerPlayer player) {
        ItemStack hand = player.getMainHandItem();
        if (hand.isEmpty()) return "minecraft:chest";
        return BuiltInRegistries.ITEM.getKey(hand.getItem()).toString();
    }

    // ------------------------------------------------------------------
    // Applying
    // ------------------------------------------------------------------

    /** Decodes every slot into a brand-new stack array. */
    public ItemStack[] resolveKitItems(MinecraftServer server, DuelKit kit) {
        ItemStack[] items = new ItemStack[DuelKit.SLOT_COUNT];
        String[] encoded = kit == null || kit.encodedItems == null
                ? new String[0] : kit.encodedItems;
        for (int slot = 0; slot < DuelKit.SLOT_COUNT; slot++) {
            String value = slot < encoded.length ? encoded[slot] : "";
            ItemStack decoded = TournamentVault.decodeItem(server, value);
            items[slot] = decoded.isEmpty() ? ItemStack.EMPTY : decoded.copy();
        }
        return items;
    }

    /**
     * Replaces the player's inventory with the kit. {@code layoutPerm} is the
     * player's saved 41-slot arrangement for this kit; an invalid or missing
     * permutation is ignored.
     */
    public void applyKit(MinecraftServer server, ServerPlayer player, DuelKit kit, int[] layoutPerm) {
        if (kit == null) return;
        ItemStack[] items = resolveKitItems(server, kit);
        if (layoutPerm != null && DuelLayoutStore.isValidPermutation(layoutPerm)) {
            items = DuelLayoutStore.applyPermutation(items, layoutPerm);
        }

        player.getInventory().clearContent();
        player.containerMenu.setCarried(ItemStack.EMPTY);
        for (int slot = 0; slot < DuelKit.SLOT_COUNT; slot++) {
            player.getInventory().setItem(slot, items[slot]);
        }
        player.getInventory().setSelectedSlot(0);
        player.getInventory().setChanged();
        player.containerMenu.broadcastChanges();
    }

    // ------------------------------------------------------------------
    // Built-in kits
    // ------------------------------------------------------------------

    private static List<DuelKit> buildDefaultKits(MinecraftServer server) {
        List<DuelKit> defaults = new ArrayList<>(10);
        defaults.add(buildSword(server));
        defaults.add(buildAxe(server));
        defaults.add(buildNethpot(server));
        defaults.add(buildUhc(server));
        defaults.add(buildMace(server));
        defaults.add(buildCrystal(server));
        defaults.add(buildSumo(server));
        defaults.add(buildCombo(server));
        defaults.add(buildIron(server));
        defaults.add(buildRelics(server));
        return defaults;
    }

    private static DuelKit buildSword(MinecraftServer server) {
        KitBuilder kit = new KitBuilder(server, "sword", "Sword", "minecraft:diamond_sword");
        kit.main(0, ench(server, new ItemStack(Items.DIAMOND_SWORD),
                Map.of(Enchantments.SHARPNESS, 3, Enchantments.UNBREAKING, 3)));
        kit.main(1, new ItemStack(Items.GOLDEN_APPLE, 6));
        kit.main(2, new ItemStack(Items.ENDER_PEARL, 4));
        kit.main(3, potion(Items.POTION, Potions.STRONG_SWIFTNESS));
        kit.main(4, new ItemStack(Items.COOKED_BEEF, 16));
        kit.diamondArmor(server, 2, 3);
        return kit.build();
    }

    private static DuelKit buildAxe(MinecraftServer server) {
        KitBuilder kit = new KitBuilder(server, "axe", "Axe", "minecraft:diamond_axe");
        kit.main(0, ench(server, new ItemStack(Items.DIAMOND_SWORD),
                Map.of(Enchantments.SHARPNESS, 3, Enchantments.UNBREAKING, 3)));
        kit.main(1, ench(server, new ItemStack(Items.DIAMOND_AXE),
                Map.of(Enchantments.SHARPNESS, 3, Enchantments.UNBREAKING, 3)));
        kit.main(2, new ItemStack(Items.SHIELD));
        kit.main(3, new ItemStack(Items.CROSSBOW));
        kit.main(4, new ItemStack(Items.ARROW, 16));
        kit.main(5, new ItemStack(Items.GOLDEN_APPLE, 6));
        kit.main(6, new ItemStack(Items.COOKED_BEEF, 16));
        kit.diamondArmor(server, 2, 3);
        return kit.build();
    }

    private static DuelKit buildNethpot(MinecraftServer server) {
        KitBuilder kit = new KitBuilder(server, "nethpot", "Netherite Pot", "minecraft:netherite_sword");
        kit.main(0, ench(server, new ItemStack(Items.NETHERITE_SWORD),
                Map.of(Enchantments.SHARPNESS, 5, Enchantments.FIRE_ASPECT, 2,
                        Enchantments.UNBREAKING, 3)));
        kit.main(1, potion(Items.SPLASH_POTION, Potions.STRONG_HEALING));
        kit.main(2, potion(Items.SPLASH_POTION, Potions.STRONG_HEALING));
        kit.main(3, potion(Items.SPLASH_POTION, Potions.STRONG_HEALING));
        kit.main(4, potion(Items.POTION, Potions.STRONG_SWIFTNESS));
        kit.main(5, potion(Items.POTION, Potions.LONG_FIRE_RESISTANCE));
        kit.main(6, new ItemStack(Items.ENDER_PEARL, 16));
        kit.main(7, new ItemStack(Items.GOLDEN_APPLE, 12));
        kit.main(8, new ItemStack(Items.TOTEM_OF_UNDYING));
        kit.main(9, new ItemStack(Items.EXPERIENCE_BOTTLE, 64));
        kit.netheriteArmor(server, 4, 3);
        return kit.build();
    }

    private static DuelKit buildUhc(MinecraftServer server) {
        KitBuilder kit = new KitBuilder(server, "uhc", "UHC", "minecraft:golden_apple");
        kit.main(0, ench(server, new ItemStack(Items.DIAMOND_SWORD),
                Map.of(Enchantments.SHARPNESS, 3, Enchantments.UNBREAKING, 3)));
        kit.main(1, ench(server, new ItemStack(Items.BOW),
                Map.of(Enchantments.POWER, 3, Enchantments.UNBREAKING, 3)));
        kit.main(2, new ItemStack(Items.ARROW, 32));
        kit.main(3, new ItemStack(Items.GOLDEN_APPLE, 8));
        kit.main(4, new ItemStack(Items.LAVA_BUCKET));
        kit.main(5, new ItemStack(Items.LAVA_BUCKET));
        kit.main(6, new ItemStack(Items.WATER_BUCKET));
        kit.main(7, new ItemStack(Items.WATER_BUCKET));
        kit.main(8, ench(server, new ItemStack(Items.DIAMOND_PICKAXE),
                Map.of(Enchantments.EFFICIENCY, 3, Enchantments.UNBREAKING, 3)));
        kit.main(9, ench(server, new ItemStack(Items.DIAMOND_AXE),
                Map.of(Enchantments.SHARPNESS, 3, Enchantments.UNBREAKING, 3)));
        kit.main(10, new ItemStack(Items.COBBLESTONE, 64));
        kit.main(11, new ItemStack(Items.OAK_PLANKS, 64));
        kit.main(12, new ItemStack(Items.COBWEB, 8));
        kit.diamondArmor(server, 2, 3);
        kit.characteristic(DuelCharacteristic.UHC);
        kit.allowBuilding();
        return kit.build();
    }

    private static DuelKit buildMace(MinecraftServer server) {
        KitBuilder kit = new KitBuilder(server, "mace", "Mace", "minecraft:mace");
        kit.main(0, ench(server, new ItemStack(Items.NETHERITE_SWORD),
                Map.of(Enchantments.SHARPNESS, 5, Enchantments.UNBREAKING, 3)));
        kit.main(1, ench(server, new ItemStack(Items.MACE),
                Map.of(Enchantments.WIND_BURST, 2, Enchantments.DENSITY, 5)));
        kit.main(2, new ItemStack(Items.WIND_CHARGE, 32));
        kit.main(3, new ItemStack(Items.ELYTRA));
        kit.main(4, new ItemStack(Items.ENDER_PEARL, 8));
        kit.main(5, new ItemStack(Items.GOLDEN_APPLE, 6));
        kit.main(6, new ItemStack(Items.TOTEM_OF_UNDYING));
        kit.main(7, new ItemStack(Items.COOKED_BEEF, 16));
        kit.diamondArmor(server, 3, 3);
        return kit.build();
    }

    private static DuelKit buildCrystal(MinecraftServer server) {
        KitBuilder kit = new KitBuilder(server, "crystal", "Crystal", "minecraft:end_crystal");
        kit.main(0, ench(server, new ItemStack(Items.NETHERITE_SWORD),
                Map.of(Enchantments.SHARPNESS, 5, Enchantments.UNBREAKING, 3)));
        kit.main(1, new ItemStack(Items.OBSIDIAN, 64));
        kit.main(2, new ItemStack(Items.END_CRYSTAL, 32));
        kit.main(3, new ItemStack(Items.RESPAWN_ANCHOR, 16));
        kit.main(4, new ItemStack(Items.GLOWSTONE, 32));
        kit.main(5, new ItemStack(Items.TOTEM_OF_UNDYING));
        kit.main(6, new ItemStack(Items.TOTEM_OF_UNDYING));
        kit.main(7, new ItemStack(Items.ENDER_PEARL, 16));
        kit.main(8, new ItemStack(Items.GOLDEN_APPLE, 16));
        kit.main(9, ench(server, new ItemStack(Items.DIAMOND_PICKAXE),
                Map.of(Enchantments.EFFICIENCY, 3, Enchantments.UNBREAKING, 3)));
        kit.main(10, new ItemStack(Items.OBSIDIAN, 64));
        kit.main(11, new ItemStack(Items.GLOWSTONE, 32));
        kit.netheriteArmor(server, 4, 3);
        kit.offhand(new ItemStack(Items.TOTEM_OF_UNDYING));
        kit.allowBuilding();
        return kit.build();
    }

    private static DuelKit buildSumo(MinecraftServer server) {
        KitBuilder kit = new KitBuilder(server, "sumo", "Sumo", "minecraft:slime_ball");
        kit.main(0, ench(server, new ItemStack(Items.STICK),
                Map.of(Enchantments.KNOCKBACK, 2)));
        kit.main(1, new ItemStack(Items.COOKED_BEEF, 8));
        kit.characteristic(DuelCharacteristic.SUMO);
        kit.characteristic(DuelCharacteristic.HUNGER);
        kit.characteristic(DuelCharacteristic.ROUNDS3);
        kit.arenaSpecific("sumo_ring");
        return kit.build();
    }

    private static DuelKit buildCombo(MinecraftServer server) {
        KitBuilder kit = new KitBuilder(server, "combo", "Combo", "minecraft:enchanted_golden_apple");
        kit.main(0, ench(server, new ItemStack(Items.DIAMOND_SWORD),
                Map.of(Enchantments.SHARPNESS, 4, Enchantments.UNBREAKING, 3)));
        kit.main(1, new ItemStack(Items.ENCHANTED_GOLDEN_APPLE, 2));
        kit.main(2, potion(Items.POTION, Potions.STRONG_STRENGTH));
        kit.main(3, potion(Items.POTION, Potions.STRONG_SWIFTNESS));
        kit.main(4, unbreakable(new ItemStack(Items.DIAMOND_HELMET)));
        kit.main(5, unbreakable(new ItemStack(Items.DIAMOND_CHESTPLATE)));
        kit.main(6, unbreakable(new ItemStack(Items.DIAMOND_LEGGINGS)));
        kit.main(7, unbreakable(new ItemStack(Items.DIAMOND_BOOTS)));
        kit.main(8, new ItemStack(Items.COOKED_BEEF, 16));
        kit.main(9, new ItemStack(Items.GOLDEN_APPLE, 6));
        kit.armor(unbreakable(new ItemStack(Items.DIAMOND_BOOTS)),
                unbreakable(new ItemStack(Items.DIAMOND_LEGGINGS)),
                unbreakable(new ItemStack(Items.DIAMOND_CHESTPLATE)),
                unbreakable(new ItemStack(Items.DIAMOND_HELMET)));
        kit.characteristic(DuelCharacteristic.COMBO);
        kit.characteristic(DuelCharacteristic.HUNGER);
        return kit.build();
    }

    private static DuelKit buildIron(MinecraftServer server) {
        KitBuilder kit = new KitBuilder(server, "iron", "Iron", "minecraft:iron_sword");
        kit.main(0, new ItemStack(Items.IRON_SWORD));
        kit.main(1, new ItemStack(Items.BOW));
        kit.main(2, new ItemStack(Items.ARROW, 16));
        kit.main(3, new ItemStack(Items.GOLDEN_APPLE, 4));
        kit.main(4, new ItemStack(Items.COOKED_BEEF, 16));
        kit.armor(new ItemStack(Items.IRON_BOOTS), new ItemStack(Items.IRON_LEGGINGS),
                new ItemStack(Items.IRON_CHESTPLATE), new ItemStack(Items.IRON_HELMET));
        return kit.build();
    }

    private static DuelKit buildRelics(MinecraftServer server) {
        KitBuilder kit = new KitBuilder(server, "relics", "Relics", "relicbound:phantom_blade");
        Item blade = RelicboundItems.PHANTOM_BLADE != null ? RelicboundItems.PHANTOM_BLADE : Items.DIAMOND_SWORD;
        Item boots = RelicboundItems.ZEPHYR_BOOTS != null ? RelicboundItems.ZEPHYR_BOOTS : Items.DIAMOND_BOOTS;
        kit.main(0, new ItemStack(blade));
        kit.main(1, new ItemStack(Items.GOLDEN_APPLE, 8));
        kit.main(2, new ItemStack(Items.ENDER_PEARL, 8));
        kit.main(3, new ItemStack(Items.COOKED_BEEF, 16));
        kit.armor(
                ench(server, new ItemStack(boots),
                        Map.of(Enchantments.PROTECTION, 2, Enchantments.UNBREAKING, 2)),
                ench(server, new ItemStack(Items.DIAMOND_LEGGINGS),
                        Map.of(Enchantments.PROTECTION, 2, Enchantments.UNBREAKING, 2)),
                ench(server, new ItemStack(Items.DIAMOND_CHESTPLATE),
                        Map.of(Enchantments.PROTECTION, 2, Enchantments.UNBREAKING, 2)),
                ench(server, new ItemStack(Items.DIAMOND_HELMET),
                        Map.of(Enchantments.PROTECTION, 2, Enchantments.UNBREAKING, 2)));
        kit.relicKit();
        kit.characteristic(DuelCharacteristic.HUNGER);
        return kit.build();
    }

    // ------------------------------------------------------------------
    // Item helpers
    // ------------------------------------------------------------------

    private static ItemStack unbreakable(ItemStack stack) {
        stack.set(DataComponents.UNBREAKABLE, Unit.INSTANCE);
        return stack;
    }

    private static ItemStack potion(Item item, Holder<Potion> potion) {
        ItemStack stack = new ItemStack(item);
        stack.set(DataComponents.POTION_CONTENTS, new PotionContents(potion));
        return stack;
    }

    private static ItemStack ench(MinecraftServer server, ItemStack stack,
                                  Map<ResourceKey<Enchantment>, Integer> levels) {
        ItemEnchantments.Mutable mutable = new ItemEnchantments.Mutable(
                stack.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY));
        for (Map.Entry<ResourceKey<Enchantment>, Integer> entry : levels.entrySet()) {
            Holder<Enchantment> holder = server.registryAccess()
                    .lookupOrThrow(Registries.ENCHANTMENT)
                    .getOrThrow(entry.getKey());
            mutable.set(holder, entry.getValue());
        }
        stack.set(DataComponents.ENCHANTMENTS, mutable.toImmutable());
        return stack;
    }

    /** Small fluent builder that keeps slot indexes readable in one place. */
    private static final class KitBuilder {
        private final MinecraftServer server;
        private final DuelKit kit;
        private final ItemStack[] slots = new ItemStack[DuelKit.SLOT_COUNT];

        KitBuilder(MinecraftServer server, String id, String name, String icon) {
            this.server = server;
            this.kit = new DuelKit(id, name, icon);
        }

        KitBuilder main(int slot, ItemStack stack) {
            return slot(slot, stack);
        }

        KitBuilder slot(int slot, ItemStack stack) {
            if (slot >= 0 && slot < DuelKit.SLOT_COUNT) slots[slot] = stack;
            return this;
        }

        KitBuilder armor(ItemStack boots, ItemStack leggings, ItemStack chestplate, ItemStack helmet) {
            slot(DuelKit.BOOTS_SLOT, boots);
            slot(DuelKit.LEGGINGS_SLOT, leggings);
            slot(DuelKit.CHESTPLATE_SLOT, chestplate);
            slot(DuelKit.HELMET_SLOT, helmet);
            return this;
        }

        KitBuilder diamondArmor(MinecraftServer server, int protection, int unbreaking) {
            return armor(
                    ench(server, new ItemStack(Items.DIAMOND_BOOTS),
                            Map.of(Enchantments.PROTECTION, protection,
                                    Enchantments.UNBREAKING, unbreaking)),
                    ench(server, new ItemStack(Items.DIAMOND_LEGGINGS),
                            Map.of(Enchantments.PROTECTION, protection,
                                    Enchantments.UNBREAKING, unbreaking)),
                    ench(server, new ItemStack(Items.DIAMOND_CHESTPLATE),
                            Map.of(Enchantments.PROTECTION, protection,
                                    Enchantments.UNBREAKING, unbreaking)),
                    ench(server, new ItemStack(Items.DIAMOND_HELMET),
                            Map.of(Enchantments.PROTECTION, protection,
                                    Enchantments.UNBREAKING, unbreaking)));
        }

        KitBuilder netheriteArmor(MinecraftServer server, int protection, int unbreaking) {
            return armor(
                    ench(server, new ItemStack(Items.NETHERITE_BOOTS),
                            Map.of(Enchantments.PROTECTION, protection,
                                    Enchantments.UNBREAKING, unbreaking)),
                    ench(server, new ItemStack(Items.NETHERITE_LEGGINGS),
                            Map.of(Enchantments.PROTECTION, protection,
                                    Enchantments.UNBREAKING, unbreaking)),
                    ench(server, new ItemStack(Items.NETHERITE_CHESTPLATE),
                            Map.of(Enchantments.PROTECTION, protection,
                                    Enchantments.UNBREAKING, unbreaking)),
                    ench(server, new ItemStack(Items.NETHERITE_HELMET),
                            Map.of(Enchantments.PROTECTION, protection,
                                    Enchantments.UNBREAKING, unbreaking)));
        }

        KitBuilder offhand(ItemStack stack) {
            return slot(DuelKit.OFFHAND_SLOT, stack);
        }

        KitBuilder characteristic(DuelCharacteristic characteristic) {
            kit.characteristics.add(characteristic);
            return this;
        }

        KitBuilder arenaSpecific(String... arenaIds) {
            kit.arenaSpecific = true;
            kit.boundArenas.addAll(Set.of(arenaIds));
            return this;
        }

        KitBuilder allowBuilding() {
            kit.allowBuilding = true;
            return this;
        }

        KitBuilder relicKit() {
            kit.relicKit = true;
            return this;
        }

        DuelKit build() {
            for (int i = 0; i < DuelKit.SLOT_COUNT; i++) {
                kit.encodedItems[i] = TournamentVault.encodeItem(server, slots[i]);
            }
            kit.normalize();
            return kit;
        }
    }
}
