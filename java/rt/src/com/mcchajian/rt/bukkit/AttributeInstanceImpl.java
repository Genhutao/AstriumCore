package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.entity.EntityDefaults;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import net.kyori.adventure.key.Key;

import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;

/**
 * 玩家属性真实实现（{@link AttributeInstance}）——直连 {@code /attribute} 与
 * {@code ClientboundUpdateAttributes(0x81)} 协议下发。
 *
 * <p>网络 ID、范围、属性定义的默认值和玩家初始值从同一注册表导入。
 * 乘基数前先累加固定值，所有修正计算完成后再按属性范围限制最终数值。
 */
public final class AttributeInstanceImpl implements AttributeInstance {

    /** 单个属性的静态规格（默认值/上下限/网络注册表 id）。 */
    public static final class Spec {
        public final Attribute attribute;
        public final String key;
        public final int networkId;
        public final double defaultValue;
        public final double min;
        public final double max;

        Spec(final Attribute attribute, final String key, final int networkId,
             final double defaultValue, final double min, final double max) {
            this.attribute = attribute;
            this.key = key;
            this.networkId = networkId;
            this.defaultValue = defaultValue;
            this.min = min;
            this.max = max;
        }
    }

    private static final Map<Attribute, Spec> SPECS = new java.util.LinkedHashMap<Attribute, Spec>();

    static {
        var player = org.bukkit.entity.EntityType.PLAYER.getDefaultAttributes();
        for (Attribute attribute : Attribute.values()) {
            String key = attribute.getKey().getKey();
            EntityDefaults.Definition definition = EntityDefaults.definition(key);
            AttributeInstance initial = player.getAttribute(attribute);
            double base = initial == null ? definition.fallback() : initial.getBaseValue();
            SPECS.put(attribute, new Spec(attribute, "minecraft:" + key, definition.id(),
                    base, definition.min(), definition.max()));
        }
    }

    private final java.util.function.Consumer<AttributeInstanceImpl> listener;
    private final Attribute attribute;
    private final Spec spec;
    private double baseValue;
    /** modifier identifier（namespaced key 字符串） -> modifier。 */
    private final Map<String, AttributeModifier> modifiers = new LinkedHashMap<String, AttributeModifier>();

    AttributeInstanceImpl(final McPlayer owner, final Attribute attribute) {
        this(attribute, owner::onAttributeChanged);
    }

    AttributeInstanceImpl(final Attribute attribute,
                          final java.util.function.Consumer<AttributeInstanceImpl> listener) {
        this.listener = java.util.Objects.requireNonNull(listener, "listener");
        this.attribute = attribute;
        this.spec = SPECS.get(attribute);
        if (this.spec == null) {
            throw new IllegalArgumentException("Unsupported attribute: " + attribute);
        }
        this.baseValue = spec.defaultValue;
    }

    // ------------------------------------------------------------ 静态查询（命令/自测用）

    /** 该属性是否受支持（35 个原版属性）。 */
    public static boolean isSupported(final Attribute attribute) {
        return attribute != null && SPECS.containsKey(attribute);
    }

    public static Spec spec(final Attribute attribute) {
        return attribute == null ? null : SPECS.get(attribute);
    }

    /** 网络 attribute id（0..34）；不支持返回 -1。 */
    public static int networkId(final Attribute attribute) {
        final Spec s = spec(attribute);
        return s == null ? -1 : s.networkId;
    }

    public static double defaultValue(final Attribute attribute) {
        final Spec s = spec(attribute);
        return s == null ? 0.0 : s.defaultValue;
    }

    /**
     * 解析属性 token：接受 {@code max_health}、{@code minecraft:max_health}、
     * {@code minecraft:generic.max_health}、{@code minecraft:player.max_health}（大小写不敏感）。
     *
     * @return 属性；未知/非法返回 null
     */
    public static Attribute parseAttribute(final String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        final int colon = s.indexOf(':');
        if (colon >= 0) {
            final String ns = s.substring(0, colon);
            if (!"minecraft".equals(ns)) {
                return null;
            }
            s = s.substring(colon + 1);
        }
        if (s.startsWith("generic.")) {
            s = s.substring("generic.".length());
        } else if (s.startsWith("player.")) {
            s = s.substring("player.".length());
        }
        return Attribute.getAttribute(s);
    }

