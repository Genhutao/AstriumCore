package astrium;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Injects {@link AstriumHook} calls for the selected Minecraft version. All targets were checked
 * against the official client archives.
 */
public final class AstriumTransformer implements ClassFileTransformer {

    private enum Push { NONE, THIS, ARG1, THIS_AND_CONNECTION, CONNECTION_AND_CLIENT, KEYPRESS }

    private enum At { ENTRY, RETURN }

    private static final class Target {
        final String obfClass;
        final String method;
        final String desc;
        final String hookName;
        final String hookDesc;
        final Push push;
        final At at;
        final String label;

        Target(String obfClass, String method, String desc,
               String hookName, String hookDesc, Push push, String label) {
            this(obfClass, method, desc, hookName, hookDesc, push, At.ENTRY, label);
        }

        Target(String obfClass, String method, String desc,
               String hookName, String hookDesc, Push push, At at, String label) {
            this.obfClass = obfClass;
            this.method = method;
            this.desc = desc;
            this.hookName = hookName;
            this.hookDesc = hookDesc;
            this.push = push;
            this.at = at;
            this.label = label;
        }
    }

    private static final String HOOK = "astrium/AstriumHook";
    private static final String INTERMEDIARY_MINECRAFT = "net/minecraft/class_310";
    private static final String INTERMEDIARY_LISTENER = "net/minecraft/class_8673";

    // Fabric Loader 0.18.4 remaps the official 1.21.11 client before the JVM transformer runs.
    private static final List<Target> TARGETS_1_21_11_INTERMEDIARY = Arrays.asList(
            new Target(INTERMEDIARY_MINECRAFT, "method_1514", "()V", "onClientStart", "()V",
                    Push.NONE, "Minecraft startup -> Events.onClientStart"),
            new Target(INTERMEDIARY_MINECRAFT, "method_1574", "()V", "onClientTick", "()V",
                    Push.NONE, "Minecraft#tick -> Events.onClientTick"),
            new Target(INTERMEDIARY_MINECRAFT, "method_1523", "(Z)V", "onRunTick", "()V",
                    Push.NONE, "Minecraft#runTick"),
            new Target("net/minecraft/class_329", "method_1753", "(Lnet/minecraft/class_332;Lnet/minecraft/class_9779;)V",
                    "onGuiRender", "(Ljava/lang/Object;)V", Push.ARG1, "Gui#render HUD"),
            new Target("net/minecraft/class_437", "method_25426", "()V", "onScreenInit", "(Ljava/lang/Object;)V",
                    Push.THIS, "Screen#init"),
            new Target("net/minecraft/class_634", "method_11120", "(Lnet/minecraft/class_2678;)V", "onLogin",
                    "(Ljava/lang/Object;Ljava/lang/Object;)V", Push.THIS_AND_CONNECTION, At.RETURN,
                    "ClientPacketListener#handleLogin -> Events.onJoin"),
            new Target("net/minecraft/class_634", "method_52798", "(Lnet/minecraft/class_8588;)V", "onReconfiguration",
                    "(Ljava/lang/Object;)V", Push.THIS, At.RETURN, "ClientPacketListener#handleConfigurationStart"),
            new Target(INTERMEDIARY_LISTENER, "method_10839", "(Lnet/minecraft/class_9812;)V", "onDisconnect",
                    "(Ljava/lang/Object;Ljava/lang/Object;)V", Push.CONNECTION_AND_CLIENT, At.RETURN,
                    "ClientCommonPacketListenerImpl#onDisconnect -> Events.onDisconnect"),
            new Target("net/minecraft/class_634", "method_47658", "()V", "onDisconnect",
                    "(Ljava/lang/Object;Ljava/lang/Object;)V", Push.CONNECTION_AND_CLIENT, At.RETURN,
                    "ClientPacketListener#close -> Events.onDisconnect"),
            new Target("net/minecraft/class_634", "method_11152", "(Lnet/minecraft/class_8710;)V", "onCustomPayload",
                    "(Ljava/lang/Object;)V", Push.ARG1, "ClientPacketListener#handleCustomPayload -> Networking"),
            new Target("net/minecraft/class_309", "method_1466", "(JILnet/minecraft/class_11908;)V", "onKeyPress",
                    "(ILjava/lang/Object;)V", Push.KEYPRESS, "KeyboardHandler#keyPress -> Input")
    );

    private static final String MOJANG_MINECRAFT = "net/minecraft/client/Minecraft";
    private static final String MOJANG_LISTENER = "net/minecraft/client/multiplayer/ClientCommonPacketListenerImpl";
    private static final String MOJANG_PLAY_LISTENER = "net/minecraft/client/multiplayer/ClientPacketListener";

