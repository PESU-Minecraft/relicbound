package com.relicbound.gametest;

import com.mojang.authlib.GameProfile;
import com.relicbound.RelicboundMod;
import com.relicbound.relic.RelicType;
import com.relicbound.relic.RelicboundItems;
import com.relicbound.relic.SoulreaperBowItem;
import com.relicbound.util.OpacPartyCompat;
import com.relicbound.util.RelicTuning;
import io.netty.channel.embedded.EmbeddedChannel;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.ServerLevelData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * End-to-end GameTests for the finalized seven-weapon combat ecosystem and
 * shared movement systems. All timers are driven deterministically inside one
 * server callback by advancing the tick counter and ticking the relic engine.
 */
public class WeaponEcosystemPlaytestGameTest {
    private static final AtomicInteger BOT_IDS = new AtomicInteger();
    private static final AtomicInteger TEAM_IDS = new AtomicInteger();
    private static final double EPS = 1.0E-3;

    private static final Field SERVER_TICK_COUNT = findField();

    private static Field findField() {
        try {
            Field f = MinecraftServer.class.getDeclaredField("tickCount");
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static final Identifier SUNSPIRE_DAMAGE =
            Identifier.fromNamespaceAndPath("relicbound", "sunspire_damage");
    private static final Identifier SUNSPIRE_ARMOR =
            Identifier.fromNamespaceAndPath("relicbound", "sunspire_armor");

    // ==================================================================
    // 1. Stormcaller Axe
    // ==================================================================

    @GameTest(maxTicks = 2400)
    public void stormcallerChargeArcAndConductiveTempest(GameTestHelper helper) {
        runNow(helper, "Stormcaller ecosystem", f -> {
            f.arena(f.center, 14, 7);
            Vec3 p = f.atCenter();
            Bot axe = f.botWithRelic("stm", RelicType.STORMCALLER_AXE, false);
            f.place(axe, p, 0f, 0f);
            Zombie z = f.zombie(p.add(0, 0, 3.0), 100f, 100f, 0f);

            // 0 -> 3 charges with qualifying melee hits.
            f.melee(axe, z);
            helper.assertTrue(f.status(axe).contains("1/5"), "first hit must bank 1 charge");
            f.advance(9);
            f.melee(axe, z);
            helper.assertTrue(f.status(axe).contains("2/5"), "second hit must bank 2 charges");
            f.advance(9);
            f.melee(axe, z);
            helper.assertTrue(f.status(axe).contains("3/5")
                            && f.status(axe).contains("PRIMED"),
                    "third hit must prime Arcing Cleave at 3/5");
            helper.assertTrue(Math.abs(z.getHealth() - 100f) < 0.05f,
                    "charge-building hits themselves must not deal arc damage");

            // 4th hit: outer 2.2-4.0b sweetspot Arcing Cleave physical bonus,
            // outer charge refund, and Conductive application.
            f.advance(9);
            meleeHit(f, axe, z);
            float afterArc = z.getHealth();
            helper.assertTrue(Math.abs((100f - afterArc) - 4.4f) < 0.35f,
                    "outer Arcing Cleave must deal the 4.4 physical sweetspot bonus, dropped "
                            + (100f - afterArc));
            helper.assertTrue(axe.chatContains("Sweetspot!"),
                    "outer Arcing Cleave must announce the sweetspot");
            helper.assertTrue(f.status(axe).contains("2/5"),
                    "outer hit must refund 1 charge (3 - 3 + 1 refund + 1 melee = 2), got "
                            + f.status(axe));

            // Conductive proc: next qualifying hit on the marked target grants
            // the +1 conductive charge.
            f.advance(25);
            meleeHit(f, axe, z);
            helper.assertTrue(f.status(axe).contains("4/5"),
                    "Conductive target must grant the bonus charge (2 + 2 = 4), got "
                            + f.status(axe));

            // 4-tick Chain Tempest telegraph, 7.6 damage at 4 banked charges,
            // zero Slowness, and charges reset.
            float beforeTempest = z.getHealth();
            long cdBefore = f.cooldown(axe, RelicType.STORMCALLER_AXE.ability2CooldownKey);
            helper.assertTrue(cdBefore == 0, "Stormcaller R must start off cooldown");
            f.pressR(axe);
            helper.assertTrue(RelicboundMod.RELICS.isActionLockedByWeapon(axe.player, f.level),
                    "Chain Tempest must lock the caster during the 4t telegraph");
            f.advance(3);
            helper.assertTrue(RelicboundMod.RELICS.isActionLockedByWeapon(axe.player, f.level),
                    "Chain Tempest cast must still be channeling after 3 ticks");
            helper.assertTrue(Math.abs(z.getHealth() - beforeTempest) < 0.05f,
                    "Chain Tempest must not resolve before tick 4");
            f.advance(1);
            float tempestDrop = beforeTempest - z.getHealth();
            helper.assertTrue(Math.abs(tempestDrop - 7.6f) < 0.4f,
                    "4-charge Chain Tempest must deal ~7.6 armour-piercing, dropped " + tempestDrop);
            helper.assertTrue(axe.chatContains("Chain Tempest"),
                    "Chain Tempest must announce its resolution");
            helper.assertFalse(RelicboundMod.RELICS.isActionLockedByWeapon(axe.player, f.level),
                    "Chain Tempest lock must end after tick 4");
            helper.assertTrue(z.getEffect(MobEffects.SLOWNESS) == null,
                    "Chain Tempest must never apply Slowness");
            helper.assertTrue(f.status(axe).contains("0/5"),
                    "Chain Tempest must spend all banked charges");
            f.remove(axe);

            // Whiffing Tempest must refund the full cooldown.
            z.discard();
            Bot whiffer = f.botWithRelic("stw", RelicType.STORMCALLER_AXE, false);
            f.place(whiffer, p, 0f, 0f);
            f.pressR(whiffer);
            helper.assertTrue(f.cooldown(whiffer, RelicType.STORMCALLER_AXE.ability2CooldownKey) > 0,
                    "Tempest press must start its cooldown");
            f.advance(4);
            helper.assertTrue(whiffer.chatContains("No target in sightline"),
                    "whiffed Tempest must report no sightline target");
            helper.assertTrue(f.cooldown(whiffer, RelicType.STORMCALLER_AXE.ability2CooldownKey) == 0,
                    "whiffed Tempest must refund 100% of its cooldown");
            f.remove(whiffer);

            // Mythic: build to 6 charges via the whiff-cooldown window, fire a
            // 6-charge Tempest, then consume the 40t Afterstorm recast.
            Bot myth = f.botWithRelic("stmmy", RelicType.STORMCALLER_AXE, true);
            f.place(myth, p, 0f, 0f);
            Zombie mz = f.zombie(p.add(0, 0, 3.0), 300f, 300f, 0f);
            for (int i = 0; i < 3; i++) {
                if (i > 0) f.advance(9);
                meleeHit(f, myth, mz);
            }
            helper.assertTrue(f.status(myth).contains("3/6"),
                    "Mythic must reach 3 charges before the whiff setup");
            myth.player.setYRot(180f);
            f.advance(9);
            meleeHit(f, myth, mz); // whiffed arc: -1 charge then +1 melee = 3, 30t arc lockout
            helper.assertTrue(myth.chatContains("Arcing Cleave whiffed"),
                    "facing away must whiff the primed Arcing Cleave");
            helper.assertTrue(f.status(myth).contains("3/6"),
                    "whiff must net 0 after the follow-up melee charge");
            myth.player.setYRot(0f);
            f.advance(9);
            meleeHit(f, myth, mz);
            f.advance(9);
            meleeHit(f, myth, mz);
            f.advance(9);
            meleeHit(f, myth, mz);
            helper.assertTrue(f.status(myth).contains("6/6")
                            && f.status(myth).contains("STORM FULL"),
                    "Mythic must reach the 6-charge cap, got " + f.status(myth));

            float beforeMythTempest = mz.getHealth();
            f.pressR(myth);
            f.advance(4);
            float mythTempestDrop = beforeMythTempest - mz.getHealth();
            helper.assertTrue(Math.abs(mythTempestDrop - 10.4f) < 0.5f,
                    "6-charge Mythic Tempest must deal ~10.4, dropped " + mythTempestDrop);
            helper.assertTrue(myth.chatContains("Chain Tempest"),
                    "Mythic Tempest must resolve");
            float beforeAfterstorm = mz.getHealth();
            long cdAfterTempest = f.cooldown(myth, RelicType.STORMCALLER_AXE.ability2CooldownKey);
            f.pressR(myth);
            float afterstormDrop = beforeAfterstorm - mz.getHealth();
            helper.assertTrue(myth.chatContains("Afterstorm"),
                    "Mythic recast inside the 40t window must fire Afterstorm");
            helper.assertTrue(Math.abs(afterstormDrop - 5.2f) < 0.4f,
                    "Afterstorm must deal 50% of the primary Tempest damage (~5.2), dropped "
                            + afterstormDrop);
            long cdAfterAfterstorm = f.cooldown(myth, RelicType.STORMCALLER_AXE.ability2CooldownKey);
            helper.assertTrue(cdAfterAfterstorm > 0 && cdAfterAfterstorm <= cdAfterTempest,
                    "Afterstorm recast must not start a second cooldown");
            f.remove(myth);

            // Mythic whiff keeps a floor of 2 charges while refunding the full CD.
            mz.discard();
            Bot myWhiff = f.botWithRelic("stmw", RelicType.STORMCALLER_AXE, true);
            f.place(myWhiff, p, 0f, 0f);
            Zombie helperZ = f.zombie(p.add(0, 0, 3.0), 200f, 200f, 0f);
            f.melee(myWhiff, helperZ);
            helper.assertTrue(f.status(myWhiff).contains("1/6"),
                    "Mythic charge setup hit must bank 1 charge");
            myWhiff.player.setYRot(180f);
            f.pressR(myWhiff);
            f.advance(4);
            helper.assertTrue(f.status(myWhiff).contains("2/6"),
                    "Mythic Tempest whiff must preserve a floor of 2 charges, got "
                            + f.status(myWhiff));
            helper.assertTrue(f.cooldown(myWhiff, RelicType.STORMCALLER_AXE.ability2CooldownKey) == 0,
                    "Mythic Tempest whiff must still fully refund the cooldown");
        });
    }

    // ==================================================================
    // 2. Phantom Blade
    // ==================================================================

    @GameTest(maxTicks = 2400)
    public void phantomFocusBlinkTurnOutSanctuaryWardAndSnapback(GameTestHelper helper) {
        runNow(helper, "Phantom Blade ecosystem", f -> {
            f.arena(f.center, 16, 7);
            Vec3 p = f.atCenter();

            // Pitch-immune 2D behind hit + Focus + Sever + Focused Strike.
            Bot phantom = f.botWithRelic("pha", RelicType.PHANTOM_BLADE, false);
            Vec3 targetPos = p.add(0, 0, 0);
            Zombie z = f.zombie(targetPos, 100f, 100f, 0f);
            Vec3 behind = targetPos.add(0, 0, -2.0);
            f.place(phantom, behind, 0f, -89f);
            f.melee(phantom, z);
            helper.assertTrue(phantom.chatContains("Ambush!"),
                    "pitch -89 behind hit must trigger Ambush");
            helper.assertTrue(phantom.chatContains("Sever applied"),
                    "Ambush must apply Sever");
            helper.assertTrue(Math.abs((100f - z.getHealth()) - 3.0f) < 0.05f,
                    "Ambush must deal 3.0 armour-piercing");
            helper.assertTrue(f.status(phantom).contains("Focus: 1/3"),
                    "Ambush must grant 1 Focus, got " + f.status(phantom));

            f.advance(9);
            phantom.player.setXRot(89f); // pitch +89 must still count as behind
            meleeHit(f, phantom, z);
            helper.assertTrue(phantom.chatContains("Sever! +2 AP"),
                    "second hit must consume Sever for +2 AP");
            helper.assertTrue(f.status(phantom).contains("Focus: 2/3"),
                    "second behind hit must reach 2 Focus");
            helper.assertTrue(Math.abs((100f - z.getHealth()) - 8.0f) < 0.05f,
                    "two behind hits must deal 3 + 2 + 3 = 8 total, got " + (100f - z.getHealth()));

            f.advance(9);
            meleeHit(f, phantom, z);
            helper.assertTrue(f.status(phantom).contains("Focus: 3/3"),
                    "third behind hit must cap Focus at 3");
            f.advance(9);
            float beforeBurst = z.getHealth();
            meleeHit(f, phantom, z);
            helper.assertTrue(phantom.chatContains("Focused Strike!"),
                    "4th hit must consume 3 Focus for a Focused Strike");
            helper.assertTrue(Math.abs((beforeBurst - z.getHealth()) - 8.5f) < 0.05f,
                    "Focused Strike + Sever + Ambush must deal 3.5 + 2 + 3 = 8.5, dropped "
                            + (beforeBurst - z.getHealth()));
            MobEffectInstance focusSlow = z.getEffect(MobEffects.SLOWNESS);
            helper.assertTrue(focusSlow != null && focusSlow.getDuration() == 8,
                    "Focused Strike must apply 8-tick Slowness");
            helper.assertTrue(f.status(phantom).contains("Focus: 1/3"),
                    "Ambush from the same swing re-grants 1 Focus");
            z.discard();
            f.remove(phantom);

            // Hostile Sanctuary refuses Blink and applies +2s penalty.
            Bot enemyDawn = f.botWithRelic("dnm", RelicType.DAWNBREAKER, false);
            Vec3 shrinePos = p.add(8, 0, 0);
            f.place(enemyDawn, shrinePos, 0f, 90f); // look straight down to plant at feet
            f.pressR(enemyDawn);
            f.advance(10);
            f.advance(20);
            helper.assertTrue(enemyDawn.chatContains("planted"),
                    "enemy Dawnbreaker must plant a Sunspire");

            Zombie inShrine = f.zombie(shrinePos.add(0, 0, 1.5), 100f, 100f, 0f);
            Bot warded = f.botWithRelic("phw", RelicType.PHANTOM_BLADE, false);
            Vec3 wardedStart = shrinePos.add(0, 0, 5.5);
            f.place(warded, wardedStart, 180f, 0f); // look -Z toward the zombie inside
            f.pressR(warded);
            f.advance(5);
            helper.assertTrue(warded.chatContains("Shadow warded!"),
                    "Blink destination inside hostile Sunspire must be refused");
            helper.assertTrue(warded.player.position().distanceTo(wardedStart) < 0.05,
                    "refused Blink must not teleport the caster");
            helper.assertTrue(!warded.chatContains("backstab primed!"),
                    "refused Blink must not prime a backstab");
            long wardedCd = f.cooldown(warded, RelicType.PHANTOM_BLADE.ability2CooldownKey);
            helper.assertTrue(wardedCd >= 9 && wardedCd <= 10,
                    "Sanctuary refusal must add the 2s penalty to the 8s Blink CD, got " + wardedCd);
            f.remove(warded);
            f.remove(enemyDawn);
            inShrine.discard();

            // >=135 degree turn-out degrades Blink to a flank with no backstab prime.
            Bot victim = f.bot("turn");
            Vec3 vpos = p.add(-8, 0, 0);
            f.place(victim, vpos, 0f, 0f);
            Bot p2 = f.botWithRelic("ph2", RelicType.PHANTOM_BLADE, false);
            f.place(p2, vpos.add(0, 0, 5.0), 180f, 0f);
            f.pressR(p2);
            f.advance(1);
            victim.player.setYRot(145f); // >= 135 degrees from the cast snapshot
            f.advance(4);
            helper.assertTrue(p2.chatContains("Turned — flank only"),
                    "turning out >=135 degrees must downgrade Blink to a flank");
            double flankDist = p2.player.position().distanceTo(victim.player.position());
            helper.assertTrue(Math.abs(flankDist - 3.0) < 1.2,
                    "turn-out flank must land at the 3b side offset, got " + flankDist);
            helper.assertTrue(!f.status(p2).contains("Ambush: PRIMED"),
                    "turn-out flank must not prime a backstab");
            helper.assertTrue(!p2.chatContains("backstab primed!"),
                    "turn-out flank must not announce backstab prime");
            f.melee(p2, victim.player);
            helper.assertTrue(p2.chatContains("Read the turn-out! +1 Focus"),
                    "hitting a turn-out target inside the 1.5s window must reward Focus");
            helper.assertTrue(f.status(p2).contains("Focus: 1/3"),
                    "turn-out punish must grant exactly 1 Focus");
            f.remove(p2);
            f.remove(victim);

            // Successful Blink: 3t materialise lock, 4s Snapback marker, Snapback,
            // Duel-elimination Flicker and 3s refund floor.
            Bot p3 = f.botWithRelic("ph3", RelicType.PHANTOM_BLADE, false);
            Vec3 zpos = p.add(0, 0, 0);
            Zombie z3 = f.zombie(zpos, 100f, 100f, 0f);
            Vec3 origin = p.add(0, 0, 5.0);
            f.place(p3, origin, 180f, 0f);
            f.pressR(p3);
            f.advance(5);
            helper.assertTrue(p3.chatContains("backstab primed!"),
                    "clean Blink must arrive behind the target and prime backstab");
            Vec3 afterBlink = p3.player.position();
            helper.assertTrue(afterBlink.distanceTo(zpos) < 2.0,
                    "Blink must land behind the target, distance " + afterBlink.distanceTo(zpos));
            helper.assertTrue(f.status(p3).contains("Snapback: READY (R)"),
                    "Blink must place a Snapback marker");
            helper.assertTrue(f.status(p3).contains("Ambush: PRIMED"),
                    "successful Blink must advertise the primed backstab");
            helper.assertTrue(RelicboundMod.RELICS.isActionLockedByWeapon(p3.player, f.level),
                    "3t materialise lock must be active immediately after blink");
            helper.assertTrue(RelicboundMod.RELICS.isPhasedFromCapture(p3.player),
                    "materialising Phantom must be capture-phased");
            f.advance(2);
            helper.assertTrue(RelicboundMod.RELICS.isActionLockedByWeapon(p3.player, f.level),
                    "materialise lock must still hold at tick 2");
            f.advance(1);
            helper.assertTrue(!RelicboundMod.RELICS.isActionLockedByWeapon(p3.player, f.level),
                    "materialise lock must expire after 3 ticks");

            // Marker lasts 80 ticks (4s); wait until tick T+79 and snap back.
            long markerTick = f.server.getTickCount() - 3; // arrival happened 3 ticks ago
            long need = (markerTick + 79) - f.server.getTickCount();
            f.advance((int) need);
            helper.assertTrue(f.status(p3).contains("Snapback: READY (R)"),
                    "4s Snapback marker must still be active at tick 79");
            f.pressR(p3);
            helper.assertTrue(p3.chatContains("Snapback..."),
                    "second R must start Snapback");
            f.advance(2);
            helper.assertTrue(p3.chatContains("Snapback!"),
                    "Snapback must resolve after 2 ticks");
            helper.assertTrue(p3.player.position().distanceTo(origin) < 0.4,
                    "Snapback must return the caster to the marker position, got "
                            + p3.player.position().distanceTo(origin));

            // Duel elimination Flicker speed duration + 3s refund floor.
            Bot elimVictim = f.bot("phv");
            f.place(elimVictim, p.add(0, 0, -10.0), 0f, 0f);
            long cdBeforeElim = f.cooldown(p3, RelicType.PHANTOM_BLADE.ability2CooldownKey);
            RelicboundMod.RELICS.onDuelElimination(p3.player, elimVictim.player);
            helper.assertTrue(p3.chatContains("Flicker"),
                    "Duel elimination must trigger Flicker");
            MobEffectInstance speed = p3.player.getEffect(MobEffects.SPEED);
            helper.assertTrue(speed != null && speed.getDuration() == 40 && speed.getAmplifier() == 0,
                    "base Flicker must grant 40t Speed I");
            long cdAfterElim = f.cooldown(p3, RelicType.PHANTOM_BLADE.ability2CooldownKey);
            helper.assertTrue(cdAfterElim <= cdBeforeElim,
                    "Flicker must not increase Blink cooldown");
            for (int i = 0; i < 8; i++) {
                RelicboundMod.RELICS.onDuelElimination(p3.player, elimVictim.player);
            }
            helper.assertTrue(f.cooldown(p3, RelicType.PHANTOM_BLADE.ability2CooldownKey) == 3,
                    "Flicker 25% refunds must floor at 3s, got "
                            + f.cooldown(p3, RelicType.PHANTOM_BLADE.ability2CooldownKey));

            // Marker expiry (>80t) removes Snapback readiness on a fresh caster.
            Bot p4 = f.botWithRelic("ph4", RelicType.PHANTOM_BLADE, false);
            Zombie z4 = f.zombie(p.add(9, 0, 11.0), 100f, 100f, 0f);
            f.place(p4, p.add(9, 0, 6.0), 0f, 0f);
            f.pressR(p4);
            f.advance(5);
            helper.assertTrue(f.status(p4).contains("Snapback: READY (R)"),
                    "fresh Blink must place a marker");
            f.advance(81);
            helper.assertTrue(!f.status(p4).contains("Snapback: READY (R)"),
                    "Snapback marker must expire after 4s (80 ticks)");
            z4.discard();
            z3.discard();
            f.remove(elimVictim);
            f.remove(p4);
            f.remove(p3);
        });
    }

    // ==================================================================
    // 3. Bloodfang Mace
    // ==================================================================

    @GameTest(maxTicks = 2400)
    public void bloodfangHeadroomVaultJumpableSlamPerAttackerCinderAndShieldHalve(GameTestHelper helper) {
        runNow(helper, "Bloodfang ecosystem", f -> {
            f.arena(f.center, 16, 8);
            Vec3 p = f.atCenter();

            // Low ceiling: 100% refund + *bonk*.
            Bot bonk = f.botWithRelic("bfb", RelicType.BLOODFANG_MACE, false);
            f.place(bonk, p, 0f, 0f);
            bonk.player.setOnGround(true);
            BlockPos ceiling = BlockPos.containing(p).above(2);
            f.level.setBlockAndUpdate(ceiling, Blocks.STONE.defaultBlockState());
            f.pressR(bonk);
            helper.assertTrue(bonk.chatContains("Vault failed — low ceiling"),
                    "low ceiling must refuse Molten Vault");
            helper.assertTrue(f.cooldown(bonk, RelicType.BLOODFANG_MACE.ability2CooldownKey) == 0,
                    "refused Vault must refund 100% cooldown");
            helper.assertTrue(!f.status(bonk).contains("ARMED"),
                    "refused Vault must not remain armed");
            bonk.player.setOnGround(false);
            f.advance(2);
            helper.assertTrue(bonk.actionBarContains("*bonk*"),
                    "low-ceiling launch failure must trigger the ceiling bonk");
            f.level.setBlockAndUpdate(ceiling, Blocks.AIR.defaultBlockState());
            bonk.player.setOnGround(true);
            f.remove(bonk);

            // Per-attacker Cinder branding, Maim +10%, 400ms gate and 7t fuse.
            Bot a = f.botWithRelic("bfa", RelicType.BLOODFANG_MACE, false);
            Bot b = f.botWithRelic("bfb2", RelicType.BLOODFANG_MACE, false);
            Bot v = f.bot("bfv");
            v.player.setHealth(20f);
            Vec3 vp = p;
            f.place(v, vp, 0f, 0f);
            f.place(a, vp.add(-2.0, 0, 0), 0f, 0f);
            f.place(b, vp.add(4.0, 0, 0), 0f, 0f);
            f.melee(a, v.player);
            helper.assertTrue(a.chatContains("Cinder 1/3"),
                    "first Blackhand hit must apply Cinder 1/3");
            sleepMillis(430);
            f.advance(9);
            f.melee(a, v.player);
            helper.assertTrue(a.chatContains("Cinder 2/3"),
                    "second Blackhand hit must apply Cinder 2/3");
            float maimA = RelicboundMod.RELICS.modifyIncomingDamage(a.player, f.level,
                    f.level.damageSources().playerAttack(v.player), 10.0f);
            helper.assertTrue(Math.abs(maimA - 11.0f) < 0.01f,
                    "2 Brands must give the attacker-side victim +10% Maim risk, got " + maimA);
            f.advance(9);
            f.melee(b, v.player);
            helper.assertTrue(b.chatContains("Cinder 1/3"),
                    "second Blackhand must track its own Cinder stacks");
            float maimB = RelicboundMod.RELICS.modifyIncomingDamage(b.player, f.level,
                    f.level.damageSources().playerAttack(v.player), 10.0f);
            helper.assertTrue(Math.abs(maimB - 10.0f) < 0.01f,
                    "1 Brand must not trigger Maim yet, got " + maimB);

            sleepMillis(430);
            f.advance(9);
            float healthBeforeFuse = v.player.getHealth();
            f.melee(a, v.player);
            helper.assertTrue(a.chatContains("Cinder primed"),
                    "third branded hit must light the 7t fuse");
            f.advance(6);
            helper.assertTrue(Math.abs(v.player.getHealth() - healthBeforeFuse) < 0.05f,
                    "Cinder fuse must not detonate before 7 ticks");
            f.advance(1);
            float fuseDrop = healthBeforeFuse - v.player.getHealth();
            helper.assertTrue(Math.abs(fuseDrop - 4.0f) < 0.05f,
                    "Cinder detonation must deal 4.0 armour-piercing, dropped " + fuseDrop);
            helper.assertTrue(a.chatContains("Cinder detonated!"),
                    "Cinder detonation must be announced");
            helper.assertTrue(v.player.getRemainingFireTicks() >= 40,
                    "Cinder detonation must apply 40 fire ticks");
            f.remove(a);
            f.remove(b);
            f.remove(v);

            // Molten Vault -> 1.8b vertical slam envelope, facing shield halve,
            // 9t landing recovery and fireless raycast fissure.
            Bot c = f.botWithRelic("bfc", RelicType.BLOODFANG_MACE, false);
            f.place(c, p, 0f, 0f);
            c.player.setOnGround(true);

            Bot shield = f.botShield("bfs");
            Vec3 shieldPos = p.add(-1.5, 0, 0);
            f.place(shield, shieldPos, -90f, 0f); // look +X toward caster at +X of shield
            shield.player.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
            shield.shieldBlocking = true;
            shield.player.setHealth(20f);
            shield.player.setDeltaMovement(Vec3.ZERO);

            Zombie zFull = f.zombie(p.add(1.0, 0, 0), 20f, 20f, 0f);
            zFull.setDeltaMovement(Vec3.ZERO);
            Zombie zInside = f.zombie(p.add(0.0, 3.5, 0.5), 20f, 20f, 0f);
            zInside.setNoGravity(true);
            Zombie zOutside = f.zombie(p.add(0.0, 3.8, 0.5), 20f, 20f, 0f);
            zOutside.setNoGravity(true);
            Zombie zFissure = f.zombie(p.add(0.0, 0, 5.5), 20f, 20f, 0f);
            zFissure.setDeltaMovement(Vec3.ZERO);

            f.pressR(c);
            helper.assertTrue(f.status(c).contains("ARMED"),
                    "Molten Vault must arm after R");
            helper.assertTrue(RelicboundMod.RELICS.isActionLockedByWeapon(c.player, f.level),
                    "Vault telegraph must lock actions");
            f.advance(5); // launch tick (telegraph = 5)
            c.player.setOnGround(false);
            f.advance(7); // >= min_air_ticks (6)
            c.player.setOnGround(true);
            float beforeFull = zFull.getHealth();
            float beforeShield = shield.player.getHealth();
            float beforeInside = zInside.getHealth();
            float beforeOutside = zOutside.getHealth();
            float beforeFissure = zFissure.getHealth();
            f.advance(1); // land and slam
            helper.assertTrue(c.chatContains("Seismic Crater Slam"),
                    "landing after Vault must trigger the slam");
            helper.assertTrue(Math.abs((beforeFull - zFull.getHealth()) - 4.0f) < 0.05f,
                    "unshielded slam must deal 4.0, dropped " + (beforeFull - zFull.getHealth()));
            helper.assertTrue(zFull.getRemainingFireTicks() >= 40,
                    "unshielded slam must ignite targets for 40 ticks");
            helper.assertTrue(zFull.getDeltaMovement().horizontalDistance() > 0.5,
                    "unshielded slam must push targets");
            helper.assertTrue(Math.abs((beforeShield - shield.player.getHealth()) - 2.0f) < 0.05f,
                    "facing shield must halve slam damage to 2.0, dropped "
                            + (beforeShield - shield.player.getHealth()));
            helper.assertTrue(shield.player.getDeltaMovement().lengthSqr() < 1.0E-4,
                    "facing shield must zero slam push, delta="
                            + shield.player.getDeltaMovement());
            helper.assertTrue(shield.player.getRemainingFireTicks() == 0,
                    "facing shield must zero slam fire, fireTicks="
                            + shield.player.getRemainingFireTicks());
            helper.assertTrue(Math.abs((beforeInside - zInside.getHealth()) - 4.0f) < 0.05f,
                    "target inside the 1.8b vertical envelope must be hit");
            helper.assertTrue(Math.abs(zOutside.getHealth() - beforeOutside) < 0.05f,
                    "target above the 1.8b vertical envelope must be jump-dodged");
            helper.assertTrue(Math.abs((beforeFissure - zFissure.getHealth()) - 1.0f) < 0.05f,
                    "raycast fissure must pulse 1.0 damage");
            helper.assertTrue(zFissure.getEffect(MobEffects.SLOWNESS) != null,
                    "fissure pulse must apply Slowness");
            helper.assertTrue(zFissure.getRemainingFireTicks() == 0,
                    "fissure must apply zero fire ticks");

            helper.assertTrue(RelicboundMod.RELICS.isActionLockedByWeapon(c.player, f.level),
                    "9t landing recovery must lock immediately after slam");
            f.advance(8);
            helper.assertTrue(RelicboundMod.RELICS.isActionLockedByWeapon(c.player, f.level),
                    "landing recovery must still lock at tick 8");
            f.advance(1);
            helper.assertTrue(!RelicboundMod.RELICS.isActionLockedByWeapon(c.player, f.level),
                    "landing recovery must end exactly after 9 ticks");
            zFull.discard();
            zInside.discard();
            zOutside.discard();
            zFissure.discard();
            f.remove(shield);
        });
    }

    // ==================================================================
    // 4. Soulreaper Bow
    // ==================================================================

    @GameTest(maxTicks = 2400)
    public void soulreaperDrawRhythmTelegraphWallAttenuationAndShieldBlock(GameTestHelper helper) {
        runNow(helper, "Soulreaper ecosystem", f -> {
            f.arena(f.center, 16, 7);
            Vec3 p = f.atCenter();

            // Draw rhythm: snap 0 marks, full/perfect draw glow 1.5s, owned marks,
            // and 50% cross-archer detonation.
            Bot s = f.botWithRelic("srs", RelicType.SOULREAPER_BOW, false);
            f.place(s, p, 0f, 0f);
            Zombie z = f.zombie(p.add(0, 0, 5.0), 100f, 100f, 0f);
            helper.assertTrue(SoulreaperBowItem.newMeta(10, 0).marksToApply() == 0,
                    "snap draw (<0.85) must apply 0 marks");
            fireArrow(f, s, z, 10);
            helper.assertTrue(z.getEffect(MobEffects.GLOWING) == null
                            && Math.abs(z.getHealth() - 100f) < 0.01f,
                    "snap shot must apply no mark and deal no mark damage");

            fireArrow(f, s, z, 23); // full draw, 1 stack
            MobEffectInstance glow = z.getEffect(MobEffects.GLOWING);
            helper.assertTrue(glow != null && glow.getDuration() == 30 && glow.getAmplifier() == 0,
                    "full draw Soul Mark must apply 1.5s (30t) Glowing");
            helper.assertTrue(z.getEffect(MobEffects.WITHER) != null,
                    "Soul Mark must also apply Wither");
            helper.assertTrue(Math.abs(z.getHealth() - 100f) < 0.01f,
                    "first owned mark must not detonate immediately");
            fireArrow(f, s, z, 23); // second owned mark -> detonate 2 stacks
            helper.assertTrue(Math.abs((100f - z.getHealth()) - 4.0f) < 0.05f,
                    "owned mark detonation must deal 2 stacks * 2.0 = 4.0, dropped "
                            + (100f - z.getHealth()));

            Zombie zp = f.zombie(p.add(0, 0, 5.0), 100f, 100f, 0f);
            helper.assertTrue(SoulreaperBowItem.newMeta(20, 0).marksToApply() == 2
                            && SoulreaperBowItem.newMeta(20, 0).perfectDraw(),
                    "18..22t draw must be Perfect Draw with 2 stacks");
            fireArrow(f, s, zp, 20);
            helper.assertTrue(zp.getEffect(MobEffects.GLOWING) != null,
                    "Perfect Draw must apply its Glowing Soul Mark");
            zp.discard();
            z.discard();

            // 50% cross-archer detonation with separate owned marks.
            Zombie zx = f.zombie(p.add(0, 0, 5.0), 100f, 100f, 0f);
            fireArrow(f, s, zx, 20); // owner S: 2 stacks, no detonation yet
            Bot s2 = f.botWithRelic("srs2", RelicType.SOULREAPER_BOW, false);
            f.place(s2, p, 0f, 0f);
            fireArrow(f, s2, zx, 23); // cross-archer hit: S's 2 stacks at 50%
            helper.assertTrue(Math.abs((100f - zx.getHealth()) - 2.0f) < 0.05f,
                    "cross-archer detonation must deal 50% (2.0), dropped "
                            + (100f - zx.getHealth()));
            fireArrow(f, s2, zx, 23); // S2's own 1 + 1 stacks -> full detonation
            helper.assertTrue(Math.abs((100f - zx.getHealth()) - 6.0f) < 0.05f,
                    "second shooter's own mark must later detonate at 100% (4.0), total 6.0, got "
                            + (100f - zx.getHealth()));
            f.remove(s2);
            zx.discard();
            f.remove(s);

            // 8t windup interrupt refunds 50% cooldown and removes slow/lock.
            Bot wi = f.botWithRelic("srw", RelicType.SOULREAPER_BOW, false);
            f.place(wi, p, 0f, 0f);
            wi.player.getInventory().setItem(1, new ItemStack(Items.ARROW, 64));
            wi.player.getInventory().setSelectedSlot(0);
            Zombie zw = f.zombie(p.add(0, 0, 6.0), 100f, 100f, 0f);
            double baseSpeed = wi.player.getAttributeValue(Attributes.MOVEMENT_SPEED);
            f.pressR(wi);
            helper.assertTrue(wi.chatContains("charging!"),
                    "R must start the 8t Soul Piercer windup");
            long cdStart = f.cooldown(wi, RelicType.SOULREAPER_BOW.ability2CooldownKey);
            helper.assertTrue(cdStart == 14, "base Soul Piercer cooldown must be 14s, got " + cdStart);
            helper.assertTrue(RelicboundMod.RELICS.isActionLockedByWeapon(wi.player, f.level),
                    "Soul Piercer windup must lock actions");
            double slowed = wi.player.getAttributeValue(Attributes.MOVEMENT_SPEED);
            helper.assertTrue(slowed < baseSpeed * 0.8,
                    "windup must apply the 45% slow, speed " + slowed + " vs " + baseSpeed);
            f.advance(4);
            helper.assertTrue(!wi.chatContains("Soul Piercer!"),
                    "Soul Piercer must not release before 8 ticks");
            RelicboundMod.RELICS.onPlayerDamaged(wi.player, f.level,
                    f.level.damageSources().mobAttack(zw), 4.0f);
            helper.assertTrue(wi.chatContains("interrupted"),
                    "4.0 damage during windup must interrupt Soul Piercer");
            long cdInterrupted = f.cooldown(wi, RelicType.SOULREAPER_BOW.ability2CooldownKey);
            helper.assertTrue(cdInterrupted >= 6 && cdInterrupted <= 7,
                    "windup interrupt must refund 50% of 14s (~7s), got " + cdInterrupted);
            helper.assertTrue(!RelicboundMod.RELICS.isActionLockedByWeapon(wi.player, f.level),
                    "interrupted windup must clear the action lock");
            double restored = wi.player.getAttributeValue(Attributes.MOVEMENT_SPEED);
            helper.assertTrue(Math.abs(restored - baseSpeed) < 0.01,
                    "interrupted windup must remove the movement slow");
            zw.discard();
            f.remove(wi);

            // Full 8t windup completion + Cero beam spawn timing + wall attenuation.
            Bot full = f.botWithRelic("srf", RelicType.SOULREAPER_BOW, false);
            f.place(full, p, 0f, 0f);
            full.player.getInventory().setItem(1, new ItemStack(Items.ARROW, 64));
            full.player.getInventory().setSelectedSlot(0);
            Zombie zf = f.zombie(p.add(0, 0, 6.0), 100f, 100f, 0f);
            helper.assertTrue(RelicboundMod.RELICS.isPhasedFromCapture(full.player) == false,
                    "baseline must not be phased");
            f.pressR(full);
            f.advance(7);
            helper.assertTrue(!full.chatContains("Soul Piercer!"),
                    "Cero beam must not release before tick 8");
            helper.assertTrue(Math.abs(zf.getHealth() - 100f) < 0.01f,
                    "no beam damage before 8-tick windup completes");
            helper.assertTrue(f.vfxCount(p, 30.0) == 0,
                    "no CeroBeam display may exist before the 8t windup completes");
            f.advance(1);
            helper.assertTrue(full.chatContains("Soul Piercer!"),
                    "Soul Piercer must release after exactly 8 ticks");
            helper.assertTrue(Math.abs((100f - zf.getHealth()) - 6.0f) < 0.05f,
                    "unblocked Soul Piercer must deal 6.0 soul_beam damage, dropped "
                            + (100f - zf.getHealth()));
            helper.assertTrue(f.vfxCount(p, 30.0) > 0,
                    "Soul Piercer release must spawn the CeroBeam display");
            zf.discard();
            f.remove(full);

            // One wall attenuates to 0.55x.
            Bot wallShooter = f.botWithRelic("srwl", RelicType.SOULREAPER_BOW, false);
            f.place(wallShooter, p, 0f, 0f);
            wallShooter.player.getInventory().setItem(1, new ItemStack(Items.ARROW, 64));
            wallShooter.player.getInventory().setSelectedSlot(0);
            f.level.setBlockAndUpdate(BlockPos.containing(p).offset(0, 1, 4),
                    Blocks.STONE.defaultBlockState());
            Zombie zwall = f.zombie(p.add(0, 0, 8.0), 100f, 100f, 0f);
            f.pressR(wallShooter);
            f.advance(8);
            helper.assertTrue(Math.abs((100f - zwall.getHealth()) - 3.3f) < 0.1f,
                    "1 wall must attenuate Soul Piercer to 0.55x (3.3), dropped "
                            + (100f - zwall.getHealth()));
            f.level.setBlockAndUpdate(BlockPos.containing(p).offset(0, 1, 4),
                    Blocks.AIR.defaultBlockState());
            zwall.discard();
            f.remove(wallShooter);

            // Obsidian (blast resistance >= 100) stops the beam completely.
            Bot obsShooter = f.botWithRelic("srob", RelicType.SOULREAPER_BOW, false);
            f.place(obsShooter, p, 0f, 0f);
            obsShooter.player.getInventory().setItem(1, new ItemStack(Items.ARROW, 64));
            obsShooter.player.getInventory().setSelectedSlot(0);
            f.level.setBlockAndUpdate(BlockPos.containing(p).offset(0, 1, 4),
                    Blocks.OBSIDIAN.defaultBlockState());
            Zombie zobs = f.zombie(p.add(0, 0, 8.0), 100f, 100f, 0f);
            f.pressR(obsShooter);
            f.advance(8);
            helper.assertTrue(Math.abs(zobs.getHealth() - 100f) < 0.01f,
                    "obsidian must stop Soul Piercer before the target");
            f.level.setBlockAndUpdate(BlockPos.containing(p).offset(0, 1, 4),
                    Blocks.AIR.defaultBlockState());
            zobs.discard();
            f.remove(obsShooter);

            // Facing shield blocks 60% of soul_beam (6.0 -> 2.4) and damages shield.
            Bot beamShooter = f.botWithRelic("srsb", RelicType.SOULREAPER_BOW, false);
            f.place(beamShooter, p, 0f, 0f);
            beamShooter.player.getInventory().setItem(1, new ItemStack(Items.ARROW, 64));
            beamShooter.player.getInventory().setSelectedSlot(0);
            Bot shield = f.botShield("srsh");
            f.place(shield, p.add(0, 0, 6.0), 180f, 0f); // face -Z toward shooter
            shield.player.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
            shield.shieldBlocking = true;
            shield.player.setHealth(20f);
            ItemStack shieldStack = shield.player.getOffhandItem();
            helper.assertTrue(shield.player.isBlocking(), "shield bot must report blocking");
            f.pressR(beamShooter);
            f.advance(8);
            float shieldDrop = 20f - shield.player.getHealth();
            helper.assertTrue(Math.abs(shieldDrop - 2.4f) < 0.08f,
                    "soul_beam must be blocked by 60% (2.4 damage), dropped " + shieldDrop);
            helper.assertTrue(shieldStack.getDamageValue() > 0,
                    "blocking soul_beam must damage the shield");
            f.remove(shield);
            f.remove(beamShooter);

            // Point-blank Soul Repulse: push + 1.0 damage, 12s cooldown.
            Bot archer = f.botWithRelic("srp", RelicType.SOULREAPER_BOW, false);
            f.place(archer, p, 0f, 0f);
            Zombie zr = f.zombie(p.add(0, 0, 2.5), 20f, 20f, 0f);
            zr.setDeltaMovement(Vec3.ZERO);
            RelicboundMod.RELICS.onPlayerDamaged(archer.player, f.level,
                    f.level.damageSources().mobAttack(zr), 1.0f);
            helper.assertTrue(archer.chatContains("Soul Repulse!"),
                    "close-range hit while holding Soulreaper must trigger Repulse");
            helper.assertTrue(Math.abs((20f - zr.getHealth()) - 1.0f) < 0.05f,
                    "Repulse must deal 1.0 damage");
            Vec3 push = zr.getDeltaMovement();
            helper.assertTrue(Math.abs(push.horizontalDistance() - 0.6) < 0.05
                            && Math.abs(push.y - 0.2) < 0.05,
                    "Repulse must push 0.6 horizontal + 0.2 lift, got " + push);
            archer.clearMessages();
            zr.setDeltaMovement(Vec3.ZERO);
            float hpAfterRepulse = zr.getHealth();
            RelicboundMod.RELICS.onPlayerDamaged(archer.player, f.level,
                    f.level.damageSources().mobAttack(zr), 1.0f);
            helper.assertTrue(!archer.chatContains("Soul Repulse!"),
                    "Repulse must respect its 12s cooldown");
            helper.assertTrue(Math.abs(zr.getHealth() - hpAfterRepulse) < 0.01f,
                    "cooldown-blocked Repulse must not deal damage again");
            zr.discard();
            f.remove(archer);
        });
    }

    // ==================================================================
    // 5. Dawnbreaker
    // ==================================================================

    @GameTest(maxTicks = 2400)
    public void dawnbreakerBrandHealAndContestableRecallableSunspire(GameTestHelper helper) {
        runNow(helper, "Dawnbreaker ecosystem", f -> {
            f.arena(f.center, 16, 8);
            Vec3 p = f.atCenter();

            // 3rd-hit Radiant Brand heals the lowest injured ally.
            Bot dawn = f.botWithRelic("dwn", RelicType.DAWNBREAKER, false);
            Bot ally = f.bot("dwal");
            f.team(dawn, ally);
            f.place(dawn, p, 0f, 0f);
            f.place(ally, p.add(1.5, 0, 0), 0f, 0f);
            ally.player.setHealth(10f);
            Zombie brandZ = f.zombie(p.add(0, 0, 2.0), 100f, 100f, 0f);
            for (int i = 0; i < 3; i++) {
                if (i > 0) f.advance(9);
                f.melee(dawn, brandZ);
            }
            helper.assertTrue(dawn.chatContains("Radiant Brand!"),
                    "3rd qualifying hit must fire Radiant Brand");
            helper.assertTrue(Math.abs(ally.player.getHealth() - 14.0f) < 0.05f,
                    "Radiant Brand must heal the injured ally by 4.0, got "
                            + ally.player.getHealth());
            helper.assertTrue(ally.chatContains("Radiant Brand healed you!"),
                    "healed ally must be notified");
            brandZ.discard();
            f.remove(dawn);
            f.remove(ally);

            // Sunspire: Interaction, non-stacking attributes, exit cleanup,
            // ramping Sunburn 1->3 with no Blindness, enemy 3-hit Desecrate.
            Bot d1 = f.botWithRelic("dwn1", RelicType.DAWNBREAKER, false);
            Bot a1 = f.bot("dwa1");
            f.team(d1, a1);
            f.place(d1, p, 0f, 90f); // look down to plant at feet
            f.place(a1, p.add(1.0, 0, 0), 0f, 0f);
            f.pressR(d1);
            helper.assertTrue(d1.chatContains("raising"),
                    "Sunspire must enter its 10t windup");
            f.advance(10);
            helper.assertTrue(d1.chatContains("planted"),
                    "Sunspire must plant after 10 ticks");
            f.advance(20);
            helper.assertTrue(f.status(d1).contains("Sunspire: ACTIVE"),
                    "Sunspire must arm after 20 more ticks, status " + f.status(d1));
            Entity interaction = f.nearestInteraction(d1.player.position());
            helper.assertTrue(interaction != null && !interaction.isRemoved(),
                    "Sunspire must spawn a contestable Interaction entity");

            AttributeInstance a1Atk = a1.player.getAttribute(Attributes.ATTACK_DAMAGE);
            AttributeInstance a1Arm = a1.player.getAttribute(Attributes.ARMOR);
            helper.assertTrue(a1Atk != null && a1Atk.getModifier(SUNSPIRE_DAMAGE) != null
                            && Math.abs(a1Atk.getModifier(SUNSPIRE_DAMAGE).amount() - 2.0) < 0.01,
                    "Sunspire ally must gain +2.0 attack damage");
            helper.assertTrue(a1Arm != null && a1Arm.getModifier(SUNSPIRE_ARMOR) != null
                            && Math.abs(a1Arm.getModifier(SUNSPIRE_ARMOR).amount() - 1.0) < 0.01,
                    "Sunspire ally must gain +1.0 armor");
            double atkInside = a1.player.getAttributeValue(Attributes.ATTACK_DAMAGE);
            f.advance(5);
            helper.assertTrue(Math.abs(a1.player.getAttributeValue(Attributes.ATTACK_DAMAGE)
                            - atkInside) < 0.01
                            && Math.abs(a1Atk.getModifier(SUNSPIRE_DAMAGE).amount() - 2.0) < 0.01,
                    "overlapping Sunspire ticks must not stack transient attributes");

            // Exit cleanup: leaving drops attributes and grants 60t Speed I.
            f.place(a1, p.add(8.0, 0, 0), 0f, 0f);
            f.advance(1);
            helper.assertTrue(a1Atk.getModifier(SUNSPIRE_DAMAGE) == null
                            && a1Arm.getModifier(SUNSPIRE_ARMOR) == null,
                    "leaving Sunspire must remove transient attributes");
            MobEffectInstance exitSpeed = a1.player.getEffect(MobEffects.SPEED);
            helper.assertTrue(exitSpeed != null && exitSpeed.getDuration() == 60
                            && exitSpeed.getAmplifier() == 0,
                    "leaving Sunspire must grant 60t Speed I, got " + exitSpeed);
            helper.assertTrue(a1.chatContains("Carry the Dawn!"),
                    "leaving Sunspire must notify the ally");

            // Ramping Sunburn 1 -> 3 (and cap), zero Blindness.
            Zombie burn = f.zombie(p.add(2.5, 0, 0), 100f, 100f, 0f);
            float prev = burn.getHealth();
            int[] expectedRamp = {1, 2, 3, 3};
            for (int i = 0; i < expectedRamp.length; i++) {
                f.advance(20);
                float drop = prev - burn.getHealth();
                helper.assertTrue(Math.abs(drop - expectedRamp[i]) < 0.05f,
                        "Sunburn stack " + (i + 1) + " must deal " + expectedRamp[i]
                                + " damage, dropped " + drop);
                helper.assertTrue(burn.getEffect(MobEffects.BLINDNESS) == null,
                        "Sunspire must never apply Blindness");
                prev = burn.getHealth();
            }
            burn.discard();

            // Enemy Desecrate (3 hits in 60t) shatters + applies +4s Broken Oath
            // and cleans up ally modifiers.
            Bot enemy = f.bot("dwe");
            f.place(enemy, p.add(5.0, 0, 5.0), 0f, 0f);
            int cdBeforeShatter = (int) f.cooldown(d1, RelicType.DAWNBREAKER.ability2CooldownKey);
            for (int i = 0; i < 3; i++) {
                if (i > 0) f.advance(1);
                RelicboundMod.RELICS.onInteractEntity(enemy.player, f.level, interaction, true);
                if (i == 0) helper.assertTrue(enemy.chatContains("(1/3)"),
                        "first Desecrate hit must report 1/3");
                if (i == 1) helper.assertTrue(enemy.chatContains("(2/3)"),
                        "second Desecrate hit must report 2/3");
            }
            helper.assertTrue(enemy.chatContains("shattered"),
                    "3rd Desecrate hit must shatter the Sunspire");
            helper.assertTrue(interaction.isRemoved(),
                    "shattered Sunspire must remove its Interaction");
            helper.assertTrue(d1.chatContains("Broken Oath (+4s"),
                    "shattering must apply Broken Oath (+4s)");
            int cdAfterShatter = (int) f.cooldown(d1, RelicType.DAWNBREAKER.ability2CooldownKey);
            helper.assertTrue(cdAfterShatter >= cdBeforeShatter + 3,
                    "Broken Oath must add 4s cooldown (before " + cdBeforeShatter
                            + ", after " + cdAfterShatter + ")");
            helper.assertTrue(a1Atk.getModifier(SUNSPIRE_DAMAGE) == null,
                    "zone removal must clean up Sunspire modifiers");
            helper.assertTrue(!f.status(d1).contains("Sunspire: ACTIVE"),
                    "shattered Sunspire must not remain active");
            f.remove(d1);
            f.remove(a1);
            f.remove(enemy);

            // Owner right-click Recall: 35% refund + 60t Speed I, no Broken Oath.
            Bot d2 = f.botWithRelic("dwn2", RelicType.DAWNBREAKER, false);
            f.place(d2, p, 0f, 90f);
            f.pressR(d2);
            f.advance(10);
            f.advance(20);
            Entity interaction2 = f.nearestInteraction(d2.player.position());
            helper.assertTrue(interaction2 != null, "second Sunspire Interaction missing");
            int cdBeforeRecall = (int) f.cooldown(d2, RelicType.DAWNBREAKER.ability2CooldownKey);
            f.place(d2, p, 0f, 90f); // ensure inside zone
            RelicboundMod.RELICS.onInteractEntity(d2.player, f.level, interaction2, false);
            helper.assertTrue(d2.chatContains("Recalled!"),
                    "owner right-click must recall the Sunspire");
            int cdAfterRecall = (int) f.cooldown(d2, RelicType.DAWNBREAKER.ability2CooldownKey);
            helper.assertTrue(cdAfterRecall <= cdBeforeRecall - 5
                            && cdAfterRecall >= 11 && cdAfterRecall <= 14,
                    "Recall must refund 35% of the 20s cooldown (~13s), got "
                            + cdAfterRecall + " from " + cdBeforeRecall);
            MobEffectInstance recallSpeed = d2.player.getEffect(MobEffects.SPEED);
            helper.assertTrue(recallSpeed != null && recallSpeed.getDuration() == 60
                            && recallSpeed.getAmplifier() == 0,
                    "Recall must grant 60t exit Speed I to nearby allies/owner");
            helper.assertTrue(interaction2.isRemoved(),
                    "recalled Sunspire must remove its Interaction");
            helper.assertTrue(d2.player.getAttribute(Attributes.ATTACK_DAMAGE)
                            .getModifier(SUNSPIRE_DAMAGE) == null,
                    "recall must clean up Sunspire owner attributes");
            f.remove(d2);
        });
    }

    // ==================================================================
    // 6. Whisperwind
    // ==================================================================

    @GameTest(maxTicks = 3000)
    public void whisperwindEntityPinMomentumDeadZoneAntiFleeAndSnareInterrupt(GameTestHelper helper) {
        runNow(helper, "Whisperwind ecosystem", f -> {
            f.arena(f.center, 16, 26, 7);
            Vec3 p = f.atCenter();

            // Horizontal-only Momentum, fall immunity from gain, Zephyr suppression.
            Bot mover = f.botWithRelic("whm", RelicType.WHISPERWIND, false);
            f.place(mover, p.add(-6, 0, -8), 0f, 0f);
            mover.player.setDeltaMovement(0.3, 0, 0);
            f.advance(60);
            helper.assertTrue(f.status(mover).contains("Momentum: 3/3"),
                    "sustained horizontal speed must build Momentum to 3/3, got "
                            + f.status(mover));
            f.remove(mover);

            Bot faller = f.botWithRelic("whf", RelicType.WHISPERWIND, false);
            f.place(faller, p.add(-6, 0, -8), 0f, 0f);
            faller.player.setDeltaMovement(0.3, -0.8, 0);
            f.advance(60);
            helper.assertTrue(f.status(faller).contains("Momentum: 0/3"),
                    "falling vertical velocity must be ignored for Momentum gain, got "
                            + f.status(faller));
            faller.player.setDeltaMovement(0.3, 0, 0);
            f.advance(20);
            helper.assertTrue(f.status(faller).contains("Momentum: 1/3"),
                    "level horizontal speed must then grant a Momentum stack, got "
                            + f.status(faller));
            f.remove(faller);

            Bot zeph = f.botWithRelic("whz", RelicType.WHISPERWIND, false);
            f.place(zeph, p.add(-6, 0, -8), 0f, 0f);
            zeph.player.setItemSlot(EquipmentSlot.FEET,
                    RelicboundMod.RELICS.createRelicStack(RelicType.ZEPHYR_BOOTS));
            zeph.player.setShiftKeyDown(true);
            f.pressR(zeph); // Updraft suppresses Momentum for 40 ticks
            zeph.player.setShiftKeyDown(false);
            zeph.player.setDeltaMovement(0.3, 0, 0);
            f.advance(25);
            helper.assertTrue(f.status(zeph).contains("Momentum: 0/3"),
                    "Zephyr movement suppression must block Momentum gain, got "
                            + f.status(zeph));
            f.remove(zeph);

            // Dead zone <1.2b grants zero bonus and keeps 3 Momentum stacks;
            // outside Counter-Thrust consumes 3 stacks for +3.5 physical.
            Bot w = f.botWithRelic("whw", RelicType.WHISPERWIND, false);
            f.place(w, p, 0f, 0f);
            w.player.setDeltaMovement(0.3, 0, 0);
            f.advance(60);
            w.player.setDeltaMovement(Vec3.ZERO);
            helper.assertTrue(f.status(w).contains("Momentum: 3/3"),
                    "precondition: Momentum 3/3");
            Zombie dz = f.zombie(p.add(0, 0, 0.8), 100f, 100f, 0f);
            f.melee(w, dz);
            helper.assertTrue(w.chatContains("Too close — use the point"),
                    "<1.2b hit must be rejected by the dead zone");
            helper.assertTrue(Math.abs(dz.getHealth() - 100f) < 0.01f,
                    "dead-zone hit must deal zero bonus damage");
            helper.assertTrue(f.status(w).contains("Momentum: 3/3"),
                    "dead-zone hit must not consume Momentum stacks");
            f.placeZombie(dz, p.add(0, 0, 2.5));
            f.advance(9);
            float beforeCounter = dz.getHealth();
            meleeHit(f, w, dz);
            helper.assertTrue(w.chatContains("Counter-Thrust!"),
                    "3-stack valid hit must trigger Counter-Thrust");
            helper.assertTrue(Math.abs((beforeCounter - dz.getHealth()) - 3.5f) < 0.05f,
                    "Counter-Thrust must deal 3.5 physical (3*0.5 + 2.0), dropped "
                            + (beforeCounter - dz.getHealth()));
            helper.assertTrue(f.status(w).contains("Momentum: 0/3"),
                    "Counter-Thrust must consume all 3 Momentum stacks");
            dz.discard();
            f.remove(w);

            // Gae Bolg entity pin + zip impale 35% cooldown refund.
            Bot j = f.botWithRelic("whj", RelicType.WHISPERWIND, false);
            f.place(j, p, 0f, 0f);
            Zombie zj = f.zombie(p.add(0, 0, 6.0), 100f, 100f, 0f);
            f.pressR(j);
            helper.assertTrue(j.chatContains("Gae Bolg — windup!"),
                    "R must start the 6t Gae Bolg windup");
            f.advance(5);
            helper.assertTrue(f.status(j).contains("WINDUP"),
                    "Gae Bolg must still be winding up at tick 5");
            helper.assertTrue(Math.abs(zj.getHealth() - 100f) < 0.01f,
                    "javelin must not release before 6 windup ticks");
            f.advance(1);
            helper.assertTrue(j.chatContains("Javelin away!"),
                    "Gae Bolg must release on tick 6");
            boolean pinned = false;
            for (int i = 0; i < 6 && !pinned; i++) {
                f.advance(1);
                pinned = j.chatContains("Gae Bolg pinned! Press R to zip.");
            }
            helper.assertTrue(pinned, "Gae Bolg must entity-pin the zombie target");
            helper.assertTrue(Math.abs((100f - zj.getHealth()) - 3.0f) < 0.05f,
                    "entity pin throw must deal 3.0 damage, dropped " + (100f - zj.getHealth()));
            helper.assertTrue(zj.getEffect(MobEffects.SLOWNESS) != null,
                    "entity pin must apply Slowness");
            long cdBeforeZip = f.cooldown(j, RelicType.WHISPERWIND.ability2CooldownKey);
            float beforeImpale = zj.getHealth();
            j.clearMessages();
            f.pressR(j);
            helper.assertTrue(j.chatContains("Gae Bolg — zip!"), "second R must start the zip");
            boolean impaled = false;
            for (int i = 0; i < 20 && !impaled; i++) {
                f.advance(1);
                j.player.move(MoverType.SELF, j.player.getDeltaMovement());
                impaled = j.chatContains("Gae Bolg — Impale!");
            }
            helper.assertTrue(impaled, "zip to an entity pin must land an Impale");
            float impaleDrop = beforeImpale - zj.getHealth();
            helper.assertTrue(Math.abs(impaleDrop - 3.5f) < 0.06f,
                    "Gae Bolg Impale must deal 3.5 damage, dropped " + impaleDrop);
            long cdAfterImpale = f.cooldown(j, RelicType.WHISPERWIND.ability2CooldownKey);
            helper.assertTrue(cdAfterImpale < cdBeforeZip && cdAfterImpale >= 7 && cdAfterImpale <= 9,
                    "entity impale must refund 35% of 12s (~8s), before " + cdBeforeZip
                            + " after " + cdAfterImpale);
            zj.discard();
            f.remove(j);

            // Shield block -> 50t terrain fallback without damage/slowness.
            Bot js = f.botWithRelic("whs", RelicType.WHISPERWIND, false);
            f.place(js, p, 0f, 0f);
            Bot shield = f.botShield("whsh");
            f.place(shield, p.add(0, 0, 4.0), 180f, 0f);
            shield.player.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
            shield.shieldBlocking = true;
            shield.player.setHealth(20f);
            f.pressR(js);
            f.advance(6);
            boolean blocked = false;
            for (int i = 0; i < 8 && !blocked; i++) {
                f.advance(1);
                blocked = js.chatContains("Shielded — javelin pinned at their feet!");
            }
            helper.assertTrue(blocked, "shielded target must fall back to a terrain pin");
            helper.assertTrue(Math.abs(shield.player.getHealth() - 20f) < 0.01f,
                    "shield-blocked javelin must deal zero damage");
            helper.assertTrue(shield.player.getEffect(MobEffects.SLOWNESS) == null,
                    "shield-blocked javelin must apply no Slowness");
            helper.assertTrue(f.status(js).contains("ANCHORED"),
                    "shield fallback must pin at the target's feet (ANCHORED)");
            f.remove(shield);
            f.remove(js);

            // Whiff floors cooldown at 3s.
            Bot jw = f.botWithRelic("whw2", RelicType.WHISPERWIND, false);
            f.place(jw, p, 0f, 0f);
            f.pressR(jw);
            f.advance(6);
            boolean whiffed = false;
            for (int i = 0; i < 16 && !whiffed; i++) {
                f.advance(1);
                whiffed = jw.chatContains("Gae Bolg missed — cooldown 3s.");
            }
            helper.assertTrue(whiffed, "open-air javelin throw must whiff");
            helper.assertTrue(f.cooldown(jw, RelicType.WHISPERWIND.ability2CooldownKey) == 3,
                    "whiff must floor the cooldown to 3s, got "
                            + f.cooldown(jw, RelicType.WHISPERWIND.ability2CooldownKey));
            f.remove(jw);

            // Pure escape (>8b from any hostile) keeps the full 12s cooldown.
            Bot je = f.botWithRelic("whe", RelicType.WHISPERWIND, false);
            f.place(je, p, 0f, 0f);
            f.level.setBlockAndUpdate(BlockPos.containing(p).offset(0, 1, 10),
                    Blocks.STONE.defaultBlockState());
            f.discardLivingNear(p.add(0, 0, 10.0), 9.0, je.player);
            f.pressR(je);
            f.advance(6);
            boolean anchored = false;
            for (int i = 0; i < 10 && !anchored; i++) {
                f.advance(1);
                anchored = f.status(je).contains("ANCHORED");
            }
            helper.assertTrue(anchored, "javelin must terrain-pin against the wall");
            long cdBeforeEscape = f.cooldown(je, RelicType.WHISPERWIND.ability2CooldownKey);
            f.discardLivingNear(p.add(0, 0, 10.0), 9.0, je.player);
            je.clearMessages();
            f.pressR(je);
            boolean escaped = false;
            for (int i = 0; i < 20 && !escaped; i++) {
                f.advance(1);
                je.player.move(MoverType.SELF, je.player.getDeltaMovement());
                escaped = je.chatContains("Gae Bolg — escape!");
            }
            helper.assertTrue(escaped, "zip with no hostile inside 8b must classify as escape");
            long cdAfterEscape = f.cooldown(je, RelicType.WHISPERWIND.ability2CooldownKey);
            helper.assertTrue(cdAfterEscape >= 11 && cdAfterEscape <= 12
                            && cdAfterEscape >= cdBeforeEscape - 1,
                    "pure escape must not refund the 12s cooldown, before " + cdBeforeEscape
                            + " after " + cdAfterEscape);
            f.level.setBlockAndUpdate(BlockPos.containing(p).offset(0, 1, 10),
                    Blocks.AIR.defaultBlockState());
            f.remove(je);

            // Cobweb and Slowness II (snare) block zip; >=4.0 damage interrupts.
            Bot jc = f.botWithRelic("whc", RelicType.WHISPERWIND, false);
            f.place(jc, p, 0f, 0f);
            f.level.setBlockAndUpdate(BlockPos.containing(p).offset(0, 1, 8),
                    Blocks.STONE.defaultBlockState());
            f.pressR(jc);
            f.advance(6);
            anchored = false;
            for (int i = 0; i < 10 && !anchored; i++) {
                f.advance(1);
                anchored = f.status(jc).contains("ANCHORED");
            }
            helper.assertTrue(anchored, "terrain anchor precondition");
            BlockPos feet = BlockPos.containing(jc.player.position());
            f.level.setBlockAndUpdate(feet, Blocks.COBWEB.defaultBlockState());
            jc.clearMessages();
            Vec3 beforeSnare = jc.player.position();
            f.pressR(jc);
            helper.assertTrue(jc.chatContains("Rooted — cannot zip!"),
                    "cobweb must block starting a zip");
            helper.assertTrue(jc.player.position().distanceTo(beforeSnare) < 0.01,
                    "cobweb-blocked zip must not move the caster");
            f.level.setBlockAndUpdate(feet, Blocks.AIR.defaultBlockState());
            jc.player.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, 100, 1,
                    false, false, true));
            jc.clearMessages();
            f.pressR(jc);
            helper.assertTrue(jc.chatContains("Rooted — cannot zip!"),
                    "Slowness II snare must block starting a zip");
            jc.player.removeEffect(MobEffects.SLOWNESS);
            jc.clearMessages();
            Vec3 beforeZip = jc.player.position();
            f.pressR(jc);
            helper.assertTrue(jc.chatContains("Gae Bolg — zip!"), "unrooted zip must start");
            helper.assertTrue(RelicboundMod.RELICS.isPhasedFromCapture(jc.player),
                    "active zip must be phased");
            RelicboundMod.RELICS.onPlayerDamaged(jc.player, f.level,
                    f.level.damageSources().magic(), 3.9f);
            helper.assertTrue(!jc.chatContains("Hit — zip interrupted!"),
                    "3.9 damage must not interrupt zip");
            helper.assertTrue(RelicboundMod.RELICS.isPhasedFromCapture(jc.player),
                    "zip must remain active after 3.9 damage");
            long cdBeforeInterrupt = f.cooldown(jc, RelicType.WHISPERWIND.ability2CooldownKey);
            RelicboundMod.RELICS.onPlayerDamaged(jc.player, f.level,
                    f.level.damageSources().magic(), 4.0f);
            helper.assertTrue(jc.chatContains("Hit — zip interrupted!"),
                    ">=4.0 damage must interrupt an active zip");
            helper.assertTrue(!RelicboundMod.RELICS.isPhasedFromCapture(jc.player),
                    "interrupted zip must clear phased state");
            long cdAfterInterrupt = f.cooldown(jc, RelicType.WHISPERWIND.ability2CooldownKey);
            helper.assertTrue(cdAfterInterrupt < cdBeforeInterrupt
                            && cdAfterInterrupt >= 5 && cdAfterInterrupt <= 7,
                    "zip interrupt must refund 50% (~6s), before " + cdBeforeInterrupt
                            + " after " + cdAfterInterrupt);
            f.level.setBlockAndUpdate(BlockPos.containing(p).offset(0, 1, 8),
                    Blocks.AIR.defaultBlockState());
            f.remove(jc);
        });
    }

