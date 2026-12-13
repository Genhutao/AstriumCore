// ============================================================================
//  org.bukkit.attribute.AttributeModifier —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名与 paper-api 完全一致（6 个构造器 + 7 个 getter + serialize/deserialize +
//  equals/hashCode/toString + Operation 枚举）；实现逐方法对照 paper-api 字节码。
//  数据来源：NamespacedKey（手写真实类）+ EquipmentSlotGroup（手写真实类）。
// ============================================================================
package org.bukkit.attribute;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import org.bukkit.NamespacedKey;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.util.NumberConversions;

/**
 * 属性修饰符——<b>真实实现</b>（生成壳 13 个方法全部 UOE）。
 *
 * <p>1.21 起修饰符以 {@link NamespacedKey} 标识：{@link #getUniqueId()} 在 key 形如
 * {@code minecraft:<uuid>} 时还原原 UUID，否则 {@code UUID.nameUUIDFromBytes(key)}（与
 * paper-api 字节码同算法）；旧 {@link UUID} 构造器把 UUID 字符串作为 key。
 */
public class AttributeModifier implements org.bukkit.configuration.serialization.ConfigurationSerializable,
        org.bukkit.Keyed {

    private static final Pattern UUID_PATTERN =
            Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    private final NamespacedKey key;
    private final double amount;
    private final AttributeModifier.Operation operation;
    private final EquipmentSlotGroup slot;

    public AttributeModifier(final String name, final double amount,
                             final AttributeModifier.Operation operation) {
        this(UUID.randomUUID(), name, amount, operation);
    }

    public AttributeModifier(final UUID uuid, final String name, final double amount,
                             final AttributeModifier.Operation operation) {
        this(uuid, name, amount, operation, (EquipmentSlot) null);
    }

    public AttributeModifier(final UUID uuid, final String name, final double amount,
                             final AttributeModifier.Operation operation,
                             final EquipmentSlot slot) {
        this(uuid, name, amount, operation,
                slot == null ? EquipmentSlotGroup.ANY : slot.getGroup());
    }

    public AttributeModifier(final UUID uuid, final String name, final double amount,
                             final AttributeModifier.Operation operation,
                             final EquipmentSlotGroup slot) {
        this(NamespacedKey.fromString(uuid.toString()), amount, operation, slot);
    }

    public AttributeModifier(final NamespacedKey key, final double amount,
                             final AttributeModifier.Operation operation) {
        this(key, amount, operation, EquipmentSlotGroup.ANY);
    }

    public AttributeModifier(final NamespacedKey key, final double amount,
                             final AttributeModifier.Operation operation,
                             final EquipmentSlotGroup slot) {
        com.google.common.base.Preconditions.checkArgument(key != null, "Key cannot be null");
        com.google.common.base.Preconditions.checkArgument(operation != null,
                "Operation cannot be null");
        com.google.common.base.Preconditions.checkArgument(slot != null,
                "EquipmentSlotGroup cannot be null");
        this.key = key;
        this.amount = amount;
        this.operation = operation;
        this.slot = slot;
    }

    /** 旧 API：从 key 还原 UUID（minecraft:<uuid> 直接解析，否则按 key 名派生）。 */
    public UUID getUniqueId() {
        final NamespacedKey namespacedKey = getKey();
        if ("minecraft".equals(namespacedKey.getNamespace())) {
            final String rawKey = namespacedKey.getKey();
            if (rawKey.length() == 36 && UUID_PATTERN.matcher(rawKey).matches()) {
                return UUID.fromString(rawKey);
            }
        }
        return UUID.nameUUIDFromBytes(namespacedKey.toString().getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public NamespacedKey getKey() {
        return key;
    }

    public String getName() {
        return key.getKey();
    }

    public double getAmount() {
        return amount;
    }

    public AttributeModifier.Operation getOperation() {
        return operation;
    }

    public EquipmentSlot getSlot() {
        return slot == EquipmentSlotGroup.ANY ? null : slot.getExample();
    }

    public EquipmentSlotGroup getSlotGroup() {
        return slot;
    }

    @Override
    public Map<String, Object> serialize() {
        final Map<String, Object> result = new HashMap<>();
        result.put("key", key.toString());
        result.put("operation", operation.ordinal());
        result.put("amount", amount);
        if (slot != null && slot != EquipmentSlotGroup.ANY) {
            result.put("slot", slot.toString());
        }
        return result;
    }

    @Override
    public boolean equals(final Object obj) {
        if (!(obj instanceof AttributeModifier)) {
            return false;
        }
        final AttributeModifier other = (AttributeModifier) obj;
        final boolean slotMatches = (slot == null)
                ? other.slot == null
                : slot == other.slot;
        return key.equals(other.key) && amount == other.amount
                && operation == other.operation && slotMatches;
    }

    @Override
    public int hashCode() {
        int hash = 5;
        hash = 17 * hash + Objects.hashCode(key);
        hash = 17 * hash + (int) (Double.doubleToLongBits(amount)
                ^ (Double.doubleToLongBits(amount) >>> 32));
        hash = 17 * hash + Objects.hashCode(operation);
        hash = 17 * hash + Objects.hashCode(slot);
        return hash;
    }

    @Override
    public String toString() {
        return "AttributeModifier{key=" + key.toString()
                + ", operation=" + operation.name()
                + ", amount=" + amount
                + ", slot=" + (slot == null ? "" : slot.toString()) + '}';
    }

    @SuppressWarnings("unchecked")
    public static AttributeModifier deserialize(final Map<String, Object> args) {
        final NamespacedKey key;
        if (args.containsKey("uuid")) {
            key = NamespacedKey.fromString((String) args.get("uuid"));
        } else {
            key = NamespacedKey.fromString((String) args.get("key"));
        }
        if (args.containsKey("slot")) {
            EquipmentSlotGroup slot = EquipmentSlotGroup.getByName(
                    args.get("slot").toString().toLowerCase(Locale.ROOT));
            if (slot == null) {
                slot = EquipmentSlotGroup.ANY;
                final EquipmentSlot legacySlot =
                        EquipmentSlot.valueOf(args.get("slot").toString().toUpperCase(Locale.ROOT));
                if (legacySlot != null) {
                    slot = legacySlot.getGroup();
                }
            }
            return new AttributeModifier(key, NumberConversions.toDouble(args.get("amount")),
                    AttributeModifier.Operation.values()[NumberConversions.toInt(args.get("operation"))],
                    slot);
        }
        return new AttributeModifier(key, NumberConversions.toDouble(args.get("amount")),
                AttributeModifier.Operation.values()[NumberConversions.toInt(args.get("operation"))],
                EquipmentSlotGroup.ANY);
    }

    /** 运算方式（与原版 AttributeModifier.Operation 一致）。 */
    public enum Operation {
        ADD_NUMBER,
        ADD_SCALAR,
        MULTIPLY_SCALAR_1;
    }
}