    // The pinned Forge 61.2.4 production installer uses Mojang names, not the names
    // in the original client archive. Keep these sites separate from vanilla and Knot.
    private static final List<Target> TARGETS_1_21_11_MOJANG = Arrays.asList(
            new Target(MOJANG_MINECRAFT, "run", "()V", "onClientStart", "()V",
                    Push.NONE, "Minecraft startup -> Events.onClientStart"),
            new Target(MOJANG_MINECRAFT, "tick", "()V", "onClientTick", "()V",
                    Push.NONE, "Minecraft#tick -> Events.onClientTick"),
            new Target(MOJANG_MINECRAFT, "runTick", "(Z)V", "onRunTick", "()V",
                    Push.NONE, "Minecraft#runTick"),
            new Target("net/minecraft/client/gui/Gui", "render",
                    "(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/DeltaTracker;)V",
                    "onGuiRender", "(Ljava/lang/Object;)V", Push.ARG1, "Gui#render HUD"),
            new Target("net/minecraft/client/gui/screens/Screen", "init", "()V",
                    "onScreenInit", "(Ljava/lang/Object;)V", Push.THIS, "Screen#init"),
            new Target(MOJANG_PLAY_LISTENER, "handleLogin", "(Lnet/minecraft/network/protocol/game/ClientboundLoginPacket;)V",
                    "onLogin", "(Ljava/lang/Object;Ljava/lang/Object;)V", Push.THIS_AND_CONNECTION, At.RETURN,
                    "ClientPacketListener#handleLogin -> Events.onJoin"),
            new Target(MOJANG_PLAY_LISTENER, "handleConfigurationStart",
                    "(Lnet/minecraft/network/protocol/game/ClientboundStartConfigurationPacket;)V",
                    "onReconfiguration", "(Ljava/lang/Object;)V", Push.THIS, At.RETURN,
                    "ClientPacketListener#handleConfigurationStart"),
            new Target(MOJANG_LISTENER, "onDisconnect", "(Lnet/minecraft/network/DisconnectionDetails;)V",
                    "onDisconnect", "(Ljava/lang/Object;Ljava/lang/Object;)V", Push.CONNECTION_AND_CLIENT, At.RETURN,
                    "ClientCommonPacketListenerImpl#onDisconnect -> Events.onDisconnect"),
            new Target(MOJANG_PLAY_LISTENER, "close", "()V", "onDisconnect",
                    "(Ljava/lang/Object;Ljava/lang/Object;)V", Push.CONNECTION_AND_CLIENT, At.RETURN,
                    "ClientPacketListener#close -> Events.onDisconnect"),
            new Target(MOJANG_PLAY_LISTENER, "handleCustomPayload",
                    "(Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload;)V",
                    "onCustomPayload", "(Ljava/lang/Object;)V", Push.ARG1,
                    "ClientPacketListener#handleCustomPayload -> Networking"),
            new Target("net/minecraft/client/KeyboardHandler", "keyPress", "(JILnet/minecraft/client/input/KeyEvent;)V",
                    "onKeyPress", "(ILjava/lang/Object;)V", Push.KEYPRESS, "KeyboardHandler#keyPress -> Input")
    );

    private static final List<Target> TARGETS_1_21_11 = Arrays.asList(
            // net.minecraft.client.gui.Gui#render(GuiGraphics, DeltaTracker) -> giq.a
            new Target("giq", "a", "(Lgir;Lgez;)V",
                    "onGuiRender", "(Ljava/lang/Object;)V", Push.ARG1,
                    "Gui#render HUD"),
            // net.minecraft.client.Minecraft#runTick(boolean) -> gfj.d
            new Target("gfj", "d", "(Z)V",
                    "onRunTick", "()V", Push.NONE,
                    "Minecraft#runTick"),
            // net.minecraft.client.gui.screens.Screen#init() -> gsb.bg_
            new Target("gsb", "bg_", "()V",
                    "onScreenInit", "(Ljava/lang/Object;)V", Push.THIS,
                    "Screen#init"),
            // Netty queues this handler and throws. Only a normal return finishes login.
            new Target("hig", "a", "(Laew;)V", "onLogin",
                    "(Ljava/lang/Object;Ljava/lang/Object;)V", Push.THIS_AND_CONNECTION, At.RETURN,
                    "ClientPacketListener#handleLogin -> Events.onJoin"),
            // A connection can replace its Play listener during reconfiguration.
            new Target("hig", "a", "(Lahi;)V", "onReconfiguration",
                    "(Ljava/lang/Object;)V", Push.THIS, At.RETURN,
                    "ClientPacketListener#handleConfigurationStart"),
            new Target("hia", "a", "(Lww;)V", "onDisconnect",
                    "(Ljava/lang/Object;Ljava/lang/Object;)V", Push.CONNECTION_AND_CLIENT, At.RETURN,
                    "ClientCommonPacketListenerImpl#onDisconnect -> Events.onDisconnect"),
            // Minecraft also closes its Play listener directly when leaving the world.
            new Target("hig", "j", "()V", "onDisconnect",
                    "(Ljava/lang/Object;Ljava/lang/Object;)V", Push.CONNECTION_AND_CLIENT, At.RETURN,
                    "ClientPacketListener#close -> Events.onDisconnect"),
            // API 4: net.minecraft.client.multiplayer.ClientPacketListener#handleCustomPayload -> hig.a(Lacd;)
            new Target("hig", "a", "(Lacd;)V",
                    "onCustomPayload", "(Ljava/lang/Object;)V", Push.ARG1,
                    "ClientPacketListener#handleCustomPayload -> Networking"),
            // API 5: net.minecraft.client.KeyboardHandler#keyPress(long,int,KeyEvent) -> gfi.a(JILgzb;)V
            //        private method; slots: 0=this, 1/2=long, 3=int action, 4=KeyEvent
            new Target("gfi", "a", "(JILgzb;)V",
                    "onKeyPress", "(ILjava/lang/Object;)V", Push.KEYPRESS,
                    "KeyboardHandler#keyPress -> Input")
    );