    // ==================================================================
    // 7. Blight Scythe
    // ==================================================================

    @GameTest(maxTicks = 2400)
    public void blightTipSweetspotReturnOnlyHealCatchRefundAndBossCap(GameTestHelper helper) {
        runNow(helper, "Blight Scythe ecosystem", f -> {
            f.arena(f.center, 16, 7);
            Vec3 p = f.atCenter();

            // Tip sweetspot >=2.2b applies Blight + bonus; close hits do not.
            Bot b = f.botWithRelic("bls", RelicType.BLIGHT_SCYTHE, false);
            f.place(b, p, 0f, 0f);
            Zombie zTip = f.zombie(p.add(0, 0, 3.0), 100f, 100f, 0f);
            f.melee(b, zTip);
            helper.assertTrue(Math.abs((100f - zTip.getHealth()) - 1.5f) < 0.05f,
                    ">=2.2b tip sweetspot must add 1.5 bonus damage, dropped "
                            + (100f - zTip.getHealth()));
            Zombie zClose = f.zombie(p.add(0, 0, 1.5), 100f, 100f, 0f);
            f.advance(9);
            f.melee(b, zClose);
            helper.assertTrue(Math.abs(zClose.getHealth() - 100f) < 0.01f,
                    "inside 2.2b must not be a tip sweetspot");
            zClose.discard();

            // Base threshold 25%: 24% HP executes for 2.0.
            Zombie zBase = f.zombie(p.add(0, 0, 1.5), 100f, 24f, 0f);
            f.advance(9);
            float beforeBaseExec = zBase.getHealth();
            f.melee(b, zBase);
            helper.assertTrue(b.chatContains("Harvest Execute!"),
                    "24% HP at 0 stacks must trigger Harvest Execute");
            helper.assertTrue(Math.abs((beforeBaseExec - zBase.getHealth()) - 2.0f) < 0.05f,
                    "0-stack Execute must deal 2.0, dropped "
                            + (beforeBaseExec - zBase.getHealth()));
            zBase.discard();

            // 3 Blight stacks raise threshold to 37%; execute clears i-frames
            // and deals 7.0.
            Zombie zStack = f.zombie(p.add(0, 0, 3.0), 100f, 100f, 0f);
            for (int i = 0; i < 3; i++) {
                f.advance(9);
                zStack.setHealth(100f);
                zStack.invulnerableTime = 0;
                f.melee(b, zStack);
            }
            f.placeZombie(zStack, p.add(0, 0, 1.5)); // no new tip stack
            zStack.setHealth(30f); // 30% is above base 25% but under 37%
            zStack.invulnerableTime = 20;
            f.advance(9);
            b.clearMessages();
            f.melee(b, zStack);
            helper.assertTrue(b.chatContains("Harvest Execute!"),
                    "30% HP with 3 Blight stacks must execute at the 37% threshold");
            helper.assertTrue(Math.abs(zStack.getHealth() - 23.0f) < 0.05f,
                    "3-stack Harvest Execute must deal 7.0 through i-frames, got "
                            + zStack.getHealth());
            zStack.discard();

            // 40% HP with 3 stacks must NOT execute (threshold capped at 37%).
            Zombie zNo = f.zombie(p.add(0, 0, 3.0), 100f, 100f, 0f);
            for (int i = 0; i < 3; i++) {
                f.advance(9);
                zNo.setHealth(100f);
                zNo.invulnerableTime = 0;
                f.melee(b, zNo);
            }
            f.placeZombie(zNo, p.add(0, 0, 1.5));
            zNo.setHealth(40f);
            f.advance(9);
            f.melee(b, zNo);
            helper.assertTrue(Math.abs(zNo.getHealth() - 40f) < 0.01f,
                    "40% HP with 3 stacks must stay above the 37% execute threshold");
            zNo.discard();

            // Boss (Warden tag) execute respects the tuned 8.0 boss cap.
            helper.assertTrue(Math.abs(RelicTuning.w("blight_scythe")
                    .d("execute.boss_cap") - 8.0) < 0.001,
                    "Blight Scythe execute boss cap tuning must be 8.0");
            Bot bossBot = f.botWithRelic("blb", RelicType.BLIGHT_SCYTHE, false);
            f.place(bossBot, p.add(-8, 0, 0), 0f, 0f);
            Warden warden = new Warden(net.minecraft.world.entity.EntityTypes.WARDEN, f.level);
            warden.setNoAi(true);
            warden.setPersistenceRequired();
            warden.setPos(p.add(-8, 0, 3.0));
            f.level.addFreshEntity(warden);
            f.track(warden);
            double wMax = warden.getMaxHealth();
            for (int i = 0; i < 3; i++) {
                f.advance(9);
                warden.setHealth((float) wMax * 0.8f);
                warden.invulnerableTime = 0;
                f.melee(bossBot, warden);
            }
            f.placeMob(warden, p.add(-8, 0, 1.5));
            warden.setHealth(170f); // 34% of 500 HP, under 37%
            warden.invulnerableTime = 0;
            f.advance(9);
            bossBot.clearMessages();
            f.melee(bossBot, warden);
            helper.assertTrue(bossBot.chatContains("Harvest Execute!"),
                    "boss under 37% must trigger Harvest Execute");
            float bossDrop = 170f - warden.getHealth();
            helper.assertTrue(bossDrop > 0f && bossDrop <= 8.0f + 0.05f,
                    "boss execute must never exceed the 8.0 cap, dropped " + bossDrop);
            warden.discard();
            f.remove(bossBot);
            f.remove(b);

            // Boomerang: outbound deals damage but 0 heal; return-only heal
            // caps at 4.0; advancing catch (>0.08) grants 35% refund via 7t window.
            Bot thrower = f.botWithRelic("blt", RelicType.BLIGHT_SCYTHE, false);
            f.place(thrower, p, 0f, 0f);
            thrower.player.setHealth(10f);
            for (int i = 0; i < 6; i++) {
                double x = (i % 3) * 0.8 - 0.8;
                double z = 4.0 + (i / 3) * 1.0;
                f.zombie(p.add(x, 0, z), 100f, 100f, 0f);
            }
            thrower.clearMessages();
            f.pressR(thrower);
            f.advance(16); // through windup (5t) + outbound (9t) + apex start
            helper.assertTrue(Math.abs(thrower.player.getHealth() - 10f) < 0.01f,
                    "outbound boomerang hits must heal 0");
            thrower.player.setDeltaMovement(0, 0, 0.25);
            boolean caught = false;
            for (int i = 0; i < 60 && !caught; i++) {
                thrower.player.setDeltaMovement(0, 0, 0.25);
                f.advance(1);
                caught = thrower.actionBarContains("Catch! -35%");
            }
            helper.assertTrue(caught,
                    "advancing catch (>0.08 dot) must resolve a 35% refund after 7t");
            helper.assertTrue(Math.abs(thrower.player.getHealth() - 14.0f) < 0.05f,
                    "return-only heal must total and cap at 4.0 (10 -> 14), got "
                            + thrower.player.getHealth());
            long cdAfterCatch = f.cooldown(thrower, RelicType.BLIGHT_SCYTHE.ability2CooldownKey);
            helper.assertTrue(cdAfterCatch <= 6 && cdAfterCatch >= 5,
                    "advancing catch must refund 35% of 9s (~6s), got " + cdAfterCatch);
            f.remove(thrower);
            f.clearMobs();

            // Stationary catch queued refund is cancelled by hostile damage in
            // the 7t recovery window.
            Bot victimizer = f.botWithRelic("blt2", RelicType.BLIGHT_SCYTHE, false);
            f.place(victimizer, p, 0f, 0f);
            victimizer.player.setHealth(20f);
            victimizer.player.setDeltaMovement(Vec3.ZERO);
            f.pressR(victimizer);
            boolean displayGone = false;
            for (int i = 0; i < 60 && !displayGone; i++) {
                victimizer.player.setDeltaMovement(Vec3.ZERO);
                f.advance(1);
                displayGone = f.vfxCount(p, 20.0) == 0;
            }
            helper.assertTrue(displayGone, "stationary boomerang must return and be caught");
            helper.assertTrue(!victimizer.chatContains("Scythe lost!"),
                    "boomerang must be caught, not despawned");
            Zombie attacker = f.zombie(p.add(5, 0, 5), 20f, 20f, 0f);
            RelicboundMod.RELICS.onPlayerDamaged(victimizer.player, f.level,
                    f.level.damageSources().mobAttack(attacker), 2.0f);
            helper.assertTrue(victimizer.chatContains("Catch interrupted!"),
                    "hostile damage inside the 7t recovery must cancel the catch refund");
            f.advance(10);
            helper.assertTrue(!victimizer.actionBarContains("Catch! -"),
                    "cancelled catch must never apply its cooldown refund");
            long cdAfterInterrupt = f.cooldown(victimizer, RelicType.BLIGHT_SCYTHE.ability2CooldownKey);
            helper.assertTrue(cdAfterInterrupt >= 8,
                    "cancelled catch must leave the full ~9s cooldown, got " + cdAfterInterrupt);
            attacker.discard();
            f.remove(victimizer);
        });
    }

