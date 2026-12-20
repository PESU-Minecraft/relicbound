package com.relicbound;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * /relics is the sole Relicbound command root and exposes the complete unified
 * subcommand tree. The legacy singular root must not be registered.
 */
class RelicboundCommandsParityTest {

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void relicsIsSoleRootAndExposesCompleteUnifiedSubcommandTree() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        RelicboundCommands.register(dispatcher);

        assertNull(dispatcher.getRoot().getChild("relic"),
                "Legacy singular root must not be registered");
        CommandNode<CommandSourceStack> relics = dispatcher.getRoot().getChild("relics");
        assertNotNull(relics, "/relics root must be registered");

        Map<String, String> relicsTree = collectChildTree(relics);
        assertFalse(relicsTree.isEmpty(), "/relics must expose subcommands");

        Set<String> expectedPaths = new LinkedHashSet<>(List.of(
                "literal:arena",
                "literal:arena/argument:id",
                "literal:blocktest",
                "literal:blocktest/literal:report",
                "literal:blocktest/literal:undo",
                "literal:choose",
                "literal:choose/argument:relic_id",
                "literal:craft",
                "literal:craft/argument:relic_id",
                "literal:give",
                "literal:give/argument:target",
                "literal:give/argument:target/argument:relic_id",
                "literal:guide",
                "literal:info",
                "literal:info/argument:id",
                "literal:leaderboard",
                "literal:leaderboard/argument:board",
                "literal:parkour",
                "literal:parkour/argument:course",
                "literal:parkour/literal:practice",
                "literal:parkour/literal:practice/argument:course",
                "literal:reload",
                "literal:selftest",
                "literal:skip",
                "literal:start",
                "literal:start/argument:event",
                "literal:start/argument:event/argument:arg2",
                "literal:start/argument:event/argument:arg2/argument:arg3",
                "literal:status",
                "literal:stop",
                "literal:submit",
                "literal:test",
                "literal:test/literal:dummy",
                "literal:test/literal:dummy/literal:reset",
                "literal:test/literal:enchants",
                "literal:test/literal:give",
                "literal:test/literal:give/argument:relic",
                "literal:test/literal:give/argument:relic/argument:flag",
                "literal:test/literal:give/argument:relic/literal:mythic",
                "literal:test/literal:leave",
                "literal:testkit",
                "literal:title",
                "literal:title/argument:player",
                "literal:token",
                "literal:tp",
                "literal:unlockrelics",
                "literal:welcome"));
        assertEquals(expectedPaths, relicsTree.keySet(),
                "/relics must expose the complete unified subcommand tree");
    }

    private static Map<String, String> collectChildTree(CommandNode<CommandSourceStack> root) {
        Map<String, String> paths = new TreeMap<>();
        List<String> duplicates = new ArrayList<>();
        collectChildren(root, "", paths, duplicates);
        assertEquals(List.of(), duplicates, "Duplicate subcommand paths registered");
        return paths;
    }

    private static void collectChildren(CommandNode<CommandSourceStack> parent,
                                        String prefix,
                                        Map<String, String> paths,
                                        List<String> duplicates) {
        for (CommandNode<CommandSourceStack> child : parent.getChildren()) {
            String token = (child instanceof LiteralCommandNode<CommandSourceStack> ? "literal:" : "argument:")
                    + child.getName();
            String path = prefix.isEmpty() ? token : prefix + "/" + token;
            if (paths.putIfAbsent(path, describe(child)) != null) {
                duplicates.add(path);
            }
            collectChildren(child, path, paths, duplicates);
        }
    }

    private static String describe(CommandNode<CommandSourceStack> node) {
        String executable = node.getCommand() != null ? "exec" : "no-exec";
        if (node instanceof ArgumentCommandNode<CommandSourceStack, ?> argument) {
            return "argument(" + argument.getType().getClass().getName() + ", " + executable + ")";
        }
        if (node instanceof LiteralCommandNode<CommandSourceStack>) {
            return "literal(" + executable + ")";
        }
        return node.getClass().getName() + "(" + executable + ")";
    }
}
