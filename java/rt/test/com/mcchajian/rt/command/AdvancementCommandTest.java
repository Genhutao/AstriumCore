package com.mcchajian.rt.command;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.SimplePluginManager;

/** Exercises command dispatch, the permission-filtered client tree and suggestion packet payloads. */
public final class AdvancementCommandTest {
    private static final UUID ALICE = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-000000000102");
    private static final String STORY = "minecraft:story/root";
    private static final String MINE = "minecraft:story/mine_stone";
    private static final String RECIPES = "minecraft:recipes/root";
    private static final String CRAFTING_RECIPE = "minecraft:recipes/decorations/crafting_table";
    private static final List<String> KEYS = List.of(CRAFTING_RECIPE, RECIPES, MINE, STORY);

    private AdvancementCommandTest() {
    }

    public static void main(String[] args) throws Exception {
        var manager = new SimplePluginManager();
        var players = new ArrayList<Player>();
        Server server = (Server) Proxy.newProxyInstance(Server.class.getClassLoader(), new Class<?>[]{Server.class},
                (proxy, method, values) -> switch (method.getName()) {
                    case "getPluginManager" -> manager;
                    case "getOnlinePlayers" -> List.copyOf(players);
                    case "getPlayer" -> players.stream().filter(player -> values[0].equals(player.getName())
                            || values[0].equals(player.getUniqueId())).findFirst().orElse(null);
                    default -> throw new AssertionError("Unexpected server method " + method);
                });
        Bukkit.setServer(server);
        Bukkit.setPluginManager(manager);
        AtomicBoolean commandPermission = new AtomicBoolean(true);
        AtomicBoolean selectorPermission = new AtomicBoolean(true);
        List<String> replies = new ArrayList<>();
        Player alice = player(server, "Alice", ALICE, commandPermission, selectorPermission, replies);
        players.add(alice);
        players.add(player(server, "Bob", BOB, new AtomicBoolean(false), new AtomicBoolean(false), new ArrayList<>()));
        verifySuggestions(alice, commandPermission, selectorPermission);
        verifyErrors(alice, selectorPermission, replies);
        System.out.println("R7 ADVANCEMENT COMMAND TEST PASS (tree, permissions, suggestion payloads, error handling)");
    }