    // ==================================================================
    // 8. Zephyr shared lockout + Updraft/Vault + OPAC compat
    // ==================================================================

    @GameTest(maxTicks = 2000)
    public void zephyrSharedDisplacementLockoutAndOpacCompat(GameTestHelper helper) {
        runNow(helper, "Zephyr lockout + OPAC safety", f -> {
            f.arena(f.center, 14, 7);
            Vec3 p = f.atCenter();

            // Zephyr Updraft owns the shared 30t displacement lockout: Blink is
            // refused for ticks 0..29 and resumes at tick 30.
            Bot zp = f.botWithRelic("zph", RelicType.PHANTOM_BLADE, false);
            f.place(zp, p, 0f, 0f);
            zp.player.setItemSlot(EquipmentSlot.FEET,
                    RelicboundMod.RELICS.createRelicStack(RelicType.ZEPHYR_BOOTS));
            Zombie target = f.zombie(p.add(0, 0, 3.0), 100f, 100f, 0f);
            zp.player.setShiftKeyDown(true);
            f.pressR(zp);
            zp.player.setShiftKeyDown(false);
            helper.assertTrue(f.cooldown(zp, RelicType.ZEPHYR_BOOTS.ability2CooldownKey) > 0,
                    "Updraft must start its cooldown");
            helper.assertTrue(zp.player.getDeltaMovement().y > 0.5,
                    "Updraft must launch the player upward");
            zp.clearMessages();
            f.pressR(zp);
            helper.assertTrue(zp.chatContains("Displacement locked"),
                    "Zephyr Updraft must lock out Phantom Blink");
            helper.assertTrue(f.cooldown(zp, RelicType.PHANTOM_BLADE.ability2CooldownKey) == 0,
                    "locked-out Blink must not consume cooldown");
            f.advance(29);
            zp.clearMessages();
            f.pressR(zp);
            helper.assertTrue(zp.chatContains("Displacement locked"),
                    "shared displacement lockout must still hold at tick 29");
            helper.assertTrue(f.cooldown(zp, RelicType.PHANTOM_BLADE.ability2CooldownKey) == 0,
                    "tick-29 locked Blink must still cost zero cooldown");
            f.advance(1);
            zp.clearMessages();
            f.pressR(zp);
            helper.assertTrue(zp.chatContains("channeling"),
                    "Blink must resume once the 1.5s/30t lockout expires");
            helper.assertTrue(f.cooldown(zp, RelicType.PHANTOM_BLADE.ability2CooldownKey) > 0,
                    "unlocked Blink must start its cooldown");
            target.discard();
            f.remove(zp);

            // Movement weapon (Phantom Blink arrival) locks out Zephyr Updraft.
            Bot pz = f.botWithRelic("pzb", RelicType.PHANTOM_BLADE, false);
            f.place(pz, p.add(0, 0, 5.0), 180f, 0f);
            pz.player.setItemSlot(EquipmentSlot.FEET,
                    RelicboundMod.RELICS.createRelicStack(RelicType.ZEPHYR_BOOTS));
            Zombie tz = f.zombie(p, 100f, 100f, 0f);
            f.pressR(pz);
            f.advance(5); // arrival marks the shared displacement lock
            helper.assertTrue(pz.chatContains("backstab primed!"),
                    "precondition: Phantom Blink arrival");
            pz.player.setShiftKeyDown(true);
            f.pressR(pz); // shift+R routes to Updraft, which must be refused
            pz.player.setShiftKeyDown(false);
            helper.assertTrue(f.cooldown(pz, RelicType.ZEPHYR_BOOTS.ability2CooldownKey) == 0,
                    "movement weapon lockout must refuse Zephyr Updraft");
            helper.assertTrue(pz.player.getDeltaMovement().y <= 0.1,
                    "refused Updraft must not launch the player");
            f.advance(29);
            pz.player.setShiftKeyDown(true);
            f.pressR(pz);
            pz.player.setShiftKeyDown(false);
            helper.assertTrue(f.cooldown(pz, RelicType.ZEPHYR_BOOTS.ability2CooldownKey) == 0,
                    "movement lockout must still hold at tick 29");
            f.advance(1);
            pz.player.setShiftKeyDown(true);
            f.pressR(pz);
            pz.player.setShiftKeyDown(false);
            helper.assertTrue(f.cooldown(pz, RelicType.ZEPHYR_BOOTS.ability2CooldownKey) > 0,
                    "Updraft must work once the 30t lockout expires");
            helper.assertTrue(pz.player.getDeltaMovement().y > 0.5,
                    "unlocked Updraft must launch the player");
            tz.discard();
            f.remove(pz);

            // Zephyr Updraft cleanly cancels an armed Blackhand Vault for 50% refund.
            Bot vault = f.botWithRelic("bfv2", RelicType.BLOODFANG_MACE, false);
            f.place(vault, p, 0f, 0f);
            vault.player.setItemSlot(EquipmentSlot.FEET,
                    RelicboundMod.RELICS.createRelicStack(RelicType.ZEPHYR_BOOTS));
            vault.player.setOnGround(true);
            f.pressR(vault);
            helper.assertTrue(f.status(vault).contains("ARMED")
                            && vault.player.getMainHandItem().is(RelicboundItems.BLOODFANG_MACE),
                    "precondition: Blackhand Vault armed");
            vault.player.setShiftKeyDown(true);
            f.pressR(vault);
            vault.player.setShiftKeyDown(false);
            helper.assertTrue(vault.chatContains("Updraft cancelled Molten Vault")
                            && vault.chatContains("50% cooldown refunded"),
                    "Updraft must cancel an armed Molten Vault for a 50% refund");
            long vaultCd = f.cooldown(vault, RelicType.BLOODFANG_MACE.ability2CooldownKey);
            helper.assertTrue(vaultCd >= 6 && vaultCd <= 7,
                    "Vault 50% refund must leave ~7s of the 14s cooldown, got " + vaultCd);
            helper.assertTrue(!RelicboundMod.RELICS.isActionLockedByWeapon(vault.player, f.level),
                    "cancelled Vault must release the action lock");
            helper.assertTrue(!f.status(vault).contains("ARMED"),
                    "cancelled Vault must not remain armed");
            vault.clearMessages();
            vault.player.setOnGround(false);
            f.advance(6);
            helper.assertTrue(!vault.chatContains("Seismic Crater Slam"),
                    "cancelled Vault must never land a slam");
            f.remove(vault);

            // OpacPartyCompat null / non-loaded safety (never throws).
            UUID ua = UUID.randomUUID();
            UUID ub = UUID.randomUUID();
            helper.assertFalse(OpacPartyCompat.areSameOrAllyParty(null, ua, ub),
                    "null server must be safe false");
            helper.assertFalse(OpacPartyCompat.areSameOrAllyParty(f.server, null, ub),
                    "null first UUID must be safe false");
            helper.assertFalse(OpacPartyCompat.areSameOrAllyParty(f.server, ua, null),
                    "null second UUID must be safe false");
            helper.assertFalse(OpacPartyCompat.areSameOrAllyParty(f.server, null, null),
                    "null UUIDs must be safe false");
            boolean available = OpacPartyCompat.isAvailable();
            helper.assertFalse(available, "OPAC must report unavailable when the mod is absent");
            helper.assertFalse(OpacPartyCompat.areSameOrAllyParty(f.server, ua, ua),
                    "non-loaded OPAC must return false even for the same UUID");
            helper.assertFalse(OpacPartyCompat.areSameOrAllyParty(f.server, ua, ub),
                    "non-loaded OPAC must return false for arbitrary UUIDs");
            helper.assertFalse(FabricLoader.getInstance().isModLoaded("openpartiesandclaims")
                            && !available,
                    "OPAC loaded without a bound API must fail safe rather than throw");
        });
    }

