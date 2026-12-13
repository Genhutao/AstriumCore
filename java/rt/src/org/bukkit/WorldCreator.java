// ============================================================================
//  org.bukkit.WorldCreator —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名与 paper-api 完全一致（3 构造器 + 35 个方法）；实现逐方法对照 paper-api
//  字节码：字段读写 / key 解析 / 生成器按名查找（PluginManager + Plugin 真实接线）
//  全部为真实实现；只有「按世界名解析主世界 key」（需 Bukkit.getUnsafe 子系统）与
//  「真正创建世界」（需区块生成子系统）保持诚实 UOE。
// ============================================================================
package org.bukkit;

import java.util.Locale;
import java.util.Random;

import com.google.common.base.Preconditions;
import net.kyori.adventure.util.TriState;
import org.bukkit.command.CommandSender;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;

/**
 * 世界创建器——<b>真实实现</b>（生成壳 35 个方法全部 UOE）。
 *
 * <p>数据全部是构造器字段（真实读写）；按名查找生成器 / 生物群系提供器走真实的
 * {@link PluginManager} + {@link Plugin#getDefaultWorldGenerator(String,String)} /
 * {@link Plugin#getDefaultBiomeProvider(String,String)} 接线。
 *
 * <p>两处诚实 UOE：
 * <ul>
 *   <li>{@link #WorldCreator(String)}（按世界名推导 {@code NamespacedKey}）需要
 *       {@code Bukkit.getUnsafe().getMainLevelName()}：本运行时无 UnsafeValues 子系统；</li>
 *   <li>{@link #createWorld()} 需要区块生成 / 世界注册子系统（{@code World.createWorld} 同为 UOE）。</li>
 * </ul>
 */
public class WorldCreator {

    private final NamespacedKey key;
    private final String name;
    private long seed;
    private World.Environment environment;
    private ChunkGenerator generator;
    private BiomeProvider biomeProvider;
    private WorldType type;
    private boolean generateStructures;
    private String generatorSettings;
    private boolean hardcore;
    private boolean bonusChest;

    /**
     * 按世界名 + key 构造（真实实现）。seed 取随机初始值（与 paper-api 一致），
     * 环境 = NORMAL、类型 = NORMAL、生成结构 = true。
     */
    public WorldCreator(final String name, final NamespacedKey key) {
        this.environment = World.Environment.NORMAL;
        this.generator = null;
        this.biomeProvider = null;
        this.type = WorldType.NORMAL;
        this.generateStructures = true;
        this.generatorSettings = "";
        this.hardcore = false;
        this.bonusChest = false;
        if (name == null || key == null) {
            throw new IllegalArgumentException("World name and key cannot be null");
        }
        this.name = name;
        this.seed = new Random().nextLong();
        this.key = key;
    }

    /** 按 key 构造（真实实现：世界名 = key 的 path）。 */
    public WorldCreator(final NamespacedKey key) {
        this(key.getKey(), key);
    }

    /**
     * 按世界名构造。
     *
     * @throws UnsupportedOperationException 缺 {@code UnsafeValues.getMainLevelName()}
     *         子系统（用于把世界名规范化为 NamespacedKey）；请改用
     *         {@link #ofNameAndKey(String, NamespacedKey)} / {@link #ofKey(NamespacedKey)}
     */
    public WorldCreator(final String name) {
        throw new UnsupportedOperationException(
                "not implemented: WorldCreator(String)（缺 UnsafeValues 子系统："
                + "把世界名规范化为 NamespacedKey 需要 Bukkit.getUnsafe().getMainLevelName()，"
                + "本运行时无 UnsafeValues 实现；请用 WorldCreator.ofNameAndKey(name, key)）");
    }

    public NamespacedKey key() {
        return key;
    }

    public static WorldCreator ofNameAndKey(final String name, final NamespacedKey key) {
        return new WorldCreator(name, key);
    }

    public static WorldCreator ofKey(final NamespacedKey key) {
        return new WorldCreator(key);
    }

    /** 从已有世界复制配置（真实转发到 World 的真实 getter；缺数据的世界会抛其 UOE）。 */
    public WorldCreator copy(final World world) {
        Preconditions.checkArgument(world != null, "World cannot be null");
        this.seed = world.getSeed();
        this.environment = world.getEnvironment();
        this.generator = world.getGenerator();
        this.biomeProvider = world.getBiomeProvider();
        this.type = world.getWorldType();
        this.generateStructures = world.canGenerateStructures();
        this.hardcore = world.isHardcore();
        this.bonusChest = world.hasBonusChest();
        return this;
    }

    public WorldCreator copy(final WorldCreator creator) {
        Preconditions.checkArgument(creator != null, "Creator cannot be null");
        this.seed = creator.seed();
        this.environment = creator.environment();
        this.generator = creator.generator();
        this.biomeProvider = creator.biomeProvider();
        this.type = creator.type();
        this.generateStructures = creator.generateStructures();
        this.generatorSettings = creator.generatorSettings();
        this.hardcore = creator.hardcore();
        this.bonusChest = creator.bonusChest();
        return this;
    }

    public String name() {
        return name;
    }

    public long seed() {
        return seed;
    }

    public WorldCreator seed(final long seed) {
        this.seed = seed;
        return this;
    }

    public World.Environment environment() {
        return environment;
    }

    public WorldCreator environment(final World.Environment env) {
        this.environment = env;
        return this;
    }

    public WorldType type() {
        return type;
    }

