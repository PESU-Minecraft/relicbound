package com.relicbound.tournament;
import com.relicbound.RelicboundMod;
import com.relicbound.util.BackpackSupport;
import com.relicbound.util.JsonSaveQueue;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.serialization.DynamicOps;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;

/**
 * Persistent crash-recovery vault for tournament inventories.
 *
 * <p>The live snapshot is still kept in memory for fast restores. This class
 * additionally writes every participant's full state to
 * {@code world/data/relicbound_tournament_snapshots.json} before the live inventory
 * is cleared. If the server crashes, the file survives and is restored on the
 * next server start (online players) or when each pending player joins.</p>
 */
public class TournamentVault {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String FILE_NAME = "relicbound_tournament_snapshots.json";

    public static class SavedPlayer {
        public String uuid;
        public String name;
        public String dimension;
        public int x, y, z;
        public float yRot, xRot;
        public int xpLevel;
        public float xpProgress;
        public float health;
        public int foodLevel;
        public float saturation;
        public int selectedSlot;
        public String gameType;
        public String carried;
        public String backpack;
        public List<String> effects = new ArrayList<>();
        public List<String> items = new ArrayList<>();
    }

    private final Map<UUID, SavedPlayer> pending = new LinkedHashMap<>();

    private static Path path(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(FILE_NAME);
    }

    private static DynamicOps<Tag> ops(MinecraftServer server) {
        return RegistryOps.create(NbtOps.INSTANCE, server.registryAccess());
    }

    public static String encodeItem(MinecraftServer server, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "";
        return ItemStack.CODEC.encodeStart(ops(server), stack)
                .result().map(Tag::toString).orElse("");
    }

    public static ItemStack decodeItem(MinecraftServer server, String encoded) {
        if (encoded == null || encoded.isBlank()) return ItemStack.EMPTY;
        try {
            CompoundTag tag = TagParser.parseCompoundFully(encoded);
            return ItemStack.CODEC.parse(ops(server), tag).result().orElse(ItemStack.EMPTY);
        } catch (Exception e) {
            RelicboundMod.LOGGER.warn("[Vault] Failed to decode item: {}", e.getMessage());
            return ItemStack.EMPTY;
        }
    }

    public static String encodeEffect(MinecraftServer server, MobEffectInstance effect) {
        if (effect == null) return "";
        return MobEffectInstance.CODEC.encodeStart(ops(server), effect)
                .result().map(Tag::toString).orElse("");
    }