    // ==================================================================
    // Harness
    // ==================================================================

    @FunctionalInterface
    private interface ScenarioBody {
        void run(Fixture fixture) throws Exception;
    }

    private static void runNow(GameTestHelper helper, String label, ScenarioBody body) {
        Fixture fixture = new Fixture(helper);
        Throwable failure = null;
        try {
            body.run(fixture);
        } catch (Throwable t) {
            failure = t;
        }
        try {
            fixture.close();
        } catch (Throwable t) {
            if (failure == null) failure = t;
        }
        if (failure != null) {
            RelicboundMod.LOGGER.error("[WeaponEcoTest] FAIL {}", label, failure);
            helper.fail(label + ": " + failure.getClass().getSimpleName()
                    + ": " + failure.getMessage());
        } else {
            RelicboundMod.LOGGER.info("[WeaponEcoTest] PASS {}", label);
            helper.succeed();
        }
    }

    private static void sleepMillis(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void meleeHit(Fixture f, Bot bot, LivingEntity target) {
        target.invulnerableTime = 0;
        bot.player.fillAttack();
        RelicboundMod.RELICS.onAttackEntity(bot.player, f.level,
                InteractionHand.MAIN_HAND, target);
    }

    private static void fireArrow(Fixture f, Bot shooter, LivingEntity victim, int heldTicks) {
        ItemStack bow = shooter.player.getMainHandItem().copy();
        Arrow arrow = new Arrow(f.level, shooter.player, new ItemStack(Items.ARROW), bow);
        arrow.setPos(shooter.player.getX(), shooter.player.getEyeY(), shooter.player.getZ());
        arrow.setDeltaMovement(new Vec3(0, 0, 1));
        SoulreaperBowItem.BowShotMeta meta =
                SoulreaperBowItem.newMeta(heldTicks, f.level.getGameTime());
        RelicboundMod.RELICS.onArrowShot(shooter.player, arrow, meta);
        RelicboundMod.RELICS.onProjectileHit(shooter.player, victim, arrow);
    }

    private static final class Fixture implements AutoCloseable {
        final GameTestHelper helper;
        final MinecraftServer server;
        final ServerLevel level;
        final BlockPos center;
        final List<Bot> bots = new ArrayList<>();
        final List<Entity> tracked = new ArrayList<>();
        final List<Runnable> cleanups = new ArrayList<>();
        final int savedTick;
        final long savedGameTime;
        long gameTime;
        boolean closed;

        Fixture(GameTestHelper helper) {
            this.helper = helper;
            this.level = helper.getLevel();
            this.server = level.getServer();
            this.center = helper.absolutePos(new BlockPos(2, 2, 2));
            this.savedTick = server.getTickCount();
            this.savedGameTime = level.getGameTime();
            this.gameTime = savedGameTime;
        }

        Vec3 atCenter() {
            return new Vec3(center.getX() + 0.5, center.getY(), center.getZ() + 0.5);
        }

        void arena(BlockPos c, int radius, int height) {
            arena(c, radius, radius, height);
        }

        void arena(BlockPos c, int radiusX, int radiusZ, int height) {
            for (int dx = -radiusX; dx <= radiusX; dx++) {
                for (int dz = -radiusZ; dz <= radiusZ; dz++) {
                    level.setBlockAndUpdate(c.offset(dx, -1, dz),
                            Blocks.SMOOTH_STONE.defaultBlockState());
                    for (int dy = 0; dy < height; dy++) {
                        level.setBlockAndUpdate(c.offset(dx, dy, dz),
                                Blocks.AIR.defaultBlockState());
                    }
                }
            }
        }

        void advance(int ticks) {
            for (int i = 0; i < ticks; i++) {
                gameTime++;
                try {
                    SERVER_TICK_COUNT.setInt(server, server.getTickCount() + 1);
                } catch (IllegalAccessException e) {
                    throw new RuntimeException(e);
                }
                ((ServerLevelData) level.getLevelData()).setGameTime(gameTime);
                RelicboundMod.RELICS.tick(server);
            }
        }

        void track(Entity entity) {
            tracked.add(entity);
        }

        Bot bot(String label) {
            return spawnBot(level, label, false);
        }

        Bot botShield(String label) {
            Bot bot = spawnBot(level, label, true);
            return bot;
        }

        Bot botWithRelic(String label, RelicType type, boolean mythic) {
            Bot bot = bot(label);
            bot.player.getInventory().clearContent();
            ItemStack stack = mythic
                    ? RelicboundMod.RELICS.createMythicStack(type, UUID.randomUUID().toString())
                    : RelicboundMod.RELICS.createRelicStack(type);
            bot.player.getInventory().setItem(0, stack);
            bot.player.getInventory().setSelectedSlot(0);
            bot.player.setHealth(bot.player.getMaxHealth());
            return bot;
        }

        Zombie zombie(Vec3 pos, float maxHealth, float health, float yaw) {
            Zombie z = new TestZombie(level);
            z.setNoAi(true);
            z.setPersistenceRequired();
            z.setPos(pos.x, pos.y, pos.z);
            z.setYRot(yaw);
            z.setYHeadRot(yaw);
            z.setDeltaMovement(Vec3.ZERO);
            level.addFreshEntity(z);
            if (z.getAttribute(Attributes.MAX_HEALTH) != null) {
                z.getAttribute(Attributes.MAX_HEALTH).setBaseValue(maxHealth);
            }
            if (z.getAttribute(Attributes.ARMOR) != null) {
                z.getAttribute(Attributes.ARMOR).setBaseValue(0.0);
            }
            z.setHealth(health);
            z.invulnerableTime = 0;
            tracked.add(z);
            return z;
        }

        void place(Bot bot, Vec3 pos, float yaw, float pitch) {
            bot.player.teleportTo(level, pos.x, pos.y, pos.z, Set.of(), yaw, pitch, false);
            bot.player.setDeltaMovement(Vec3.ZERO);
            bot.player.resetFallDistance();
            bot.player.setOnGround(true);
        }

        void placeZombie(Zombie z, Vec3 pos) {
            z.setPos(pos.x, pos.y, pos.z);
            z.setDeltaMovement(Vec3.ZERO);
        }

        void placeMob(LivingEntity e, Vec3 pos) {
            e.setPos(pos.x, pos.y, pos.z);
            e.setDeltaMovement(Vec3.ZERO);
        }

        void remove(Bot bot) {
            cleanups.add(() -> { });
            RelicboundMod.RELICS.clearPlayer(bot.id);
            bot.remove();
            bots.remove(bot);
        }

        void clearMobs() {
            for (Entity e : new ArrayList<>(tracked)) {
                if (!e.isRemoved()) e.discard();
            }
            tracked.clear();
        }

        void discardLivingNear(Vec3 pos, double radius, Entity except) {
            AABB box = new AABB(pos.x - radius, pos.y - radius, pos.z - radius,
                    pos.x + radius, pos.y + radius, pos.z + radius);
            for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, box,
                    e -> e != except && !(e instanceof Player))) {
                e.discard();
            }
        }

