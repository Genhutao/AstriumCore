package org.bukkit.configuration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.serialization.ConfigurationSerializable;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

/**
 * <b>功能实现</b>的配置节点（树形 Map + {@code '.'} 路径）。
 *
 * <p>语义严格对齐 Paper API 1.21.11 的 {@code org.bukkit.configuration.MemorySection}：
 * <ul>
 *   <li>内部 {@code Map<String, SectionPathData>}（Paper 的带注释模型），保留键顺序；</li>
 *   <li>{@code get/set/createSection} 的路径遍历、自动建中间节点、{@code null} 删除语义；</li>
 *   <li>类型化 getter 的真解析/真转换（{@code getStringList} 会把数字/布尔转字符串，
 *       {@code getInt} 接受任意 {@link Number}，缺失时返回默认值）；</li>
 *   <li>默认值链（{@link Configuration#getDefaults()}）与 {@code copyDefaults} 语义；</li>
 *   <li>注释按路径保存（{@link #getComments(String)} / {@link #setComments(String, List)}），
 *       由 YAML 序列化写回。</li>
 * </ul>
 *
 * <p>本类已登记 {@code tools/codegen/skip-runtime.txt}，生成器不会覆盖。
 */
public class MemorySection implements ConfigurationSection {

    protected final Map<String, SectionPathData> map = new LinkedHashMap<>();
    private final Configuration root;
    private final ConfigurationSection parent;
    private final String path;
    private final String fullPath;

    /**
     * 根节点构造器：只有当 {@code this} 同时是 {@link Configuration} 时才允许。
     */
    protected MemorySection() {
        if (!(this instanceof Configuration)) {
            throw new IllegalStateException(
                    "Cannot construct a root MemorySection when not a Configuration");
        }
        this.path = "";
        this.fullPath = "";
        this.parent = null;
        this.root = (Configuration) this;
    }

    /**
     * 子节点构造器（由 {@link #createSection(String)} 调用）。
     *
     * @param parent 父节点（不能为 null 且必须有 root）
     * @param path   本节点在父节点下的键（不能为 null）
     */
    protected MemorySection(final ConfigurationSection parent, final String path) {
        checkArgument(parent != null, "Parent cannot be null");
        checkArgument(path != null, "Path cannot be null");
        this.path = path;
        this.parent = parent;
        this.root = parent.getRoot();
        checkArgument(this.root != null, "Path cannot be orphaned");
        this.fullPath = createPath(parent, path);
    }

    // ================================================================ 键 / 值视图

    @Override
    public Set<String> getKeys(final boolean deep) {
        final Set<String> result = new LinkedHashSet<>();
        final Configuration root = getRoot();
        if (root != null && root.options().copyDefaults()) {
            final ConfigurationSection defaults = getDefaultSection();
            if (defaults != null) {
                result.addAll(defaults.getKeys(deep));
            }
        }
        mapChildrenKeys(result, this, deep);
        return result;
    }

    @Override
    public Map<String, Object> getValues(final boolean deep) {
        final Map<String, Object> result = new LinkedHashMap<>();
        final Configuration root = getRoot();
        if (root != null && root.options().copyDefaults()) {
            final ConfigurationSection defaults = getDefaultSection();
            if (defaults != null) {
                result.putAll(defaults.getValues(deep));
            }
        }
        mapChildrenValues(result, this, deep);
        return result;
    }

    @Override
    public boolean contains(final String path) {
        return contains(path, false);
    }

    @Override
    public boolean contains(final String path, final boolean ignoreDefault) {
        return (ignoreDefault ? get(path, null) : get(path)) != null;
    }

    @Override
    public boolean isSet(final String path) {
        final Configuration root = getRoot();
        if (root == null) {
            return false;
        }
        if (root.options().copyDefaults()) {
            return contains(path);
        }
        return get(path, null) != null;
    }

    @Override
    public String getCurrentPath() {
        return fullPath;
    }

    @Override
    public String getName() {
        return path;
    }

    @Override
    public Configuration getRoot() {
        return root;
    }

    @Override
    public ConfigurationSection getParent() {
        return parent;
    }

    // ================================================================ 默认值

    @Override
    public void addDefault(final String path, final Object value) {
        checkArgument(path != null, "Path cannot be null");
        final Configuration root = getRoot();
        if (root == null) {
            throw new IllegalStateException("Cannot add default without root");
        }
        if (root == this) {
            throw new UnsupportedOperationException(
                    "Unsupported addDefault(String, Object) implementation");
        }
        root.addDefault(createPath(this, path), value);
    }