    public static MobEffectInstance decodeEffect(MinecraftServer server, String encoded) {
        if (encoded == null || encoded.isBlank()) return null;
        try {
            CompoundTag tag = TagParser.parseCompoundFully(encoded);
            return MobEffectInstance.CODEC.parse(ops(server), tag).result().orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    public void put(MinecraftServer server, ServerPlayer player, TournamentManager.PlayerSnapshot snapshot) {
        SavedPlayer saved = new SavedPlayer();
        saved.uuid = player.getUUID().toString();
        saved.name = player.getName().getString();
        saved.dimension = player.level().dimension().identifier().toString();
        saved.x = player.blockPosition().getX();
        saved.y = player.blockPosition().getY();
        saved.z = player.blockPosition().getZ();
        saved.yRot = player.getYRot();
        saved.xRot = player.getXRot();
        saved.xpLevel = player.experienceLevel;
        saved.xpProgress = player.experienceProgress;
        saved.health = player.getHealth();
        saved.foodLevel = player.getFoodData().getFoodLevel();
        saved.saturation = player.getFoodData().getSaturationLevel();
        saved.selectedSlot = player.getInventory().getSelectedSlot();
        saved.gameType = player.gameMode.getGameModeForPlayer().getName();
        for (MobEffectInstance effect : snapshot.effects) {
            String encoded = encodeEffect(server, effect);
            if (!encoded.isEmpty()) saved.effects.add(encoded);
        }
        for (ItemStack stack : snapshot.items) {
            saved.items.add(encodeItem(server, stack));
        }
        // Cursor items and worn-backpack contents live outside the inventory.
        // Persist them as well so a crash cannot lose them (or leave match gear
        // in the worn backpack after a recovery restore).
        saved.carried = encodeItem(server, player.containerMenu.getCarried());
        saved.backpack = encodeItem(server, BackpackSupport.wornBackpack(player));
        pending.put(player.getUUID(), saved);
    }

    public void remove(UUID id) {
        pending.remove(id);
    }

    public boolean hasPending(UUID id) {
        return pending.containsKey(id);
    }

    public Collection<SavedPlayer> entries() {
        return Collections.unmodifiableCollection(pending.values());
    }

    public boolean save(MinecraftServer server) {
        Path file = path(server);
        if (pending.isEmpty()) {
            JsonSaveQueue.cancel(file);
            try {
                Files.deleteIfExists(file);
                return true;
            } catch (IOException e) {
                RelicboundMod.LOGGER.error("[Vault] Failed to delete empty tournament vault", e);
                return false;
            }
        }
        // Synchronous on purpose: this file is written before a live inventory
        // is cleared, so a crash cannot lose the recovery snapshot.
        return JsonSaveQueue.writeNowChecked(file, GSON.toJson(new ArrayList<>(pending.values())));
    }

    public void load(MinecraftServer server) {
        pending.clear();
        Path file = path(server);
        if (!Files.exists(file)) return;
        try {
            String json = Files.readString(file);
            SavedPlayer[] saved = GSON.fromJson(json, SavedPlayer[].class);
            if (saved == null) return;
            for (SavedPlayer entry : saved) {
                if (entry == null || entry.uuid == null) continue;
                try {
                    pending.put(UUID.fromString(entry.uuid), entry);
                } catch (IllegalArgumentException ignored) {
                }
            }
            RelicboundMod.LOGGER.warn("[Vault] Recovered {} pending tournament snapshot(s)", pending.size());
            for (SavedPlayer entry : new ArrayList<>(pending.values())) {
                ServerPlayer player = server.getPlayerList().getPlayer(UUID.fromString(entry.uuid));
                if (player != null) {
                    restorePlayer(server, player, entry);
                }
            }
        } catch (Exception e) {
            RelicboundMod.LOGGER.error("[Vault] Failed to load tournament snapshots", e);
            backupCorrupt(file);
        }
    }

    public boolean restorePending(MinecraftServer server, ServerPlayer player) {
        SavedPlayer saved = pending.get(player.getUUID());
        if (saved == null) return false;
        restorePlayer(server, player, saved);
        return true;
    }

    /**
     * Clears transient movement/container state before any snapshot teleport.
     * Without this a player who died in fire, was frozen, was falling, or had
     * an item on the cursor can carry that state into the restored position.
     */
    private static void resetTransientState(ServerPlayer player) {
        player.clearFire();
        player.setRemainingFireTicks(0);
        player.resetFallDistance();
        player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
        player.setTicksFrozen(0);
        // Clear before closing so a match cursor stack is discarded instead of
        // being dropped for the player to retrieve after the restore.
        player.containerMenu.setCarried(ItemStack.EMPTY);
        player.closeContainer();
    }

    private void restorePlayer(MinecraftServer server, ServerPlayer player, SavedPlayer saved) {
        resetTransientState(player);
        List<ItemStack> items = new ArrayList<>();
        if (saved.items != null) {
            for (String encoded : saved.items) {
                items.add(decodeItem(server, encoded));
            }
        }
        player.getInventory().clearContent();
        for (int i = 0; i < items.size() && i < player.getInventory().getContainerSize(); i++) {
            player.getInventory().setItem(i, items.get(i));
        }
        // Teleport to the restored survival position BEFORE handling the
        // cursor stack so an inventory overflow drops at the real location,
        // never inside the arena that is about to be swept.
        Identifier dimId = Identifier.tryParse(saved.dimension == null ? "" : saved.dimension);
        ResourceKey<Level> dimension = dimId == null
                ? Level.OVERWORLD
                : ResourceKey.create(Registries.DIMENSION, dimId);
        ServerLevel dest = server.getLevel(dimension);
        if (dest == null) dest = server.overworld();
        player.teleportTo(dest, saved.x + 0.5, saved.y + 0.5, saved.z + 0.5,
                Set.of(), saved.yRot, saved.xRot, false);
        if (saved.carried != null) {
            ItemStack carried = decodeItem(server, saved.carried);
            if (!carried.isEmpty() && !player.getInventory().add(carried)) {
                player.drop(carried, false);
            }
        }
        if (saved.backpack != null) {
            ItemStack backpack = decodeItem(server, saved.backpack);
            if (!backpack.isEmpty()) {
                BackpackSupport.restoreWornFromStack(player, backpack);
            }
        }
        player.getInventory().setSelectedSlot(Math.max(0, Math.min(8, saved.selectedSlot)));

        player.removeAllEffects();
        if (saved.effects != null) {
            for (String encoded : saved.effects) {
                MobEffectInstance effect = decodeEffect(server, encoded);
                if (effect != null) player.addEffect(effect);
            }
        }

        player.setExperienceLevels(saved.xpLevel);
        player.setExperiencePoints(0);
        player.experienceProgress = saved.xpProgress;
        player.setHealth(Math.max(1f, saved.health));
        player.getFoodData().setFoodLevel(saved.foodLevel);
        player.getFoodData().setSaturation(saved.saturation);
        GameType type = saved.gameType == null
                ? GameType.SURVIVAL
                : GameType.byName(saved.gameType, GameType.SURVIVAL);
        player.setGameMode(type);
        if (RelicboundMod.EVENTS != null) {
            RelicboundMod.EVENTS.clearCombatTag(player.getUUID());
        }

        pending.remove(player.getUUID());
        save(server);
        player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                "[Tourney] Your pre-tournament inventory was restored from the crash-safe vault.")
                .withStyle(net.minecraft.ChatFormatting.AQUA));
        RelicboundMod.LOGGER.info("[Vault] Restored tournament snapshot for {}", player.getName().getString());
    }

