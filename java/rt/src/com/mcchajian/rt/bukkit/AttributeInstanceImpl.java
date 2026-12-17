package com.mcchajian.rt.bukkit;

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
 * <p><b>数据源</b>：35 个原版属性的默认值 / 上下限 / 网络注册表 id（与客户端/Paper 1.21.11
 * {@code Attributes} 注册序一致：6=block_interaction_range、10=entity_interaction_range、
 * 19=max_health、22=movement_speed，与既有 join 属性包交叉核对）。{@code movement_speed} 默认值
 * 取本运行时 join 属性包实际下发的 {@code (double) 0.1F}（0.10000000149011612），保持
 * {@code /attribute get} 与客户端已收到值一致（注：Paper jar 的 spigot 配置实参为 0.7，本运行时
 * join 基线是 0.1f，二者不一致时以运行时已下发值为准）。
 *
 * <p><b>数值语义（vanilla {@code AttributeInstance#calculateValue}）</b>：
 * {@code value = base}；先叠加所有 {@code add_value}（+amount）；再叠加所有
 * {@code add_multiplied_base}（+ base*amount）；最后乘所有 {@code add_multiplied_total}（*(1+amount)）。
 *
 * <p><b>服务端真实效果</b>：{@code max_health} 直接驱动 {@link McPlayer#getMaxHealth()} /
 * {@code heal} 上限 / 降低上限时钳制当前血量并经 {@code Set Health(0x66)} 同步；其余属性值经
 * {@code UpdateAttributes(0x81)} 真实下发到该玩家连接（客户端据此更新 HUD/交互距离/移动速度等）。
 * 本运行时的服务端移动/攻击/交互校验暂不读取这些属性（除 max_health 外），见审计文档边界说明。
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

    private static void def(final String name, final int networkId, final double defaultValue,
                            final double min, final double max) {
        final Attribute attr = Attribute.getAttribute(name);
        if (attr == null) {
            throw new IllegalStateException("Attribute shim missing: " + name);
        }
        SPECS.put(attr, new Spec(attr, "minecraft:" + name, networkId, defaultValue, min, max));
    }

    static {
        // 顺序 = 1.21.11 Attributes 注册序（网络 attribute id）；默认值/上下限来自
        // reference/mcdata/attributes.json（客户端 jar 导出），movement_speed 例外见类注释。
        def("armor", 0, 0.0, 0.0, 30.0);
        def("armor_toughness", 1, 0.0, 0.0, 20.0);
        def("attack_damage", 2, 2.0, 0.0, 2048.0);
        def("attack_knockback", 3, 0.0, 0.0, 5.0);
        def("attack_speed", 4, 4.0, 0.0, 1024.0);
        def("block_break_speed", 5, 1.0, 0.0, 1024.0);
        def("block_interaction_range", 6, 4.5, 0.0, 64.0);
        def("burning_time", 7, 1.0, 0.0, 1024.0);
        def("camera_distance", 8, 4.0, 0.0, 32.0);
        def("explosion_knockback_resistance", 9, 0.0, 0.0, 1.0);
        def("entity_interaction_range", 10, 3.0, 0.0, 64.0);
        def("fall_damage_multiplier", 11, 1.0, 0.0, 100.0);
        def("flying_speed", 12, 0.4, 0.0, 1024.0);
        def("follow_range", 13, 32.0, 0.0, 2048.0);
        def("gravity", 14, 0.08, -1.0, 1.0);
        def("jump_strength", 15, 0.41999998688697815, 0.0, 32.0);
        def("knockback_resistance", 16, 0.0, 0.0, 1.0);
        def("luck", 17, 0.0, -1024.0, 1024.0);
        def("max_absorption", 18, 0.0, 0.0, 2048.0);
        def("max_health", 19, 20.0, 1.0, 1024.0);
        def("mining_efficiency", 20, 0.0, 0.0, 1024.0);
        def("movement_efficiency", 21, 0.0, 0.0, 1.0);
        // 与 join 属性包下发的 (double) 0.1F 一致（见类注释）。
        def("movement_speed", 22, (double) 0.1F, 0.0, 1024.0);
        def("oxygen_bonus", 23, 0.0, 0.0, 1024.0);
        def("safe_fall_distance", 24, 3.0, -1024.0, 1024.0);
        def("scale", 25, 1.0, 0.0625, 16.0);
        def("sneaking_speed", 26, 0.3, 0.0, 1.0);
        def("spawn_reinforcements", 27, 0.0, 0.0, 1.0);
        def("step_height", 28, 0.6, 0.0, 10.0);
        def("submerged_mining_speed", 29, 0.2, 0.0, 20.0);
        def("sweeping_damage_ratio", 30, 0.0, 0.0, 1.0);
        def("tempt_range", 31, 10.0, 0.0, 2048.0);
        def("water_movement_efficiency", 32, 0.0, 0.0, 1.0);
        def("waypoint_transmit_range", 33, 0.0, 0.0, 60000000.0);
        def("waypoint_receive_range", 34, 0.0, 0.0, 60000000.0);
    }

    private final McPlayer owner;
    private final Attribute attribute;
    private final Spec spec;
    private double baseValue;
    /** modifier identifier（namespaced key 字符串） -> modifier。 */
    private final Map<String, AttributeModifier> modifiers = new LinkedHashMap<String, AttributeModifier>();

    AttributeInstanceImpl(final McPlayer owner, final Attribute attribute) {
        this.owner = owner;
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
            for (final AttributeModifier mod : mods) {
                if (mod != null && mod.getOperation() == AttributeModifier.Operation.ADD_SCALAR) {
                    value += base * mod.getAmount();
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
        final double clamped = Math.max(spec.min, Math.min(spec.max, value));
        if (Double.compare(clamped, baseValue) == 0) {
            return;
        }
        baseValue = clamped;
        owner.onAttributeChanged(this);
    }

    @Override
    public double getValue() {
        return computeValue(baseValue, modifiers.values());
    }

    @Override
    public double getDefaultValue() {
        return spec.defaultValue;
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
            owner.onAttributeChanged(this);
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
            owner.onAttributeChanged(this);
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
        owner.onAttributeChanged(this);
    }

    @Override
    public void addTransientModifier(final AttributeModifier modifier) {
        if (modifier == null) {
            throw new IllegalArgumentException("modifier must not be null");
        }
        if (!Double.isFinite(modifier.getAmount())) {
            throw new IllegalArgumentException("Invalid modifier amount: " + modifier.getAmount());
        }
        // 本运行时无持久化 modifier 概念：transient 与普通 modifier 同样参与计算（替换同 key）。
        modifiers.put(modifierKeyString(modifier), modifier);
        owner.onAttributeChanged(this);
    }

    @Override
    public void removeModifier(final AttributeModifier modifier) {
        if (modifier == null) {
            return;
        }
        final String key = modifierKeyString(modifier);
        if (modifiers.remove(key) != null) {
            owner.onAttributeChanged(this);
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