    private static final Set<String> PATCHED = ConcurrentHashMap.newKeySet();
    private final Map<String, List<Target>> byClass;
    private final Map<String, List<Target>> intermediaryByClass;
    private final Map<String, List<Target>> mojangByClass;

    public AstriumTransformer() {
        this(ClientVersion.current());
    }

    AstriumTransformer(ClientVersion version) {
        byClass = index(targetsFor(version));
        intermediaryByClass = version == ClientVersion.V1_21_11
                ? index(TARGETS_1_21_11_INTERMEDIARY) : Collections.emptyMap();
        mojangByClass = version == ClientVersion.V1_21_11
                ? index(TARGETS_1_21_11_MOJANG) : Collections.emptyMap();
    }

    private static Map<String, List<Target>> index(List<Target> targets) {
        Map<String, List<Target>> byClass = new HashMap<>();
        for (Target target : targets) {
            byClass.computeIfAbsent(target.obfClass, ignored -> new ArrayList<>()).add(target);
        }
        return byClass;
    }

    private static List<Target> targetsFor(ClientVersion version) {
        if (version == ClientVersion.UNKNOWN) {
            return Collections.emptyList();
        }
        List<Target> targets = new ArrayList<>();
        At startup = version.startAt == ClientVersion.StartAt.RETURN ? At.RETURN : At.ENTRY;
        targets.add(new Target(version.gameClass, version.startMethod, "()V", "onClientStart", "()V",
                Push.NONE, startup, "Minecraft startup -> Events.onClientStart"));
        targets.add(new Target(version.gameClass, version.tickMethod, "()V", "onClientTick", "()V",
                Push.NONE, "Minecraft#tick -> Events.onClientTick"));
        if (version == ClientVersion.V1_21_11) {
            targets.addAll(TARGETS_1_21_11);
        }
        return targets;
    }

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        if (className == null) {
            return null;
        }
        ClientRuntime.Names names = ClientRuntime.namesFor(loader, intermediaryByClass.containsKey(className));
        if (names == null) {
            return null;
        }
        List<Target> targets;
        switch (names) {
            case MOJANG: targets = mojangByClass.get(className); break;
            case INTERMEDIARY: targets = intermediaryByClass.get(className); break;
            default: targets = byClass.get(className); break;
        }
        if (targets == null) {
            return null;
        }
        try {
            ClassReader cr = new ClassReader(classfileBuffer);
            ClassWriter cw = new ClassWriter(cr, ClassWriter.COMPUTE_MAXS);
            final boolean[] changed = {false};
            cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor,
                                                 String signature, String[] exceptions) {
                    final MethodVisitor mv = super.visitMethod(access, name, descriptor,
                            signature, exceptions);
                    final Target t = match(targets, name, descriptor);
                    if (t == null) {
                        return mv;
                    }
                    changed[0] = true;
                    System.out.println("[astrium-agent] patching " + t.obfClass + "." + t.method
                            + t.desc + " (" + t.label + ") -> " + HOOK + "." + t.hookName);
                    return new MethodVisitor(Opcodes.ASM9, mv) {
                        @Override
                        public void visitCode() {
                            super.visitCode();
                            if (t.at == At.ENTRY) {
                                emitHook();
                            }
                        }

                        @Override
                        public void visitFrame(int type, int numLocal, Object[] local,
                                               int numStack, Object[] stack) {
                            // Vanilla chops dead locals at some return labels, including `this`.
                            // Return hooks read slot 0, which these verified methods never write.
                            if (usesReceiverOnReturn() && (numLocal == 0 || local[0] == Opcodes.TOP)) {
                                Object[] locals = new Object[Math.max(1, numLocal)];
                                if (numLocal != 0) {
                                    System.arraycopy(local, 0, locals, 0, numLocal);
                                }
                                locals[0] = t.obfClass;
                                super.visitFrame(type, locals.length, locals, numStack, stack);
                            } else {
                                super.visitFrame(type, numLocal, local, numStack, stack);
                            }
                        }

                        @Override
                        public void visitVarInsn(int opcode, int varIndex) {
                            if (usesReceiverOnReturn() && varIndex == 0
                                    && opcode >= Opcodes.ISTORE && opcode <= Opcodes.ASTORE) {
                                throw new IllegalStateException(t.label + " writes its receiver slot");
                            }
                            super.visitVarInsn(opcode, varIndex);
                        }

                        @Override
                        public void visitInsn(int opcode) {
                            if (t.at == At.RETURN && opcode == Opcodes.RETURN) {
                                emitHook();
                            }
                            super.visitInsn(opcode);
                        }

                        private boolean usesReceiverOnReturn() {
                            return t.at == At.RETURN && (t.push == Push.THIS
                                    || t.push == Push.THIS_AND_CONNECTION || t.push == Push.CONNECTION_AND_CLIENT);
                        }

                        private void emitHook() {
                            switch (t.push) {
                                case THIS:
                                    mv.visitVarInsn(Opcodes.ALOAD, 0);
                                    break;
                                case THIS_AND_CONNECTION:
                                    mv.visitVarInsn(Opcodes.ALOAD, 0);
                                    loadListenerField("b", "Lwu;");
                                    break;
                                case CONNECTION_AND_CLIENT:
                                    loadListenerField("b", "Lwu;");
                                    loadListenerField("a", "Lgfj;");
                                    break;
                                case ARG1:
                                    mv.visitVarInsn(Opcodes.ALOAD, 1);
                                    break;
                                case KEYPRESS:
                                    // long window (slots 1-2), int action (slot 3), KeyEvent (slot 4)
                                    mv.visitVarInsn(Opcodes.ILOAD, 3);
                                    mv.visitVarInsn(Opcodes.ALOAD, 4);
                                    break;
                                case NONE:
                                    break;
                            }
                            mv.visitMethodInsn(Opcodes.INVOKESTATIC, HOOK, t.hookName,
                                    t.hookDesc, false);
                        }

                        private void loadListenerField(String name, String descriptor) {
                            mv.visitVarInsn(Opcodes.ALOAD, 0);
                            String owner = "hia";
                            boolean connection = name.equals("b");
                            if (names == ClientRuntime.Names.INTERMEDIARY) {
                                owner = INTERMEDIARY_LISTENER;
                                name = connection ? "field_45589" : "field_45588";
                                descriptor = connection ? "Lnet/minecraft/class_2535;" : "Lnet/minecraft/class_310;";
                            } else if (names == ClientRuntime.Names.MOJANG) {
                                owner = MOJANG_LISTENER;
                                name = connection ? "connection" : "minecraft";
                                descriptor = connection ? "Lnet/minecraft/network/Connection;" : "L" + MOJANG_MINECRAFT + ";";
                            }
                            mv.visitFieldInsn(Opcodes.GETFIELD, owner, name, descriptor);
                        }
                    };
                }
            }, ClassReader.EXPAND_FRAMES);
            if (!changed[0]) {
                return null;
            }
            byte[] out = cw.toByteArray();
            if (ClientRuntime.usesManagedLoader() && !ClientRuntime.bindGame(loader, names)) {
                return null;
            }
            PATCHED.add(className);
            System.out.println("[astrium-agent] transformed " + className + ", "
                    + classfileBuffer.length + " -> " + out.length + " bytes"
                    + " (patched classes: " + PATCHED.size() + ")");
            return out;
        } catch (Throwable t) {
            System.err.println("[astrium-agent] transform failed for " + className + ": " + t);
            t.printStackTrace();
            return null;
        }
    }

    private static Target match(List<Target> targets, String name, String descriptor) {
        for (Target t : targets) {
            if (t.method.equals(name) && t.desc.equals(descriptor)) {
                return t;
            }
        }
        return null;
    }

    /** Diagnostics only: how many of the wired targets have actually been patched. */
    public static int patchedCount() {
        return PATCHED.size();
    }

    public static int targetCount() {
        return targetsFor(ClientVersion.current()).size();
    }
}
