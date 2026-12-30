package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.bukkit.AttributeInstanceImpl;

/**
 * {@code /attribute <target> <attribute> <get|base|modifier> ...} —— 玩家属性命令。
 *
 * <p><b>原版 1.21.11 语法与文案对齐（Paper {@code AttributeCommand} + en_us.json）</b>：
 * <ul>
 *   <li>{@code get [scale]} / {@code base get [scale]} / {@code base set <value>} / {@code base reset}；</li>
 *   <li>{@code modifier add <id> <value> <add_value|add_multiplied_base|add_multiplied_total>} /
 *       {@code modifier remove <id>} / {@code modifier value get <id> [scale]}；</li>
 *   <li>{@code <id>} 为 namespaced key（如 {@code minecraft:test}；缺命名空间补 {@code minecraft:}）；</li>
 *   <li>成功/失败文案逐条取自原版 en_us（如 {@code The value of attribute %s for entity %s is %s}、
 *       {@code Modifier %s is already present on attribute %s for entity %s}）。</li>
 * </ul>
 *
 * <p><b>真实实现</b>：{@link AttributeInstanceImpl}（base + 修饰符，vanilla 计算式）；每次变更经
 * {@code ClientboundUpdateAttributes(0x81)} 真实下发给目标玩家（base + modifiers；客户端更新
 * HUD/交互距离/移动速度等），{@code max_health} 额外真实驱动 {@link Player#getMaxHealth()} /
 * 治疗上限，并在上限降到当前血量以下时钳制血量并发送 {@code Set Health(0x66)}。
 *
 * <p>目标由本运行时的玩家选择器层解析（仅在线玩家；{@code @e}/生物目标明确报错）。
 * 权限：{@code minecraft.command.attribute}（默认 OP）。
 */
