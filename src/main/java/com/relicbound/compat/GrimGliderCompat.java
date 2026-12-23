package com.relicbound.compat;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Soft GrimAC compatibility bridge for modded gliding.
 *
 * <p>Two non-vanilla flight paths need help on the server:</p>
 * <ul>
 *   <li>Better End's {@code betterend:elytra_armored} and
 *       {@code betterend:elytra_crystalite} are BCLib {@code BCLElytraItem}s.
 *       Their chest component is mapped to {@code minecraft:elytra} in
 *       {@link GrimModdedItemProxy}, and Armored Elytra's built-in 0.97x
 *       movement factor is mirrored into GrimAC's elytra prediction.</li>
 *   <li>Hang Glider's handheld gliders are not elytra and move the player
 *       through custom {@code Player.setDeltaMovement} physics. GrimAC has no
 *       prediction model for them, so when a player is actually gliding we let
 *       Grim's existing exempt-elytra branch accept the movement instead of
 *       flagging/setting back every tick.</li>
 * </ul>
 *
 * <p>Everything here is reflection-only and optional: missing mods or changed
 * GrimAC internals simply leave vanilla Grim behavior untouched.</p>
 */
public final class GrimGliderCompat {
    private static final Set<UUID> HANG_GLIDING = ConcurrentHashMap.newKeySet();
    private static final Map<UUID, Double> ELYTRA_FACTORS = new ConcurrentHashMap<>();
    private static final Map<Item, Double> ITEM_ELY_TRA_FACTORS = new ConcurrentHashMap<>();

    private static volatile boolean resolved;
    private static Field grimUuidField;
    private static Field grimIsGlidingField;
    private static Field grimExemptElytraField;
    private static Field glidingAttachmentField;
    private static Object glidingEmpty;
    private static Method attachmentGetOrDefault;
    private static Method glidingFlagMethod;
    private static Class<?> bclElytraClass;
    private static Method elytraMovementFactorMethod;

    private GrimGliderCompat() {
    }

    /** Clears per-player state on server start/stop and integrated reloads. */
    public static void reset() {
        HANG_GLIDING.clear();
        ELYTRA_FACTORS.clear();
        ITEM_ELY_TRA_FACTORS.clear();
    }

    public static void onPlayerDisconnect(UUID playerId) {
        if (playerId == null) return;
        HANG_GLIDING.remove(playerId);
        ELYTRA_FACTORS.remove(playerId);
    }