    @Override
    public ConfigurationSection getDefaultSection() {
        final Configuration root = getRoot();
        final Configuration defaults = (root == null) ? null : root.getDefaults();
        if (defaults != null && defaults.isConfigurationSection(getCurrentPath())) {
            return defaults.getConfigurationSection(getCurrentPath());
        }
        return null;
    }

    // ================================================================ 写

    @Override
    public void set(final String path, final Object value) {
        checkArgument(path != null && !path.isEmpty(), "Cannot set to an empty path");
        final Configuration root = getRoot();
        if (root == null) {
            throw new IllegalStateException("Cannot use section without a root");
        }
        final char separator = root.options().pathSeparator();
        int i1 = -1;
        int i2;
        ConfigurationSection node = this;
        while ((i2 = path.indexOf(separator, i1 + 1)) != -1) {
            final String part = path.substring(i1 + 1, i2);
            if (part.isEmpty()) {
                throw new IllegalArgumentException("Empty key in path");
            }
            final ConfigurationSection subSection = node.getConfigurationSection(part);
            if (subSection == null) {
                if (value == null) {
                    // 删除不存在的路径 → 无事发生（Bukkit 语义）
                    return;
                }
                node = node.createSection(part);
            } else {
                node = subSection;
            }
            i1 = i2;
        }
        final String key = path.substring(i1 + 1);
        if (key.isEmpty()) {
            throw new IllegalArgumentException("Empty key in path");
        }
        if (node instanceof MemorySection memoryNode) {
            if (value == null) {
                memoryNode.map.remove(key);
            } else {
                final SectionPathData data = memoryNode.map.get(key);
                if (data == null) {
                    memoryNode.map.put(key, new SectionPathData(value));
                } else {
                    data.setData(value);
                }
            }
        } else {
            node.set(key, value);
        }
    }

    @Override
    public ConfigurationSection createSection(final String path) {
        checkArgument(path != null && !path.isEmpty(), "Cannot create section at empty path");
        final Configuration root = getRoot();
        if (root == null) {
            throw new IllegalStateException("Cannot create section without a root");
        }
        final char separator = root.options().pathSeparator();
        int i1 = -1;
        int i2;
        ConfigurationSection node = this;
        while ((i2 = path.indexOf(separator, i1 + 1)) != -1) {
            final String part = path.substring(i1 + 1, i2);
            if (part.isEmpty()) {
                throw new IllegalArgumentException("Empty key in path");
            }
            final ConfigurationSection subSection = node.getConfigurationSection(part);
            if (subSection == null) {
                node = node.createSection(part);
            } else {
                node = subSection;
            }
            i1 = i2;
        }
        final String key = path.substring(i1 + 1);
        if (key.isEmpty()) {
            throw new IllegalArgumentException("Empty key in path");
        }
        if (node instanceof MemorySection memoryNode) {
            final MemorySection section = new MemorySection(node, key);
            memoryNode.map.put(key, new SectionPathData(section));
            return section;
        }
        return node.createSection(key);
    }

    @Override
    public ConfigurationSection createSection(final String path, final Map<?, ?> values) {
        final ConfigurationSection section = createSection(path);
        for (final Map.Entry<?, ?> entry : values.entrySet()) {
            final String key = String.valueOf(entry.getKey());
            if (entry.getValue() instanceof Map) {
                section.createSection(key, (Map<?, ?>) entry.getValue());
            } else {
                section.set(key, entry.getValue());
            }
        }
        return section;
    }

    // ================================================================ 读

    @Override
    public Object get(final String path) {
        return get(path, getDefault(path));
    }

    @Override
    public Object get(final String path, final Object def) {
        checkArgument(path != null, "Path cannot be null");
        if (path.isEmpty()) {
            return this;
        }
        final Configuration root = getRoot();
        if (root == null) {
            throw new IllegalStateException("Cannot access section without a root");
        }
        final char separator = root.options().pathSeparator();
        int i1 = -1;
        int i2;
        ConfigurationSection node = this;
        while ((i2 = path.indexOf(separator, i1 + 1)) != -1) {
            final String part = path.substring(i1 + 1, i2);
            if (part.isEmpty()) {
                return def;
            }
            if (!node.contains(part, true)) {
                return def;
            }
            node = node.getConfigurationSection(part);
            if (node == null) {
                return def;
            }
            i1 = i2;
        }
        final String key = path.substring(i1 + 1);
        if (node instanceof MemorySection memoryNode) {
            final SectionPathData data = memoryNode.map.get(key);
            return (data == null) ? def : data.getData();
        }
        return node.get(key, def);
    }