    /** 计算属性值（vanilla 公式；自测直接调用）。 */
    public static double computeValue(final double base,
                                      final Collection<AttributeModifier> mods) {
        double value = base;
        if (mods != null) {
            for (final AttributeModifier mod : mods) {
                if (mod != null && mod.getOperation() == AttributeModifier.Operation.ADD_NUMBER) {
                    value += mod.getAmount();
                }
            }
            final double adjustedBase = value;
            for (final AttributeModifier mod : mods) {
                if (mod != null && mod.getOperation() == AttributeModifier.Operation.ADD_SCALAR) {
                    value += adjustedBase * mod.getAmount();
                }
            }
            for (final AttributeModifier mod : mods) {
                if (mod != null && mod.getOperation() == AttributeModifier.Operation.MULTIPLY_SCALAR_1) {
                    value *= 1.0d + mod.getAmount();
                }
            }
        }
        return value;
    }

    /** modifier 的协议标识：namespaced key（无 key 时由 UUID 派生，保持稳定）。 */
    public static String modifierKeyString(final AttributeModifier mod) {
        if (mod == null) {
            return "";
        }
        final NamespacedKey key = mod.getKey();
        if (key != null) {
            return key.toString();
        }
        return "minecraft:" + mod.getUniqueId();
    }

    // ------------------------------------------------------------ AttributeInstance

    @Override
    public Attribute getAttribute() {
        return attribute;
    }

    @Override
    public double getBaseValue() {
        return baseValue;
    }

    @Override
    public void setBaseValue(final double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            throw new IllegalArgumentException("Invalid attribute base value: " + value);
        }
        if (Double.compare(value, baseValue) == 0) return;
        baseValue = value;
        listener.accept(this);
    }

    @Override
    public double getValue() {
        double value = modifiers.isEmpty() ? baseValue : computeValue(baseValue, modifiers.values());
        // Preserve negative zero when the lower bound is +0.0 (NMS Mth.clamp).
        return Double.isNaN(value) || value < spec.min ? spec.min : Math.min(value, spec.max);
    }

    @Override
    public double getDefaultValue() {
        return EntityDefaults.definition(attribute.getKey().getKey()).fallback();
    }

    @Override
    public Collection<AttributeModifier> getModifiers() {
        return Collections.unmodifiableList(new ArrayList<AttributeModifier>(modifiers.values()));
    }

    @Override
    public AttributeModifier getModifier(final Key key) {
        if (key == null) {
            return null;
        }
        return modifiers.get(key.asString());
    }

    @Override
    public void removeModifier(final Key key) {
        if (key == null) {
            return;
        }
        if (modifiers.remove(key.asString()) != null) {
            listener.accept(this);
        }
    }

    @Override
    public AttributeModifier getModifier(final UUID uuid) {
        if (uuid == null) {
            return null;
        }
        for (final AttributeModifier mod : modifiers.values()) {
            if (uuid.equals(mod.getUniqueId())) {
                return mod;
            }
        }
        return null;
    }

    @Override
    public void removeModifier(final UUID uuid) {
        if (uuid == null) {
            return;
        }
        String found = null;
        for (final Map.Entry<String, AttributeModifier> e : modifiers.entrySet()) {
            if (uuid.equals(e.getValue().getUniqueId())) {
                found = e.getKey();
                break;
            }
        }
        if (found != null && modifiers.remove(found) != null) {
            listener.accept(this);
        }
    }

    @Override
    public void addModifier(final AttributeModifier modifier) {
        if (modifier == null) {
            throw new IllegalArgumentException("modifier must not be null");
        }
        if (!Double.isFinite(modifier.getAmount())) {
            throw new IllegalArgumentException("Invalid modifier amount: " + modifier.getAmount());
        }
        final String key = modifierKeyString(modifier);
        if (modifiers.containsKey(key)) {
            throw new IllegalArgumentException("Modifier " + key + " is already present");
        }
        modifiers.put(key, modifier);
        listener.accept(this);
    }

    @Override
    public void addTransientModifier(final AttributeModifier modifier) {
        addModifier(modifier);
    }

    @Override
    public void removeModifier(final AttributeModifier modifier) {
        if (modifier == null) {
            return;
        }
        final String key = modifierKeyString(modifier);
        if (modifiers.remove(key) != null) {
            listener.accept(this);
        }
    }

    // ------------------------------------------------------------ 包内辅助

    /** 当前 modifier 列表（按 identifier 排序的稳定快照，供发包/诊断）。 */
    public List<AttributeModifier> modifierList() {
        return new ArrayList<AttributeModifier>(modifiers.values());
    }

    Spec spec() {
        return spec;
    }

    /** 直接复位 base 到默认值并通知（/attribute base reset 用）。 */
    public void resetBase() {
        setBaseValue(spec.defaultValue);
    }

    /** 供 /attribute modifier add 使用：按 identifier 查重（先查再 add，报错文案更精确）。 */
    public boolean hasModifierKey(final String id) {
        return modifiers.containsKey(id);
    }
}
