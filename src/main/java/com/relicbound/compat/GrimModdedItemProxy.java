package com.relicbound.compat;

import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.HoeItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MaceItem;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.item.ShovelItem;
import net.minecraft.world.item.TridentItem;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.item.equipment.Equippable;

/**
 * Converts modded native stacks into vanilla-equivalent read-only proxies for
 * GrimAC's PacketEvents conversion layer.
 *
 * <p>GrimAC's {@code Fabric261ConversionUtil.fromFabricItemStack} encodes the
 * native stack with the vanilla codec and decodes it with PacketEvents, which
 * only knows vanilla item/enchantment ids. Any modded id (relic weapons, Zephyr
 * Boots, modded foods/blocks, modded enchantments) throws
 * {@code Can't resolve #... in 'minecraft:item'} and degrades to
 * {@code ItemStack.EMPTY}, leaving GrimAC thinking the player holds AIR while
 * it predicts movement/combat.</p>
 *
 * <p>{@link #proxyForGrim(Object)} substitutes a fresh vanilla stack that
 * preserves the behavioral class GrimAC cares about (mace/bow/shield/armor/
 * food/block/tool/weapon) plus stack count. It NEVER mutates the real player
 * inventory; only the conversion result seen by GrimAC changes. Vanilla items
 * are returned untouched unless they carry a non-minecraft enchantment, in
 * which case only a copy with those un-resolvable entries stripped is used.</p>
 */
public final class GrimModdedItemProxy {
    private static final String MINECRAFT_NAMESPACE = "minecraft";

    private GrimModdedItemProxy() {
    }

    public static Object proxyForGrim(Object stackObj) {
        if (!(stackObj instanceof ItemStack stack) || stack.isEmpty()) {
            return stackObj;
        }
        Identifier itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        boolean vanilla = itemId != null && MINECRAFT_NAMESPACE.equals(itemId.getNamespace());
        if (vanilla) {
            ItemStack cleaned = stripModdedEnchantments(stack);
            return cleaned != null ? cleaned : stack;
        }
        return new ItemStack(proxyItem(stack), stack.getCount());
    }

    private static Item proxyItem(ItemStack stack) {
        Item item = stack.getItem();
        if (item instanceof MaceItem) return Items.MACE;
        if (item instanceof BowItem) return Items.BOW;
        if (item instanceof CrossbowItem) return Items.CROSSBOW;
        if (item instanceof ShieldItem) return Items.SHIELD;
        if (item instanceof TridentItem) return Items.TRIDENT;
        if (item instanceof AxeItem) return Items.NETHERITE_AXE;
        if (item instanceof ShovelItem) return Items.NETHERITE_SHOVEL;
        if (item instanceof HoeItem) return Items.NETHERITE_HOE;
        // Modded gliders (for example Better End's Armored/Crystalite Elytra)
        // carry the vanilla GLIDER component but are not Items.ELYTRA.
        // GrimAC's canGlide() accepts any chest-slot item with GLIDER+EQUIPPABLE,
        // but the proxy must preserve that behavioural class or ElytraD cancels
        // START_FLYING_WITH_ELYTRA and the client can never begin gliding.
        if (stack.has(DataComponents.GLIDER)) return Items.ELYTRA;
        if (stack.has(DataComponents.EQUIPPABLE)) {
            Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
            EquipmentSlot slot = equippable == null ? null : equippable.slot();
            if (slot == EquipmentSlot.HEAD) return Items.NETHERITE_HELMET;
            if (slot == EquipmentSlot.CHEST) return Items.NETHERITE_CHESTPLATE;
            if (slot == EquipmentSlot.LEGS) return Items.NETHERITE_LEGGINGS;
            if (slot == EquipmentSlot.FEET) return Items.NETHERITE_BOOTS;
            return Items.IRON_CHESTPLATE;
        }
        if (stack.has(DataComponents.FOOD) || stack.has(DataComponents.CONSUMABLE)) {
            return Items.APPLE;
        }
        if (item instanceof BlockItem) return Items.STONE;
        if (stack.has(DataComponents.WEAPON)) return Items.NETHERITE_SWORD;
        if (stack.has(DataComponents.TOOL)) return Items.NETHERITE_PICKAXE;
        return Items.STICK;
    }

    /**
     * Returns a copy with non-minecraft enchantments removed, or {@code null}
     * when the stack has no modded enchantments and can be returned as-is.
     */
    private static ItemStack stripModdedEnchantments(ItemStack stack) {
        ItemStack copy = null;
        copy = stripEnchantmentComponent(stack, copy, DataComponents.ENCHANTMENTS);
        copy = stripEnchantmentComponent(stack, copy, DataComponents.STORED_ENCHANTMENTS);
        return copy;
    }

    private static ItemStack stripEnchantmentComponent(ItemStack stack, ItemStack copy,
                                                       net.minecraft.core.component.DataComponentType<ItemEnchantments> type) {
        ItemEnchantments enchantments = stack.get(type);
        if (enchantments == null || enchantments.isEmpty()) return copy;
        boolean hasModded = false;
        for (Holder<Enchantment> holder : enchantments.keySet()) {
            Identifier id = enchantmentId(holder);
            if (id == null || !MINECRAFT_NAMESPACE.equals(id.getNamespace())) {
                hasModded = true;
                break;
            }
        }
        if (!hasModded) return copy;
        if (copy == null) copy = stack.copy();
        ItemEnchantments.Mutable filtered = new ItemEnchantments.Mutable(enchantments);
        filtered.removeIf(holder -> {
            Identifier id = enchantmentId(holder);
            return id == null || !MINECRAFT_NAMESPACE.equals(id.getNamespace());
        });
        copy.set(type, filtered.toImmutable());
        return copy;
    }

    private static Identifier enchantmentId(Holder<Enchantment> holder) {
        if (holder == null) return null;
        return holder.unwrapKey().map(ResourceKey::identifier).orElse(null);
    }
}