        Interaction nearestInteraction(Vec3 pos) {
            Interaction best = null;
            double bestDist = Double.MAX_VALUE;
            for (Interaction in : level.getEntitiesOfClass(Interaction.class,
                    new AABB(pos.x - 8, pos.y - 4, pos.z - 8,
                            pos.x + 8, pos.y + 6, pos.z + 8))) {
                if (in.isRemoved()) continue;
                double d = in.position().distanceTo(pos);
                if (d < bestDist) {
                    bestDist = d;
                    best = in;
                }
            }
            return best;
        }

        int vfxCount(Vec3 pos, double radius) {
            AABB box = new AABB(pos.x - radius, pos.y - radius, pos.z - radius,
                    pos.x + radius, pos.y + radius, pos.z + radius);
            int count = 0;
            for (Display.ItemDisplay d : level.getEntitiesOfClass(Display.ItemDisplay.class, box)) {
                if (!d.isRemoved() && d.entityTags().contains("relicbound_vfx")) count++;
            }
            return count;
        }

        void team(Bot a, Bot b) {
            Scoreboard sb = server.getScoreboard();
            String name = "we" + Integer.toHexString(TEAM_IDS.incrementAndGet());
            PlayerTeam team = sb.addPlayerTeam(name);
            cleanups.add(() -> {
                if (sb.getPlayerTeam(name) != null) sb.removePlayerTeam(team);
            });
            sb.addPlayerToTeam(a.player.getScoreboardName(), team);
            sb.addPlayerToTeam(b.player.getScoreboardName(), team);
        }

