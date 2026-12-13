package com.relicbound;
import com.relicbound.util.JsonSaveQueue;
import com.relicbound.util.BackpackSupport;
import com.relicbound.util.WaystoneGuard;
import com.relicbound.util.GrimExemption;
import com.relicbound.util.RelicTuning;
import com.relicbound.relic.RelicType;
import com.relicbound.relic.RelicManager;
import com.relicbound.relic.RelicboundState;
import com.relicbound.event.EventManager;
import com.relicbound.duel.DuelArenaPool;
import com.relicbound.duel.DuelArenaSpec;
import com.relicbound.duel.DuelKit;
import com.relicbound.duel.DuelKitRegistry;
import com.relicbound.duel.DuelManager;
import com.relicbound.duel.DuelStatsStore;
import com.relicbound.duel.DuelVault;
import com.relicbound.tournament.ParkourCourse;
import com.relicbound.tournament.TournamentBracket;
import com.relicbound.tournament.TournamentManager;
import com.relicbound.quest.QuestManager;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class RelicboundCommands {
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        // /relic
        dispatcher.register(Commands.literal("relic")
                .then(Commands.literal("status").executes(ctx -> {
                    var server = ctx.getSource().getServer();
                    var active = RelicboundMod.EVENTS.getActiveEvent();
                    long remTicks = RelicboundMod.EVENTS.getTicksUntilNextEvent(server);
                    long graceMins = RelicboundMod.STATE.remainingGraceMinutes(RelicboundMod.CONFIG);
                    ctx.getSource().sendSuccess(() -> Component.literal(
                            "[Relicbound] Active: " + active.name()
                                    + " | Next auto-event: " + (remTicks >= 0 ? (remTicks / 1200) + "m" : "pending")
                                    + " | Relics: " + (graceMins == 0 ? "UNLOCKED" : "unlock in " + graceMins + "m")
                    ).withStyle(ChatFormatting.GOLD), false);
                    return 1;
                }))
                .then(Commands.literal("reload")
                        .requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .executes(ctx -> {
                            RelicTuning.ReloadResult result = RelicTuning.reload();
                            if (result.ok()) {
                                ctx.getSource().sendSuccess(() -> Component.literal(
                                                "[Relicbound] Relic tuning reloaded — " + result.valueCount()
                                                        + " values from " + result.source())
                                        .withStyle(ChatFormatting.GREEN), false);
                                return 1;
                            }
                            ctx.getSource().sendFailure(Component.literal(
                                    "[Relicbound] Relic tuning reload FAILED: " + result.error()
                                            + " — keeping the previous values."));
                            return 0;
                        }))
                .then(Commands.literal("submit").executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    return RelicboundMod.EVENTS.trySubmitScavenger(ctx.getSource().getServer(), p) ? 1 : 0;
                }))
                .then(Commands.literal("unlockrelics")
                        .requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .executes(ctx -> {
                            RelicboundMod.STATE.relicsForceUnlocked = true;
                            RelicboundMod.STATE.save(ctx.getSource().getServer());
                            ctx.getSource().sendSuccess(() -> Component.literal("[Relicbound] Server Relics are now UNLOCKED!").withStyle(ChatFormatting.LIGHT_PURPLE), true);
                            return 1;
                        }))
                .then(Commands.literal("stop")
                        .requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .executes(ctx -> {
                            RelicboundMod.EVENTS.finishCurrentEvent(ctx.getSource().getServer(), false);
                            RelicboundMod.TOURNAMENTS.cancel(ctx.getSource().getServer());
                            ctx.getSource().sendSuccess(() -> Component.literal("[Relicbound] Stopped active event/tournament.").withStyle(ChatFormatting.YELLOW), true);
                            return 1;
                        }))
                .then(Commands.literal("skip")
                        .requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .executes(ctx -> {
                            MinecraftServer server = ctx.getSource().getServer();
                            if (RelicboundMod.EVENTS.skipWait(server)) {
                                ctx.getSource().sendSuccess(() -> Component.literal("[Relicbound] Skipped event countdown!").withStyle(ChatFormatting.GREEN), false);
                                return 1;
                            }
                            if (RelicboundMod.TOURNAMENTS.skipSignup(server)) {
                                ctx.getSource().sendSuccess(() -> Component.literal("[Relicbound] Skipped tournament signup & teleported players!").withStyle(ChatFormatting.GREEN), false);
                                return 1;
                            }
                            ctx.getSource().sendFailure(Component.literal("No countdown/signup active to skip."));
                            return 0;
                        }))
                .then(Commands.literal("tp")
                        .requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            net.minecraft.core.BlockPos pos = RelicboundMod.EVENTS.getEventPos();
                            if (pos == null && (RelicboundMod.TOURNAMENTS.isActive()
                                    || RelicboundMod.TOURNAMENTS.hasPlacedArena())) {
                                pos = RelicboundMod.TOURNAMENTS.getArenaOrigin();
                            }
                            if (pos == null) {
                                ctx.getSource().sendFailure(Component.literal("No active event/tournament location to teleport to."));
                                return 0;
                            }
                            net.minecraft.server.level.ServerLevel dest =
                                    RelicboundMod.TOURNAMENTS.getArenaLevel(ctx.getSource().getServer());
                            RelicboundMod.TOURNAMENTS.recordPreviewReturn(sp);
                            dest.getChunkAt(pos);
                            GrimExemption.grant(sp);
                            sp.teleportTo(dest, pos.getX() + 0.5, pos.getY() + 2.0, pos.getZ() + 0.5, java.util.Set.of(),
                                    RelicboundMod.TOURNAMENTS.getArenaSpawnYaw(), sp.getXRot(), false);
                            sp.resetFallDistance();
                            sp.sendSystemMessage(Component.literal("[Relicbound] Teleported to event at (" + pos.getX() + ", " + pos.getY() + ", " + pos.getZ() + ")!").withStyle(ChatFormatting.AQUA));
                            return 1;
                        }))
                .then(Commands.literal("arena")
                        .requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .then(Commands.argument("id", StringArgumentType.word())
                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                        new String[]{"fire", "ice", "plains", "water"}, builder))
                                .executes(ctx -> {
                                    String id = StringArgumentType.getString(ctx, "id").toLowerCase();
                                    boolean ok = RelicboundMod.TOURNAMENTS.placeArenaForPreview(
                                            ctx.getSource().getServer(), "relicbound:pvp_arena/" + id);
                                    if (!ok) {
                                        ctx.getSource().sendFailure(Component.literal(
                                                "Could not place arena (unknown id, or a tournament is already running). Try: fire, ice, plains, water"));
                                        return 0;
                                    }
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                            "[Relicbound] Placed arena preview. Use /relic tp to inspect it, then /relic stop to clear it.")
                                            .withStyle(ChatFormatting.AQUA), false);
                                    return 1;
                                })))
                .then(Commands.literal("parkour")
                        .requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .executes(ctx -> previewParkour(ctx, null))
                        .then(Commands.argument("course", StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    for (String id : ParkourCourse.availableIds()) {
                                        builder.suggest(id);
                                    }
                                    return builder.buildFuture();
                                })
                                .executes(ctx -> previewParkour(ctx,
                                        StringArgumentType.getString(ctx, "course")))))
                .then(Commands.literal("selftest")
                        .requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .executes(ctx -> {
                            MinecraftServer server = ctx.getSource().getServer();
                            List<String> results = new ArrayList<>();
                            results.add(RelicboundMod.TOURNAMENTS.vaultSelfTest(server));
                            results.addAll(RelicboundMod.TOURNAMENTS.structureSelfTest(server));
                            results.add(JsonSaveQueue.selfTest(server.getWorldPath(
                                            net.minecraft.world.level.storage.LevelResource.ROOT)
                                    .resolve("data").resolve("relicbound_selftest.json")));
                            results.add(RelicboundMod.modCheckSelfTest());
                            results.add(BackpackSupport.selfTest());
                            results.add(WaystoneGuard.selfTest());
                            results.add(GrimExemption.selfTest());
                            results.add(RelicboundMod.DUELS.selfTest());
                            results.add(tournamentBracketSelfTest());
                            List<ParkourCourse> parkourCourses = ParkourCourse.loadAll();
                            boolean legacyParkourOk = false;
                            if (RelicboundMod.CONFIG.parkourStructure != null
                                    && !RelicboundMod.CONFIG.parkourStructure.isBlank()) {
                                net.minecraft.resources.Identifier structureId =
                                        net.minecraft.resources.Identifier.tryParse(
                                                RelicboundMod.CONFIG.parkourStructure);
                                legacyParkourOk = structureId != null
                                        && server.getStructureManager().get(structureId).isPresent();
                            }
                            boolean parkourOk = !RelicboundMod.CONFIG.useStructureParkour
                                    || !parkourCourses.isEmpty() || legacyParkourOk;
                            long preloadedCourses = parkourCourses.stream()
                                    .filter(ParkourCourse::preloaded).count();
                            boolean parkourDimLoaded = server.getLevel(
                                    com.relicbound.tournament.TournamentManager.PARKOUR_DIMENSION) != null;
                            results.add((parkourOk ? "PASS" : "FAIL")
                                    + " parkour default (" + parkourCourses.size()
                                    + " course(s) loaded, " + preloadedCourses + " preloaded, "
                                    + "relicbound:parkour=" + (parkourDimLoaded ? "loaded" : "missing")
                                    + ", useStructureParkour="
                                    + RelicboundMod.CONFIG.useStructureParkour + ")");
                            var relic = RelicboundMod.RELICS.createRelicStack(RelicType.DAWNBREAKER);
                            String uid = RelicboundMod.RELICS.getRelicUid(relic);
                            results.add((uid != null && !uid.isEmpty() ? "PASS" : "FAIL") + " relic instance UID");
                            results.add("PASS quest book loaded (" + RelicboundMod.QUESTS.questCount() + " quests)");
                            ctx.getSource().sendSuccess(() -> Component.literal("[Relicbound] Self-test results:")
                                    .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD), false);
                            for (String result : results) {
                                ChatFormatting color = result.startsWith("PASS") ? ChatFormatting.GREEN
                                        : result.startsWith("FAIL") ? ChatFormatting.RED
                                        : ChatFormatting.YELLOW;
                                ctx.getSource().sendSuccess(() -> Component.literal(" - " + result).withStyle(color), false);
                            }
                            long failures = results.stream().filter(r -> r.startsWith("FAIL")).count();
                            long skipped = results.stream().filter(r -> r.startsWith("SKIP")).count();
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                            (failures == 0 ? "[Relicbound] Self-test PASSED" : "[Relicbound] Self-test FAILED (" + failures + ")")
                                                    + (skipped > 0 ? " — " + skipped + " skipped (optional mod not installed)" : ""))
                                    .withStyle(failures == 0 ? ChatFormatting.GREEN : ChatFormatting.RED), false);
                            return failures == 0 ? 1 : 0;
                        }))
                .then(Commands.literal("testkit")
                        .requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            MinecraftServer server = ctx.getSource().getServer();
                            net.minecraft.server.level.ServerLevel sl = (net.minecraft.server.level.ServerLevel) sp.level();
                            // 1. Unlock relics immediately
                            RelicboundMod.STATE.relicsForceUnlocked = true;
                            RelicboundMod.STATE.save(server);
                            // 2. Place a test chest with all 6 Relics + Shards + Stone Bricks + Arrows
                            net.minecraft.core.BlockPos chestPos = sp.blockPosition().relative(sp.getDirection(), 2);
                            sl.setBlock(chestPos, net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState(), 3);
                            if (sl.getBlockEntity(chestPos) instanceof net.minecraft.world.level.block.entity.ChestBlockEntity chest) {
                                int slot = 0;
                                for (RelicType rt : RelicType.values()) {
                                    chest.setItem(slot++, RelicboundMod.RELICS.createRelicStack(rt));
                                }
                                chest.setItem(slot++, RelicboundMod.RELICS.createShardStack(16));
                                chest.setItem(slot++, RelicboundMod.RELICS.createRelicTokenStack(1));
                                chest.setItem(slot++, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE_BRICKS, 64));
                                chest.setItem(slot++, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.OAK_PLANKS, 64));
                                chest.setItem(slot++, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.GLASS, 64));
                                chest.setItem(slot++, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.ARROW, 64));
                            }
                            // 3. Spawn 5 Husk dummy targets nearby
                            for (int i = 0; i < 5; i++) {
                                var dummy = net.minecraft.world.entity.EntityTypes.HUSK.create(sl, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
                                if (dummy != null) {
                                    dummy.setPos(sp.getX() + 5 + (i % 3) * 2, sp.getY(), sp.getZ() + (i / 3) * 2);
                                    dummy.setCustomName(Component.literal("Test Dummy #" + (i + 1)).withStyle(ChatFormatting.YELLOW));
                                    dummy.setCustomNameVisible(true);
                                    sl.addFreshEntity(dummy);
                                }
                            }
                            sp.sendSystemMessage(Component.literal("[Relicbound Testkit] Relics UNLOCKED, Test Chest placed in front of you, and 5 Test Dummies spawned! Use /relic skip and /relic tp to test events fast.").withStyle(ChatFormatting.GREEN));
                            return 1;
                        }))
                .then(Commands.literal("start")
                        .requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .then(Commands.argument("event", StringArgumentType.word())
                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                        new String[]{"blood_moon", "blackout", "supply_drop", "scavenger", "structure_hunt", "boss_raid", "mythic_boss", "mythic_blood_moon", "mythic_supply_drop", "koth", "bounty", "meteor", "tourney_pvp", "tourney_bracket", "tourney_ffa", "tourney_parkour", "tourney_build", "grand_pvp"},
                                        builder))
                                .executes(ctx -> startRelicboundEvent(ctx,
                                        StringArgumentType.getString(ctx, "event"), null, null))
                                .then(Commands.argument("arg2", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                startArgSuggestions(StringArgumentType.getString(ctx, "event")),
                                                builder))
                                        .executes(ctx -> startRelicboundEvent(ctx,
                                                StringArgumentType.getString(ctx, "event"),
                                                StringArgumentType.getString(ctx, "arg2"), null))
                                        .then(Commands.argument("arg3", StringArgumentType.word())
                                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                        new String[]{"bracket", "ffa"}, builder))
                                                .executes(ctx -> startRelicboundEvent(ctx,
                                                        StringArgumentType.getString(ctx, "event"),
                                                        StringArgumentType.getString(ctx, "arg2"),
                                                        StringArgumentType.getString(ctx, "arg3")))))))
        );

        // /relics
        dispatcher.register(Commands.literal("relics")
                .executes(ctx -> {
                    boolean personal = RelicboundMod.CONFIG.personalRelics;
                    ctx.getSource().sendSuccess(() -> Component.literal(personal
                            ? "=== RELIC CODEX (personal relics) ==="
                            : "=== SERVER RELICS (max 1 of each) ===").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD), false);
                    for (RelicType rt : RelicType.values()) {
                        RelicboundState.OwnerRecord rec = RelicboundMod.STATE.relicOwners.get(rt.id);
                        String status;
                        if (rt == RelicType.ARCHITECT_SCEPTER) {
                            status = "Free in Competitor quest (rebuyable)";
                        } else {
                            status = personal
                                    ? (rec == null ? "unclaimed" : "last held by " + rec.name)
                                    : (rec == null ? "UNCLAIMED" : "Held by " + rec.name);
                        }
                        ctx.getSource().sendSuccess(() -> Component.literal(" - " + rt.displayName + ": ")
                                .withStyle(rt.color)
                                .append(Component.literal(status).withStyle(rec == null ? ChatFormatting.GREEN : ChatFormatting.WHITE)), false);
                    }
                    ctx.getSource().sendSuccess(() -> Component.literal("=== MYTHIC SERVER-UNIQUE RELICS (1 of each!) ===").withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD), false);
                    for (RelicType mt : RelicManager.MYTHIC_POOL) {
                        RelicboundState.MythicRecord mrec = RelicboundMod.STATE.mythicOwners.get(mt.id);
                        String mStatus = mrec == null ? "UNCLAIMED (Mythic Boss / Grand Tourney)" : "Held by " + mrec.name;
                        ctx.getSource().sendSuccess(() -> Component.literal(" - MYTHIC " + mt.displayName + ": ")
                                .withStyle(ChatFormatting.LIGHT_PURPLE)
                                .append(Component.literal(mStatus).withStyle(mrec == null ? ChatFormatting.GREEN : ChatFormatting.GOLD)), false);
                    }
                    if (ctx.getSource().getEntity() instanceof ServerPlayer sp) {
                        int shards = RelicboundMod.RELICS.countPlayerShards(sp);
                        int tokens = RelicboundMod.RELICS.countPlayerTokens(sp);
                        ctx.getSource().sendSuccess(() -> Component.literal("Your Relic Shards: " + shards + "/"
                                + RelicboundMod.CONFIG.relicShardCraftCost
                                + " | Relic Tokens: " + tokens
                                + " (use /relics craft)").withStyle(ChatFormatting.LIGHT_PURPLE), false);
                        ctx.getSource().sendSuccess(() -> Component.literal("Boss Summon Totem: /relics craft totem ("
                                        + RelicboundMod.CONFIG.bossTotemShardCost + " shards, right-click in the Overworld)")
                                .withStyle(ChatFormatting.GOLD), false);
                    }
                    return 1;
                })
                .then(Commands.literal("craft")
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            if (denyIfKitEdit(sp)) return 0;
                            int have = RelicboundMod.RELICS.countPlayerShards(sp);
                            int cost = RelicboundMod.CONFIG.relicShardCraftCost;
                            sp.sendSystemMessage(Component.literal("=== Forge a Relic ===")
                                    .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
                            sp.sendSystemMessage(Component.literal("Shards: " + have + "/" + cost
                                            + ". Choose a relic:")
                                    .withStyle(ChatFormatting.GRAY));
                            for (RelicType t : RelicboundMod.RELICS.getCraftableRelics()) {
                                var line = Component.literal(" - ")
                                        .append(Component.literal(t.displayName).withStyle(style -> style.withColor(t.color)
                                                .withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand("/relics craft " + t.commandId()))))
                                        .append(Component.literal("  /relics craft " + t.commandId()).withStyle(ChatFormatting.DARK_GRAY));
                                if (t == RelicType.ARCHITECT_SCEPTER) {
                                    line.append(Component.literal("  — free in Competitor quest").withStyle(ChatFormatting.AQUA));
                                }
                                sp.sendSystemMessage(line);
                            }
                            sp.sendSystemMessage(Component.literal(" - ")
                                    .append(Component.literal("Boss Summon Totem").withStyle(style -> style
                                            .withColor(ChatFormatting.LIGHT_PURPLE)
                                            .withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand("/relics craft totem"))))
                                    .append(Component.literal("  /relics craft totem (" + RelicboundMod.CONFIG.bossTotemShardCost
                                            + " shards)").withStyle(ChatFormatting.DARK_GRAY)));
                            return 1;
                        })
                        .then(Commands.argument("relic_id", StringArgumentType.word())
                                .suggests((ctx, b) -> {
                                    List<String> ids = new ArrayList<>();
                                    for (RelicType t : RelicboundMod.RELICS.getCraftableRelics()) {
                                        ids.add(t.commandId());
                                    }
                                    ids.add("totem");
                                    return SharedSuggestionProvider.suggest(ids.toArray(String[]::new), b);
                                })
                                .executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    if (denyIfKitEdit(sp)) return 0;
                                    String craftId = StringArgumentType.getString(ctx, "relic_id");
                                    if (craftId.equalsIgnoreCase("totem") || craftId.equalsIgnoreCase("boss_summon_totem")) {
                                        int cost = RelicboundMod.CONFIG.bossTotemShardCost;
                                        int have = RelicboundMod.RELICS.countPlayerShards(sp);
                                        if (have < cost) {
                                            sp.sendSystemMessage(Component.literal("[Relics] A Boss Summon Totem costs "
                                                            + cost + " Relic Shards (you have " + have + ").")
                                                    .withStyle(ChatFormatting.RED));
                                            return 0;
                                        }
                                        if (sp.getInventory().getFreeSlot() == -1) {
                                            sp.sendSystemMessage(Component.literal(
                                                            "[Relics] Your inventory is full — free a slot before forging a totem.")
                                                    .withStyle(ChatFormatting.RED));
                                            return 0;
                                        }
                                        if (!RelicboundMod.RELICS.consumePlayerShards(sp, cost)) {
                                            return 0;
                                        }
                                        var totem = RelicboundMod.RELICS.createBossTotemStack();
                                        if (!sp.getInventory().add(totem)) sp.drop(totem, false);
                                        sp.sendSystemMessage(Component.literal("[Relics] Forged a Boss Summon Totem! "
                                                        + "Right-click in the Overworld when no event is active.")
                                                .withStyle(ChatFormatting.LIGHT_PURPLE));
                                        return 1;
                                    }
                                    RelicType rt = RelicType.byId(craftId);
                                    if (rt == null) {
                                        ctx.getSource().sendFailure(Component.literal("Unknown relic id. Use /relics craft to list them."));
                                        return 0;
                                    }
                                    return RelicboundMod.RELICS.craftRelic(ctx.getSource().getServer(), sp, rt) ? 1 : 0;
                                })))
                .then(Commands.literal("choose")
                        .then(Commands.argument("relic_id", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(
                                        RelicboundMod.RELICS.getCraftableRelics().stream()
                                                .map(t -> t.commandId()).toArray(String[]::new), b))
                                .executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    if (denyIfKitEdit(sp)) return 0;
                                    RelicType rt = RelicType.byId(StringArgumentType.getString(ctx, "relic_id"));
                                    if (rt == null) {
                                        ctx.getSource().sendFailure(Component.literal("Unknown relic id. Use /relics to list them."));
                                        return 0;
                                    }
                                    return RelicboundMod.RELICS.chooseRelic(ctx.getSource().getServer(), sp, rt) ? 1 : 0;
                                })))
                .then(Commands.literal("token")
                        .requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            var token = RelicboundMod.RELICS.createRelicTokenStack(1);
                            if (!sp.getInventory().add(token)) sp.drop(token, false);
                            ctx.getSource().sendSuccess(() -> Component.literal("Gave 1 Relic Token to " + sp.getName().getString()).withStyle(ChatFormatting.GOLD), false);
                            return 1;
                        }))
                .then(Commands.literal("give")
                        .requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .then(Commands.argument("target", EntityArgument.player())
                                .then(Commands.argument("relic_id", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                new String[]{"arcanite_reaper", "phantom_blade", "blackhand", "soulreaper_bow",
                                                        "dawnbreaker", "whisperwind", "blight_scythe", "forgeheart",
                                                        "architects_scepter", "zephyr_boots",
                                                        "mythic_arcanite_reaper", "mythic_phantom_blade", "mythic_blackhand", "mythic_soulreaper_bow",
                                                        "shard", "token", "boss_summon_totem"},
                                                builder))
                                        .executes(ctx -> {
                                            ServerPlayer sp = EntityArgument.getPlayer(ctx, "target");
                                            String id = StringArgumentType.getString(ctx, "relic_id");
                                            if (id.equalsIgnoreCase("shard")) {
                                                var shards = RelicboundMod.RELICS.createShardStack(16);
                                                if (!sp.getInventory().add(shards)) sp.drop(shards, false);
                                                ctx.getSource().sendSuccess(() -> Component.literal("Gave 16 Relic Shards to " + sp.getName().getString()).withStyle(ChatFormatting.LIGHT_PURPLE), false);
                                                return 1;
                                            }
                                            if (id.equalsIgnoreCase("token")) {
                                                var token = RelicboundMod.RELICS.createRelicTokenStack(1);
                                                if (!sp.getInventory().add(token)) sp.drop(token, false);
                                                ctx.getSource().sendSuccess(() -> Component.literal("Gave 1 Relic Token to " + sp.getName().getString()).withStyle(ChatFormatting.GOLD), false);
                                                return 1;
                                            }
                                            if (id.equalsIgnoreCase("boss_summon_totem") || id.equalsIgnoreCase("boss_totem")) {
                                                var totem = RelicboundMod.RELICS.createBossTotemStack();
                                                if (!sp.getInventory().add(totem)) sp.drop(totem, false);
                                                ctx.getSource().sendSuccess(() -> Component.literal("Gave a Boss Summon Totem to " + sp.getName().getString()).withStyle(ChatFormatting.LIGHT_PURPLE), false);
                                                return 1;
                                            }
                                            if (id.toLowerCase().startsWith("mythic_")) {
                                                RelicType base = RelicType.byId(id.substring("mythic_".length()));
                                                if (base == null || RelicboundMod.RELICS.getMythicItem(base) == null) {
                                                    ctx.getSource().sendFailure(Component.literal("Unknown mythic relic. Options: mythic_arcanite_reaper, mythic_phantom_blade, mythic_blackhand, mythic_soulreaper_bow"));
                                                    return 0;
                                                }
                                                RelicboundMod.RELICS.giveSpecificMythic(ctx.getSource().getServer(), sp, base);
                                                ctx.getSource().sendSuccess(() -> Component.literal("Gave MYTHIC " + base.displayName + " to " + sp.getName().getString()).withStyle(ChatFormatting.LIGHT_PURPLE), false);
                                                return 1;
                                            }
                                            RelicType rt = RelicType.byId(id);
                                            if (rt == null) {
                                                ctx.getSource().sendFailure(Component.literal("Unknown relic id. Options: arcanite_reaper, phantom_blade, blackhand, soulreaper_bow, dawnbreaker, whisperwind, blight_scythe, forgeheart, architects_scepter, zephyr_boots, shard, token, boss_summon_totem"));
                                                return 0;
                                            }
                                            // Transfer ownership together with the item in
                                            // server-unique mode, otherwise the fresh UID is
                                            // confiscated by the anti-dupe sweep one second later.
                                            RelicboundMod.RELICS.giveSpecificRelic(
                                                    ctx.getSource().getServer(), sp, rt);
                                            boolean unique = !RelicboundMod.CONFIG.personalRelics
                                                    && rt != RelicType.ARCHITECT_SCEPTER;
                                            ctx.getSource().sendSuccess(() -> Component.literal(
                                                            "Gave " + rt.displayName + " to " + sp.getName().getString()
                                                                    + (unique
                                                                    ? " (unique-mode ownership transferred; any previous copy will be confiscated)"
                                                                    : ""))
                                                    .withStyle(rt.color), false);
                                            return 1;
                                        }))))
        );

        // /quests
        dispatcher.register(Commands.literal("quests").executes(ctx -> {
            ServerPlayer sp = ctx.getSource().getPlayerOrException();
            RelicboundMod.QUESTS.openQuests(sp);
            return 1;
        }).then(Commands.literal("eyes").executes(ctx -> {
            ServerPlayer sp = ctx.getSource().getPlayerOrException();
            RelicboundMod.QUESTS.sendEyeChecklist(sp);
            return 1;
        })).then(Commands.literal("unlockhint")
                .then(Commands.argument("eye_id", StringArgumentType.word())
                        .suggests((ctx, b) -> SharedSuggestionProvider.suggest(
                                QuestManager.getEyeIds().toArray(String[]::new), b))
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            String eyeId = StringArgumentType.getString(ctx, "eye_id");
                            return RelicboundMod.QUESTS.unlockEyeHint(
                                    ctx.getSource().getServer(), sp, eyeId) ? 1 : 0;
                        }))));

        // /tourney
        dispatcher.register(Commands.literal("tourney")
                .then(Commands.literal("join").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    return RelicboundMod.TOURNAMENTS.join(ctx.getSource().getServer(), sp) ? 1 : 0;
                }))
                .then(Commands.literal("winner")
                        .requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .then(Commands.argument("player", EntityArgument.player()).executes(ctx -> {
                            ServerPlayer winner = EntityArgument.getPlayer(ctx, "player");
                            if (!RelicboundMod.TOURNAMENTS.declareWinner(ctx.getSource().getServer(), winner)) {
                                ctx.getSource().sendFailure(Component.literal("No active tournament."));
                                return 0;
                            }
                            return 1;
                        })))
                .then(Commands.literal("leave").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    return RelicboundMod.TOURNAMENTS.leave(ctx.getSource().getServer(), sp) ? 1 : 0;
                }))
                .then(Commands.literal("vote")
                        .then(Commands.argument("player", EntityArgument.player())
                                .then(Commands.argument("stars", IntegerArgumentType.integer(1, 5)).executes(ctx -> {
                                    ServerPlayer voter = ctx.getSource().getPlayerOrException();
                                    ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
                                    int stars = IntegerArgumentType.getInteger(ctx, "stars");
                                    return RelicboundMod.TOURNAMENTS.vote(voter, target, stars) ? 1 : 0;
                                }))))
        );

        // /duel and /1v1
        dispatcher.register(buildDuelCommand("duel"));
        dispatcher.register(buildDuelCommand("1v1"));

        // /queue
        dispatcher.register(Commands.literal("queue")
                .executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    RelicboundMod.DUELS.openQueueGui(ctx.getSource().getServer(), sp);
                    return 1;
                })
                .then(Commands.literal("join")
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            RelicboundMod.DUELS.openQueueGui(ctx.getSource().getServer(), sp);
                            return 1;
                        })
                        .then(Commands.argument("name", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(queueNames(), b))
                                .executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    String name = StringArgumentType.getString(ctx, "name");
                                    return RelicboundMod.DUELS.joinQueue(ctx.getSource().getServer(), sp, name) ? 1 : 0;
                                })))
                .then(Commands.literal("leave").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    return RelicboundMod.DUELS.leaveQueue(ctx.getSource().getServer(), sp, null) ? 1 : 0;
                })));

        // /party
        dispatcher.register(Commands.literal("party")
                .executes(RelicboundCommands::partyList)
                .then(Commands.literal("invite")
                        .then(Commands.argument("player", EntityArgument.player()).executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
                            return RelicboundMod.DUELS.partyInvite(ctx.getSource().getServer(), sp,
                                    target.getName().getString()) ? 1 : 0;
                        })))
                .then(Commands.literal("accept")
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            return RelicboundMod.DUELS.partyAccept(ctx.getSource().getServer(), sp, null) ? 1 : 0;
                        })
                        .then(Commands.argument("player", StringArgumentType.word()).executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            return RelicboundMod.DUELS.partyAccept(ctx.getSource().getServer(), sp,
                                    StringArgumentType.getString(ctx, "player")) ? 1 : 0;
                        })))
                .then(Commands.literal("leave").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    return RelicboundMod.DUELS.partyLeave(ctx.getSource().getServer(), sp) ? 1 : 0;
                }))
                .then(Commands.literal("kick")
                        .then(Commands.argument("player", StringArgumentType.word()).executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            return RelicboundMod.DUELS.partyKick(ctx.getSource().getServer(), sp,
                                    StringArgumentType.getString(ctx, "player")) ? 1 : 0;
                        })))
                .then(Commands.literal("list").executes(RelicboundCommands::partyList))
                .then(Commands.literal("ff").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    return RelicboundMod.DUELS.partyToggleFriendlyFire(sp) ? 1 : 0;
                }))
                .then(Commands.literal("transfer")
                        .then(Commands.argument("player", StringArgumentType.word()).executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            return RelicboundMod.DUELS.partyTransfer(ctx.getSource().getServer(), sp,
                                    StringArgumentType.getString(ctx, "player")) ? 1 : 0;
                        })))
                .then(Commands.literal("disband").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    return RelicboundMod.DUELS.partyDisband(ctx.getSource().getServer(), sp) ? 1 : 0;
                }))
                .then(Commands.literal("toggle").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    return RelicboundMod.DUELS.partyToggleInvites(sp) ? 1 : 0;
                })));

        // /kit
        dispatcher.register(Commands.literal("kit")
                .then(Commands.literal("list").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    sp.sendSystemMessage(Component.literal("[Duel] Kits: " + String.join(", ", kitIds()))
                            .withStyle(ChatFormatting.AQUA));
                    return 1;
                }))
                .then(Commands.literal("edit")
                        .then(Commands.argument("kit", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(kitIds(), b))
                                .executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    if (denyIfTournament(ctx.getSource(), sp, "edit a kit")) return 0;
                                    return RelicboundMod.DUELS.startKitEdit(sp,
                                            StringArgumentType.getString(ctx, "kit")) ? 1 : 0;
                                })))
                .then(Commands.literal("save").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    return RelicboundMod.DUELS.saveKitEdit(sp) ? 1 : 0;
                }))
                .then(Commands.literal("cancel").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    return RelicboundMod.DUELS.cancelKitEdit(sp) ? 1 : 0;
                }))
                .then(Commands.literal("exit").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    return RelicboundMod.DUELS.cancelKitEdit(sp) ? 1 : 0;
                }))
                .then(Commands.literal("reset")
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            return RelicboundMod.DUELS.resetKitEdit(sp, null) ? 1 : 0;
                        })
                        .then(Commands.argument("kit", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(kitIds(), b))
                                .executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    return RelicboundMod.DUELS.resetKitEdit(sp,
                                            StringArgumentType.getString(ctx, "kit")) ? 1 : 0;
                                }))));

        // /spec [player]
        //
        // Deliberately NOT called "spectate": Minecraft 26.2 registers a vanilla
        // OP-only /spectate <target> [<player>] root, and Brigadier merges
        // same-name roots. The merged root inherited vanilla's gamemaster
        // requirement and vanilla's "target" child won the parse, which made the
        // duel spectate path unreachable for non-OP players. "spec" cannot
        // collide, and /duel spectate below is the discoverable alias.
        dispatcher.register(Commands.literal("spec")
                .executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    return RelicboundMod.DUELS.spectate(ctx.getSource().getServer(), sp, null) ? 1 : 0;
                })
                .then(Commands.argument("player", EntityArgument.player()).executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
                    return RelicboundMod.DUELS.spectate(ctx.getSource().getServer(), sp,
                            target.getName().getString()) ? 1 : 0;
                })));

        // /duels (admin)
        dispatcher.register(Commands.literal("duels")
                .requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                .then(Commands.literal("savekit")
                        .then(Commands.literal("own")
                                .then(Commands.argument("name", StringArgumentType.word()).executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    return RelicboundMod.DUELS.kits.saveKitFromPlayer(
                                            ctx.getSource().getServer(), sp,
                                            StringArgumentType.getString(ctx, "name"), true) != null ? 1 : 0;
                                })))
                        .then(Commands.argument("name", StringArgumentType.word()).executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            return RelicboundMod.DUELS.kits.saveKitFromPlayer(
                                    ctx.getSource().getServer(), sp,
                                    StringArgumentType.getString(ctx, "name"), false) != null ? 1 : 0;
                        })))
                .then(Commands.literal("loadkit")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(kitIds(), b))
                                .executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    return RelicboundMod.DUELS.startKitEdit(sp,
                                            StringArgumentType.getString(ctx, "name")) ? 1 : 0;
                                })))
                .then(Commands.literal("deletekit")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(kitIds(), b))
                                .executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    return RelicboundMod.DUELS.kits.deleteKit(
                                            ctx.getSource().getServer(),
                                            StringArgumentType.getString(ctx, "name")) ? 1 : 0;
                                })))
                .then(Commands.literal("kitgive")
                        .then(Commands.argument("kit", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(kitIds(), b))
                                .then(Commands.argument("player", EntityArgument.player()).executes(ctx -> {
                                    ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
                                    return RelicboundMod.DUELS.startKitEdit(target,
                                            StringArgumentType.getString(ctx, "kit")) ? 1 : 0;
                                }))))
                .then(Commands.literal("options")
                        .then(Commands.argument("kit", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(kitIds(), b))
                                .executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    RelicboundMod.DUELS.guis.openKitOptionsGui(
                                            RelicboundMod.DUELS, sp,
                                            StringArgumentType.getString(ctx, "kit"));
                                    return 1;
                                })))
                .then(Commands.literal("bind")
                        .then(Commands.argument("kit", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(kitIds(), b))
                                .executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    RelicboundMod.DUELS.guis.openArenaBindGui(
                                            RelicboundMod.DUELS, sp,
                                            StringArgumentType.getString(ctx, "kit"));
                                    return 1;
                                })))
                .then(Commands.literal("list").executes(RelicboundCommands::duelsList))
                .then(Commands.literal("create")
                        .then(Commands.argument("arena", StringArgumentType.word()).executes(ctx -> {
                            String id = StringArgumentType.getString(ctx, "arena");
                            DuelArenaSpec spec = RelicboundMod.DUELS.arenas.createCustomArena(id, id);
                            if (spec == null) {
                                ctx.getSource().sendFailure(Component.literal("Arena already exists or id is invalid."));
                                return 0;
                            }
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    "[Duels] Created arena '" + spec.id + "'. Use /duels set " + spec.id + " 1|2."), false);
                            return 1;
                        })))
                .then(Commands.literal("set")
                        .then(Commands.argument("arena", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(arenaIds(), b))
                                .then(Commands.argument("slot", IntegerArgumentType.integer(1, 2)).executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    String id = StringArgumentType.getString(ctx, "arena");
                                    int slot = IntegerArgumentType.getInteger(ctx, "slot");
                                    boolean ok = RelicboundMod.DUELS.arenas.setArenaPos(id, slot,
                                            sp.level().dimension().identifier().toString(),
                                            sp.blockPosition(), sp.getYRot());
                                    if (!ok) {
                                        ctx.getSource().sendFailure(Component.literal(
                                                "Unknown world-bound arena. Create it first with /duels create."));
                                        return 0;
                                    }
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                            "[Duels] Set spawn " + slot + " for " + id + "."), false);
                                    return 1;
                                }))))
                .then(Commands.literal("delete")
                        .then(Commands.argument("arena", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(arenaIds(), b))
                                .executes(ctx -> {
                                    boolean ok = RelicboundMod.DUELS.arenas.deleteCustomArena(
                                            StringArgumentType.getString(ctx, "arena"));
                                    if (!ok) {
                                        ctx.getSource().sendFailure(Component.literal("Only custom arenas can be deleted."));
                                        return 0;
                                    }
                                    return 1;
                                })))
                .then(Commands.literal("toggle")
                        .then(Commands.argument("arena", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(arenaIds(), b))
                                .executes(ctx -> {
                                    String id = StringArgumentType.getString(ctx, "arena");
                                    DuelArenaSpec spec = RelicboundMod.DUELS.arenas.getArena(id);
                                    if (spec == null) {
                                        ctx.getSource().sendFailure(Component.literal("Unknown arena."));
                                        return 0;
                                    }
                                    boolean enabled = !spec.enabled;
                                    RelicboundMod.DUELS.arenas.toggleArena(id, enabled);
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                            "[Duels] Arena " + id + " is now " + (enabled ? "enabled" : "disabled") + "."), false);
                                    return 1;
                                })))
                .then(Commands.literal("info")
                        .then(Commands.argument("arena", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(arenaIds(), b))
                                .executes(ctx -> {
                                    String id = StringArgumentType.getString(ctx, "arena");
                                    DuelArenaSpec spec = RelicboundMod.DUELS.arenas.getArena(id);
                                    if (spec == null) {
                                        ctx.getSource().sendFailure(Component.literal("Unknown arena."));
                                        return 0;
                                    }
                                    Component line = Component.literal("[Duels] " + spec.id
                                            + " size=" + spec.sizeX + "x" + spec.sizeY + "x" + spec.sizeZ
                                            + " built=" + spec.isProcedural() + " worldBound=" + spec.worldBound
                                            + " building=" + spec.allowBuilding + " enabled=" + spec.enabled);
                                    ctx.getSource().sendSuccess(() -> line, false);
                                    return 1;
                                })))
                .then(Commands.literal("teleport")
                        .then(Commands.argument("arena", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(arenaIds(), b))
                                .then(Commands.argument("slot", IntegerArgumentType.integer(1, 2)).executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    String id = StringArgumentType.getString(ctx, "arena");
                                    int slot = IntegerArgumentType.getInteger(ctx, "slot");
                                    DuelArenaSpec spec = RelicboundMod.DUELS.arenas.getArena(id);
                                    if (spec == null || !spec.worldBound) {
                                        ctx.getSource().sendFailure(Component.literal("Unknown/world-bound arena required."));
                                        return 0;
                                    }
                                    net.minecraft.core.BlockPos pos = slot == 1 ? spec.worldPos1 : spec.worldPos2;
                                    if (pos == null) {
                                        ctx.getSource().sendFailure(Component.literal("That spawn is not set."));
                                        return 0;
                                    }
                                    GrimExemption.grant(sp);
                                    sp.teleportTo(sp.level(), pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5,
                                            java.util.Set.of(), slot == 1 ? spec.worldYaw1 : spec.worldYaw2, sp.getXRot(), false);
                                    return 1;
                                }))))
                .then(Commands.literal("createqueue")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .then(Commands.argument("size", IntegerArgumentType.integer(1, 8))
                                        .then(Commands.argument("kit", StringArgumentType.word())
                                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(kitIds(), b))
                                                .executes(ctx -> {
                                                    String name = StringArgumentType.getString(ctx, "name");
                                                    int size = IntegerArgumentType.getInteger(ctx, "size");
                                                    String kit = StringArgumentType.getString(ctx, "kit");
                                                    return RelicboundMod.DUELS.queues.createQueue(
                                                            ctx.getSource().getServer(), name, size, size, kit) ? 1 : 0;
                                                })))))
                .then(Commands.literal("deletequeue")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(queueNames(), b))
                                .executes(ctx -> RelicboundMod.DUELS.queues.deleteQueue(
                                        ctx.getSource().getServer(),
                                        StringArgumentType.getString(ctx, "name")) ? 1 : 0)))
                .then(Commands.literal("queueoptions")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(queueNames(), b))
                                .then(Commands.argument("option", StringArgumentType.word())
                                        .suggests((ctx, b) -> SharedSuggestionProvider.suggest(
                                                new String[]{"rated", "maxdifference"}, b))
                                        .then(Commands.argument("value", StringArgumentType.word()).executes(ctx -> {
                                            String name = StringArgumentType.getString(ctx, "name");
                                            String option = StringArgumentType.getString(ctx, "option").toLowerCase();
                                            String value = StringArgumentType.getString(ctx, "value");
                                            var config = RelicboundMod.DUELS.queues.getQueue(name);
                                            if (config == null) {
                                                ctx.getSource().sendFailure(Component.literal("Unknown queue."));
                                                return 0;
                                            }
                                            boolean rated = config.rated;
                                            int maxDiff = config.maxDifference;
                                            try {
                                                if (option.startsWith("rated")) {
                                                    rated = Boolean.parseBoolean(value);
                                                } else {
                                                    maxDiff = Integer.parseInt(value);
                                                }
                                            } catch (NumberFormatException e) {
                                                ctx.getSource().sendFailure(Component.literal("Value must be a number."));
                                                return 0;
                                            }
                                            return RelicboundMod.DUELS.queues.setQueueOptions(
                                                    ctx.getSource().getServer(), name, rated, maxDiff) ? 1 : 0;
                                        })))))
                .then(Commands.literal("addsign")
                        .then(Commands.argument("queue", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(queueNames(), b))
                                .executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    return RelicboundMod.DUELS.addQueueSign(ctx.getSource().getServer(), sp,
                                            sp.blockPosition(), StringArgumentType.getString(ctx, "queue")) ? 1 : 0;
                                })))
                .then(Commands.literal("delsign").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    return RelicboundMod.DUELS.removeQueueSign(ctx.getSource().getServer(), sp,
                            sp.blockPosition()) ? 1 : 0;
                }))
                .then(Commands.literal("start")
                        .then(Commands.argument("p1", EntityArgument.player())
                                .then(Commands.argument("p2", EntityArgument.player())
                                        .executes(ctx -> adminStartDuel(ctx, null, null))
                                        .then(Commands.argument("kit", StringArgumentType.word())
                                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(kitIds(), b))
                                                .executes(ctx -> adminStartDuel(ctx,
                                                        StringArgumentType.getString(ctx, "kit"), null))
                                                .then(Commands.argument("arena", StringArgumentType.word())
                                                        .suggests((ctx, b) -> SharedSuggestionProvider.suggest(arenaIds(), b))
                                                        .executes(ctx -> adminStartDuel(ctx,
                                                                StringArgumentType.getString(ctx, "kit"),
                                                                StringArgumentType.getString(ctx, "arena"))))))))
                .then(Commands.literal("setrating")
                        .then(Commands.argument("player", EntityArgument.player())
                                .then(Commands.argument("kit", StringArgumentType.word())
                                        .suggests((ctx, b) -> SharedSuggestionProvider.suggest(kitIds(), b))
                                        .then(Commands.argument("rating", IntegerArgumentType.integer(0, 4000)).executes(ctx -> {
                                            ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
                                            RelicboundMod.DUELS.stats.setRating(
                                                    ctx.getSource().getServer(), target.getUUID(),
                                                    target.getName().getString(),
                                                    StringArgumentType.getString(ctx, "kit"),
                                                    IntegerArgumentType.getInteger(ctx, "rating"));
                                            return 1;
                                        })))))
                .then(Commands.literal("resetrating")
                        .then(Commands.argument("player", EntityArgument.player())
                                .then(Commands.argument("kit", StringArgumentType.word())
                                        .suggests((ctx, b) -> SharedSuggestionProvider.suggest(kitResetIds(), b))
                                        .executes(ctx -> {
                                            ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
                                            RelicboundMod.DUELS.stats.resetRating(target.getUUID(),
                                                    StringArgumentType.getString(ctx, "kit"));
                                            RelicboundMod.DUELS.stats.save(ctx.getSource().getServer());
                                            return 1;
                                        }))))
                .then(Commands.literal("reset")
                        .then(Commands.argument("player", EntityArgument.player()).executes(ctx -> {
                            ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
                            RelicboundMod.DUELS.stats.resetStats(target.getUUID());
                            RelicboundMod.DUELS.stats.save(ctx.getSource().getServer());
                            return 1;
                        })))
                .then(Commands.literal("reload").executes(ctx -> {
                    boolean ok = RelicboundMod.DUELS.reload(ctx.getSource().getServer());
                    if (!ok) {
                        ctx.getSource().sendFailure(Component.literal(
                                "[Duels] Cannot reload while a match, editor or spectator is active."));
                        return 0;
                    }
                    ctx.getSource().sendSuccess(() -> Component.literal(
                            "[Duels] Kits, layouts, stats, arenas and queues reloaded."), false);
                    return 1;
                }))
        );
    }

    /** Shared /relic parkour executor for the random and explicit-course forms. */
    private static int previewParkour(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx,
                                      String courseId) {
        String placed = RelicboundMod.TOURNAMENTS.previewParkourCourse(
                ctx.getSource().getServer(), courseId);
        if (placed == null) {
            String known = String.join(", ", ParkourCourse.availableIds());
            ctx.getSource().sendFailure(Component.literal(
                    "Could not preview the parkour course (unknown id, or a tournament is already running)."
                            + (known.isEmpty() ? "" : " Known courses: " + known)));
            return 0;
        }
        ServerPlayer player = ctx.getSource().getPlayer();
        if (player != null && RelicboundMod.TOURNAMENTS.enterParkourPreview(player)) {
            ctx.getSource().sendSuccess(() -> Component.literal(
                            "[Relicbound] Parkour '" + placed
                                    + "' ready — teleported you to the start. Practice checkpoints and "
                                    + "void resets are active; /relic stop returns you to where you were.")
                    .withStyle(ChatFormatting.AQUA), false);
            return 1;
        }
        ctx.getSource().sendSuccess(() -> Component.literal(
                        "[Relicbound] Parkour '" + placed
                                + "' placed. Use /relic tp to inspect it, then /relic stop to clear it.")
                .withStyle(ChatFormatting.AQUA), false);
        return 1;
    }

    // ==================================================================
    // Duel command helpers
    // ==================================================================

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack>
    buildDuelCommand(String name) {
        return Commands.literal(name)
                .executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    if (denyIfTournament(ctx.getSource(), sp, "duel")) return 0;
                    RelicboundMod.DUELS.sendOrOpenDuel(ctx.getSource().getServer(), sp, null);
                    return 1;
                })
                .then(Commands.argument("player", EntityArgument.player())
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
                            if (denyIfTournament(ctx.getSource(), sp, "duel")) return 0;
                            RelicboundMod.DUELS.sendOrOpenDuel(ctx.getSource().getServer(), sp,
                                    target.getName().getString());
                            return 1;
                        })
                        .then(Commands.argument("kit", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(kitIds(), b))
                                .executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
                                    if (denyIfTournament(ctx.getSource(), sp, "duel")) return 0;
                                    RelicboundMod.DUELS.sendDuelRequest(sp, target.getUUID(),
                                            StringArgumentType.getString(ctx, "kit"), null, false, false);
                                    return 1;
                                })))
                .then(Commands.literal("spectate")
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            if (denyIfTournament(ctx.getSource(), sp, "spectate")) return 0;
                            return RelicboundMod.DUELS.spectate(ctx.getSource().getServer(), sp, null) ? 1 : 0;
                        })
                        .then(Commands.argument("player", EntityArgument.player()).executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
                            if (denyIfTournament(ctx.getSource(), sp, "spectate")) return 0;
                            return RelicboundMod.DUELS.spectate(ctx.getSource().getServer(), sp,
                                    target.getName().getString()) ? 1 : 0;
                        })))
                .then(Commands.literal("accept")
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            if (denyIfTournament(ctx.getSource(), sp, "duel")) return 0;
                            return RelicboundMod.DUELS.acceptDuel(ctx.getSource().getServer(), sp, null) ? 1 : 0;
                        })
                        .then(Commands.argument("player", StringArgumentType.word()).executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            if (denyIfTournament(ctx.getSource(), sp, "duel")) return 0;
                            return RelicboundMod.DUELS.acceptDuel(ctx.getSource().getServer(), sp,
                                    StringArgumentType.getString(ctx, "player")) ? 1 : 0;
                        })))
                .then(Commands.literal("deny")
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            return RelicboundMod.DUELS.denyDuel(ctx.getSource().getServer(), sp, null) ? 1 : 0;
                        })
                        .then(Commands.argument("player", StringArgumentType.word()).executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            return RelicboundMod.DUELS.denyDuel(ctx.getSource().getServer(), sp,
                                    StringArgumentType.getString(ctx, "player")) ? 1 : 0;
                        })))
                .then(Commands.literal("preview")
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            RelicboundMod.DUELS.previewIncomingRequest(sp);
                            return 1;
                        })
                        .then(Commands.argument("player", StringArgumentType.word()).executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            RelicboundMod.DUELS.previewIncomingRequest(sp);
                            return 1;
                        })))
                .then(Commands.literal("leave").executes(RelicboundCommands::duelForfeit))
                .then(Commands.literal("surrender").executes(RelicboundCommands::duelForfeit))
                .then(Commands.literal("forfeit").executes(RelicboundCommands::duelForfeit))
                .then(Commands.literal("toggle").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    RelicboundMod.DUELS.toggleRequests(sp);
                    return 1;
                }))
                .then(Commands.literal("stats")
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            RelicboundMod.DUELS.showStats(sp);
                            return 1;
                        })
                        .then(Commands.argument("player", EntityArgument.player()).executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
                            RelicboundMod.DUELS.showStats(sp, target);
                            return 1;
                        })))
                .then(Commands.literal("top")
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            RelicboundMod.DUELS.showTop(sp, "wins");
                            return 1;
                        })
                        .then(Commands.argument("mode", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(topModes(), b))
                                .executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    RelicboundMod.DUELS.showTop(sp,
                                            StringArgumentType.getString(ctx, "mode"));
                                    return 1;
                                })))
                .then(Commands.literal("_inv")
                        .then(Commands.argument("snapshotId", StringArgumentType.word()).executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            return RelicboundMod.DUELS.showSnapshot(ctx.getSource().getServer(), sp,
                                    StringArgumentType.getString(ctx, "snapshotId")) ? 1 : 0;
                        })));
    }

    private static int duelForfeit(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer sp = ctx.getSource().getPlayerOrException();
        RelicboundMod.DUELS.forfeit(ctx.getSource().getServer(), sp);
        return 1;
    }

    private static boolean denyIfTournament(CommandSourceStack source, ServerPlayer player, String action) {
        if (RelicboundMod.TOURNAMENTS.isParticipant(player.getUUID())) {
            source.sendFailure(Component.literal(
                    "[Duel] Finish your tournament before you " + action + "."));
            return true;
        }
        return false;
    }

    /** Keeps the kit editor's staged items from being mixed with relic claims. */
    private static boolean denyIfKitEdit(ServerPlayer player) {
        if (RelicboundMod.DUELS != null && RelicboundMod.DUELS.isInKitEdit(player)) {
            player.sendSystemMessage(Component.literal(
                            "[Duel] Finish or cancel your kit editor (/kit save or /kit cancel) before claiming or crafting items.")
                    .withStyle(ChatFormatting.RED));
            return true;
        }
        return false;
    }

    private static int partyList(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer sp = ctx.getSource().getPlayerOrException();
        var party = RelicboundMod.DUELS.parties.getParty(sp.getUUID());
        if (party == null) {
            ctx.getSource().sendFailure(Component.literal("[Party] You are not in a party."));
            return 0;
        }
        String leader = ctx.getSource().getServer().getPlayerList().getPlayer(party.leader) != null
                ? ctx.getSource().getServer().getPlayerList().getPlayer(party.leader).getName().getString()
                : party.leader.toString();
        List<String> names = new ArrayList<>();
        for (UUID id : party.members) {
            ServerPlayer member = ctx.getSource().getServer().getPlayerList().getPlayer(id);
            names.add(member == null ? id.toString() : member.getName().getString());
        }
        ctx.getSource().sendSuccess(() -> Component.literal(
                        "[Party] Leader: " + leader
                                + " | Friendly fire: " + (party.friendlyFire ? "ON" : "OFF")
                                + " | Members: " + String.join(", ", names))
                .withStyle(ChatFormatting.AQUA), false);
        return 1;
    }

    private static int duelsList(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx) {
        DuelManager duels = RelicboundMod.DUELS;
        ctx.getSource().sendSuccess(() -> Component.literal(
                        "[Duels] Kits (" + duels.kits.allKits().size() + "): "
                                + String.join(", ", duels.kits.allKitIds()))
                .withStyle(ChatFormatting.AQUA), false);
        ctx.getSource().sendSuccess(() -> Component.literal(
                        "[Duels] Arenas (" + duels.arenas.allArenas().size() + "): "
                                + String.join(", ", arenaIds()))
                .withStyle(ChatFormatting.AQUA), false);
        ctx.getSource().sendSuccess(() -> Component.literal(
                        "[Duels] Queues (" + duels.queues.allQueues().size() + "): "
                                + String.join(", ", queueNames()))
                .withStyle(ChatFormatting.AQUA), false);
        return 1;
    }

    private static int adminStartDuel(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx,
                                      String kitArg, String arenaArg)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        MinecraftServer server = ctx.getSource().getServer();
        ServerPlayer p1 = EntityArgument.getPlayer(ctx, "p1");
        ServerPlayer p2 = EntityArgument.getPlayer(ctx, "p2");
        String kitId = kitArg == null || kitArg.isBlank() ? "sword" : DuelKit.normalizeId(kitArg);
        DuelKit kit = DuelKitRegistry.OWN_INVENTORY_ID.equals(kitId)
                ? null : RelicboundMod.DUELS.kits.getKit(kitId);
        if (kit == null && !DuelKitRegistry.OWN_INVENTORY_ID.equals(kitId)) {
            ctx.getSource().sendFailure(Component.literal("Unknown kit: " + kitId));
            return 0;
        }
        if (DuelKitRegistry.OWN_INVENTORY_ID.equals(kitId)
                && RelicboundMod.CONFIG != null
                && !RelicboundMod.CONFIG.duelOwnInventoryEnabled) {
            ctx.getSource().sendFailure(Component.literal("Own-inventory duels are disabled."));
            return 0;
        }
        var slot = RelicboundMod.DUELS.arenas.allocateSlot(server, arenaArg, kit);
        if (slot == null) {
            ctx.getSource().sendFailure(Component.literal("No arena is available."));
            return 0;
        }
        boolean started = RelicboundMod.DUELS.startMatch(server, kitId, false, false, slot,
                List.of(p1), List.of(p2), null) != null;
        if (!started) {
            ctx.getSource().sendFailure(Component.literal(
                    "Could not start the duel (a fighter may be busy or vaulted)."));
            return 0;
        }
        ctx.getSource().sendSuccess(() -> Component.literal(
                "[Duels] Started " + p1.getName().getString() + " vs "
                        + p2.getName().getString() + " (" + kitId + ")"), false);
        return 1;
    }

    private static int startRelicboundEvent(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx,
                                       String event, String arg2, String arg3) {
        String ev = event == null ? "" : event.toLowerCase();
        MinecraftServer server = ctx.getSource().getServer();
        switch (ev) {
            case "blood_moon" -> RelicboundMod.EVENTS.startEvent(server, EventManager.EventKind.BLOOD_MOON);
            case "blackout" -> RelicboundMod.EVENTS.startEvent(server, EventManager.EventKind.BLACKOUT);
            case "supply_drop" -> RelicboundMod.EVENTS.startEvent(server, EventManager.EventKind.SUPPLY_DROP);
            case "scavenger" -> RelicboundMod.EVENTS.startEvent(server, EventManager.EventKind.SCAVENGER_RUSH);
            case "structure_hunt" -> RelicboundMod.EVENTS.startEvent(server, EventManager.EventKind.STRUCTURE_HUNT);
            case "boss_raid" -> RelicboundMod.EVENTS.startEvent(server, EventManager.EventKind.BOSS_RAID);
            case "mythic_boss" -> RelicboundMod.EVENTS.startEvent(server, EventManager.EventKind.MYTHIC_BOSS_RAID);
            case "mythic_blood_moon" -> RelicboundMod.EVENTS.startEvent(server, EventManager.EventKind.MYTHIC_BLOOD_MOON);
            case "mythic_supply_drop" -> RelicboundMod.EVENTS.startEvent(server, EventManager.EventKind.MYTHIC_SUPPLY_DROP);
            case "koth" -> RelicboundMod.EVENTS.startEvent(server, EventManager.EventKind.KOTH);
            case "bounty" -> RelicboundMod.EVENTS.startEvent(server, EventManager.EventKind.BOUNTY_HUNT);
            case "meteor" -> RelicboundMod.EVENTS.startEvent(server, EventManager.EventKind.METEOR_SHOWER);
            case "tourney_parkour" -> RelicboundMod.TOURNAMENTS.startSignup(
                    server, TournamentManager.Mode.PARKOUR, false);
            case "tourney_build" -> RelicboundMod.TOURNAMENTS.startSignup(
                    server, TournamentManager.Mode.BUILD, false);
            case "tourney_pvp", "grand_pvp" -> {
                return startPvpTournament(ctx, server, arg2, arg3,
                        ev.equals("grand_pvp"), true);
            }
            case "tourney_bracket" -> {
                return startPvpTournament(ctx, server, arg2, null, false, true);
            }
            case "tourney_ffa" -> {
                return startPvpTournament(ctx, server, arg2, null, false, false);
            }
            default -> {
                ctx.getSource().sendFailure(Component.literal(
                        "Unknown event. Try: blood_moon, blackout, supply_drop, scavenger, "
                                + "structure_hunt, boss_raid, mythic_boss, koth, bounty, meteor, "
                                + "tourney_pvp, tourney_bracket, tourney_ffa, tourney_parkour, "
                                + "tourney_build, grand_pvp"));
                return 0;
            }
        }
        return 1;
    }

    private static int startPvpTournament(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx,
                                           MinecraftServer server, String kitArg, String bracketArg,
                                           boolean grand, boolean defaultBracket) {
        boolean bracket = defaultBracket;
        String kit = null;
        if (kitArg != null && !kitArg.isBlank()) {
            String lower = kitArg.toLowerCase();
            if (lower.equals("bracket") || lower.equals("ffa")) {
                bracket = lower.equals("bracket");
            } else {
                kit = lower;
            }
        }
        if (bracketArg != null && !bracketArg.isBlank()) {
            bracket = !bracketArg.equalsIgnoreCase("ffa");
        }
        if (kit == null || kit.isBlank()) kit = "sword";
        if (!"iron".equals(kit) && RelicboundMod.DUELS.kits.getKit(kit) == null) {
            ctx.getSource().sendFailure(Component.literal("Unknown kit: " + kit));
            return 0;
        }
        RelicboundMod.TOURNAMENTS.startSignup(server,
                bracket ? TournamentManager.Mode.PVP_BRACKET : TournamentManager.Mode.PVP,
                grand, kit);
        return 1;
    }

    private static String[] startArgSuggestions(String event) {
        String ev = event == null ? "" : event.toLowerCase();
        if (!ev.startsWith("tourney_pvp") && !ev.equals("grand_pvp")
                && !ev.equals("tourney_bracket") && !ev.equals("tourney_ffa")) {
            return new String[0];
        }
        List<String> out = new ArrayList<>();
        for (String id : kitIds()) out.add(id);
        out.add("bracket");
        out.add("ffa");
        return out.toArray(String[]::new);
    }

    private static String[] kitIds() {
        return RelicboundMod.DUELS.kits.allKitIds().toArray(String[]::new);
    }

    private static String[] kitResetIds() {
        List<String> ids = new ArrayList<>(RelicboundMod.DUELS.kits.allKitIds());
        ids.add("all");
        return ids.toArray(String[]::new);
    }

    private static String[] topModes() {
        List<String> ids = new ArrayList<>(RelicboundMod.DUELS.kits.allKitIds());
        ids.add("wins");
        ids.add("losses");
        return ids.toArray(String[]::new);
    }

    private static String[] queueNames() {
        return RelicboundMod.DUELS.queues.allQueues().stream()
                .map(queue -> queue.name).toArray(String[]::new);
    }

    private static String[] arenaIds() {
        return RelicboundMod.DUELS.arenas.allArenas().stream()
                .map(arena -> arena.id).toArray(String[]::new);
    }

    private static String tournamentBracketSelfTest() {
        try {
            List<UUID> ids = List.of(new UUID(1L, 1L), new UUID(2L, 2L),
                    new UUID(3L, 3L), new UUID(4L, 4L));
            TournamentBracket bracket = new TournamentBracket(ids);
            int guard = 0;
            while (!bracket.isComplete() && guard++ < 16) {
                TournamentBracket.Bout bout = bracket.startNextBout();
                if (bout == null) break;
                bracket.recordBoutResult(bout.playerA());
            }
            boolean ok = bracket.isComplete() && bracket.getChampion() != null
                    && bracket.bracketSize() == 4 && bracket.totalRounds() == 2;
            return (ok ? "PASS" : "FAIL") + " tournament bracket (size="
                    + bracket.bracketSize() + ", rounds=" + bracket.totalRounds()
                    + ", champion=" + (bracket.getChampion() != null) + ")";
        } catch (RuntimeException e) {
            return "FAIL tournament bracket (" + e.getClass().getSimpleName() + ")";
        }
    }
}
