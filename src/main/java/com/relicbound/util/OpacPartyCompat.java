package com.relicbound.util;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;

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
 * xaero.pac.common.server.parties.party.api.IPartyManagerAPI
 *     public IServerPartyAPI getPartyByMember(UUID)
 * xaero.pac.common.server.parties.party.api.IServerPartyAPI
 *     public UUID getId()
 *     public boolean isAlly(UUID)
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
}
