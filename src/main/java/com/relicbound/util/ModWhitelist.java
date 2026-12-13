package com.relicbound.util;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Pure client-mod-verification logic, split out of
 * {@code RelicboundMod#verifyClientMods} so it can be unit tested without
 * booting Minecraft or Fabric Loader.
 *
 * <p>Semantics:</p>
 * <ul>
 *   <li>Blacklisted mods are always rejected (substring match for freecam /
 *       xray, exact match otherwise).</li>
 *   <li>In strict mode {@code allowedModIds} is an <b>allowlist</b>: a client
 *       may send a <b>subset</b> of it (for example a player who left the
 *       optional AmbientSounds out) and still be accepted, but any mod id that
 *       is not on the list is rejected.</li>
 *   <li>In strict mode {@code allowedJarHashes} is likewise an allowlist of
 *       SHA-256 hashes; a client that omits the hash list entirely is
 *       rejected (otherwise the whitelist would be trivially bypassed).</li>
 * </ul>
 */
public final class ModWhitelist {
    private ModWhitelist() {
    }

    /**
     * Strict core Fabric ids. A blanket {@code startsWith("fabric")} used to
     * accept any cheat mod whose id happened to begin with "fabric" (for
     * example {@code fabricutils} or {@code fabriccheat}).
     */
    private static final Set<String> FABRIC_CORE_IDS = Set.of(
            "fabric",
            "fabric-api",
            "fabricloader",
            "fabric-loader",
            "fabric-language-kotlin",
            "fabric-api-base",
            "fabric-api-deprecated",
            "fabric-api-lookup-api-v1",
            "fabric-renderer-indigo",
            "fabric-rendering-fluids-v1",
            "fabric-rendering-v0",
            "fabric-rendering-v1",
            "fabric-key-binding-api-v1",
            "fabric-keybindings-v0",
            "fabric-loader-0.15",
            "fabric-loader-0.16"
    );

    /** Fabric API module ids end in an API version, e.g. fabric-lifecycle-events-v1. */
    private static final Pattern FABRIC_API_MODULE =
            Pattern.compile("^fabric-[a-z0-9][a-z0-9-]*-v\\d+$");

    /** Built-in ids that are always tolerated in strict mode. */
    static boolean isAlwaysAllowedModId(String modId) {
        if (modId == null) return false;
        return modId.equals("minecraft")
                || modId.equals("java")
                || modId.equals("mixinextras")
                || modId.equals("relicbound")
                || isFabricModId(modId);
    }

    /**
     * Only real Fabric Loader / Fabric API module ids are exempt from the
     * config allowlist. Arbitrary ids such as {@code fabricutils} are not.
     */
    static boolean isFabricModId(String modId) {
        if (modId == null) return false;
        return FABRIC_CORE_IDS.contains(modId)
                || FABRIC_API_MODULE.matcher(modId).matches();
    }

    /**
     * Evaluates a client handshake.
     *
     * @return an empty list when the client is accepted, otherwise one
     *         human-readable mismatch entry per problem (already de-duplicated
     *         and sorted where it makes sense).
     */
    public static List<String> evaluate(List<String> clientModIds,
                                        List<String> clientJarHashes,
                                        List<String> blockedModIds,
                                        List<String> allowedModIds,
                                        List<String> allowedJarHashes,
                                        boolean strictWhitelistMode) {
        List<String> mismatches = new ArrayList<>();
        List<String> modIds = clientModIds == null ? List.of() : clientModIds;

        // 1. Always reject blacklisted mods (Freecam, X-Ray, hacked clients).
        if (blockedModIds != null) {
            for (String modId : modIds) {
                if (modId == null) continue;
                String low = modId.toLowerCase(Locale.ROOT);
                for (String blocked : blockedModIds) {
                    if (blocked == null) continue;
                    if (low.equals(blocked.toLowerCase(Locale.ROOT))
                            || low.contains("freecam") || low.contains("xray")) {
                        mismatches.add("blocked mod: " + modId);
                        break;
                    }
                }
            }
        }

        // 2. Optional strict whitelist mode (mod IDs + JAR SHA-256 hashes).
        if (strictWhitelistMode) {
            if (allowedModIds != null && !allowedModIds.isEmpty()) {
                Set<String> allowed = new HashSet<>(allowedModIds);
                for (String modId : modIds) {
                    if (modId == null || isAlwaysAllowedModId(modId)) continue;
                    if (!allowed.contains(modId)) {
                        mismatches.add("mod not whitelisted: " + modId);
                    }
                }
            }
            if (allowedJarHashes != null && !allowedJarHashes.isEmpty()) {
                Set<String> allowedHashes = new HashSet<>(allowedJarHashes);
                Set<String> unapproved = new TreeSet<>();
                if (clientJarHashes == null || clientJarHashes.isEmpty()) {
                    // A hash whitelist is only meaningful if the client actually
                    // sent hashes. Treating an omitted list as "nothing bad" was
                    // a trivial strict-whitelist bypass.
                    mismatches.add("no client JAR hashes sent");
                } else {
                    for (String hash : clientJarHashes) {
                        if (hash == null) {
                            mismatches.add("empty client JAR hash");
                        } else if (!allowedHashes.contains(hash)) {
                            unapproved.add(hash);
                        }
                    }
                }
                for (String hash : unapproved) {
                    mismatches.add("unapproved JAR: " + shortHash(hash));
                }
            }
        }

        return mismatches;
    }

    /** Shortened hash used in kick messages. */
    public static String shortHash(String hash) {
        if (hash == null) return "?";
        return hash.length() <= 16 ? hash : hash.substring(0, 16) + "...";
    }
}
