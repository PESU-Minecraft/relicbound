package com.relicbound;
import com.relicbound.compat.ModdedBlockTestCourse;
import com.relicbound.util.JsonSaveQueue;
import com.relicbound.util.BackpackSupport;
import com.relicbound.util.WaystoneGuard;
import com.relicbound.util.GrimExemption;
import com.relicbound.util.ProgressionGuard;
import com.relicbound.util.SessionLock;
import com.relicbound.util.RelicTuning;
import com.relicbound.relic.RelicType;
import com.relicbound.relic.RelicManager;
import com.relicbound.relic.RelicTestRangeManager;
import com.relicbound.relic.RelicboundState;
import com.relicbound.net.RelicGuideOpenPayload;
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
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Path;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public class RelicboundCommands {
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        // /relics is the sole Relicbound command root with the complete subcommand tree.
        dispatcher.register(relicsCommandTree("relics")
                .executes(RelicboundCommands::relicsOverview));

        // ==================================================================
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
                            if (SessionLock.isProtectedTemporaryInventory(sp)
                                    || ProgressionGuard.shouldSuppressProgression(sp)) {
                                sp.sendSystemMessage(Component.literal(
                                                "[Eye Hint] Finish or leave your current session before unlocking hints.")
                                        .withStyle(ChatFormatting.RED), false);
                                return 0;
                            }
                            String eyeId = StringArgumentType.getString(ctx, "eye_id");
                            return RelicboundMod.QUESTS.unlockEyeHint(
                                    ctx.getSource().getServer(), sp, eyeId) ? 1 : 0;
                        }))));

        // /tourney
        dispatcher.register(Commands.literal("tourney")
                .then(Commands.literal("join").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    if (denyIfInTestRange(ctx.getSource(), sp, "join a tournament")) return 0;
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
                    if (denyIfInTestRange(ctx.getSource(), sp, "leave a tournament")) return 0;
                    return RelicboundMod.TOURNAMENTS.leave(ctx.getSource().getServer(), sp) ? 1 : 0;
                }))
                .then(Commands.literal("vote")
                        .then(Commands.argument("player", EntityArgument.player())
                                .then(Commands.argument("stars", IntegerArgumentType.integer(1, 5)).executes(ctx -> {
                                    ServerPlayer voter = ctx.getSource().getPlayerOrException();
                                    if (denyIfInTestRange(ctx.getSource(), voter, "vote")) return 0;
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
                    if (denyIfInTestRange(ctx.getSource(), sp, "join a queue")) return 0;
                    RelicboundMod.DUELS.openQueueGui(ctx.getSource().getServer(), sp);
                    return 1;
                })
                .then(Commands.literal("join")
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            if (denyIfInTestRange(ctx.getSource(), sp, "join a queue")) return 0;
                            RelicboundMod.DUELS.openQueueGui(ctx.getSource().getServer(), sp);
                            return 1;
                        })
                        .then(Commands.argument("name", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(queueNames(), b))
                                .executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    if (denyIfInTestRange(ctx.getSource(), sp, "join a queue")) return 0;
                                    String name = StringArgumentType.getString(ctx, "name");
                                    return RelicboundMod.DUELS.joinQueue(ctx.getSource().getServer(), sp, name) ? 1 : 0;
                                })))
                .then(Commands.literal("leave").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    if (denyIfInTestRange(ctx.getSource(), sp, "leave a queue")) return 0;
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
                    if (denyIfInTestRange(ctx.getSource(), sp, "use /kit")) return 0;
                    sp.sendSystemMessage(Component.literal("[Duel] Kits: " + String.join(", ", kitIds()))
                            .withStyle(ChatFormatting.AQUA));
                    return 1;
                }))
                .then(Commands.literal("edit")
                        .then(Commands.argument("kit", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(kitIds(), b))
                                .executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    if (denyIfInTestRange(ctx.getSource(), sp, "edit a kit")) return 0;
                                    if (denyIfTournament(ctx.getSource(), sp, "edit a kit")) return 0;
                                    return RelicboundMod.DUELS.startKitEdit(sp,
                                            StringArgumentType.getString(ctx, "kit")) ? 1 : 0;
                                })))
                .then(Commands.literal("save").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    if (denyIfInTestRange(ctx.getSource(), sp, "use /kit")) return 0;
                    return RelicboundMod.DUELS.saveKitEdit(sp) ? 1 : 0;
                }))
                .then(Commands.literal("cancel").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    if (denyIfInTestRange(ctx.getSource(), sp, "use /kit")) return 0;
                    return RelicboundMod.DUELS.cancelKitEdit(sp) ? 1 : 0;
                }))
                .then(Commands.literal("exit").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    if (denyIfInTestRange(ctx.getSource(), sp, "use /kit")) return 0;
                    return RelicboundMod.DUELS.cancelKitEdit(sp) ? 1 : 0;
                }))
                .then(Commands.literal("reset")
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            if (denyIfInTestRange(ctx.getSource(), sp, "use /kit")) return 0;
                            return RelicboundMod.DUELS.resetKitEdit(sp, null) ? 1 : 0;
                        })
                        .then(Commands.argument("kit", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(kitIds(), b))
                                .executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    if (denyIfInTestRange(ctx.getSource(), sp, "use /kit")) return 0;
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
                .executes(ctx -> specCommand(ctx, null))
                .then(Commands.argument("player", EntityArgument.player()).executes(ctx -> {
                    ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
                    return specCommand(ctx, target.getName().getString());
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
                                    String denial = SessionLock.canEnterExclusiveSession(
                                            sp, false, "the kit editor");
                                    if (denial != null) {
                                        sp.sendSystemMessage(Component.literal("[Duel] " + denial)
                                                .withStyle(ChatFormatting.RED));
                                        return 0;
                                    }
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
                                    String denial = SessionLock.canEnterExclusiveSession(
                                            target, false, "the kit editor");
                                    if (denial != null) {
                                        ctx.getSource().sendFailure(Component.literal(
                                                "[Duel] " + target.getName().getString() + ": " + denial)
                                                .withStyle(ChatFormatting.RED));
                                        return 0;
                                    }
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

    private static boolean hasAdminPermission(CommandSourceStack source) {
        return source != null && source.permissions().hasPermission(
                net.minecraft.server.permissions.Permissions.COMMANDS_ADMIN);
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack>
    blockTestSubcommand() {
        return Commands.literal("blocktest")
                .requires(RelicboundCommands::hasAdminPermission)
                .executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    ModdedBlockTestCourse.BuildResult result =
                            ModdedBlockTestCourse.build(sp.level(), sp);
                    if (result.error() != null) {
                        ctx.getSource().sendFailure(Component.literal(
                                "[BlockTest] " + result.error()));
                        return 0;
                    }
                    ctx.getSource().sendSuccess(() -> Component.literal(
                                    "[BlockTest] Built " + result.placed()
                                            + " test blocks in front of you.")
                            .withStyle(ChatFormatting.GREEN), false);
                    for (String category : result.categories()) {
                        ctx.getSource().sendSuccess(() -> Component.literal("  - " + category)
                                .withStyle(ChatFormatting.AQUA), false);
                    }
                    if (!result.missing().isEmpty()) {
                        ctx.getSource().sendSuccess(() -> Component.literal(
                                        "  Missing categories: " + String.join(", ", result.missing()))
                                .withStyle(ChatFormatting.YELLOW), false);
                    }
                    ctx.getSource().sendSuccess(() -> Component.literal(
                                    "[BlockTest] Walk/jump/break/place on them; use /relics blocktest undo to restore.")
                            .withStyle(ChatFormatting.GRAY), false);
                    return 1;
                })
                .then(Commands.literal("report").executes(ctx -> {
                    for (String line : ModdedBlockTestCourse.report()) {
                        ctx.getSource().sendSuccess(() -> Component.literal(line), false);
                    }
                    return 1;
                }))
                .then(Commands.literal("undo").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    if (!ModdedBlockTestCourse.undo(sp)) {
                        ctx.getSource().sendFailure(Component.literal(
                                "[BlockTest] No recent test platform to restore."));
                        return 0;
                    }
                    ctx.getSource().sendSuccess(() -> Component.literal(
                            "[BlockTest] Restored blocks touched by your last test platform."), false);
                    return 1;
                }));
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack>
    relicsCommandTree(String root) {
        return Commands.literal(root)
                .then(Commands.literal("guide").executes(RelicboundCommands::relicGuide))
                .then(testRangeSubcommand())
                .then(Commands.literal("welcome").executes(RelicboundCommands::relicWelcome))
                .then(relicInfoSubcommand())
                .then(Commands.literal("leaderboard")
                        .executes(ctx -> showLeaderboard(ctx, "all"))
                        .then(Commands.argument("board", StringArgumentType.word())
                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                        new String[]{"all", "parkour", "duels", "bosses", "tournaments", "quests"},
                                        builder))
                                .executes(ctx -> showLeaderboard(ctx,
                                        StringArgumentType.getString(ctx, "board")))))
                .then(Commands.literal("title")
                        .executes(ctx -> showTitles(ctx, ctx.getSource().getPlayerOrException()))
                        .then(Commands.argument("player", EntityArgument.player())
                                .executes(ctx -> showTitles(ctx, EntityArgument.getPlayer(ctx, "player")))))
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
                    if (denyIfSessionItemBlocked(p)) return 0;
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
                        .executes(ctx -> {
                            if (!hasGamemasterPermission(ctx.getSource())) {
                                ServerPlayer sp = ctx.getSource().getPlayer();
                                if (sp != null && RelicboundMod.TOURNAMENTS.isPreviewing(sp.getUUID())) {
                                    RelicboundMod.TOURNAMENTS.cancelImmediate(ctx.getSource().getServer());
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                                    "[Relicbound] Left parkour preview — inventory restored.")
                                            .withStyle(ChatFormatting.YELLOW), true);
                                    return 1;
                                }
                                ctx.getSource().sendFailure(Component.literal(
                                        "Only server operators can stop events or tournaments."));
                                return 0;
                            }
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
                                            "[Relicbound] Placed arena preview. Use /relics tp to inspect it, then /relics stop to clear it.")
                                            .withStyle(ChatFormatting.AQUA), false);
                                    return 1;
                                })))
                .then(parkourSubcommand())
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
                            long preloadedCourses = parkourCourses.stream()
                                    .filter(ParkourCourse::preloaded).count();
                            boolean parkourDimLoaded = server.getLevel(
                                    com.relicbound.tournament.TournamentManager.PARKOUR_DIMENSION) != null;
                            boolean parkourCoursesOk = !parkourCourses.isEmpty() || legacyParkourOk;
                            boolean parkourOk = parkourDimLoaded && parkourCoursesOk;
                            results.add((parkourOk ? "PASS" : "FAIL")
                                    + " parkour default (" + parkourCourses.size()
                                    + " course(s) loaded, " + preloadedCourses + " preloaded, "
                                    + "relicbound:parkour=" + (parkourDimLoaded ? "loaded" : "missing")
                                    + ", useStructureParkour="
                                    + RelicboundMod.CONFIG.useStructureParkour + ")");
                            var relic = RelicboundMod.RELICS.createRelicStack(RelicType.DAWNBREAKER);
                            String uid = RelicboundMod.RELICS.getRelicUid(relic);
                            results.add((uid != null && !uid.isEmpty() ? "PASS" : "FAIL") + " relic instance UID");
                            int questCount = RelicboundMod.QUESTS.questCount();
                            results.add((questCount > 0 ? "PASS" : "FAIL")
                                    + " quest book loaded (" + questCount + " quests)");
                            // Tournament structureSelfTest emits SKIP for missing
                            // mandatory infrastructure (parkour dimension / courses)
                            // as well as optional-mod skips. Only "not installed"
                            // lines are genuinely optional; everything else is a
                            // hard failure for selftest purposes.
                            for (int i = 0; i < results.size(); i++) {
                                String r = results.get(i);
                                if (r != null && r.startsWith("SKIP") && !r.contains("not installed")) {
                                    results.set(i, "FAIL " + r.substring("SKIP".length()).trim());
                                }
                            }
                            ctx.getSource().sendSuccess(() -> Component.literal("[Relicbound] Self-test results:")
                                    .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD), false);
                            for (String result : results) {
                                ChatFormatting color = result.startsWith("PASS") ? ChatFormatting.GREEN
                                        : result.startsWith("FAIL") ? ChatFormatting.RED
                                        : ChatFormatting.YELLOW;
                                ctx.getSource().sendSuccess(() -> Component.literal(" - " + result).withStyle(color), false);
                            }
                            long failures = results.stream().filter(r -> r.startsWith("FAIL")).count();
                            long skipped = results.stream()
                                    .filter(r -> r.startsWith("SKIP") && r.contains("not installed"))
                                    .count();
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
                            sp.sendSystemMessage(Component.literal("[Relicbound Testkit] Relics UNLOCKED, Test Chest placed in front of you, and 5 Test Dummies spawned! Use /relics skip and /relics tp to test events fast.").withStyle(ChatFormatting.GREEN));
                            return 1;
                        }))
                .then(blockTestSubcommand())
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
                .then(Commands.literal("craft")
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            if (denyIfKitEdit(sp) || denyIfSessionItemBlocked(sp)) return 0;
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
                                    line.append(Component.literal("  — free in Chapter 1 (Nether Pioneer) quest").withStyle(ChatFormatting.AQUA));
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
                                    if (denyIfKitEdit(sp) || denyIfSessionItemBlocked(sp)) return 0;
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
                                    if (denyIfKitEdit(sp) || denyIfSessionItemBlocked(sp)) return 0;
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
                                        }))));
    }

    // ==================================================================
    // /relics guide, info, welcome, leaderboard, title
    // ==================================================================

    private static void chat(CommandSourceStack source, Component message) {
        source.sendSuccess(() -> message, false);
    }

    private static void sendHeader(CommandSourceStack source, String title) {
        chat(source, Component.literal("╔══ ✦ " + title + " ✦ ══╗")
                .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
    }

    private static void sendFooter(CommandSourceStack source) {
        chat(source, Component.literal("╚══════════════════════╝")
                .withStyle(ChatFormatting.DARK_GRAY));
    }

    private static ChatFormatting rankColor(int rank) {
        return switch (rank) {
            case 1 -> ChatFormatting.GOLD;
            case 2 -> ChatFormatting.GRAY;
            case 3 -> ChatFormatting.DARK_RED;
            default -> ChatFormatting.GRAY;
        };
    }

    private static String rankBadge(int rank) {
        return "#" + rank;
    }

    private static String[] relicCommandIds() {
        List<String> ids = new ArrayList<>();
        for (RelicType rt : RelicType.values()) ids.add(rt.commandId());
        return ids.toArray(String[]::new);
    }

    private static Component commandLink(String label, String command, ChatFormatting color, String hover) {
        return Component.literal(label)
                .withStyle(style -> style.withColor(color)
                        .withClickEvent(new ClickEvent.RunCommand(command))
                        .withHoverEvent(new HoverEvent.ShowText(Component.literal(hover))));
    }

    private static Component relicInfoLink(RelicType rt) {
        return Component.literal(rt.displayName)
                .withStyle(style -> style.withColor(rt.color)
                        .withClickEvent(new ClickEvent.RunCommand("/relics info " + rt.commandId()))
                        .withHoverEvent(new HoverEvent.ShowText(
                                Component.literal("Click for /relics info " + rt.commandId()))));
    }

    // ==================================================================
    // /relics test and related test-range subcommands
    // ==================================================================

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack>
    relicInfoSubcommand() {
        return Commands.literal("info")
                .then(Commands.argument("id", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                relicCommandIds(), builder))
                        .executes(RelicboundCommands::relicInfo));
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack>
    testRangeSubcommand() {
        return Commands.literal("test")
                .executes(RelicboundCommands::testRangeEnterOrSelector)
                .then(Commands.literal("leave").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    if (!RelicboundMod.TEST_RANGE.isInTestRange(sp)) {
                        ctx.getSource().sendFailure(Component.literal(
                                "[Test Range] You are not in the test range."));
                        return 0;
                    }
                    return RelicboundMod.TEST_RANGE.leave(ctx.getSource().getServer(), sp) ? 1 : 0;
                }))
                .then(Commands.literal("give")
                        .then(Commands.argument("relic", StringArgumentType.word())
                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                        relicCommandIds(), builder))
                                .executes(ctx -> testRangeGive(ctx, null))
                                .then(Commands.literal("mythic")
                                        .executes(ctx -> testRangeGive(ctx, true)))
                                .then(Commands.argument("flag", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                new String[]{"true", "false", "mythic"}, builder))
                                        .executes(ctx -> {
                                            String flag = StringArgumentType.getString(ctx, "flag");
                                            boolean mythic = flag.equalsIgnoreCase("mythic")
                                                    || Boolean.parseBoolean(flag);
                                            return testRangeGive(ctx, mythic);
                                        }))))
                .then(Commands.literal("dummy")
                        .then(Commands.literal("reset").executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            if (!RelicboundMod.TEST_RANGE.isInTestRange(sp)) {
                                ctx.getSource().sendFailure(Component.literal(
                                        "[Test Range] Enter the test range first with /relics test."));
                                return 0;
                            }
                            return RelicboundMod.TEST_RANGE.resetDummies(
                                    ctx.getSource().getServer(), sp) ? 1 : 0;
                        })))
                .then(Commands.literal("enchants").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    if (!RelicboundMod.TEST_RANGE.isInTestRange(sp)) {
                        ctx.getSource().sendFailure(Component.literal(
                                "[Test Range] Enter the test range first with /relics test."));
                        return 0;
                    }
                    return RelicboundMod.TEST_RANGE.toggleEnchants(sp) ? 1 : 0;
                }));
    }

    private static boolean enterTestRange(CommandSourceStack source, ServerPlayer sp) {
        if (RelicboundMod.TEST_RANGE.isInTestRange(sp)) return true;
        if (RelicboundMod.DUELS != null
                && (RelicboundMod.DUELS.isInActiveDuelOrEdit(sp.getUUID())
                || RelicboundMod.DUELS.isInKitEdit(sp.getUUID())
                || RelicboundMod.DUELS.isSpectating(sp.getUUID()))) {
            source.sendFailure(Component.literal(
                    "[Test Range] Finish your duel or kit edit before entering the test range.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (RelicboundMod.TOURNAMENTS != null
                && RelicboundMod.TOURNAMENTS.isParticipant(sp.getUUID())) {
            source.sendFailure(Component.literal(
                    "[Test Range] Finish your tournament before entering the test range.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        String denial = SessionLock.canEnterExclusiveSession(sp, false, "test range");
        if (denial != null) {
            source.sendFailure(Component.literal("[Test Range] " + denial)
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        boolean entered = RelicboundMod.TEST_RANGE.enter(source.getServer(), sp);
        if (!entered) {
            source.sendFailure(Component.literal(
                    "[Test Range] Could not enter the test range; your inventory was left untouched.")
                    .withStyle(ChatFormatting.RED));
        }
        return entered;
    }

    private static int testRangeEnterOrSelector(
            com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer sp = ctx.getSource().getPlayerOrException();
        if (RelicboundMod.TEST_RANGE.isInTestRange(sp)) {
            RelicboundMod.TEST_RANGE.openSelectorGui(sp);
            return 1;
        }
        return enterTestRange(ctx.getSource(), sp) ? 1 : 0;
    }

    private static int testRangeGive(
            com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx, Boolean forcedMythic)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer sp = source.getPlayerOrException();
        String raw = StringArgumentType.getString(ctx, "relic");
        boolean mythic = Boolean.TRUE.equals(forcedMythic);
        if (raw.toLowerCase(Locale.ROOT).startsWith("mythic_")) {
            mythic = true;
            raw = raw.substring("mythic_".length());
        }
        RelicType rt = RelicType.byId(raw);
        if (rt == null) {
            source.sendFailure(Component.literal("Unknown relic id. Try: "
                    + String.join(", ", relicCommandIds())));
            return 0;
        }
        if (!RelicboundMod.TEST_RANGE.isInTestRange(sp) && !enterTestRange(source, sp)) {
            return 0;
        }
        boolean given = RelicboundMod.TEST_RANGE.giveTestRelic(sp, rt, mythic);
        if (!given) {
            source.sendFailure(Component.literal("[Test Range] Could not equip " + rt.displayName + "."));
            return 0;
        }
        sp.sendSystemMessage(Component.literal("[Test Range] Equipped "
                        + (mythic ? "MYTHIC " : "") + rt.displayName + ".")
                .withStyle(mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.AQUA), true);
        return 1;
    }

    private static int relicGuide(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer sp = source.getEntity() instanceof ServerPlayer p ? p : null;
        if (sp != null && ServerPlayNetworking.canSend(sp, RelicGuideOpenPayload.TYPE)) {
            ServerPlayNetworking.send(sp, new RelicGuideOpenPayload(
                    "", false, buildCompactLeaderboardSummaryLines(source.getServer())));
            return 1;
        }
        sendGuideChatCard(source);
        return 1;
    }

    private static int relicsOverview(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx) {
        boolean personal = RelicboundMod.CONFIG.personalRelics;
        ctx.getSource().sendSuccess(() -> Component.literal(personal
                ? "=== RELIC CODEX (personal relics) ==="
                : "=== SERVER RELICS (max 1 of each) ===").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD), false);
        for (RelicType rt : RelicType.values()) {
            RelicboundState.OwnerRecord rec = RelicboundMod.STATE.relicOwners.get(rt.id);
            String status;
            if (rt == RelicType.ARCHITECT_SCEPTER) {
                status = "Free in Chapter 1 (Nether Pioneer) quest (rebuyable)";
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
    }

    private static void sendGuideChatCard(CommandSourceStack source) {
        chat(source, Component.literal("╔══ ✦ RELICBOUND CODEX ✦ ══╗")
                .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        chat(source, Component.literal("║ ").withStyle(ChatFormatting.DARK_GRAY)
                .append(Component.literal("[R]").withStyle(ChatFormatting.YELLOW))
                .append(Component.literal(" Relic Ability  •  ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal("[Shift+R]").withStyle(ChatFormatting.YELLOW))
                .append(Component.literal(" Updraft  •  ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal("[J]").withStyle(ChatFormatting.YELLOW))
                .append(Component.literal(" Quests  •  ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal("[M]").withStyle(ChatFormatting.YELLOW))
                .append(Component.literal(" Map  •  ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal("[V]").withStyle(ChatFormatting.YELLOW))
                .append(Component.literal(" Voice").withStyle(ChatFormatting.GRAY)));
        chat(source, Component.literal("║ ").withStyle(ChatFormatting.DARK_GRAY)
                .append(Component.literal("1 Combat + 1 Utility max").withStyle(ChatFormatting.GOLD))
                .append(Component.literal(" • No Ender Chests • Architect's Scepter is a free slot.")
                        .withStyle(ChatFormatting.GRAY)));

        MutableComponent combatLine = Component.literal("║ Combat: ").withStyle(ChatFormatting.DARK_GRAY);
        MutableComponent utilityLine = Component.literal("║ Utility: ").withStyle(ChatFormatting.DARK_GRAY);
        boolean firstCombat = true;
        boolean firstUtility = true;
        for (RelicType rt : RelicType.values()) {
            if (rt.isCombat) {
                if (!firstCombat) combatLine.append(Component.literal("  •  ").withStyle(ChatFormatting.DARK_GRAY));
                combatLine.append(relicInfoLink(rt));
                firstCombat = false;
            } else {
                if (!firstUtility) utilityLine.append(Component.literal("  •  ").withStyle(ChatFormatting.DARK_GRAY));
                utilityLine.append(relicInfoLink(rt));
                firstUtility = false;
            }
        }
        chat(source, combatLine);
        chat(source, utilityLine);

        chat(source, Component.literal("║ Links: ").withStyle(ChatFormatting.DARK_GRAY)
                .append(commandLink("[/relics leaderboard]", "/relics leaderboard",
                        ChatFormatting.LIGHT_PURPLE, "Parkour, Duels, Bosses, Tournaments & Quests"))
                .append(Component.literal("  •  ").withStyle(ChatFormatting.DARK_GRAY))
                .append(commandLink("[/relics test]", "/relics test",
                        ChatFormatting.GREEN, "Enter your isolated test range"))
                .append(Component.literal("  •  ").withStyle(ChatFormatting.DARK_GRAY))
                .append(commandLink("[/relics welcome]", "/relics welcome",
                        ChatFormatting.AQUA, "Show the new-player welcome card"))
                .append(Component.literal("  •  ").withStyle(ChatFormatting.DARK_GRAY))
                .append(commandLink("[/duel]", "/duel",
                        ChatFormatting.GREEN, "Safe practice duels")));
        chat(source, Component.literal("║ Click a relic name to inspect it. Hold [Shift] on a tooltip for exact numbers.")
                .withStyle(ChatFormatting.DARK_GRAY, ChatFormatting.ITALIC));
        chat(source, Component.literal("╚══ ✦ RELICBOUND CODEX ✦ ══╝")
                .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
    }

    /** Public so tests / callers can verify the exact 4-line onboarding card. */
    public static List<Component> buildWelcomeCard(String name) {
        String safeName = name == null || name.isBlank() ? "Player" : name;
        List<Component> lines = new ArrayList<>(4);
        lines.add(Component.literal("[PESU MC S4] ")
                .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)
                .append(Component.literal("Welcome, " + safeName + "!")
                        .withStyle(ChatFormatting.WHITE)));
        lines.add(Component.literal("[J] ").withStyle(ChatFormatting.YELLOW)
                .append(Component.literal("Quests").withStyle(ChatFormatting.WHITE))
                .append(Component.literal("  •  ").withStyle(ChatFormatting.DARK_GRAY))
                .append(Component.literal("[M] ").withStyle(ChatFormatting.YELLOW))
                .append(Component.literal("Map & Claims").withStyle(ChatFormatting.WHITE))
                .append(Component.literal("  •  ").withStyle(ChatFormatting.DARK_GRAY))
                .append(Component.literal("[V] ").withStyle(ChatFormatting.YELLOW))
                .append(Component.literal("Voice").withStyle(ChatFormatting.WHITE)));
        Component guide = commandLink("[/relics guide]", "/relics guide",
                ChatFormatting.AQUA, "Click to open the Relic Codex");
        Component leaderboard = commandLink("[/relics leaderboard]", "/relics leaderboard",
                ChatFormatting.LIGHT_PURPLE, "Click to view the leaderboard");
        lines.add(Component.literal("Relicbound: ").withStyle(ChatFormatting.GRAY)
                .append(guide)
                .append(Component.literal("  ").withStyle(ChatFormatting.DARK_GRAY))
                .append(leaderboard));
        Component testRange = commandLink("[/relics test]", "/relics test",
                ChatFormatting.GREEN, "Test every weapon safely on your own island");
        lines.add(Component.literal("Want to test every weapon safely? Try ")
                .withStyle(ChatFormatting.GRAY)
                .append(testRange));
        return lines;
    }

    private static int relicWelcome(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx) {
        String name = ctx.getSource().getEntity() instanceof ServerPlayer sp
                ? sp.getName().getString() : "Player";
        for (Component line : buildWelcomeCard(name)) {
            chat(ctx.getSource(), line);
        }
        return 1;
    }

    private static int relicInfo(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        String rawId = StringArgumentType.getString(ctx, "id").trim();
        RelicType rt = RelicType.byId(rawId);
        if (rt == null) {
            source.sendFailure(Component.literal("Unknown relic id. Try: "
                    + String.join(", ", relicCommandIds())));
            return 0;
        }
        ServerPlayer sp = source.getEntity() instanceof ServerPlayer p ? p : null;
        if (sp != null && ServerPlayNetworking.canSend(sp, RelicGuideOpenPayload.TYPE)) {
            ServerPlayNetworking.send(sp, new RelicGuideOpenPayload(
                    rt.id, false, buildCompactLeaderboardSummaryLines(source.getServer())));
            return 1;
        }
        chat(source, Component.literal("╔══ ✦ " + rt.displayName.toUpperCase(Locale.ROOT)
                        + " ✦ ══╗")
                .withStyle(rt.color, ChatFormatting.BOLD));
        chat(source, Component.literal("║ Role: ").withStyle(ChatFormatting.DARK_GRAY)
                .append(Component.literal(rt.roleSummary()).withStyle(ChatFormatting.WHITE)));
        chat(source, Component.literal("║ Passive: ").withStyle(ChatFormatting.DARK_GRAY)
                .append(Component.literal(rt.passiveSummary(false)).withStyle(ChatFormatting.WHITE)));
        chat(source, Component.literal("║ Press [R]: ").withStyle(ChatFormatting.DARK_GRAY)
                .append(Component.literal(rt.activeSummary(false)).withStyle(ChatFormatting.AQUA)));
        if (rt.hasRealMythic() && !rt.mythicSummary().isEmpty()) {
            chat(source, Component.literal("║ ✦ MYTHIC 1-of-1 (separate variant): ")
                    .withStyle(ChatFormatting.DARK_GRAY)
                    .append(Component.literal(rt.mythicSummary())
                            .withStyle(ChatFormatting.LIGHT_PURPLE)));
        }
        chat(source, Component.literal("║ Unlock: ").withStyle(ChatFormatting.DARK_GRAY)
                .append(Component.literal(rt.unlockSummary()).withStyle(ChatFormatting.GOLD)));
        chat(source, Component.literal("║ Try it: ").withStyle(ChatFormatting.DARK_GRAY)
                .append(commandLink("[/relics test]", "/relics test",
                        ChatFormatting.GREEN, "Enter the test range"))
                .append(Component.literal("  •  ").withStyle(ChatFormatting.DARK_GRAY))
                .append(commandLink("[/relics test give " + rt.commandId() + "]", 
                        "/relics test give " + rt.commandId(),
                        ChatFormatting.AQUA, "Equip this relic in the test range"))
                .append(Component.literal("  •  ").withStyle(ChatFormatting.DARK_GRAY))
                .append(commandLink("[/relics guide]", "/relics guide",
                        ChatFormatting.GOLD, "Open the Relic Codex")));
        chat(source, Component.literal("╚══ ✦ " + rt.displayName.toUpperCase(Locale.ROOT)
                        + " ✦ ══╝")
                .withStyle(rt.color, ChatFormatting.BOLD));
        return 1;
    }

    private static String resolvePlayerLabel(MinecraftServer server, String raw) {
        if (raw == null || raw.isBlank()) return "Unknown";
        String trimmed = raw.trim();
        try {
            UUID uuid = UUID.fromString(trimmed);
            if (RelicboundMod.STATE != null) {
                String name = RelicboundMod.STATE.displayName(uuid);
                if (name != null && !name.isBlank() && !name.equals(uuid.toString())) return name;
            }
            if (server != null) {
                ServerPlayer online = server.getPlayerList().getPlayer(uuid);
                if (online != null) return online.getName().getString();
            }
            return trimmed;
        } catch (IllegalArgumentException ignored) {
            return trimmed;
        }
    }

    private static List<Map.Entry<String, Double>> normalizeParkour(
            MinecraftServer server, List<Map.Entry<String, Double>> raw) {
        Map<String, Double> merged = new LinkedHashMap<>();
        if (raw != null) {
            for (Map.Entry<String, Double> entry : raw) {
                if (entry == null || entry.getKey() == null || entry.getValue() == null) continue;
                if (entry.getValue() <= 0.0) continue;
                String name = resolvePlayerLabel(server, entry.getKey());
                merged.merge(name, entry.getValue(), Math::min);
            }
        }
        return RelicLeaderboard.sortAsc(merged);
    }

    private static List<Map.Entry<String, Integer>> normalizeScores(
            MinecraftServer server, List<Map.Entry<String, Integer>> raw) {
        Map<String, Integer> merged = new LinkedHashMap<>();
        if (raw != null) {
            for (Map.Entry<String, Integer> entry : raw) {
                if (entry == null || entry.getKey() == null || entry.getValue() == null) continue;
                if (entry.getValue() <= 0) continue;
                String name = resolvePlayerLabel(server, entry.getKey());
                merged.merge(name, entry.getValue(), Integer::sum);
            }
        }
        return RelicLeaderboard.sortDesc(merged);
    }

    private static List<Map.Entry<String, Integer>> collectQuestCounts(MinecraftServer server) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        if (server == null) return new ArrayList<>();
        try {
            Path path = server.getWorldPath(LevelResource.ROOT).resolve("relicbound_quests.json");
            Map<String, QuestManager.PlayerQuestData> data = QuestManager.readQuestData(path, msg -> { });
            for (Map.Entry<String, QuestManager.PlayerQuestData> entry : data.entrySet()) {
                QuestManager.PlayerQuestData d = entry.getValue();
                int count = d == null || d.claimed == null ? 0 : d.claimed.size();
                if (count <= 0) continue;
                String name = resolvePlayerLabel(server, entry.getKey());
                counts.merge(name, count, Integer::sum);
            }
        } catch (Throwable ignored) {
            // Missing/unreadable quest file simply shows an empty board.
        }
        return RelicLeaderboard.sortDesc(counts);
    }

    private static int peakElo(DuelStatsStore.PlayerStats stats) {
        if (stats == null || stats.ratings == null || stats.ratings.isEmpty()) {
            return DuelStatsStore.DEFAULT_RATING;
        }
        int best = Integer.MIN_VALUE;
        for (Integer rating : stats.ratings.values()) {
            if (rating != null) best = Math.max(best, rating);
        }
        return best == Integer.MIN_VALUE ? DuelStatsStore.DEFAULT_RATING : best;
    }

    private static final class LeaderboardSnapshot {
        List<Map.Entry<String, Double>> spiralTimes = new ArrayList<>();
        List<Map.Entry<String, Double>> lineTimes = new ArrayList<>();
        List<DuelStatsStore.PlayerStats> duelStats = new ArrayList<>();
        List<Map.Entry<String, Integer>> duelWins = new ArrayList<>();
        Map<String, Integer> bossMvps = new LinkedHashMap<>();
        List<Map.Entry<String, Integer>> bossKills = new ArrayList<>();
        List<Map.Entry<String, Integer>> tournamentWins = new ArrayList<>();
        List<Map.Entry<String, Integer>> questCounts = new ArrayList<>();
    }

    private static LeaderboardSnapshot collectLeaderboard(MinecraftServer server) {
        LeaderboardSnapshot snap = new LeaderboardSnapshot();

        // Parkour: Spiral & Line best times (ascending seconds).
        snap.spiralTimes = normalizeParkour(server,
                RelicboundMod.TOURNAMENTS.topParkourBestSeconds("spiral", 5));
        snap.lineTimes = normalizeParkour(server,
                RelicboundMod.TOURNAMENTS.topParkourBestSeconds("line", 5));

        // Duels: lifetime wins + peak Elo for display.
        if (RelicboundMod.DUELS != null) {
            List<DuelStatsStore.PlayerStats> raw = RelicboundMod.DUELS.stats.topByWins(5);
            if (raw != null) {
                Map<String, Integer> wins = new LinkedHashMap<>();
                for (DuelStatsStore.PlayerStats stats : raw) {
                    if (stats == null || stats.wins <= 0) continue;
                    snap.duelStats.add(stats);
                    String name = stats.name == null || stats.name.isBlank()
                            ? resolvePlayerLabel(server, stats.uuid == null ? "" : stats.uuid.toString())
                            : stats.name.trim();
                    wins.merge(name, stats.wins, Integer::sum);
                }
                snap.duelWins = RelicLeaderboard.sortDesc(wins);
            }
        }

        // Bosses: persisted lifetime kills + MVP awards.
        Map<UUID, Integer> kills = RelicboundMod.STATE == null
                ? Map.of() : RelicboundMod.STATE.getBossKills();
        Map<UUID, Integer> mvps = RelicboundMod.STATE == null
                ? Map.of() : RelicboundMod.STATE.getBossMvps();
        Map<String, Integer> killByName = new LinkedHashMap<>();
        for (Map.Entry<UUID, Integer> entry : kills.entrySet()) {
            int value = entry.getValue() == null ? 0 : entry.getValue();
            if (value <= 0) continue;
            String name = resolvePlayerLabel(server, entry.getKey() == null ? "" : entry.getKey().toString());
            killByName.merge(name, value, Integer::sum);
        }
        for (Map.Entry<UUID, Integer> entry : mvps.entrySet()) {
            int value = entry.getValue() == null ? 0 : entry.getValue();
            if (value <= 0) continue;
            String name = resolvePlayerLabel(server, entry.getKey() == null ? "" : entry.getKey().toString());
            snap.bossMvps.merge(name, value, Integer::sum);
        }
        snap.bossKills = RelicLeaderboard.sortDesc(killByName);

        // Tournaments: lifetime wins.
        snap.tournamentWins = normalizeScores(server,
                RelicboundMod.TOURNAMENTS.topTournamentWins(5));

        // Quests: claimed quest counts from the quest save.
        snap.questCounts = collectQuestCounts(server);
        return snap;
    }

    /** Pre-formatted compact leaderboard lines for the client Relic Codex screen. */
    public static List<String> buildCompactLeaderboardSummaryLines(MinecraftServer server) {
        LeaderboardSnapshot snap = collectLeaderboard(server);
        List<String> out = new ArrayList<>();
        out.add("PARKOUR — SPIRAL (best time)");
        appendTimeSummary(out, snap.spiralTimes, 5);
        out.add("");
        out.add("PARKOUR — LINE (best time)");
        appendTimeSummary(out, snap.lineTimes, 5);
        out.add("");
        out.add("DUELS — TOP WINS");
        int shown = 0;
        if (snap.duelStats != null) {
            for (DuelStatsStore.PlayerStats stats : snap.duelStats) {
                if (stats == null || stats.wins <= 0 || shown >= 5) continue;
                shown++;
                String name = stats.name == null || stats.name.isBlank() ? "?" : stats.name;
                out.add(rankBadge(shown) + " " + name + " — " + stats.wins + "W/"
                        + stats.losses + "L • " + peakElo(stats) + " Elo");
            }
        }
        if (shown == 0) out.add("No duel matches recorded yet.");
        out.add("");
        out.add("BOSSES — TOP KILLS");
        appendIntSummary(out, snap.bossKills, "boss kill(s)", 5);
        out.add("");
        out.add("TOURNAMENTS — WINS");
        appendIntSummary(out, snap.tournamentWins, "win(s)", 5);
        out.add("");
        out.add("QUESTS — CLAIMED");
        appendIntSummary(out, snap.questCounts, "quest(s)", 5);
        if (out.size() > RelicGuideOpenPayload.MAX_LEADERBOARD_LINES) {
            return new ArrayList<>(out.subList(0, RelicGuideOpenPayload.MAX_LEADERBOARD_LINES));
        }
        return out;
    }

    private static void appendTimeSummary(List<String> out, List<Map.Entry<String, Double>> entries,
                                          int limit) {
        int shown = 0;
        if (entries != null) {
            for (Map.Entry<String, Double> entry : entries) {
                if (shown >= limit) break;
                shown++;
                out.add(rankBadge(shown) + " " + entry.getKey() + " — "
                        + String.format(Locale.ROOT, "%.2fs", entry.getValue()));
            }
        }
        if (shown == 0) out.add("No parkour times recorded yet.");
    }

    private static void appendIntSummary(List<String> out, List<Map.Entry<String, Integer>> entries,
                                         String unit, int limit) {
        int shown = 0;
        if (entries != null) {
            for (Map.Entry<String, Integer> entry : entries) {
                if (shown >= limit) break;
                shown++;
                out.add(rankBadge(shown) + " " + entry.getKey() + " — "
                        + entry.getValue() + " " + unit);
            }
        }
        if (shown == 0) out.add("No records yet.");
    }

    private static void printTimeBoard(CommandSourceStack source, String title,
                                       List<Map.Entry<String, Double>> entries, int limit) {
        sendHeader(source, title);
        int shown = 0;
        if (entries != null) {
            for (Map.Entry<String, Double> entry : entries) {
                if (shown >= limit) break;
                shown++;
                String line = rankBadge(shown) + " " + entry.getKey() + " — "
                        + String.format(Locale.ROOT, "%.2fs", entry.getValue());
                chat(source, Component.literal(line).withStyle(rankColor(shown)));
            }
        }
        if (shown == 0) {
            chat(source, Component.literal("No parkour times recorded yet.").withStyle(ChatFormatting.DARK_GRAY));
        }
        sendFooter(source);
    }

    private static void printDuelBoard(CommandSourceStack source,
                                       List<DuelStatsStore.PlayerStats> statsList, int limit) {
        sendHeader(source, "DUELS — TOP WINS");
        int shown = 0;
        if (statsList != null) {
            for (DuelStatsStore.PlayerStats stats : statsList) {
                if (stats == null || stats.wins <= 0 || shown >= limit) continue;
                shown++;
                String name = stats.name == null || stats.name.isBlank() ? "?" : stats.name;
                String line = rankBadge(shown) + " " + name + " — " + stats.wins + "W/"
                        + stats.losses + "L • " + peakElo(stats) + " Elo";
                chat(source, Component.literal(line).withStyle(rankColor(shown)));
            }
        }
        if (shown == 0) {
            chat(source, Component.literal("No duel matches recorded yet.").withStyle(ChatFormatting.DARK_GRAY));
        }
        sendFooter(source);
    }

    private static void printBossBoard(CommandSourceStack source,
                                       List<Map.Entry<String, Integer>> kills,
                                       Map<String, Integer> mvps, int limit) {
        sendHeader(source, "BOSSES — TOP KILLS");
        int shown = 0;
        if (kills != null) {
            for (Map.Entry<String, Integer> entry : kills) {
                if (shown >= limit) break;
                shown++;
                int mvp = mvps.getOrDefault(entry.getKey(), 0);
                String line = rankBadge(shown) + " " + entry.getKey() + " — " + entry.getValue()
                        + " boss kill(s) • " + mvp + " MVP";
                chat(source, Component.literal(line).withStyle(rankColor(shown)));
            }
        }
        if (shown == 0) {
            chat(source, Component.literal("No boss raids recorded yet.").withStyle(ChatFormatting.DARK_GRAY));
        }
        sendFooter(source);
    }

    private static void printIntBoard(CommandSourceStack source, String title,
                                      List<Map.Entry<String, Integer>> entries,
                                      String unit, int limit) {
        sendHeader(source, title);
        int shown = 0;
        if (entries != null) {
            for (Map.Entry<String, Integer> entry : entries) {
                if (shown >= limit) break;
                shown++;
                String line = rankBadge(shown) + " " + entry.getKey() + " — "
                        + entry.getValue() + " " + unit;
                chat(source, Component.literal(line).withStyle(rankColor(shown)));
            }
        }
        if (shown == 0) {
            chat(source, Component.literal("No records yet.").withStyle(ChatFormatting.DARK_GRAY));
        }
        sendFooter(source);
    }

    private static int showLeaderboard(
            com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx, String rawMode) {
        CommandSourceStack source = ctx.getSource();
        String mode = rawMode == null ? "all" : rawMode.trim().toLowerCase(Locale.ROOT);
        if (!mode.equals("all") && !mode.equals("parkour") && !mode.equals("duels")
                && !mode.equals("bosses") && !mode.equals("tournaments") && !mode.equals("quests")) {
            source.sendFailure(Component.literal(
                    "Unknown leaderboard board. Use: all, parkour, duels, bosses, tournaments, quests."));
            return 0;
        }
        LeaderboardSnapshot snap = collectLeaderboard(source.getServer());
        if (mode.equals("all") || mode.equals("parkour")) {
            printTimeBoard(source, "PARKOUR — SPIRAL (best time)", snap.spiralTimes, 5);
            printTimeBoard(source, "PARKOUR — LINE (best time)", snap.lineTimes, 5);
        }
        if (mode.equals("all") || mode.equals("duels")) {
            printDuelBoard(source, snap.duelStats, 5);
        }
        if (mode.equals("all") || mode.equals("bosses")) {
            printBossBoard(source, snap.bossKills, snap.bossMvps, 5);
        }
        if (mode.equals("all") || mode.equals("tournaments")) {
            printIntBoard(source, "TOURNAMENTS — WINS", snap.tournamentWins, "win(s)", 5);
        }
        if (mode.equals("all") || mode.equals("quests")) {
            printIntBoard(source, "QUESTS — CLAIMED", snap.questCounts, "quest(s)", 5);
        }
        if (mode.equals("all")) {
            chat(source, Component.literal("Earn season titles by holding #1 — run /relics title.")
                    .withStyle(ChatFormatting.DARK_GRAY, ChatFormatting.ITALIC));
        }
        return 1;
    }

    private static ChatFormatting titleColor(String title) {
        if (title == null) return ChatFormatting.GRAY;
        return switch (title) {
            case "[Parkour King]" -> ChatFormatting.AQUA;
            case "[Duel Champion]" -> ChatFormatting.RED;
            case "[Boss Slayer]" -> ChatFormatting.DARK_PURPLE;
            case "[Grand Champion]" -> ChatFormatting.GOLD;
            case "[Quest Master]" -> ChatFormatting.LIGHT_PURPLE;
            default -> ChatFormatting.GRAY;
        };
    }

    private static int showTitles(
            com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx, ServerPlayer target) {
        CommandSourceStack source = ctx.getSource();
        String playerName = target.getName().getString();
        LeaderboardSnapshot snap = collectLeaderboard(source.getServer());
        List<String> titles = RelicLeaderboard.earnedTitlesForPlayer(
                playerName,
                snap.spiralTimes,
                snap.lineTimes,
                snap.duelWins,
                snap.bossKills,
                snap.tournamentWins,
                snap.questCounts);
        sendHeader(source, "SEASON TITLES — " + playerName);
        if (titles.isEmpty()) {
            chat(source, Component.literal("No #1 spots yet — climb /relics leaderboard to earn a title!")
                    .withStyle(ChatFormatting.GRAY));
            return 1;
        }
        for (String title : titles) {
            chat(source, Component.literal(title)
                    .withStyle(titleColor(title), ChatFormatting.BOLD));
        }
        chat(source, Component.literal("Chat preview: " + String.join(" ", titles) + " " + playerName)
                .withStyle(ChatFormatting.GRAY));
        return 1;
    }

    // ==================================================================
    // Pure-Java leaderboard ranking/title helpers (unit-testable)
    // ==================================================================

    /**
     * Pure ranking/title logic shared by /relics leaderboard and /relics title.
     * No Minecraft/Brigadier types so plain JUnit can exercise it directly.
     */
    public static final class RelicLeaderboard {
        private RelicLeaderboard() {
        }

        private static <V extends Comparable<? super V>> int compareDesc(V a, V b) {
            if (a == null && b == null) return 0;
            if (a == null) return 1;
            if (b == null) return -1;
            return b.compareTo(a);
        }

        private static <V extends Comparable<? super V>> int compareAsc(V a, V b) {
            if (a == null && b == null) return 0;
            if (a == null) return 1;
            if (b == null) return -1;
            return a.compareTo(b);
        }

        private static int compareKeys(Object a, Object b) {
            int c = String.valueOf(a).compareToIgnoreCase(String.valueOf(b));
            return c != 0 ? c : String.valueOf(a).compareTo(String.valueOf(b));
        }

        public static <K, V extends Comparable<? super V>> List<Map.Entry<K, V>> sortDesc(
                Map<K, V> scores) {
            List<Map.Entry<K, V>> out = new ArrayList<>();
            if (scores != null) {
                for (Map.Entry<K, V> entry : scores.entrySet()) {
                    if (entry != null && entry.getKey() != null) {
                        out.add(new AbstractMap.SimpleImmutableEntry<>(entry.getKey(), entry.getValue()));
                    }
                }
            }
            out.sort((a, b) -> {
                int c = compareDesc(a.getValue(), b.getValue());
                return c != 0 ? c : compareKeys(a.getKey(), b.getKey());
            });
            return out;
        }

        public static <K, V extends Comparable<? super V>> List<Map.Entry<K, V>> sortAsc(
                Map<K, V> scores) {
            List<Map.Entry<K, V>> out = new ArrayList<>();
            if (scores != null) {
                for (Map.Entry<K, V> entry : scores.entrySet()) {
                    if (entry != null && entry.getKey() != null) {
                        out.add(new AbstractMap.SimpleImmutableEntry<>(entry.getKey(), entry.getValue()));
                    }
                }
            }
            out.sort((a, b) -> {
                int c = compareAsc(a.getValue(), b.getValue());
                return c != 0 ? c : compareKeys(a.getKey(), b.getKey());
            });
            return out;
        }

        public static <K, V extends Comparable<? super V>> List<Map.Entry<K, V>> sortDesc(
                List<Map.Entry<K, V>> entries) {
            List<Map.Entry<K, V>> out = new ArrayList<>();
            if (entries != null) {
                for (Map.Entry<K, V> entry : entries) {
                    if (entry != null && entry.getKey() != null) {
                        out.add(new AbstractMap.SimpleImmutableEntry<>(entry.getKey(), entry.getValue()));
                    }
                }
            }
            out.sort((a, b) -> {
                int c = compareDesc(a.getValue(), b.getValue());
                return c != 0 ? c : compareKeys(a.getKey(), b.getKey());
            });
            return out;
        }

        public static <K, V extends Comparable<? super V>> List<Map.Entry<K, V>> sortAsc(
                List<Map.Entry<K, V>> entries) {
            List<Map.Entry<K, V>> out = new ArrayList<>();
            if (entries != null) {
                for (Map.Entry<K, V> entry : entries) {
                    if (entry != null && entry.getKey() != null) {
                        out.add(new AbstractMap.SimpleImmutableEntry<>(entry.getKey(), entry.getValue()));
                    }
                }
            }
            out.sort((a, b) -> {
                int c = compareAsc(a.getValue(), b.getValue());
                return c != 0 ? c : compareKeys(a.getKey(), b.getKey());
            });
            return out;
        }

        public static <K, V extends Comparable<? super V>> List<Map.Entry<K, V>> topDesc(
                Map<K, V> scores, int limit) {
            if (limit <= 0) return new ArrayList<>();
            List<Map.Entry<K, V>> sorted = sortDesc(scores);
            return new ArrayList<>(sorted.subList(0, Math.min(limit, sorted.size())));
        }

        private static boolean isTopDesc(String player, List<Map.Entry<String, Integer>> entries) {
            if (player == null || entries == null || entries.isEmpty()) return false;
            List<Map.Entry<String, Integer>> sorted = sortDesc(entries);
            if (sorted.isEmpty()) return false;
            Map.Entry<String, Integer> top = sorted.get(0);
            if (top.getKey() == null || top.getValue() == null || top.getValue() <= 0) return false;
            return top.getKey().trim().equalsIgnoreCase(player.trim());
        }

        private static boolean isTopTime(String player, List<Map.Entry<String, Double>> entries) {
            if (player == null || entries == null || entries.isEmpty()) return false;
            List<Map.Entry<String, Double>> sorted = sortAsc(entries);
            if (sorted.isEmpty()) return false;
            Map.Entry<String, Double> top = sorted.get(0);
            if (top.getKey() == null || top.getValue() == null || top.getValue() <= 0.0) return false;
            return top.getKey().trim().equalsIgnoreCase(player.trim());
        }

        /**
         * Returns the cosmetic season titles earned by holding #1 across the
         * 5 leaderboard categories, in stable display order.
         */
        public static List<String> earnedTitlesForPlayer(
                String playerName,
                List<Map.Entry<String, Double>> spiralTimes,
                List<Map.Entry<String, Double>> lineTimes,
                List<Map.Entry<String, Integer>> duelWins,
                List<Map.Entry<String, Integer>> bossKills,
                List<Map.Entry<String, Integer>> tournamentWins,
                List<Map.Entry<String, Integer>> questCounts) {
            List<String> titles = new ArrayList<>();
            if (isTopTime(playerName, spiralTimes) || isTopTime(playerName, lineTimes)) {
                titles.add("[Parkour King]");
            }
            if (isTopDesc(playerName, duelWins)) titles.add("[Duel Champion]");
            if (isTopDesc(playerName, bossKills)) titles.add("[Boss Slayer]");
            if (isTopDesc(playerName, tournamentWins)) titles.add("[Grand Champion]");
            if (isTopDesc(playerName, questCounts)) titles.add("[Quest Master]");
            return titles;
        }

        public static List<String> earnedTitlesForPlayer(
                String playerName,
                Map<String, Double> parkourBestTimes,
                Map<String, Integer> duelWins,
                Map<String, Integer> bossKills,
                Map<String, Integer> tournamentWins,
                Map<String, Integer> questCounts) {
            List<Map.Entry<String, Double>> parkour = sortAsc(parkourBestTimes);
            return earnedTitlesForPlayer(playerName, parkour, new ArrayList<>(),
                    sortDesc(duelWins), sortDesc(bossKills),
                    sortDesc(tournamentWins), sortDesc(questCounts));
        }
    }

    private static boolean hasGamemasterPermission(CommandSourceStack source) {
        return source != null && source.permissions().hasPermission(
                net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER);
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack>
    parkourSubcommand() {
        return Commands.literal("parkour")
                .executes(ctx -> {
                    if (!hasGamemasterPermission(ctx.getSource())) {
                        ctx.getSource().sendFailure(Component.literal(
                                "Only server operators can preview parkour courses. "
                                        + "Use /relics parkour practice to play.")
                                .withStyle(ChatFormatting.RED));
                        return 0;
                    }
                    return previewParkour(ctx, null);
                })
                .then(Commands.literal("practice")
                        .executes(ctx -> practiceParkour(ctx, null))
                        .then(Commands.argument("course", StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    for (String id : ParkourCourse.availableIds()) {
                                        builder.suggest(id);
                                    }
                                    return builder.buildFuture();
                                })
                                .executes(ctx -> practiceParkour(ctx,
                                        StringArgumentType.getString(ctx, "course")))))
                .then(Commands.argument("course", StringArgumentType.word())
                        .requires(RelicboundCommands::hasGamemasterPermission)
                        .suggests((ctx, builder) -> {
                            for (String id : ParkourCourse.availableIds()) {
                                builder.suggest(id);
                            }
                            return builder.buildFuture();
                        })
                        .executes(ctx -> previewParkour(ctx,
                                StringArgumentType.getString(ctx, "course"))));
    }

    private static int practiceParkour(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx,
                                       String courseId)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer sp = ctx.getSource().getPlayerOrException();
        String denial = SessionLock.canEnterExclusiveSession(sp, false, "parkour practice");
        if (denial != null) {
            sp.sendSystemMessage(Component.literal("[Parkour] " + denial)
                    .withStyle(ChatFormatting.RED), true);
            return 0;
        }
        boolean started = RelicboundMod.TOURNAMENTS.startParkourPractice(
                ctx.getSource().getServer(), sp, courseId);
        if (!started) return 0;
        return 1;
    }

    /** Shared /relics parkour executor for the random and explicit-course forms. */
    private static int previewParkour(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx,
                                      String courseId) {
        if (!hasGamemasterPermission(ctx.getSource())) {
            ctx.getSource().sendFailure(Component.literal(
                    "Only server operators can preview parkour courses.")
                    .withStyle(ChatFormatting.RED));
            return 0;
        }
        ServerPlayer previewPlayer = ctx.getSource().getPlayer();
        if (previewPlayer != null) {
            if (denyIfInTestRange(ctx.getSource(), previewPlayer, "preview parkour")) {
                return 0;
            }
            String denial = SessionLock.canEnterExclusiveSession(
                    previewPlayer, false, "parkour preview");
            if (denial != null) {
                previewPlayer.sendSystemMessage(Component.literal("[Parkour] " + denial)
                        .withStyle(ChatFormatting.RED));
                return 0;
            }
        }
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
                                    + "void resets are active; /relics stop returns you to where you were.")
                    .withStyle(ChatFormatting.AQUA), false);
            return 1;
        }
        ctx.getSource().sendSuccess(() -> Component.literal(
                        "[Relicbound] Parkour '" + placed
                                + "' placed. Use /relics tp to inspect it, then /relics stop to clear it.")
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
                            if (denyIfInTestRange(ctx.getSource(), sp, "duel")) return 0;
                            return RelicboundMod.DUELS.denyDuel(ctx.getSource().getServer(), sp, null) ? 1 : 0;
                        })
                        .then(Commands.argument("player", StringArgumentType.word()).executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            if (denyIfInTestRange(ctx.getSource(), sp, "duel")) return 0;
                            return RelicboundMod.DUELS.denyDuel(ctx.getSource().getServer(), sp,
                                    StringArgumentType.getString(ctx, "player")) ? 1 : 0;
                        })))
                .then(Commands.literal("preview")
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            if (denyIfInTestRange(ctx.getSource(), sp, "duel")) return 0;
                            RelicboundMod.DUELS.previewIncomingRequest(sp);
                            return 1;
                        })
                        .then(Commands.argument("player", StringArgumentType.word()).executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            if (denyIfInTestRange(ctx.getSource(), sp, "duel")) return 0;
                            RelicboundMod.DUELS.previewIncomingRequest(sp);
                            return 1;
                        })))
                .then(Commands.literal("leave").executes(RelicboundCommands::duelForfeit))
                .then(Commands.literal("surrender").executes(RelicboundCommands::duelForfeit))
                .then(Commands.literal("forfeit").executes(RelicboundCommands::duelForfeit))
                .then(Commands.literal("toggle").executes(ctx -> {
                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                    if (denyIfInTestRange(ctx.getSource(), sp, "duel")) return 0;
                    RelicboundMod.DUELS.toggleRequests(sp);
                    return 1;
                }))
                .then(Commands.literal("stats")
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            if (denyIfInTestRange(ctx.getSource(), sp, "duel")) return 0;
                            RelicboundMod.DUELS.showStats(sp);
                            return 1;
                        })
                        .then(Commands.argument("player", EntityArgument.player()).executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            if (denyIfInTestRange(ctx.getSource(), sp, "duel")) return 0;
                            ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
                            RelicboundMod.DUELS.showStats(sp, target);
                            return 1;
                        })))
                .then(Commands.literal("top")
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            if (denyIfInTestRange(ctx.getSource(), sp, "duel")) return 0;
                            RelicboundMod.DUELS.showTop(sp, "wins");
                            return 1;
                        })
                        .then(Commands.argument("mode", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(topModes(), b))
                                .executes(ctx -> {
                                    ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                    if (denyIfInTestRange(ctx.getSource(), sp, "duel")) return 0;
                                    RelicboundMod.DUELS.showTop(sp,
                                            StringArgumentType.getString(ctx, "mode"));
                                    return 1;
                                })))
                .then(Commands.literal("_inv")
                        .then(Commands.argument("snapshotId", StringArgumentType.word()).executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            if (denyIfInTestRange(ctx.getSource(), sp, "duel")) return 0;
                            return RelicboundMod.DUELS.showSnapshot(ctx.getSource().getServer(), sp,
                                    StringArgumentType.getString(ctx, "snapshotId")) ? 1 : 0;
                        })));
    }

    private static int duelForfeit(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer sp = ctx.getSource().getPlayerOrException();
        if (denyIfInTestRange(ctx.getSource(), sp, "duel")) return 0;
        RelicboundMod.DUELS.forfeit(ctx.getSource().getServer(), sp);
        return 1;
    }

    private static int specCommand(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx,
                                   String targetName)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer sp = ctx.getSource().getPlayerOrException();
        if (RelicboundMod.DUELS.isSpectating(sp.getUUID())) {
            // Leaving spectate mode must remain possible even though spectating
            // is itself a SessionLock exclusive session.
            return RelicboundMod.DUELS.spectate(ctx.getSource().getServer(), sp, null) ? 1 : 0;
        }
        String denial = SessionLock.canEnterExclusiveSession(sp, false, "spectating a duel");
        if (denial != null) {
            sp.sendSystemMessage(Component.literal("[Duel] " + denial)
                    .withStyle(ChatFormatting.RED));
            return 0;
        }
        return RelicboundMod.DUELS.spectate(ctx.getSource().getServer(), sp, targetName) ? 1 : 0;
    }

    private static boolean denyIfInTestRange(CommandSourceStack source, ServerPlayer player,
                                             String action) {
        if (player != null && RelicboundMod.TEST_RANGE != null
                && RelicboundMod.TEST_RANGE.isInTestRange(player)) {
            source.sendFailure(Component.literal(
                    "[Test Range] Run /relics test leave before you " + action + ".")
                    .withStyle(ChatFormatting.RED));
            return true;
        }
        return false;
    }

    private static boolean denyIfTournament(CommandSourceStack source, ServerPlayer player, String action) {
        if (denyIfInTestRange(source, player, action)) return true;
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

    /** Blocks item-granting commands while the player has a temporary/vaulted inventory. */
    private static boolean denyIfSessionItemBlocked(ServerPlayer player) {
        if (player == null) return false;
        if (!SessionLock.isProtectedTemporaryInventory(player)
                && !ProgressionGuard.shouldSuppressProgression(player)) {
            return false;
        }
        player.sendSystemMessage(Component.literal(
                        "[Relics] Finish or leave your current session before claiming or crafting items.")
                .withStyle(ChatFormatting.RED));
        return true;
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
        if (p1.getUUID().equals(p2.getUUID())) {
            ctx.getSource().sendFailure(Component.literal(
                    "[Duels] Pick two different players."));
            return 0;
        }
        String denial1 = SessionLock.canEnterExclusiveSession(p1, false, "a duel");
        if (denial1 != null) {
            ctx.getSource().sendFailure(Component.literal(
                    "[Duels] " + p1.getName().getString() + ": " + denial1)
                    .withStyle(ChatFormatting.RED));
            return 0;
        }
        String denial2 = SessionLock.canEnterExclusiveSession(p2, false, "a duel");
        if (denial2 != null) {
            ctx.getSource().sendFailure(Component.literal(
                    "[Duels] " + p2.getName().getString() + ": " + denial2)
                    .withStyle(ChatFormatting.RED));
            return 0;
        }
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
