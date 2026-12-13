package org.bukkit.configuration;

import java.util.List;
import java.util.Map;
import java.util.Set;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.ComponentDecoder;
import net.kyori.adventure.text.serializer.ComponentEncoder;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.serialization.ConfigurationSerializable;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

/**
 * 配置节点（map 语义，路径用 {@code .} 分隔）。
 *
 * <p>本接口与 Paper API 1.21.11 的 {@code org.bukkit.configuration.ConfigurationSection}
 * 二进制一致：{@link MemorySection} 是功能实现；这些 default 方法（Adventure 富文本）
 * 按 Paper 的真实实现接线，不是桩。
 */
public interface ConfigurationSection {

    Set<String> getKeys(boolean deep);

    Map<String, Object> getValues(boolean deep);

    boolean contains(String path);

    boolean contains(String path, boolean ignoreDefault);

    boolean isSet(String path);

    String getCurrentPath();

    String getName();

    Configuration getRoot();

    ConfigurationSection getParent();

    Object get(String path);

    Object get(String path, Object def);

    void set(String path, Object value);

    ConfigurationSection createSection(String path);

    ConfigurationSection createSection(String path, Map<?, ?> map);

    String getString(String path);

    String getString(String path, String def);

    boolean isString(String path);

    int getInt(String path);

    int getInt(String path, int def);

    boolean isInt(String path);

    boolean getBoolean(String path);

    boolean getBoolean(String path, boolean def);

    boolean isBoolean(String path);

    double getDouble(String path);

    double getDouble(String path, double def);

    boolean isDouble(String path);

    long getLong(String path);

    long getLong(String path, long def);

    boolean isLong(String path);

    List<?> getList(String path);

    List<?> getList(String path, List<?> def);

    boolean isList(String path);

    List<String> getStringList(String path);

    List<Integer> getIntegerList(String path);

    List<Boolean> getBooleanList(String path);

    List<Double> getDoubleList(String path);

    List<Float> getFloatList(String path);

    List<Long> getLongList(String path);

    List<Byte> getByteList(String path);

    List<Character> getCharacterList(String path);

    List<Short> getShortList(String path);

    List<Map<?, ?>> getMapList(String path);

    <T> T getObject(String path, Class<T> clazz);

    <T> T getObject(String path, Class<T> clazz, T def);

    <T extends ConfigurationSerializable> T getSerializable(String path, Class<T> clazz);

    <T extends ConfigurationSerializable> T getSerializable(String path, Class<T> clazz, T def);

    Vector getVector(String path);

    Vector getVector(String path, Vector def);

    boolean isVector(String path);

    OfflinePlayer getOfflinePlayer(String path);

    OfflinePlayer getOfflinePlayer(String path, OfflinePlayer def);

    boolean isOfflinePlayer(String path);

    ItemStack getItemStack(String path);

    ItemStack getItemStack(String path, ItemStack def);

    boolean isItemStack(String path);

    Color getColor(String path);

    Color getColor(String path, Color def);

    boolean isColor(String path);

    Location getLocation(String path);

    Location getLocation(String path, Location def);

    boolean isLocation(String path);

    ConfigurationSection getConfigurationSection(String path);

    boolean isConfigurationSection(String path);

    ConfigurationSection getDefaultSection();

    void addDefault(String path, Object value);

    List<String> getComments(String path);

    List<String> getInlineComments(String path);

    void setComments(String path, List<String> comments);

    void setInlineComments(String path, List<String> comments);

    // ---------------------------------------------------------------- Adventure 富文本
    // Paper 1.21 的真实 default 实现（MiniMessage 解码/编码），非桩。

    default Component getRichMessage(final String path) {
        return this.getRichMessage(path, null);
    }

    default Component getRichMessage(final String path, final Component def) {
        return this.getComponent(path, MiniMessage.miniMessage(), def);
    }

    default void setRichMessage(final String path, final Component value) {
        this.setComponent(path, MiniMessage.miniMessage(), value);
    }

    default <C extends Component> C getComponent(final String path,
                                                 final ComponentDecoder<? super String, C> decoder) {
        return this.getComponent(path, decoder, null);
    }

    default <C extends Component> C getComponent(final String path,
                                                 final ComponentDecoder<? super String, C> decoder,
                                                 final C def) {
        if (decoder == null) {
            throw new NullPointerException("decoder");
        }
        final String value = this.getString(path);
        return decoder.deserializeOr(value, def);
    }

    default <C extends Component> void setComponent(final String path,
                                                    final ComponentEncoder<C, String> encoder,
                                                    final C value) {
        if (encoder == null) {
            throw new NullPointerException("encoder");
        }
        this.set(path, encoder.serializeOrNull(value));
    }
}