    private static void backupCorrupt(Path path) {
        try {
            if (!Files.exists(path)) return;
            Path backup = path.resolveSibling(path.getFileName() + ".bak");
            Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING);
            RelicboundMod.LOGGER.warn("[Vault] Backed up unreadable snapshot file to {}", backup);
        } catch (IOException e) {
            RelicboundMod.LOGGER.warn("[Vault] Failed to back up unreadable snapshot file", e);
        }
    }

    /** Round-trip test used by /relics selftest. */
    public String selfTest(MinecraftServer server) {
        try {
            ItemStack test = new ItemStack(net.minecraft.world.item.Items.DIAMOND_SWORD);
            test.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("Vault Test"));
            String encoded = encodeItem(server, test);
            ItemStack decoded = decodeItem(server, encoded);
            boolean itemOk = decoded.is(net.minecraft.world.item.Items.DIAMOND_SWORD)
                    && decoded.getCount() == test.getCount()
                    && decoded.has(net.minecraft.core.component.DataComponents.CUSTOM_NAME);

            MobEffectInstance effect = new MobEffectInstance(
                    net.minecraft.world.effect.MobEffects.SPEED, 200, 2, false, true, true);
            String effectEncoded = encodeEffect(server, effect);
            MobEffectInstance effectDecoded = decodeEffect(server, effectEncoded);
            boolean effectOk = effectDecoded != null
                    && effectDecoded.getDuration() == 200
                    && effectDecoded.getAmplifier() == 2;

            return (itemOk && effectOk ? "PASS" : "FAIL")
                    + " vault codec (item=" + itemOk + ", effect=" + effectOk + ")";
        } catch (Exception e) {
            return "FAIL vault codec (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")";
        }
    }
}
