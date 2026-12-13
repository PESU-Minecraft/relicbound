package com.relicbound;
import com.relicbound.client.ArchitectClientState;
import com.relicbound.client.ArchitectScreen;
import com.relicbound.quest.QuestScreen;
import com.relicbound.relic.RelicboundItems;
import com.relicbound.relic.RelicManager;
import com.relicbound.net.RelicboundHudPayload;
import com.relicbound.net.QuestSyncPayload;
import com.relicbound.net.ArchitectSyncPayload;
import com.relicbound.net.ZephyrDashPayload;
import com.relicbound.net.ArchitectActionPayload;
import com.relicbound.net.QuestActionPayload;
import com.relicbound.net.ModCheckAckPayload;
import com.relicbound.net.ModCheckPayload;
import com.relicbound.util.ModCheckRetryPolicy;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class RelicboundClientMod implements ClientModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger("relicbound-client");

    private static RelicboundHudPayload currentHud = emptyHud();
    private static String previousEventKind = "";
    private static KeyMapping relicActionKey;
    private static KeyMapping openQuestsKey;
    private static boolean wasJumpDown = false;
    private static boolean canDoubleJump = false;
    private static boolean releasedInAir = false;

    /** Handshake state shared between the hashing worker and the client tick. */
    private static volatile ModCheckPayload modCheckPayload;
    private static volatile boolean modCheckAcked = false;
    private static volatile boolean modCheckPreparing = false;
    private static long modCheckNextAttemptAt = 0L;
    private static int modCheckAttempts = 0;
    private static long modCheckChannelWarnAt = 0L;

    /** Client-side cache so a 64-mod pack is not re-hashed on every reconnect. */
    private record JarHash(long size, long mtime, String hash) {
    }

    private static final java.util.Map<String, JarHash> JAR_HASH_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static RelicboundHudPayload emptyHud() {
        return new RelicboundHudPayload("", "", "", "", 0, 0, "", 0, 0, "", "");
    }

    @Override
    public void onInitializeClient() {
        relicActionKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.relicbound.relic_action", GLFW.GLFW_KEY_R, KeyMapping.Category.GAMEPLAY));
        openQuestsKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.relicbound.open_quests", GLFW.GLFW_KEY_J, KeyMapping.Category.GAMEPLAY));

        ClientPlayNetworking.registerGlobalReceiver(RelicboundHudPayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                Minecraft mc = context.client();
                // Only latch the event kind once a player exists, otherwise the
                // join-time atmosphere cue would be consumed before it can play.
                if (mc.player != null) {
                    String kind = payload.eventKind() == null ? "" : payload.eventKind();
                    if (!kind.equals(previousEventKind)) {
                        playAtmosphereCue(mc, kind);
                        previousEventKind = kind;
                    }
                }
                currentHud = payload;
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(QuestSyncPayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                QuestScreen.updateEntries(payload.entries());
                Minecraft mc = context.client();
                if (payload.open()) {
                    if (mc.gui.screen() instanceof QuestScreen qs) {
                        qs.onSync();
                    } else {
                        // MC 26.2: setScreenAndShow() calls a synchronous
                        // renderFrame(false), which leaves hudVisible=false mid-tick
                        // and corrupts GUI/HUD state with Sodium/Iris/ImmediatelyFast.
                        // In-game screens must go through Gui#setScreen.
                        mc.gui.setScreen(new QuestScreen());
                    }
                } else if (mc.gui.screen() instanceof QuestScreen qs) {
                    qs.onSync();
                }
            });
        });

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            startModCheckHandshake();
        });

        ClientPlayNetworking.registerGlobalReceiver(ModCheckAckPayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                if (modCheckAcked) return;
                modCheckAcked = true;
                LOGGER.info("[AntiCheat] Server acknowledged client mod check after {} attempt(s); retries stopped.",
                        modCheckAttempts);
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(ArchitectSyncPayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                boolean changed = ArchitectClientState.set(payload);
                Minecraft mc = context.client();
                if (payload.open()) {
                    if (mc.gui.screen() instanceof ArchitectScreen screen) {
                        if (changed) screen.onSync();
                    } else {
                        // See the QuestScreen branch above: Gui#setScreen keeps
                        // HUD/world rendering state intact on MC 26.2.
                        mc.gui.setScreen(new ArchitectScreen());
                    }
                } else if (changed && mc.gui.screen() instanceof ArchitectScreen screen) {
                    screen.onSync();
                }
            });
        });

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            currentHud = emptyHud();
            previousEventKind = "";
            ArchitectClientState.set(ArchitectSyncPayload.empty());
            wasJumpDown = false;
            canDoubleJump = false;
            resetModCheckHandshake();
        });

        // True Double-Jump Wind Dash for Zephyr Boots (must release Space in mid-air first)
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null) return;
            boolean onGround = client.player.onGround();
            boolean jumpDown = client.options.keyJump.isDown();
            if (onGround) {
                canDoubleJump = true;
                releasedInAir = false;
            } else {
                if (!jumpDown) {
                    releasedInAir = true;
                } else if (!wasJumpDown && canDoubleJump && releasedInAir && !client.player.getAbilities().flying) {
                    if (client.player.getItemBySlot(EquipmentSlot.FEET).is(RelicboundItems.ZEPHYR_BOOTS)) {
                        canDoubleJump = false;
                        ClientPlayNetworking.send(new ZephyrDashPayload());
                    }
                }
            }
            wasJumpDown = jumpDown;
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null) return;
            while (relicActionKey.consumeClick()) {
                ClientPlayNetworking.send(new ArchitectActionPayload("relic_key"));
            }
            while (openQuestsKey.consumeClick()) {
                ClientPlayNetworking.send(new QuestActionPayload("open"));
            }
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> renderGhost(client));

        // Retry the mod-check handshake until the server explicitly acks it.
        // EasyAuth silently cancels serverbound custom payloads from players
        // who have not authenticated yet, so a single tick-0 send never
        // reaches the server.
        ClientTickEvents.END_CLIENT_TICK.register(RelicboundClientMod::tickModCheckHandshake);

        // Atmosphere is a separate background layer: added first, so it renders
        // beneath the hotbar, XP bar and boss bar and never tints them.
        HudElementRegistry.addFirst(
                Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "relicbound_atmosphere"),
                (graphics, deltaTracker) -> renderAtmosphere(
                        graphics, currentHud.eventKind(), graphics.guiWidth(), graphics.guiHeight())
        );

        HudElementRegistry.addLast(
                Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "relicbound_hud"),
                (graphics, deltaTracker) -> renderHud(graphics)
        );
    }

    private static void renderHud(GuiGraphicsExtractor g) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        RelicboundHudPayload hud = currentHud;
        boolean hasEvent = hud.eventTitle() != null && !hud.eventTitle().isEmpty();
        boolean hasRelic = hud.relicName() != null && !hud.relicName().isEmpty();

        Font font = mc.font;
        int screenW = g.guiWidth();
        int screenH = g.guiHeight();
        if (!hasEvent && !hasRelic) return;
        int pad = 6;
        // Anchor HUD cleanly in bottom-right (leaves top-left clear for Minimap & top-right clear!)
        int bottomY = screenH - 8;

        if (hasRelic) {
            boolean hasA1 = hud.ability1Name() != null && !hud.ability1Name().isEmpty();
            boolean hasA2 = hud.ability2Name() != null && !hud.ability2Name().isEmpty();
            boolean hasStatus = hud.status() != null && !hud.status().isEmpty();
            int abilityCount = (hasA1 ? 1 : 0) + (hasA2 ? 1 : 0);
            int h = 18 + abilityCount * 14 + (hasStatus ? 12 : 0) + 3;

            int w = Math.max(160, font.width(hud.relicName()) + pad * 2);
            if (hasStatus) w = Math.max(w, font.width(hud.status()) + pad * 2);
            if (hasA1) w = Math.max(w, font.width(hud.ability1Name()) + pad * 2 + 38);
            if (hasA2) w = Math.max(w, font.width(hud.ability2Name()) + pad * 2 + 38);

            int x = screenW - w - 8;
            int y = bottomY - h;
            g.fill(x, y, x + w, y + h, 0xAA101018);
            g.fill(x, y, x + 2, y + h, 0xFFBB66FF);
            g.text(font, hud.relicName(), x + pad, y + 4, 0xFFDDAAFF, true);

            int rowY = y + 17;
            if (hasA1) rowY = drawAbility(g, font, hud.ability1Name(), hud.ability1Cd(), hud.ability1Max(), x, rowY, w, pad);
            if (hasA2) rowY = drawAbility(g, font, hud.ability2Name(), hud.ability2Cd(), hud.ability2Max(), x, rowY, w, pad);
            if (hasStatus) {
                g.text(font, hud.status(), x + pad, rowY + 1, 0xFFB8B8C8, true);
            }
            bottomY = y - 5;
        }

        if (hasEvent) {
            int w = Math.max(font.width(hud.eventTitle()), font.width(hud.eventSubtitle())) + pad * 2;
            int x = screenW - w - 8;
            int h = hud.eventSubtitle().isEmpty() ? 18 : 29;
            int y = bottomY - h;
            g.fill(x, y, x + w, y + h, 0xAA101018);
            g.fill(x, y, x + 2, y + h, 0xFFFFAA00);
            g.text(font, hud.eventTitle(), x + pad, y + 4, 0xFFFFCC44, true);
            if (!hud.eventSubtitle().isEmpty()) {
                g.text(font, hud.eventSubtitle(), x + pad, y + 15, 0xFFDDDDDD, true);
            }
        }
    }

    private static void playAtmosphereCue(Minecraft mc, String kind) {
        if (mc.player == null || kind == null) return;
        if (kind.equals("BLOOD_MOON") || kind.equals("MYTHIC_BLOOD_MOON")) {
            mc.player.playSound(SoundEvents.WITHER_AMBIENT, 0.35f, 0.6f);
        } else if (kind.equals("BLACKOUT")) {
            mc.player.playSound(SoundEvents.AMBIENT_CAVE.value(), 0.30f, 0.45f);
        }
    }

    /**
     * Subtle edge vignettes only: the centre of the screen stays fully clear.
     * Blood Moons pulse crimson; Blackout uses a static indigo/charcoal shadow.
     */
    private static void renderAtmosphere(GuiGraphicsExtractor g, String kind, int screenW, int screenH) {
        if (kind == null || kind.isEmpty()) return;
        boolean blood = kind.equals("BLOOD_MOON") || kind.equals("MYTHIC_BLOOD_MOON");
        boolean blackout = kind.equals("BLACKOUT");
        if (!blood && !blackout) return;

        float pulse = blood
                ? 0.55f + 0.45f * (float) Math.sin(System.currentTimeMillis() / 650.0)
                : 1.0f;
        int r = blood ? 130 : 20;
        int gr = blood ? 8 : 16;
        int b = blood ? 12 : 34;
        int baseAlpha = blackout ? 26 : 20 + (int) (pulse * 18);

        int strips = 4;
        int strip = 6;
        for (int i = 0; i < strips; i++) {
            int inset = i * strip;
            int alpha = Math.max(2, baseAlpha / (i + 1));
            int color = (alpha << 24) | (r << 16) | (gr << 8) | b;
            int x1 = inset;
            int y1 = inset;
            int x2 = screenW - inset;
            int y2 = screenH - inset;
            if (x1 >= x2 || y1 >= y2) break;
            g.fill(x1, y1, x2, y1 + strip, color);          // top
            g.fill(x1, y2 - strip, x2, y2, color);          // bottom
            g.fill(x1, y1, x1 + strip, y2, color);          // left
            g.fill(x2 - strip, y1, x2, y2, color);          // right
        }
    }

    /**
     * Resolves every loaded mod (including JiJ-nested ones) to the top-level
     * JAR path it was loaded from. Nested origins are walked up through
     * {@code getParentModId()} with cycle protection so a bundled library such
     * as a Fabric API module is attributed to its optional parent JAR.
     */
    private static java.util.Map<java.nio.file.Path, Set<String>> buildPathToModIds() {
        java.util.Map<java.nio.file.Path, Set<String>> map = new java.util.HashMap<>();
        FabricLoader loader = FabricLoader.getInstance();
        for (var mod : loader.getAllMods()) {
            String modId = mod.getMetadata().getId();
            if (modId == null || modId.isBlank()) continue;
            var rootPaths = resolveRootPaths(loader, mod);
            for (java.nio.file.Path path : rootPaths) {
                if (path == null) continue;
                java.nio.file.Path normalized = normalizeJarPath(path);
                if (!normalized.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
                    continue;
                }
                map.computeIfAbsent(normalized, k -> new java.util.TreeSet<>()).add(modId);
            }
        }
        return map;
    }

    /** Walks a NESTED mod origin up to its root PATH container. */
    private static List<java.nio.file.Path> resolveRootPaths(
            FabricLoader loader, net.fabricmc.loader.api.ModContainer container) {
        net.fabricmc.loader.api.ModContainer current = container;
        Set<String> seen = new java.util.HashSet<>();
        for (int depth = 0; depth < 32; depth++) {
            String id = current.getMetadata().getId();
            if (id != null && !seen.add(id)) break; // malformed cycle
            net.fabricmc.loader.api.metadata.ModOrigin origin = current.getOrigin();
            if (origin == null) break;
            if (origin.getKind() == net.fabricmc.loader.api.metadata.ModOrigin.Kind.PATH) {
                return origin.getPaths();
            }
            if (origin.getKind() != net.fabricmc.loader.api.metadata.ModOrigin.Kind.NESTED) break;
            String parentId = origin.getParentModId();
            if (parentId == null || parentId.isBlank()) break;
            var parent = loader.getModContainer(parentId);
            if (parent.isEmpty()) break;
            current = parent.get();
        }
        // Fallback: use the container's own roots rather than dropping the mod.
        return current.getRootPaths();
    }

    private static java.nio.file.Path normalizeJarPath(java.nio.file.Path path) {
        try {
            return path.toRealPath();
        } catch (Exception ignored) {
            return path.toAbsolutePath().normalize();
        }
    }

    private static void startModCheckHandshake() {
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.isLocalServer()) return;

        resetModCheckHandshake();
        modCheckPreparing = true;

        List<String> modIds = new ArrayList<>();
        for (var mod : FabricLoader.getInstance().getAllMods()) {
            modIds.add(mod.getMetadata().getId());
        }
        java.nio.file.Path modsDir = FabricLoader.getInstance().getGameDir().resolve("mods");
        LOGGER.info("[AntiCheat] Preparing mod-check handshake ({} loaded mods, mods dir={}).",
                modIds.size(), modsDir);

        // Map every loaded (or nested JiJ) Fabric mod id back to the top-level
        // JAR it came from. The server can then waive the pinned SHA-256 only
        // for optional mods it explicitly trusts, instead of for every JAR.
        final java.util.Map<java.nio.file.Path, Set<String>> pathToModIds = buildPathToModIds();

        // Hashing JARs can take seconds with a big modpack: never block the
        // client render thread on it.
        Thread worker = new Thread(() -> {
            List<String> found = new ArrayList<>();
            List<String> foundOwners = new ArrayList<>();
            List<String> foundNames = new ArrayList<>();
            if (java.nio.file.Files.isDirectory(modsDir)) {
                // Recurse into mods/<subdir>/ too: a cheat JAR dropped one folder
                // down used to be invisible to the hash list and thus bypassed
                // the strict JAR-hash allowlist entirely. Bounded at 8 levels.
                try (var stream = java.nio.file.Files.walk(modsDir, 8)) {
                    stream.filter(p -> java.nio.file.Files.isRegularFile(p)
                                    && p.getFileName().toString().toLowerCase(java.util.Locale.ROOT)
                                    .endsWith(".jar"))
                            .forEach(p -> {
                                try {
                                    java.nio.file.Path normalized = normalizeJarPath(p);
                                    Set<String> owners = pathToModIds.get(normalized);
                                    String owner = owners == null || owners.isEmpty()
                                            ? "" : String.join(",", owners);
                                    long size = java.nio.file.Files.size(p);
                                    long mtime = java.nio.file.Files.getLastModifiedTime(p).toMillis();
                                    String key = normalized.toString();
                                    String fileName = p.getFileName().toString();
                                    JarHash cached = JAR_HASH_CACHE.get(key);
                                    if (cached != null && cached.size() == size && cached.mtime() == mtime) {
                                        found.add(cached.hash());
                                        foundOwners.add(owner);
                                        foundNames.add(fileName);
                                        return;
                                    }
                                    var md = java.security.MessageDigest.getInstance("SHA-256");
                                    byte[] bytes = java.nio.file.Files.readAllBytes(p);
                                    byte[] digest = md.digest(bytes);
                                    StringBuilder sb = new StringBuilder();
                                    for (byte b : digest) sb.append(String.format("%02x", b));
                                    String hash = sb.toString();
                                    JAR_HASH_CACHE.put(key, new JarHash(size, mtime, hash));
                                    found.add(hash);
                                    foundOwners.add(owner);
                                    foundNames.add(fileName);
                                } catch (Exception e) {
                                    LOGGER.warn("[AntiCheat] Could not hash client mod JAR {}: {}",
                                            p.getFileName(), e.toString());
                                }
                            });
                } catch (Exception e) {
                    LOGGER.warn("[AntiCheat] Could not walk client mods directory {}: {}",
                            modsDir, e.toString());
                }
            } else {
                LOGGER.warn("[AntiCheat] Client mods directory {} does not exist; sending empty JAR hash list.",
                        modsDir);
            }

            ModCheckPayload payload = new ModCheckPayload(modIds, found, foundOwners, foundNames);
            client.execute(() -> {
                if (client.getConnection() == null) {
                    LOGGER.warn("[AntiCheat] Disconnected before mod-check payload was ready; not sending.");
                    modCheckPreparing = false;
                    return;
                }
                modCheckPayload = payload;
                modCheckPreparing = false;
                modCheckNextAttemptAt = 0L;
                LOGGER.info("[AntiCheat] Mod-check payload ready ({} mods, {} JAR hashes); sending every {}s until acked.",
                        payload.modIds().size(), payload.jarHashes().size(),
                        ModCheckRetryPolicy.RETRY_INTERVAL_MILLIS / 1000);
            });
        }, "relicbound-modcheck");
        worker.setDaemon(true);
        worker.start();
    }

    private static void resetModCheckHandshake() {
        modCheckPayload = null;
        modCheckAcked = false;
        modCheckPreparing = false;
        modCheckNextAttemptAt = 0L;
        modCheckAttempts = 0;
        modCheckChannelWarnAt = 0L;
    }

    private static void tickModCheckHandshake(Minecraft client) {
        if (client.player == null || client.getConnection() == null) return;
        if (modCheckAcked || modCheckPreparing) return;

        ModCheckPayload payload = modCheckPayload;
        if (payload == null) return;

        long now = System.currentTimeMillis();
        if (!ModCheckRetryPolicy.canAttempt(modCheckAttempts, now, modCheckNextAttemptAt)) {
            if (ModCheckRetryPolicy.exhausted(modCheckAttempts)
                    && modCheckAttempts == ModCheckRetryPolicy.MAX_ATTEMPTS) {
                modCheckAttempts++;
                LOGGER.warn("[AntiCheat] Gave up mod-check handshake after {} attempts ({}s); "
                                + "is the server running Relicbound?",
                        ModCheckRetryPolicy.MAX_ATTEMPTS,
                        ModCheckRetryPolicy.totalWindowSeconds());
            }
            return;
        }

        // The channel may not be negotiated yet (slow login/config phase).
        // EasyAuth also drops pre-auth custom payloads server-side, so a send
        // that "succeeds" here can still be discarded until /login.
        //
        // Do NOT count an attempt (or advance the retry clock) until the
        // channel actually exists: spending all 60 attempts during login would
        // exhaust the client while the server is still waiting.
        if (!ClientPlayNetworking.canSend(ModCheckPayload.TYPE)) {
            if (now >= modCheckChannelWarnAt) {
                modCheckChannelWarnAt = now + 5_000L;
                LOGGER.info("[AntiCheat] Mod-check waiting for channel (attempt {}/{}); retrying shortly.",
                        modCheckAttempts + 1, ModCheckRetryPolicy.MAX_ATTEMPTS);
            }
            return;
        }

        modCheckAttempts++;
        modCheckNextAttemptAt = ModCheckRetryPolicy.nextAttemptAt(now);

        try {
            ClientPlayNetworking.send(payload);
            LOGGER.info("[AntiCheat] Mod-check attempt {}/{} sent ({} mods, {} JAR hashes); awaiting server ack.",
                    modCheckAttempts, ModCheckRetryPolicy.MAX_ATTEMPTS,
                    payload.modIds().size(), payload.jarHashes().size());
        } catch (Exception e) {
            LOGGER.warn("[AntiCheat] Mod-check attempt {}/{} could not be sent: {}",
                    modCheckAttempts, ModCheckRetryPolicy.MAX_ATTEMPTS, e.toString());
        }
    }

    private static int drawAbility(GuiGraphicsExtractor g, Font font, String name, int cd, int max,
                                   int x, int y, int w, int pad) {
        String label = cd <= 0 ? "READY" : cd + "s";
        int color = cd <= 0 ? 0xFF55FF55 : 0xFFFF7755;
        g.text(font, name, x + pad, y, 0xFFEEDDFF, true);
        g.text(font, label, x + w - pad - font.width(label), y, color, true);

        int barX1 = x + pad;
        int barX2 = x + w - pad;
        int barY = y + 9;
        g.fill(barX1, barY, barX2, barY + 2, 0xFF333344);
        float frac = (max <= 0 || cd <= 0) ? 1.0f
                : Math.max(0.0f, Math.min(1.0f, 1.0f - (float) cd / max));
        int fillW = (int) ((barX2 - barX1) * frac);
        g.fill(barX1, barY, barX1 + fillW, barY + 2, cd <= 0 ? 0xFF55FF55 : 0xFFBB66FF);
        return y + 14;
    }

    // ------------------------------------------------------------------
    // Architect's Scepter ghost preview (wireframe boxes via vanilla Gizmos)
    // ------------------------------------------------------------------

    private static void renderGhost(Minecraft mc) {
        if (mc.player == null || mc.level == null) return;
        if (!mc.player.getMainHandItem().is(RelicboundItems.ARCHITECTS_SCEPTER)) return;

        ArchitectSyncPayload s = ArchitectClientState.get();
        if (!s.preview()) return;
        if (!(mc.hitResult instanceof BlockHitResult hit)) return;

        RelicManager.BuildShape shape = shapeAt(s.shapeOrdinal());
        RelicManager.BuildMode mode = modeAt(s.modeOrdinal());
        Direction face = hit.getDirection();
        BlockPos clicked = hit.getBlockPos();
        BlockPos center = mode == RelicManager.BuildMode.PLACE
                ? clicked.relative(face) : clicked;

        int stroke = mode == RelicManager.BuildMode.ERASE ? 0xFFFF5555
                : mode == RelicManager.BuildMode.REPLACE ? 0xFFFFCC44 : 0xFF55FF55;
        int fill = mode == RelicManager.BuildMode.ERASE ? 0x22FF5555
                : mode == RelicManager.BuildMode.REPLACE ? 0x22FFCC44 : 0x2255FF55;
        GizmoStyle style = GizmoStyle.strokeAndFill(stroke, 2.0f, fill);

        try (Gizmos.TemporaryCollection ignored = mc.collectPerTickGizmos()) {
            if (shape == RelicManager.BuildShape.FILL) {
                BlockPos a = ArchitectClientState.parsePos(s.fillA());
                BlockPos b = ArchitectClientState.parsePos(s.fillB());
                if (a != null && b == null) {
                    // Highlight Corner A in cyan and live-preview the box to the aimed block
                    Gizmos.cuboid(a, GizmoStyle.strokeAndFill(0xFF55FFFF, 2.5f, 0x3355FFFF));
                    drawBox(a, clicked, style);
                } else {
                    if (a == null) a = clicked;
                    if (b == null) b = clicked;
                    drawBox(a, b, style);
                }
                return;
            }

            List<BlockPos> targets = clientTargets(mc, center, face, shape, s.size());
            int cap = Math.min(targets.size(), 64);
            for (int i = 0; i < cap; i++) {
                Gizmos.cuboid(targets.get(i), style);
            }
        }
    }

    private static void drawBox(BlockPos a, BlockPos b, GizmoStyle style) {
        double minX = Math.min(a.getX(), b.getX());
        double minY = Math.min(a.getY(), b.getY());
        double minZ = Math.min(a.getZ(), b.getZ());
        double maxX = Math.max(a.getX(), b.getX()) + 1.0;
        double maxY = Math.max(a.getY(), b.getY()) + 1.0;
        double maxZ = Math.max(a.getZ(), b.getZ()) + 1.0;
        Gizmos.cuboid(new AABB(minX, minY, minZ, maxX, maxY, maxZ), style);
    }

    private static List<BlockPos> clientTargets(Minecraft mc, BlockPos center, Direction face,
                                                RelicManager.BuildShape shape, int size) {
        List<BlockPos> out = new ArrayList<>();
        int half = size / 2;
        double reach = RelicboundMod.CONFIG.builderReach;
        double reachSq = reach * reach;

        switch (shape) {
            case PLANE -> {
                if (face.getAxis() == Direction.Axis.Y) {
                    // Clicking a top/bottom face: centered horizontal square.
                    for (int a = -half; a <= half; a++) {
                        for (int b = -half; b <= half; b++) {
                            addIfInReach(mc, out, center.offset(a, 0, b), reachSq);
                        }
                    }
                } else {
                    // Clicking a side face: latch onto that edge and extend a horizontal
                    // floating surface outward (so floors/bridges can be built off edges).
                    Direction perp = face.getClockWise();
                    for (int forward = 0; forward < size; forward++) {
                        for (int side = -half; side <= half; side++) {
                            addIfInReach(mc, out, center.relative(face, forward).relative(perp, side), reachSq);
                        }
                    }
                }
            }
            case WALL -> {
                Direction dir = mc.player.getDirection();
                for (int a = -half; a <= half; a++) {
                    for (int b = -half; b <= half; b++) {
                        BlockPos p = dir.getAxis() == Direction.Axis.Z
                                ? center.offset(a, b, 0)
                                : center.offset(0, b, a);
                        addIfInReach(mc, out, p, reachSq);
                    }
                }
            }
            case LINE -> {
                Direction dir = face.getAxis().isHorizontal() ? face : mc.player.getDirection();
                for (int i = 0; i < size; i++) addIfInReach(mc, out, center.relative(dir, i), reachSq);
            }
            case PILLAR -> {
                for (int i = 0; i < size; i++) addIfInReach(mc, out, center.above(i), reachSq);
            }
            case CUBE -> {
                for (int x = -half; x <= half; x++) {
                    for (int y = -half; y <= half; y++) {
                        for (int z = -half; z <= half; z++) {
                            addIfInReach(mc, out, center.offset(x, y, z), reachSq);
                        }
                    }
                }
            }
            case FILL -> {
            }
        }
        return out;
    }

    private static void addIfInReach(Minecraft mc, List<BlockPos> out, BlockPos pos, double reachSq) {
        if (mc.player.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos)) <= reachSq) {
            out.add(pos.immutable());
        }
    }

    private static RelicManager.BuildShape shapeAt(int ordinal) {
        RelicManager.BuildShape[] values = RelicManager.BuildShape.values();
        return ordinal >= 0 && ordinal < values.length ? values[ordinal] : RelicManager.BuildShape.PLANE;
    }

    private static RelicManager.BuildMode modeAt(int ordinal) {
        RelicManager.BuildMode[] values = RelicManager.BuildMode.values();
        return ordinal >= 0 && ordinal < values.length ? values[ordinal] : RelicManager.BuildMode.PLACE;
    }
}