    private static void verifySuggestions(CommandSender sender, AtomicBoolean commandPermission,
                                          AtomicBoolean selectorPermission) throws IOException {
        ClientNode[] tree = decodeTree(NetworkCommandTree.networkTreeText(sender));
        ClientNode advancement = child(tree, tree[0], "advancement");
        check(advancement.flags == 1 && children(tree, advancement).equals(List.of("grant", "revoke")),
                "advancement root has grant and revoke literals");
        for (String action : List.of("grant", "revoke")) {
            ClientNode verb = child(tree, advancement, action);
            check(verb.flags == 1 && children(tree, verb).equals(List.of("targets")), "target is before mode");
            ClientNode targets = child(tree, verb, "targets");
            check(targets.flags == 2 && targets.parser.equals("6") && targets.props.equals("e:2"),
                    "target uses the protocol 774 plural players parser");
            check(children(tree, targets).equals(List.of("only", "from", "until", "through", "everything")),
                    "target has five vanilla scope branches in registration order");
            for (String mode : List.of("only", "from", "until", "through")) {
                ClientNode literal = child(tree, targets, mode);
                check(literal.flags == 1, "scope requires an advancement key");
                ClientNode key = child(tree, literal, "advancement");
                check(key.flags == 6 && key.parser.equals("47") && key.props.equals("r:minecraft:advancement"),
                        "key uses the vanilla protocol 774 advancement registry parser");
                if (mode.equals("only")) {
                    ClientNode criterion = child(tree, key, "criterion");
                    check(criterion.flags == 22 && criterion.parser.equals("5") && criterion.props.equals("s:2")
                                    && criterion.children.isEmpty(), "only criterion uses executable greedy string and server suggestions");
                } else {
                    check(key.children.isEmpty(), "criterion exists only below only");
                }
            }
            ClientNode everything = child(tree, targets, "everything");
            check(everything.flags == 5 && everything.children.isEmpty(), "everything ends at the mode");
        }

        expectSuggestions(sender, "/advanc", "advancement");
        expectSuggestions(sender, "/advancement ", "grant", "revoke");
        expectSuggestions(sender, "/advancement grant ", "@a", "@p", "@r", "@s", "Alice", "Bob");
        expectSuggestions(sender, "/advancement grant @s ", "everything", "from", "only", "through", "until");
        expectSuggestions(sender, "/advancement grant @s only ", KEYS.toArray(String[]::new));
        expectSuggestions(sender, "/advancement grant @s only story/", MINE, STORY);
        expectSuggestions(sender, "/advancement grant @s only minecraft:story/ro", STORY);
        expectSuggestions(sender, "/advancement grant @s only " + CRAFTING_RECIPE + " ",
                "has_the_recipe", "unlock_right_away");
        expectSuggestions(sender, "/advancement revoke @s only story/mine_stone get", "get_stone");
        expectSuggestions(sender, "/advancement revoke Alice from ", KEYS.toArray(String[]::new));
        expectSuggestions(sender, "/advancement revoke Alice from " + MINE + " ");
        expectSuggestions(sender, "/advancement grant Alice everything ");
        expectSuggestions(sender, "/advancement grant Alice only example:unknown ");

        String keysRequest = "/advancement grant @s only ";
        verifyPayload(CommandSuggestions.compute(sender, keysRequest).payload(451), 451, keysRequest.length(), 0, KEYS);
        String criterionRequest = "/advancement revoke @s only story/mine_stone get";
        verifyPayload(CommandSuggestions.compute(sender, criterionRequest).payload(452), 452,
                criterionRequest.length() - 3, 3, List.of("get_stone"));
        selectorPermission.set(false);
        expectSuggestions(sender, "/advancement grant ", "Alice", "Bob");
        expectSuggestions(sender, keysRequest);
        expectSuggestions(sender, "/advancement grant Alice only ", KEYS.toArray(String[]::new));
        selectorPermission.set(true);

        // Reuse the same sender immediately after revocation to exercise the cached root view.
        commandPermission.set(false);
        expectSuggestions(sender, "/advanc");
        expectSuggestions(sender, "/minecraft:advanc");
        expectSuggestions(sender, keysRequest);
        expectSuggestions(sender, criterionRequest);
        check(!CommandSuggestions.compute(sender, "/").texts().contains("advancement"), "root has no advancement leak");
        ClientNode[] deniedTree = decodeTree(NetworkCommandTree.networkTreeText(sender));
        check(!children(deniedTree, deniedTree[0]).contains("advancement"), "tree has no advancement leak");
        verifyPayload(CommandSuggestions.compute(sender, keysRequest).payload(453), 453, keysRequest.length(), 0, List.of());
        verifyPayload(CommandBridge.suggestionsPayload(454, Integer.MAX_VALUE, keysRequest),
                454, keysRequest.length(), 0, List.of());
        check(NetworkCommandTree.networkPermissionLevel(Integer.MAX_VALUE) == -1, "unknown identity has no permission hint");
        commandPermission.set(true);
    }

    private static void verifyErrors(CommandSender sender, AtomicBoolean selectorPermission, List<String> replies) {
        selectorPermission.set(false);
        expectError(sender, replies, "grant @s only " + MINE, "permission");
        expectError(sender, replies, "grant Alice only story/mine_stone get_stone", "No advancement progress changed");
        selectorPermission.set(true);
        expectError(sender, replies, "revoke @s only " + MINE + " unknown", "Unknown criterion");
        expectError(sender, replies, "revoke @a[name=Alice] only " + MINE, "Unsupported player selector");
        expectError(sender, replies, "grant @s only minecraft:story/unsupported", "Unknown or unsupported advancement");
        expectError(sender, replies, "grant @s everything extra", "Usage");
        expectError(sender, replies, "grant @s from " + STORY + " crafting_table", "Usage");
        expectError(sender, replies, "revoke " + BOB + " everything", "No advancement progress changed");
        expectError(sender, replies, "grant alice only " + MINE, "No online players matched");
    }

