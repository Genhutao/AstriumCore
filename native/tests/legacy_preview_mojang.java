import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

import java.io.DataInputStream;
import java.io.PrintStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

// Offline adapter for pinned Mojang server JARs. Each JAR
// supplies its own protocol registry, packet implementations, and block IDs.
// No Minecraft server or graphical client is started.
class LegacyPreviewMojang {
    private static final PrintStream result = System.out;
    private static final HashSet<Class<?>> reported = new HashSet<>();
    private static int frames, chunks, lights, heartbeats, logins, differences;
    private static int playerEntities;
    private static final int digId = Integer.getInteger("astrium.preview.dig", -1);
    private static final int useId = Integer.getInteger("astrium.preview.use", -1);
    private static final int clickId = Integer.getInteger("astrium.preview.click", -1);
    private static int pickups, quickMoves, hotkeySwaps, reorderedClicks;
    private static int swaps, drops, mainUses, offUses, digs;
    private static int protocol;
    private static final String release = System.getProperty("astrium.release", "");
    private static final boolean building = Boolean.getBoolean("astrium.preview.build");
    private static int joinId, chunkId, lightId, keepaliveId;
    private static Method makePacket, packetId, read, write, byDirection;
    private static Constructor<?> wrap;
    private static Object handshake, login, configuration, play, serverbound, clientbound;
    private static Object configuredTables;
    private static StreamWire streamWire;

