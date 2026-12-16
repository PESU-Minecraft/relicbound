package com.relicbound.util;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Pure client-mod-verification logic, split out of
 * {@code RelicboundMod#verifyClientMods} so it can be unit tested without
 * booting Minecraft or Fabric Loader.
 *
 * <p><b>Option A (default):</b> a three-layer handshake.</p>
 * <ol>
 *   <li><b>Core integrity</b> ({@code requireCoreJarIntegrity}): every required
 *       core mod id must be present and every core-owned JAR must match a
 *       pinned SHA-256. This runs regardless of {@code strictWhitelistMode},
 *       so Lunar/Prism players may add extra client-side mods as long as the
 *       official core (Relicbound + map/combat/party mods) is untouched.</li>
 *   <li><b>Blacklist</b> (always enforced): mod ids, JAR owners and JAR
 *       filenames are checked against {@code blockedModIds} plus built-in
 *       cheat tokens, so a Wurst JAR whose {@code fabric.mod.json} claims a
 *       harmless id is still rejected.</li>
 *   <li><b>Audit</b> ({@link #collectAuditReport}): accepted clients that bring
 *       extra mods/JARs are logged for OPs instead of being kicked.</li>
 * </ol>
 *
 * <p><b>Strict mode</b> ({@code strictWhitelistMode=true}) keeps the original
 * Wave 1A behaviour: {@code allowedModIds} is an allowlist (clients may send a
 * subset), {@code allowedJarHashes} is a pinned allowlist and an omitted hash
 * list is rejected. {@code allowedOptionalModIds} remains a narrow escape hatch
 * for an explicitly trusted optional mod whose hash is not pinned.</p>
 */
public final class ModWhitelist {
    private static final Logger LOGGER = LoggerFactory.getLogger("relicbound-modcheck");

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

    /**
     * Ids that must always keep SHA-256 verification: the loader, vanilla,
     * Fabric API and Relicbound itself. They may never be waived by listing
     * them in {@code allowedOptionalModIds}.
     */
    private static final Set<String> PROTECTED_CORE_IDS = Set.of(
            "relicbound",
            "minecraft",
            "java",
            "fabricloader",
            "fabric-loader",
            "fabric-api",
            "fabric",
            "mixinextras"
    );

    /** Owners that can never legitimise an unpinned optional JAR. */
    private static final Set<String> FORBIDDEN_JAR_OWNERS = Set.of(
            "relicbound",
            "minecraft",
            "java",
            "fabricloader",
            "fabric-loader",
            "fabric-api",
            "fabric"
    );

    /**
     * Built-in cheat tokens that are always rejected, even when an operator
     * forgets to add them to {@code blockedModIds}. They are matched exactly
     * against mod ids/owners and as substrings of lowercased JAR filenames
     * (so {@code Wurst-Client-26.2.jar} is caught).
     */
    private static final Set<String> CHEAT_TOKENS = Set.of(
            "freecam", "xray", "x-ray", "meteor-client", "wurst", "aristois",
            "baritone", "liquidbounce", "seedcracker", "chestesp", "entityesp",
            "playeresp", "bleachhack", "rusherhack", "killaura",
            "triggerbot", "autoclicker", "auto-clicker",
            "doabarrelroll"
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
     * Audit result for an accepted Option A client: mod ids and JAR labels that
     * are not part of the official pack. An empty report means a pristine pack.
     */
    public record AuditReport(List<String> extraModIds, List<String> extraJars) {
        public AuditReport {
            extraModIds = extraModIds == null ? List.of() : List.copyOf(extraModIds);
            extraJars = extraJars == null ? List.of() : List.copyOf(extraJars);
        }

        public boolean isEmpty() {
            return extraModIds.isEmpty() && extraJars.isEmpty();
        }
    }

    /** Backwards-compatible 6-arg entry point (no optional-mod support). */
    public static List<String> evaluate(List<String> clientModIds,
                                        List<String> clientJarHashes,
                                        List<String> blockedModIds,
                                        List<String> allowedModIds,
                                        List<String> allowedJarHashes,
                                        boolean strictWhitelistMode) {
        return evaluate(clientModIds, clientJarHashes, List.of(), List.of(),
                blockedModIds, allowedModIds, List.of(), List.of(),
                allowedJarHashes, strictWhitelistMode, false);
    }

    /** Backwards-compatible 8-arg entry point (no filenames / core layer). */
    public static List<String> evaluate(List<String> clientModIds,
                                        List<String> clientJarHashes,
                                        List<String> clientJarOwners,
                                        List<String> blockedModIds,
                                        List<String> allowedModIds,
                                        List<String> allowedOptionalModIds,
                                        List<String> allowedJarHashes,
                                        boolean strictWhitelistMode) {
        return evaluate(clientModIds, clientJarHashes, clientJarOwners, List.of(),
                blockedModIds, allowedModIds, allowedOptionalModIds, List.of(),
                allowedJarHashes, strictWhitelistMode, false);
    }

    /**
     * Full Option A evaluation.
     *
     * @return an empty list when the client is accepted, otherwise one
     *         human-readable mismatch entry per problem (de-duplicated, with
     *         blacklist hits short-circuiting before core/strict checks).
     */
    public static List<String> evaluate(List<String> clientModIds,
                                        List<String> clientJarHashes,
                                        List<String> clientJarOwners,
                                        List<String> clientJarNames,
                                        List<String> blockedModIds,
                                        List<String> allowedModIds,
                                        List<String> allowedOptionalModIds,
                                        List<String> requiredCoreModIds,
                                        List<String> allowedJarHashes,
                                        boolean strictWhitelistMode,
                                        boolean requireCoreJarIntegrity) {
        List<String> mismatches = new ArrayList<>();
        List<String> modIds = clientModIds == null ? List.of() : clientModIds;
        List<String> owners = clientJarOwners == null ? List.of() : clientJarOwners;
        List<String> names = clientJarNames == null ? List.of() : clientJarNames;
        Set<String> blocked = lowercaseSet(blockedModIds);

        // ------------------------------------------------------------------
        // Layer 2 — blacklist (always enforced). Reject immediately.
        // ------------------------------------------------------------------
        for (String modId : modIds) {
            if (modId == null) continue;
            String low = modId.toLowerCase(Locale.ROOT);
            if (isBlacklisted(low, blocked)) {
                mismatches.add("blocked mod: " + modId);
            }
        }
        for (String rawOwners : owners) {
            if (rawOwners == null || rawOwners.isBlank()) continue;
            for (String rawOwner : rawOwners.split(",")) {
                String low = rawOwner.trim().toLowerCase(Locale.ROOT);
                if (low.isEmpty()) continue;
                if (isBlacklisted(low, blocked)) {
                    mismatches.add("blocked mod: " + rawOwner.trim());
                }
            }
        }
        for (String rawName : names) {
            String label = cleanJarName(rawName);
            if (label.isEmpty()) continue;
            if (isBlacklistedJarName(label, blocked)) {
                mismatches.add("blocked JAR: " + rawName.trim());
            }
        }
        if (!mismatches.isEmpty()) {
            return dedupe(mismatches);
        }

        // Parallel JAR arrays must line up when a client actually sends them,
        // otherwise a malicious payload could pad hashes but omit owners/names
        // (or vice versa) to dodge blacklist or core-integrity attribution.
        int hashCount = clientJarHashes == null ? 0 : clientJarHashes.size();
        if (!owners.isEmpty() && owners.size() != hashCount) {
            mismatches.add("JAR owner list size (" + owners.size()
                    + ") does not match hash list size (" + hashCount + ")");
        }
        if (!names.isEmpty() && names.size() != hashCount) {
            mismatches.add("JAR name list size (" + names.size()
                    + ") does not match hash list size (" + hashCount + ")");
        }
        if (!mismatches.isEmpty()) {
            return dedupe(mismatches);
        }

        // ------------------------------------------------------------------
        // Layer 1 — core integrity (independent of strict mode).
        // ------------------------------------------------------------------
        Set<String> allowedHashes = hashSet(allowedJarHashes);
        if (requireCoreJarIntegrity) {
            if (allowedHashes.isEmpty()) {
                // Fail closed: an operator enabling core integrity without any
                // pinned hashes must not silently downgrade to "accept all".
                LOGGER.error("Configuration error: requireCoreJarIntegrity is enabled "
                        + "but allowedJarHashes is empty; rejecting client verification.");
                mismatches.add("server configuration error: allowedJarHashes is empty "
                        + "while core JAR integrity is enabled");
            } else if (clientJarHashes == null || clientJarHashes.isEmpty()) {
                mismatches.add("no client JAR hashes sent");
            } else {
                evaluateCoreIntegrity(clientModIds, clientJarHashes, owners, names,
                        requiredCoreModIds, allowedHashes, mismatches);
            }
        }

        // ------------------------------------------------------------------
        // Strict mode — existing Wave 1A allowlists.
        // ------------------------------------------------------------------
        if (strictWhitelistMode) {
            evaluateStrict(modIds, clientJarHashes, owners, blocked, allowedModIds,
                    allowedOptionalModIds, allowedJarHashes, mismatches);
        }

        return dedupe(mismatches);
    }

    private static void evaluateCoreIntegrity(List<String> clientModIds,
                                              List<String> clientJarHashes,
                                              List<String> owners,
                                              List<String> names,
                                              List<String> requiredCoreModIds,
                                              Set<String> allowedHashes,
                                              List<String> mismatches) {
        Set<String> reqCore = lowercaseSet(requiredCoreModIds);
        reqCore.add("relicbound");
        Set<String> clientIds = lowercaseSet(clientModIds);

        // 1) Every required core mod id must be loaded.
        for (String id : new TreeSet<>(reqCore)) {
            if (!clientIds.contains(id)) {
                mismatches.add("missing required mod: " + id);
            }
        }

        // 2) At least one Relicbound-owned JAR must match a pinned hash.
        boolean relicboundVerified = false;
        for (int i = 0; i < clientJarHashes.size(); i++) {
            String hash = clientJarHashes.get(i);
            Set<String> jarOwners = ownersAt(owners, i);
            if (jarOwners.contains("relicbound") && hash != null && allowedHashes.contains(hash)) {
                relicboundVerified = true;
                break;
            }
        }
        if (!relicboundVerified) {
            mismatches.add("unverified relicbound JAR");
        }

        // 3) Every JAR owned by Relicbound or a required core mod must be pinned.
        for (int i = 0; i < clientJarHashes.size(); i++) {
            Set<String> jarOwners = ownersAt(owners, i);
            boolean coreJar = jarOwners.contains("relicbound");
            if (!coreJar) {
                for (String owner : jarOwners) {
                    if (reqCore.contains(owner)) {
                        coreJar = true;
                        break;
                    }
                }
            }
            if (!coreJar) continue;
            String hash = clientJarHashes.get(i);
            if (hash != null && allowedHashes.contains(hash)) continue;
            mismatches.add("modified core JAR: " + jarLabel(names, i, hash)
                    + " (" + String.join(",", new TreeSet<>(jarOwners)) + ")");
        }
    }

    private static void evaluateStrict(List<String> modIds,
                                       List<String> clientJarHashes,
                                       List<String> owners,
                                       Set<String> blocked,
                                       List<String> allowedModIds,
                                       List<String> allowedOptionalModIds,
                                       List<String> allowedJarHashes,
                                       List<String> mismatches) {
        Set<String> allowedCore = lowercaseSet(allowedModIds);
        Set<String> allowedOpt = optionalSet(allowedOptionalModIds, allowedCore);

        if (!allowedCore.isEmpty()) {
            for (String modId : modIds) {
                if (modId == null) continue;
                String low = modId.toLowerCase(Locale.ROOT);
                if (isAlwaysAllowedModId(low)
                        || allowedCore.contains(low)
                        || allowedOpt.contains(low)) {
                    continue;
                }
                mismatches.add("mod not whitelisted: " + modId);
            }
        }

        if (allowedJarHashes != null && !allowedJarHashes.isEmpty()) {
            Set<String> allowedHashes = hashSet(allowedJarHashes);
            if (clientJarHashes == null || clientJarHashes.isEmpty()) {
                // A hash whitelist is only meaningful if the client actually
                // sent hashes. Treating an omitted list as "nothing bad" was
                // a trivial strict-whitelist bypass.
                mismatches.add("no client JAR hashes sent");
            } else {
                for (int i = 0; i < clientJarHashes.size(); i++) {
                    String hash = clientJarHashes.get(i);
                    if (hash == null) {
                        mismatches.add("empty client JAR hash");
                        continue;
                    }
                    if (allowedHashes.contains(hash)) continue;
                    Set<String> jarOwners = ownersAt(owners, i);
                    if (isOptionalJarWaived(jarOwners, allowedCore, allowedOpt, blocked)) {
                        // Explicitly trusted optional mod JAR: its SHA-256
                        // is intentionally not pinned to a pack release.
                        continue;
                    }
                    mismatches.add("unapproved JAR: " + shortHash(hash));
                }
            }
        }
    }

    /**
     * Layer 3 — audit helper. Lists accepted client mod ids and JAR labels that
     * are not part of the official pack, so OPs can see Lunar/ReplayMod/etc.
     * additions without kicking the player. Results are sorted and distinct.
     */
    public static AuditReport collectAuditReport(List<String> clientModIds,
                                                 List<String> clientJarHashes,
                                                 List<String> clientJarOwners,
                                                 List<String> clientJarNames,
                                                 List<String> allowedModIds,
                                                 List<String> allowedOptionalModIds,
                                                 List<String> allowedJarHashes) {
        Set<String> allowedCore = lowercaseSet(allowedModIds);
        Set<String> allowedOpt = lowercaseSet(allowedOptionalModIds);
        Set<String> extraMods = new TreeSet<>();
        if (clientModIds != null) {
            for (String modId : clientModIds) {
                if (modId == null) continue;
                String low = modId.trim().toLowerCase(Locale.ROOT);
                if (low.isEmpty()) continue;
                if (isAlwaysAllowedModId(low)
                        || allowedCore.contains(low)
                        || allowedOpt.contains(low)) {
                    continue;
                }
                extraMods.add(low);
            }
        }

        Set<String> allowedHashes = hashSet(allowedJarHashes);
        Set<String> extraJars = new TreeSet<>();
        if (clientJarHashes != null) {
            List<String> owners = clientJarOwners == null ? List.of() : clientJarOwners;
            List<String> names = clientJarNames == null ? List.of() : clientJarNames;
            for (int i = 0; i < clientJarHashes.size(); i++) {
                String hash = clientJarHashes.get(i);
                if (hash == null || hash.isBlank()) continue;
                if (allowedHashes.contains(hash)) continue;
                extraJars.add(jarLabel(names, i, hash));
            }
        }
        return new AuditReport(new ArrayList<>(extraMods), new ArrayList<>(extraJars));
    }

    /**
     * Optional mods that are actually present on the client, sorted and
     * lowercased. Core / always-allowed ids are never reported as "used
     * optional" so the verification log only names true additions.
     */
    public static List<String> extractUsedOptionalModIds(List<String> clientModIds,
                                                         List<String> allowedModIds,
                                                         List<String> allowedOptionalModIds) {
        Set<String> allowedCore = lowercaseSet(allowedModIds);
        Set<String> allowedOpt = optionalSet(allowedOptionalModIds, allowedCore);
        Set<String> used = new TreeSet<>();
        if (clientModIds == null || allowedOpt.isEmpty()) return new ArrayList<>();
        for (String modId : clientModIds) {
            if (modId == null) continue;
            String low = modId.toLowerCase(Locale.ROOT);
            if (!allowedOpt.contains(low)) continue;
            if (allowedCore.contains(low) || isAlwaysAllowedModId(low)) continue;
            used.add(low);
        }
        return new ArrayList<>(used);
    }

    private static Set<String> ownersAt(List<String> clientJarOwners, int index) {
        if (clientJarOwners == null || index < 0 || index >= clientJarOwners.size()) {
            return Set.of();
        }
        String raw = clientJarOwners.get(index);
        if (raw == null || raw.isBlank()) return Set.of();
        Set<String> owners = new HashSet<>();
        for (String part : raw.split(",")) {
            String low = part.trim().toLowerCase(Locale.ROOT);
            if (!low.isEmpty()) owners.add(low);
        }
        return owners;
    }

    /** "{@code <filename> (<shortHash>)}" when a filename was sent, else the short hash. */
    private static String jarLabel(List<String> names, int index, String hash) {
        if (names != null && index >= 0 && index < names.size()) {
            String name = names.get(index);
            if (name != null && !name.isBlank()) {
                return name.trim() + " (" + shortHash(hash) + ")";
            }
        }
        return shortHash(hash);
    }

    /**
     * An unpinned optional JAR may skip the SHA-256 pin only when at least one
     * owner is explicitly trusted <em>and</em> every other owner is a benign
     * nested library. Anything else (Relicbound, a core pack mod, a blacklisted
     * id or an unknown mod) keeps the JAR rejected.
     */
    private static boolean isOptionalJarWaived(Set<String> owners,
                                               Set<String> allowedCore,
                                               Set<String> allowedOpt,
                                               Set<String> blocked) {
        if (owners.isEmpty()) return false;
        boolean hasTrustedOptional = false;
        for (String owner : owners) {
            if (FORBIDDEN_JAR_OWNERS.contains(owner)) return false;
            if (allowedCore.contains(owner)) return false;
            if (isBlacklisted(owner, blocked)) return false;
            if (allowedOpt.contains(owner)) {
                hasTrustedOptional = true;
                continue;
            }
            if (isBenignNestedOwner(owner)) continue;
            return false;
        }
        return hasTrustedOptional;
    }

    /**
     * Libraries nested via JiJ inside a legitimate optional mod (Fabric API
     * modules, MixinExtras, fabric-language-kotlin). Core loader ids are
     * excluded: they must always be hash-pinned.
     */
    private static boolean isBenignNestedOwner(String owner) {
        if (owner == null) return false;
        if (FORBIDDEN_JAR_OWNERS.contains(owner)) return false;
        if (owner.startsWith("fabric-loader")) return false;
        return owner.equals("mixinextras") || isFabricModId(owner);
    }

    private static boolean isBlacklisted(String low, Set<String> blocked) {
        if (low == null || low.isEmpty()) return false;
        if (low.contains("freecam") || low.contains("xray")) return true;
        if (CHEAT_TOKENS.contains(low)) return true;
        for (String token : CHEAT_TOKENS) {
            if (token.length() >= 4 && low.contains(token)) return true;
        }
        return blocked.contains(low);
    }

    /**
     * Filename blacklist: exact hit on a blocked id/cheat token, or a cheat
     * token appearing as a substring of the lowercased, {@code .jar}-stripped
     * filename. This catches {@code Wurst-Client-26.2.jar} even when its
     * bundled {@code fabric.mod.json} claims a harmless mod id.
     */
    private static boolean isBlacklistedJarName(String name, Set<String> blocked) {
        if (name == null || name.isEmpty()) return false;
        if (blocked.contains(name) || CHEAT_TOKENS.contains(name)) return true;
        for (String token : CHEAT_TOKENS) {
            if (token.length() >= 4 && name.contains(token)) return true;
        }
        for (String token : blocked) {
            if (token != null && token.length() >= 4 && name.contains(token)) return true;
        }
        return false;
    }

    /** Lowercased filename without a trailing {@code .jar}. */
    private static String cleanJarName(String rawName) {
        if (rawName == null) return "";
        String low = rawName.trim().toLowerCase(Locale.ROOT);
        if (low.endsWith(".jar")) {
            low = low.substring(0, low.length() - 4);
        }
        return low;
    }

    private static Set<String> lowercaseSet(List<String> values) {
        Set<String> out = new HashSet<>();
        if (values == null) return out;
        for (String value : values) {
            if (value == null) continue;
            String low = value.trim().toLowerCase(Locale.ROOT);
            if (!low.isEmpty()) out.add(low);
        }
        return out;
    }

    private static Set<String> hashSet(List<String> values) {
        Set<String> out = new HashSet<>();
        if (values == null) return out;
        for (String value : values) {
            if (value != null && !value.isBlank()) out.add(value);
        }
        return out;
    }

    private static List<String> dedupe(List<String> values) {
        return new ArrayList<>(new LinkedHashSet<>(values));
    }

    /**
     * Lowercased optional allowlist with every protected id stripped:
     * Relicbound, all core pack mods and the built-in loader/vanilla ids can
     * never be waived through {@code allowedOptionalModIds}.
     */
    private static Set<String> optionalSet(List<String> allowedOptionalModIds,
                                           Set<String> allowedCore) {
        Set<String> out = new HashSet<>();
        if (allowedOptionalModIds == null) return out;
        for (String value : allowedOptionalModIds) {
            if (value == null) continue;
            String low = value.trim().toLowerCase(Locale.ROOT);
            if (low.isEmpty()) continue;
            if (PROTECTED_CORE_IDS.contains(low)) continue;
            if (allowedCore.contains(low)) continue;
            out.add(low);
        }
        return out;
    }

    /** Shortened hash used in kick messages and audit labels. */
    public static String shortHash(String hash) {
        if (hash == null) return "?";
        return hash.length() <= 16 ? hash : hash.substring(0, 16) + "...";
    }
}