        String status(Bot bot) {
            return RelicboundMod.RELICS.getStatusLine(bot.player);
        }

        long cooldown(Bot bot, String key) {
            return RelicboundMod.RELICS.getCooldownRemainingSec(bot.player, key);
        }

        void pressR(Bot bot) {
            RelicboundMod.RELICS.handleArchitectAction(bot.player, "relic_key");
        }

        void melee(Bot bot, LivingEntity target) {
            meleeHit(this, bot, target);
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            for (int i = cleanups.size() - 1; i >= 0; i--) {
                try {
                    cleanups.get(i).run();
                } catch (Throwable ignored) {
                }
            }
            for (Bot bot : new ArrayList<>(bots)) {
                try {
                    RelicboundMod.RELICS.clearPlayer(bot.id);
                    bot.remove();
                } catch (Throwable ignored) {
                }
            }
            bots.clear();
            for (Entity e : tracked) {
                try {
                    if (!e.isRemoved()) e.discard();
                } catch (Throwable ignored) {
                }
            }
            tracked.clear();
            try {
                SERVER_TICK_COUNT.setInt(server, savedTick);
                ((ServerLevelData) level.getLevelData()).setGameTime(savedGameTime);
            } catch (Throwable ignored) {
            }
        }

        private Bot spawnBot(ServerLevel level, String label, boolean shieldMode) {
            MinecraftServer server = level.getServer();
            String name = "we" + label + Integer.toHexString(BOT_IDS.incrementAndGet())
                    + Integer.toHexString((int) (System.nanoTime() & 0xff));
            if (name.length() > 16) name = name.substring(0, 16);
            GameProfile profile = new GameProfile(UUID.randomUUID(), name);
            CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
            TestPlayer player = new TestPlayer(server, level, profile, cookie, shieldMode);
            Connection connection = new Connection(PacketFlow.SERVERBOUND);
            EmbeddedChannel channel = new EmbeddedChannel(connection);
            server.getPlayerList().placeNewPlayer(connection, player, cookie);
            try {
                player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            } catch (Throwable ignored) {
            }
            NameAndId opEntry = new NameAndId(profile);
            if (!server.getPlayerList().isOp(opEntry)) {
                server.getPlayerList().op(opEntry);
            }
            player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            Bot bot = new Bot(player.getUUID(), player.getName().getString(), player,
                    connection, channel, server);
            bots.add(bot);
            return bot;
        }
    }

    private static final class Bot {
        final UUID id;
        final String name;
        final TestPlayer player;
        final Connection connection;
        final EmbeddedChannel channel;
        final MinecraftServer server;
        boolean shieldBlocking;

        Bot(UUID id, String name, TestPlayer player, Connection connection,
            EmbeddedChannel channel, MinecraftServer server) {
            this.id = id;
            this.name = name;
            this.player = player;
            this.connection = connection;
            this.channel = channel;
            this.server = server;
        }

        void remove() {
            try {
                player.getInventory().clearContent();
                if (server.getPlayerList().getPlayer(id) != null) {
                    server.getPlayerList().remove(player);
                }
            } catch (Throwable ignored) {
            }
            try {
                NameAndId entry = new NameAndId(id, name);
                if (server.getPlayerList().isOp(entry)) server.getPlayerList().deop(entry);
            } catch (Throwable ignored) {
            }
            try {
                channel.finishAndReleaseAll();
            } catch (Throwable ignored) {
            }
        }

        boolean actionBarContains(String text) {
            for (Component message : player.actionBar) {
                if (message.getString().contains(text)) return true;
            }
            for (Component message : player.chat) {
                if (message.getString().contains(text)) return true;
            }
            return false;
        }

        boolean chatContains(String text) {
            for (Component message : player.chat) {
                if (message.getString().contains(text)) return true;
            }
            for (Component message : player.actionBar) {
                if (message.getString().contains(text)) return true;
            }
            return false;
        }

        void clearMessages() {
            player.actionBar.clear();
            player.chat.clear();
        }
    }

    private static final class TestPlayer extends ServerPlayer {
        final List<Component> actionBar = new ArrayList<>();
        final List<Component> chat = new ArrayList<>();
        final boolean shieldMode;

        TestPlayer(MinecraftServer server, ServerLevel level, GameProfile profile,
                   CommonListenerCookie cookie, boolean shieldMode) {
            super(server, level, profile, cookie.clientInformation());
            this.shieldMode = shieldMode;
        }

        void fillAttack() {
            this.attackStrengthTicker = 200;
        }

        @Override
        public boolean isBlocking() {
            if (shieldMode) return getOffhandItem().is(Items.SHIELD);
            return super.isBlocking();
        }

        @Override
        public net.minecraft.world.item.ItemStack getItemBlockingWith() {
            if (shieldMode && getOffhandItem().is(Items.SHIELD)) return getOffhandItem();
            return super.getItemBlockingWith();
        }

        @Override
        public InteractionHand getUsedItemHand() {
            if (shieldMode && getOffhandItem().is(Items.SHIELD)) return InteractionHand.OFF_HAND;
            return super.getUsedItemHand();
        }

        @Override
        public boolean hurtServer(ServerLevel level, net.minecraft.world.damagesource.DamageSource source,
                                  float amount) {
            // Fake-shield bots are not in a vanilla using-item state, so keep
            // vanilla hurt knockback from overwriting the relic's push rule.
            Vec3 beforeDelta = getDeltaMovement();
            boolean result = super.hurtServer(level, source, amount);
            if (shieldMode) setDeltaMovement(beforeDelta);
            return result;
        }

        @Override
        public void sendSystemMessage(Component component, boolean actionBar) {
            (actionBar ? this.actionBar : this.chat).add(component);
            super.sendSystemMessage(component, actionBar);
        }
    }

    /**
     * Test zombie that preserves the production velocity packet set before or
     * after damage (vanilla hurtServer knocks entities back on its own).
     */
    private static final class TestZombie extends Zombie {
        TestZombie(ServerLevel level) {
            super(level);
        }

        @Override
        public boolean hurtServer(ServerLevel level, net.minecraft.world.damagesource.DamageSource source,
                                  float amount) {
            Vec3 beforeDelta = getDeltaMovement();
            boolean result = super.hurtServer(level, source, amount);
            setDeltaMovement(beforeDelta);
            return result;
        }
    }
}