    /**
     * 从默认值链（root defaults）取 path 的值；没有 defaults 返回 null。
     */
    protected Object getDefault(final String path) {
        checkArgument(path != null, "Path cannot be null");
        final Configuration root = getRoot();
        final Configuration defaults = (root == null) ? null : root.getDefaults();
        return (defaults == null) ? null : defaults.get(createPath(this, path));
    }

    // ================================================================ 类型化 getter

    @Override
    public String getString(final String path) {
        final Object def = getDefault(path);
        return getString(path, (def != null) ? def.toString() : null);
    }

    @Override
    public String getString(final String path, final String def) {
        final Object value = get(path, def);
        return (value != null) ? value.toString() : def;
    }

    @Override
    public boolean isString(final String path) {
        return get(path) instanceof String;
    }

    @Override
    public int getInt(final String path) {
        final Object def = getDefault(path);
        return getInt(path, (def instanceof Number number) ? toInt(number) : 0);
    }

    @Override
    public int getInt(final String path, final int def) {
        final Object value = get(path, Integer.valueOf(def));
        return (value instanceof Number number) ? toInt(number) : def;
    }

    @Override
    public boolean isInt(final String path) {
        return get(path) instanceof Integer;
    }

    @Override
    public boolean getBoolean(final String path) {
        final Object def = getDefault(path);
        return getBoolean(path, (def instanceof Boolean bool) ? bool : false);
    }

    @Override
    public boolean getBoolean(final String path, final boolean def) {
        final Object value = get(path, Boolean.valueOf(def));
        return (value instanceof Boolean bool) ? bool : def;
    }

    @Override
    public boolean isBoolean(final String path) {
        return get(path) instanceof Boolean;
    }

    @Override
    public double getDouble(final String path) {
        final Object def = getDefault(path);
        return getDouble(path, (def instanceof Number number) ? toDouble(number) : 0);
    }

    @Override
    public double getDouble(final String path, final double def) {
        final Object value = get(path, Double.valueOf(def));
        return (value instanceof Number number) ? toDouble(number) : def;
    }

    @Override
    public boolean isDouble(final String path) {
        return get(path) instanceof Double;
    }

    @Override
    public long getLong(final String path) {
        final Object def = getDefault(path);
        return getLong(path, (def instanceof Number number) ? toLong(number) : 0L);
    }

    @Override
    public long getLong(final String path, final long def) {
        final Object value = get(path, Long.valueOf(def));
        return (value instanceof Number number) ? toLong(number) : def;
    }

    @Override
    public boolean isLong(final String path) {
        return get(path) instanceof Long;
    }

    // ================================================================ 列表

    @Override
    public List<?> getList(final String path) {
        final Object def = getDefault(path);
        return getList(path, (def instanceof List) ? (List<?>) def : null);
    }

    @Override
    public List<?> getList(final String path, final List<?> def) {
        final Object value = get(path, def);
        return (value instanceof List) ? (List<?>) value : def;
    }

    @Override
    public boolean isList(final String path) {
        return get(path) instanceof List;
    }

    @Override
    public List<String> getStringList(final String path) {
        final List<?> list = getList(path);
        if (list == null) {
            return new ArrayList<>(0);
        }
        final List<String> result = new ArrayList<>();
        for (final Object item : list) {
            if (item instanceof String || isPrimitiveWrapper(item)) {
                result.add(String.valueOf(item));
            }
        }
        return result;
    }

    @Override
    public List<Integer> getIntegerList(final String path) {
        final List<?> list = getList(path);
        if (list == null) {
            return new ArrayList<>(0);
        }
        final List<Integer> result = new ArrayList<>();
        for (final Object item : list) {
            if (item instanceof Integer integer) {
                result.add(integer);
            } else if (item instanceof String text) {
                try {
                    result.add(Integer.valueOf(text));
                } catch (final NumberFormatException ignored) {
                    // 与 Bukkit 一致：无法解析的项跳过
                }
            } else if (item instanceof Character character) {
                result.add((int) character.charValue());
            } else if (item instanceof Number number) {
                result.add(number.intValue());
            }
        }
        return result;
    }

