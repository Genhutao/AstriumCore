package com.mcchajian.rt.mixin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * <b>真实 Java 值语义改写器</b>：在影子类 {@code defineClass} 之前，把 1.21.11 Fabric intermediary
 * 树里少量最高频、语义可如实实现的方法体，从生成器的
 * {@code ShadowDispatch.cannotDispatch(...)} / 未实现 native handler 替换为对
 * {@link RealShadowRuntime} 的调用（真实值语义；不是 init-safe 占位）。
 *
 * <p>改写只发生在以下类（内部名，intermediary 命名空间）：</p>
 * <ul>
 *   <li>{@code net/minecraft/class_2960} Identifier</li>
 *   <li>{@code net/minecraft/class_2561} Component / {@code class_5250} MutableComponent</li>
 *   <li>{@code net/minecraft/class_2378} Registry / {@code class_7923} BuiltInRegistries /
 *       {@code class_7924} Registries / {@code class_5321} ResourceKey</li>
 *   <li>{@code net/minecraft/class_151} IdentifierException（改成真正继承 RuntimeException 的
 *       异常类，模组的 {@code catch (IdentifierException)} 才能通过校验器/被捕获）</li>
 * </ul>
 *
 * <p>每个被改写的方法都变成<b>无分支直线代码</b>（参数原样压栈 → 调 runtime 帮助方法 →
 * checkcast 返回），所以不需要重算栈图；{@link ShadowClassLoader} 用 {@code ClassWriter(COMPUTE_MAXS)}
 * 只补 max_stack/max_locals，其余方法原有 StackMapTable 逐字节保留。改写不触碰生成器、映射或
 * native 分发表；未列入的方法保持生成器原行为（strict 模式下仍按真实失败原因报错）。</p>
 */
public final class RealShadowSemantics {

    private static final String RT = "com/mcchajian/rt/mixin/RealShadowRuntime";

    private static final String IDENTIFIER = "net/minecraft/class_2960";
    private static final String COMPONENT = "net/minecraft/class_2561";
    private static final String MUTABLE = "net/minecraft/class_5250";
    private static final String REGISTRY = "net/minecraft/class_2378";
    private static final String MAPPED_REGISTRY = "net/minecraft/class_2370";
    private static final String BUILTIN = "net/minecraft/class_7923";
    private static final String REGISTRIES = "net/minecraft/class_7924";
    private static final String RESOURCE_KEY = "net/minecraft/class_5321";
    private static final String IDENTIFIER_EXCEPTION = "net/minecraft/class_151";

    // ---- 重型模组真实内容/注册/命令语义（round2，strict 真实语义） ----
    private static final String ITEM = "net/minecraft/class_1792";
    private static final String ITEM_PROPERTIES = "net/minecraft/class_1792$class_1793";
    private static final String ITEM_STACK = "net/minecraft/class_1799";
    private static final String BLOCK = "net/minecraft/class_2248";
    private static final String BLOCK_ITEM = "net/minecraft/class_1747";
    private static final String SOUND_EVENT = "net/minecraft/class_3414";
    private static final String TAG_KEY = "net/minecraft/class_6862";
    private static final String FEATURE_FLAG_SET = "net/minecraft/class_7699";
    private static final String DATA_COMPONENT_TYPE = "net/minecraft/class_9331";
    private static final String DATA_COMPONENT_SIMPLE = "net/minecraft/class_9331$class_9332$class_9333";
    private static final String HOLDER = "net/minecraft/class_6880";
    private static final String HOLDER_DIRECT = "net/minecraft/class_6880$class_6881";
    private static final String HOLDER_REF = "net/minecraft/class_6880$class_6883";
    private static final String COMMANDS = "net/minecraft/class_2170";
    private static final String ENTITY_ARGUMENT = "net/minecraft/class_2191";
    private static final String DISPENSER_BLOCK = "net/minecraft/class_2315";
    private static final String ENV_ATTRIBUTE = "net/minecraft/class_12197";
    private static final String ENV_ATTRIBUTE_BUILDER = "net/minecraft/class_12197$class_12198";
    private static final String COMMAND_SOURCE = "net/minecraft/class_2168";
    private static final String COMMON_LEVEL_ACCESSOR = "net/minecraft/class_5423";
    private static final String ENTITY_TYPE = "net/minecraft/class_1299";
    private static final String SYNCHED_ENTITY_DATA = "net/minecraft/class_2945";
    private static final String LIVING_ENTITY = "net/minecraft/class_1309";
    private static final String SERVER_LEVEL_ACCESSOR = "net/minecraft/class_5425";
    private static final String MOB = "net/minecraft/class_1308";
    private static final String PATH_NAVIGATION = "net/minecraft/class_1408";
    private static final String PERMISSION_PROVIDER_CHECK = "net/minecraft/class_12095";
    private static final String PERMISSION_SET = "net/minecraft/class_12096";
    private static final String PERMISSION_CHECK = "net/minecraft/class_12090";
    private static final String PERMISSION_CHECK_ALWAYS = "net/minecraft/class_12090$class_12091";
    private static final String PERMISSION_CHECK_LEVEL = "net/minecraft/class_12090$class_12092";
    /** 第 100 轮：真实 MinecraftServer 门面（生命周期/tick/命令源 getServer）。 */
    private static final String MINECRAFT_SERVER = "net/minecraft/server/MinecraftServer";
    /** 第 100 轮：Player.nameAndId（权限/owner 判定用）。 */
    private static final String PLAYER = "net/minecraft/class_1657";
    /** 第 100 轮：BlockPos.containing(Position)（命令位置换算）。 */
    private static final String BLOCK_POS = "net/minecraft/class_2338";
    /** 第 101 轮：实体/玩家身份与 ServerPlayer 系统消息、连接 handler 的玩家读取。 */
    private static final String ENTITY = "net/minecraft/class_1297";
    private static final String SERVER_PLAYER = "net/minecraft/class_3222";
    private static final String CONNECTION = "net/minecraft/class_3244";
    /** 第 102 轮：ServerGamePacketListenerImpl 的父类，声明 send(Packet)（method_14364）。 */
    private static final String SERVER_COMMON_LISTENER = "net/minecraft/class_8609";
    /** 第 102 轮：CustomPacketPayload.codec(encoder, decoder)（Fabric 1.21.11 payload codec）。 */
    private static final String CUSTOM_PAYLOAD = "net/minecraft/class_8710";
    /** 第 103 轮：Level / ServerLevel / PlayerList 世界状态真实视图。 */
    private static final String LEVEL = "net/minecraft/class_1937";
    private static final String SERVER_LEVEL = "net/minecraft/class_3218";
    private static final String PLAYER_LIST = "net/minecraft/class_3324";
    private static final String CHUNK_POS = "net/minecraft/class_1923";
    /** 第 104 轮：DimensionDataStorage / ServerChunkCache 真实壳。 */
    private static final String DATA_STORAGE = "net/minecraft/class_26";
    private static final String CHUNK_CACHE = "net/minecraft/class_3215";
    /** 第 104 轮：SavedData 脏标记（内存态）。 */
    private static final String SAVED_DATA = "net/minecraft/class_18";
    /** 第 105 轮：LevelData.RespawnData（出生点/维度/朝向真实视图）。 */
    private static final String RESPAWN_DATA = "net/minecraft/class_5217$class_12064";
    /** 第 106 轮：CreativeModeTabs（创造模式标签页重建）。 */
    private static final String CREATIVE_MODE_TABS = "net/minecraft/class_7706";
    /** 第 106 轮：LayeredRegistryAccess（MinecraftServer.registries）与 WorldOptions（世界种子）。 */
    private static final String LAYERED_REGISTRIES = "net/minecraft/class_7780";
    private static final String WORLD_OPTIONS = "net/minecraft/class_5285";
    /** 第 133 轮：随机源真实 LCG/派生物（LegacyRandomSource 构造器/next + BitRandomSource 默认方法）。 */
    private static final String LEGACY_RANDOM = "net/minecraft/class_5820";
    private static final String BIT_RANDOM = "net/minecraft/class_6566";

    private static final Set<String> TARGETS = new LinkedHashSet<String>();
    /** Runtime.registerClass 需要的类（值对象/异常）。 */
    private static final Set<String> TRACKED = new LinkedHashSet<String>();

    static {
        TARGETS.add(IDENTIFIER);
        TARGETS.add(COMPONENT);
        TARGETS.add(MUTABLE);
        TARGETS.add(REGISTRY);
        TARGETS.add(MAPPED_REGISTRY);
        TARGETS.add(BUILTIN);
        TARGETS.add(REGISTRIES);
        TARGETS.add(RESOURCE_KEY);
        TARGETS.add(IDENTIFIER_EXCEPTION);
        // 重型模组真实内容/命令语义（strict）：
        TARGETS.add(ITEM);
        TARGETS.add(ITEM_PROPERTIES);
        TARGETS.add(ITEM_STACK);
        TARGETS.add(BLOCK);
        TARGETS.add(BLOCK_ITEM);
        TARGETS.add(SOUND_EVENT);
        TARGETS.add(TAG_KEY);
        TARGETS.add(FEATURE_FLAG_SET);
        TARGETS.add(DATA_COMPONENT_TYPE);
        TARGETS.add(DATA_COMPONENT_SIMPLE);
        TARGETS.add(HOLDER);
        TARGETS.add(HOLDER_DIRECT);
        TARGETS.add(HOLDER_REF);
        TARGETS.add(COMMANDS);
        TARGETS.add(ENTITY_ARGUMENT);
        TARGETS.add(DISPENSER_BLOCK);
        TARGETS.add(ENV_ATTRIBUTE);
        TARGETS.add(ENV_ATTRIBUTE_BUILDER);
        TARGETS.add(COMMAND_SOURCE);
        TARGETS.add(COMMON_LEVEL_ACCESSOR);
        TARGETS.add(ENTITY_TYPE);
        TARGETS.add(SYNCHED_ENTITY_DATA);
        TARGETS.add(LIVING_ENTITY);
        TARGETS.add(SERVER_LEVEL_ACCESSOR);
        TARGETS.add(ENTITY);
        TARGETS.add(MOB);
        TARGETS.add(PATH_NAVIGATION);
        TARGETS.add(PERMISSION_PROVIDER_CHECK);
        TARGETS.add(PERMISSION_SET);
        TARGETS.add(PERMISSION_CHECK);
        TARGETS.add(PERMISSION_CHECK_ALWAYS);
        TARGETS.add(PERMISSION_CHECK_LEVEL);
        TARGETS.add(MINECRAFT_SERVER);
        TARGETS.add(PLAYER);
        TARGETS.add(BLOCK_POS);
        TARGETS.add(ENTITY);
        TARGETS.add(SERVER_PLAYER);
        TARGETS.add(CONNECTION);
        TARGETS.add(SERVER_COMMON_LISTENER);
        TARGETS.add(CUSTOM_PAYLOAD);
        TARGETS.add(LEVEL);
        TARGETS.add(SERVER_LEVEL);
        TARGETS.add(PLAYER_LIST);
        TARGETS.add(CHUNK_POS);
        TARGETS.add(DATA_STORAGE);
        TARGETS.add(CHUNK_CACHE);
        TARGETS.add(SAVED_DATA);
        TARGETS.add(RESPAWN_DATA);
        TARGETS.add(CREATIVE_MODE_TABS);
        TARGETS.add(LAYERED_REGISTRIES);
        TARGETS.add(WORLD_OPTIONS);
        TARGETS.add(LEGACY_RANDOM);
        TARGETS.add(BIT_RANDOM);
        TRACKED.addAll(TARGETS);
    }

    private static final List<String> REWRITTEN = new ArrayList<String>();
    private static int rewrittenMethods;
    private static int rewrittenClasses;
    private static final Map<String, Integer> BY_CLASS = new LinkedHashMap<String, Integer>();

    private RealShadowSemantics() {
    }

    public static synchronized void reset() {
        REWRITTEN.clear();
        BY_CLASS.clear();
        rewrittenMethods = 0;
        rewrittenClasses = 0;
    }

    public static synchronized int rewrittenMethods() {
        return rewrittenMethods;
    }

    public static synchronized int rewrittenClasses() {
        return rewrittenClasses;
    }

    public static synchronized List<String> rewritten() {
        return new ArrayList<String>(REWRITTEN);
    }

    public static synchronized Map<String, Integer> rewrittenByClass() {
        return new LinkedHashMap<String, Integer>(BY_CLASS);
    }

    /** Generated exception classes (real superclass is a JDK Throwable); populated by ShadowClassLoader. */
    private static volatile java.util.Set<String> THROWABLE_CLASSES = java.util.Collections.emptySet();

    public static void setThrowableClasses(final java.util.Set<String> names) {
        THROWABLE_CLASSES = names == null ? java.util.Collections.<String>emptySet()
                : java.util.Collections.unmodifiableSet(new java.util.HashSet<String>(names));
    }

    /** 是否是我们会做真实语义改写的影子类（供 ShadowClassLoader 快速跳过）。 */
    public static boolean isTarget(final String internalName) {
        return TARGETS.contains(internalName) || THROWABLE_CLASSES.contains(internalName);
    }

