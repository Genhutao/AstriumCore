import gen_nms.MappingSet;
import gen_nms.MappingSet.ClassMapping;
import gen_nms.TinyV2Parser;
import io.netty.buffer.ByteBuf;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipFile;

/** Build-time only. Preserve the server's ByteBuf delegates, covariant bridges,
 * protocol methods, invokedynamic handles and stack maps. Never load the server jar. */
public final class NettyBuffers extends Remapper {
    private final MappingSet tiny;
    private final ZipFile server;
    private final Map<String, ClassNode> originals = new HashMap<>();
    private final int inter;
    private final String cryptException;

    private NettyBuffers(Path mapping, ZipFile server) throws IOException {
        super(Opcodes.ASM9);
        this.server = server;
        tiny = TinyV2Parser.parse(mapping);
        tiny.reindex();
        inter = tiny.resolveNs("intermediary");
        if (tiny.resolveNs("official") != 0 || tiny.resolveNs("named") != tiny.primaryNs) {
            throw new IllegalArgumentException("Expected merged Tiny v2 with official descriptors");
        }
        cryptException = official("util/CryptException");
    }

    private String official(String name) {
        var mapping = tiny.byPrimaryName("net/minecraft/" + name);
        if (mapping == null) throw new IllegalArgumentException("Missing mapping: " + name);
        return mapping.name(0);
    }

