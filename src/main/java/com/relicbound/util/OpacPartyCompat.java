package com.relicbound.util;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Soft, reflection-only bridge to Open Parties and Claims (OPAC).
 *
 * <p>OPAC is completely optional. Every call is guarded by the cached
 * {@link #OPAC_LOADED} flag and any reflective failure is swallowed, so an
 * OPAC update that renames an internal class can never break relic combat or
 * friendly-fire checks. Once bound, the hot paths invoke cached
 * {@link MethodHandle}s instead of reflecting per call.</p>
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

    /** Cached mod presence; FabricLoader may not be bootstrapped in plain unit tests. */
    private static final boolean OPAC_LOADED = detectOpacLoaded();

    private static boolean detectOpacLoaded() {
        try {
            return FabricLoader.getInstance().isModLoaded(MOD_ID);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static volatile boolean bindAttempted;
    private static volatile PartyApi partyApi;

    private static volatile boolean protectionBindAttempted;
    private static volatile ProtectionApi protectionApi;

    private static final class PartyApi {
        final MethodHandle apiGet;
        final MethodHandle getPartyManager;
        final MethodHandle getPartyByMember;
        final MethodHandle partyGetId;
        final MethodHandle partyIsAlly;

        PartyApi(ClassLoader loader) throws Throwable {
            Class<?> api = Class.forName(API_CLASS, false, loader);
            this.apiGet = handle(api.getMethod("get", MinecraftServer.class));
            this.getPartyManager = handle(api.getMethod("getPartyManager"));

            Class<?> manager = Class.forName(
                    "xaero.pac.common.server.parties.party.api.IPartyManagerAPI", false, loader);
            this.getPartyByMember = handle(manager.getMethod("getPartyByMember", UUID.class));

            Class<?> party = Class.forName(
                    "xaero.pac.common.server.parties.party.api.IServerPartyAPI", false, loader);
            this.partyGetId = handle(party.getMethod("getId"));
            this.partyIsAlly = handle(party.getMethod("isAlly", UUID.class));
        }
    }

    private static final class ProtectionApi {
        final MethodHandle apiGet;
        final MethodHandle getChunkProtection;
        final MethodHandle onEntityPlaceBlock;
        final MethodHandle hasChunkAccess;
        final MethodHandle getServerClaimsManager;
        final MethodHandle claimsGet;

        ProtectionApi(ClassLoader loader) throws Throwable {
            Class<?> api = Class.forName(API_CLASS, false, loader);
            this.apiGet = handle(api.getMethod("get", MinecraftServer.class));
            this.getChunkProtection = handle(api.getMethod("getChunkProtection"));
            this.getServerClaimsManager = handle(api.getMethod("getServerClaimsManager"));

            Class<?> protection = Class.forName(
                    "xaero.pac.common.server.claims.protection.api.IChunkProtectionAPI",
                    false, loader);
            this.onEntityPlaceBlock = handle(protection.getMethod("onEntityPlaceBlock",
                    net.minecraft.world.level.block.state.BlockState.class,
                    net.minecraft.world.entity.Entity.class,
                    ServerLevel.class,
                    BlockPos.class));
            this.hasChunkAccess = handle(protection.getMethod("hasChunkAccess",
                    net.minecraft.world.entity.Entity.class,
                    Identifier.class, int.class, int.class));

            Class<?> claims = Class.forName(
                    "xaero.pac.common.server.claims.api.IServerClaimsManagerAPI", false, loader);
            this.claimsGet = handle(claims.getMethod("get", Identifier.class, int.class, int.class));
        }
    }

    private OpacPartyCompat() {
    }

    /**
     * @return true when both players belong to the exact same OPAC party or the
     *         two parties are mutual allies. Always {@code false} when OPAC is
     *         absent, the API moved, or either player is party-less.
     */
    public static boolean areSameOrAllyParty(MinecraftServer server, UUID a, UUID b) {
        if (server == null || a == null || b == null) return false;
        if (!OPAC_LOADED) return false;
        if (a.equals(b)) return true;
        PartyApi api = bindParty();
        if (api == null) return false;
        try {
            Object serverApi = api.apiGet.invoke(server);
            if (serverApi == null) return false;
            Object manager = api.getPartyManager.invoke(serverApi);
            if (manager == null) return false;
            Object partyA = api.getPartyByMember.invoke(manager, a);
            if (partyA == null) return false;
            Object partyB = api.getPartyByMember.invoke(manager, b);
            if (partyB == null) return false;

            Object idA = api.partyGetId.invoke(partyA);
            Object idB = api.partyGetId.invoke(partyB);
            if (idA != null && idA.equals(idB)) return true;
            if (idB == null || idA == null) return false;

            boolean aAlliesB = (boolean) api.partyIsAlly.invoke(partyA, idB);
            boolean bAlliesA = (boolean) api.partyIsAlly.invoke(partyB, idA);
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
        return isTrustedOrAlly(a, b, true);
    }

    /**
     * Variant for callers that have already checked
     * {@link #areSameOrAllyParty(MinecraftServer, UUID, UUID)} for the same
     * pair, so the party-manager lookup is not performed twice.
     */
    public static boolean isTrustedOrAllyAssumingNotParty(ServerPlayer a, ServerPlayer b) {
        return isTrustedOrAlly(a, b, false);
    }

    private static boolean isTrustedOrAlly(ServerPlayer a, ServerPlayer b, boolean checkParty) {
        if (a == null || b == null) return false;
        UUID idA = a.getUUID();
        UUID idB = b.getUUID();
        if (idA.equals(idB)) return true;
        if (!OPAC_LOADED) return false;
        MinecraftServer server = null;
        try {
            server = a.level() == null ? null : a.level().getServer();
        } catch (Throwable ignored) {
        }
        if (server == null) return false;
        if (checkParty && areSameOrAllyParty(server, idA, idB)) return true;
        ProtectionApi api = bindProtection();
        if (api == null) return false;
        try {
            ServerLevel level = b.level() instanceof ServerLevel sl ? sl : null;
            if (level == null) return false;
            Object serverApi = api.apiGet.invoke(server);
            if (serverApi == null) return false;
            Object protection = api.getChunkProtection.invoke(serverApi);
            Object claims = api.getServerClaimsManager.invoke(serverApi);
            if (protection == null || claims == null) return false;

            Identifier dimension = level.dimension().identifier();
            BlockPos pos = b.blockPosition();
            int chunkX = pos.getX() >> 4;
            int chunkZ = pos.getZ() >> 4;
            Object claim = api.claimsGet.invoke(claims, dimension, chunkX, chunkZ);
            if (claim == null) return false;
            return (boolean) api.hasChunkAccess.invoke(
                    protection, a, dimension, chunkX, chunkZ);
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
        if (!OPAC_LOADED) return true;
        ProtectionApi api = bindProtection();
        if (api == null) return false;
        try {
            MinecraftServer server = level.getServer();
            if (server == null && player.level() != null) server = player.level().getServer();
            if (server == null) return false;
            Object serverApi = api.apiGet.invoke(server);
            if (serverApi == null) return false;
            Object protection = api.getChunkProtection.invoke(serverApi);
            if (protection == null) return false;
            // Null BlockState asks OPAC to run its generic claim block-access
            // check without triggering block-item use restrictions. OPAC
            // returns true when the action is protected/denied.
            boolean denied = (boolean) api.onEntityPlaceBlock.invoke(
                    protection, (Object) null, player, level, pos);
            return !denied;
        } catch (Throwable ignored) {
            // OPAC is loaded, so a reflection failure must fail closed.
            return false;
        }
    }

    /** @return true only when the OPAC API bound successfully (diagnostics). */
    public static boolean isAvailable() {
        return OPAC_LOADED && bindParty() != null;
    }

    private static PartyApi bindParty() {
        if (bindAttempted) return partyApi;
        synchronized (OpacPartyCompat.class) {
            if (!bindAttempted) {
                bindAttempted = true;
                try {
                    partyApi = new PartyApi(OpacPartyCompat.class.getClassLoader());
                } catch (Throwable t) {
                    partyApi = null;
                }
            }
            return partyApi;
        }
    }

    private static ProtectionApi bindProtection() {
        if (protectionBindAttempted) return protectionApi;
        synchronized (OpacPartyCompat.class) {
            if (!protectionBindAttempted) {
                protectionBindAttempted = true;
                try {
                    protectionApi = new ProtectionApi(OpacPartyCompat.class.getClassLoader());
                } catch (Throwable t) {
                    protectionApi = null;
                }
            }
            return protectionApi;
        }
    }

    private static MethodHandle handle(Method method) throws ReflectiveOperationException {
        try {
            return MethodHandles.publicLookup().unreflect(method);
        } catch (IllegalAccessException | RuntimeException publicFailure) {
            try {
                if (method.trySetAccessible()) {
                    return MethodHandles.lookup().unreflect(method);
                }
            } catch (IllegalAccessException | RuntimeException ignored) {
                // Fall through to private lookup on the declaring class.
            }
            return MethodHandles.privateLookupIn(
                    method.getDeclaringClass(), MethodHandles.lookup()).unreflect(method);
        }
    }
}
