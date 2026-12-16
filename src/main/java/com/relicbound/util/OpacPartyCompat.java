package com.relicbound.util;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Soft, reflection-only bridge to Open Parties and Claims (OPAC).
 *
 * <p>OPAC is completely optional. Every call is guarded by
 * {@link FabricLoader#isModLoaded(String)} and any reflective failure is
 * swallowed, so an OPAC update that renames an internal class can never break
 * relic combat or friendly-fire checks.</p>
 *
 * <p>Verified against {@code open-parties-and-claims-fabric-26.2-0.34.1.jar}:
 * <pre>
 * xaero.pac.common.server.api.OpenPACServerAPI
 *     public static OpenPACServerAPI get(MinecraftServer)
 *     public IPartyManagerAPI getPartyManager()
 *     public IServerClaimsManagerAPI getServerClaimsManager()
 *     public IChunkProtectionAPI getChunkProtection()
 * xaero.pac.common.server.parties.party.api.IPartyManagerAPI
 *     public IServerPartyAPI getPartyByMember(UUID)
 * xaero.pac.common.server.parties.party.api.IServerPartyAPI
 *     public UUID getId()
 *     public boolean isAlly(UUID)
 * xaero.pac.common.server.claims.protection.api.IChunkProtectionAPI
 *     public boolean onEntityPlaceBlock(BlockState, Entity, ServerLevel, BlockPos)
 *     public boolean hasChunkAccess(Entity, Identifier, int, int)
 * </pre></p>
 */
public final class OpacPartyCompat {
    private static final String MOD_ID = "openpartiesandclaims";
    private static final String API_CLASS = "xaero.pac.common.server.api.OpenPACServerAPI";

    private static volatile boolean bindAttempted;
    private static volatile boolean bound;
    private static Method apiGet;
    private static Method getPartyManager;
    private static Method getPartyByMember;
    private static Method partyGetId;
    private static Method partyIsAlly;

    private static volatile boolean protectionBindAttempted;
    private static volatile boolean protectionBound;
    private static Method getChunkProtection;
    private static Method onEntityPlaceBlock;
    private static Method hasChunkAccess;
    private static Method getServerClaimsManager;
    private static Method claimsGet;

    private OpacPartyCompat() {
    }

    /**
     * @return true when both players belong to the exact same OPAC party or the
     *         two parties are mutual allies. Always {@code false} when OPAC is
     *         absent, the API moved, or either player is party-less.
     */
    public static boolean areSameOrAllyParty(MinecraftServer server, UUID a, UUID b) {
        if (server == null || a == null || b == null) return false;
        if (!FabricLoader.getInstance().isModLoaded(MOD_ID)) return false;
        if (a.equals(b)) return true;
        if (!bind()) return false;
        try {
            Object api = apiGet.invoke(null, server);
            if (api == null) return false;
            Object manager = getPartyManager.invoke(api);
            if (manager == null) return false;
            Object partyA = getPartyByMember.invoke(manager, a);
            if (partyA == null) return false;
            Object partyB = getPartyByMember.invoke(manager, b);
            if (partyB == null) return false;

            Object idA = partyGetId.invoke(partyA);
            Object idB = partyGetId.invoke(partyB);
            if (idA != null && idA.equals(idB)) return true;
            if (idB == null || idA == null) return false;

            boolean aAlliesB = (boolean) partyIsAlly.invoke(partyA, idB);
            boolean bAlliesA = (boolean) partyIsAlly.invoke(partyB, idA);
            return aAlliesB && bAlliesA;
        } catch (Throwable ignored) {
            // Optional soft dependency: never surface an OPAC internal change.
            return false;
        }
    }

    /**
     * True when the two players are in the same party, mutual allies, or the
     * second player is standing in a claimed chunk that grants the first
     * player claim access (OPAC trusted-member/ally access, when exposed).
     */
    public static boolean isTrustedOrAlly(ServerPlayer a, ServerPlayer b) {
        if (a == null || b == null) return false;
        if (a.getUUID().equals(b.getUUID())) return true;
        if (!FabricLoader.getInstance().isModLoaded(MOD_ID)) return false;
        MinecraftServer server = null;
        try {
            server = a.level() == null ? null : a.level().getServer();
        } catch (Throwable ignored) {
        }
        if (server == null) return false;
        if (areSameOrAllyParty(server, a.getUUID(), b.getUUID())) return true;
        if (!protectionBind()) return false;
        try {
            ServerLevel level = b.level() instanceof ServerLevel sl ? sl : null;
            if (level == null) return false;
            Object api = apiGet.invoke(null, server);
            if (api == null) return false;
            Object protection = getChunkProtection.invoke(api);
            Object claims = getServerClaimsManager.invoke(api);
            if (protection == null || claims == null) return false;

            Identifier dimension = level.dimension().identifier();
            BlockPos pos = b.blockPosition();
            int chunkX = pos.getX() >> 4;
            int chunkZ = pos.getZ() >> 4;
            Object claim = claimsGet.invoke(claims, dimension, chunkX, chunkZ);
            if (claim == null) return false;
            Object access = hasChunkAccess.invoke(protection, a, dimension, chunkX, chunkZ);
            return Boolean.TRUE.equals(access);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Checks whether OPAC allows {@code player} to place/break/modify the block
     * at {@code pos} in {@code level}.
     *
     * <p>Fails open only when the OPAC mod is not loaded. When it is loaded but
     * the API cannot be bound/invoked, this fails closed (denies modification)
     * so a broken reflection bridge can never grant claim griefing.</p>
     */
    public static boolean canModifyBlock(ServerPlayer player, ServerLevel level, BlockPos pos) {
        if (player == null || level == null || pos == null) return false;
        if (!FabricLoader.getInstance().isModLoaded(MOD_ID)) return true;
        if (!protectionBind()) return false;
        try {
            MinecraftServer server = level.getServer();
            if (server == null && player.level() != null) server = player.level().getServer();
            if (server == null) return false;
            Object api = apiGet.invoke(null, server);
            if (api == null) return false;
            Object protection = getChunkProtection.invoke(api);
            if (protection == null) return false;
            // Null BlockState asks OPAC to run its generic claim block-access
            // check without triggering block-item use restrictions. OPAC
            // returns true when the action is protected/denied.
            boolean denied = Boolean.TRUE.equals(
                    onEntityPlaceBlock.invoke(protection, null, player, level, pos));
            return !denied;
        } catch (Throwable ignored) {
            // OPAC is loaded, so a reflection failure must fail closed.
            return false;
        }
    }

    /** @return true only when the OPAC API bound successfully (diagnostics). */
    public static boolean isAvailable() {
        return FabricLoader.getInstance().isModLoaded(MOD_ID) && bind();
    }

    private static boolean bind() {
        if (bindAttempted) return bound;
        synchronized (OpacPartyCompat.class) {
            if (bindAttempted) return bound;
            bindAttempted = true;
            try {
                ClassLoader loader = OpacPartyCompat.class.getClassLoader();
                Class<?> api = Class.forName(API_CLASS, false, loader);
                apiGet = api.getMethod("get", MinecraftServer.class);
                getPartyManager = api.getMethod("getPartyManager");

                Class<?> manager = Class.forName(
                        "xaero.pac.common.server.parties.party.api.IPartyManagerAPI", false, loader);
                getPartyByMember = manager.getMethod("getPartyByMember", UUID.class);

                Class<?> party = Class.forName(
                        "xaero.pac.common.server.parties.party.api.IServerPartyAPI", false, loader);
                partyGetId = party.getMethod("getId");
                partyIsAlly = party.getMethod("isAlly", UUID.class);
                bound = true;
            } catch (Throwable t) {
                bound = false;
            }
        }
        return bound;
    }

    private static boolean protectionBind() {
        if (protectionBindAttempted) return protectionBound;
        synchronized (OpacPartyCompat.class) {
            if (protectionBindAttempted) return protectionBound;
            protectionBindAttempted = true;
            try {
                ClassLoader loader = OpacPartyCompat.class.getClassLoader();
                Class<?> api = Class.forName(API_CLASS, false, loader);
                apiGet = api.getMethod("get", MinecraftServer.class);
                getChunkProtection = api.getMethod("getChunkProtection");
                getServerClaimsManager = api.getMethod("getServerClaimsManager");

                Class<?> protection = Class.forName(
                        "xaero.pac.common.server.claims.protection.api.IChunkProtectionAPI",
                        false, loader);
                onEntityPlaceBlock = protection.getMethod("onEntityPlaceBlock",
                        net.minecraft.world.level.block.state.BlockState.class,
                        net.minecraft.world.entity.Entity.class,
                        ServerLevel.class,
                        BlockPos.class);
                hasChunkAccess = protection.getMethod("hasChunkAccess",
                        net.minecraft.world.entity.Entity.class,
                        Identifier.class, int.class, int.class);

                Class<?> claims = Class.forName(
                        "xaero.pac.common.server.claims.api.IServerClaimsManagerAPI",
                        false, loader);
                claimsGet = claims.getMethod("get", Identifier.class, int.class, int.class);
                protectionBound = true;
            } catch (Throwable t) {
                protectionBound = false;
            }
        }
        return protectionBound;
    }
}