    @Override
    public List<Boolean> getBooleanList(final String path) {
        final List<?> list = getList(path);
        if (list == null) {
            return new ArrayList<>(0);
        }
        final List<Boolean> result = new ArrayList<>();
        for (final Object item : list) {
            if (item instanceof Boolean bool) {
                result.add(bool);
            } else if (item instanceof String text) {
                if (Boolean.TRUE.toString().equals(text)) {
                    result.add(Boolean.TRUE);
                } else if (Boolean.FALSE.toString().equals(text)) {
                    result.add(Boolean.FALSE);
                }
            }
        }
        return result;
    }

    @Override
    public List<Double> getDoubleList(final String path) {
        final List<?> list = getList(path);
        if (list == null) {
            return new ArrayList<>(0);
        }
        final List<Double> result = new ArrayList<>();
        for (final Object item : list) {
            if (item instanceof Double doubleValue) {
                result.add(doubleValue);
            } else if (item instanceof String text) {
                try {
                    result.add(Double.valueOf(text));
                } catch (final NumberFormatException ignored) {
                    // 无法解析的项跳过（Bukkit 语义）
                }
            } else if (item instanceof Character character) {
                result.add((double) character.charValue());
            } else if (item instanceof Number number) {
                result.add(number.doubleValue());
            }
        }
        return result;
    }

    @Override
    public List<Float> getFloatList(final String path) {
        final List<?> list = getList(path);
        if (list == null) {
            return new ArrayList<>(0);
        }
        final List<Float> result = new ArrayList<>();
        for (final Object item : list) {
            if (item instanceof Float floatValue) {
                result.add(floatValue);
            } else if (item instanceof String text) {
                try {
                    result.add(Float.valueOf(text));
                } catch (final NumberFormatException ignored) {
                    // 无法解析的项跳过（Bukkit 语义）
                }
            } else if (item instanceof Character character) {
                result.add((float) character.charValue());
            } else if (item instanceof Number number) {
                result.add(number.floatValue());
            }
        }
        return result;
    }

    @Override
    public List<Long> getLongList(final String path) {
        final List<?> list = getList(path);
        if (list == null) {
            return new ArrayList<>(0);
        }
        final List<Long> result = new ArrayList<>();
        for (final Object item : list) {
            if (item instanceof Long longValue) {
                result.add(longValue);
            } else if (item instanceof String text) {
                try {
                    result.add(Long.valueOf(text));
                } catch (final NumberFormatException ignored) {
                    // 无法解析的项跳过（Bukkit 语义）
                }
            } else if (item instanceof Character character) {
                result.add((long) character.charValue());
            } else if (item instanceof Number number) {
                result.add(number.longValue());
            }
        }
        return result;
    }

    @Override
    public List<Byte> getByteList(final String path) {
        final List<?> list = getList(path);
        if (list == null) {
            return new ArrayList<>(0);
        }
        final List<Byte> result = new ArrayList<>();
        for (final Object item : list) {
            if (item instanceof Byte byteValue) {
                result.add(byteValue);
            } else if (item instanceof String text) {
                try {
                    result.add(Byte.valueOf(text));
                } catch (final NumberFormatException ignored) {
                    // 无法解析的项跳过（Bukkit 语义）
                }
            } else if (item instanceof Character character) {
                result.add((byte) character.charValue());
            } else if (item instanceof Number number) {
                result.add(number.byteValue());
            }
        }
        return result;
    }

    @Override
    public List<Character> getCharacterList(final String path) {
        final List<?> list = getList(path);
        if (list == null) {
            return new ArrayList<>(0);
        }
        final List<Character> result = new ArrayList<>();
        for (final Object item : list) {
            if (item instanceof Character character) {
                result.add(character);
            } else if (item instanceof String text && text.length() == 1) {
                result.add(Character.valueOf(text.charAt(0)));
            } else if (item instanceof Number number) {
                result.add((char) number.intValue());
            }
        }
        return result;
    }

    @Override
    public List<Short> getShortList(final String path) {
        final List<?> list = getList(path);
        if (list == null) {
            return new ArrayList<>(0);
        }
        final List<Short> result = new ArrayList<>();
        for (final Object item : list) {
            if (item instanceof Short shortValue) {
                result.add(shortValue);
            } else if (item instanceof String text) {
                try {
                    result.add(Short.valueOf(text));
                } catch (final NumberFormatException ignored) {
                    // 无法解析的项跳过（Bukkit 语义）
                }
            } else if (item instanceof Character character) {
                result.add((short) character.charValue());
            } else if (item instanceof Number number) {
                result.add(number.shortValue());
            }
        }
        return result;
    }