    /**
     * 仅在<b>真实 Fabric intermediary 1.21.11 树</b>上启用真实语义改写：旧"派生 intermediary"树
     * 里 class_XXXX 是另一套编号（可能同名不同类，例如旧树的 class_5250 不是 MutableComponent），
     * 若按名字改写会破坏旧树行为。真实树同时具备这些关键类（旧树缺 class_2960）。
     */
    public static boolean looksLikeRealIntermediary(final ShadowSource source) {
        return source != null
                && source.has("net/minecraft/class_2960")
                && source.has("net/minecraft/class_2561")
                && source.has("net/minecraft/class_5250")
                && source.has("net/minecraft/class_2378")
                && source.has("net/minecraft/class_7923")
                && source.has("net/minecraft/class_7924")
                && source.has("net/minecraft/class_5321")
                && source.has("net/minecraft/class_151");
    }

    /** 是否需要把定义出来的 Class 登记给 RealShadowRuntime（反射构造/异常类型）。 */
    public static boolean tracks(final String internalName) {
        return TRACKED.contains(internalName);
    }

    /**
     * 放宽影子类字段可见性：private/protected 实例/静态字段一律改 public（只放宽访问标志，不改
     * 字段语义/存储/是否 final）。真实 Fabric 模组字节码直接 getstatic 这些字段；即使生成器尚未
     * 改成 public，或字段没有 getField_ 访问器，也能通过 JVM 访问检查。
     */
    public static byte[] widenFields(final byte[] bytes) {
        final ClassReader reader = new ClassReader(bytes);
        final ClassWriter writer = new ClassWriter(reader, 0);
        final boolean[] dirty = new boolean[1];
        final ClassVisitor visitor = new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public FieldVisitor visitField(final int access, final String name, final String desc,
                                           final String signature, final Object value) {
                int flags = access;
                if ((flags & (Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED)) != 0) {
                    flags = (flags & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED))
                            | Opcodes.ACC_PUBLIC;
                    dirty[0] = true;
                }
                return super.visitField(flags, name, desc, signature, value);
            }
        };
        reader.accept(visitor, 0);
        return dirty[0] ? writer.toByteArray() : bytes;
    }

    /**
     * 第 133 轮：把影子方块类的 {@code createBlockStateDefinition(StateDefinition.Builder)}
     * 覆写中和为 no-op。模组方块常在 {@code method_9515} 里先调 {@code super} 再添加自定义属性；
     * 影子原版覆写是 native 占位（调用会抛错），导致整个方法失败丢失自定义属性。原版属性由
     * {@code ShadowVanillaBlockSchemas} 按真实类 schema 补齐；{@code class_4481}（Beehive）
     * 有 curated 真实属性实现，保留不动。
     */
    public static byte[] neutralizeBlockStateDefinition(final String internalName,
                                                        final byte[] bytes) {
        if (!internalName.startsWith("net/minecraft/")
                || "net/minecraft/class_4481".equals(internalName)) {
            return bytes;
        }
        try {
            final ClassNode cn = new ClassNode();
            new ClassReader(bytes).accept(cn, 0);
            boolean hit = false;
            for (final MethodNode m : cn.methods) {
                if ("method_9515".equals(m.name)
                        && "(Lnet/minecraft/class_2689$class_2690;)V".equals(m.desc)) {
                    final InsnList list = new InsnList();
                    list.add(new InsnNode(Opcodes.RETURN));
                    m.instructions = list;
                    m.tryCatchBlocks = new ArrayList<org.objectweb.asm.tree.TryCatchBlockNode>();
                    m.localVariables = null;
                    m.visibleLocalVariableAnnotations = null;
                    m.invisibleLocalVariableAnnotations = null;
                    m.maxStack = 0;
                    m.maxLocals = 2;
                    hit = true;
                }
            }
            if (!hit) {
                return bytes;
            }
            final ClassWriter out = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            cn.accept(out);
            return out.toByteArray();
        } catch (final Throwable t) {
            return bytes;
        }
    }

    /**
     * 对目标影子类做真实语义改写；非目标类返回原数组（零拷贝）。
     */
    public static byte[] rewrite(final String internalName, final byte[] bytes) {
        return rewrite(internalName, bytes, false, false);
    }

    static synchronized byte[] rewrite(final String internalName, final byte[] bytes, boolean stackComponents,
                                       boolean listenableRegistries) {
        if (!isTarget(internalName)) {
            return bytes;
        }
        if (IDENTIFIER_EXCEPTION.equals(internalName) || THROWABLE_CLASSES.contains(internalName)) {
            final byte[] out = throwableExceptionClass(internalName, bytes);
            if (out != null) {
                record(internalName, 4);
                return out;
            }
            return bytes;
        }
        final ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, 0);
        final int changed;
        if (IDENTIFIER.equals(internalName)) {
            changed = rewriteIdentifier(cn);
        } else if (COMPONENT.equals(internalName)) {
            changed = rewriteComponentInterface(cn);
        } else if (MUTABLE.equals(internalName)) {
            changed = rewriteMutableComponent(cn);
        } else if (REGISTRY.equals(internalName)) {
            changed = rewriteRegistry(cn);
        } else if (MAPPED_REGISTRY.equals(internalName)) {
            changed = rewriteMappedRegistry(cn) + (listenableRegistries ? addRegistryEvents(cn) : 0);
        } else if (BUILTIN.equals(internalName)) {
            changed = rewriteBuiltinRegistries(cn);
        } else if (REGISTRIES.equals(internalName)) {
            changed = rewriteRegistries(cn);
        } else if (RESOURCE_KEY.equals(internalName)) {
            changed = rewriteResourceKey(cn);
        } else if (ITEM.equals(internalName)) {
            changed = rewriteItem(cn, stackComponents);
        } else if (ITEM_PROPERTIES.equals(internalName)) {
            changed = rewriteItemProperties(cn);
        } else if (ITEM_STACK.equals(internalName)) {
            changed = rewriteItemStack(cn, stackComponents);
        } else if (BLOCK.equals(internalName)) {
            changed = rewriteBlock(cn);
        } else if (BLOCK_ITEM.equals(internalName)) {
            changed = rewriteBlockItem(cn, stackComponents);
        } else if (SOUND_EVENT.equals(internalName)) {
            changed = rewriteSoundEvent(cn);
        } else if (TAG_KEY.equals(internalName)) {
            changed = rewriteTagKey(cn);
        } else if (FEATURE_FLAG_SET.equals(internalName)) {
            changed = rewriteFeatureFlagSet(cn);
        } else if (DATA_COMPONENT_TYPE.equals(internalName)) {
            changed = rewriteDataComponentType(cn);
        } else if (DATA_COMPONENT_SIMPLE.equals(internalName)) {
            changed = rewriteDataComponentSimple(cn);
        } else if (HOLDER.equals(internalName)) {
            changed = rewriteHolder(cn);
        } else if (HOLDER_DIRECT.equals(internalName)) {
            changed = rewriteHolderDirect(cn);
        } else if (HOLDER_REF.equals(internalName)) {
            changed = rewriteHolderReference(cn);
        } else if (COMMANDS.equals(internalName)) {
            changed = rewriteCommands(cn);
        } else if (ENTITY_ARGUMENT.equals(internalName)) {
            changed = rewriteEntityArgument(cn);
        } else if (DISPENSER_BLOCK.equals(internalName)) {
            changed = rewriteDispenserBlock(cn);
        } else if (ENV_ATTRIBUTE.equals(internalName)) {
            changed = rewriteEnvironmentAttribute(cn);
        } else if (ENV_ATTRIBUTE_BUILDER.equals(internalName)) {
            changed = rewriteEnvironmentAttributeBuilder(cn);
        } else if (COMMAND_SOURCE.equals(internalName)) {
            changed = rewriteCommandSource(cn);
        } else if (COMMON_LEVEL_ACCESSOR.equals(internalName)) {
            changed = rewriteCommonLevelAccessor(cn);
        } else if (ENTITY_TYPE.equals(internalName)) {
            changed = rewriteEntityType(cn);
        } else if (SYNCHED_ENTITY_DATA.equals(internalName)) {
            changed = rewriteSynchedEntityData(cn);
        } else if (LIVING_ENTITY.equals(internalName)) {
            changed = rewriteLivingEntityEquipment(cn);
        } else if (SERVER_LEVEL_ACCESSOR.equals(internalName)) {
            changed = toHelper(cn, "method_30771", "(Lnet/minecraft/class_1297;)V",
                    "levelAddFreshEntityWithPassengers", "V");
        } else if (MOB.equals(internalName)) {
            final int mobHelpers = toHelper(cn, "method_5942", "()Lnet/minecraft/class_1408;",
                    "mobGetNavigation", "net/minecraft/class_1408")
                    + toHelper(cn, "method_5943",
                    "(Lnet/minecraft/class_5425;Lnet/minecraft/class_1266;Lnet/minecraft/class_3730;Lnet/minecraft/class_1315;)Lnet/minecraft/class_1315;",
                    "mobFinalizeSpawn", "net/minecraft/class_1315")
                    + toHelper(cn, "method_5964",
                    "(Lnet/minecraft/class_5819;Lnet/minecraft/class_1266;)V",
                    "mobPopulateDefaultEquipmentSlots", "V")
                    + toHelper(cn, "method_5984",
                    "(Lnet/minecraft/class_5425;Lnet/minecraft/class_5819;Lnet/minecraft/class_1266;)V",
                    "mobPopulateDefaultEquipmentEnchantments", "V");
            changed = mobHelpers;
        } else if (PATH_NAVIGATION.equals(internalName)) {
            changed = toHelper(cn, "method_6340", "()V", "pathNavStop", "V");
        } else if (PERMISSION_PROVIDER_CHECK.equals(internalName)) {
            changed = rewritePermissionProviderCheck(cn);
        } else if (PERMISSION_SET.equals(internalName)) {
            changed = rewritePermissionSet(cn);
        } else if (PERMISSION_CHECK.equals(internalName)) {
            changed = rewritePermissionCheck(cn);
        } else if (PERMISSION_CHECK_ALWAYS.equals(internalName)) {
            changed = replaceConstantBoolean(cn, "method_75022",
                    "(Lnet/minecraft/class_12096;)Z", true);
        } else if (PERMISSION_CHECK_LEVEL.equals(internalName)) {
            changed = toHelper(cn, "method_75022", "(Lnet/minecraft/class_12096;)Z",
                    "permissionCheckCheck", "Z");
        } else if (MINECRAFT_SERVER.equals(internalName)) {
            changed = rewriteMinecraftServer(cn);
        } else if (PLAYER.equals(internalName)) {
            changed = rewritePlayer(cn);
        } else if (BLOCK_POS.equals(internalName)) {
            changed = rewriteBlockPos(cn);
        } else if (ENTITY.equals(internalName)) {
            changed = rewriteEntityIdentity(cn)
                    + toHelper(cn, "method_5814", "(DDD)V", "entitySetPos", "V")
                    + toHelper(cn, "method_24515", "()Lnet/minecraft/class_2338;",
                    "entityTrackedBlockPosition", "net/minecraft/class_2338");
        } else if (SERVER_PLAYER.equals(internalName)) {
            changed = rewriteServerPlayer(cn) + rewriteEntityIdentity(cn);
        } else if (CONNECTION.equals(internalName) || SERVER_COMMON_LISTENER.equals(internalName)) {
            changed = rewriteConnection(cn);
        } else if (CUSTOM_PAYLOAD.equals(internalName)) {
            changed = rewriteCustomPayload(cn);
        } else if (LEVEL.equals(internalName)) {
            changed = rewriteLevel(cn);
        } else if (SERVER_LEVEL.equals(internalName)) {
            changed = rewriteLevel(cn) + rewriteLevelServer(cn);
        } else if (PLAYER_LIST.equals(internalName)) {
            changed = rewritePlayerList(cn);
        } else if (CHUNK_POS.equals(internalName)) {
            changed = rewriteChunkPos(cn);
        } else if (DATA_STORAGE.equals(internalName)) {
            changed = rewriteDataStorage(cn);
        } else if (CHUNK_CACHE.equals(internalName)) {
            changed = rewriteChunkCache(cn);
        } else if (SAVED_DATA.equals(internalName)) {
            changed = rewriteSavedData(cn);
        } else if (RESPAWN_DATA.equals(internalName)) {
            changed = rewriteRespawnData(cn);
        } else if (CREATIVE_MODE_TABS.equals(internalName)) {
            changed = rewriteCreativeModeTabs(cn);
        } else if (LAYERED_REGISTRIES.equals(internalName)) {
            changed = rewriteLayeredRegistries(cn);
        } else if (WORLD_OPTIONS.equals(internalName)) {
            changed = rewriteWorldOptions(cn);
        } else if (LEGACY_RANDOM.equals(internalName)) {
            changed = rewriteLegacyRandomSource(cn);
        } else if (BIT_RANDOM.equals(internalName)) {
            changed = rewriteBitRandomSource(cn);
        } else {
            changed = 0;
        }
        if (changed == 0) {
            return bytes;
        }
        final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(writer);
        final byte[] out = writer.toByteArray();
        record(internalName, changed);
        return out;
    }

    private static void record(final String internalName, final int count) {
        rewrittenClasses++;
        rewrittenMethods += count;
        BY_CLASS.put(internalName, Integer.valueOf(BY_CLASS.getOrDefault(internalName, 0) + count));
        if (REWRITTEN.size() < 512) {
            REWRITTEN.add(internalName + " (+" + count + " methods)");
        }
    }

    // ------------------------------------------------------------------ class_151 Throwable 化

    /**
     * 真实 {@code IdentifierException extends RuntimeException}；生成器版本派生自 ShadowBase
     * 而不是 Throwable（模组 catch 它会导致 VerifyError / 无法捕获）。这里重建为真实异常类：
     * 构造器 {@code ()V}、{@code (String)V}、{@code (String, Throwable)V}。
     */
    private static byte[] throwableExceptionClass(final String internalName, final byte[] original) {
        // Preserve non-private constructor descriptors (mods may `new X(message)` / `new X(component)`);
        // body forwards to RuntimeException.  Instance fields/methods are not copied: catch handlers
        // only need a Throwable subtype; missing accessors fail explicitly if called.
        final java.util.Set<String> ctors = new java.util.LinkedHashSet<String>();
        try {
            final ClassNode orig = new ClassNode();
            new ClassReader(original).accept(orig, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG
                    | ClassReader.SKIP_FRAMES);
            for (MethodNode m : orig.methods) {
                if ("<init>".equals(m.name) && (m.access & Opcodes.ACC_PRIVATE) == 0
                        && !"(I)V".equals(m.desc) && !"(J)V".equals(m.desc)) {
                    ctors.add(m.desc);
                }
            }
        } catch (Throwable ignored) {
            // fall through to standard ctors
        }
        ctors.add("()V");
        ctors.add("(Ljava/lang/String;)V");
        ctors.add("(Ljava/lang/String;Ljava/lang/Throwable;)V");
        final ClassNode cn = new ClassNode();
        cn.version = Opcodes.V21;
        cn.access = Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER;
        cn.name = internalName;
        cn.superName = "java/lang/RuntimeException";
        for (String desc : ctors) {
            final MethodNode m = new MethodNode(Opcodes.ACC_PUBLIC, "<init>", desc, null, null);
            final InsnList list = new InsnList();
            list.add(new VarInsnNode(Opcodes.ALOAD, 0));
            final boolean strThrowable = "(Ljava/lang/String;Ljava/lang/Throwable;)V".equals(desc);
            final boolean strOnly = "(Ljava/lang/String;)V".equals(desc);
            if (strThrowable || strOnly) {
                list.add(new VarInsnNode(Opcodes.ALOAD, 1));
                if (strThrowable) {
                    list.add(new VarInsnNode(Opcodes.ALOAD, 2));
                }
                list.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/RuntimeException",
                        "<init>", desc, false));
            } else {
                list.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/RuntimeException",
                        "<init>", "()V", false));
            }
            list.add(new InsnNode(Opcodes.RETURN));
            m.instructions = list;
            m.maxStack = 4;
            m.maxLocals = 4;
            cn.methods.add(m);
        }
        final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(writer);
        return writer.toByteArray();
    }

    private static void addExceptionCtor(final ClassNode cn, final String desc,
                                         final String superDesc, final boolean hasArgs) {
        final MethodNode m = new MethodNode(Opcodes.ACC_PUBLIC, "<init>", desc, null, null);
        final InsnList list = new InsnList();
        list.add(new VarInsnNode(Opcodes.ALOAD, 0));
        if (hasArgs) {
            list.add(new VarInsnNode(Opcodes.ALOAD, 1));
            if (superDesc.contains("Throwable")) {
                list.add(new VarInsnNode(Opcodes.ALOAD, 2));
            }
        }
        list.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/RuntimeException",
                "<init>", superDesc, false));
        list.add(new InsnNode(Opcodes.RETURN));
        m.instructions = list;
        m.maxStack = 4;
        m.maxLocals = 4;
        cn.methods.add(m);
    }

    // ------------------------------------------------------------------ generic rewriting helpers

    private static MethodNode find(final ClassNode cn, final String name, final String desc) {
        for (MethodNode m : cn.methods) {
            if (m.name.equals(name) && m.desc.equals(desc)) {
                return m;
            }
        }
        return null;
    }

    /** retKind: "Z" boolean, "I" int, "S" String, "O" Object (no cast), or internal name to cast. */
    private static int toHelper(final ClassNode cn, final String name, final String desc,
                                final String helper, final String retKind) {
        final MethodNode m = find(cn, name, desc);
        if (m == null) {
            return 0;
        }
        final boolean isStatic = (m.access & Opcodes.ACC_STATIC) != 0;
        final Type[] args = Type.getArgumentTypes(m.desc);
        final String helperRet;
        final String cast;
        if ("V".equals(retKind)) {
            helperRet = "V";
            cast = null;
        } else if ("Z".equals(retKind)) {
            helperRet = "Z";
            cast = null;
        } else if ("I".equals(retKind)) {
            helperRet = "I";
            cast = null;
        } else if ("J".equals(retKind)) {
            helperRet = "J";
            cast = null;
        } else if ("F".equals(retKind)) {
            helperRet = "F";
            cast = null;
        } else if ("D".equals(retKind)) {
            helperRet = "D";
            cast = null;
        } else if ("S".equals(retKind)) {
            helperRet = "Ljava/lang/String;";
            cast = null;
        } else if ("O".equals(retKind)) {
            helperRet = "Ljava/lang/Object;";
            cast = null;
        } else {
            helperRet = "Ljava/lang/Object;";
            cast = retKind;
        }
        final StringBuilder helperDesc = new StringBuilder("(");
        if (!isStatic) {
            helperDesc.append("Ljava/lang/Object;");
        }
        final int close = m.desc.indexOf(')');
        // 参数归一化：影子类参数（net/minecraft/*）按 Object 传给 runtime；数组按 Object[] 传
        // （如 class_124[] -> Object[]；数组协变，校验器接受）；String/UnaryOperator/基本类型保持。
        final String argsDesc = m.desc.substring(1, close)
                .replaceAll("\\[Lnet/minecraft/[^;]+;", "[Ljava/lang/Object;")
                .replaceAll("Lnet/minecraft/[^;]+;", "Ljava/lang/Object;");
        helperDesc.append(argsDesc);
        helperDesc.append(')').append(helperRet);

        final InsnList list = new InsnList();
        int slot = 0;
        if (!isStatic) {
            list.add(new VarInsnNode(Opcodes.ALOAD, 0));
            slot = 1;
        }
        for (Type t : args) {
            list.add(new VarInsnNode(t.getOpcode(Opcodes.ILOAD), slot));
            slot += t.getSize();
        }
        list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RT, helper, helperDesc.toString(), false));
        if (cast != null) {
            list.add(new TypeInsnNode(Opcodes.CHECKCAST, cast));
        }
        final int retOp;
        if ("V".equals(retKind)) {
            retOp = Opcodes.RETURN;
        } else if ("Z".equals(retKind) || "I".equals(retKind)) {
            retOp = Opcodes.IRETURN;
        } else if ("J".equals(retKind)) {
            retOp = Opcodes.LRETURN;
        } else if ("F".equals(retKind)) {
            retOp = Opcodes.FRETURN;
        } else if ("D".equals(retKind)) {
            retOp = Opcodes.DRETURN;
        } else {
            retOp = Opcodes.ARETURN;
        }
        list.add(new InsnNode(retOp));
        install(m, list, slot);
        return 1;
    }

    private static void install(final MethodNode m, final InsnList list, final int locals) {
        m.instructions = list;
        m.tryCatchBlocks = new ArrayList<org.objectweb.asm.tree.TryCatchBlockNode>();
        m.localVariables = null;
        m.visibleLocalVariableAnnotations = null;
        m.invisibleLocalVariableAnnotations = null;
        m.maxStack = 16;
        m.maxLocals = Math.max(m.maxLocals, locals + 4);
    }

    /** 用于 getter 形态：{@code ldc Type; ldc field; invokestatic helper(Class,String)Object; checkcast; areturn}。 */
    private static int replaceWithClassFieldHelper(final ClassNode cn, final String name,
                                                   final String desc, final String field,
                                                   final String helper, final String castTo) {
        final MethodNode m = find(cn, name, desc);
        if (m == null) {
            return 0;
        }
        final InsnList list = new InsnList();
        list.add(new LdcInsnNode(Type.getObjectType(castTo)));
        list.add(new LdcInsnNode(field));
        list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RT, helper,
                "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/Object;", false));
        list.add(new TypeInsnNode(Opcodes.CHECKCAST, castTo));
        list.add(new InsnNode(Opcodes.ARETURN));
        install(m, list, 0);
        return 1;
    }

    // ------------------------------------------------------------------ Identifier (class_2960)

    private static int rewriteIdentifier(final ClassNode cn) {
        final String id = "L" + IDENTIFIER + ";";
        int n = 0;
        n += toHelper(cn, "method_60655", "(Ljava/lang/String;Ljava/lang/String;)" + id,
                "identifierFromNamespaceAndPath", IDENTIFIER);
        n += toHelper(cn, "method_60936", "(Ljava/lang/String;Ljava/lang/String;)" + id,
                "identifierCreateUntrusted", IDENTIFIER);
        n += toHelper(cn, "method_60656", "(Ljava/lang/String;)" + id,
                "identifierWithDefaultNamespace", IDENTIFIER);
        n += toHelper(cn, "method_12838", "(Ljava/lang/String;C)" + id,
                "identifierBySeparator", IDENTIFIER);
        n += toHelper(cn, "method_60654", "(Ljava/lang/String;)" + id,
                "identifierParse", IDENTIFIER);
        n += toHelper(cn, "method_60935", "(Ljava/lang/String;C)" + id,
                "identifierTryBySeparator", IDENTIFIER);
        n += toHelper(cn, "method_12829", "(Ljava/lang/String;)" + id,
                "identifierTryParse", IDENTIFIER);
        n += toHelper(cn, "method_43902", "(Ljava/lang/String;Ljava/lang/String;)" + id,
                "identifierTryBuild", IDENTIFIER);
        n += toHelper(cn, "method_29186", "(Ljava/lang/String;)Lcom/mojang/serialization/DataResult;",
                "identifierRead", "com/mojang/serialization/DataResult");
        n += toHelper(cn, "method_12831", "(C)Z", "isAllowedInIdentifier", "Z");
        n += toHelper(cn, "method_29185", "(C)Z", "validNamespaceChar", "Z");
        n += toHelper(cn, "method_29184", "(C)Z", "validPathChar", "Z");
        n += toHelper(cn, "method_20209", "(Ljava/lang/String;)Z", "isValidNamespace", "Z");
        n += toHelper(cn, "method_20208", "(Ljava/lang/String;)Z", "isValidPath", "Z");
        n += toHelper(cn, "method_45135", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
                "assertValidNamespace", "S");
        n += toHelper(cn, "method_45137", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
                "assertValidPath", "S");
        // 实例方法
        n += toHelper(cn, "toString", "()Ljava/lang/String;", "identifierToString", "S");
        n += toHelper(cn, "hashCode", "()I", "identifierHashCode", "I");
        n += toHelper(cn, "equals", "(Ljava/lang/Object;)Z", "identifierEquals", "Z");
        n += toHelper(cn, "method_12833", "(" + id + ")I", "identifierCompareTo", "I");
        n += toHelper(cn, "method_45136", "(Ljava/lang/String;)" + id,
                "identifierWithPath", IDENTIFIER);
        n += toHelper(cn, "method_45134", "(Ljava/util/function/UnaryOperator;)" + id,
                "identifierWithPathOperator", IDENTIFIER);
        n += toHelper(cn, "method_45138", "(Ljava/lang/String;)" + id,
                "identifierWithPrefix", IDENTIFIER);
        n += toHelper(cn, "method_48331", "(Ljava/lang/String;)" + id,
                "identifierWithSuffix", IDENTIFIER);
        n += toHelper(cn, "method_36181", "()Ljava/lang/String;", "identifierDebugFileName", "S");
        n += toHelper(cn, "method_42094", "()Ljava/lang/String;", "identifierLanguageKey", "S");
        n += toHelper(cn, "method_42093", "(Ljava/lang/String;)Ljava/lang/String;",
                "identifierLanguageKey", "S");
        n += toHelper(cn, "method_48747", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
                "identifierLanguageKey", "S");
        n += toHelper(cn, "method_43903", "()Ljava/lang/String;", "identifierShortLanguageKey", "S");
        n += toHelper(cn, "method_76041", "()Ljava/lang/String;", "identifierShortString", "S");
        return n;
    }

    // ------------------------------------------------------------------ Component (class_2561/class_5250)

    private static int rewriteComponentInterface(final ClassNode cn) {
        final String c700 = "L" + COMPONENT + ";";
        final String m5250 = "L" + MUTABLE + ";";
        int n = 0;
        n += toHelper(cn, "method_43470", "(Ljava/lang/String;)" + m5250, "newLiteral", MUTABLE);
        n += toHelper(cn, "method_43471", "(Ljava/lang/String;)" + m5250, "newTranslatable", MUTABLE);
        n += toHelper(cn, "method_43469", "(Ljava/lang/String;[Ljava/lang/Object;)" + m5250,
                "newTranslatable", MUTABLE);
        n += toHelper(cn, "method_54159", "(Ljava/lang/String;[Ljava/lang/Object;)" + m5250,
                "newTranslatable", MUTABLE);
        n += toHelper(cn, "method_48321", "(Ljava/lang/String;Ljava/lang/String;)" + m5250,
                "newTranslatableFallback", MUTABLE);
        n += toHelper(cn, "method_48322",
                "(Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)" + m5250,
                "newTranslatableFallback", MUTABLE);
        n += toHelper(cn, "method_43473", "()" + m5250, "newEmpty", MUTABLE);
        n += toHelper(cn, "method_30163", "(Ljava/lang/String;)" + c700, "newNullToEmpty", COMPONENT);
        n += toHelper(cn, "method_43472", "(Ljava/lang/String;)" + m5250, "newKeybind", MUTABLE);
        // default 实例方法
        n += toHelper(cn, "getString", "()Ljava/lang/String;", "componentString", "S");
        n += toHelper(cn, "method_10858", "(I)Ljava/lang/String;", "componentString", "S");
        n += toHelper(cn, "method_54160", "()Ljava/lang/String;", "componentTryCollapse", "S");
        n += toHelper(cn, "method_10855", "()Ljava/util/List;", "componentSiblings", "java/util/List");
        n += toHelper(cn, "method_10866", "()Lnet/minecraft/class_2583;", "componentGetStyle",
                "net/minecraft/class_2583");
        n += toHelper(cn, "method_27662", "()" + m5250, "componentPlainCopy", MUTABLE);
        n += toHelper(cn, "method_27661", "()" + m5250, "componentCopy", MUTABLE);
        return n;
    }

    private static int rewriteMutableComponent(final ClassNode cn) {
        final String m5250 = "L" + MUTABLE + ";";
        final String c700 = "L" + COMPONENT + ";";
        int n = 0;
        n += toHelper(cn, "method_27693", "(Ljava/lang/String;)" + m5250,
                "componentAppendString", MUTABLE);
        n += toHelper(cn, "method_10852", "(" + c700 + ")" + m5250, "componentAppend", MUTABLE);
        n += toHelper(cn, "method_10862", "(Lnet/minecraft/class_2583;)" + m5250,
                "componentSetStyle", MUTABLE);
        n += toHelper(cn, "method_27696", "(Lnet/minecraft/class_2583;)" + m5250,
                "componentWithStyle", MUTABLE);
        n += toHelper(cn, "method_27692", "(Lnet/minecraft/class_124;)" + m5250,
                "componentWithFormat", MUTABLE);
        n += toHelper(cn, "method_27695", "([Lnet/minecraft/class_124;)" + m5250,
                "componentWithFormats", MUTABLE);
        n += toHelper(cn, "method_27694", "(Ljava/util/function/UnaryOperator;)" + m5250,
                "componentWithStyleOperator", MUTABLE);
        n += toHelper(cn, "method_54663", "(I)" + m5250, "componentWithColor", MUTABLE);
        n += toHelper(cn, "method_75860", "()" + m5250, "componentWithoutShadow", MUTABLE);
        n += toHelper(cn, "method_10866", "()Lnet/minecraft/class_2583;", "componentGetStyle",
                "net/minecraft/class_2583");
        n += toHelper(cn, "method_10855", "()Ljava/util/List;", "componentSiblings", "java/util/List");
        n += toHelper(cn, "equals", "(Ljava/lang/Object;)Z", "componentEquals", "Z");
        n += toHelper(cn, "hashCode", "()I", "componentHash", "I");
        n += toHelper(cn, "toString", "()Ljava/lang/String;", "componentToString", "S");
        return n;
    }

    // ------------------------------------------------------------------ Registry (class_2378/class_7923/class_7924)

    private static int rewriteRegistry(final ClassNode cn) {
        final String reg = "L" + REGISTRY + ";";
        final String obj = "Ljava/lang/Object;";
        int n = 0;
        n += toHelper(cn, "method_10230", "(" + reg + "L" + IDENTIFIER + ";" + obj + ")" + obj,
                "registryRegister", "O");
        n += toHelper(cn, "method_10226", "(" + reg + "Ljava/lang/String;" + obj + ")" + obj,
                "registryRegister", "O");
        n += toHelper(cn, "method_39197",
                "(" + reg + "L" + RESOURCE_KEY + ";" + obj + ")" + obj,
                "registryRegister", "O");
        final String ref = HOLDER + "$class_6883";
        n += toHelper(cn, "method_47985", "(" + reg + "L" + IDENTIFIER + ";" + obj + ")L" + ref + ";",
                "registerForHolder", ref);
        n += toHelper(cn, "method_47984", "(" + reg + "L" + RESOURCE_KEY + ";" + obj + ")L" + ref + ";",
                "registerForHolder", ref);
        n += toHelper(cn, "method_17966", "(L" + IDENTIFIER + ";)Ljava/util/Optional;", "registryGetOptional", "java/util/Optional");
        n += toHelper(cn, "method_31189", "(L" + RESOURCE_KEY + ";)Ljava/util/Optional;", "registryGetOptional", "java/util/Optional");
        n += toHelper(cn, "method_31140", "(L" + RESOURCE_KEY + ";)" + obj, "registryGetValueOrThrow", "O");
        n += toHelper(cn, "method_10220", "()Ljava/util/stream/Stream;", "registryStream", "java/util/stream/Stream");
        return n;
    }

    // Only actual mapped registries are listenable. Do not change the Registry interface:
    // ListenableRegistry.get must still reject arbitrary third-party implementations.
    private static int addRegistryEvents(ClassNode cn) {
        cn.interfaces.add(RegistryEventBridge.LISTENABLE.replace('.', '/'));
        String event = RegistryEventBridge.EVENT.replace('.', '/');
        String desc = "()L" + event + ";";
        for (String name : List.of(RegistryEventBridge.ADD, RegistryEventBridge.REMAP)) {
            if (find(cn, name, desc) != null) throw new MixinException("Duplicate registry hook " + name);
            cn.methods.add(new MethodNode(Opcodes.ACC_PUBLIC, name, desc, null, null));
        }
        return toHelper(cn, RegistryEventBridge.ADD, desc, "registryAddEvent", event)
                + toHelper(cn, RegistryEventBridge.REMAP, desc, "registryRemapEvent", event);
    }

    /** FabricRegistryBuilder creates concrete MappedRegistry instances. Link their reads and writes
     * to the same identity table as Registry.register, including the writable root accessor. */
    private static int rewriteMappedRegistry(final ClassNode cn) {
        final String key = "L" + RESOURCE_KEY + ";", id = "L" + IDENTIFIER + ";";
        final String obj = "Ljava/lang/Object;", ref = HOLDER + "$class_6883";
        final String opt = "Ljava/util/Optional;";
        int n = toHelper(cn, "method_10272", "(" + key + obj + "Lnet/minecraft/class_9248;)L" + ref + ";", "mappedRegister", ref);
        n += toHelper(cn, "method_46769", "()Lnet/minecraft/class_7871;", "registrationLookup", "net/minecraft/class_7871");
        n += toHelper(cn, "method_10250", "(" + id + ")Z", "registryContainsKey", "Z");
        n += toHelper(cn, "method_35842", "(" + key + ")Z", "registryContainsKey", "Z");
        n += toHelper(cn, "method_63535", "(" + id + ")" + obj, "registryGetValue", "O");
        n += toHelper(cn, "method_29107", "(" + key + ")" + obj, "registryGetValue", "O");
        n += toHelper(cn, "method_10223", "(" + id + ")" + opt, "registryGetHolder", "java/util/Optional");
        n += toHelper(cn, "method_46746", "(" + key + ")" + opt, "registryGetHolder", "java/util/Optional");
        n += toHelper(cn, "method_57058", "(" + key + ")" + opt, "registryInfo", "java/util/Optional");
        n += toHelper(cn, "method_10221", "(" + obj + ")" + id, "registryGetKey", IDENTIFIER);
        n += toHelper(cn, "method_10206", "(" + obj + ")I", "registryGetId", "I");
        n += toHelper(cn, "method_10200", "(I)" + obj, "registryByNumber", "O");
        n += toHelper(cn, "method_40265", "(I)" + opt, "registryHolderByNumber", "java/util/Optional");
        n += toHelper(cn, "method_29113", "(" + obj + ")" + opt, "registryGetResourceKey", "java/util/Optional");
        n += toHelper(cn, "method_47983", "(" + obj + ")L" + HOLDER + ";", "registryWrap", HOLDER);
        n += toHelper(cn, "method_10235", "()Ljava/util/Set;", "registryKeySet", "java/util/Set");
        n += toHelper(cn, "method_29722", "()Ljava/util/Set;", "registryEntrySet", "java/util/Set");
        n += toHelper(cn, "method_42021", "()Ljava/util/Set;", "registryRegistryKeySet", "java/util/Set");
        n += toHelper(cn, "method_42017", "()Ljava/util/stream/Stream;", "registryElements", "java/util/stream/Stream");
        n += toHelper(cn, "method_10204", "()I", "registrySize", "I");
        n += toHelper(cn, "method_35863", "()Z", "registryEmpty", "Z");
        n += toHelper(cn, "iterator", "()Ljava/util/Iterator;", "registryIterator", "java/util/Iterator");
        // 第 99 轮：validateWrite()/validateWrite(ResourceKey) 在真实 MappedRegistry 中只做
        // frozen 检查；shadow 注册表不维护 frozen 状态，且 Fabric RemappableRegistry.addAlias
        // 等接口方法会调用它（未 curated 的 dispatch 会抛 UnsupportedOperationException）。
        n += toHelper(cn, "method_45939", "()V", "registryValidateWrite", "V");
        n += toHelper(cn, "method_40274", "(L" + RESOURCE_KEY + ";)V", "registryValidateWrite", "V");
        return n;
    }

    /**
     * 第 100 轮：MinecraftServer 门面。宿主没有真实服务器实例，但模组生命周期/命令源会拿
     * {@code source.getServer()} 或 SERVER_STARTING 的 server 参数并调用真实方法：
     * <ul>
     *   <li>{@code method_27050(LevelResource) -> Path}（getWorldPath）：按宿主世界目录
     *       {@code world/<resource directory>} 返回真实可写路径，使 ComputerCraft 的
     *       {@code ServerContext} 能创建存储目录/ID 分配器；</li>
     * </ul>
     * 其它方法保持生成器原行为（不可派发时明确抛 UnsupportedOperationException，不伪造）。
     */
    private static int rewriteMinecraftServer(final ClassNode cn) {
        int n = 0;
        n += toHelper(cn, "method_27050",
                "(Lnet/minecraft/class_5218;)Ljava/nio/file/Path;", "serverWorldPath",
                "java/nio/file/Path");
        // 第 100 轮：registryAccess() -> RegistryAccess.Frozen（class_5455$class_6890 接口）。
        // shadow 生成器把接口返回类型视作 external non-concrete，C++ dispatch 无法承载；
        // 这里返回真实动态代理（空 lookup 语义），让 ComputerCraft 的 GenericSources 等方法
        // 在 ServerContext 构造期拿到非空 registry access；实际查表调用会得到空结果/明确失败。
        n += toHelper(cn, "method_30611", "()Lnet/minecraft/class_5455$class_6890;",
                "serverRegistryAccess", "net/minecraft/class_5455$class_6890");
        // 第 100 轮：isSingleplayerOwner(NameAndId) —— 本宿主是 dedicated-style 服务端
        // （无 integrated server 单人主机身份），返回 false；权限仍由 OP/PermissionSet 判定。
        n += toHelper(cn, "method_19466", "(Lnet/minecraft/class_11560;)Z",
                "serverIsSingleplayerOwner", "Z");
        // 第 103 轮：世界/玩家列表真实视图（ServerLevel 壳、三维度、在线玩家连接壳）。
        n += toHelper(cn, "method_3847", "(Lnet/minecraft/class_5321;)Lnet/minecraft/class_3218;",
                "serverGetLevel", "net/minecraft/class_3218");
        n += toHelper(cn, "method_3738", "()Ljava/lang/Iterable;",
                "serverGetAllLevels", "java/lang/Iterable");
        n += toHelper(cn, "method_30002", "()Lnet/minecraft/class_3218;",
                "serverOverworld", "net/minecraft/class_3218");
        n += toHelper(cn, "method_3760", "()Lnet/minecraft/class_3324;",
                "serverGetPlayerList", "net/minecraft/class_3324");
        // 第 106 轮：WorldData / Scoreboard 真实状态视图。
        n += toHelper(cn, "method_27728", "()Lnet/minecraft/class_5219;",
                "serverWorldData", "net/minecraft/class_5219");
        n += toHelper(cn, "method_3845", "()Lnet/minecraft/class_2995;",
                "serverGetScoreboard", "net/minecraft/class_2995");
        // 第 106 轮：MinecraftServer.registries() → LayeredRegistryAccess 壳。
        n += toHelper(cn, "method_46221", "()Lnet/minecraft/class_7780;",
                "serverRegistries", "net/minecraft/class_7780");
        return n;
    }

    /**
     * 第 100 轮：Player.nameAndId() —— 真实玩家壳（class_3222）返回 (uuid, name) 的
     * NameAndId 对象，供 ComputerCraft UserLevel.isOwner / 权限判定等真实调用链使用。
     */
    private static int rewritePlayer(final ClassNode cn) {
        int n = 0;
        n += toHelper(cn, "method_72498", "()Lnet/minecraft/class_11560;",
                "playerNameAndId", "net/minecraft/class_11560");
        n += toHelper(cn, "method_7334", "()Lcom/mojang/authlib/GameProfile;",
                "playerGameProfile", "com/mojang/authlib/GameProfile");
        n += toHelper(cn, "method_75004", "()Lnet/minecraft/class_12096;",
                "playerPermissions", "net/minecraft/class_12096");
        n += rewriteEntityIdentity(cn);
        return n;
    }

    /**
     * 第 101 轮：实体/玩家身份真实语义（名字/UUID/GameProfile）。绑定 Bukkit 玩家壳返回真实
     * 玩家名/UUID；未绑定实体的 name 返回 null/Unknown，UUID 返回全零（不冒用他人身份）。
     */
    private static int rewriteEntityIdentity(final ClassNode cn) {
        int n = 0;
        n += toHelper(cn, "method_5477", "()Lnet/minecraft/class_2561;",
                "entityNameComponent", "net/minecraft/class_2561");
        n += toHelper(cn, "method_5476", "()Lnet/minecraft/class_2561;",
                "entityNameComponent", "net/minecraft/class_2561");
        n += toHelper(cn, "method_5820", "()Ljava/lang/String;", "entityNameString", "S");
        n += toHelper(cn, "method_74861", "()Ljava/lang/String;", "entityNameString", "S");
        n += toHelper(cn, "method_5845", "()Ljava/lang/String;", "entityUuidString", "S");
        n += toHelper(cn, "method_5667", "()Ljava/util/UUID;", "entityUuid", "java/util/UUID");
        n += toHelper(cn, "toString", "()Ljava/lang/String;", "entityToString", "S");
        // 第 103 轮：实体真实位置/维度（绑定 Bukkit 玩家时取真实坐标/世界）。
        n += toHelper(cn, "method_24515", "()Lnet/minecraft/class_2338;",
                "entityBlockPosition", "net/minecraft/class_2338");
        n += toHelper(cn, "method_31476", "()Lnet/minecraft/class_1923;",
                "entityChunkPosition", "net/minecraft/class_1923");
        n += toHelper(cn, "method_73183", "()Lnet/minecraft/class_1937;",
                "entityLevel", "net/minecraft/class_1937");
        return n;
    }

    /** 第 101 轮：ServerPlayer.sendSystemMessage(Component[, boolean]) 真实发回玩家聊天。 */
    private static int rewriteServerPlayer(final ClassNode cn) {
        int n = 0;
        n += toVoidHelper(cn, "method_64398", "(Lnet/minecraft/class_2561;)V",
                "playerSendSystemMessage");
        n += toVoidHelper(cn, "method_43502", "(Lnet/minecraft/class_2561;Z)V",
                "playerSendSystemMessage");
        n += toHelper(cn, "method_75004", "()Lnet/minecraft/class_12096;",
                "playerPermissions", "net/minecraft/class_12096");
        // 第 103 轮：ServerPlayer.level()（method_51469）→ 真实维度 ServerLevel 壳。
        n += toHelper(cn, "method_51469", "()Lnet/minecraft/class_3218;",
                "serverPlayerLevel", "net/minecraft/class_3218");
        return n;
    }

    /**
     * 第 103 轮：Level / ServerLevel 世界状态语义：
     * dimension()（method_27983）读 field_25176；getServer()（method_8503）读 field_13959。
     */
    private static int rewriteLevel(final ClassNode cn) {
        int n = 0;
        n += toHelper(cn, "method_27983", "()Lnet/minecraft/class_5321;",
                "levelDimensionKey", "net/minecraft/class_5321");
        n += toHelper(cn, "method_8503", "()Lnet/minecraft/server/MinecraftServer;",
                "levelServer", "net/minecraft/server/MinecraftServer");
        n += toHelper(cn, "method_30349", "()Lnet/minecraft/class_5455;",
                "levelRegistryAccess", "net/minecraft/class_5455");
        n += toHelper(cn, "method_8401", "()Lnet/minecraft/class_5217;",
                "serverLevelData", "net/minecraft/class_5217");
        n += toHelper(cn, "method_8409", "()Lnet/minecraft/class_5819;",
                "serverLevelRandom", "net/minecraft/class_5819");
        return n;
    }

    private static int rewriteLevelServer(final ClassNode cn) {
        int n = 0;
        n += toHelper(cn, "method_8503", "()Lnet/minecraft/server/MinecraftServer;",
                "levelServer", "net/minecraft/server/MinecraftServer");
        // 第 104 轮：世界数据存储与区块源（真实空存储/无已加载区块语义）。
        n += toHelper(cn, "method_17983", "()Lnet/minecraft/class_26;",
                "serverLevelDataStorage", "net/minecraft/class_26");
        n += toHelper(cn, "method_14178", "()Lnet/minecraft/class_3215;",
                "serverLevelChunkSource", "net/minecraft/class_3215");
        n += toHelper(cn, "method_8401", "()Lnet/minecraft/class_5217;",
                "serverLevelData", "net/minecraft/class_5217");
        // 第 107 轮：ServerLevel.getLevel() 返回自身（streams 噪声引擎等通过 LevelReader.getLevel 取关卡）。
        n += toHelper(cn, "method_8410", "()Lnet/minecraft/class_3218;",
                "serverLevelSelf", "net/minecraft/class_3218");
        // 第 109 轮：ServerLevel.getSeed() 真实世界种子（与 WorldOptions.seed 同源）。
        n += toHelper(cn, "method_8412", "()J", "serverLevelSeed", "J");
        // 第 110 轮：ServerLevel.getRandom() 真实 RandomSource（java.util.Random 代理）。
        n += toHelper(cn, "method_8409", "()Lnet/minecraft/class_5819;",
                "serverLevelRandom", "net/minecraft/class_5819");
        // 第 111 轮：ServerLevel.getCurrentDifficultyAt(BlockPos) → 真实 DifficultyInstance。
        n += toHelper(cn, "method_8404", "(Lnet/minecraft/class_2338;)Lnet/minecraft/class_1266;",
                "levelCurrentDifficultyAt", "net/minecraft/class_1266");
        return n;
    }

    /** 第 104 轮：DimensionDataStorage（computeIfAbsent/get/set）真实工厂创建与缓存。 */
    private static int rewriteDataStorage(final ClassNode cn) {
        int n = 0;
        n += toHelper(cn, "method_17924",
                "(Lnet/minecraft/class_10741;)Lnet/minecraft/class_18;",
                "dataStorageComputeIfAbsent", "net/minecraft/class_18");
        n += toHelper(cn, "method_20786",
                "(Lnet/minecraft/class_10741;)Lnet/minecraft/class_18;",
                "dataStorageGet", "net/minecraft/class_18");
        n += toVoidHelper(cn, "method_123",
                "(Lnet/minecraft/class_10741;Lnet/minecraft/class_18;)V", "dataStorageSet");
        return n;
    }

    /** 第 104 轮：ServerChunkCache.getChunkNow(x,z) → null（Java 侧无已加载区块）。 */
    private static int rewriteChunkCache(final ClassNode cn) {
        return toHelper(cn, "method_21730", "(II)Lnet/minecraft/class_2818;",
                "serverChunkNow", "net/minecraft/class_2818");
    }

    /** 第 104 轮：SavedData.isDirty/setDirty（field_72 内存脏标记；未实现磁盘持久化）。 */
    private static int rewriteSavedData(final ClassNode cn) {
        int n = 0;
        n += toHelper(cn, "method_79", "()Z", "savedDataIsDirty", "Z");
        n += toVoidHelper(cn, "method_80", "()V", "savedDataSetDirty");
        n += toVoidHelper(cn, "method_78", "(Z)V", "savedDataSetDirtyFlag");
        return n;
    }

    /** 第 106 轮：LayeredRegistryAccess.compositeAccess() → 真实 RegistryAccess。 */
    private static int rewriteLayeredRegistries(final ClassNode cn) {
        int n = 0;
        n += toHelper(cn, "method_45926", "()Lnet/minecraft/class_5455$class_6890;",
                "layeredRegistryComposite", "net/minecraft/class_5455$class_6890");
        return n;
    }

    /** 第 106 轮：WorldOptions.seed()（method_28028）→ 真实世界种子字段。 */
    // ---- 第 133 轮：随机源真实语义（LegacyRandomSource 48-bit LCG + BitRandomSource 默认派生） ----
    private static int rewriteLegacyRandomSource(final ClassNode cn) {
        int n = 0;
        // 真实 LegacyRandomSource(long)：this.seed = new AtomicLong(); setSeed(seed)；
        // 生成构造器只 super(16) 丢 seed → 改走 runtime 状态初始化（真实 LCG 种子变换）。
        n += replaceCtor(cn, "(J)V", "legacyRandomSourceInit", 1);
        n += toVoidHelper(cn, "method_43052", "(J)V", "legacyRandomSourceSetSeed");
        // next(int bits)：真实 `seed = (seed*MULT+INC)&MASK; return seed >> (48-bits)`。
        n += toHelper(cn, "method_43156", "(I)I", "legacyRandomSourceNext", "I");
        n += toHelper(cn, "method_43059", "()D", "legacyRandomSourceNextGaussian", "D");
        return n;
    }

    private static int rewriteBitRandomSource(final ClassNode cn) {
        int n = 0;
        // BitRandomSource 默认方法：真实公式逐条委托 runtime（内部调 receiver.next(bits)）。
        n += toHelper(cn, "method_43048", "(I)I", "bitRandomNextIntBound", "I");
        n += toHelper(cn, "method_43054", "()I", "bitRandomNextInt", "I");
        n += toHelper(cn, "method_43055", "()J", "bitRandomNextLong", "J");
        n += toHelper(cn, "method_43056", "()Z", "bitRandomNextBoolean", "Z");
        n += toHelper(cn, "method_43057", "()F", "bitRandomNextFloat", "F");
        n += toHelper(cn, "method_43058", "()D", "bitRandomNextDouble", "D");
        return n;
    }

    private static int rewriteWorldOptions(final ClassNode cn) {
        int n = 0;
        n += toHelper(cn, "method_28028", "()J", "worldOptionsSeed", "J");
        return n;
    }

    /** 第 106 轮：CreativeModeTabs.tryRebuildTabContents 无操作（Java 创造标签页未建模）。 */
    private static int rewriteCreativeModeTabs(final ClassNode cn) {
        return toHelper(cn, "method_47330",
                "(Lnet/minecraft/class_7699;ZLnet/minecraft/class_7225$class_7874;)Z",
                "creativeTabsTryRebuild", "Z");
    }

    /** 第 105 轮：RespawnData 访问器（pos/dimension/globalPos/yaw/pitch）。 */
    private static int rewriteRespawnData(final ClassNode cn) {
        int n = 0;
        n += toHelper(cn, "method_74897", "()Lnet/minecraft/class_2338;",
                "respawnDataPos", "net/minecraft/class_2338");
        n += toHelper(cn, "method_74894", "()Lnet/minecraft/class_5321;",
                "respawnDataDimension", "net/minecraft/class_5321");
        n += toHelper(cn, "comp_4915", "()Lnet/minecraft/class_4208;",
                "respawnDataGlobalPos", "net/minecraft/class_4208");
        n += toHelper(cn, "comp_4917", "()F", "respawnDataYaw", "F");
        n += toHelper(cn, "comp_4916", "()F", "respawnDataPitch", "F");
        return n;
    }

    /** 第 103 轮：PlayerList.getPlayers()（method_14571）→ 当前在线真实玩家连接壳列表。 */
    private static int rewritePlayerList(final ClassNode cn) {
        return toHelper(cn, "method_14571", "()Ljava/util/List;",
                "playerListPlayers", "java/util/List");
    }

    /** 第 103 轮：ChunkPos 真实坐标数学（asLong/toLong/getX/getZ/min/max block）。 */
    private static int rewriteChunkPos(final ClassNode cn) {
        int n = 0;
        n += toHelper(cn, "method_8331", "(II)J", "chunkPosAsLong", "J");
        n += toHelper(cn, "method_8324", "()J", "chunkPosToLong", "J");
        n += toHelper(cn, "method_8325", "(J)I", "chunkPosX", "I");
        n += toHelper(cn, "method_8332", "(J)I", "chunkPosZ", "I");
        n += toHelper(cn, "method_8326", "()I", "chunkPosMinBlockX", "I");
        n += toHelper(cn, "method_8328", "()I", "chunkPosMinBlockZ", "I");
        n += toHelper(cn, "method_8327", "()I", "chunkPosMaxBlockX", "I");
        n += toHelper(cn, "method_8329", "()I", "chunkPosMaxBlockZ", "I");
        return n;
    }

    /**
     * 第 102 轮：CustomPacketPayload.codec(StreamEncoder, StreamDecoder) 真实语义：
     * 返回保存 encoder/decoder 的 PacketCodec 代理（供 Fabric payload 出站编码使用）。
     */
    private static int rewriteCustomPayload(final ClassNode cn) {
        return toHelper(cn, "method_56484",
                "(Lnet/minecraft/class_9143;Lnet/minecraft/class_9141;)Lnet/minecraft/class_9139;",
                "customPayloadCodec", "net/minecraft/class_9139");
    }

    /** 第 101 轮：ServerGamePacketListenerImpl.getPlayer() → field_14140（真实玩家壳）。 */
    private static int rewriteConnection(final ClassNode cn) {
        int n = 0;
        n += toHelper(cn, "method_32311", "()Lnet/minecraft/class_3222;",
                "connectionHandlerPlayer", "net/minecraft/class_3222");
        n += toVoidHelper(cn, "method_14364", "(Lnet/minecraft/class_2596;)V",
                "connectionSendPacket");
        return n;
    }

    /**
     * 第 100 轮：BlockPos.containing(Position) —— 真实取 Position 的 x/y/z 后 floor 得到整数
     * BlockPos；shadow 的 Position 是接口（不能作为 C++ dispatch 参数），改为 Java 语义。
     */
    private static int rewriteBlockPos(final ClassNode cn) {
        return toHelper(cn, "method_49638", "(Lnet/minecraft/class_2374;)Lnet/minecraft/class_2338;",
                "blockPosContaining", "net/minecraft/class_2338")
                + toHelper(cn, "method_10069", "(III)Lnet/minecraft/class_2338;",
                "blockPosOffset", "net/minecraft/class_2338");
    }

    private static int rewriteBuiltinRegistries(final ClassNode cn) {
        int n = toHelper(cn, "method_62715", "(Lnet/minecraft/class_2378;)Lnet/minecraft/class_7871;",
                "registrationLookup", "net/minecraft/class_7871");
        for (MethodNode m : new ArrayList<MethodNode>(cn.methods)) {
            if (!m.name.startsWith("getField_") || (m.access & Opcodes.ACC_STATIC) == 0
                    || !m.desc.startsWith("()L")) {
                continue;
            }
            final String ret = Type.getReturnType(m.desc).getInternalName();
            if (!"net/minecraft/class_2378".equals(ret) && !"net/minecraft/class_7922".equals(ret)) {
                continue;
            }
            final String field = "field_" + m.name.substring("getField_".length());
            n += replaceWithClassFieldHelper(cn, m.name, m.desc, field, "builtinRegistry", ret);
        }
        return n;
    }

    private static int rewriteRegistries(final ClassNode cn) {
        final String key = "L" + RESOURCE_KEY + ";";
        int n = 0;
        for (MethodNode m : new ArrayList<MethodNode>(cn.methods)) {
            if (!m.name.startsWith("getField_") || (m.access & Opcodes.ACC_STATIC) == 0
                    || !m.desc.startsWith("()L")) {
                continue;
            }
            final String ret = Type.getReturnType(m.desc).getInternalName();
            final String field = "field_" + m.name.substring("getField_".length());
            if (RESOURCE_KEY.equals(ret)) {
                n += replaceWithClassFieldHelper(cn, m.name, m.desc, field, "registriesKey",
                        RESOURCE_KEY);
            } else if (IDENTIFIER.equals(ret) && "field_47497".equals(field)) {
                final MethodNode mn = find(cn, m.name, m.desc);
                if (mn != null) {
                    final InsnList list = new InsnList();
                    list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RT, "rootRegistryName",
                            "()Ljava/lang/Object;", false));
                    list.add(new TypeInsnNode(Opcodes.CHECKCAST, IDENTIFIER));
                    list.add(new InsnNode(Opcodes.ARETURN));
                    install(mn, list, 0);
                    n++;
                }
            }
        }
        return n;
    }

    // ------------------------------------------------------------------ ResourceKey (class_5321)

    private static int rewriteResourceKey(final ClassNode cn) {
        final String key = "L" + RESOURCE_KEY + ";";
        final String id = "L" + IDENTIFIER + ";";
        int n = 0;
        n += toHelper(cn, "method_29179", "(" + key + id + ")" + key,
                "resourceKeyCreateFromRegistry", RESOURCE_KEY);
        n += toHelper(cn, "method_29181", "(" + id + id + ")" + key,
                "resourceKeyCreateFromIdentifiers", RESOURCE_KEY);
        n += toHelper(cn, "method_29180", "(" + id + ")" + key,
                "resourceKeyCreateRegistryKey", RESOURCE_KEY);
        n += toHelper(cn, "method_29177", "()" + id, "resourceKeyIdentifier", IDENTIFIER);
        n += toHelper(cn, "method_41185", "()" + id, "resourceKeyRegistry", IDENTIFIER);
        n += toHelper(cn, "method_58273", "()" + key, "resourceKeyRegistryKey", RESOURCE_KEY);
        n += toHelper(cn, "method_31163", "(" + key + ")Z", "resourceKeyIsFor", "Z");
        n += toHelper(cn, "method_39752", "(" + key + ")Ljava/util/Optional;", "resourceKeyCast",
                "java/util/Optional");
        n += toHelper(cn, "toString", "()Ljava/lang/String;", "resourceKeyToString", "S");
        return n;
    }

    // ================================================================== 真实内容/命令语义（round2）

    /** 计算 helper 的 JVM 描述符：影子类型实参统一按 Object 传递（与 toHelper 相同规则）。 */
    private static String helperDesc(final String desc, final boolean isStatic,
                                     final String helperRet) {
        final StringBuilder helperDesc = new StringBuilder("(");
        if (!isStatic) {
            helperDesc.append("Ljava/lang/Object;");
        }
        final int close = desc.indexOf(')');
        helperDesc.append(desc.substring(1, close)
                .replaceAll("Lnet/minecraft/[^;]+;", "Ljava/lang/Object;"));
        helperDesc.append(')').append(helperRet);
        return helperDesc.toString();
    }

    /** 返回 void 的静态 helper 改写（实例方法：receiver 作第一个 Object 实参）。 */
    private static int toVoidHelper(final ClassNode cn, final String name, final String desc,
                                    final String helper) {
        final MethodNode m = find(cn, name, desc);
        if (m == null) {
            return 0;
        }
        final boolean isStatic = (m.access & Opcodes.ACC_STATIC) != 0;
        final Type[] args = Type.getArgumentTypes(m.desc);
        final InsnList list = new InsnList();
        int slot = 0;
        if (!isStatic) {
            list.add(new VarInsnNode(Opcodes.ALOAD, 0));
            slot = 1;
        }
        for (Type t : args) {
            list.add(new VarInsnNode(t.getOpcode(Opcodes.ILOAD), slot));
            slot += t.getSize();
        }
        list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RT, helper,
                helperDesc(m.desc, isStatic, "V"), false));
        list.add(new InsnNode(Opcodes.RETURN));
        install(m, list, slot);
        return 1;
    }

    /** 常量布尔方法改写（AlwaysPass 等真实恒真/恒假语义）。 */
    private static int replaceConstantBoolean(final ClassNode cn, final String name,
                                              final String desc, final boolean value) {
        final MethodNode m = find(cn, name, desc);
        if (m == null) {
            return 0;
        }
        final InsnList list = new InsnList();
        list.add(new InsnNode(value ? Opcodes.ICONST_1 : Opcodes.ICONST_0));
        list.add(new InsnNode(Opcodes.IRETURN));
        install(m, list, 1);
        return 1;
    }

    /** 从生成的无参构造器里提取影子对象字节数（this(160) 之类的常量）。 */
    private static int shadowSize(final ClassNode cn) {
        for (MethodNode m : cn.methods) {
            if (!"<init>".equals(m.name) || !"()V".equals(m.desc)) {
                continue;
            }
            for (org.objectweb.asm.tree.AbstractInsnNode insn = m.instructions.getFirst();
                 insn != null; insn = insn.getNext()) {
                if (insn instanceof org.objectweb.asm.tree.IntInsnNode) {
                    return ((org.objectweb.asm.tree.IntInsnNode) insn).operand;
                }
                if (insn instanceof LdcInsnNode && ((LdcInsnNode) insn).cst instanceof Integer) {
                    return ((Integer) ((LdcInsnNode) insn).cst).intValue();
                }
                if (insn instanceof InsnNode) {
                    final int op = insn.getOpcode();
                    if (op >= Opcodes.ICONST_0 && op <= Opcodes.ICONST_5) {
                        return op - Opcodes.ICONST_0;
                    }
                }
            }
        }
        return 64;
    }

    /**
     * 构造器真实语义桥：把 {@code <init>(args)} 改写为
     * {@code this(shadowSize); invokestatic RT.<helper>(this, args...); return}。
     * 生成类自身的 {@code (int)} 构造器仍负责 ShadowBase 分配/引用槽登记。
     */
    private static int replaceCtor(final ClassNode cn, final String desc, final String helper,
                                   final int helperArgs) {
        final MethodNode m = find(cn, "<init>", desc);
        if (m == null) {
            return 0;
        }
        final Type[] args = Type.getArgumentTypes(desc);
        if (args.length != helperArgs) {
            return 0;
        }
        final InsnList list = new InsnList();
        list.add(new VarInsnNode(Opcodes.ALOAD, 0));
        list.add(new org.objectweb.asm.tree.IntInsnNode(Opcodes.SIPUSH, shadowSize(cn)));
        list.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, cn.name, "<init>", "(I)V", false));
        list.add(new VarInsnNode(Opcodes.ALOAD, 0));
        int slot = 1;
        for (Type t : args) {
            list.add(new VarInsnNode(t.getOpcode(Opcodes.ILOAD), slot));
            slot += t.getSize();
        }
        // ItemStack's one- and two-argument constructors delegate to the same
        // (stack, ItemLike|Holder, count, patch) bridge. Void denotes EMPTY.
        if ("itemStackInit".equals(helper)) {
            if (args.length == 1) list.add(new InsnNode(desc.equals("(Ljava/lang/Void;)V")
                    ? Opcodes.ICONST_0 : Opcodes.ICONST_1));
            if (args.length < 3) list.add(new InsnNode(Opcodes.ACONST_NULL));
            list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RT, helper,
                    "(Ljava/lang/Object;Ljava/lang/Object;ILjava/lang/Object;)V", false));
        } else {
            list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RT, helper, helperDesc(desc, false, "V"), false));
        }
        list.add(new InsnNode(Opcodes.RETURN));
        install(m, list, slot);
        return 1;
    }

    private static int rewriteItem(final ClassNode cn, boolean stackComponents) {
        final String item = "L" + ITEM + ";";
        final String stack = "L" + ITEM_STACK + ";";
        int n = 0;
        n += toHelper(cn, "method_8389", "()" + item, "itemAsItem", ITEM);
        // 第 140 轮：真实 Item.byBlock(Block)（静态；无 BlockItem → AIR）。
        n += toHelper(cn, "method_7867", "(Lnet/minecraft/class_2248;)" + item,
                "itemByBlock", ITEM);
        if (!stackComponents) {
            n += toHelper(cn, "method_7854", "()" + stack, "itemDefaultInstance", ITEM_STACK);
            n += toHelper(cn, "method_7882", "()I", "itemDefaultMaxStackSize", "I");
        }
        n += toHelper(cn, "method_40131", "()Lnet/minecraft/class_6880$class_6883;",
                "itemBuiltInHolder", "net/minecraft/class_6880$class_6883");
        n += toHelper(cn, "method_7876", "()Ljava/lang/String;", "itemDescriptionId", "S");
        n += toHelper(cn, "toString", "()Ljava/lang/String;", "itemToString", "S");
        n += toHelper(cn, "method_7858", "()" + stack, "itemCraftingRemainder", ITEM_STACK);
        n += toHelper(cn, "method_45322", "()Lnet/minecraft/class_7699;", "featureFlagEmptyOf",
                "net/minecraft/class_7699");
        return n;
    }

    private static int rewriteItemProperties(final ClassNode cn) {
        int n = 0;
        n += toHelper(cn, "method_63689", "()Ljava/lang/String;", "itemPropertiesDescriptionId", "S");
        n += toHelper(cn, "method_63691", "()Lnet/minecraft/class_2960;", "itemPropertiesModel",
                IDENTIFIER);
        return n;
    }

    private static int rewriteItemStack(final ClassNode cn, boolean stackComponents) {
        // New trees keep the component patch and count on the stack itself. Only
        // older trees need the out-of-line runtime storage and synthetic ctors.
        int n = stackComponents ? 0 : rewriteLegacyStack(cn);
        n += toHelper(cn, "method_31573", "(Lnet/minecraft/class_6862;)Z", "itemStackIsTag", "Z");
        n += toHelper(cn, "method_7964", "()Lnet/minecraft/class_2561;", "itemStackHoverName", COMPONENT);
        n += toHelper(cn, "method_7954", "()Lnet/minecraft/class_2561;", "itemStackHoverName", COMPONENT);
        n += toHelper(cn, "method_63693", "()Lnet/minecraft/class_2561;", "itemStackHoverName", COMPONENT);
        n += toHelper(cn, "toString", "()Ljava/lang/String;", "itemStackToString", "S");
        n += toHelper(cn, "method_40133", "()Ljava/util/stream/Stream;", "itemStackTags", "java/util/stream/Stream");
        return n;
    }

    private static int rewriteLegacyStack(final ClassNode cn) {
        final String item = "L" + ITEM + ";";
        final String stack = "L" + ITEM_STACK + ";";
        int n = 0;
        n += replaceCtor(cn, "(Lnet/minecraft/class_1935;)V", "itemStackInit", 1);
        n += replaceCtor(cn, "(Lnet/minecraft/class_6880;)V", "itemStackInit", 1);
        n += replaceCtor(cn, "(Ljava/lang/Void;)V", "itemStackInit", 1);
        n += replaceCtor(cn, "(Lnet/minecraft/class_1935;I)V", "itemStackInit", 2);
        n += replaceCtor(cn, "(Lnet/minecraft/class_6880;I)V", "itemStackInit", 2);
        n += replaceCtor(cn, "(Lnet/minecraft/class_6880;ILnet/minecraft/class_9326;)V",
                "itemStackInit", 3);
        n += replaceCtor(cn, "(Lnet/minecraft/class_1935;ILnet/minecraft/class_9335;)V",
                "itemStackInit", 3);
        n += toHelper(cn, "method_7909", "()" + item, "itemStackGetItem", ITEM);
        n += toHelper(cn, "method_7947", "()I", "itemStackGetCount", "I");
        n += toVoidHelper(cn, "method_7939", "(I)V", "itemStackSetCount");
        n += toHelper(cn, "method_7960", "()Z", "itemStackIsEmpty", "Z");
        n += toVoidHelper(cn, "method_7933", "(I)V", "itemStackGrow");
        n += toVoidHelper(cn, "method_7934", "(I)V", "itemStackShrink");
        n += toHelper(cn, "method_7972", "()" + stack, "itemStackCopy", ITEM_STACK);
        n += toHelper(cn, "method_46651", "(I)" + stack, "itemStackCopyWithCount", ITEM_STACK);
        n += toHelper(cn, "method_51164", "()" + stack, "itemStackCopyAndClear", ITEM_STACK);
        n += toHelper(cn, "method_41409", "()Lnet/minecraft/class_6880;", "itemStackItemHolder",
                "net/minecraft/class_6880");
        n += toHelper(cn, "method_31574", "(" + item + ")Z", "itemStackIsItem", "Z");
        n += toHelper(cn, "method_41406", "(Lnet/minecraft/class_6880;)Z", "itemStackIsHolder", "Z");
        n += toHelper(cn, "method_7914", "()I", "itemStackMaxStackSize", "I");
        n += toHelper(cn, "method_7946", "()Z", "itemStackIsStackable", "Z");
        return n;
    }

    private static int rewriteBlock(final ClassNode cn) {
        final String item = "L" + ITEM + ";";
        int n = 0;
        n += toHelper(cn, "method_8389", "()" + item, "blockAsItem", ITEM);
        n += toHelper(cn, "toString", "()Ljava/lang/String;", "blockToString", "S");
        return n;
    }

    private static int rewriteBlockItem(final ClassNode cn, boolean stackComponents) {
        final String desc = "(Lnet/minecraft/class_2248;Lnet/minecraft/class_1792$class_1793;)V";
        if (!stackComponents) return replaceCtor(cn, desc, "blockItemInit", 2);
        // Keep the generated storage allocator and field assignment. Validate the parent
        // item before publishing either direction of the BlockItem association.
        final MethodNode ctor = find(cn, "<init>", desc);
        if (ctor == null) return 0;
        InsnList list = new InsnList();
        list.add(new VarInsnNode(Opcodes.ALOAD, 0));
        list.add(new VarInsnNode(Opcodes.ALOAD, 2));
        list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "net/minecraft/ShadowStacks", "initItem",
                "(Lnet/minecraft/class_1792;Lnet/minecraft/class_1792$class_1793;)V", false));
        for (int i = 0; i <= 2; i++) list.add(new VarInsnNode(Opcodes.ALOAD, i));
        list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RT, "blockItemInit", helperDesc(desc, false, "V"), false));
        var end = ctor.instructions.getLast();
        while (end != null && end.getOpcode() < 0) end = end.getPrevious();
        if (end == null || end.getOpcode() != Opcodes.RETURN) {
            throw new IllegalStateException("Missing return in generated BlockItem constructor");
        }
        ctor.instructions.insertBefore(end, list);
        return 1;
    }

    private static int rewriteSoundEvent(final ClassNode cn) {
        int n = 0;
        n += toHelper(cn, "method_47956",
                "(Lnet/minecraft/class_2960;Ljava/util/Optional;)Lnet/minecraft/class_3414;",
                "soundEventCreate", SOUND_EVENT);
        n += toHelper(cn, "method_47909", "(Lnet/minecraft/class_2960;F)Lnet/minecraft/class_3414;",
                "soundEventCreateFixed", SOUND_EVENT);
        n += toHelper(cn, "comp_3319", "()Lnet/minecraft/class_2960;", "soundEventLocation",
                IDENTIFIER);
        n += toHelper(cn, "comp_3320", "()Ljava/util/Optional;", "soundEventFixedRange",
                "java/util/Optional");
        n += toHelper(cn, "method_43044", "(F)F", "soundEventGetRange", "F");
        n += toHelper(cn, "toString", "()Ljava/lang/String;", "soundEventToString", "S");
        return n;
    }

    private static int rewriteTagKey(final ClassNode cn) {
        int n = 0;
        n += toHelper(cn, "method_40092",
                "(Lnet/minecraft/class_5321;Lnet/minecraft/class_2960;)Lnet/minecraft/class_6862;",
                "tagKeyCreate", TAG_KEY);
        n += toHelper(cn, "comp_326", "()Lnet/minecraft/class_5321;", "tagKeyRegistry",
                RESOURCE_KEY);
        n += toHelper(cn, "comp_327", "()Lnet/minecraft/class_2960;", "tagKeyLocation", IDENTIFIER);
        return n;
    }

    private static int rewriteFeatureFlagSet(final ClassNode cn) {
        final String set = "L" + FEATURE_FLAG_SET + ";";
        int n = 0;
        n += toHelper(cn, "method_45403", "(Lnet/minecraft/class_7696;)Z",
                "featureFlagSetContains", "Z");
        n += toHelper(cn, "method_58398", "()Z", "featureFlagSetEmpty", "Z");
        n += toHelper(cn, "method_45400", "(" + set + ")Z", "featureFlagSetSubset", "Z");
        n += toHelper(cn, "method_59819", "(" + set + ")Z", "featureFlagSetIntersects", "Z");
        n += toHelper(cn, "method_45404", "(" + set + ")" + set, "featureFlagSetJoin",
                FEATURE_FLAG_SET);
        n += toHelper(cn, "method_59820", "(" + set + ")" + set, "featureFlagSetSubtract",
                FEATURE_FLAG_SET);
        n += toHelper(cn, "equals", "(Ljava/lang/Object;)Z", "featureFlagSetEquals", "Z");
        n += toHelper(cn, "hashCode", "()I", "featureFlagSetHash", "I");
        n += toHelper(cn, "method_45402",
                "(Lnet/minecraft/class_7700;Ljava/util/Collection;)" + set,
                "featureFlagSetCreate", FEATURE_FLAG_SET);
        n += toHelper(cn, "method_45401",
                "(Lnet/minecraft/class_7700;JLjava/lang/Iterable;)J", "featureFlagComputeMask", "J");
        return n;
    }

    private static int rewriteDataComponentType(final ClassNode cn) {
        int n = 0;
        n += toHelper(cn, "method_75506", "()Z", "dataComponentIgnoreSwapAnimation", "Z");
        n += toHelper(cn, "method_57877", "()Z", "dataComponentIsTransient", "Z");
        return n;
    }

    private static int rewriteDataComponentSimple(final ClassNode cn) {
        return toHelper(cn, "method_75506", "()Z", "dataComponentIgnoreSwapAnimation", "Z");
    }

    private static int rewriteHolder(final ClassNode cn) {
        final String holder = "L" + HOLDER + ";";
        int n = 0;
        n += toHelper(cn, "method_40223", "(Ljava/lang/Object;)" + holder, "holderDirect", HOLDER);
        n += toHelper(cn, "method_40224", "(Ljava/util/function/Predicate;)Z",
                "holderIsPredicate", "Z");
        n += toHelper(cn, "method_55838", "(" + holder + ")Z", "holderIs", "Z");
        n += toHelper(cn, "method_40226", "(Lnet/minecraft/class_2960;)Z", "holderIs", "Z");
        n += toHelper(cn, "method_40225", "(Lnet/minecraft/class_5321;)Z", "holderIsKey", "Z");
        n += toHelper(cn, "method_40220", "(Lnet/minecraft/class_6862;)Z", "holderIsTag", "Z");
        n += toHelper(cn, "comp_349", "()Ljava/lang/Object;", "holderValue", "O");
        n += toHelper(cn, "method_40227", "()Z", "holderIsBound", "Z");
        n += toHelper(cn, "method_40230", "()Ljava/util/Optional;", "holderUnwrapKey",
                "java/util/Optional");
        n += toHelper(cn, "method_40228", "()Ljava/util/stream/Stream;", "holderTags",
                "java/util/stream/Stream");
        n += toHelper(cn, "method_55840", "()Ljava/lang/String;", "holderRegisteredName", "S");
        n += toHelper(cn, "method_40229", "()Lcom/mojang/datafixers/util/Either;", "holderUnwrap",
                "com/mojang/datafixers/util/Either");
        n += toHelper(cn, "method_40231", "()Lnet/minecraft/class_6880$class_6882;", "holderKind",
                "net/minecraft/class_6880$class_6882");
        return n;
    }

    private static int rewriteHolderDirect(final ClassNode cn) {
        final String holder = "L" + HOLDER + ";";
        int n = 0;
        n += toHelper(cn, "comp_349", "()Ljava/lang/Object;", "holderValue", "O");
        n += toHelper(cn, "method_40224", "(Ljava/util/function/Predicate;)Z",
                "holderIsPredicate", "Z");
        n += toHelper(cn, "method_55838", "(" + holder + ")Z", "holderIs", "Z");
        n += toHelper(cn, "method_40226", "(Lnet/minecraft/class_2960;)Z", "holderIs", "Z");
        n += toHelper(cn, "method_40225", "(Lnet/minecraft/class_5321;)Z", "holderIsKey", "Z");
        n += toHelper(cn, "method_40220", "(Lnet/minecraft/class_6862;)Z", "holderIsTag", "Z");
        n += toHelper(cn, "method_40227", "()Z", "holderIsBound", "Z");
        n += toHelper(cn, "method_40228", "()Ljava/util/stream/Stream;", "holderTags",
                "java/util/stream/Stream");
        n += toHelper(cn, "method_40229", "()Lcom/mojang/datafixers/util/Either;", "holderUnwrap",
                "com/mojang/datafixers/util/Either");
        n += toHelper(cn, "method_40230", "()Ljava/util/Optional;", "holderUnwrapKey",
                "java/util/Optional");
        n += toHelper(cn, "method_40231", "()Lnet/minecraft/class_6880$class_6882;", "holderKind",
                "net/minecraft/class_6880$class_6882");
        n += toHelper(cn, "toString", "()Ljava/lang/String;", "holderToString", "S");
        n += toHelper(cn, "hashCode", "()I", "holderHash", "I");
        n += toHelper(cn, "equals", "(Ljava/lang/Object;)Z", "holderEquals", "Z");
        return n;
    }

    private static int rewriteHolderReference(final ClassNode cn) {
        final String holder = "L" + HOLDER + ";";
        int n = 0;
        n += toHelper(cn, "comp_349", "()Ljava/lang/Object;", "holderValue", "O");
        n += toHelper(cn, "method_40224", "(Ljava/util/function/Predicate;)Z",
                "holderIsPredicate", "Z");
        n += toHelper(cn, "method_55838", "(" + holder + ")Z", "holderIs", "Z");
        n += toHelper(cn, "method_40226", "(Lnet/minecraft/class_2960;)Z", "holderIs", "Z");
        n += toHelper(cn, "method_40225", "(Lnet/minecraft/class_5321;)Z", "holderIsKey", "Z");
        n += toHelper(cn, "method_40220", "(Lnet/minecraft/class_6862;)Z", "holderIsTag", "Z");
        n += toHelper(cn, "method_40227", "()Z", "holderIsBound", "Z");
        n += toHelper(cn, "method_40228", "()Ljava/util/stream/Stream;", "holderTags",
                "java/util/stream/Stream");
        n += toHelper(cn, "method_40229", "()Lcom/mojang/datafixers/util/Either;", "holderUnwrap",
                "com/mojang/datafixers/util/Either");
        n += toHelper(cn, "method_40230", "()Ljava/util/Optional;", "holderUnwrapKey",
                "java/util/Optional");
        n += toHelper(cn, "method_40231", "()Lnet/minecraft/class_6880$class_6882;", "holderKind",
                "net/minecraft/class_6880$class_6882");
        n += toHelper(cn, "toString", "()Ljava/lang/String;", "holderToString", "S");
        n += toHelper(cn, "hashCode", "()I", "holderHash", "I");
        n += toHelper(cn, "equals", "(Ljava/lang/Object;)Z", "holderEquals", "Z");
        return n;
    }

    private static int rewriteCommands(final ClassNode cn) {
        int n = 0;
        n += toHelper(cn, "method_9247", "(Ljava/lang/String;)Lcom/mojang/brigadier/builder/LiteralArgumentBuilder;",
                "commandsLiteral", "com/mojang/brigadier/builder/LiteralArgumentBuilder");
        n += toHelper(cn, "method_9244",
                "(Ljava/lang/String;Lcom/mojang/brigadier/arguments/ArgumentType;)Lcom/mojang/brigadier/builder/RequiredArgumentBuilder;",
                "commandsArgument", "com/mojang/brigadier/builder/RequiredArgumentBuilder");
        n += toHelper(cn, "method_71774",
                "(Lnet/minecraft/class_12090;)Lnet/minecraft/class_12095;",
                "commandsHasPermission", "net/minecraft/class_12095");
        return n;
    }

    /** EntityArgument（class_2191）静态工厂（player/players/entity/entities）→ 真实类型壳。 */
    private static int rewriteEntityArgument(final ClassNode cn) {
        final String self = "L" + ENTITY_ARGUMENT + ";";
        int n = 0;
        for (MethodNode m : new ArrayList<MethodNode>(cn.methods)) {
            if ((m.access & Opcodes.ACC_STATIC) != 0 && m.desc.startsWith("()" + self)) {
                n += toHelper(cn, m.name, m.desc, "newArgumentShell", ENTITY_ARGUMENT);
            }
        }
        return n;
    }

    /** DispenserBlock（class_2315）：registerBehavior/registerProjectileBehavior 由 curated java_native
     *  直接写 field_10919（static seed 已播种真实 Map）；此处不再改写（旧改写调用 2 参 helper 与
     *  Runtime 3 参签名不一致，且会覆盖 java_native 体导致 NoSuchMethodError）。 */
    private static int rewriteDispenserBlock(final ClassNode cn) {
        return 0;
    }

    /**
     * EnvironmentAttribute（class_12197，thermoo/frostiful）：builder(AttributeType) → 真实 Builder；
     * 实例访问器读 plain 字段 + 槽（valueCodec/toString/type/defaultValue/sanitizeValue/flags）。
     */
    private static int rewriteEnvironmentAttribute(final ClassNode cn) {
        final String builder = "L" + ENV_ATTRIBUTE_BUILDER + ";";
        final String self = "L" + ENV_ATTRIBUTE + ";";
        int n = 0;
        n += toHelper(cn, "method_75648", "(Lnet/minecraft/class_12192;)" + builder,
                "environmentAttributeBuilder", "net/minecraft/class_12197$class_12198");
        n += toHelper(cn, "method_75650", "()Ljava/lang/Object;", "envAttrFieldDefault",
                "O");
        n += toHelper(cn, "method_75647", "()Lnet/minecraft/class_12192;", "envAttrFieldType",
                "net/minecraft/class_12192");
        n += toHelper(cn, "method_75653", "()Z", "envAttrFlag", "Z");
        n += toHelper(cn, "method_75654", "()Z", "envAttrFlag", "Z");
        n += toHelper(cn, "method_75652", "()Z", "envAttrFlag", "Z");
        n += toHelper(cn, "method_75649", "(Ljava/lang/Object;)Ljava/lang/Object;",
                "envAttrSanitize", "O");
        n += toHelper(cn, "method_75651", "()Lcom/mojang/serialization/Codec;",
                "envAttrValueCodec", "com/mojang/serialization/Codec");
        n += toHelper(cn, "toString", "()Ljava/lang/String;", "envAttrToString", "S");
        return n;
    }

    /** EnvironmentAttribute$Builder（class_12198）：defaultValue/valueRange/toggles/build 真实链。 */
    private static int rewriteEnvironmentAttributeBuilder(final ClassNode cn) {
        final String self = "L" + ENV_ATTRIBUTE_BUILDER + ";";
        final String attr = "L" + ENV_ATTRIBUTE + ";";
        int n = 0;
        n += toHelper(cn, "method_75657", "(Ljava/lang/Object;)" + self,
                "environmentAttributeBuilderDefault", "net/minecraft/class_12197$class_12198");
        n += toHelper(cn, "method_75656", "(Lnet/minecraft/class_12191;)" + self,
                "environmentAttributeBuilderRange", "net/minecraft/class_12197$class_12198");
        n += toHelper(cn, "method_75658", "()" + self, "environmentAttributeBuilderToggle0",
                "net/minecraft/class_12197$class_12198");
        n += toHelper(cn, "method_75659", "()" + self, "environmentAttributeBuilderToggle1",
                "net/minecraft/class_12197$class_12198");
        n += toHelper(cn, "method_75655", "()" + self, "environmentAttributeBuilderToggle2",
                "net/minecraft/class_12197$class_12198");
        n += toHelper(cn, "method_75660", "()" + attr,
                "environmentAttributeBuild", ENV_ATTRIBUTE);
        return n;
    }

    private static int rewriteSynchedEntityData(final ClassNode cn) {
        // 第 114 轮：SynchedEntityData set/get 走 Java 侧真实 Map 存储（模组 finalizeSpawn 可运行）。
        return toHelper(cn, "method_12778",
                "(Lnet/minecraft/class_2940;Ljava/lang/Object;)V", "synchedDataSet", "V")
                + toHelper(cn, "method_49743",
                "(Lnet/minecraft/class_2940;Ljava/lang/Object;Z)V",
                "synchedDataSetForced", "V")
                + toHelper(cn, "method_12789",
                "(Lnet/minecraft/class_2940;)Ljava/lang/Object;", "synchedDataGet", "O")
                + toHelper(cn, "method_12786", "()Z", "synchedDataIsDirty", "Z")
                + toHelper(cn, "method_12783",
                "(Lnet/minecraft/class_2940;)Lnet/minecraft/class_2945$class_2946;",
                "synchedDataGetItem", "net/minecraft/class_2945$class_2946")
                + toHelper(cn, "method_12781",
                "(Lnet/minecraft/class_2540;)Ljava/util/List;", "synchedDataPackDirty", "O")
                + toHelper(cn, "method_12779",
                "(Ljava/util/List;)V", "synchedDataAssignValues", "V");
    }

    private static int rewriteLivingEntityEquipment(final ClassNode cn) {
        // 第 114 轮：装备槽 set/get 走 Java 侧记录（模组 finalizeSpawn 可运行；native 侧装备独立）。
        return toHelper(cn, "method_5673",
                "(Lnet/minecraft/class_1304;Lnet/minecraft/class_1799;)V",
                "livingEntitySetItemSlot", "V")
                + toHelper(cn, "method_6122",
                "(Lnet/minecraft/class_1268;Lnet/minecraft/class_1799;)V",
                "livingEntitySetItemInHand", "V")
                + toHelper(cn, "method_6118",
                "(Lnet/minecraft/class_1304;)Lnet/minecraft/class_1799;",
                "livingEntityGetItemBySlot", "net/minecraft/class_1799")
                + toHelper(cn, "method_6047", "()Lnet/minecraft/class_1799;",
                "livingEntityGetMainHandItem", "net/minecraft/class_1799")
                + toHelper(cn, "method_6079", "()Lnet/minecraft/class_1799;",
                "livingEntityGetOffhandItem", "net/minecraft/class_1799");
    }

    private static int rewriteEntityType(final ClassNode cn) {
        // 第 111 轮：EntityType.create(Level, EntitySpawnReason) 走真实 factory 实例化。
        return toHelper(cn, "method_5883",
                "(Lnet/minecraft/class_1937;Lnet/minecraft/class_3730;)Lnet/minecraft/class_1297;",
                "entityTypeCreate", "net/minecraft/class_1297");
    }

    private static int rewriteCommonLevelAccessor(final ClassNode cn) {
        // 第 110 轮：高度图默认方法（getHeightmapPos）要求真实列高度（graveyard /horde）。
        return toHelper(cn, "method_8598",
                "(Lnet/minecraft/class_2902$class_2903;Lnet/minecraft/class_2338;)Lnet/minecraft/class_2338;",
                "levelGetHeightmapPos", "net/minecraft/class_2338");
    }

    private static int rewriteCommandSource(final ClassNode cn) {
        int n = 0;
        n += toVoidHelper(cn, "method_9226", "(Ljava/util/function/Supplier;Z)V",
                "commandSourceSendSuccess");
        n += toVoidHelper(cn, "method_9213", "(Lnet/minecraft/class_2561;)V",
                "commandSourceSendFailure");
        n += toVoidHelper(cn, "method_45068", "(Lnet/minecraft/class_2561;)V",
                "commandSourceSendFailure");
        n += toHelper(cn, "method_9222", "()Lnet/minecraft/class_243;", "commandSourcePosition",
                "net/minecraft/class_243");
        n += toHelper(cn, "method_44023", "()Lnet/minecraft/class_3222;", "commandSourcePlayer",
                "net/minecraft/class_3222");
        n += toHelper(cn, "method_9207", "()Lnet/minecraft/class_3222;",
                "commandSourcePlayerOrThrow", "net/minecraft/class_3222");
        n += toHelper(cn, "method_9228", "()Lnet/minecraft/class_1297;", "commandSourceEntity",
                "net/minecraft/class_1297");
        n += toHelper(cn, "method_9211", "()Lnet/minecraft/server/MinecraftServer;",
                "commandSourceServer", "net/minecraft/server/MinecraftServer");
        n += toHelper(cn, "method_75037", "()Lnet/minecraft/class_12096;",
                "commandSourcePermissions", "net/minecraft/class_12096");
        n += toHelper(cn, "method_43737", "()Z", "commandSourceIsPlayer", "Z");
        n += toHelper(cn, "method_9214", "()Ljava/lang/String;", "commandSourceTextName", "S");
        n += toHelper(cn, "method_9225", "()Lnet/minecraft/class_3218;", "commandSourceLevel",
                "net/minecraft/class_3218");
        return n;
    }

    /** PermissionProviderCheck（class_12095）：补 implements Predicate + test(Object) 桥。 */
    private static int rewritePermissionProviderCheck(final ClassNode cn) {
        int n = 0;
        if (!cn.interfaces.contains("java/util/function/Predicate")) {
            cn.interfaces.add("java/util/function/Predicate");
            n++;
        }
        n += toHelper(cn, "method_75032", "(Lnet/minecraft/class_12097;)Z",
                "permissionCheckTest", "Z");
        final MethodNode test = find(cn, "test", "(Ljava/lang/Object;)Z");
        if (test == null) {
            final MethodNode m = new MethodNode(Opcodes.ACC_PUBLIC, "test",
                    "(Ljava/lang/Object;)Z", null, null);
            final InsnList list = new InsnList();
            list.add(new VarInsnNode(Opcodes.ALOAD, 0));
            list.add(new VarInsnNode(Opcodes.ALOAD, 1));
            list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RT, "permissionCheckTest",
                    "(Ljava/lang/Object;Ljava/lang/Object;)Z", false));
            list.add(new InsnNode(Opcodes.IRETURN));
            m.instructions = list;
            m.maxStack = 2;
            m.maxLocals = 2;
            cn.methods.add(m);
            n++;
        }
        return n;
    }

    private static int rewritePermissionSet(final ClassNode cn) {
        int n = 0;
        n += toHelper(cn, "hasPermission", "(Lnet/minecraft/class_12087;)Z",
                "permissionSetHasPermission", "Z");
        n += toHelper(cn, "method_75034", "(Lnet/minecraft/class_12096;)Lnet/minecraft/class_12096;",
                "permissionSetUnion", "net/minecraft/class_12096");
        return n;
    }

    private static int rewritePermissionCheck(final ClassNode cn) {
        return toHelper(cn, "method_75022", "(Lnet/minecraft/class_12096;)Z",
                "permissionCheckCheck", "Z");
    }
}
