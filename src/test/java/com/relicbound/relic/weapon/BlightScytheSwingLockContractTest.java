package com.relicbound.relic.weapon;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contracts for the crash-safe thrown Blight Scythe swing lock:
 * the item stays in inventory and a short vanilla cooldown gates both client
 * input and server-side melee damage until the boomerang finishes.
 */
class BlightScytheSwingLockContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/java/com/relicbound/", relative));
    }

    @Test
    void blightScytheWeaponTracksFlightAndSyncsVanillaCooldown() throws Exception {
        String src = read("relic/weapon/BlightScytheWeapon.java");
        assertTrue(src.contains("public boolean isScytheInFlight(UUID playerId)"),
                "BlightScytheWeapon must expose isScytheInFlight(UUID)");
        assertTrue(src.contains("boomerangs.containsKey(playerId)"),
                "isScytheInFlight must reflect the active boomerang map");
        assertTrue(src.contains("sp.getCooldowns().addCooldown(heldStack, maxFlightLockTicksFor())"),
                "launching the boomerang must apply the vanilla flight cooldown");
        assertTrue(src.contains("addCooldown(heldStack, maxFlightLockTicksFor())"),
                "flight lock must use the computed safety ceiling");
        assertTrue(src.contains("sp.getCooldowns().removeCooldown(sp.getCooldowns()")
                        && src.contains("getCooldownGroup(new ItemStack(RelicboundItems.BLIGHT_SCYTHE))"),
                "ending the boomerang must clear the vanilla scythe cooldown immediately");
        assertTrue(src.contains("\"Scythe: THROWN\""),
                "status line must show Scythe: THROWN while in flight");
        assertTrue(src.contains("shouldCancelMeleeAttack"),
                "BlightScytheWeapon must override shouldCancelMeleeAttack");
        assertFalse(src.contains("sp.getInventory().removeItem"),
                "the real BLIGHT_SCYTHE item must never be removed from inventory");
        assertFalse(src.contains("shrink("),
                "the real BLIGHT_SCYTHE item must never be shrunk/consumed");
    }

    @Test
    void engineAndDamageGateExposeTheFlightLock() throws Exception {
        String engine = read("relic/RelicWeaponEngine.java");
        assertTrue(engine.contains("public boolean isBlightScytheInFlight(UUID playerId)"),
                "RelicWeaponEngine must expose isBlightScytheInFlight(UUID)");

        String mod = read("RelicboundMod.java");
        int allowDamage = mod.indexOf("ServerLivingEntityEvents.ALLOW_DAMAGE.register");
        int check = mod.indexOf("RELICS.isBlightScytheInFlight(scytheAttacker.getUUID())");
        assertTrue(allowDamage >= 0 && check > allowDamage,
                "ALLOW_DAMAGE must cancel direct scythe melee hits while in flight");
        assertTrue(mod.contains("source.is(DamageTypes.PLAYER_ATTACK)"),
                "the fight-lock damage gate must be scoped to direct player attacks");
        assertTrue(mod.contains("scytheAttacker.getMainHandItem().is(RelicboundItems.BLIGHT_SCYTHE)"));
    }

    @Test
    void clientMixinAndTickCancelBlockScytheSwings() throws Exception {
        String mixin = read("mixin/BlightScytheSwingLockMixin.java");
        assertTrue(mixin.contains("@Mixin(value = Minecraft.class, priority = 900)"));
        assertTrue(mixin.contains("method = \"startAttack\""));
        assertTrue(mixin.contains("method = \"continueAttack\""));
        assertTrue(mixin.contains("BlightScytheSwingGuard.shouldBlockSwing(this.player)"));
        assertTrue(mixin.contains("cir.setReturnValue(false)"));
        assertTrue(mixin.contains("ci.cancel()"));

        String client = read("RelicboundClientMod.java");
        assertTrue(client.contains("ClientTickEvents.START_CLIENT_TICK.register(")
                        && client.contains("RelicboundClientMod::enforceBlightScytheSwingLock"),
                "active Better Combat upswings must be cancelled each client tick");
        assertTrue(client.contains("net.bettercombat.api.MinecraftClient_BetterCombat"),
                "cancellation must soft-reflect Better Combat's cancelUpswing()");
        assertTrue(client.contains("cancelUpswing"));
    }
}
