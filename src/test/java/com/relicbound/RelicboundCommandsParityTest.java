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
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * /relic and /relics must expose the same complete subcommand tree; only the
 * no-argument root handler differs (guide vs Relic Codex overview).
 */
class RelicboundCommandsParityTest {

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void relicAndRelicsExposeIdenticalSubcommandTrees() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        RelicboundCommands.register(dispatcher);

        CommandNode<CommandSourceStack> relic = dispatcher.getRoot().getChild("relic");
        CommandNode<CommandSourceStack> relics = dispatcher.getRoot().getChild("relics");
        assertNotNull(relic, "/relic root must be registered");
        assertNotNull(relics, "/relics root must be registered");

        Map<String, String> relicTree = collectChildTree(relic);
        Map<String, String> relicsTree = collectChildTree(relics);
        assertFalse(relicTree.isEmpty(), "/relic must expose subcommands");

        assertEquals(relicTree.keySet(), relicsTree.keySet(),
                "/relic and /relics must expose identical subcommand paths");
        assertEquals(relicTree, relicsTree,
                "/relic and /relics subcommand node kinds/argument types/executors must match");

        List<String> requiredPaths = List.of(
                "literal:guide",
                "literal:info/argument:id",
                "literal:test/literal:give/argument:relic",
                "literal:leaderboard/argument:board",
                "literal:status",
                "literal:reload",
                "literal:submit",
                "literal:start/argument:event/argument:arg2/argument:arg3",
                "literal:craft/argument:relic_id",
                "literal:choose/argument:relic_id",
                "literal:token",
                "literal:give/argument:target/argument:relic_id");
        for (String path : requiredPaths) {
            assertTrue(relicTree.containsKey(path), "Missing shared subcommand path: " + path);
            assertTrue(relicsTree.containsKey(path), "/relics missing shared subcommand path: " + path);
        }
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
