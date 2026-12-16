package com.relicbound.duel;

import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure checks for the betting grid ownership boundaries and the read-only slot
 * wrapper used by every non-betting {@link DuelGuis.DuelMenu}. The interactive
 * PICKUP_ALL / CLONE / QUICK_CRAFT rejection is exercised end-to-end in
 * {@code DuelAndPvpPlaytestGameTest}.
 */
class DuelGuisOwnershipTest {

    @Test
    void wagerGridAssignsSixteenSlotsPerSideAndNeverTheCenterColumnOrBottomRows() {
        Set<Integer> ownerA = new HashSet<>();
        Set<Integer> ownerB = new HashSet<>();
        for (int slot = 0; slot < DuelGuis.SIZE; slot++) {
            int row = slot / 9;
            int col = slot % 9;
            int owner = DuelGuis.BettingSession.wagerOwner(slot);
            if (row < 4 && col <= 3) {
                assertEquals(0, owner, "top-left half must belong to A at slot " + slot);
                ownerA.add(slot);
            } else if (row < 4 && col >= 5) {
                assertEquals(1, owner, "top-right half must belong to B at slot " + slot);
                ownerB.add(slot);
            } else {
                assertEquals(-1, owner, "center column / lower rows are inert at slot " + slot);
            }
        }
        assertEquals(16, ownerA.size());
        assertEquals(16, ownerB.size());
        assertEquals(32, Set.copyOf(combined(ownerA, ownerB)).size());
        assertEquals(-1, DuelGuis.BettingSession.wagerOwner(54));

        assertEquals(16, DuelGuis.BettingSession.slotsFor(0).size());
        assertEquals(16, DuelGuis.BettingSession.slotsFor(1).size());
        assertEquals(ownerA, Set.copyOf(DuelGuis.BettingSession.slotsFor(0)));
        assertEquals(ownerB, Set.copyOf(DuelGuis.BettingSession.slotsFor(1)));
        assertTrue(DuelGuis.BettingSession.slotsFor(0).stream().noneMatch(
                DuelGuis.BettingSession.slotsFor(1)::contains));
    }

    private static Set<Integer> combined(Set<Integer> a, Set<Integer> b) {
        Set<Integer> out = new HashSet<>(a);
        out.addAll(b);
        return out;
    }

    @Test
    void readOnlySlotDeniesPickupPlacementAndModification() throws Exception {
        Class<?> slotClass = Class.forName("com.relicbound.duel.DuelGuis$DuelMenu$ReadOnlySlot");
        assertTrue(Modifier.isPrivate(slotClass.getModifiers()),
                "ReadOnlySlot is a private implementation detail of DuelMenu");
        Constructor<?> constructor = slotClass.getDeclaredConstructor(
                Container.class, int.class, int.class, int.class);
        constructor.setAccessible(true);

        Container container = (Container) Proxy.newProxyInstance(
                Container.class.getClassLoader(),
                new Class<?>[]{Container.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getContainerSize" -> 1;
                    case "isEmpty" -> true;
                    case "getItem" -> ItemStack.EMPTY;
                    case "removeItem", "removeItemNoUpdate" -> ItemStack.EMPTY;
                    case "setChanged", "clearContent", "setItem" -> null;
                    default -> null;
                });
        Object slot = constructor.newInstance(container, 0, 0, 0);

        var mayPickup = slotClass.getMethod("mayPickup", Player.class);
        var mayPlace = slotClass.getMethod("mayPlace", ItemStack.class);
        var allowModification = slotClass.getMethod("allowModification", Player.class);
        assertFalse((boolean) mayPickup.invoke(slot, new Object[]{null}));
        assertFalse((boolean) mayPlace.invoke(slot, new Object[]{ItemStack.EMPTY}));
        assertFalse((boolean) allowModification.invoke(slot, new Object[]{null}));
    }

    @Test
    void readOnlySlotReplacesEveryTopMenuSlotForNonBettingMenus() throws Exception {
        // Source-level contract for the read-only screens: the DuelMenu
        // constructor wraps every top slot in ReadOnlySlot and clicked() rejects
        // PICKUP_ALL / CLONE / QUICK_CRAFT before dispatching.
        String source = java.nio.file.Files.readString(
                java.nio.file.Path.of("src/main/java/com/relicbound/duel/DuelGuis.java"));
        assertTrue(source.contains("new ReadOnlySlot(container, i, old.x, old.y)"),
                "non-betting menus must replace every top slot with ReadOnlySlot");
        assertTrue(source.contains("input == ContainerInput.PICKUP_ALL")
                        && source.contains("input == ContainerInput.CLONE")
                        && source.contains("input == ContainerInput.QUICK_CRAFT"),
                "clicked() must guard PICKUP_ALL, CLONE and QUICK_CRAFT");
        assertTrue(source.contains("public boolean canTakeItemForPickAll")
                        && source.contains("public boolean canDragTo"),
                "DuelMenu must refuse bulk pickup/drag hooks");
    }
}