    private ClassNode original(String name) {
        return originals.computeIfAbsent(name, key -> {
            var entry = server.getEntry(key + ".class");
            if (entry == null) throw new IllegalArgumentException("Missing server class: " + key);
            try (var input = server.getInputStream(entry)) {
                var node = new ClassNode();
                new ClassReader(input).accept(node, 0);
                return node;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    @Override public String map(String name) {
        // Only the private RSA key decoder and its catch site use CryptException.
        // Its generated shadow is NOT Throwable. Use the JDK checked error with
        // the same (Throwable) constructor; the public error stays DecoderException.
        if (cryptException.equals(name)) return "java/security/GeneralSecurityException";
        ClassMapping cls = tiny.byName(0, name);
        return cls == null ? name : cls.name(inter);
    }

    @Override public String mapFieldName(String owner, String name, String desc) {
        ClassMapping cls = tiny.byName(0, owner);
        if (cls == null) return name;
        for (var field : cls.fields) {
            if (field.name(0).equals(name) && field.desc0.equals(desc)) return field.name(inter);
        }
        throw new IllegalArgumentException("Unmapped field: " + owner + "." + name + desc);
    }

    @Override public String mapMethodName(String owner, String name, String desc) {
        if (name.startsWith("<") || name.startsWith("astrium$")) return name;
        // javac may encode a subclass owner for an inherited method, e.g.
        // BlockPos.getX is declared by Vec3i and only mapped on Vec3i.
        for (String type = owner; type != null; type = original(type).superName) {
            ClassMapping cls = tiny.byName(0, type);
            if (cls == null) break; // JDK / Netty / library method
            for (var method : cls.methods) {
                if (method.name(0).equals(name) && method.desc0.equals(desc)) return method.name(inter);
            }
        }
        if (!owner.contains("/")) throw new IllegalArgumentException("Unmapped call: " + owner + "." + name + desc);
        return name;
    }

    /** Pull only the reachable, stateless wire helpers into FriendlyByteBuf.
     * The rest of the tree (including those helpers' shadow classes) is untouched.
     * Appended bodies are scanned too: Utf8String -> VarInt -> hasContinuationBit. */
    private void wireHelpers(ClassNode buffer) {
        Map<String, Set<String>> allowed = Map.of(
                "net/minecraft/network/VarInt", Set.of("read", "write", "hasContinuationBit"),
                "net/minecraft/network/VarLong", Set.of("read", "write", "hasContinuationBit"),
                "net/minecraft/network/Utf8String", Set.of("read", "write"),
                "net/minecraft/util/Mth", Set.of("positiveCeilDiv"),
                "net/minecraft/util/LenientJsonParser", Set.of("parse"),
                "net/minecraft/util/Crypt", Set.of("byteToPublicKey"));
        Map<String, String> copied = new HashMap<>();
        for (int i = 0; i < buffer.methods.size(); i++) {
            for (var insn : buffer.methods.get(i).instructions) {
                if (!(insn instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKESTATIC) continue;
                ClassMapping owner = tiny.byName(0, call.owner);
                if (owner == null || !allowed.containsKey(owner.primaryName())) continue;
                var method = owner.methods.stream().filter(m -> m.name(0).equals(call.name)
                        && m.desc0.equals(call.desc)).findFirst().orElseThrow();
                if (!allowed.get(owner.primaryName()).contains(method.primaryName())) {
                    throw new IllegalArgumentException("Unexpected wire helper: " + method.primaryName());
                }
                String key = call.owner + '.' + call.name + call.desc;
                call.name = copied.computeIfAbsent(key, unused -> {
                    var body = original(call.owner).methods.stream().filter(m -> m.name.equals(call.name)
                            && m.desc.equals(call.desc)).findFirst().orElseThrow();
                    String local = "astrium$" + method.name(inter);
                    var helper = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC,
                            local, body.desc, null, null);
                    body.accept(helper);
                    buffer.methods.add(helper);
                    return local;
                });
                call.owner = buffer.name;
            }
        }
        System.out.println("[netty] private wire helpers=" + copied.size());
    }

    private void emit(String simple, String expected, String parent, Path stage) throws IOException {
        ClassNode node = original(official("network/" + simple));
        if (!map(node.name).equals(expected) || !map(node.superName).equals(parent)) {
            throw new IllegalArgumentException("Unexpected 1.21.11 hierarchy: " + simple);
        }
        int originalCount = node.methods.size();
        if (parent.equals("io/netty/buffer/ByteBuf")) wireHelpers(node);
        var mapped = new ClassNode();
        node.accept(new ClassRemapper(mapped, this));
        // The generated StreamEncoder/Decoder and ResourceKey are raw classes.
        // Do not advertise impossible type arguments to javac or reflection.
        // Keep unrelated generics (e.g. the registry decorator) and every JVM descriptor.
        for (var method : mapped.methods) {
            if (method.signature != null && method.signature.matches(".*Lnet/minecraft/[^;<]+<.*")) {
                method.signature = null;
            }
        }
        var writer = new ClassWriter(0); // stack/locals are unchanged; remap original frames
        mapped.accept(writer);
        Path out = stage.resolve(expected + ".class");
        Files.createDirectories(out.getParent());
        Files.write(out, writer.toByteArray());
        System.out.printf("[netty] %s -> %s (server methods=%d)%n", simple, expected, originalCount);
    }

    public static void main(String[] args) throws Exception {
        String friendly = "net/minecraft/class_2540", registry = "net/minecraft/class_9129";
        try (var server = new ZipFile(args[1])) {
            var tool = new NettyBuffers(Path.of(args[0]), server);
            tool.emit("FriendlyByteBuf", friendly, "io/netty/buffer/ByteBuf", Path.of(args[2]));
            tool.emit("RegistryFriendlyByteBuf", registry, friendly, Path.of(args[2]));
        }
        // The candidate directory leads the classpath, followed by the complete
        // staging tree. Force JVM verification and check the Netty ABI before publication.
        Class<?> base = Class.forName(friendly.replace('/', '.'));
        Class<?> child = Class.forName(registry.replace('/', '.'));
        if (base.getSuperclass() != ByteBuf.class || child.getSuperclass() != base)
            throw new LinkageError("incorrect buffer hierarchy");
        base.getConstructor(ByteBuf.class);
        child.getConstructor(ByteBuf.class, Class.forName("net.minecraft.class_5455", false, base.getClassLoader()));
        for (var method : child.getMethods()) {
            if (Modifier.isAbstract(method.getModifiers())) throw new AbstractMethodError(method.toString());
        }
        System.out.println("[netty] verified against " + ByteBuf.class.getProtectionDomain().getCodeSource().getLocation());
    }
}
