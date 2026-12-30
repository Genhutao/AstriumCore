package com.mcchajian.rt.command.builtin;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Vibration;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.command.Snbt;
import com.mcchajian.rt.inventory.Nbt;

/** Parses the command-specific SNBT and constructs the same typed data accepted by Bukkit. */
record ParticleArgument(Particle type, Object data) {
    private static final int LIMIT = 32_768;

    /** A command adapter may have split whitespace inside an options compound. */
    static String[] grouped(String[] args) {
        int open = args[0].indexOf('{');
        if (open < 0) return args;
        int depth = 0;
        char quote = 0;
        boolean escaped = false;
        int total = 0;
        for (int i = 0; i < args.length; i++) {
            String token = args[i];
            if ((total += token.length() + 1) > LIMIT) throw invalid("argument too long");
            for (int j = i == 0 ? open : 0; j < token.length(); j++) {
                char ch = token.charAt(j);
                if (quote != 0) {
                    if (escaped) escaped = false;
                    else if (ch == '\\') escaped = true;
                    else if (ch == quote) quote = 0;
                } else if (ch == '"' || ch == '\'') quote = ch;
                else if (ch == '{') {
                    if (++depth > 64) throw invalid("options too deeply nested");
                } else if (ch == '}' && --depth == 0) {
                    if (j + 1 != token.length()) throw invalid("trailing data after options");
                    if (i == 0) return args;
                    String[] result = Arrays.copyOfRange(args, i, args.length);
                    result[0] = String.join(" ", Arrays.copyOfRange(args, 0, i + 1));
                    return result;
                }
            }
        }
        throw invalid("unterminated options");
    }

    static ParticleArgument parse(CommandSender sender, String token) {
        int open = token.indexOf('{');
        String name = open < 0 ? token : token.substring(0, open);
        Particle type = ParticleRegistryIds.type(name);
        if (type == null) throw new IllegalArgumentException("Unknown particle: " + name);
        if (type.getDataType() == Void.class && open < 0) return new ParticleArgument(type, null);
        if (open < 0 && type != Particle.DRAGON_BREATH && type != Particle.EFFECT && type != Particle.INSTANT_EFFECT) {
            throw new IllegalArgumentException("Particle '" + name + "' requires options");
        }
        Nbt.CompoundTag compound = open < 0 ? new Nbt.CompoundTag() : Snbt.parseCompound(token.substring(open));
        Map<String, Nbt.Tag> options = compound.entries();
        Object data = switch (type) {
            case BLOCK, BLOCK_MARKER, FALLING_DUST, DUST_PILLAR, BLOCK_CRUMBLE -> {
                fields(options, "block_state");
                String block = blockState(options.get("block_state"));
                yield BukkitBridge.blockDataOf(BlockStates.resolve(block).state);
            }
            case DUST -> {
                fields(options, "color", "scale");
                yield new Particle.DustOptions(color(options.get("color"), false), scale(options));
            }
            case DUST_COLOR_TRANSITION -> {
                fields(options, "from_color", "to_color", "scale");
                yield new Particle.DustTransition(color(options.get("from_color"), false),
                        color(options.get("to_color"), false), scale(options));
            }
            case ENTITY_EFFECT, FLASH, TINTED_LEAVES -> {
                fields(options, "color");
                yield color(options.get("color"), true);
            }
            case EFFECT, INSTANT_EFFECT -> {
                fields(options, "color", "power");
                float power = options.containsKey("power") ? decimal(options, "power") : 1;
                if (power < 0) throw invalid("negative spell power");
                Color color = options.containsKey("color") ? color(options.get("color"), false) : Color.WHITE;
                yield new Particle.Spell(color, power);
            }
            case DRAGON_BREATH -> {
                fields(options, "power");
                yield options.containsKey("power") ? decimal(options, "power") : 1.0f;
            }
            case SCULK_CHARGE -> {
                fields(options, "roll");
                yield decimal(options, "roll");
            }
            case SHRIEK -> {
                fields(options, "delay");
                yield integer(options.get("delay"), "delay");
            }
            case TRAIL -> {
                fields(options, "target", "color", "duration");
                int duration = integer(options.get("duration"), "duration");
                if (duration <= 0) throw invalid("duration must be positive");
                double[] target = vector(options.get("target"), 3, "target");
                Location at = new Location(CommandSupport.world(sender), target[0], target[1], target[2]);
                yield new Particle.Trail(at, color(options.get("color"), false), duration);
            }
            case VIBRATION -> {
                fields(options, "destination", "arrival_in_ticks");
                yield vibration(sender, options);
            }
            case ITEM -> {
                fields(options, "item");
                yield item(options.get("item"));
            }
            default -> {
                fields(options);
                yield null;
            }
        };
        return new ParticleArgument(type, data);
    }

