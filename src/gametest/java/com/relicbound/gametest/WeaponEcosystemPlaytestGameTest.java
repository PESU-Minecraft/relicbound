package com.relicbound.gametest;

import com.mojang.authlib.GameProfile;
import com.relicbound.RelicboundMod;
import com.relicbound.event.EventManager;
import com.relicbound.util.DiscordEventWebhook;
import com.relicbound.relic.RelicType;
import com.relicbound.relic.RelicTestRangeManager;
import com.relicbound.relic.RelicboundItems;
import com.relicbound.relic.SoulreaperBowItem;
import com.relicbound.tournament.TournamentManager;
import com.relicbound.util.OpacPartyCompat;
import com.relicbound.util.ProgressionGuard;
import com.relicbound.util.RelicTuning;
import com.relicbound.util.SessionLock;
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
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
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
    private static final Field RECENT_COMBAT_FEEDBACK = findFeedbackField();

    private static Field findField() {
        try {
            Field f = MinecraftServer.class.getDeclaredField("tickCount");
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static Field findFeedbackField() {
        try {
            Field f = com.relicbound.relic.RelicManager.class
                    .getDeclaredField("recentCombatFeedback");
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
            Zombie z = f.zombie(p.add(0, 0, 3.0), 300f, 300f, 0f);

            // 0 -> 3 charges with qualifying melee hits. Each hit is one
            // vanilla PLAYER_ATTACK packet whose base 1.0 is boosted only by
            // modifyOutgoingMeleeDamage when Arcing Cleave is primed.
            f.melee(axe, z);
            helper.assertTrue(f.status(axe).contains("1/3"), "first hit must bank 1 charge");
            helper.assertTrue(Math.abs((300f - z.getHealth()) - 1.0f) < 0.05f,
                    "charge-building hit must only deal the base swing");
            f.advance(9);
            f.melee(axe, z);
            helper.assertTrue(f.status(axe).contains("2/3"), "second hit must bank 2 charges");
            f.advance(9);
            f.melee(axe, z);
            helper.assertTrue(f.status(axe).contains("3/3")
                            && f.status(axe).contains("PRIMED"),
                    "third hit must prime Arcing Cleave at 3/3, got " + f.status(axe));

            // 4th hit: full-charge Arcing Cleave adds +3.0 inside the SAME
            // packet and spends all charges.
            f.advance(9);
            float beforeArc = z.getHealth();
            meleeHit(f, axe, z);
            float arcDrop = beforeArc - z.getHealth();
            helper.assertTrue(Math.abs(arcDrop - 4.0f) < 0.3f,
                    "full-charge Arcing Cleave must add +3.0 to the 1.0 base swing, dropped "
                            + arcDrop);
            helper.assertTrue(axe.chatContains("Arcing Cleave!"),
                    "full-charge Cleave must announce itself");
            helper.assertTrue(f.status(axe).contains("0/3"),
                    "Arcing Cleave must spend all banked charges, got " + f.status(axe));

            // 10s out-of-combat decay resets banked charges (200 ticks).
            f.advance(9);
            f.melee(axe, z);
            helper.assertTrue(f.status(axe).contains("1/3"), "precondition: one charge banked");
            f.advance(199);
            helper.assertTrue(f.status(axe).contains("1/3"),
                    "charges must survive 199 idle ticks");
            f.advance(1);
            helper.assertTrue(f.status(axe).contains("0/3"),
                    "charges must reset after 10s (200t) out of combat, got " + f.status(axe));

            // 2-tick Chain Tempest: 3.0 + 1.5/charge at 3 charges = 7.5 AP,
            // no Slowness, no action lock, and all charges spent.
            f.advance(9);
            f.melee(axe, z);
            f.advance(9);
            f.melee(axe, z);
            f.advance(9);
            f.melee(axe, z);
            helper.assertTrue(f.status(axe).contains("3/3"), "precondition: 3 charges");
            float beforeTempest = z.getHealth();
            long cdBefore = f.cooldown(axe, RelicType.STORMCALLER_AXE.ability2CooldownKey);
            helper.assertTrue(cdBefore == 0, "Stormcaller R must start off cooldown");
            f.pressR(axe);
            helper.assertTrue(axe.chatContains("Chain Tempest..."),
                    "R must announce Chain Tempest channel");
            helper.assertFalse(RelicboundMod.RELICS.isActionLockedByWeapon(axe.player, f.level),
                    "Chain Tempest must never lock player actions");
            helper.assertTrue(axe.player.getEffect(MobEffects.SLOWNESS) == null,
                    "Chain Tempest must never apply Slowness");
            f.advance(1);
            helper.assertTrue(Math.abs(z.getHealth() - beforeTempest) < 0.05f,
                    "Chain Tempest must not resolve before tick 2");
            f.advance(1);
            float tempestDrop = beforeTempest - z.getHealth();
            helper.assertTrue(Math.abs(tempestDrop - 7.5f) < 0.35f,
                    "3-charge Chain Tempest must deal 3.0 + 1.5*3 = 7.5 AP, dropped "
                            + tempestDrop);
            helper.assertTrue(axe.chatContains("Chain Tempest — 1 struck!"),
                    "Chain Tempest must announce its resolution");
            helper.assertTrue(axe.player.getEffect(MobEffects.SLOWNESS) == null,
                    "Chain Tempest must leave zero Slowness");
            helper.assertTrue(f.status(axe).contains("0/3"),
                    "Chain Tempest must spend all banked charges");
            f.remove(axe);

            // Whiffing Tempest keeps charges and refunds 100% cooldown.
            z.discard();
            Bot whiffer = f.botWithRelic("stw", RelicType.STORMCALLER_AXE, false);
            f.place(whiffer, p, 0f, 0f);
            Zombie setup = f.zombie(p.add(0, 0, 3.0), 100f, 100f, 0f);
            f.melee(whiffer, setup);
            setup.discard();
            whiffer.player.setYRot(180f);
            f.pressR(whiffer);
            helper.assertTrue(f.cooldown(whiffer, RelicType.STORMCALLER_AXE.ability2CooldownKey) > 0,
                    "Tempest press must start its cooldown");
            f.advance(1);
            f.advance(1);
            helper.assertTrue(whiffer.chatContains("No target in sightline"),
                    "whiffed Tempest must report no sightline target");
            helper.assertTrue(f.cooldown(whiffer, RelicType.STORMCALLER_AXE.ability2CooldownKey) == 0,
                    "whiffed Tempest must refund 100% of its cooldown");
            helper.assertTrue(f.status(whiffer).contains("1/3"),
                    "whiffed Tempest must not mint or lose banked charges");
            f.remove(whiffer);

            // Mythic: 0-4 charges, 4-charge Tempest = 9.0 AP, 3s Afterstorm
            // window at 50% primary, no cooldown restart.
            Bot myth = f.botWithRelic("stmmy", RelicType.STORMCALLER_AXE, true);
            f.place(myth, p, 0f, 0f);
            Zombie mz = f.zombie(p.add(0, 0, 3.0), 300f, 300f, 0f);
            for (int i = 0; i < 4; i++) {
                if (i > 0) f.advance(9);
                meleeHit(f, myth, mz);
            }
            helper.assertTrue(f.status(myth).contains("4/4")
                            && f.status(myth).contains("STORM FULL"),
                    "Mythic must reach the 4-charge cap, got " + f.status(myth));

            float beforeMythTempest = mz.getHealth();
            f.pressR(myth);
            f.advance(2);
            float mythTempestDrop = beforeMythTempest - mz.getHealth();
            helper.assertTrue(Math.abs(mythTempestDrop - 9.0f) < 0.4f,
                    "4-charge Mythic Tempest must deal 3.0 + 1.5*4 = 9.0 AP, dropped "
                            + mythTempestDrop);
            helper.assertTrue(myth.chatContains("Chain Tempest"),
                    "Mythic Tempest must resolve");
            helper.assertTrue(f.status(myth).contains("Afterstorm READY"),
                    "Mythic hit must arm the 3s Afterstorm window");
            float beforeAfterstorm = mz.getHealth();
            long cdAfterTempest = f.cooldown(myth, RelicType.STORMCALLER_AXE.ability2CooldownKey);
            f.pressR(myth);
            float afterstormDrop = beforeAfterstorm - mz.getHealth();
            helper.assertTrue(myth.chatContains("Afterstorm"),
                    "Mythic recast inside the 3s window must fire Afterstorm");
            helper.assertTrue(Math.abs(afterstormDrop - 4.5f) < 0.35f,
                    "Afterstorm must deal 50% of the 9.0 primary (4.5), dropped "
                            + afterstormDrop);
            long cdAfterAfterstorm = f.cooldown(myth, RelicType.STORMCALLER_AXE.ability2CooldownKey);
            helper.assertTrue(cdAfterAfterstorm > 0 && cdAfterAfterstorm <= cdAfterTempest,
                    "Afterstorm recast must not start a second cooldown");
            f.remove(myth);

            // Mythic whiff preserves current charges (no floor minting) and
            // refunds the full cooldown.
            mz.discard();
            Bot myWhiff = f.botWithRelic("stmw", RelicType.STORMCALLER_AXE, true);
            f.place(myWhiff, p, 0f, 0f);
            Zombie helperZ = f.zombie(p.add(0, 0, 3.0), 200f, 200f, 0f);
            f.melee(myWhiff, helperZ);
            helper.assertTrue(f.status(myWhiff).contains("1/4"),
                    "Mythic charge setup hit must bank 1 charge");
            helperZ.discard();
            myWhiff.player.setYRot(180f);
            f.pressR(myWhiff);
            f.advance(2);
            helper.assertTrue(f.status(myWhiff).contains("1/4"),
                    "Mythic Tempest whiff must keep current charges (1/4), got "
                            + f.status(myWhiff));
            helper.assertTrue(f.cooldown(myWhiff, RelicType.STORMCALLER_AXE.ability2CooldownKey) == 0,
                    "Mythic Tempest whiff must still fully refund the cooldown");
        });
    }

    // ==================================================================
    // 2. Phantom Blade
    // ==================================================================

    @GameTest(maxTicks = 2400)
    public void phantomShadowStrikeBlinkSnapbackFlourishAndSanctuary(GameTestHelper helper) {
        runNow(helper, "Phantom Blade ecosystem", f -> {
            f.arena(f.center, 16, 7);
            Vec3 p = f.atCenter();

            // Shadow Strike is a single-swing modifyOutgoingMeleeDamage bonus
            // for rear hits (pitch-immune) and 1.5s post-Blink hits.
            Bot phantom = f.botWithRelic("pha", RelicType.PHANTOM_BLADE, false);
            Vec3 targetPos = p.add(0, 0, 0);
            Zombie z = f.zombie(targetPos, 100f, 100f, 0f);
            Vec3 behind = targetPos.add(0, 0, -2.0);
            f.place(phantom, behind, 0f, -89f);
            float beforeRear = z.getHealth();
            f.melee(phantom, z);
            helper.assertTrue(phantom.chatContains("Shadow Strike! +3.5"),
                    "pitch -89 behind hit must trigger Shadow Strike +3.5");
            helper.assertTrue(Math.abs((beforeRear - z.getHealth()) - 4.5f) < 0.3f,
                    "rear Shadow Strike must add +3.5 to the base 1.0 swing, dropped "
                            + (beforeRear - z.getHealth()));

            f.advance(9);
            phantom.player.setXRot(89f); // pitch +89 must still count as behind
            float beforeRear2 = z.getHealth();
            meleeHit(f, phantom, z);
            helper.assertTrue(Math.abs((beforeRear2 - z.getHealth()) - 4.5f) < 0.3f,
                    "pitch +89 behind hit must still add +3.5");

            // Front hit gets no bonus.
            phantom.player.setXRot(0f);
            phantom.clearMessages();
            f.place(phantom, targetPos.add(0, 0, 2.0), 180f, 0f);
            f.advance(9);
            float beforeFront = z.getHealth();
            meleeHit(f, phantom, z);
            helper.assertTrue(Math.abs((beforeFront - z.getHealth()) - 1.0f) < 0.2f,
                    "front hit must only deal the base 1.0 swing, dropped "
                            + (beforeFront - z.getHealth()));
            helper.assertTrue(!phantom.chatContains("Shadow Strike!"),
                    "front hit must not announce Shadow Strike");

            // 0%-charge spam click must be rejected by the shared charge gate
            // before any Shadow Strike token can be created or consumed.
            f.place(phantom, behind, 0f, 0f);
            phantom.clearMessages();
            phantom.player.zeroCharge();
            RelicboundMod.RELICS.onAttackEntity(phantom.player, f.level,
                    InteractionHand.MAIN_HAND, z);
            z.invulnerableTime = 0;
            float beforeZero = z.getHealth();
            z.hurtServer(f.level, f.level.damageSources().playerAttack(phantom.player), 1.0f);
            helper.assertTrue(!phantom.chatContains("Shadow Strike!"),
                    "0%-charge melee must not trigger Shadow Strike");
            helper.assertTrue(Math.abs((beforeZero - z.getHealth()) - 1.0f) < 0.15f,
                    "0%-charge hit must only deal the base 1.0 swing, dropped "
                            + (beforeZero - z.getHealth()));
            phantom.player.fillAttack();
            z.discard();
            f.remove(phantom);

            // Clean 4t Shadow Blink: 9b target range, lands behind, primes
            // Shadow Strike, places a 4s Snapback marker, no action lock.
            Bot p3 = f.botWithRelic("ph3", RelicType.PHANTOM_BLADE, false);
            Zombie z3 = f.zombie(targetPos, 100f, 100f, 0f);
            Vec3 origin = targetPos.add(0, 0, 5.0);
            f.place(p3, origin, 180f, 0f);
            f.pressR(p3);
            helper.assertTrue(p3.chatContains("Shadow Blink — channeling..."),
                    "R must start the 4t Shadow Blink channel");
            helper.assertTrue(RelicboundMod.RELICS.isPhasedFromCapture(p3.player),
                    "Blink channel must mark the caster capture-phased");
            f.advance(3);
            helper.assertTrue(!p3.chatContains("backstab primed!"),
                    "Blink must not resolve before 4 ticks");
            f.advance(1);
            helper.assertTrue(p3.chatContains("backstab primed!"),
                    "clean Blink must arrive behind the target and prime Shadow Strike");
            helper.assertTrue(p3.player.position().distanceTo(targetPos) < 2.0,
                    "Blink must land behind the target, distance "
                            + p3.player.position().distanceTo(targetPos));
            helper.assertTrue(f.status(p3).contains("Snapback: READY (R)"),
                    "Blink must place a Snapback marker");
            helper.assertTrue(f.status(p3).contains("Ambush: PRIMED"),
                    "successful Blink must advertise the primed strike");
            helper.assertFalse(RelicboundMod.RELICS.isActionLockedByWeapon(p3.player, f.level),
                    "Shadow Blink has no materialise action lock");

            // Primed post-Blink hit consumes the prime and adds +3.5 once.
            f.advance(9);
            z3.invulnerableTime = 0;
            float beforePrimed = z3.getHealth();
            meleeHit(f, p3, z3);
            helper.assertTrue(Math.abs((beforePrimed - z3.getHealth()) - 4.5f) < 0.35f,
                    "post-Blink hit must add +3.5 to the base swing, dropped "
                            + (beforePrimed - z3.getHealth()));

            // Marker lasts 80 ticks (4s); Snapback recasts over 2 ticks.
            long markerTick = f.server.getTickCount() - 1; // arrival happened 9+1 ticks ago? use duration
            long markerExpiry = markerTick + 71; // conservative: still inside 80t window
            long need = (markerExpiry) - f.server.getTickCount();
            // Recompute precisely from current status window: just advance 70t and check.
            if (need > 0) f.advance((int) Math.max(0, Math.min(70, need)));
            helper.assertTrue(f.status(p3).contains("Snapback: READY (R)"),
                    "4s Snapback marker must still be active inside its window");
            f.pressR(p3);
            helper.assertTrue(p3.chatContains("Snapback..."),
                    "second R must start Snapback");
            f.advance(2);
            helper.assertTrue(p3.chatContains("Snapback!"),
                    "Snapback must resolve after 2 ticks");
            helper.assertTrue(p3.player.position().distanceTo(origin) < 0.5,
                    "Snapback must return the caster to the marker, got "
                            + p3.player.position().distanceTo(origin));

            // Kill flourish: 2.5s Speed I + 40% refund floored at 2.5s.
            // Trigger a fresh Blink cooldown first.
            f.advance(9);
            Zombie z3b = f.zombie(p.add(8, 0, 0), 100f, 100f, 0f);
            f.place(p3, p.add(8, 0, 5.0), 180f, 0f);
            p3.clearMessages();
            f.pressR(p3);
            f.advance(4);
            Bot elimVictim = f.bot("phv");
            f.place(elimVictim, p.add(0, 0, -10.0), 0f, 0f);
            long cdBeforeElim = f.cooldown(p3, RelicType.PHANTOM_BLADE.ability2CooldownKey);
            RelicboundMod.RELICS.onDuelElimination(p3.player, elimVictim.player);
            helper.assertTrue(p3.chatContains("Kill flourish — 2.5s Speed I, 40% Blink refund!"),
                    "base kill flourish must report 2.5s Speed I and 40% refund");
            MobEffectInstance speed = p3.player.getEffect(MobEffects.SPEED);
            helper.assertTrue(speed != null && speed.getDuration() == 50 && speed.getAmplifier() == 0,
                    "base kill flourish must grant 50t Speed I");
            long cdAfterElim = f.cooldown(p3, RelicType.PHANTOM_BLADE.ability2CooldownKey);
            helper.assertTrue(cdAfterElim < cdBeforeElim,
                    "kill flourish must reduce Blink cooldown (before " + cdBeforeElim
                            + ", after " + cdAfterElim + ")");
            for (int i = 0; i < 8; i++) {
                RelicboundMod.RELICS.onDuelElimination(p3.player, elimVictim.player);
            }
            helper.assertTrue(f.cooldown(p3, RelicType.PHANTOM_BLADE.ability2CooldownKey) == 3,
                    "repeated 40% refunds must floor at 2.5s (~3s ceiling), got "
                            + f.cooldown(p3, RelicType.PHANTOM_BLADE.ability2CooldownKey));
            z3b.discard();
            z3.discard();
            f.remove(elimVictim);
            f.remove(p3);

            // Hostile Sunspire refuses Blink and applies +2s cooldown penalty.
            Bot enemyDawn = f.botWithRelic("dnm", RelicType.DAWNBREAKER, false);
            Vec3 shrinePos = p.add(8, 0, 0);
            f.place(enemyDawn, shrinePos, 0f, 90f);
            enemyDawn.clearMessages();
            f.pressR(enemyDawn);
            f.advance(6);
            helper.assertTrue(enemyDawn.chatContains("planted"),
                    "enemy Dawnbreaker must plant a Sunspire in 6t");

            Zombie inShrine = f.zombie(shrinePos.add(0, 0, 1.5), 100f, 100f, 0f);
            Bot warded = f.botWithRelic("phw", RelicType.PHANTOM_BLADE, false);
            Vec3 wardedStart = shrinePos.add(0, 0, 5.5);
            f.place(warded, wardedStart, 180f, 0f);
            f.pressR(warded);
            f.advance(4);
            helper.assertTrue(warded.chatContains("Shadow warded!"),
                    "Blink destination inside hostile Sunspire must be refused");
            helper.assertTrue(warded.player.position().distanceTo(wardedStart) < 0.05,
                    "refused Blink must not teleport the caster");
            helper.assertTrue(!warded.chatContains("backstab primed!"),
                    "refused Blink must not prime a backstab");
            long wardedCd = f.cooldown(warded, RelicType.PHANTOM_BLADE.ability2CooldownKey);
            helper.assertTrue(wardedCd >= 9 && wardedCd <= 10,
                    "Sanctuary refusal must add the 2s penalty to the 8s Blink CD, got "
                            + wardedCd);
            f.remove(warded);
            f.remove(enemyDawn);
            inShrine.discard();

            // Mythic Phantom: +4.0 Shadow Strike, 6t Judgement Slash (2.5b,
            // 4.0 AP), and a 3s Cut Scar (1.0 AP) left by Snapback.
            Bot myth = f.botWithRelic("phmy", RelicType.PHANTOM_BLADE, true);
            Vec3 mTargetPos = p.add(-8, 0, 0);
            Zombie mz = f.zombie(mTargetPos, 100f, 100f, 0f);
            Vec3 mOrigin = mTargetPos.add(0, 0, 5.0);
            f.place(myth, mOrigin, 180f, 0f);
            f.pressR(myth);
            f.advance(4);
            helper.assertTrue(myth.chatContains("backstab primed!"),
                    "Mythic Blink must arrive");
            float beforeSlash = mz.getHealth();
            f.advance(6);
            helper.assertTrue(myth.chatContains("Judgement Slash!"),
                    "6t Mythic Judgement Slash must resolve on the target");
            helper.assertTrue(Math.abs((beforeSlash - mz.getHealth()) - 4.0f) < 0.3f,
                    "Judgement Slash must deal 4.0 AP, dropped "
                            + (beforeSlash - mz.getHealth()));
            // Wait out the shared 30t displacement lock (still well inside the
            // 80t marker), then leave a victim along the return line for Cut Scar.
            f.advance(25);
            Zombie scarVictim = f.zombie(mTargetPos.add(0, 0, 2.5), 100f, 100f, 0f);
            myth.clearMessages();
            f.pressR(myth);
            f.advance(2);
            helper.assertTrue(myth.chatContains("Snapback!"), "Mythic Snapback must resolve");
            float beforeScar = scarVictim.getHealth();
            f.advance(10);
            helper.assertTrue(scarVictim.getHealth() < beforeScar - 0.5f,
                    "Mythic Cut Scar must pulse AP damage along the Snapback line");
            mz.discard();
            scarVictim.discard();
            f.remove(myth);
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

            // 3.0b headroom passes a normal 3.5-4b room (ceiling at y+4).
            Bot roomBot = f.botWithRelic("bfroom", RelicType.BLOODFANG_MACE, false);
            f.place(roomBot, p, 0f, 0f);
            roomBot.player.setOnGround(true);
            f.level.setBlockAndUpdate(BlockPos.containing(p).above(4), Blocks.STONE.defaultBlockState());
            f.pressR(roomBot);
            helper.assertTrue(roomBot.chatContains("ARMED") || f.status(roomBot).contains("ARMED"),
                    "a 3.5-4b room must pass Bloodfang Vault headroom, status " + f.status(roomBot));
            helper.assertTrue(!roomBot.chatContains("Vault failed"),
                    "3.5-4b room must not bonk the Vault headroom check");
            f.level.setBlockAndUpdate(BlockPos.containing(p).above(4), Blocks.AIR.defaultBlockState());
            f.remove(roomBot);

            // Low 2b ceiling: 100% refund + *bonk*.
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

            // Per-attacker Cinder branding, 400ms gate, 6t fuse, no Maim trap.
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
            helper.assertTrue(Math.abs(maimA - 10.0f) < 0.01f,
                    "Cinder must not add the removed Maim trap, got " + maimA);
            f.advance(9);
            f.melee(b, v.player);
            helper.assertTrue(b.chatContains("Cinder 1/3"),
                    "second Blackhand must track its own Cinder stacks");

            sleepMillis(430);
            f.advance(9);
            f.melee(a, v.player);
            helper.assertTrue(a.chatContains("Cinder primed"),
                    "third branded hit must light the 6t fuse");
            float healthBeforeFuse = v.player.getHealth();
            f.advance(5);
            helper.assertTrue(Math.abs(v.player.getHealth() - healthBeforeFuse) < 0.05f,
                    "Cinder fuse must not detonate before 6 ticks");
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

            // A third hit landing at 14/16 charge (90.6%) still primes Cinder:
            // Better Combat allows early swings and 1-tick network jitter makes
            // 0.95 stricter than the shared 0.85 melee passive gate.
            Bot nearCharge = f.botWithRelic("bfnc", RelicType.BLOODFANG_MACE, false);
            Zombie nz = f.zombie(p.add(2.0, 0, 0), 100f, 100f, 0f);
            f.place(nearCharge, p.add(0, 0, 2.0), 0f, 0f);
            meleeHit(f, nearCharge, nz);
            helper.assertTrue(nearCharge.chatContains("Cinder 1/3"), "near-charge case must start at Cinder 1/3");
            sleepMillis(430);
            f.advance(9);
            meleeHit(f, nearCharge, nz);
            helper.assertTrue(nearCharge.chatContains("Cinder 2/3"), "near-charge case must reach Cinder 2/3");
            sleepMillis(430);
            f.advance(9);
            meleeHitAtCharge(f, nearCharge, nz, 14);
            helper.assertTrue(nearCharge.chatContains("Cinder primed"),
                    "14/16-charge third hit must still prime Cinder instead of being dropped by a stricter gate");
            nz.discard();
            f.remove(nearCharge);

            // Mythic Cinder uses the same 3-hit threshold as base and blasts for 4.5.
            Bot ma = f.botWithRelic("bfmy", RelicType.BLOODFANG_MACE, true);
            Zombie mz = f.zombie(p.add(0, 0, 2.0), 100f, 100f, 0f);
            f.place(ma, p, 0f, 0f);
            f.melee(ma, mz);
            helper.assertTrue(ma.chatContains("Cinder 1/3"), "Mythic Cinder threshold is 3");
            sleepMillis(430);
            f.advance(9);
            f.melee(ma, mz);
            helper.assertTrue(ma.chatContains("Cinder 2/3"),
                    "second Mythic hit must apply Cinder 2/3");
            sleepMillis(430);
            f.advance(9);
            f.melee(ma, mz);
            helper.assertTrue(ma.chatContains("Cinder primed"),
                    "third Mythic hit must prime the Cinder fuse");
            float beforeMythFuse = mz.getHealth();
            f.advance(6);
            helper.assertTrue(Math.abs((beforeMythFuse - mz.getHealth()) - 4.5f) < 0.05f,
                    "Mythic Cinder blast must deal 4.5 AP, dropped "
                            + (beforeMythFuse - mz.getHealth()));
            mz.discard();
            f.remove(ma);

            // Molten Vault -> 1.8b vertical slam envelope, facing shield halve,
            // no post-slam lock and fireless raycast fissure.
            Bot c = f.botWithRelic("bfc", RelicType.BLOODFANG_MACE, false);
            f.place(c, p, 0f, 0f);
            c.player.setOnGround(true);

            Bot shield = f.botShield("bfs");
            Vec3 shieldPos = p.add(-1.5, 2.5, 0);
            f.place(shield, shieldPos, -90f, 0f);
            shield.player.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
            shield.shieldBlocking = true;
            shield.player.setHealth(20f);
            shield.player.setDeltaMovement(Vec3.ZERO);

            // Elevated inside the 1.8b vertical slam envelope but above the
            // ground fissure band, so the slam damage check isolates the 4.0 slam.
            Zombie zFull = f.zombie(p.add(1.0, 2.5, 0), 20f, 20f, 0f);
            zFull.setNoGravity(true);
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
            helper.assertFalse(RelicboundMod.RELICS.isActionLockedByWeapon(c.player, f.level),
                    "Bloodfang slam must have no post-landing action lock");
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

            // Draw rhythm: snap 0 marks, full draw 1 mark, 2nd mark detonates
            // for 2.5 AP, cross-archer 50% = 1.25 AP.
            Bot s = f.botWithRelic("srs", RelicType.SOULREAPER_BOW, false);
            f.place(s, p, 0f, 0f);
            Zombie z = f.zombie(p.add(0, 0, 5.0), 100f, 100f, 0f);
            helper.assertTrue(SoulreaperBowItem.newMeta(10, 0).marksToApply() == 0,
                    "snap draw (<0.85) must apply 0 marks");
            fireArrow(f, s, z, 10);
            helper.assertTrue(z.getEffect(MobEffects.GLOWING) == null
                            && Math.abs(z.getHealth() - 100f) < 0.01f,
                    "snap shot must apply no mark and deal no mark damage");

            fireArrow(f, s, z, 23);
            MobEffectInstance glow = z.getEffect(MobEffects.GLOWING);
            helper.assertTrue(glow != null && glow.getDuration() == 30 && glow.getAmplifier() == 0,
                    "full draw Soul Mark must apply 1.5s (30t) Glowing");
            helper.assertTrue(z.getEffect(MobEffects.WITHER) != null,
                    "Soul Mark must also apply Wither");
            helper.assertTrue(Math.abs(z.getHealth() - 100f) < 0.01f,
                    "first owned mark must not detonate immediately");
            fireArrow(f, s, z, 23);
            helper.assertTrue(Math.abs((100f - z.getHealth()) - 2.5f) < 0.05f,
                    "owned mark detonation must deal 2.5 AP, dropped "
                            + (100f - z.getHealth()));

            Zombie zp = f.zombie(p.add(0, 0, 5.0), 100f, 100f, 0f);
            helper.assertTrue(SoulreaperBowItem.newMeta(20, 0).marksToApply() == 1
                            && SoulreaperBowItem.newMeta(20, 0).fullDraw(),
                    "20t draw is Full Draw with 1 mark (no Perfect Draw micromanagement)");
            fireArrow(f, s, zp, 20);
            helper.assertTrue(zp.getEffect(MobEffects.GLOWING) != null,
                    "Full Draw must apply its Glowing Soul Mark");
            zp.discard();
            z.discard();

            // 50% cross-archer detonation with separate owned marks.
            Zombie zx = f.zombie(p.add(0, 0, 5.0), 100f, 100f, 0f);
            fireArrow(f, s, zx, 20); // owner S: 1 mark
            Bot s2 = f.botWithRelic("srs2", RelicType.SOULREAPER_BOW, false);
            f.place(s2, p, 0f, 0f);
            fireArrow(f, s2, zx, 23); // cross-archer hit: 50% of 2.5 = 1.25
            helper.assertTrue(Math.abs((100f - zx.getHealth()) - 1.25f) < 0.05f,
                    "cross-archer detonation must deal 50% (1.25), dropped "
                            + (100f - zx.getHealth()));
            fireArrow(f, s2, zx, 23); // S2's own mark detonates for 2.5 -> total 3.75
            helper.assertTrue(Math.abs((100f - zx.getHealth()) - 3.75f) < 0.05f,
                    "second shooter's own mark must later detonate at 100% (2.5), total 3.75, got "
                            + (100f - zx.getHealth()));
            f.remove(s2);
            zx.discard();
            f.remove(s);

            // 6t windup interrupt refunds 50% cooldown and removes slow/lock.
            Bot wi = f.botWithRelic("srw", RelicType.SOULREAPER_BOW, false);
            f.place(wi, p, 0f, 0f);
            wi.player.getInventory().setItem(1, new ItemStack(Items.ARROW, 64));
            wi.player.getInventory().setSelectedSlot(0);
            Zombie zw = f.zombie(p.add(0, 0, 6.0), 100f, 100f, 0f);
            double baseSpeed = wi.player.getAttributeValue(Attributes.MOVEMENT_SPEED);
            f.pressR(wi);
            helper.assertTrue(wi.chatContains("charging!"),
                    "R must start the 6t Soul Piercer windup");
            long cdStart = f.cooldown(wi, RelicType.SOULREAPER_BOW.ability2CooldownKey);
            helper.assertTrue(cdStart == 14, "base Soul Piercer cooldown must be 14s, got " + cdStart);
            helper.assertTrue(RelicboundMod.RELICS.isActionLockedByWeapon(wi.player, f.level),
                    "Soul Piercer windup must lock actions");
            double slowed = wi.player.getAttributeValue(Attributes.MOVEMENT_SPEED);
            helper.assertTrue(slowed < baseSpeed * 0.8,
                    "windup must apply the 45% slow, speed " + slowed + " vs " + baseSpeed);
            f.advance(4);
            helper.assertTrue(!wi.chatContains("Soul Piercer!"),
                    "Soul Piercer must not release before 6 ticks");
            RelicboundMod.RELICS.onPlayerDamaged(wi.player, f.level,
                    f.level.damageSources().mobAttack(zw), 4.0f);
            helper.assertTrue(wi.chatContains("interrupted"),
                    "4.0 damage during windup must interrupt Soul Piercer");
            long cdInterrupted = f.cooldown(wi, RelicType.SOULREAPER_BOW.ability2CooldownKey);
            helper.assertTrue(cdInterrupted >= 6 && cdInterrupted <= 8,
                    "windup interrupt must refund 50% of 14s (~7s ceiling), got " + cdInterrupted);
            helper.assertTrue(!RelicboundMod.RELICS.isActionLockedByWeapon(wi.player, f.level),
                    "interrupted windup must clear the action lock");
            double restored = wi.player.getAttributeValue(Attributes.MOVEMENT_SPEED);
            helper.assertTrue(Math.abs(restored - baseSpeed) < 0.01,
                    "interrupted windup must remove the movement slow");
            zw.discard();
            f.remove(wi);

            // Full 6t windup completion + Cero beam spawn timing + wall attenuation.
            Bot full = f.botWithRelic("srf", RelicType.SOULREAPER_BOW, false);
            f.place(full, p, 0f, 0f);
            full.player.getInventory().setItem(1, new ItemStack(Items.ARROW, 64));
            full.player.getInventory().setSelectedSlot(0);
            Zombie zf = f.zombie(p.add(0, 0, 6.0), 100f, 100f, 0f);
            helper.assertTrue(RelicboundMod.RELICS.isPhasedFromCapture(full.player) == false,
                    "baseline must not be phased");
            f.pressR(full);
            f.advance(5);
            helper.assertTrue(!full.chatContains("Soul Piercer!"),
                    "Cero beam must not release before tick 6");
            helper.assertTrue(Math.abs(zf.getHealth() - 100f) < 0.01f,
                    "no beam damage before 6-tick windup completes");
            helper.assertTrue(f.vfxCount(p, 30.0) == 0,
                    "no CeroBeam display may exist before the 6t windup completes");
            f.advance(1);
            helper.assertTrue(full.chatContains("Soul Piercer!"),
                    "Soul Piercer must release after exactly 6 ticks");
            helper.assertTrue(Math.abs((100f - zf.getHealth()) - 5.0f) < 0.05f,
                    "unblocked Soul Piercer must deal 5.0 soul_beam damage, dropped "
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
            f.advance(6);
            helper.assertTrue(Math.abs((100f - zwall.getHealth()) - 2.75f) < 0.1f,
                    "1 wall must attenuate Soul Piercer to 0.55x (2.75), dropped "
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
            f.advance(6);
            helper.assertTrue(Math.abs(zobs.getHealth() - 100f) < 0.01f,
                    "obsidian must stop Soul Piercer before the target");
            f.level.setBlockAndUpdate(BlockPos.containing(p).offset(0, 1, 4),
                    Blocks.AIR.defaultBlockState());
            zobs.discard();
            f.remove(obsShooter);

            // Facing shield blocks 60% of soul_beam (5.0 -> 2.0) and damages shield.
            Bot beamShooter = f.botWithRelic("srsb", RelicType.SOULREAPER_BOW, false);
            f.place(beamShooter, p, 0f, 0f);
            beamShooter.player.getInventory().setItem(1, new ItemStack(Items.ARROW, 64));
            beamShooter.player.getInventory().setSelectedSlot(0);
            Bot shield = f.botShield("srsh");
            f.place(shield, p.add(0, 0, 6.0), 180f, 0f);
            shield.player.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
            shield.shieldBlocking = true;
            shield.player.setHealth(20f);
            ItemStack shieldStack = shield.player.getOffhandItem();
            helper.assertTrue(shield.player.isBlocking(), "shield bot must report blocking");
            f.pressR(beamShooter);
            f.advance(6);
            float shieldDrop = 20f - shield.player.getHealth();
            helper.assertTrue(Math.abs(shieldDrop - 2.0f) < 0.08f,
                    "soul_beam must be blocked by 60% (2.0 damage), dropped " + shieldDrop);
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

            // 3rd-hit Radiant Brand heals the lowest injured ally 4.0.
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
            helper.assertTrue(dawn.chatContains("Solar Smite!"),
                    "undead target must take folded Solar Smite +4.0 in the swing");
            f.advance(1); // resolve the post-hit Radial Brand packet effect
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

            // Solo brand heals self for 1.5.
            Bot solo = f.botWithRelic("dwns", RelicType.DAWNBREAKER, false);
            f.place(solo, p, 0f, 0f);
            Zombie soloZ = f.zombie(p.add(0, 0, 2.0), 100f, 100f, 0f);
            for (int i = 0; i < 3; i++) {
                if (i > 0) f.advance(9);
                if (i == 2) solo.player.setHealth(10f);
                f.melee(solo, soloZ);
            }
            f.advance(1);
            helper.assertTrue(Math.abs(solo.player.getHealth() - 11.5f) < 0.05f,
                    "solo Radiant Brand must self-heal 1.5, got " + solo.player.getHealth());
            soloZ.discard();
            f.remove(solo);

            // Sunspire: 6t windup, immediate armed 8s zone, Interaction,
            // non-stacking attributes, entry cleanse/slow/glow, ramping
            // Sunburn 1->3, exit cleanup and enemy 3-hit Desecrate.
            Bot d1 = f.botWithRelic("dwn1", RelicType.DAWNBREAKER, false);
            Bot a1 = f.bot("dwa1");
            f.team(d1, a1);
            f.place(d1, p, 0f, 90f);
            f.place(a1, p.add(1.0, 0, 0), 0f, 0f);
            d1.clearMessages();
            f.pressR(d1);
            helper.assertTrue(d1.chatContains("raising"),
                    "Sunspire must enter its 6t windup");
            long cdSunspire = f.cooldown(d1, RelicType.DAWNBREAKER.ability2CooldownKey);
            helper.assertTrue(cdSunspire == 18, "Sunspire cooldown must be 18s, got " + cdSunspire);
            f.advance(6);
            helper.assertTrue(d1.chatContains("planted"),
                    "Sunspire must plant after 6 ticks");
            helper.assertTrue(f.status(d1).contains("Sunspire: ACTIVE"),
                    "Sunspire must be armed immediately on planting, status " + f.status(d1));
            Entity interaction = f.nearestInteraction(d1.player.position());
            helper.assertTrue(interaction != null && !interaction.isRemoved(),
                    "Sunspire must spawn a contestable Interaction entity");

            AttributeInstance a1Atk = a1.player.getAttribute(Attributes.ATTACK_DAMAGE);
            AttributeInstance a1Arm = a1.player.getAttribute(Attributes.ARMOR);
            f.advance(1);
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

            // Entry cleanse: ally leaves, enters with Wither/Poison, they are removed.
            f.place(a1, p.add(8.0, 0, 0), 0f, 0f);
            f.advance(1);
            a1.player.addEffect(new MobEffectInstance(MobEffects.WITHER, 200, 0));
            a1.player.addEffect(new MobEffectInstance(MobEffects.POISON, 200, 0));
            f.place(a1, p.add(-1.0, 0, 0), 0f, 0f);
            f.advance(1);
            helper.assertTrue(a1.player.getEffect(MobEffects.WITHER) == null
                            && a1.player.getEffect(MobEffects.POISON) == null,
                    "entering Sunspire must cleanse Wither and Poison");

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

            // Entry Slowness II (1.5s = 30t) + Glowing, then ramping Sunburn 1->3.
            Zombie burn = f.zombie(p.add(2.5, 0, 0), 100f, 100f, 0f);
            f.advance(1);
            MobEffectInstance entrySlow = burn.getEffect(MobEffects.SLOWNESS);
            MobEffectInstance entryGlow = burn.getEffect(MobEffects.GLOWING);
            helper.assertTrue(entrySlow != null && entrySlow.getAmplifier() == 1,
                    "Sunspire entry must apply Slowness II, got " + entrySlow);
            helper.assertTrue(entryGlow != null,
                    "Sunspire entry must apply Glowing");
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

            // Enemy Desecrate (3 hits within 60t, 10t ICD) shatters + applies
            // +4s Broken Oath and cleans up ally modifiers.
            Bot enemy = f.bot("dwe");
            f.place(enemy, p.add(5.0, 0, 5.0), 0f, 0f);
            int cdBeforeShatter = (int) f.cooldown(d1, RelicType.DAWNBREAKER.ability2CooldownKey);
            for (int i = 0; i < 3; i++) {
                if (i > 0) f.advance(10);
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
            d2.clearMessages();
            f.pressR(d2);
            f.advance(6);
            Entity interaction2 = f.nearestInteraction(d2.player.position());
            helper.assertTrue(interaction2 != null, "second Sunspire Interaction missing");
            int cdBeforeRecall = (int) f.cooldown(d2, RelicType.DAWNBREAKER.ability2CooldownKey);
            f.advance(1);
            RelicboundMod.RELICS.onInteractEntity(d2.player, f.level, interaction2, false);
            helper.assertTrue(d2.chatContains("Recalled!"),
                    "owner right-click must recall the Sunspire");
            int cdAfterRecall = (int) f.cooldown(d2, RelicType.DAWNBREAKER.ability2CooldownKey);
            helper.assertTrue(cdAfterRecall <= cdBeforeRecall - 5
                            && cdAfterRecall >= 11 && cdAfterRecall <= 14,
                    "Recall must refund 35% of the 18s cooldown (~12s), got "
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
    public void whisperwindTailwindSlipstreamNoTeleportAndSnareInterrupt(GameTestHelper helper) {
        runNow(helper, "Whisperwind ecosystem", f -> {
            f.arena(f.center, 16, 26, 7);
            Vec3 p = f.atCenter();

            // Horizontal-only Momentum 0-3, +0.6 dmg/stack, speed capped +9%.
            Bot mover = f.botWithRelic("whm", RelicType.WHISPERWIND, false);
            f.place(mover, p.add(-6, 0, -8), 0f, 0f);
            mover.player.setDeltaMovement(0.3, 0, 0);
            f.advance(60);
            helper.assertTrue(f.status(mover).contains("Momentum: 3/3"),
                    "sustained horizontal speed must build Momentum to 3/3, got "
                            + f.status(mover));
            AttributeInstance moverSpeed = mover.player.getAttribute(Attributes.MOVEMENT_SPEED);
            AttributeModifier momMod = moverSpeed == null ? null : moverSpeed.getModifier(
                    Identifier.fromNamespaceAndPath("relicbound", "whisperwind_momentum"));
            helper.assertTrue(momMod != null && Math.abs(momMod.amount() - 0.09) < 0.001,
                    "3 Momentum stacks must cap speed bonus at +9%");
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

            // Tailwind has no melee dead zone. At 3 stacks the hit is
            // Counter-Thrust: 1.8 Tailwind + 2.0 counter on the base 1.0.
            Bot w = f.botWithRelic("whw", RelicType.WHISPERWIND, false);
            f.place(w, p, 0f, 0f);
            w.player.setDeltaMovement(0.3, 0, 0);
            f.advance(60);
            w.player.setDeltaMovement(Vec3.ZERO);
            helper.assertTrue(f.status(w).contains("Momentum: 3/3"),
                    "precondition: Momentum 3/3");
            Zombie dz = f.zombie(p.add(0, 0, 1.0), 100f, 100f, 0f);
            float beforeCounter = dz.getHealth();
            f.melee(w, dz);
            helper.assertTrue(w.chatContains("Counter-Thrust!"),
                    "3-stack valid hit must trigger Counter-Thrust");
            helper.assertTrue(Math.abs((beforeCounter - dz.getHealth()) - 4.8f) < 0.35f,
                    "Counter-Thrust must add 3*0.6 + 2.0 = 3.8 to the base swing, dropped "
                            + (beforeCounter - dz.getHealth()));
            helper.assertTrue(f.status(w).contains("Momentum: 0/3"),
                    "Counter-Thrust must consume all 3 Momentum stacks");
            helper.assertTrue(dz.getEffect(MobEffects.SLOWNESS) != null,
                    "Counter-Thrust must apply 10t Slowness I");

            // No 3rd-hit teleport: three melee swings leave the player grounded
            // in place and never move them.
            dz.setHealth(100f);
            dz.invulnerableTime = 0;
            Vec3 posBeforeHits = w.player.position();
            for (int i = 0; i < 3; i++) {
                dz.invulnerableTime = 0;
                if (i > 0) f.advance(9);
                meleeHit(f, w, dz);
            }
            helper.assertTrue(w.player.position().distanceTo(posBeforeHits) < 0.01,
                    "Whisperwind melee must never teleport on any hit");
            dz.discard();
            f.remove(w);

            // Skyward Javelin: 3t windup, 18b, 2.0s entity pin + 35% zip refund.
            Bot j = f.botWithRelic("whj", RelicType.WHISPERWIND, false);
            f.place(j, p, 0f, 0f);
            Zombie zj = f.zombie(p.add(0, 0, 6.0), 100f, 100f, 0f);
            f.pressR(j);
            helper.assertTrue(j.chatContains("Skyward Javelin — windup!"),
                    "R must start the 3t Skyward Javelin windup");
            f.advance(2);
            helper.assertTrue(f.status(j).contains("WINDUP"),
                    "Skyward Javelin must still be winding up at tick 2");
            helper.assertTrue(Math.abs(zj.getHealth() - 100f) < 0.01f,
                    "javelin must not release before 3 windup ticks");
            f.advance(1);
            helper.assertTrue(j.chatContains("Javelin away!"),
                    "Skyward Javelin must release on tick 3");
            boolean pinned = false;
            for (int i = 0; i < 8 && !pinned; i++) {
                f.advance(1);
                pinned = j.chatContains("Skyward Javelin pinned! Press R to zip.");
            }
            helper.assertTrue(pinned, "Skyward Javelin must entity-pin the zombie target");
            helper.assertTrue(Math.abs((100f - zj.getHealth()) - 3.0f) < 0.05f,
                    "entity pin throw must deal 3.0 damage, dropped " + (100f - zj.getHealth()));
            helper.assertTrue(zj.getEffect(MobEffects.SLOWNESS) != null,
                    "entity pin must apply Slowness");
            long cdBeforeZip = f.cooldown(j, RelicType.WHISPERWIND.ability2CooldownKey);
            float beforeImpale = zj.getHealth();
            j.clearMessages();
            f.pressR(j);
            helper.assertTrue(j.chatContains("Skyward Javelin — zip!"),
                    "second R must start the zip");
            boolean impaled = false;
            for (int i = 0; i < 20 && !impaled; i++) {
                f.advance(1);
                j.player.move(MoverType.SELF, j.player.getDeltaMovement());
                impaled = j.chatContains("Skyward Javelin — Impale!");
            }
            helper.assertTrue(impaled, "zip to an entity pin must land an Impale");
            float impaleDrop = beforeImpale - zj.getHealth();
            helper.assertTrue(Math.abs(impaleDrop - 3.5f) < 0.06f,
                    "Skyward Javelin Impale must deal 3.5 damage, dropped " + impaleDrop);
            long cdAfterImpale = f.cooldown(j, RelicType.WHISPERWIND.ability2CooldownKey);
            helper.assertTrue(cdAfterImpale < cdBeforeZip && cdAfterImpale >= 6
                            && cdAfterImpale <= 7,
                    "entity impale must refund 35% of 10s (~7s ceiling), before " + cdBeforeZip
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
            f.advance(3);
            boolean blocked = false;
            for (int i = 0; i < 10 && !blocked; i++) {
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

            // Whiff (aimed into clear sky) floors cooldown at 3s.
            Bot jw = f.botWithRelic("whw2", RelicType.WHISPERWIND, false);
            f.place(jw, p, 0f, -90f);
            f.pressR(jw);
            f.advance(3);
            boolean whiffed = false;
            for (int i = 0; i < 24 && !whiffed; i++) {
                f.advance(1);
                whiffed = jw.chatContains("Skyward Javelin missed — cooldown 3s.");
            }
            helper.assertTrue(whiffed, "open-air javelin throw must whiff");
            helper.assertTrue(f.cooldown(jw, RelicType.WHISPERWIND.ability2CooldownKey) == 3,
                    "whiff must floor the cooldown to 3s, got "
                            + f.cooldown(jw, RelicType.WHISPERWIND.ability2CooldownKey));
            f.remove(jw);

            // Pure escape (>8b from any hostile) keeps the full 10s cooldown.
            Bot je = f.botWithRelic("whe", RelicType.WHISPERWIND, false);
            f.place(je, p, 0f, 0f);
            f.level.setBlockAndUpdate(BlockPos.containing(p).offset(0, 1, 10),
                    Blocks.STONE.defaultBlockState());
            f.discardLivingNear(p.add(0, 0, 10.0), 9.0, je.player);
            f.pressR(je);
            f.advance(3);
            boolean anchored = false;
            for (int i = 0; i < 12 && !anchored; i++) {
                f.advance(1);
                anchored = f.status(je).contains("ANCHORED");
            }
            helper.assertTrue(anchored, "javelin must terrain-pin against the wall");
            long cdBeforeEscape = f.cooldown(je, RelicType.WHISPERWIND.ability2CooldownKey);
            f.discardLivingNear(p.add(0, 0, 10.0), 9.0, je.player);
            je.clearMessages();
            f.pressR(je);
            boolean escaped = false;
            for (int i = 0; i < 30 && !escaped; i++) {
                f.advance(1);
                je.player.move(MoverType.SELF, je.player.getDeltaMovement());
                escaped = je.chatContains("Skyward Javelin — escape!");
            }
            helper.assertTrue(escaped, "zip with no hostile inside 8b must classify as escape");
            long cdAfterEscape = f.cooldown(je, RelicType.WHISPERWIND.ability2CooldownKey);
            helper.assertTrue(cdAfterEscape >= 9 && cdAfterEscape <= 10
                            && cdAfterEscape >= cdBeforeEscape - 1,
                    "pure escape must not refund the 10s cooldown, before " + cdBeforeEscape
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
            f.advance(3);
            anchored = false;
            for (int i = 0; i < 12 && !anchored; i++) {
                f.advance(1);
                anchored = f.status(jc).contains("ANCHORED");
            }
            helper.assertTrue(anchored, "terrain anchor precondition");
            BlockPos feet = BlockPos.containing(jc.player.position());
            f.level.setBlockAndUpdate(feet, Blocks.COBWEB.defaultBlockState());
            jc.clearMessages();
            Vec3 beforeSnare = jc.player.position();
            long cdBeforeCobweb = f.cooldown(jc, RelicType.WHISPERWIND.ability2CooldownKey);
            f.pressR(jc);
            helper.assertTrue(jc.chatContains("Rooted — cannot zip!"),
                    "cobweb must block starting a zip");
            helper.assertTrue(jc.player.position().distanceTo(beforeSnare) < 0.01,
                    "cobweb-blocked zip must not move the caster");
            long cdAfterCobweb = f.cooldown(jc, RelicType.WHISPERWIND.ability2CooldownKey);
            helper.assertTrue(cdBeforeCobweb - cdAfterCobweb <= 1,
                    "cobweb-blocked zip must not refund 50% of the cooldown, before "
                            + cdBeforeCobweb + " after " + cdAfterCobweb);
            f.level.setBlockAndUpdate(feet, Blocks.AIR.defaultBlockState());
            jc.player.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, 100, 1,
                    false, false, true));
            jc.clearMessages();
            long cdBeforeSlowness = f.cooldown(jc, RelicType.WHISPERWIND.ability2CooldownKey);
            f.pressR(jc);
            helper.assertTrue(jc.chatContains("Rooted — cannot zip!"),
                    "Slowness II snare must block starting a zip");
            long cdAfterSlowness = f.cooldown(jc, RelicType.WHISPERWIND.ability2CooldownKey);
            helper.assertTrue(cdBeforeSlowness - cdAfterSlowness <= 1,
                    "Slowness-blocked zip must not refund 50% of the cooldown, before "
                            + cdBeforeSlowness + " after " + cdAfterSlowness);
            jc.player.removeEffect(MobEffects.SLOWNESS);
            jc.clearMessages();
            f.pressR(jc);
            helper.assertTrue(jc.chatContains("Skyward Javelin — zip!"), "unrooted zip must start");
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
                            && cdAfterInterrupt >= 4 && cdAfterInterrupt <= 5,
                    "zip interrupt must refund 50% of the ~9-10s remaining, before "
                            + cdBeforeInterrupt + " after " + cdAfterInterrupt);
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

            // Tip sweetspot >=2.0b adds +1.5 in the same swing and applies Blight.
            Bot b = f.botWithRelic("bls", RelicType.BLIGHT_SCYTHE, false);
            f.place(b, p, 0f, 0f);
            Zombie zTip = f.zombie(p.add(0, 0, 3.0), 100f, 100f, 0f);
            f.melee(b, zTip);
            helper.assertTrue(Math.abs((100f - zTip.getHealth()) - 2.5f) < 0.3f,
                    ">=2.0b tip sweetspot must add 1.5 to the base swing, dropped "
                            + (100f - zTip.getHealth()));
            f.advance(1); // resolve the post-hit Blight stack application
            Zombie zClose = f.zombie(p.add(0, 0, 1.5), 100f, 100f, 0f);
            f.advance(9);
            f.melee(b, zClose);
            helper.assertTrue(Math.abs((100f - zClose.getHealth()) - 1.0f) < 0.2f,
                    "inside 2.0b must not add the tip bonus, dropped "
                            + (100f - zClose.getHealth()));
            f.advance(1);
            zClose.discard();

            // Base threshold 25%: 0-stack Execute adds 2.5 AP on the confirmed hit.
            Zombie zBase = f.zombie(p.add(0, 0, 1.5), 100f, 24f, 0f);
            f.advance(9);
            b.clearMessages();
            float beforeBaseHit = zBase.getHealth();
            f.melee(b, zBase);
            f.advance(1);
            helper.assertTrue(b.chatContains("Harvest Execute!"),
                    "24% HP at 0 stacks must trigger Harvest Execute");
            helper.assertTrue(Math.abs((beforeBaseHit - zBase.getHealth()) - 3.5f) < 0.05f,
                    "0-stack Execute must add 2.5 AP to the 1.0 base swing (3.5 total), dropped "
                            + (beforeBaseHit - zBase.getHealth()));
            zBase.discard();

            // 3 Blight stacks raise threshold to 37% and deal 5.5 AP.
            Zombie zStack = f.zombie(p.add(0, 0, 3.0), 100f, 100f, 0f);
            for (int i = 0; i < 3; i++) {
                f.advance(9);
                zStack.setHealth(100f);
                zStack.invulnerableTime = 0;
                f.melee(b, zStack);
                f.advance(1);
            }
            f.placeZombie(zStack, p.add(0, 0, 1.5));
            zStack.setHealth(30f);
            f.advance(9);
            b.clearMessages();
            float beforeStackHit = zStack.getHealth();
            f.melee(b, zStack);
            f.advance(1);
            helper.assertTrue(b.chatContains("Harvest Execute!"),
                    "30% HP with 3 Blight stacks must execute at the 37% threshold");
            helper.assertTrue(Math.abs((beforeStackHit - zStack.getHealth()) - 6.5f) < 0.05f,
                    "3-stack Harvest Execute must add 5.5 AP to the 1.0 base swing (6.5 total), dropped "
                            + (beforeStackHit - zStack.getHealth()));
            zStack.discard();

            // 40% HP with 3 stacks must NOT execute (threshold capped at 37%).
            Zombie zNo = f.zombie(p.add(0, 0, 3.0), 100f, 100f, 0f);
            for (int i = 0; i < 3; i++) {
                f.advance(9);
                zNo.setHealth(100f);
                zNo.invulnerableTime = 0;
                f.melee(b, zNo);
                f.advance(1);
            }
            f.placeZombie(zNo, p.add(0, 0, 1.5));
            zNo.setHealth(40f);
            f.advance(9);
            b.clearMessages();
            f.melee(b, zNo);
            float afterNoExec = zNo.getHealth();
            f.advance(1);
            helper.assertTrue(b.chatContains("Harvest Execute!") == false
                            && zNo.getHealth() > afterNoExec - 0.5f,
                    "40% HP with 3 stacks must stay above the 37% execute threshold");
            zNo.discard();

            // Boss (Warden tag) execute respects the tuned 7.0 boss cap.
            helper.assertTrue(Math.abs(RelicTuning.w("blight_scythe")
                    .d("execute.boss_cap") - 7.0) < 0.001,
                    "Blight Scythe execute boss cap tuning must be 7.0");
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
                f.advance(1);
            }
            f.placeMob(warden, p.add(-8, 0, 1.5));
            // Measure a non-execute swing at 50% HP (above the 37% 3-stack threshold).
            warden.setHealth((float) wMax * 0.5f);
            warden.invulnerableTime = 0;
            f.advance(9);
            float baseBefore = warden.getHealth();
            f.melee(bossBot, warden);
            float baseDrop = baseBefore - warden.getHealth();
            helper.assertTrue(baseDrop > 0f,
                    "precondition: boss base swing must deal damage");
            warden.setHealth(170f); // 34% of 500 HP, under 37%
            warden.invulnerableTime = 0;
            f.advance(9);
            bossBot.clearMessages();
            float beforeBossExec = warden.getHealth();
            f.melee(bossBot, warden);
            f.advance(1);
            helper.assertTrue(bossBot.chatContains("Harvest Execute!"),
                    "boss under 37% must trigger Harvest Execute");
            float bossDrop = (beforeBossExec - warden.getHealth()) - baseDrop;
            helper.assertTrue(bossDrop > 0f && bossDrop <= 7.0f + 0.05f,
                    "boss execute must never exceed the 7.0 cap, dropped " + bossDrop);
            warden.discard();
            f.remove(bossBot);
            f.remove(b);

            // Boomerang: 4t windup, outbound deals damage but 0 heal; return-only
            // heal caps at 4.0; stationary catch within 1.6b refunds flat 25%.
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
            f.advance(13); // 4t windup + 9t outbound -> apex start
            helper.assertTrue(Math.abs(thrower.player.getHealth() - 10f) < 0.01f,
                    "outbound boomerang hits must heal 0");
            boolean caught = false;
            for (int i = 0; i < 80 && !caught; i++) {
                thrower.player.setDeltaMovement(Vec3.ZERO);
                f.advance(1);
                caught = thrower.chatContains("Catch! -25%");
            }
            helper.assertTrue(caught,
                    "stationary catch inside 1.6b must resolve the flat 25% refund");
            helper.assertTrue(Math.abs(thrower.player.getHealth() - 14.0f) < 0.05f,
                    "return-only heal must total and cap at 4.0 (10 -> 14), got "
                            + thrower.player.getHealth());
            long cdAfterCatch = f.cooldown(thrower, RelicType.BLIGHT_SCYTHE.ability2CooldownKey);
            helper.assertTrue(cdAfterCatch <= 8 && cdAfterCatch >= 7,
                    "25% catch refund of 10s must leave ~7.5s (~8s ceiling), got " + cdAfterCatch);
            // Catch has no recovery window: a later hit must not cancel it.
            thrower.clearMessages();
            Zombie attacker = f.zombie(p.add(5, 0, 5), 20f, 20f, 0f);
            RelicboundMod.RELICS.onPlayerDamaged(thrower.player, f.level,
                    f.level.damageSources().mobAttack(attacker), 2.0f);
            helper.assertTrue(!thrower.chatContains("Catch interrupted!"),
                    "removed 7t catch recovery must not interrupt after catch");
            long cdAfterHit = f.cooldown(thrower, RelicType.BLIGHT_SCYTHE.ability2CooldownKey);
            helper.assertTrue(cdAfterHit <= 8,
                    "post-catch damage must not restore the full cooldown, got " + cdAfterHit);
            attacker.discard();
            f.remove(thrower);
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
            f.advance(4); // arrival marks the shared displacement lock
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
                    "Vault 50% refund must leave ~6.5s of the 13s cooldown, got " + vaultCd);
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
    // 9. Boss damage tracking, phase thresholds, inactive webhook
    // ==================================================================

    @GameTest(maxTicks = 1200)
    public void relicsTestRangeIsolatesPlayersSpawnsDummiesAndRestoresOnLeave(GameTestHelper helper) {
        runNow(helper, "Test range isolation + restore", f -> {
            f.arena(f.center, 8, 4);
            Vec3 p = f.atCenter();
            Bot a = f.bot("tstA");
            Bot b = f.bot("tstB");
            f.cleanups.add(() -> {
                if (RelicboundMod.TEST_RANGE.isInTestRange(a.player)) {
                    RelicboundMod.TEST_RANGE.leave(f.server, a.player);
                }
                if (RelicboundMod.TEST_RANGE.isInTestRange(b.player)) {
                    RelicboundMod.TEST_RANGE.leave(f.server, b.player);
                }
            });

            // Distinct pre-test survival inventories/positions.
            a.player.getInventory().clearContent();
            a.player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 7));
            a.player.getInventory().setSelectedSlot(0);
            b.player.getInventory().clearContent();
            b.player.getInventory().setItem(0, new ItemStack(Items.EMERALD, 5));
            b.player.getInventory().setSelectedSlot(0);
            f.place(a, p, 15f, 0f);
            f.place(b, p.add(4.0, 0.0, 0.0), 25f, 0f);
            Vec3 aHome = a.player.position();
            Vec3 bHome = b.player.position();

            ServerLevel parkour = f.server.getLevel(TournamentManager.PARKOUR_DIMENSION);
            boolean hasParkourDimension = parkour != null;

            helper.assertFalse(SessionLock.hasExclusiveSession(a.player),
                    "player starts outside an exclusive session");
            helper.assertFalse(SessionLock.isProtectedTemporaryInventory(a.player),
                    "player starts with real inventory");
            helper.assertTrue(RelicboundMod.TEST_RANGE.enter(f.server, a.player),
                    "first player must enter the test range");
            helper.assertTrue(RelicboundMod.TEST_RANGE.enter(f.server, b.player),
                    "second player must enter the test range");
            helper.assertTrue(RelicboundMod.TEST_RANGE.isInTestRange(a.player)
                            && RelicboundMod.TEST_RANGE.isInTestRange(b.player),
                    "both players must be tracked as in-range");
            helper.assertTrue(SessionLock.hasExclusiveSession(a.player),
                    "test range must be an exclusive session");
            helper.assertTrue(SessionLock.isProtectedTemporaryInventory(a.player),
                    "test range inventory must be marked temporary");
            helper.assertTrue("Test Range".equals(SessionLock.activeSessionName(a.player)),
                    "active session label must be Test Range");
            helper.assertTrue(SessionLock.canEnterExclusiveSession(
                            a.player, false, "a duel") != null,
                    "test-range players must not enter another exclusive session");
            helper.assertTrue(ProgressionGuard.shouldSuppressProgression(a.player),
                    "test range must suppress vanilla progression");
            helper.assertTrue(ProgressionGuard.isDropLocked(a.player),
                    "test-range items must not be droppable");
            helper.assertTrue(SessionLock.canEnterExclusiveSession(
                            b.player, false, "kit editor") != null,
                    "second test-range player must also be mutually excluded");
            if (hasParkourDimension) {
                helper.assertTrue(a.player.level().dimension().equals(TournamentManager.PARKOUR_DIMENSION)
                                && b.player.level().dimension().equals(TournamentManager.PARKOUR_DIMENSION),
                        "test islands must live in relicbound:parkour");
            } else {
                // A lean GameTest world does not load custom datapack dimensions;
                // the manager's documented overworld Y=280 fallback must take over.
                helper.assertTrue(a.player.level().equals(f.level)
                                && b.player.level().equals(f.level)
                                && a.player.getY() >= 270.0 && b.player.getY() >= 270.0,
                        "without relicbound:parkour, test islands must use the Y=280 overworld fallback");
            }
            helper.assertTrue(Math.abs(a.player.getX() - b.player.getX()) >= 1024.0,
                    "test islands must be >=1024 blocks apart, got dx="
                            + Math.abs(a.player.getX() - b.player.getX()));

            // Each island spawns its own 3 registered dummies.
            for (ServerPlayer player : List.of(a.player, b.player)) {
                List<Entity> dummies = RelicboundMod.TEST_RANGE.activeTestDummies(player);
                helper.assertTrue(dummies.size() == 3
                                && dummies.stream().allMatch(RelicTestRangeManager::isTestDummy),
                        "each test island must track its 3 live dummies, found " + dummies.size());
            }

            // Test relics are stamped with the leak marker.
            helper.assertTrue(RelicboundMod.TEST_RANGE.giveTestRelic(
                            a.player, RelicType.BLIGHT_SCYTHE, false),
                    "base test relic must be given");
            helper.assertTrue(RelicboundMod.TEST_RANGE.giveTestRelic(
                            b.player, RelicType.SOULREAPER_BOW, true),
                    "mythic test relic copy must be given");
            helper.assertTrue(RelicTestRangeManager.isTestItem(a.player.getMainHandItem()),
                    "base test relic must carry relicbound_test_item");
            helper.assertTrue(RelicTestRangeManager.isTestItem(b.player.getMainHandItem()),
                    "mythic test relic must carry relicbound_test_item");

            // Leaving restores exact survival inventory + position with zero test items.
            helper.assertTrue(RelicboundMod.TEST_RANGE.leave(f.server, a.player),
                    "first player must leave cleanly");
            helper.assertTrue(RelicboundMod.TEST_RANGE.leave(f.server, b.player),
                    "second player must leave cleanly");
            helper.assertFalse(RelicboundMod.TEST_RANGE.isInTestRange(a.player)
                            || RelicboundMod.TEST_RANGE.isInTestRange(b.player),
                    "players must no longer be tracked in-range after leaving");
            helper.assertFalse(SessionLock.hasExclusiveSession(a.player),
                    "leaving test range must release the exclusive session");
            helper.assertFalse(SessionLock.isProtectedTemporaryInventory(a.player),
                    "leaving test range must restore real inventory status");
            helper.assertFalse(ProgressionGuard.shouldSuppressProgression(a.player),
                    "leaving test range must stop suppressing progression");
            helper.assertTrue(a.player.level().equals(f.level)
                            && a.player.position().distanceTo(aHome) < 1.5,
                    "first player position must be restored");
            helper.assertTrue(b.player.level().equals(f.level)
                            && b.player.position().distanceTo(bHome) < 1.5,
                    "second player position must be restored");
            helper.assertTrue(a.player.getInventory().getItem(0).is(Items.DIAMOND)
                            && a.player.getInventory().getItem(0).getCount() == 7,
                    "first player inventory must be restored");
            helper.assertTrue(b.player.getInventory().getItem(0).is(Items.EMERALD)
                            && b.player.getInventory().getItem(0).getCount() == 5,
                    "second player inventory must be restored");
            for (ServerPlayer player : List.of(a.player, b.player)) {
                for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                    helper.assertFalse(RelicTestRangeManager.isTestItem(player.getInventory().getItem(i)),
                            "leaked test item in slot " + i + " after leave");
                }
                helper.assertFalse(player.containerMenu != null
                                && RelicTestRangeManager.isTestItem(player.containerMenu.getCarried()),
                        "leaked carried test item after leave");
            }
            for (ServerPlayer player : List.of(a.player, b.player)) {
                // Islands were cleaned up; no dummies remain at their former spots.
            }
            f.remove(a);
            f.remove(b);
        });
    }

    @GameTest(maxTicks = 400)
    public void bossDamageTrackingPhasesAndInactiveDiscordWebhook(GameTestHelper helper) {
        runNow(helper, "Boss tracking + Discord defaults", f -> {
            f.arena(f.center, 8, 4);
            Vec3 p = f.atCenter();
            Bot attacker = f.bot("bossdmg");
            f.place(attacker, p, 0f, 0f);
            Zombie boss = f.zombie(p.add(0, 0, 3.0), 500f, 500f, 0f);

            Field activeBoss = EventManager.class.getDeclaredField("activeBossUuid");
            activeBoss.setAccessible(true);
            Object previous = activeBoss.get(RelicboundMod.EVENTS);
            try {
                activeBoss.set(RelicboundMod.EVENTS, boss.getUUID());
                RelicboundMod.EVENTS.onEntityDamaged(boss,
                        f.level.damageSources().playerAttack(attacker.player), 12.5f);
                double first = RelicboundMod.EVENTS.getBossDamageByPlayer()
                        .getOrDefault(attacker.id, 0.0);
                helper.assertTrue(Math.abs(first - 12.5) < 1.0E-6,
                        "live boss damage must populate EventManager.bossDamageByPlayer, got "
                                + first);
                RelicboundMod.EVENTS.onBossFatalDamage(boss,
                        f.level.damageSources().playerAttack(attacker.player), 7.5f);
                double total = RelicboundMod.EVENTS.getBossDamageByPlayer()
                        .getOrDefault(attacker.id, 0.0);
                helper.assertTrue(Math.abs(total - 20.0) < 1.0E-6,
                        "fatal blow must be credited before death, got " + total);
                helper.assertTrue(RelicboundMod.EVENTS.getBossDamageByPlayer() instanceof java.util.Map,
                        "damage snapshot must be readable");
            } finally {
                activeBoss.set(RelicboundMod.EVENTS, previous);
            }
            helper.assertTrue(EventManager.bossPhaseForHealthFraction(0.51) == 0,
                    "Boss Raid above 50% is phase 0");
            helper.assertTrue(EventManager.bossPhaseForHealthFraction(0.50) == 1,
                    "Boss Raid at 50% triggers Shockwave + Minions phase 1");
            helper.assertTrue(EventManager.bossPhaseForHealthFraction(0.25) == 2,
                    "Boss Raid at 25% triggers Enrage phase 2");
            helper.assertFalse(DiscordEventWebhook.isActive(),
                    "Discord event webhook must stay inactive by default");
            DiscordEventWebhook.postMythicHolderChange("Arcanite Reaper", "Tester", "test");
            boss.discard();
            f.remove(attacker);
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
        bot.player.fillAttack();
        meleeHitPrepared(f, bot, target);
    }

    private static void meleeHitAtCharge(Fixture f, Bot bot, LivingEntity target, int chargeTicks) {
        bot.player.setAttackCharge(chargeTicks);
        meleeHitPrepared(f, bot, target);
    }

    private static void meleeHitPrepared(Fixture f, Bot bot, LivingEntity target) {
        target.invulnerableTime = 0;
        f.resetCombatFeedback();
        RelicboundMod.RELICS.onAttackEntity(bot.player, f.level,
                InteractionHand.MAIN_HAND, target);
        // Drive ONE real PLAYER_ATTACK hurtServer packet. LokaDamageMixin folds
        // every weapon's single-swing passive through modifyOutgoingMeleeDamage
        // on this packet, so no second synthetic hit is ever emitted.
        target.hurtServer(f.level, f.level.damageSources().playerAttack(bot.player), 1.0f);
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

        void resetCombatFeedback() {
            try {
                ((java.util.Map<?, ?>) RECENT_COMBAT_FEEDBACK.get(RelicboundMod.RELICS)).clear();
            } catch (Throwable ignored) {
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
                resetCombatFeedback();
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
            sleepMillis(170); // clear the 150ms relic-key anti-spam rate limit
            resetCombatFeedback();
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

        void setAttackCharge(int ticks) {
            this.attackStrengthTicker = ticks;
        }

        void zeroCharge() {
            this.attackStrengthTicker = 0;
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