    // Explicit symbols from each verified server JAR. Refuse unknown revisions.
    private record Layout(String state, String buffer, String packet, String direction,
                          String bootstrap, String registry, String blocks, String biomes) {
        static Layout forProtocol(int protocol) {
            return switch (protocol) {
                case 340 -> new Layout("gx", "gy", "ht", "hu", "ni", null, "aow", "anm");
                case 393 -> new Layout("hx", "hy", "iv", "iw", "pf", null, "bck", "ays");
                case 401 -> new Layout("hx", "hy", "iv", "iw", "pf", "fc", "bcs", "ayy");
                case 404 -> new Layout("hx", "hy", "iv", "iw", "pf", "fc", "bct", "ayz");
                case 477 -> new Layout("jb", "jc", "ka", "kb", "qu", "fm", "bmm", "bij");
                case 480, 485 -> new Layout("jb", "jc", "ka", "kb", "qu", "fm", "bmn", "bik");
                case 490 -> new Layout("jc", "jd", "kb", "kc", "qv", "fm", "bmr", "bio");
                case 498 -> new Layout("jd", "je", "kc", "kd", "qx", "fn", "bmw", "bit");
                case 573, 575 -> new Layout("ku", "kv", "lt", "lu", "so", "gb", "bpf", "bkx");
                case 578 -> new Layout("ku", "kv", "lt", "lu", "so", "gb", "bpi", "bla");
                case 735, 736 -> new Layout("mf", "mg", "ni", "nj", "uj", "gl", "bvs", "brk");
                case 751, 753 -> new Layout("ne", "nf", "oj", "ok", "vm", "gm", "bum", "bsy");
                case 754 -> new Layout("ne", "nf", "oj", "ok", "vm", "gm", "bup", "btb");
                case 755 -> new Layout("of", "og", "pk", "pl", "wy", "gw", "bzp", "bxu");
                case 756 -> new Layout("of", "og", "pk", "pl", "wy", "gw", "bzq", "bxv");
                case 757 -> new Layout("pm", "pn", "qr", "qs", "yj", "gx", "ccz", "cbf");
                case 758 -> new Layout("px", "py", "rc", "rd", "yv", "hb", "cdr", "cbx");
                case 759 -> new Layout("qw", "qx", "so", "sp", "aal", "hm", "cix", "chd");
                case 760 -> new Layout("qw", "qx", "tc", "td", "abd", "hm", "cju", "cia");
                case 761 -> new Layout("sc", "sd", "uh", "ui", "ach", null, "cmu", "cla");
                case 762 -> new Layout("sr", "ss", "vb", "vc", "adf", null, "cpj", "cnm");
                case 763 -> new Layout("se", "sf", "uo", "up", "acs", null, "cpo", "cnr");
                case 764 -> new Layout("sn", "so", "vd", "ve", "aey", null, "csw", "cra");
                case 765 -> new Layout("uh", "ui", "xf", "xg", "ahi", null, "cws", "cuv");
                case 766 -> release.equals("1.20.5")
                        ? new Layout("wl", "wm", "zw", "zx", "alh", null, "dfc", "ddf")
                        : new Layout("wl", "wm", "zw", "zx", "alh", null, "dfd", "ddg");
                case 767 -> new Layout("vu", "vw", "zg", "zh", "akt", null, "dga", "ded");
                case 768 -> release.equals("1.21.2")
                        ? new Layout("wq", "ws", "aac", "aad", "amb", null, "dkn", "diq")
                        : new Layout("wq", "ws", "aac", "aad", "amb", null, "dko", "dir");
                case 769 -> new Layout("vj", "vl", "yw", "yx", "akx", null, "djp", "dhs");
                case 770 -> new Layout("vw", "vy", "zo", "zp", "alt", null, "dnq", "dlt");
                case 771, 772 -> new Layout("we", "wg", "zw", "zx", "amg", null, "dqb", "doe");
                case 773 -> new Layout("wl", "wn", "aao", "aap", "aml", null, "dux", "dta");
                case 774 -> new Layout("wv", "wx", "aay", "aaz", "amv", null, "dzs", "dxv");
                case 775, 776, 777, 778 -> new Layout(null, null, null, null,
                        "net.minecraft.server.Bootstrap", null, "net.minecraft.world.level.block.Blocks",
                        "net.minecraft.world.level.biome.Biomes");
                default -> throw new AssertionError("unexpected protocol");
            };
        }
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    // Since 26.1 the same server classes ship with descriptive symbols.
    private static String symbol(String old, String named) {
        return protocol >= 775 ? named : old;
    }

    private static void block(Class<?> blocks, String field, String name, int expected) throws Exception {
        Field link = blocks.getField(field);
        Class<?> block = link.getType();
        Object state;
        int actual;
        if (protocol == 340) {
            Object states = link.get(null);
            state = block.getMethod("a", int.class).invoke(states, expected);
            actual = (int) block.getMethod("a", Object.class).invoke(states, state);
        } else {
            String getter = switch (protocol) {
                case 759, 760, 768, 769, 770, 771, 772, 773, 774 -> "m";
                case 762, 765, 766, 767 -> "o";
                default -> protocol >= 735 ? "n" : protocol >= 477 && protocol < 573 ? "o" : "p";
            };
            Method defaultState = block.getMethod(symbol(getter, "defaultBlockState"));
            state = defaultState.invoke(link.get(null));
            String method = protocol < 477 ? "l" : protocol < 573 ? "k" :
                            protocol < 735 || protocol >= 768 ? "j" : "i";
            actual = (int) block.getMethod(symbol(method, "getId"), defaultState.getReturnType()).invoke(null, state);
        }
        check(actual == expected && state.toString().contains(name), name + " state " + state + " ID " + actual);
        result.println(name + "=" + actual + " " + state);
    }

    private static void registry(Layout layout) throws Exception {
        if (protocol >= 755) {
            Class<?> version = Class.forName(symbol(protocol >= 774 ? "w" : protocol >= 770 ? "ac" :
                    protocol >= 767 ? "ab" : protocol >= 762 ? "aa" : protocol == 761 ? "y" : "ab",
                    "net.minecraft.SharedConstants"));
            version.getMethod(symbol("a", "tryDetectVersion")).invoke(null);
            check((int) version.getMethod(symbol("c", "getProtocolVersion")).invoke(null) == protocol,
                  "wrong stock protocol");
        }
        Class.forName(layout.bootstrap).getMethod(symbol(protocol < 477 ? "c" : "a", "bootStrap")).invoke(null);
        if (building && protocol >= 775) bindComponents();
        Class<?> list = Class.forName(layout.blocks);
        if (building) {
            String[] names = {"stone", "granite", "polished_granite", "diorite",
                              "polished_diorite", "andesite", "polished_andesite"};
            for (int i = 0; i < names.length; ++i) {
                if (protocol == 340) block(list, "i", "stone", 16 + i);
                else block(list, symbol(String.valueOf((char) ('b' + i)), names[i].toUpperCase(java.util.Locale.ROOT)),
                           names[i], i + 1);
            }
        }
        if (protocol == 340) {
            block(list, "i", "air", 0);
            block(list, "i", "grass", 32);
            block(list, "i", "dirt", 48);
            block(list, "i", "bedrock", 112);
        } else {
            block(list, symbol("a", "AIR"), "air", 0);
            block(list, symbol("i", "GRASS_BLOCK"), "grass_block", 9);
            block(list, symbol("j", "DIRT"), "dirt", 10);
            String bedrockField = protocol >= 768 ? "I" : protocol >= 762 ? "F" :
                                  protocol == 761 ? "D" : protocol >= 759 ? "B" : "z";
            int bedrockId = protocol >= 777 ? 88 : protocol >= 768 ? 85 : protocol >= 762 ? 79 :
                            protocol == 761 ? 76 : protocol >= 759 ? 74 : 33;
            block(list, symbol(bedrockField, "BEDROCK"), "bedrock", bedrockId);
        }
        Class<?> biomes = Class.forName(layout.biomes);
        Field plains = biomes.getField(symbol(protocol < 751 ? "c" : "b", "PLAINS"));
        Class<?> biome = plains.getType();
        int id = -1;
        if (protocol >= 761) {
            // The dynamic registry ID belongs to this connection's dimension
            // codec. Vanilla exposes the biome resource key in this class.
            Object key = plains.get(null);
            check(key.toString().contains("minecraft:plains"), "unexpected plains key " + key);
            result.println("dynamic plains key=" + key);
        } else if (protocol <= 393) {
            id = (int) biome.getMethod("a", biome).invoke(null, plains.get(null));
        } else {
            Class<?> registry = Class.forName(layout.registry);
            Object instance = plains.get(null);
            Object table;
            if (protocol >= 751) {
                String owner = switch (protocol) {
                    case 751, 753, 754 -> "hk";
                    case 755, 756 -> "ib";
                    case 757 -> "id";
                    case 758 -> "ij";
                    case 759, 760 -> "iw";
                    default -> throw new AssertionError("unsupported registry owner");
                };
                table = Class.forName(owner).getField(protocol >= 759 ? "j" : "i").get(null);
                instance = registry.getMethod("a", biome).invoke(table, instance);
            } else {
                table = registry.getField(protocol < 477 ? "m" : protocol < 735 ? "s" : "as").get(null);
            }
            id = (int) registry.getMethod("a", Object.class).invoke(table, instance);
        }
        if (protocol < 761) {
            check(id == 1, "plains biome " + id);
            result.println("plains=" + id);
        }
        if (protocol >= 766) {
            streamWire = new StreamWire(StreamLayout.current());
            handshake = "handshake";
            login = "login";
            configuration = "configuration";
            play = "play";
            serverbound = "serverbound";
            clientbound = "clientbound";
            joinId = switch (protocol) {
                case 768, 769 -> 0x2c;
                case 773, 774 -> 0x30;
                case 775, 776 -> 0x31;
                case 777 -> 0x32;
                case 778 -> 0x33;
                default -> 0x2b;
            };
            chunkId = joinId - 4;
            keepaliveId = chunkId - 1;
            lightId = -1;
            return;
        }
        Class<?> state = Class.forName(layout.state);
        Class<?> direction = Class.forName(layout.direction);
        Class<?> buffer = Class.forName(layout.buffer);
        Class<?> packet = Class.forName(layout.packet);
        handshake = state.getField("a").get(null);
        play = state.getField("b").get(null);
        login = state.getField("d").get(null);
        if (protocol >= 764) configuration = state.getField("e").get(null);
        serverbound = direction.getField("a").get(null);
        clientbound = direction.getField("b").get(null);
        if (protocol < 764) packetId = state.getMethod("a", direction, packet);
        wrap = buffer.getConstructor(ByteBuf.class);
        if (protocol >= 764) {
            byDirection = state.getMethod("b", direction);
            Class<?> flow = byDirection.getReturnType();
            packetId = flow.getMethod("a", packet);
            makePacket = flow.getMethod("a", int.class, buffer);
            write = packet.getMethod("a", buffer);
        } else if (protocol >= 755) {
            makePacket = state.getMethod("a", direction, int.class, buffer);
            write = packet.getMethod("a", buffer);
        } else {
            makePacket = state.getMethod("a", direction, int.class);
            read = packet.getMethod("a", buffer);
            write = packet.getMethod("b", buffer);
        }
        joinId = switch (protocol) {
            case 340, 759 -> 0x23;
            case 751, 753, 754, 761 -> 0x24;
            case 573, 575, 578, 755, 756, 757, 758 -> 0x26;
            case 762, 763 -> 0x28;
            case 764, 765 -> 0x29;
            default -> 0x25;
        };
        chunkId = protocol < 477 ? joinId - 3 : joinId - 4;
        keepaliveId = chunkId - 1;
        lightId = protocol < 477 || protocol >= 757 ? -1 : chunkId + 3;
    }

    // On these releases the client resolves the selected dimension and its
    // biome palette through the packet's decoded registry. Checking the stock
    // global block registry alone would miss a bad per-connection biome ID.
    private record JoinRegistry(String access, String keys, String biome, String dimension,
                                String damage, String sources, String damageKeys) {
        static JoinRegistry selected() {
            return switch (protocol) {
                case 759, 760 -> new JoinRegistry("hn", "hm", "aR", "O", null, null, null);
                case 761 -> new JoinRegistry("hn", "ix", "al", "aq", null, null, null);
                case 762 -> new JoinRegistry("hr", "jb", "an", "as", "o", "ben", "bep");
                case 763 -> new JoinRegistry("hs", "jc", "ap", "au", "p", "beo", "beq");
                case 764 -> new JoinRegistry("hr", "jc", "ap", "au", "p", "bhp", "bhr");
                case 765 -> new JoinRegistry("iu", "ke", "at", "ay", "r", "bku", "bkw");
                case 766 -> release.equals("1.20.5")
                        ? new JoinRegistry("jw", "lq", "az", "aE", "s", "brp", "brr")
                        : new JoinRegistry("jw", "lq", "az", "aE", "s", "brq", "brs");
                case 767 -> new JoinRegistry("ka", "lu", "aF", "aK", "s", "brl", "brn");
                case 768 -> release.equals("1.21.2")
                        ? new JoinRegistry("ke", "mb", "aI", "aN", "s", "bua", "buc")
                        : new JoinRegistry("ke", "mb", "aI", "aN", "s", "bub", "bud");
                case 769 -> new JoinRegistry("kf", "mc", "aI", "aN", "s", "btd", "btf");
                case 770 -> new JoinRegistry("ju", "mi", "aG", "aP", "aN", "bvu", "bvw");
                case 771, 772 -> new JoinRegistry("jz", "mn", "aK", "aU", "aR", "byc", "bye");
                case 773 -> new JoinRegistry("jy", "mp", "aN", "aX", "aU", "ccj", "ccl");
                case 774 -> new JoinRegistry("jr", "mj", "aS", "bd", "ba", "cey", "cfa");
                case 775, 776, 777, 778 -> new JoinRegistry("net.minecraft.core.RegistryAccess",
                        "net.minecraft.core.registries.Registries", "BIOME", "DIMENSION_TYPE", "DAMAGE_TYPE",
                        "net.minecraft.world.damagesource.DamageSources",
                        "net.minecraft.world.damagesource.DamageTypes");
                default -> throw new AssertionError("missing join registry layout");
            };
        }

        void verify(Object packet) throws Exception {
            Object tables, selected;
            if (protocol >= 764) {
                tables = configuredTables;
                check(tables != null, "missing configuration registry");
                Object spawn = packet.getClass().getMethod(symbol(protocol >= 766 ? "m" : "l",
                                                          "commonPlayerSpawnInfo")).invoke(packet);
                Method dimensionType = spawn.getClass().getMethod(symbol("a", "dimensionType"));
                selected = dimensionType.invoke(spawn);
                if (protocol >= 766) {
                    Class<?> holder = dimensionType.getReturnType();
                    selected = holder.getMethod(symbol("a", "value")).invoke(selected);
                }
            } else {
                tables = packet.getClass().getMethod("g").invoke(packet);
                selected = packet.getClass().getMethod("h").invoke(packet);
            }
            Class<?> accessType = Class.forName(access);
            Class<?> keysType = Class.forName(keys);
            Class<?> keyType = keysType.getField(dimension).getType();
            Method registry = accessType.getMethod(symbol(protocol >= 770 ? "f" : protocol >= 768 ? "e" : "d",
                                                          "lookupOrThrow"), keyType);
            Class<?> tableType = registry.getReturnType();
            Method resolve = tableType.getMethod(symbol(protocol >= 768 ? "c" : "a", "getValue"), keyType);
            Method id = tableType.getMethod(symbol("a", "getId"), Object.class);
            Object dimensions = registry.invoke(tables, keysType.getField(dimension).get(null));
            Object world = protocol >= 766 ? selected : resolve.invoke(dimensions, selected);
            check(world != null && (int) id.invoke(dimensions, world) == 0, "missing selected dimension");
            Object biomes = registry.invoke(tables, keysType.getField(biome).get(null));
            Object plainsKey = Class.forName(Layout.forProtocol(protocol).biomes).getField(symbol("b", "PLAINS")).get(null);
            Object plains = resolve.invoke(biomes, plainsKey);
            int plainsId = protocol >= 766 ? 0 : 1;
            check(plains != null && (int) id.invoke(biomes, plains) == plainsId, "wrong dynamic plains ID");
            int count = 0;
            if (sources != null) {
                // A missing damage registry can round-trip on the wire and
                // then fail immediately when the level creates DamageSources.
                Class<?> getters = protocol >= 778 ? Class.forName("net.minecraft.core.HolderGetter$Provider")
                                                    : accessType;
                Class.forName(sources).getConstructor(getters).newInstance(tables);
                Object types = registry.invoke(tables, keysType.getField(damage).get(null));
                var entries = new HashSet<Integer>();
                for (Field field : Class.forName(damageKeys).getFields()) {
                    if (field.getType() != keyType) continue;
                    Object key = field.get(null);
                    Object value = resolve.invoke(types, key);
                    // In 1.20.5/6 this key exists only in the experimental
                    // update_1_21 pack. This session enables vanilla only.
                    if (protocol == 766 && key.toString().contains("minecraft:wind_charge")) {
                        check(value == null, "unexpected experimental damage key");
                        continue;
                    }
                    check(value != null, "missing damage type " + field);
                    check(entries.add((int) id.invoke(types, value)), "duplicate damage type ID");
                }
                count = entries.size();
                int expected = protocol >= 776 ? 51 : protocol >= 774 ? 50 : protocol >= 768 ? 49 : protocol == 762 ? 42 :
                               protocol == 766 ? 45 : protocol == 767 ? 47 : 44;
                check(count == expected, "wrong damage registry size " + count);
                for (int i = 0; i < count; ++i) check(entries.contains(i), "non-contiguous damage IDs");
            }
            if (reported.add(getClass()))
                result.println("join dimension=0 plains=" + plainsId + " damage_types=" + count);
        }
    }

    private record StreamLayout(String info, String handshake, String login, String configuration,
                                String play, String buffer, String loader, String resources) {
        static StreamLayout current() {
            return switch (protocol) {
                case 766 -> new StreamLayout("wx", "aiz", "ajj", "abx", "agv", "xa", "ala", "aus");
                case 767 -> new StreamLayout("wh", "ail", "aiv", "abj", "agh", "wk", "akm", "auh");
                case 768 -> new StreamLayout("xd", "ajr", "akb", "acg", "ahl", "xg", "alu", "avy");
                case 769 -> new StreamLayout("vx", "ain", "aix", "aba", "agf", "wa", "akq", "aus");
                case 770 -> new StreamLayout("wm", "ajj", "ajt", "abu", "agz", "wp", "alm", "avr");
                case 771, 772 -> new StreamLayout("wu", "ajw", "akg", "acf", "ahl", "wx", "alz", "axr");
                case 773 -> new StreamLayout("xd", "akb", "akl", "acf", "ahq", "xg", "ame", "bas");
                case 774 -> new StreamLayout("xn", "akl", "akv", "acp", "aia", "xq", "amp", "bbc");
                case 775, 776, 777, 778 -> new StreamLayout("net.minecraft.network.ProtocolInfo",
                        "net.minecraft.network.protocol.handshake.HandshakeProtocols",
                        "net.minecraft.network.protocol.login.LoginProtocols",
                        "net.minecraft.network.protocol.configuration.ConfigurationProtocols",
                        "net.minecraft.network.protocol.game.GameProtocols",
                        "net.minecraft.network.RegistryFriendlyByteBuf", "net.minecraft.resources.RegistryDataLoader",
                        "net.minecraft.server.packs.resources.ResourceProvider");
                default -> throw new AssertionError("missing stream layout");
            };
        }
    }

    // Since 1.20.5 each protocol direction has a StreamCodec that also owns
    // the packet ID. Bind PLAY to the registries actually sent by the host.
    private static final class StreamWire {
        private final StreamLayout layout;
        private final Class<?> access, info;
        private final Method codec, decode, encode;
        private final Map<Object, Object> entries = new LinkedHashMap<>();
        private final HashSet<String> changed = new HashSet<>();
        private final Object handshakeCodec;
        private final Object[] loginCodecs, configCodecs;
        private Object[] playCodecs;

        StreamWire(StreamLayout symbols) throws Exception {
            layout = symbols;
            access = Class.forName(JoinRegistry.selected().access);
            info = Class.forName(layout.info);
            codec = info.getMethod(symbol("c", "codec"));
            decode = codec.getReturnType().getMethod("decode", Object.class);
            encode = codec.getReturnType().getMethod("encode", Object.class, Object.class);
            handshakeCodec = fixed(layout.handshake, false);
            loginCodecs = new Object[]{fixed(layout.login, false), fixed(layout.login, true)};
            configCodecs = new Object[]{fixed(layout.configuration, false), fixed(layout.configuration, true)};
        }

        private Object fixed(String owner, boolean client) throws Exception {
            String field = symbol(protocol == 766 ? (client ? "b" : "a") : (client ? "d" : "b"),
                                  client ? "CLIENTBOUND" : "SERVERBOUND");
            return codec.invoke(Class.forName(owner).getField(field).get(null));
        }

        private Field builtinRoot() throws Exception {
            return switch (protocol) {
                case 766 -> Class.forName("lp").getField("aw");
                case 767 -> Class.forName("lt").getField("aA");
                case 768 -> Class.forName("ma").getField("aC");
                case 769 -> Class.forName("mb").getField("aC");
                case 770 -> Class.forName("mh").getField("aF");
                case 771, 772 -> Class.forName("mm").getField("aJ");
                case 773 -> Class.forName("mo").getField("aM");
                case 774 -> Class.forName("mi").getField("aR");
                case 775, 776, 777, 778 -> Class.forName("net.minecraft.core.registries.BuiltInRegistries")
                                          .getField("REGISTRY");
                default -> throw new IllegalStateException("unsupported stream protocol " + protocol);
            };
        }

        private List<?> builtinLookups() throws Exception {
            // Sound-event holders in wolf variants first appear in 1.21.5.
            if (protocol < 770) return List.of();
            Field root = builtinRoot();
            return ((Stream<?>) root.getType().getMethod(symbol("s", "stream")).invoke(root.get(null))).toList();
        }

        private Object withBuiltins(Object network) throws Exception {
            // Only dynamic entries come from CONFIG. Resolve ItemStack IDs
            // against the matching JAR's static registries, just as in PLAY.
            Field root = builtinRoot();
            Object fixed = access.getMethod(symbol("a", "fromRegistryOfRegistries"), root.getType())
                    .invoke(null, root.get(null));
            Method registries = access.getMethod(symbol(protocol < 768 ? "c" : "a", "registries"));
            Class<?> combined = Class.forName(access.getName() + symbol("$c", "$ImmutableRegistryAccess"));
            return combined.getConstructor(Stream.class).newInstance(Stream.concat(
                    (Stream<?>) registries.invoke(fixed), (Stream<?>) registries.invoke(network)));
        }

        private void loadRegistries() throws Exception {
            Class<?> loader = Class.forName(layout.loader);
            Class<?> provider = Class.forName(layout.resources);
            List<?> required = (List<?>) loader.getField(symbol("c", "SYNCHRONIZED_REGISTRIES")).get(null);
            check(entries.size() == required.size(), "expected " + required.size() +
                  " network registries, got " + entries.size());
            Object tables;
            Object resources = provider.getField(symbol("b", "EMPTY")).get(null);
            if (protocol >= 768) {
                // NetworkedRegistryData pairs each list with the tag payload
                // received for that registry. This preview sends no tag groups.
                Class<?> packed = Class.forName(layout.loader + symbol("$c", "$NetworkedRegistryData"));
                Class<?> tags = packed.getRecordComponents()[1].getType();
                Object emptyTags = tags.getField(symbol("a", "EMPTY")).get(null);
                var wrap = packed.getConstructor(List.class, tags);
                for (var row : entries.entrySet()) row.setValue(wrap.newInstance(row.getValue(), emptyTags));
                if (protocol >= 775) {
                    for (Object row : required) {
                        Object key = row.getClass().getMethod("key").invoke(row);
                        check(entries.containsKey(key), "missing network registry " + key);
                    }
                    Method load = loader.getMethod("load", Map.class, provider, List.class, List.class, Executor.class);
                    CompletableFuture<?> pending = (CompletableFuture<?>) load.invoke(null, entries, resources,
                            builtinLookups(), required, (Executor) Runnable::run);
                    tables = pending.join();
                } else {
                    tables = loader.getMethod("a", Map.class, provider, List.class, List.class).invoke(
                            null, entries, resources, builtinLookups(), required);
                }
            } else {
                tables = loader.getMethod("a", Map.class, provider, access, List.class).invoke(
                        null, entries, resources, access.getField("b").get(null), required);
            }
            if (building) tables = withBuiltins(tables);
            Object wrapper = Class.forName(layout.buffer).getMethod(symbol("a", "decorator"), access).invoke(null, tables);
            Class<?> game = Class.forName(layout.play);
            playCodecs = new Object[2];
            for (int i = 0; i < playCodecs.length; ++i) {
                Field descriptor = game.getField(symbol(protocol < 770 ? (i == 0 ? "a" : "b") : (i == 0 ? "b" : "c"),
                                                        i == 0 ? "SERVERBOUND_TEMPLATE" : "CLIENTBOUND_TEMPLATE"));
                Object template = descriptor.get(null);
                if (protocol >= 770 && i == 0) {
                    // Bind the matching player permission context for each test.
                    Class<?> context = Class.forName(layout.play + symbol("$a", "$Context"));
                    Object permissions = Proxy.newProxyInstance(context.getClassLoader(), new Class<?>[]{context},
                            (proxy, method, arguments) -> {
                                check(method.getParameterCount() == 0 && method.getReturnType() == boolean.class,
                                      "unexpected serverbound context method");
                                return building && method.getName().equals(symbol("a", "hasInfiniteMaterials"));
                            });
                    Method bind = descriptor.getType().getMethod(symbol("a", "bind"), Function.class, Object.class);
                    playCodecs[i] = codec.invoke(bind.invoke(template, wrapper, permissions));
                } else {
                    Method bind = descriptor.getType().getMethod(symbol(protocol == 766 ? "bind" : "a", "bind"),
                                                                 Function.class);
                    playCodecs[i] = codec.invoke(bind.invoke(template, wrapper));
                }
            }
            if (reported.add(getClass())) result.println("loaded network registries=" + entries.size());
            configuredTables = tables;
            entries.clear();
        }

        void compare(Object state, Object direction, int id, byte[] body) throws Exception {
            int side = direction == clientbound ? 1 : 0;
            Object selected = state == handshake ? handshakeCodec : state == login ? loginCodecs[side]
                              : state == configuration ? configCodecs[side] : playCodecs[side];
            check(id >= 0 && id < 128, "unexpected preview packet ID " + id);
            byte[] frame = new byte[body.length + 1];
            frame[0] = (byte) id;
            System.arraycopy(body, 0, frame, 1, body.length);
            ByteBuf input = Unpooled.wrappedBuffer(frame);
            ByteBuf output = Unpooled.buffer(frame.length);
            try {
                Object packet = decode.invoke(selected, input);
                check(packet != null && !input.isReadable(), "unconsumed stream packet " + id);
                if (building && state == play && direction == clientbound && id == 1) verifyPlayer(packet);
                if (building && state == play && direction == serverbound) verifyHand(packet, id);
                if (state == configuration && direction == clientbound) {
                    if (id == 7) {
                        Object key = packet.getClass().getMethod(symbol("b", "registry")).invoke(packet);
                        Object values = packet.getClass().getMethod(symbol("e", "entries")).invoke(packet);
                        check(entries.putIfAbsent(key, values) == null, "duplicate registry " + key);
                    }
                    if (id == 3) loadRegistries();
                }
                if (state == play && direction == clientbound && id == joinId)
                    JoinRegistry.selected().verify(packet);
                encode.invoke(selected, output, packet);
                byte[] encoded = new byte[output.readableBytes()];
                output.readBytes(encoded);
                if (!Arrays.equals(frame, encoded)) {
                    if (state == play && direction == serverbound && id == clickId &&
                        encoded.length == frame.length && encoded[0] == frame[0] &&
                        sameClick(body, Arrays.copyOfRange(encoded, 1, encoded.length))) return;
                    differences++;
                    String label = packet.getClass().getName();
                    if (state == configuration && id == 7)
                        label += " " + packet.getClass().getMethod(symbol("b", "registry")).invoke(packet);
                    if (!changed.add(label)) return;
                    int first = Arrays.mismatch(frame, encoded);
                    result.println("changed stream packet " + state + " " + direction + " " + id +
                                   " " + label + " at " + first);
                    result.println("input " + HexFormat.of().formatHex(frame, 0, Math.min(frame.length, 220)));
                    result.println("stock " + HexFormat.of().formatHex(encoded, 0, Math.min(encoded.length, 220)));
                }
            } finally {
                input.release();
                output.release();
            }
        }
    }

    // The 26.x static item registry needs vanilla tags and world data before
    // decoding an ItemStack. Use only the current JAR's own built-in pack.
    private static void bindComponents() throws Exception {
        Class<?> layer = Class.forName("net.minecraft.server.RegistryLayer");
        Object layers = layer.getMethod("createRegistryAccess").invoke(null);
        Class<?> layered = layers.getClass();
        Object fixed = layered.getMethod("getLayer", Object.class).invoke(layers, layer.getField("STATIC").get(null));
        Class<?> packs = Class.forName("net.minecraft.server.packs.repository.ServerPacksSource");
        Object pack = packs.getMethod("createVanillaPackSource").invoke(null);
        if (protocol >= 777) pack = pack.getClass().getMethod("fullResources").invoke(pack);
        Class<?> type = Class.forName("net.minecraft.server.packs.PackType");
        Class<?> manager = Class.forName("net.minecraft.server.packs.resources.MultiPackResourceManager");
        Class<?> resources = Class.forName("net.minecraft.server.packs.resources.ResourceManager");
        Class<?> access = Class.forName("net.minecraft.core.RegistryAccess");
        Class<?> frozen = Class.forName("net.minecraft.core.RegistryAccess$Frozen");
        Class<?> tagLoader = Class.forName("net.minecraft.tags.TagLoader");
        Class<?> loader = Class.forName("net.minecraft.resources.RegistryDataLoader");
        try (var source = (AutoCloseable) manager.getConstructor(type, List.class).newInstance(
                type.getField("SERVER_DATA").get(null), List.of(pack))) {
            List<?> tags = (List<?>) tagLoader.getMethod("loadTagsForExistingRegistries", resources, access)
                    .invoke(null, source, fixed);
            Object lookups = tagLoader.getMethod("buildUpdatedLookups", frozen, List.class).invoke(null, fixed, tags);
            String worldLayer = protocol < 777 ? "WORLDGEN" : "WORLD";
            Object world = ((CompletableFuture<?>) loader.getMethod("load", resources, List.class, List.class,
                    Executor.class).invoke(null, source, lookups, loader.getField(worldLayer + "_REGISTRIES").get(null),
                                            (Executor) Runnable::run)).join();
            layers = layered.getMethod("replaceFrom", Object.class, List.class).invoke(
                    layers, layer.getField(worldLayer).get(null), List.of(world));
            Method bindTags = Class.forName("net.minecraft.core.Registry$PendingTags").getMethod("apply");
            for (Object tag : tags) bindTags.invoke(tag);
            Object initializers = Class.forName("net.minecraft.core.registries.BuiltInRegistries")
                    .getField("DATA_COMPONENT_INITIALIZERS").get(null);
            Class<?> provider = Class.forName("net.minecraft.core.HolderLookup$Provider");
            List<?> components = (List<?>) initializers.getClass().getMethod("build", provider)
                    .invoke(initializers, layered.getMethod("compositeAccess").invoke(layers));
            Method apply = Class.forName("net.minecraft.core.component.DataComponentInitializers$PendingComponents")
                    .getMethod("apply");
            for (Object entry : components) apply.invoke(entry);
        }
    }

    // A wrong but valid enum ordinal still re-encodes byte-for-byte. Inspect
    // the object decoded by this release, including its original enum names.
    private static void verifyHand(Object packet, int id) throws Exception {
        if (id == clickId) {
            int recognized = 0;
            for (Field field : packet.getClass().getDeclaredFields()) {
                if (!field.getType().isEnum() || java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                switch (((Enum<?>) field.get(packet)).name()) {
                    case "PICKUP" -> pickups++;
                    case "QUICK_MOVE" -> quickMoves++;
                    case "SWAP" -> hotkeySwaps++;
                    default -> { continue; }
                }
                recognized++;
            }
            check(recognized == 1, "invalid shared menu click decoded by " + packet.getClass());
        }
        if (id != digId && id != useId) return;
        int recognized = 0;
        for (Field field : packet.getClass().getDeclaredFields()) {
            if (!field.getType().isEnum() || java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            String name = ((Enum<?>) field.get(packet)).name();
            if (id == digId) {
                switch (name) {
                    case "START_DESTROY_BLOCK" -> digs++;
                    case "SWAP_HELD_ITEMS", "SWAP_ITEM_WITH_OFFHAND" -> swaps++;
                    case "DROP_ALL_ITEMS" -> drops++;
                    default -> { continue; }
                }
            } else {
                switch (name) {
                    case "MAIN_HAND" -> mainUses++;
                    case "OFF_HAND" -> offUses++;
                    default -> { continue; }
                }
            }
            recognized++;
        }
        check(recognized == 1, "unexpected hand or player action decoded by " + packet.getClass());
    }

    // The stock short-to-stack map changes iteration order on several releases.
    // Match every cell to its exact stack bytes, requiring an identical header
    // and cursor. Only the bounded, component-free chest experiment uses this.
    private record Click(String head, Map<Integer, String> slots, String cursor) {
        static Click of(byte[] body) {
            var data = java.nio.ByteBuffer.wrap(body);
            int window = data.get() & 255;
            check(window >= 1 && window <= 100, "unexpected menu");
            if (protocol >= 756)
                while ((data.get() & 128) != 0) check(data.position() <= 3, "unbounded state");
            int index = data.getShort();
            int button = data.get() & 255;
            int mode = data.get() & 255;
            int size = data.get() & 255;
            check(index >= 0 && index < 63 && button < 9 && mode < 3 && size <= 63, "bad click header");
            String head = HexFormat.of().formatHex(body, 0, data.position());
            Map<Integer, String> slots = new LinkedHashMap<>();
            for (int i = 0; i < size; i++) {
                int cell = data.getShort();
                int start = data.position();
                if (data.get() != 0) data.position(start + (protocol >= 770 ? 5 : 4));
                check(cell >= 0 && cell < 63 && slots.put(cell, HexFormat.of().formatHex(
                        body, start, data.position())) == null, "invalid or repeated prediction cell");
            }
            check(data.remaining() == (data.get(data.position()) == 0 ? 1 : protocol >= 770 ? 5 : 4),
                  "unexpected cursor format");
            return new Click(head, slots, HexFormat.of().formatHex(body, data.position(), body.length));
        }
    }

    private static boolean sameClick(byte[] input, byte[] encoded) {
        if (protocol < 755 || !Click.of(input).equals(Click.of(encoded))) return false;
        reorderedClicks++;
        return true;
    }

    // Starting in 1.20.2 generic Add Entity carries a numeric entity type.
    // A different valid type would also round-trip. Verify the decoded object
    // against the PLAYER singleton of the exact release under test.
    private static void verifyPlayer(Object packet) throws Exception {
        String ownerAndField = switch (protocol) {
            case 764 -> "biu.bt";
            case 765 -> "blz.bv";
            case 766 -> release.equals("1.20.5") ? "btb.by" : "btc.by";
            case 767 -> "bsx.by";
            case 768 -> release.equals("1.21.2") ? "bvq.bS" : "bvr.bS";
            case 769 -> "but.bR";
            case 770 -> "bxn.bT";
            case 771, 772 -> "bzv.bU";
            case 773 -> "cee.bX";
            case 774 -> "cgu.cb";
            case 775 -> "net.minecraft.world.entity.EntityType.PLAYER";
            case 776, 777, 778 -> "net.minecraft.world.entity.EntityTypes.PLAYER";
            default -> throw new IllegalStateException("missing player entity binding");
        };
        int separator = ownerAndField.lastIndexOf('.');
        Field player = Class.forName(ownerAndField.substring(0, separator))
                .getField(ownerAndField.substring(separator + 1));
        int found = 0;
        for (Field field : packet.getClass().getDeclaredFields()) {
            if (field.getType() != player.getType() || java.lang.reflect.Modifier.isStatic(field.getModifiers()))
                continue;
            field.setAccessible(true);
            check(field.get(packet) == player.get(null), "Add Entity does not spawn a player");
            found++;
        }
        check(found == 1, "missing or ambiguous remote entity type");
        playerEntities++;
    }

    // The old Add Player decoder stores a metadata list in i. Its writer
    // expects the server's live data tracker in h instead. This projection
    // sends an empty list. Require exactly that before binding an empty
    // tracker and keep the full stock encoder's byte comparison.
    private static void bindEmptyPlayerMetadata(Object packet, byte[] body) throws Exception {
        Field values = packet.getClass().getDeclaredField("i");
        Field tracker = packet.getClass().getDeclaredField("h");
        values.setAccessible(true);
        tracker.setAccessible(true);
        Object decoded = values.get(packet);
        check((decoded == null || decoded instanceof List<?> list && list.isEmpty()) &&
              body.length > 0 && body[body.length - 1] == -1 && tracker.get(packet) == null,
              "unexpected metadata in legacy Add Player");
        Constructor<?>[] constructors = tracker.getType().getConstructors();
        check(constructors.length == 1 && constructors[0].getParameterCount() == 1,
              "unexpected metadata tracker constructor");
        tracker.set(packet, constructors[0].newInstance((Object) null));
        if (reported.add(tracker.getType())) result.println("bound empty Add Player metadata tracker");
    }

    private static void compare(Object state, Object direction, int id, byte[] body) throws Exception {
        if (streamWire != null) {
            streamWire.compare(state, direction, id, body);
            return;
        }
        ByteBuf input = (ByteBuf) wrap.newInstance(Unpooled.wrappedBuffer(body));
        ByteBuf output = (ByteBuf) wrap.newInstance(Unpooled.buffer(body.length));
        try {
            Object packet;
            if (protocol >= 764) {
                Object codec = byDirection.invoke(state, direction);
                packet = makePacket.invoke(codec, id, input);
                check(packet != null && (int) packetId.invoke(codec, packet) == id,
                      "unregistered flow ID " + id);
            } else if (protocol >= 755) {
                packet = makePacket.invoke(state, direction, id, input);
            } else {
                packet = makePacket.invoke(state, direction, id);
                read.invoke(packet, input);
            }
            if (protocol < 764) {
                check(packet != null && (int) packetId.invoke(state, direction, packet) == id,
                      "unregistered ID " + id);
            }
            check(!input.isReadable(), "unconsumed bytes in " + packet.getClass());
            if (building && protocol < 573 && state == play && direction == clientbound && id == 5)
                bindEmptyPlayerMetadata(packet, body);
            if (building && protocol >= 764 && state == play && direction == clientbound && id == 1)
                verifyPlayer(packet);
            if (building && state == play && direction == serverbound) verifyHand(packet, id);
            if (state == configuration && direction == clientbound && id == 5) {
                check(configuredTables == null, "duplicate registry");
                configuredTables = packet.getClass().getMethod("a").invoke(packet);
            }
            if (protocol >= 759 && state == play && direction == clientbound && id == joinId) {
                JoinRegistry.selected().verify(packet);
            }
            write.invoke(packet, output);
            byte[] encoded = new byte[output.readableBytes()];
            output.readBytes(encoded);
            if (!Arrays.equals(body, encoded)) {
                if (state == play && direction == serverbound && id == clickId && sameClick(body, encoded)) return;
                differences++;
                if (!reported.add(packet.getClass())) return;
                result.println("changed wire payload " + state + " " + direction + " " + id + " " + packet.getClass());
                result.println("input " + HexFormat.of().formatHex(body, 0, Math.min(body.length, 160)));
                result.println("stock " + HexFormat.of().formatHex(encoded, 0, Math.min(encoded.length, 160)));
            }
        } finally {
            input.release();
            output.release();
        }
    }

    private static void replay(Path path) throws Exception {
        Object state = handshake;
        configuredTables = null;
        boolean accepted = false, finished = false;
        int joins = 0;
        try (var stream = new DataInputStream(new GZIPInputStream(Files.newInputStream(path)))) {
            for (int marker; (marker = stream.read()) >= 0;) {
                check(marker == 'S' || marker == 'C', "bad direction");
                Object direction = marker == 'S' ? serverbound : clientbound;
                int id = stream.readInt();
                int length = stream.readInt();
                check(length >= 0 && length < (1 << 21), "legacy frame too large");
                byte[] body = new byte[length];
                stream.readFully(body);
                compare(state, direction, id, body);
                frames++;
                if (state == handshake) {
                    check(direction == serverbound && id == 0, "missing handshake");
                    state = login;
                } else if (state == login && direction == clientbound && id == 2) {
                    check(!accepted, "duplicate Login Success");
                    accepted = true;
                    if (protocol < 764) state = play;
                    logins++;
                } else if (state == login && direction == serverbound && id == 3) {
                    check(accepted && protocol >= 764, "early login acknowledgement");
                    state = configuration;
                } else if (state == configuration && id == (protocol >= 766 ? 3 : 2)) {
                    if (direction == clientbound) {
                        check(!finished && configuredTables != null, "missing configuration registry");
                        finished = true;
                    } else {
                        check(finished, "early configuration acknowledgement");
                        state = play;
                    }
                } else if (state == play && direction == clientbound) {
                    if (id == joinId) joins++;
                    if (id == chunkId) chunks++;
                    if (id == keepaliveId) heartbeats++;
                    if (id == lightId) lights++;
                }
            }
        }
        check(state == play && joins == 1, "incomplete trace " + path);
    }

    public static void main(String[] args) throws Exception {
        protocol = Integer.parseInt(args[0]);
        registry(Layout.forProtocol(protocol));
        if (args.length == 1) {
            result.println("PASS registry " + protocol);
            return;
        }
        for (int i = 1; i < args.length; ++i) replay(Path.of(args[i]));
        check(logins == args.length - 1 && chunks >= 9 * logins && heartbeats > 0, "incomplete sessions");
        check(lightId < 0 || lights == chunks, "unpaired light updates");
        check(differences == 0, differences + " noncanonical packets of " + frames);
        if (playerEntities != 0) result.println("verified player entities=" + playerEntities);
        if (clickId >= 0)
            result.printf("verified chest pickups=%d quickMoves=%d hotkeySwaps=%d reorderedMaps=%d%n",
                          pickups, quickMoves, hotkeySwaps, reorderedClicks);
        if (digId != -1 && useId != -1)
            result.printf("verified items swaps=%d drops=%d main=%d off=%d digs=%d%n",
                          swaps, drops, mainUses, offUses, digs);
        result.printf("PASS stock %d logins=%d frames=%d chunks=%d lights=%d heartbeats=%d%n",
                      protocol, logins, frames, chunks, lights, heartbeats);
    }
}
