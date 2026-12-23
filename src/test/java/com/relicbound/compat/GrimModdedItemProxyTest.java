package com.relicbound.compat;

import com.relicbound.relic.RelicboundItems;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the vanilla proxy mapping that keeps GrimAC's PacketEvents
 * conversion from turning every modded relic into AIR.
 */
class GrimModdedItemProxyTest {

    @BeforeAll
    static void bootstrap() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // Plain JUnit Bootstrap skips the server resource-manager component
        // binding pass; give every vanilla item an empty component prototype
        // so ItemStack construction works in unit tests.
        for (Item item : BuiltInRegistries.ITEM) {
            if (item != null && !item.builtInRegistryHolder().areComponentsBound()) {
                item.builtInRegistryHolder().bindComponents(
                        net.minecraft.core.component.DataComponentMap.EMPTY);
            }
        }
        if (RelicboundItems.BLOODFANG_MACE == null) {
            // Bootstrap freezes BuiltInRegistries; temporarily unfreeze every
            // mapped registry (item/tool property factories query BLOCK during
            // construction too) so the real relic items can be registered
            // exactly as the mod does at runtime, then restore frozen flags.
            java.util.IdentityHashMap<Object, Boolean> previousFrozen = new java.util.IdentityHashMap<>();
            java.util.IdentityHashMap<Object, Object> previousIntrusive = new java.util.IdentityHashMap<>();
            for (Object registryObj : BuiltInRegistries.REGISTRY) {
                try {
                    Field frozen = findField(registryObj.getClass(), "frozen");
                    frozen.setAccessible(true);
                    previousFrozen.put(registryObj, frozen.getBoolean(registryObj));
                    frozen.setBoolean(registryObj, false);
                    Field intrusive = findField(registryObj.getClass(),
                            "unregisteredIntrusiveHolders");
                    intrusive.setAccessible(true);
                    previousIntrusive.put(registryObj, intrusive.get(registryObj));
                    intrusive.set(registryObj, new java.util.IdentityHashMap<>());
                } catch (ReflectiveOperationException ignored) {
                    // Non-mapped registry implementation; nothing to unfreeze.
                }
            }
            try {
                RelicboundItems.register();
                bindComponents();
            } finally {
                for (var entry : previousFrozen.entrySet()) {
                    Field frozen = findField(entry.getKey().getClass(), "frozen");
                    frozen.setAccessible(true);
                    frozen.setBoolean(entry.getKey(), entry.getValue());
                    Field intrusive = findField(entry.getKey().getClass(),
                            "unregisteredIntrusiveHolders");
                    intrusive.setAccessible(true);
                    intrusive.set(entry.getKey(), previousIntrusive.get(entry.getKey()));
                }
            }
        }
    }

    /**
     * Unit tests run after Bootstrap froze registries, so the normal
     * data-component binding pass never sees the late-registered relic items.
     * Bind the component shapes the proxy inspects directly.
     */
    private static void bindComponents() {
        net.minecraft.core.component.DataComponentMap empty =
                net.minecraft.core.component.DataComponentMap.EMPTY;
        bind(RelicboundItems.BLOODFANG_MACE, empty);
        bind(RelicboundItems.MYTHIC_BLACKHAND, empty);
        bind(RelicboundItems.SOULREAPER_BOW, empty);
        bind(RelicboundItems.MYTHIC_SOULREAPER_BOW, empty);
        bind(RelicboundItems.ARCHITECTS_SCEPTER, empty);
        bind(RelicboundItems.RELIC_SHARD, empty);
        bind(RelicboundItems.BOSS_SUMMON_TOTEM, empty);
        bind(RelicboundItems.ZEPHYR_BOOTS, net.minecraft.core.component.DataComponentMap.builder()
                .set(net.minecraft.core.component.DataComponents.EQUIPPABLE,
                        new net.minecraft.world.item.equipment.Equippable(
                                net.minecraft.world.entity.EquipmentSlot.FEET,
                                null, java.util.Optional.empty(), java.util.Optional.empty(),
                                java.util.Optional.empty(), false, false, false, false, false,
                                null))
                .build());
        var sword = net.minecraft.core.component.DataComponentMap.builder()
                .set(net.minecraft.core.component.DataComponents.WEAPON,
                        new net.minecraft.world.item.component.Weapon(1))
                .build();
        for (Item item : java.util.List.of(
                RelicboundItems.PHANTOM_BLADE, RelicboundItems.DAWNBREAKER,
                RelicboundItems.WHISPERWIND, RelicboundItems.BLIGHT_SCYTHE,
                RelicboundItems.MYTHIC_PHANTOM_BLADE)) {
            bind(item, sword);
        }
        var tool = net.minecraft.core.component.DataComponentMap.builder()
                .set(net.minecraft.core.component.DataComponents.TOOL,
                        net.minecraft.world.item.MaceItem.createToolProperties())
                .build();
        for (Item item : java.util.List.of(
                RelicboundItems.STORMCALLER_AXE, RelicboundItems.MYTHIC_ARCANITE_REAPER,
                RelicboundItems.FORGEHEART)) {
            bind(item, tool);
        }
    }

    private static void bind(Item item, net.minecraft.core.component.DataComponentMap components) {
        item.builtInRegistryHolder().bindComponents(components);
    }

    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                // Walk up to MappedRegistry.
            }
        }
        throw new NoSuchFieldException(name);
    }

    @Test
    void vanillaItemsAndEmptyOrForeignObjectsPassThroughUnchanged() {
        ItemStack vanilla = new ItemStack(Items.DIAMOND_SWORD);
        assertSame(vanilla, GrimModdedItemProxy.proxyForGrim(vanilla));
        assertSame(vanilla, GrimModdedItemProxy.proxyForGrim((Object) vanilla));

        ItemStack empty = ItemStack.EMPTY;
        assertSame(empty, GrimModdedItemProxy.proxyForGrim(empty));

        Object foreign = new Object();
        assertSame(foreign, GrimModdedItemProxy.proxyForGrim(foreign));
        assertSame(null, GrimModdedItemProxy.proxyForGrim(null));
    }

    @Test
    void blackhandMacesProxyToVanillaMace() {
        assertProxy(RelicboundItems.BLOODFANG_MACE, Items.MACE);
        assertProxy(RelicboundItems.MYTHIC_BLACKHAND, Items.MACE);
    }

    @Test
    void soulreaperBowsProxyToVanillaBow() {
        assertProxy(RelicboundItems.SOULREAPER_BOW, Items.BOW);
        assertProxy(RelicboundItems.MYTHIC_SOULREAPER_BOW, Items.BOW);
    }

    @Test
    void zephyrBootsProxyToNetheriteBoots() {
        assertProxy(RelicboundItems.ZEPHYR_BOOTS, Items.NETHERITE_BOOTS);
    }

    @Test
    void otherRelicWeaponsAndItemsProxyToBehavioralVanillaItems() {
        assertProxy(RelicboundItems.PHANTOM_BLADE, Items.NETHERITE_SWORD);
        assertProxy(RelicboundItems.DAWNBREAKER, Items.NETHERITE_SWORD);
        assertProxy(RelicboundItems.WHISPERWIND, Items.NETHERITE_SWORD);
        assertProxy(RelicboundItems.BLIGHT_SCYTHE, Items.NETHERITE_SWORD);
        assertProxy(RelicboundItems.STORMCALLER_AXE, Items.NETHERITE_PICKAXE);
        assertProxy(RelicboundItems.MYTHIC_ARCANITE_REAPER, Items.NETHERITE_PICKAXE);
        assertProxy(RelicboundItems.ARCHITECTS_SCEPTER, Items.STICK);
        assertProxy(RelicboundItems.RELIC_SHARD, Items.STICK);
    }

    @Test
    void moddedGlidersProxyToVanillaElytraForGrimCanGlide() {
        ItemStack input = new ItemStack(RelicboundItems.ARCHITECTS_SCEPTER, 1);
        input.set(net.minecraft.core.component.DataComponents.GLIDER,
                net.minecraft.util.Unit.INSTANCE);
        Object proxied = GrimModdedItemProxy.proxyForGrim(input);
        ItemStack proxyStack = assertInstanceOf(ItemStack.class, proxied);
        assertNotSame(input, proxyStack, "modded glider must be proxied without mutating the stack");
        assertEquals(Items.ELYTRA, proxyStack.getItem(),
                "GrimAC's canGlide() must receive a vanilla elytra proxy");
        assertEquals(input.getCount(), proxyStack.getCount());
    }

    @Test
    void proxyPreservesStackCountAndNeverMutatesRealInventoryStack() {
        ItemStack real = new ItemStack(RelicboundItems.RELIC_SHARD, 17);
        Item originalItem = real.getItem();
        Object proxied = GrimModdedItemProxy.proxyForGrim(real);
        ItemStack proxyStack = assertInstanceOf(ItemStack.class, proxied);
        assertNotSame(real, proxyStack);
        assertEquals(Items.STICK, proxyStack.getItem());
        assertEquals(17, proxyStack.getCount());
        assertEquals(originalItem, real.getItem(), "real stack item must not be mutated");
        assertEquals(17, real.getCount(), "real stack count must not be mutated");
    }

    private static void assertProxy(Item relic, Item expectedVanilla) {
        ItemStack input = new ItemStack(relic, 1);
        Object proxied = GrimModdedItemProxy.proxyForGrim(input);
        ItemStack proxyStack = assertInstanceOf(ItemStack.class, proxied);
        assertNotSame(input, proxyStack, "modded stack must be replaced by a fresh proxy");
        assertEquals(expectedVanilla, proxyStack.getItem(),
                "unexpected GrimAC proxy for " + relic);
        assertEquals(input.getCount(), proxyStack.getCount());
        assertEquals(relic, input.getItem(), "input stack must stay modded");
        assertTrue(proxyStack.getCount() > 0);
    }
}
