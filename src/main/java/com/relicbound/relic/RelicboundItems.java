package com.relicbound.relic;
import com.relicbound.RelicboundMod;

import net.minecraft.ChatFormatting;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.MaceItem;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.ToolMaterial;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.Weapon;
import net.minecraft.world.item.equipment.ArmorMaterials;
import net.minecraft.world.item.equipment.ArmorType;
import net.minecraft.world.item.equipment.Equippable;
import net.minecraft.world.item.equipment.EquipmentAsset;
import net.minecraft.world.item.equipment.EquipmentAssets;

import java.util.List;
import java.util.function.Function;

public final class RelicboundItems {
    public static Item STORMCALLER_AXE;
    public static Item PHANTOM_BLADE;
    public static Item BLOODFANG_MACE;
    public static Item SOULREAPER_BOW;
    public static Item DAWNBREAKER;
    public static Item WHISPERWIND;
    public static Item BLIGHT_SCYTHE;
    public static Item FORGEHEART;
    public static Item ARCHITECTS_SCEPTER;
    public static Item ZEPHYR_BOOTS;
    public static Item RELIC_SHARD;
    public static Item BOSS_SUMMON_TOTEM;

    /**
     * Dedicated boot armor layers so the Terraspark reskin can swap the worn
     * texture without touching the Netherite armor/toughness/knockback
     * attributes. Both keys point at {@code assets/relicbound/equipment/}.
     */
    public static final ResourceKey<EquipmentAsset> ZEPHYR_EQUIPMENT_ASSET =
            ResourceKey.create(EquipmentAssets.ROOT_ID,
                    Identifier.fromNamespaceAndPath("relicbound", "zephyr_boots"));
    public static final ResourceKey<EquipmentAsset> TERRASPARK_EQUIPMENT_ASSET =
            ResourceKey.create(EquipmentAssets.ROOT_ID,
                    Identifier.fromNamespaceAndPath("relicbound", "terraspark_boots"));

    /** Builds the shared FEET {@link Equippable} component for a boot asset. */
    public static Equippable equippableBoots(ResourceKey<EquipmentAsset> asset) {
        return Equippable.builder(EquipmentSlot.FEET)
                .setEquipSound(ArmorMaterials.NETHERITE.equipSound())
                .setAsset(asset)
                .build();
    }

    // 4 Mythic Server-Unique Variants (1 of each on the entire server)
    public static Item MYTHIC_ARCANITE_REAPER;
    public static Item MYTHIC_PHANTOM_BLADE;
    public static Item MYTHIC_BLACKHAND;
    public static Item MYTHIC_SOULREAPER_BOW;