    public WorldCreator type(final WorldType type) {
        this.type = type;
        return this;
    }

    public ChunkGenerator generator() {
        return generator;
    }

    public WorldCreator generator(final ChunkGenerator generator) {
        this.generator = generator;
        return this;
    }

    public WorldCreator generator(final String generator) {
        this.generator = getGeneratorForName(this.name, generator, Bukkit.getConsoleSender());
        return this;
    }

    public WorldCreator generator(final String generator, final CommandSender sender) {
        this.generator = getGeneratorForName(this.name, generator, sender);
        return this;
    }

    public BiomeProvider biomeProvider() {
        return biomeProvider;
    }

    public WorldCreator biomeProvider(final BiomeProvider biomeProvider) {
        this.biomeProvider = biomeProvider;
        return this;
    }

    public WorldCreator biomeProvider(final String biomeProvider) {
        this.biomeProvider = getBiomeProviderForName(this.name, biomeProvider,
                Bukkit.getConsoleSender());
        return this;
    }

    public WorldCreator biomeProvider(final String biomeProvider, final CommandSender sender) {
        this.biomeProvider = getBiomeProviderForName(this.name, biomeProvider, sender);
        return this;
    }

    public WorldCreator generatorSettings(final String generatorSettings) {
        this.generatorSettings = generatorSettings;
        return this;
    }

    public String generatorSettings() {
        return generatorSettings;
    }

    public WorldCreator generateStructures(final boolean generateStructures) {
        this.generateStructures = generateStructures;
        return this;
    }

    public boolean generateStructures() {
        return generateStructures;
    }

    public WorldCreator hardcore(final boolean hardcore) {
        this.hardcore = hardcore;
        return this;
    }

    public boolean hardcore() {
        return hardcore;
    }

    public WorldCreator bonusChest(final boolean bonusChest) {
        this.bonusChest = bonusChest;
        return this;
    }

    public boolean bonusChest() {
        return bonusChest;
    }

    /**
     * 真正创建世界。
     *
     * @throws UnsupportedOperationException 缺区块生成 / 世界注册子系统
     *         （{@code World.createWorld} 同样为 UOE：native 只装载已生成区块，无世界生成器）
     */
    public World createWorld() {
        throw new UnsupportedOperationException(
                "not implemented: WorldCreator.createWorld（缺区块生成 / 世界注册子系统："
                + "native 只装载已生成区块，无 ChunkGenerator 执行与 level.dat 写入；"
                + "World.createWorld 同为 UOE）");
    }

    public static WorldCreator name(final String name) {
        return new WorldCreator(name);
    }

    /**
     * 按名字解析插件提供的 {@link ChunkGenerator}（真实实现，逐行对照 paper-api 字节码）。
     *
     * <p>{@code name} 形如 {@code plugin} 或 {@code plugin:id}；插件不存在 / 未启用时
     * 向 {@code sender} 发送错误消息并返回 null（与 paper-api 同语义）。
     */
    public static ChunkGenerator getGeneratorForName(final String worldName, final String name,
                                                     CommandSender sender) {
        Preconditions.checkArgument(worldName != null, "World name must be specified");
        ChunkGenerator result = null;
        CommandSender target = sender;
        if (target == null) {
            target = Bukkit.getConsoleSender();
        }
        if (name != null) {
            final String[] split = name.split(":", 2);
            final String id = split.length > 1 ? split[1] : null;
            final Plugin plugin = Bukkit.getPluginManager().getPlugin(split[0]);
            if (plugin == null) {
                target.sendMessage("Could not set generator for world '" + worldName
                        + "': Plugin '" + split[0] + "' does not exist");
            } else if (!plugin.isEnabled()) {
                target.sendMessage("Could not set generator for world '" + worldName
                        + "': Plugin '" + plugin.getDescription().getFullName()
                        + "' is not enabled");
            } else {
                result = plugin.getDefaultWorldGenerator(worldName, id);
            }
        }
        return result;
    }

    /**
     * 按名字解析插件提供的 {@link BiomeProvider}（真实实现，逐行对照 paper-api 字节码）。
     */
    public static BiomeProvider getBiomeProviderForName(final String worldName, final String name,
                                                        CommandSender sender) {
        Preconditions.checkArgument(worldName != null, "World name must be specified");
        BiomeProvider result = null;
        CommandSender target = sender;
        if (target == null) {
            target = Bukkit.getConsoleSender();
        }
        if (name != null) {
            final String[] split = name.split(":", 2);
            final String id = split.length > 1 ? split[1] : null;
            final Plugin plugin = Bukkit.getPluginManager().getPlugin(split[0]);
            if (plugin == null) {
                target.sendMessage("Could not set biome provider for world '" + worldName
                        + "': Plugin '" + split[0] + "' does not exist");
            } else if (!plugin.isEnabled()) {
                target.sendMessage("Could not set set biome provider for world '" + worldName
                        + "': Plugin '" + plugin.getDescription().getFullName()
                        + "' is not enabled");
            } else {
                result = plugin.getDefaultBiomeProvider(worldName, id);
            }
        }
        return result;
    }

    /** paper 1.21.11 起 spawn chunk 概念已废弃：语义固定为 {@link TriState#FALSE}。 */
    public TriState keepSpawnLoaded() {
        return TriState.FALSE;
    }

    /** paper 1.21.11 起无效果（与 paper-api 字节码一致：直接返回 this）。 */
    public WorldCreator keepSpawnLoaded(final TriState keepSpawnLoaded) {
        return this;
    }
}