    /**
     * Refreshes per-player glider state once per server tick. The tick hook is
     * deliberately cheap (two field/method lookups per online player) and is a
     * no-op unless Hang Glider or Better End/BCLib is installed.
     */
    public static void tick(MinecraftServer server) {
        if (server == null) return;
        if (!resolve()) return;
        boolean canTrackGliders = glidingAttachmentField != null && attachmentGetOrDefault != null
                && glidingFlagMethod != null && glidingEmpty != null;
        boolean canTrackElytra = bclElytraClass != null && elytraMovementFactorMethod != null;
        if (!canTrackGliders && !canTrackElytra) return;

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            UUID id = player.getUUID();
            if (canTrackGliders) {
                if (isHangGliding(player)) {
                    HANG_GLIDING.add(id);
                } else {
                    HANG_GLIDING.remove(id);
                }
            }
            if (canTrackElytra) {
                double factor = elytraFactor(player);
                if (factor != 1.0D) {
                    ELYTRA_FACTORS.put(id, factor);
                } else {
                    ELYTRA_FACTORS.remove(id);
                }
            }
        }
    }

    /** True when this GrimPlayer should satisfy the exempt-elytra condition. */
    public static boolean isExemptElytraOrHangGliding(Object grimPlayer) {
        resolve();
        UUID id = grimUuid(grimPlayer);
        if (id != null && HANG_GLIDING.contains(id)) return true;
        return readBoolean(grimExemptElytraField, grimPlayer);
    }

    /** True when this GrimPlayer should satisfy the isGliding condition. */
    public static boolean isGlidingOrHangGliding(Object grimPlayer) {
        resolve();
        UUID id = grimUuid(grimPlayer);
        if (id != null && HANG_GLIDING.contains(id)) return true;
        return readBoolean(grimIsGlidingField, grimPlayer);
    }

    /**
     * Multiplies GrimAC's predicted elytra movement vector by the equipped
     * BCLib elytra's movement factor (Armored Elytra = 0.97; Crystalite = 1.0).
     */
    public static void applyElytraMovementFactor(Object grimPlayer, Object velocity) {
        if (velocity == null) return;
        resolve();
        UUID id = grimUuid(grimPlayer);
        if (id == null) return;
        Double factor = ELYTRA_FACTORS.get(id);
        if (factor == null || factor == 1.0D) return;
        GrimModdedBlockProxy.multiplyVelocity(velocity, new double[]{factor, factor, factor});
    }

    private static boolean isHangGliding(ServerPlayer player) {
        if (glidingAttachmentField == null || glidingEmpty == null
                || attachmentGetOrDefault == null || glidingFlagMethod == null) {
            return false;
        }
        try {
            Object attachmentType = glidingAttachmentField.get(null);
            if (attachmentType == null) return false;
            Object gliding = attachmentGetOrDefault.invoke(attachmentType, player, glidingEmpty);
            return gliding != null && Boolean.TRUE.equals(glidingFlagMethod.invoke(gliding));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static double elytraFactor(ServerPlayer player) {
        if (bclElytraClass == null || elytraMovementFactorMethod == null) return 1.0D;
        ItemStack chest = player.getItemBySlot(EquipmentSlot.CHEST);
        if (chest == null || chest.isEmpty()) return 1.0D;
        Item item = chest.getItem();
        if (!bclElytraClass.isInstance(item)) return 1.0D;
        Double cached = ITEM_ELY_TRA_FACTORS.get(item);
        if (cached != null) return cached;
        try {
            Object value = elytraMovementFactorMethod.invoke(item);
            double factor = value instanceof Number number ? number.doubleValue() : 1.0D;
            if (!Double.isFinite(factor) || factor <= 0.0D) factor = 1.0D;
            ITEM_ELY_TRA_FACTORS.put(item, factor);
            return factor;
        } catch (Throwable ignored) {
            return 1.0D;
        }
    }

    private static UUID grimUuid(Object grimPlayer) {
        if (grimPlayer == null || grimUuidField == null) return null;
        try {
            Object value = grimUuidField.get(grimPlayer);
            return value instanceof UUID uuid ? uuid : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean readBoolean(Field field, Object target) {
        if (field == null || target == null) return false;
        try {
            return field.getBoolean(target);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean resolve() {
        if (resolved) return anyBridgeAvailable();
        synchronized (GrimGliderCompat.class) {
            if (resolved) return anyBridgeAvailable();
            ClassLoader loader = GrimGliderCompat.class.getClassLoader();
            try {
                Class<?> grimPlayer = Class.forName("ac.grim.grimac.player.GrimPlayer", false, loader);
                grimUuidField = grimPlayer.getField("uuid");
                grimIsGlidingField = grimPlayer.getField("isGliding");
                grimExemptElytraField = grimPlayer.getDeclaredField("exemptElytra");
                grimExemptElytraField.setAccessible(true);
            } catch (Throwable ignored) {
                grimUuidField = null;
                grimIsGlidingField = null;
                grimExemptElytraField = null;
            }
            try {
                Class<?> registry = Class.forName("fuzs.hangglider.common.init.ModRegistry", false, loader);
                Field attachmentField = registry.getField("GLIDING_ATTACHMENT_TYPE");
                Class<?> gliding = Class.forName("fuzs.hangglider.common.attachment.Gliding", false, loader);
                Object empty = gliding.getField("EMPTY").get(null);
                Method glidingFlag = gliding.getMethod("gliding");
                Class<?> attachmentType = Class.forName(
                        "fuzs.puzzleslib.common.api.attachment.v4.DataAttachmentType", false, loader);
                Method getOrDefault = attachmentType.getMethod(
                        "getOrDefault", Object.class, Object.class);
                glidingAttachmentField = attachmentField;
                glidingEmpty = empty;
                glidingFlagMethod = glidingFlag;
                attachmentGetOrDefault = getOrDefault;
            } catch (Throwable ignored) {
                glidingAttachmentField = null;
                glidingEmpty = null;
                glidingFlagMethod = null;
                attachmentGetOrDefault = null;
            }
            try {
                Class<?> bclElytra = Class.forName(
                        "org.betterx.bclib.items.elytra.BCLElytraItem", false, loader);
                Method movementFactor = bclElytra.getMethod("getMovementFactor");
                bclElytraClass = bclElytra;
                elytraMovementFactorMethod = movementFactor;
            } catch (Throwable ignored) {
                bclElytraClass = null;
                elytraMovementFactorMethod = null;
            }
            resolved = true;
        }
        return anyBridgeAvailable();
    }

    private static boolean anyBridgeAvailable() {
        boolean grimReady = grimUuidField != null && grimIsGlidingField != null
                && grimExemptElytraField != null;
        boolean hangGliderReady = glidingAttachmentField != null && glidingEmpty != null
                && attachmentGetOrDefault != null && glidingFlagMethod != null;
        boolean betterEndReady = bclElytraClass != null && elytraMovementFactorMethod != null;
        return grimReady && (hangGliderReady || betterEndReady);
    }
}