    private static Player player(Server server, String name, UUID uuid, AtomicBoolean commandPermission,
                                 AtomicBoolean selectorPermission, List<String> replies) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getServer" -> server;
                    case "isOp" -> false;
                    case "hasPermission" -> switch ((String) args[0]) {
                        case "minecraft.command.advancement" -> commandPermission.get();
                        case "minecraft.command.selector" -> selectorPermission.get();
                        default -> ((String) args[0]).endsWith(".help");
                    };
                    case "getName" -> name;
                    case "getUniqueId" -> uuid;
                    case "sendMessage" -> {
                        replies.add(String.valueOf(args[args.length - 1]));
                        yield null;
                    }
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> throw new AssertionError("Unexpected sender method " + method);
                });
    }

    private static void expectError(CommandSender sender, List<String> replies, String args, String message) {
        check(!CommandRegistry.dispatch(sender, "/advancement " + args) && replies.getLast().contains(message),
                args + " expected " + message + " but got " + replies);
    }

    private static void expectSuggestions(CommandSender sender, String request, String... expected) {
        List<String> actual = CommandSuggestions.compute(sender, request).texts();
        check(actual.equals(List.of(expected)), request + " expected " + List.of(expected) + " but got " + actual);
    }

    private static void verifyPayload(byte[] payload, int requestId, int start, int length, List<String> texts) throws IOException {
        try (var input = new DataInputStream(new ByteArrayInputStream(payload))) {
            check(readVarInt(input) == requestId && readVarInt(input) == start && readVarInt(input) == length
                    && readVarInt(input) == texts.size(), "protocol 774 suggestion header");
            for (String text : texts) {
                byte[] bytes = input.readNBytes(readVarInt(input));
                check(new String(bytes, StandardCharsets.UTF_8).equals(text) && input.readUnsignedByte() == 0,
                        "canonical suggestion text and absent tooltip");
            }
            check(input.read() == -1, "no trailing suggestion bytes");
        }
    }

    private static int readVarInt(DataInputStream input) throws IOException {
        int result = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            int next = input.readUnsignedByte();
            result |= (next & 0x7f) << shift;
            if ((next & 0x80) == 0) {
                return result;
            }
        }
        throw new AssertionError("Malformed VarInt");
    }

    private record ClientNode(String label, int flags, String parser, String props, List<Integer> children) {
    }

    private static ClientNode[] decodeTree(String text) {
        String[] rows = text.split("\n");
        check(rows[0].equals("MCCT1"), "tree format");
        ClientNode[] nodes = new ClientNode[rows.length - 1];
        for (int i = 1; i < rows.length; i++) {
            String[] fields = rows[i].split("\t", -1);
            List<Integer> children = fields[3].equals("-") ? List.of()
                    : Arrays.stream(fields[3].split(",")).map(Integer::parseInt).toList();
            nodes[Integer.parseInt(fields[0])] = new ClientNode(fields[6], Integer.parseInt(fields[2]),
                    fields[4], fields[5], children);
        }
        return nodes;
    }

    private static List<String> children(ClientNode[] nodes, ClientNode parent) {
        return parent.children.stream().map(index -> nodes[index].label).toList();
    }

    private static ClientNode child(ClientNode[] nodes, ClientNode parent, String label) {
        return parent.children.stream().map(index -> nodes[index]).filter(node -> node.label.equals(label))
                .findFirst().orElseThrow(() -> new AssertionError("Missing client node " + label));
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