public final class AttributeCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "attribute";
    }

    @Override
    public String permission() {
        return "minecraft.command.attribute";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/attribute <target> <attribute> <get [scale]|base <get [scale]|set <value>|reset>"
                + "|modifier <add <id> <value> <operation>|remove <id>|value get <id> [scale]>>";
    }

    @Override
    public String description() {
        return "玩家属性查询/基础值/修饰符（真实属性状态 + UpdateAttributes 0x81 下发）";
    }

    /** 解析单个在线玩家目标；失败返回错误文本，成功写入 out[0] 并返回 null。 */
    private static String resolveTarget(final CommandSender sender, final String token,
                                        final Player[] out) {
        final List<Player> found;
        try {
            found = CommandSupport.playerTargets(sender, token);
        } catch (IllegalArgumentException ex) {
            return ex.getMessage();
        }
        if (found.isEmpty()) {
            return token.startsWith("@") ? "No players matched: " + token
                    : "Player not found: " + token;
        }
        if (found.size() > 1) {
            return token + " is not a valid entity for this command (got " + found.size()
                    + " players; mob/entity selectors are not supported by this runtime's"
                    + " selector layer)";
        }
        out[0] = found.get(0);
        return null;
    }

    private static String attrKey(final Attribute attr) {
        return AttributeInstanceImpl.spec(attr).key;
    }

    private static String fmt(final double value) {
        // 原版把 Double 直接交给 Component 翻译参数（String.valueOf 语义）。
        return Double.toString(value);
    }

    private static Double parseFinite(final String token) {
        final Double parsed = CommandSupport.parseDouble(token);
        if (parsed == null || !Double.isFinite(parsed.doubleValue())) {
            return null;
        }
        return parsed;
    }

    /** 规范化 modifier id 为 namespaced key；非法返回 null。 */
    static String normalizeModifierId(final String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) {
            return null;
        }
        if (s.indexOf(':') < 0) {
            s = "minecraft:" + s;
        }
        if (!s.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) {
            return null;
        }
        return s;
    }

    private static AttributeModifier.Operation parseOperation(final String token) {
        switch (token.toLowerCase(Locale.ROOT)) {
            case "add_value":
                return AttributeModifier.Operation.ADD_NUMBER;
            case "add_multiplied_base":
                return AttributeModifier.Operation.ADD_SCALAR;
            case "add_multiplied_total":
                return AttributeModifier.Operation.MULTIPLY_SCALAR_1;
            default:
                return null;
        }
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length < 3) {
            return CommandSupport.usage(sender, this);
        }
        final Player[] targetBox = new Player[1];
        final String targetError = resolveTarget(sender, args[0], targetBox);
        if (targetError != null) {
            return CommandSupport.error(sender, targetError);
        }
        final Player target = targetBox[0];
        final Attribute attr = AttributeInstanceImpl.parseAttribute(args[1]);
        if (attr == null) {
            return CommandSupport.error(sender, "Unknown attribute: " + args[1]);
        }
        final AttributeInstanceImpl instance;
        try {
            instance = (AttributeInstanceImpl) target.getAttribute(attr);
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Attribute system unavailable for "
                    + target.getName() + ": " + ex.getMessage());
        }
        if (instance == null) {
            return CommandSupport.error(sender, "Entity " + target.getName()
                    + " has no attribute " + attrKey(attr));
        }
        final String key = attrKey(attr);
        final String name = target.getName();
        final String action = args[2].toLowerCase(Locale.ROOT);
        switch (action) {
            case "get":
                return getValue(sender, instance, key, name, args, 3);
            case "base":
                return base(sender, instance, key, name, args);
            case "modifier":
                return modifier(sender, instance, key, name, args);
            default:
                return CommandSupport.error(sender, "Unknown attribute action: " + args[2]
                        + " (expected get, base, or modifier).");
        }
    }

    private boolean getValue(final CommandSender sender, final AttributeInstanceImpl instance,
                             final String key, final String name, final String[] args,
                             final int offset) {
        if (args.length > offset + 1) {
            return CommandSupport.usage(sender, this);
        }
        double scale = 1.0d;
        if (args.length == offset + 1) {
            final Double parsed = parseFinite(args[offset]);
            if (parsed == null) {
                return CommandSupport.error(sender, "Invalid scale: " + args[offset]);
            }
            scale = parsed.doubleValue();
        }
        CommandSupport.send(sender, "The value of attribute " + key + " for entity " + name
                + " is " + fmt(instance.getValue() * scale));
        return true;
    }

    private boolean base(final CommandSender sender, final AttributeInstanceImpl instance,
                         final String key, final String name, final String[] args) {
        if (args.length < 4) {
            return CommandSupport.usage(sender, this);
        }
        final String sub = args[3].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "get": {
                if (args.length > 5) {
                    return CommandSupport.usage(sender, this);
                }
                double scale = 1.0d;
                if (args.length == 5) {
                    final Double parsed = parseFinite(args[4]);
                    if (parsed == null) {
                        return CommandSupport.error(sender, "Invalid scale: " + args[4]);
                    }
                    scale = parsed.doubleValue();
                }
                CommandSupport.send(sender, "The base value of attribute " + key
                        + " for entity " + name + " is " + fmt(instance.getBaseValue() * scale));
                return true;
            }
            case "set": {
                if (args.length != 5) {
                    return CommandSupport.usage(sender, this);
                }
                final Double value = parseFinite(args[4]);
                if (value == null) {
                    return CommandSupport.error(sender, "Invalid value: " + args[4]);
                }
                instance.setBaseValue(value.doubleValue());
                CommandSupport.send(sender, "The base value for attribute " + key
                        + " for entity " + name + " set to " + fmt(instance.getBaseValue()));
                return true;
            }
            case "reset": {
                if (args.length != 4) {
                    return CommandSupport.usage(sender, this);
                }
                instance.resetBase();
                CommandSupport.send(sender, "The base value for attribute " + key
                        + " for entity " + name + " reset to default "
                        + fmt(instance.getDefaultValue()));
                return true;
            }
            default:
                return CommandSupport.error(sender, "Unknown base action: " + args[3]
                        + " (expected get, set, or reset).");
        }
    }

    private boolean modifier(final CommandSender sender, final AttributeInstanceImpl instance,
                             final String key, final String name, final String[] args) {
        if (args.length < 4) {
            return CommandSupport.usage(sender, this);
        }
        final String sub = args[3].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "add": {
                if (args.length != 7) {
                    return CommandSupport.usage(sender, this);
                }
                final String id = normalizeModifierId(args[4]);
                if (id == null) {
                    return CommandSupport.error(sender, "Invalid modifier id: " + args[4]
                            + " (expected namespaced id like minecraft:test)");
                }
                final Double value = parseFinite(args[5]);
                if (value == null) {
                    return CommandSupport.error(sender, "Invalid modifier value: " + args[5]);
                }
                final AttributeModifier.Operation op = parseOperation(args[6]);
                if (op == null) {
                    return CommandSupport.error(sender, "Invalid operation: " + args[6]
                            + " (expected add_value, add_multiplied_base, or add_multiplied_total)");
                }
                if (instance.hasModifierKey(id)) {
                    return CommandSupport.error(sender, "Modifier " + id
                            + " is already present on attribute " + key + " for entity " + name);
                }
                final NamespacedKey nsKey;
                try {
                    nsKey = NamespacedKey.fromString(id);
                } catch (RuntimeException ex) {
                    return CommandSupport.error(sender, "Invalid modifier id: " + id);
                }
                if (nsKey == null) {
                    return CommandSupport.error(sender, "Invalid modifier id: " + id);
                }
                try {
                    instance.addModifier(new AttributeModifier(nsKey, value.doubleValue(), op));
                } catch (IllegalArgumentException ex) {
                    return CommandSupport.error(sender, "Could not add modifier " + id + ": "
                            + ex.getMessage());
                }
                CommandSupport.send(sender, "Added modifier " + id + " to attribute " + key
                        + " for entity " + name);
                return true;
            }
            case "remove": {
                if (args.length != 5) {
                    return CommandSupport.usage(sender, this);
                }
                final String id = normalizeModifierId(args[4]);
                if (id == null) {
                    return CommandSupport.error(sender, "Invalid modifier id: " + args[4]
                            + " (expected namespaced id like minecraft:test)");
                }
                if (!instance.hasModifierKey(id)) {
                    return CommandSupport.error(sender, "Attribute " + key + " for entity "
                            + name + " has no modifier " + id);
                }
                final NamespacedKey nsKey;
                try {
                    nsKey = NamespacedKey.fromString(id);
                } catch (RuntimeException ex) {
                    return CommandSupport.error(sender, "Invalid modifier id: " + id);
                }
                instance.removeModifier(nsKey);
                CommandSupport.send(sender, "Removed modifier " + id + " from attribute " + key
                        + " for entity " + name);
                return true;
            }
            case "value": {
                if (args.length < 6 || !"get".equalsIgnoreCase(args[4])
                        || args.length > 7) {
                    return CommandSupport.usage(sender, this);
                }
                final String id = normalizeModifierId(args[5]);
                if (id == null) {
                    return CommandSupport.error(sender, "Invalid modifier id: " + args[5]
                            + " (expected namespaced id like minecraft:test)");
                }
                final AttributeModifier mod = instance.getModifier(
                        net.kyori.adventure.key.Key.key(id));
                if (mod == null) {
                    return CommandSupport.error(sender, "Attribute " + key + " for entity "
                            + name + " has no modifier " + id);
                }
                double scale = 1.0d;
                if (args.length == 7) {
                    final Double parsed = parseFinite(args[6]);
                    if (parsed == null) {
                        return CommandSupport.error(sender, "Invalid scale: " + args[6]);
                    }
                    scale = parsed.doubleValue();
                }
                CommandSupport.send(sender, "The value of modifier " + id + " on attribute "
                        + key + " for entity " + name + " is " + fmt(mod.getAmount() * scale));
                return true;
            }
            default:
                return CommandSupport.error(sender, "Unknown modifier action: " + args[3]
                        + " (expected add, remove, or value).");
        }
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length <= 1) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        if (args.length == 2) {
            final List<String> out = new ArrayList<String>();
            final String prefix = args[1] == null ? "" : args[1].toLowerCase(Locale.ROOT);
            for (final Attribute attr : Attribute.values()) {
                final String key = attrKey(attr);
                if (key.startsWith(prefix) || attr.getKey().getKey().startsWith(prefix)) {
                    out.add(key);
                }
            }
            return out;
        }
        if (args.length == 3) {
            return List.of("get", "base", "modifier");
        }
        if (args.length == 4) {
            switch (args[2].toLowerCase(Locale.ROOT)) {
                case "base":
                    return List.of("get", "set", "reset");
                case "modifier":
                    return List.of("add", "remove", "value");
                default:
                    return List.of();
            }
        }
        if (args.length == 5 && "modifier".equalsIgnoreCase(args[2])
                && "value".equalsIgnoreCase(args[3])) {
            return List.of("get");
        }
        if (args.length == 6 && "modifier".equalsIgnoreCase(args[2])
                && "add".equalsIgnoreCase(args[3])) {
            return List.of("add_value", "add_multiplied_base", "add_multiplied_total");
        }
        return List.of();
    }
}