    private static Vibration vibration(CommandSender sender, Map<String, Nbt.Tag> options) {
        int ticks = integer(options.get("arrival_in_ticks"), "arrival_in_ticks");
        if (!(options.get("destination") instanceof Nbt.CompoundTag dest)) throw invalid("missing destination");
        String type = text(dest.get("type"), "destination.type");
        Vibration.Destination target;
        if ("minecraft:block".equals(type) || "block".equals(type)) {
            fields(dest.entries(), "type", "pos");
            double[] pos = vector(dest.get("pos"), 3, "destination.pos");
            for (double coordinate : pos) if (coordinate != Math.rint(coordinate)) throw invalid("expected block coordinates");
            target = new Vibration.Destination.BlockDestination(
                    new Location(CommandSupport.world(sender), pos[0], pos[1], pos[2]));
        } else if ("minecraft:entity".equals(type) || "entity".equals(type)) {
            fields(dest.entries(), "type", "source_entity");
            String selected = text(dest.get("source_entity"), "source_entity");
            List<Player> players = CommandSupport.playerTargets(sender, selected);
            if (players.size() != 1) throw invalid("expected one online vibration destination");
            target = new Vibration.Destination.EntityDestination(CommandSupport.targetPlayer(players.getFirst()));
        } else throw invalid("unsupported vibration destination " + type);
        return new Vibration(target, ticks);
    }

    private static ItemStack item(Nbt.Tag raw) {
        if (raw instanceof Nbt.StringTag name) return ItemArgument.parse(name.value(), false);
        if (!(raw instanceof Nbt.CompoundTag stack)) throw invalid("missing item");
        fields(stack.entries(), "id", "count", "components");
        ItemArgument item = ItemArgument.copy(ItemArgument.prototype(text(stack.get("id"), "item.id")));
        if (stack.get("count") != null) {
            item.count = integer(stack.get("count"), "item.count");
            if (item.count <= 0) throw invalid("empty particle item");
        }
        if (stack.get("components") != null) {
            if (!(stack.get("components") instanceof Nbt.CompoundTag patch)) throw invalid("invalid item.components");
            for (var entry : patch.entries().entrySet()) {
                String key = CommandJson.id(entry.getKey(), "component");
                if (item.components.get(key) != null) throw invalid("duplicate item component");
                item.components.put(key, entry.getValue());
            }
        }
        return item.finish();
    }

    private static String blockState(Nbt.Tag raw) {
        if (raw instanceof Nbt.StringTag name) return name.value();
        if (!(raw instanceof Nbt.CompoundTag state)) throw invalid("missing block_state");
        fields(state.entries(), "Name", "Properties");
        String name = text(state.get("Name"), "block_state.Name");
        if (state.get("Properties") == null) return name;
        if (!(state.get("Properties") instanceof Nbt.CompoundTag props)) throw invalid("invalid block properties");
        if (props.isEmpty()) return name;
        StringBuilder block = new StringBuilder(name).append('[');
        boolean first = true;
        for (var entry : props.entries().entrySet()) {
            String value = text(entry.getValue(), "block_state.Properties");
            if (!property(entry.getKey()) || !property(value)) throw invalid("invalid block property");
            if (!first) block.append(',');
            first = false;
            block.append(entry.getKey()).append('=').append(value);
        }
        return block.append(']').toString();
    }

    private static boolean property(String raw) {
        if (raw.isEmpty()) return false;
        for (int i = 0; i < raw.length(); ++i) {
            char c = raw.charAt(i);
            if (c != '_' && !(c >= '0' && c <= '9') && !(c >= 'a' && c <= 'z')) return false;
        }
        return true;
    }

    private static float scale(Map<String, Nbt.Tag> options) {
        float scale = decimal(options, "scale");
        if (scale < 0.01f || scale > 4.0f) throw invalid("scale outside 0.01..4");
        return scale;
    }

    private static Color color(Nbt.Tag raw, boolean alpha) {
        if (Snbt.numericValue(raw) != null) return Color.fromARGB(integer(raw, "color"));
        double[] values = vector(raw, alpha ? 4 : 3, "color");
        return Color.fromARGB(alpha ? channel(values[3]) : 255,
                channel(values[0]), channel(values[1]), channel(values[2]));
    }

    private static int channel(double value) {
        if (!Float.isFinite((float) value)) throw invalid("non-finite color channel");
        return (int) Math.floor((float) value * 255.0f) & 255;
    }

    private static double[] vector(Nbt.Tag raw, int size, String field) {
        double[] values = new double[size];
        if (raw instanceof Nbt.IntArrayTag ints && ints.value().length == size) {
            for (int i = 0; i < size; ++i) values[i] = ints.value()[i];
        } else if (raw instanceof Nbt.ListTag list && list.values().size() == size) {
            for (int i = 0; i < size; ++i) values[i] = number(list.values().get(i), field);
        } else throw invalid("expected " + size + " numbers for " + field);
        return values;
    }

    private static String text(Nbt.Tag value, String field) {
        if (value instanceof Nbt.StringTag text && !text.value().isEmpty()) return text.value();
        throw invalid("expected string for " + field);
    }

    private static int integer(Nbt.Tag raw, String field) {
        double value = number(raw, field);
        if (value != (int) value) throw invalid("expected integer for " + field);
        return (int) value;
    }

    private static float decimal(Map<String, Nbt.Tag> options, String field) {
        float value = (float) number(options.get(field), field);
        if (!Float.isFinite(value)) throw invalid("float overflow for " + field);
        return value;
    }

    private static double number(Nbt.Tag raw, String field) {
        Double value = Snbt.numericValue(raw);
        if (value == null || !Double.isFinite(value)) throw invalid("expected number for " + field);
        return value;
    }

    private static void fields(Map<String, Nbt.Tag> options, String... allowed) {
        outer: for (String name : options.keySet()) {
            for (String known : allowed) if (known.equals(name)) continue outer;
            throw invalid("unknown field " + name);
        }
    }

    private static IllegalArgumentException invalid(String reason) {
        return new IllegalArgumentException("Invalid particle options: " + reason);
    }
}