    public static void register() {
        STORMCALLER_AXE = registerItem("stormcaller_axe",
                props -> new Item(relicLore(props.axe(ToolMaterial.NETHERITE, 6.0f, -2.7f)
                        .rarity(Rarity.EPIC).fireResistant(), RelicType.STORMCALLER_AXE)));
        PHANTOM_BLADE = registerItem("phantom_blade",
                props -> new Item(relicLore(props.sword(ToolMaterial.NETHERITE, 4.0f, -2.2f)
                        .rarity(Rarity.EPIC).fireResistant(), RelicType.PHANTOM_BLADE)));
        BLOODFANG_MACE = registerItem("bloodfang_mace",
                props -> new MaceItem(relicLore(props.durability(1400).enchantable(15).rarity(Rarity.EPIC)
                        .component(DataComponents.TOOL, MaceItem.createToolProperties())
                        .attributes(ItemAttributeModifiers.builder()
                                .add(Attributes.ATTACK_DAMAGE, new AttributeModifier(
                                        Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "blackhand_damage"),
                                        8.5, AttributeModifier.Operation.ADD_VALUE), EquipmentSlotGroup.MAINHAND)
                                .add(Attributes.ATTACK_SPEED, new AttributeModifier(
                                        Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "blackhand_speed"),
                                        -2.9, AttributeModifier.Operation.ADD_VALUE), EquipmentSlotGroup.MAINHAND)
                                .build())
                        .component(DataComponents.WEAPON, new Weapon(1))
                        .fireResistant(), RelicType.BLOODFANG_MACE)));
        SOULREAPER_BOW = registerItem("soulreaper_bow",
                props -> new BowItem(relicLore(props.durability(1200).enchantable(15).rarity(Rarity.EPIC)
                        .fireResistant(), RelicType.SOULREAPER_BOW)));
        DAWNBREAKER = registerItem("dawnbreaker",
                props -> new Item(relicLore(props.sword(ToolMaterial.NETHERITE, 4.0f, -2.3f)
                        .rarity(Rarity.EPIC).fireResistant(), RelicType.DAWNBREAKER)));
        WHISPERWIND = registerItem("whisperwind",
                props -> new Item(relicLore(props.sword(ToolMaterial.NETHERITE, 3.0f, -2.55f)
                        .rarity(Rarity.EPIC).fireResistant(), RelicType.WHISPERWIND)));
        BLIGHT_SCYTHE = registerItem("blight_scythe",
                props -> new Item(relicLore(props.sword(ToolMaterial.NETHERITE, 3.5f, -2.4f)
                        .rarity(Rarity.EPIC).fireResistant(), RelicType.BLIGHT_SCYTHE)));
        FORGEHEART = registerItem("forgeheart", props -> new MultitoolItem(relicLore(props
                .durability(3500)
                .enchantable(15)
                .attributes(ItemAttributeModifiers.builder()
                        .add(Attributes.ATTACK_DAMAGE, new AttributeModifier(
                                Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "forgeheart_damage"),
                                2.0, AttributeModifier.Operation.ADD_VALUE), EquipmentSlotGroup.MAINHAND)
                        .add(Attributes.ATTACK_SPEED, new AttributeModifier(
                                Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "forgeheart_speed"),
                                -2.8, AttributeModifier.Operation.ADD_VALUE), EquipmentSlotGroup.MAINHAND)
                        .build())
                .rarity(Rarity.EPIC).fireResistant(), RelicType.FORGEHEART)));
        ARCHITECTS_SCEPTER = registerItem("architects_scepter",
                props -> new Item(relicLore(props.stacksTo(1).rarity(Rarity.EPIC).fireResistant(),
                        RelicType.ARCHITECT_SCEPTER)));
        ZEPHYR_BOOTS = registerItem("zephyr_boots",
                props -> new Item(relicLore(props.humanoidArmor(ArmorMaterials.NETHERITE, ArmorType.BOOTS)
                        // Keep Netherite armor/toughness/knockback attributes, but
                        // point the worn layer at our own boots asset so the
                        // Terraspark reskin can swap textures cleanly.
                        .component(DataComponents.EQUIPPABLE, equippableBoots(ZEPHYR_EQUIPMENT_ASSET))
                        .rarity(Rarity.EPIC).fireResistant(), RelicType.ZEPHYR_BOOTS)));
        RELIC_SHARD = registerItem("relic_shard",
                props -> new Item(customLore(props.stacksTo(64).rarity(Rarity.RARE).fireResistant(),
                        new ItemLore(List.of(
                                Component.literal("A rare fragment of Relicbound relics.")
                                        .withStyle(ChatFormatting.GRAY),
                                Component.literal("Collect shards, then run /relics craft <relic>")
                                        .withStyle(ChatFormatting.GRAY),
                                Component.literal("to forge the relic you actually want!")
                                        .withStyle(ChatFormatting.GRAY))))));
        BOSS_SUMMON_TOTEM = registerItem("boss_summon_totem",
                props -> new Item(customLore(props.stacksTo(1).rarity(Rarity.EPIC).fireResistant(),
                        new ItemLore(List.of(
                                Component.literal("Right-click in the Overworld to summon")
                                        .withStyle(ChatFormatting.GOLD),
                                Component.literal("a Boss Raid at your location.")
                                        .withStyle(ChatFormatting.GOLD),
                                Component.literal("Craft it with /relics craft totem")
                                        .withStyle(ChatFormatting.LIGHT_PURPLE))))));

        // Mythic Server-Unique Variants (slightly enhanced base stats + gilded 3D models)
        MYTHIC_ARCANITE_REAPER = registerItem("mythic_arcanite_reaper",
                props -> new Item(mythicLore(props.axe(ToolMaterial.NETHERITE, 7.0f, -2.6f)
                        .rarity(Rarity.EPIC).fireResistant(), RelicType.STORMCALLER_AXE)));
        MYTHIC_PHANTOM_BLADE = registerItem("mythic_phantom_blade",
                props -> new Item(mythicLore(props.sword(ToolMaterial.NETHERITE, 5.0f, -2.15f)
                        .rarity(Rarity.EPIC).fireResistant(), RelicType.PHANTOM_BLADE)));
        MYTHIC_BLACKHAND = registerItem("mythic_blackhand",
                props -> new MaceItem(mythicLore(props.durability(2000).enchantable(15).rarity(Rarity.EPIC)
                        .component(DataComponents.TOOL, MaceItem.createToolProperties())
                        .attributes(ItemAttributeModifiers.builder()
                                .add(Attributes.ATTACK_DAMAGE, new AttributeModifier(
                                        Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "mythic_blackhand_damage"),
                                        9.5, AttributeModifier.Operation.ADD_VALUE), EquipmentSlotGroup.MAINHAND)
                                .add(Attributes.ATTACK_SPEED, new AttributeModifier(
                                        Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "mythic_blackhand_speed"),
                                        -2.85, AttributeModifier.Operation.ADD_VALUE), EquipmentSlotGroup.MAINHAND)
                                .build())
                        .component(DataComponents.WEAPON, new Weapon(1))
                        .fireResistant(), RelicType.BLOODFANG_MACE)));
        MYTHIC_SOULREAPER_BOW = registerItem("mythic_soulreaper_bow",
                props -> new BowItem(mythicLore(props.durability(1800).enchantable(15).rarity(Rarity.EPIC)
                        .fireResistant(), RelicType.SOULREAPER_BOW)));
    }

    /** Applies the shared normal-relic lore and glint defaults at registration. */
    private static Item.Properties relicLore(Item.Properties props, RelicType type) {
        return props.component(DataComponents.LORE, type.defaultLore())
                .component(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
    }

    /** Applies the shared Mythic lore (including perk line) and glint defaults. */
    private static Item.Properties mythicLore(Item.Properties props, RelicType base) {
        return props.component(DataComponents.LORE, base.mythicLore())
                .component(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
    }

    /** Applies explicit lore (shard/totem) plus the shared glint default. */
    private static Item.Properties customLore(Item.Properties props, ItemLore lore) {
        return props.component(DataComponents.LORE, lore)
                .component(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
    }

    private static Item registerItem(String name, Function<Item.Properties, Item> factory) {
        Identifier id = Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, name);
        ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, id);
        Item item = factory.apply(new Item.Properties().setId(key));
        return Registry.register(BuiltInRegistries.ITEM, key, item);
    }

    private RelicboundItems() {}
}
