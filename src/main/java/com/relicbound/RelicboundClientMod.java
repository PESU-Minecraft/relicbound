package com.relicbound;
import com.relicbound.client.ArchitectClientState;
import com.relicbound.client.ArchitectScreen;
import com.relicbound.client.RelicGuideScreen;
import com.relicbound.client.RelicHudLayout;
import com.relicbound.client.RelicboundClientConfig;
import com.relicbound.quest.QuestScreen;
import com.relicbound.relic.RelicboundItems;
import com.relicbound.relic.RelicManager;
import com.relicbound.relic.RelicType;
import com.relicbound.net.RelicboundHudPayload;
import com.relicbound.net.QuestSyncPayload;
import com.relicbound.net.ArchitectSyncPayload;
import com.relicbound.net.ZephyrDashPayload;
import com.relicbound.net.ArchitectActionPayload;
import com.relicbound.net.QuestActionPayload;
import com.relicbound.net.ModCheckAckPayload;
import com.relicbound.net.ModCheckPayload;
import com.relicbound.net.RelicGuideOpenPayload;
import com.relicbound.util.BlightScytheSwingGuard;
import com.relicbound.util.ModCheckRetryPolicy;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener;
import net.fabricmc.loader.api.FabricLoader;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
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

    /** Soft-reflected Better Combat cancelUpswing() hook for the scythe flight lock. */
    private static boolean cancelUpswingLookupDone = false;
    private static java.lang.reflect.Method cancelUpswingMethod;

    private static RelicboundHudPayload emptyHud() {
        return new RelicboundHudPayload("", "", "", "", 0, 0, "", 0, 0, "", "");
    }

    @Override
    public void onInitializeClient() {
        // Drop cached block-preview textures whenever textures/atlases reload
        // (F3+T or resource-pack changes) so no stale image data survives.
        ResourceManagerHelper.get(PackType.CLIENT_RESOURCES).registerReloadListener(
                new SimpleSynchronousResourceReloadListener() {
                    @Override
                    public Identifier getFabricId() {
                        return Identifier.fromNamespaceAndPath(
                                RelicboundMod.MOD_ID, "architect_texture_cache");
                    }

                    @Override
                    public void onResourceManagerReload(ResourceManager resourceManager) {
                        ArchitectScreen.invalidateTextureCache();
                    }
                });

        relicActionKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.relicbound.relic_action", GLFW.GLFW_KEY_R, KeyMapping.Category.GAMEPLAY));
        openQuestsKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.relicbound.open_quests", GLFW.GLFW_KEY_J, KeyMapping.Category.GAMEPLAY));

        // Create/load the client-only HUD preferences up front so players have
        // a config file at config/relicbound-client.json to inspect or edit.
        RelicboundClientConfig.get();
        registerClientCommands();

        // 5-Second Rule relic tooltip card: compact by default, exact details
        // while Shift is held (verified MC 26.2 API: Minecraft#hasShiftDown()).
        ItemTooltipCallback.EVENT.register((stack, context, flag, lines) ->
                formatRelicTooltip(stack, lines));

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
                QuestScreen.updateEntries(payload.entries(), payload.dailyResetIn());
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

        ClientPlayNetworking.registerGlobalReceiver(RelicGuideOpenPayload.TYPE, (payload, context) -> {
            context.client().execute(() -> Minecraft.getInstance().gui.setScreen(
                    new RelicGuideScreen(payload.initialRelicId(), payload.initialMythic(),
                            payload.leaderboardLines())));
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
            // Clear every piece of per-server client state so rejoining a
            // different server or singleplayer world never shows stale data.
            currentHud = emptyHud();
            previousEventKind = "";
            wasJumpDown = false;
            canDoubleJump = false;
            releasedInAir = false;
            QuestScreen.clearCache();
            ArchitectClientState.reset();
            ArchitectScreen.invalidateTextureCache();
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

        // Drop any Better Combat upswing the instant the scythe enters its
        // server-driven flight lock (the Mixin also blocks new attack starts).
        ClientTickEvents.START_CLIENT_TICK.register(
                RelicboundClientMod::enforceBlightScytheSwingLock);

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

    private static void registerClientCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(ClientCommands.literal("relicbound")
                    .then(ClientCommands.literal("hud")
                            .executes(ctx -> {
                                RelicboundClientConfig cfg = RelicboundClientConfig.get();
                                ctx.getSource().sendFeedback(Component.literal(
                                        "[Relicbound] HUD corner: " + cfg.hudCorner
                                                + " (offset " + cfg.hudOffsetX + ", "
                                                + cfg.hudOffsetY + "). Use /relicbound hud "
                                                + "<bottom_right|bottom_left|top_right|top_left|off>."));
                                return 1;
                            })
                            .then(ClientCommands.literal("offset")
                                    .then(ClientCommands.argument("x", IntegerArgumentType.integer(-1000, 1000))
                                            .then(ClientCommands.argument("y", IntegerArgumentType.integer(-1000, 1000))
                                                    .executes(ctx -> {
                                                        int x = IntegerArgumentType.getInteger(ctx, "x");
                                                        int y = IntegerArgumentType.getInteger(ctx, "y");
                                                        RelicboundClientConfig.setHudOffset(x, y);
                                                        RelicboundClientConfig cfg = RelicboundClientConfig.get();
                                                        ctx.getSource().sendFeedback(Component.literal(
                                                                "[Relicbound] HUD offset set to "
                                                                        + cfg.hudOffsetX + ", " + cfg.hudOffsetY + "."));
                                                        return 1;
                                                    }))))
                            .then(ClientCommands.argument("corner", StringArgumentType.word())
                                    .suggests((ctx, builder) -> {
                                        for (String option : new String[]{
                                                "bottom_right", "bottom_left", "top_right", "top_left", "off"}) {
                                            builder.suggest(option);
                                        }
                                        return builder.buildFuture();
                                    })
                                    .executes(ctx -> {
                                        String raw = StringArgumentType.getString(ctx, "corner");
                                        if (!RelicboundClientConfig.setHudCorner(raw)) {
                                            ctx.getSource().sendError(Component.literal(
                                                    "[Relicbound] Unknown HUD corner '" + raw
                                                            + "'. Use bottom_right, bottom_left, top_right, top_left, or off."));
                                            return 0;
                                        }
                                        RelicboundClientConfig cfg = RelicboundClientConfig.get();
                                        ctx.getSource().sendFeedback(Component.literal(
                                                "[Relicbound] HUD corner set to " + cfg.hudCorner + "."));
                                        return 1;
                                    }))));
        });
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
        RelicboundClientConfig clientConfig = RelicboundClientConfig.get();
        RelicHudLayout.Corner corner = clientConfig.corner();
        if (corner == null) return;
        boolean top = RelicHudLayout.isTop(corner);
        int pad = 6;
        int stackY = top ? 8 : screenH - 8;

        if (hasRelic) {
            RelicType rt = hudRelicType(hud.relicName());
            if (rt == null) {
                rt = RelicType.fromStack(mc.player.getMainHandItem());
                if (rt == null) rt = RelicType.fromStack(mc.player.getOffhandItem());
                if (rt == null) {
                    RelicType boots = RelicType.fromStack(mc.player.getItemBySlot(EquipmentSlot.FEET));
                    if (boots == RelicType.ZEPHYR_BOOTS) rt = boots;
                }
            }
            boolean mythic = hud.relicName().startsWith("MYTHIC ")
                    || RelicType.isMythicStack(mc.player.getMainHandItem());
            if (mythic && rt != null && !rt.hasRealMythic()) mythic = false;
            int accent = mythic ? 0xFFFFD700 : (rt != null ? rt.argbColor() : 0xFFBB66FF);

            boolean showA1;
            boolean showA2;
            if (rt != null && rt.isCombat) {
                // Combat relics: ability1Name is only the passive label — never
                // draw a fake READY bar for it. One clean R-active bar + status.
                showA1 = false;
                showA2 = hud.ability2Name() != null && !hud.ability2Name().isEmpty();
            } else if (rt == RelicType.ZEPHYR_BOOTS
                    || rt == RelicType.FORGEHEART
                    || rt == RelicType.ARCHITECT_SCEPTER) {
                // Utility relic dual rows stay available only for these tools.
                showA1 = hud.ability1Name() != null && !hud.ability1Name().isEmpty();
                showA2 = hud.ability2Name() != null && !hud.ability2Name().isEmpty();
            } else {
                showA1 = hud.ability1Name() != null && !hud.ability1Name().isEmpty()
                        && hud.ability1Max() > 0;
                showA2 = hud.ability2Name() != null && !hud.ability2Name().isEmpty();
            }
            boolean hasStatus = hud.status() != null && !hud.status().isEmpty();
            int abilityCount = (showA1 ? 1 : 0) + (showA2 ? 1 : 0);
            int maxPanelW = Math.max(64, screenW - 16);

            int desiredW = 160;
            desiredW = Math.max(desiredW, font.width(hud.relicName()) + pad * 2);
            if (hasStatus) desiredW = Math.max(desiredW,
                    Math.min(font.width(hud.status()) + pad * 2, 280));
            if (showA1) desiredW = Math.max(desiredW, font.width(hud.ability1Name()) + pad * 2 + 48);
            if (showA2) desiredW = Math.max(desiredW, font.width(hud.ability2Name()) + pad * 2 + 48);

            int w = Math.min(desiredW, maxPanelW);
            int contentW = Math.max(20, w - pad * 2);
            String header = fitText(font, hud.relicName(), contentW);
            List<String> statusLines = hasStatus
                    ? wrapText(font, hud.status(), contentW, 2)
                    : List.of();
            int h = 18 + abilityCount * 14 + statusLines.size() * 10 + 4;

            int baseY = top ? stackY : stackY - h;
            int x = RelicHudLayout.panelX(corner, screenW, w, 8, clientConfig.hudOffsetX);
            int y = RelicHudLayout.clampPanelY(baseY, h, screenH, clientConfig.hudOffsetY);

            g.fill(x, y, x + w, y + h, 0xAA101018);
            g.fill(x, y, x + 2, y + h, accent);
            g.fill(x, y, x + w, y + 1, accent);
            g.text(font, header, x + pad, y + 4, accent, true);

            int rowY = y + 17;
            if (showA1) rowY = drawAbility(g, font, hud.ability1Name(), hud.ability1Cd(),
                    hud.ability1Max(), x, rowY, w, pad);
            if (showA2) rowY = drawAbility(g, font, hud.ability2Name(), hud.ability2Cd(),
                    hud.ability2Max(), x, rowY, w, pad);
            for (String line : statusLines) {
                g.text(font, line, x + pad, rowY + 1, 0xFFD8D8E8, true);
                rowY += 10;
            }
            stackY = top ? baseY + h + 5 : baseY - 5;
        }

        if (hasEvent) {
            int maxPanelW = Math.max(64, screenW - 16);
            int desiredW = Math.max(font.width(hud.eventTitle()),
                    font.width(hud.eventSubtitle())) + pad * 2;
            int w = Math.min(Math.max(100, desiredW), maxPanelW);
            int contentW = Math.max(20, w - pad * 2);
            String title = fitText(font, hud.eventTitle(), contentW);
            String subtitle = fitText(font, hud.eventSubtitle(), contentW);
            int h = subtitle.isEmpty() ? 18 : 29;
            int baseY = top ? stackY : stackY - h;
            int x = RelicHudLayout.panelX(corner, screenW, w, 8, clientConfig.hudOffsetX);
            int y = RelicHudLayout.clampPanelY(baseY, h, screenH, clientConfig.hudOffsetY);
            g.fill(x, y, x + w, y + h, 0xAA101018);
            g.fill(x, y, x + 2, y + h, 0xFFFFAA00);
            g.fill(x, y, x + w, y + 1, 0xFFFFAA00);
            g.text(font, title, x + pad, y + 4, 0xFFFFD700, true);
            if (!subtitle.isEmpty()) {
                g.text(font, subtitle, x + pad, y + 15, 0xFFDDDDDD, true);
            }
        }
    }

    /** Resolves the relic type shown in the HUD payload (base name or MYTHIC prefix). */
    private static RelicType hudRelicType(String relicName) {
        if (relicName == null || relicName.isEmpty()) return null;
        String base = relicName.startsWith("MYTHIC ")
                ? relicName.substring("MYTHIC ".length()) : relicName;
        for (RelicType rt : RelicType.values()) {
            if (rt.displayName.equalsIgnoreCase(base)) return rt;
        }
        return null;
    }

    private static String fitText(Font font, String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) return "";
        if (font.width(text) <= maxWidth) return text;
        String suffix = "...";
        int limit = maxWidth - font.width(suffix);
        if (limit <= 0) return suffix;
        int end = text.length();
        while (end > 0 && font.width(text.substring(0, end)) > limit) end--;
        return end <= 0 ? suffix : text.substring(0, end) + suffix;
    }

    private static List<String> wrapText(Font font, String text, int maxWidth, int maxLines) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty() || maxWidth <= 0 || maxLines <= 0) return out;
        String remaining = text.trim();
        while (!remaining.isEmpty() && out.size() < maxLines) {
            if (font.width(remaining) <= maxWidth) {
                out.add(remaining);
                break;
            }
            if (out.size() == maxLines - 1) {
                out.add(fitText(font, remaining, maxWidth));
                break;
            }
            int cut = remaining.length();
            while (cut > 0 && font.width(remaining.substring(0, cut)) > maxWidth) cut--;
            if (cut <= 0) {
                out.add(fitText(font, remaining, maxWidth));
                break;
            }
            int space = remaining.lastIndexOf(' ', cut);
            if (space > 0) cut = space;
            out.add(remaining.substring(0, cut).trim());
            remaining = remaining.substring(cut).trim();
        }
        return out;
    }

    /**
     * Replaces the bloated default lore with the 5-Second Rule card while
     * preserving per-instance metadata (provenance, kills, secret Anvil
     * subtitle). Shift expands the exact cooldowns/ranges/controls.
     */
    private static void formatRelicTooltip(ItemStack stack, List<Component> lines) {
        RelicType rt = RelicType.fromStack(stack);
        if (rt == null) return;

        Component title = lines.isEmpty() ? null : lines.get(0);
        Set<String> generated = new HashSet<>();
        generated.addAll(rt.defaultLoreLines());
        generated.addAll(rt.mythicLoreLines());
        generated.add(rt.flavor);
        generated.add(rt.description);
        generated.add(rt.tradeoff);
        generated.add(rt.roleSummary());
        generated.add(rt.mythicPerkLine());
        generated.add(RelicType.HOLD_SHIFT_HINT);

        List<Component> metadata = new ArrayList<>();
        Set<String> seenMeta = new HashSet<>();
        for (int i = 1; i < lines.size(); i++) {
            Component line = lines.get(i);
            String text = line.getString();
            if (generated.contains(text)
                    || text.startsWith("Passive: ")
                    || text.startsWith("Press R: ")
                    || text.startsWith("Mythic: ")
                    || text.startsWith("MYTHIC • 1-of-1")) {
                continue;
            }
            if (seenMeta.add(text)) metadata.add(line);
        }

        boolean mythic = RelicType.isMythicStack(stack);
        boolean realMythic = mythic && rt.hasRealMythic();
        boolean shift = Minecraft.getInstance().hasShiftDown();

        List<Component> rebuilt = new ArrayList<>();
        if (title != null) rebuilt.add(title);
        if (realMythic) {
            rebuilt.add(Component.literal("MYTHIC • 1-of-1")
                    .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        } else {
            rebuilt.add(Component.literal(rt.roleSummary()).withStyle(rt.color));
        }
        if (shift) {
            for (String detail : rt.shiftDetails(realMythic)) {
                if (detail == null || detail.isEmpty()) {
                    rebuilt.add(Component.empty());
                    continue;
                }
                ChatFormatting color = (detail.startsWith("Cooldown")
                        || detail.startsWith("No ability")
                        || detail.startsWith("Builder Tool"))
                        ? ChatFormatting.GOLD : ChatFormatting.GRAY;
                rebuilt.add(Component.literal("▸ " + detail).withStyle(color));
            }
        } else {
            rebuilt.add(Component.empty());
            rebuilt.add(Component.literal("▸ Passive: ").withStyle(ChatFormatting.GRAY)
                    .append(Component.literal(rt.passiveSummary(realMythic))
                            .withStyle(ChatFormatting.WHITE)));
            rebuilt.add(Component.literal("▸ Press [R]: ").withStyle(ChatFormatting.YELLOW)
                    .append(Component.literal(rt.activeSummary(realMythic))
                            .withStyle(ChatFormatting.WHITE)));
            if (realMythic && !rt.mythicSummary().isEmpty()) {
                rebuilt.add(Component.literal("▸ Mythic Bonus: ")
                        .withStyle(ChatFormatting.LIGHT_PURPLE)
                        .append(Component.literal(rt.mythicSummary())
                                .withStyle(ChatFormatting.LIGHT_PURPLE)));
            }
            rebuilt.add(Component.literal("Hold [Shift] for exact numbers")
                    .withStyle(ChatFormatting.DARK_GRAY, ChatFormatting.ITALIC));
        }
        rebuilt.addAll(metadata);

        lines.clear();
        lines.addAll(rebuilt);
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
     * Cancels any active Better Combat upswing while a thrown Blight Scythe's
     * vanilla cooldown lock is active. Soft reflection keeps Better Combat a
     * fully optional client dependency.
     */
    private static void enforceBlightScytheSwingLock(Minecraft client) {
        if (client == null || client.player == null) return;
        if (!BlightScytheSwingGuard.shouldBlockSwing(client.player)) return;
        try {
            if (!cancelUpswingLookupDone) {
                cancelUpswingLookupDone = true;
                if (!FabricLoader.getInstance().isModLoaded("bettercombat")) return;
                Class<?> api = Class.forName("net.bettercombat.api.MinecraftClient_BetterCombat");
                if (!api.isInstance(client)) return;
                cancelUpswingMethod = api.getMethod("cancelUpswing");
            }
            if (cancelUpswingMethod != null) {
                cancelUpswingMethod.invoke(client);
            }
        } catch (Throwable ignored) {
            cancelUpswingLookupDone = true;
            cancelUpswingMethod = null;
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
            byte[] hashBuffer = new byte[65536];
            if (Files.isDirectory(modsDir)) {
                // Recurse into mods/<subdir>/ too: a cheat JAR dropped one folder
                // down used to be invisible to the hash list and thus bypassed
                // the strict JAR-hash allowlist entirely. Bounded at 8 levels,
                // following symlinked folders/files while isolating bad entries.
                try (var stream = Files.walk(modsDir, 8, FileVisitOption.FOLLOW_LINKS)) {
                    var iterator = stream.iterator();
                    while (true) {
                        Path p;
                        try {
                            if (!iterator.hasNext()) break;
                            p = iterator.next();
                        } catch (RuntimeException e) {
                            // UncheckedIOException from a broken symlink / unreadable
                            // subtree aborts the rest of this walk; log and bail cleanly.
                            LOGGER.warn("[AntiCheat] Aborted client mods directory walk {}: {}",
                                    modsDir, e.toString());
                            break;
                        }
                        if (p == null) continue;
                        try {
                            Path fileNamePath = p.getFileName();
                            String fileName = fileNamePath == null ? "" : fileNamePath.toString();
                            if (!Files.isRegularFile(p)
                                    || !fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
                                continue;
                            }
                            Path normalized = normalizeJarPath(p);
                            Set<String> owners = pathToModIds.get(normalized);
                            String owner = ModCheckPayload.formatJarOwners(owners);
                            long size = Files.size(p);
                            long mtime = Files.getLastModifiedTime(p).toMillis();
                            String key = normalized.toString();
                            JarHash cached = JAR_HASH_CACHE.get(key);
                            if (cached != null && cached.size() == size && cached.mtime() == mtime) {
                                found.add(cached.hash());
                                foundOwners.add(owner);
                                foundNames.add(fileName);
                                continue;
                            }
                            MessageDigest md = MessageDigest.getInstance("SHA-256");
                            try (InputStream in = Files.newInputStream(p)) {
                                int read;
                                while ((read = in.read(hashBuffer)) != -1) {
                                    if (read > 0) md.update(hashBuffer, 0, read);
                                }
                            }
                            byte[] digest = md.digest();
                            StringBuilder sb = new StringBuilder(digest.length * 2);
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
                    }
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
                    modCheckAttempts, ModCheckRetryPolicy.MAX_ATTEMPTS, e.toString(), e);
        }
    }

    private static int drawAbility(GuiGraphicsExtractor g, Font font, String name, int cd, int max,
                                   int x, int y, int w, int pad) {
        boolean passive = max <= 0 && cd <= 0;
        String label = passive ? "PASSIVE" : (cd <= 0 ? "READY" : cd + "s");
        int color = passive ? 0xFFAAAAAA : (cd <= 0 ? 0xFF55FF55 : 0xFFFF7755);
        String nameText = fitText(font, name == null ? "" : name,
                Math.max(20, w - pad * 2 - font.width(label) - 4));
        g.text(font, nameText, x + pad, y, 0xFFEEDDFF, true);
        g.text(font, label, x + w - pad - font.width(label), y, color, true);

        int barX1 = x + pad;
        int barX2 = x + w - pad;
        int barY = y + 9;
        g.fill(barX1, barY, barX2, barY + 2, 0xFF333344);
        float frac = (passive || max <= 0 || cd <= 0) ? 1.0f
                : Math.max(0.0f, Math.min(1.0f, 1.0f - (float) cd / max));
        int fillW = (int) ((barX2 - barX1) * frac);
        int barColor = passive ? 0xFF666677 : (cd <= 0 ? 0xFF55FF55 : 0xFFBB66FF);
        g.fill(barX1, barY, barX1 + fillW, barY + 2, barColor);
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