    @Override
    public List<Map<?, ?>> getMapList(final String path) {
        final List<?> list = getList(path);
        final List<Map<?, ?>> result = new ArrayList<>();
        if (list == null) {
            return result;
        }
        for (final Object item : list) {
            if (item instanceof Map) {
                result.add((Map<?, ?>) item);
            }
        }
        return result;
    }

    // ================================================================ 对象 / 序列化

    @Override
    public <T> T getObject(final String path, final Class<T> clazz) {
        checkArgument(clazz != null, "Class cannot be null");
        final Object def = getDefault(path);
        return getObject(path, clazz,
                (def != null && clazz.isInstance(def)) ? clazz.cast(def) : null);
    }

    @Override
    public <T> T getObject(final String path, final Class<T> clazz, final T def) {
        checkArgument(clazz != null, "Class cannot be null");
        final Object value = get(path, def);
        return (value != null && clazz.isInstance(value)) ? clazz.cast(value) : def;
    }

    @Override
    public <T extends ConfigurationSerializable> T getSerializable(final String path,
                                                                   final Class<T> clazz) {
        return getObject(path, clazz);
    }

    @Override
    public <T extends ConfigurationSerializable> T getSerializable(final String path,
                                                                   final Class<T> clazz,
                                                                   final T def) {
        return getObject(path, clazz, def);
    }

    @Override
    public Vector getVector(final String path) {
        return getSerializable(path, Vector.class);
    }

    @Override
    public Vector getVector(final String path, final Vector def) {
        return getSerializable(path, Vector.class, def);
    }

    @Override
    public boolean isVector(final String path) {
        return getSerializable(path, Vector.class) != null;
    }

    @Override
    public OfflinePlayer getOfflinePlayer(final String path) {
        return getSerializable(path, OfflinePlayer.class);
    }

    @Override
    public OfflinePlayer getOfflinePlayer(final String path, final OfflinePlayer def) {
        return getSerializable(path, OfflinePlayer.class, def);
    }

    @Override
    public boolean isOfflinePlayer(final String path) {
        return getSerializable(path, OfflinePlayer.class) != null;
    }

    @Override
    public ItemStack getItemStack(final String path) {
        return getSerializable(path, ItemStack.class);
    }

    @Override
    public ItemStack getItemStack(final String path, final ItemStack def) {
        return getSerializable(path, ItemStack.class, def);
    }

    @Override
    public boolean isItemStack(final String path) {
        return getSerializable(path, ItemStack.class) != null;
    }

    @Override
    public Color getColor(final String path) {
        return getSerializable(path, Color.class);
    }

    @Override
    public Color getColor(final String path, final Color def) {
        return getSerializable(path, Color.class, def);
    }

    @Override
    public boolean isColor(final String path) {
        return getSerializable(path, Color.class) != null;
    }

    // 本运行时的 org.bukkit.Location 尚未实现 ConfigurationSerializable（不在本任务写域），
    // 因此这里用 getObject（同为"类型检查 + 强转"语义，真实 Bukkit 的 getLocation 也是
    // getSerializable → getObject → checkcast 两步）。
    @Override
    public Location getLocation(final String path) {
        return getObject(path, Location.class);
    }

    @Override
    public Location getLocation(final String path, final Location def) {
        return getObject(path, Location.class, def);
    }

    @Override
    public boolean isLocation(final String path) {
        return getObject(path, Location.class) != null;
    }

    // ================================================================ 子节点

    @Override
    public ConfigurationSection getConfigurationSection(final String path) {
        Object value = get(path, null);
        if (value != null) {
            return (value instanceof ConfigurationSection section) ? section : null;
        }
        value = get(path, getDefault(path));
        return (value instanceof ConfigurationSection) ? createSection(path) : null;
    }

    @Override
    public boolean isConfigurationSection(final String path) {
        return get(path) instanceof ConfigurationSection;
    }

    // ================================================================ 注释

    @Override
    public List<String> getComments(final String path) {
        final SectionPathData data = getSectionPathData(path);
        return (data == null) ? Collections.emptyList() : data.getComments();
    }

    @Override
    public List<String> getInlineComments(final String path) {
        final SectionPathData data = getSectionPathData(path);
        return (data == null) ? Collections.emptyList() : data.getInlineComments();
    }

    @Override
    public void setComments(final String path, final List<String> comments) {
        final SectionPathData data = getSectionPathData(path);
        if (data != null) {
            data.setComments(comments);
        }
    }

    @Override
    public void setInlineComments(final String path, final List<String> comments) {
        final SectionPathData data = getSectionPathData(path);
        if (data != null) {
            data.setInlineComments(comments);
        }
    }

    /**
     * 取出 path 对应条目的原始 {@link SectionPathData}（含注释）；不存在返回 null。
     */
    private SectionPathData getSectionPathData(final String path) {
        checkArgument(path != null, "Path cannot be null");
        final Configuration root = getRoot();
        if (root == null) {
            throw new IllegalStateException("Cannot access section without a root");
        }
        final char separator = root.options().pathSeparator();
        int i1 = -1;
        int i2;
        ConfigurationSection node = this;
        while ((i2 = path.indexOf(separator, i1 + 1)) != -1) {
            final String part = path.substring(i1 + 1, i2);
            if (part.isEmpty()) {
                return null;
            }
            node = node.getConfigurationSection(part);
            if (node == null) {
                return null;
            }
            i1 = i2;
        }
        final String key = path.substring(i1 + 1);
        if (node == this) {
            final SectionPathData data = map.get(key);
            return (data != null) ? data : null;
        }
        if (node instanceof MemorySection memoryNode) {
            return memoryNode.getSectionPathData(key);
        }
        return null;
    }

    // ================================================================ 静态路径工具

    public static String createPath(final ConfigurationSection section, final String key) {
        return createPath(section, key, (section == null) ? null : section.getRoot());
    }

    public static String createPath(final ConfigurationSection section, final String key,
                                    final ConfigurationSection relativeTo) {
        checkArgument(section != null, "Cannot create path without a section");
        final Configuration root = section.getRoot();
        if (root == null) {
            throw new IllegalStateException("Cannot create path without a root");
        }
        final char separator = root.options().pathSeparator();
        final StringBuilder builder = new StringBuilder();
        for (ConfigurationSection parent = section;
             (parent != null) && (parent != relativeTo);
             parent = parent.getParent()) {
            if (builder.length() > 0) {
                builder.insert(0, separator);
            }
            builder.insert(0, parent.getName());
        }
        if (key != null && !key.isEmpty()) {
            if (builder.length() > 0) {
                builder.append(separator);
            }
            builder.append(key);
        }
        return builder.toString();
    }

    // ================================================================ 遍历辅助

    protected void mapChildrenKeys(final Set<String> output, final ConfigurationSection section,
                                   final boolean deep) {
        if (section instanceof MemorySection memorySection) {
            for (final Map.Entry<String, SectionPathData> entry : memorySection.map.entrySet()) {
                output.add(createPath(section, entry.getKey(), this));
                if (deep && entry.getValue().getData() instanceof ConfigurationSection subsection) {
                    mapChildrenKeys(output, subsection, deep);
                }
            }
        } else {
            for (final String key : section.getKeys(deep)) {
                output.add(createPath(section, key, this));
            }
        }
    }

    protected void mapChildrenValues(final Map<String, Object> output,
                                     final ConfigurationSection section, final boolean deep) {
        if (section instanceof MemorySection memorySection) {
            for (final Map.Entry<String, SectionPathData> entry : memorySection.map.entrySet()) {
                final String childPath = createPath(section, entry.getKey(), this);
                output.remove(childPath);
                output.put(childPath, entry.getValue().getData());
                if (deep && entry.getValue().getData() instanceof ConfigurationSection subsection) {
                    mapChildrenValues(output, subsection, deep);
                }
            }
        } else {
            for (final Map.Entry<String, Object> entry : section.getValues(deep).entrySet()) {
                output.put(createPath(section, entry.getKey(), this), entry.getValue());
            }
        }
    }

    protected boolean isPrimitiveWrapper(final Object input) {
        return input instanceof Integer || input instanceof Boolean
                || input instanceof Character || input instanceof Byte
                || input instanceof Short || input instanceof Double
                || input instanceof Long || input instanceof Float;
    }

    // ================================================================ 数值转换
    // 不用 org.bukkit.util.NumberConversions（生成壳仍为 UOE）；语义与之一致。

    private static int toInt(final Number number) {
        return (int) Math.floor(number.doubleValue());
    }

    private static long toLong(final Number number) {
        return (long) Math.floor(number.doubleValue());
    }

    private static double toDouble(final Number number) {
        return number.doubleValue();
    }

    // ================================================================ 断言

    private static void checkArgument(final boolean condition, final String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }

    @Override
    public String toString() {
        final Configuration root = getRoot();
        return getClass().getSimpleName() + "[path='" + getCurrentPath() + "', root='"
                + ((root == null) ? null : root.getClass().getSimpleName()) + "']";
    }
}
