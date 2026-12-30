package com.mcchajian.rt.command.builtin;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.command.Snbt;
import com.mcchajian.rt.inventory.ContainerStackCodec;
import com.mcchajian.rt.inventory.ItemRegistryIds;
import com.mcchajian.rt.inventory.ModItemRegistry;
import com.mcchajian.rt.inventory.Nbt;

/**
 * Detached command stack. Components are server-side disk NBT and never client wire data.
 * The runtime codec checks supported fields and a lossless round trip before publication.
 */
final class ItemArgument {
    private static final int MAX_COMPONENTS = 64;
    private static final int MAX_INPUT = 32768;
    private ItemStack prototype;
    final Nbt.CompoundTag components;
    int count;

    private ItemArgument(ItemStack prototype, int count, Nbt.CompoundTag components) {
        this.prototype = prototype;
        this.count = count;
        this.components = components;
    }

    static ItemArgument copy(ItemStack source) {
        if (source.isModItem() && source.hasItemMeta()) {
            throw new IllegalArgumentException("Unsupported mod item components: " + source.getModItemId());
        }
        byte[] bytes = ContainerStackCodec.encodeDiskStack(source);
        Nbt.CompoundTag components = new Nbt.CompoundTag();
        if (bytes.length != 0) {
            if (!(Nbt.fromNamedBytes(bytes) instanceof Nbt.CompoundTag root)
                    || !(root.get("components") instanceof Nbt.CompoundTag patch)) {
                throw new IllegalArgumentException("Invalid source item components");
            }
            components = patch;
        }
        return new ItemArgument(prototype(id(source)), source.getAmount(), components);
    }

    static String id(ItemStack stack) {
        return stack.isModItem() ? stack.getModItemId() : stack.getType().getKey().toString();
    }

    static String display(ItemStack stack) {
        return stack.isModItem() ? stack.getModItemId() : stack.getType().name().toLowerCase(Locale.ROOT);
    }

    static ItemStack prototype(String token) {
        if (ModItemRegistry.isModNamespace(token)) {
            String mod = ModItemRegistry.normalizeId(token);
            int runtime = mod == null ? -1 : ModItemRegistry.runtimeIdFor(mod);
            if (runtime > 0) return ItemStack.modItem(mod, runtime, 1);
        } else {
            Material material;
            try {
                material = Material.matchMaterial(token);
            } catch (IllegalArgumentException invalid) {
                material = null;
            }
            if (material != null && ItemRegistryIds.idOf(material) > 0) return new ItemStack(material, 1);
        }
        throw new IllegalArgumentException("Unknown item: " + token);
    }

    /** Reassemble component values containing spaces without changing Bukkit's argument contract. */
    record Input(String item, String amount) {
        int count(int max) {
            Integer count = amount == null ? Integer.valueOf(1) : CommandSupport.parseInt(amount);
            if (count == null || count < 1 || count > max) {
                throw new IllegalArgumentException("Invalid amount: " + amount + " (expected 1.." + max + ")");
            }
            return count;
        }
    }

    static Input input(String[] args, int index) {
        if (index >= args.length) return null;
        int end = index + 1;
        String raw = args[index];
        if (raw.indexOf('[') >= 0 && args.length > end) {
            if (args[args.length - 1].endsWith("]")) end = args.length;
            else if (args[args.length - 2].endsWith("]")) end = args.length - 1;
            if (end > index + 1) {
                StringBuilder item = new StringBuilder();
                for (int i = index; i < end; ++i) {
                    if (i > index) item.append(' ');
                    if (args[i].length() > MAX_INPUT - item.length()) {
                        throw new IllegalArgumentException("Invalid item argument");
                    }
                    item.append(args[i]);
                }
                raw = item.toString();
            }
        }
        return args.length > end + 1 ? null : new Input(raw, args.length == end ? null : args[end]);
    }

    static ItemStack parse(String token, boolean allowAir) {
        if (token == null || token.length() > MAX_INPUT) throw new IllegalArgumentException("Invalid item argument");
        if (allowAir && ("air".equalsIgnoreCase(token) || "minecraft:air".equalsIgnoreCase(token))) return null;
        int bracket = token.indexOf('[');
        if (bracket < 0) return prototype(token);
        if (bracket == 0 || !token.endsWith("]")) throw new IllegalArgumentException("Invalid item components");
        ItemArgument item = new ItemArgument(prototype(token.substring(0, bracket)), 1, new Nbt.CompoundTag());
        Set<String> seen = new HashSet<>();
        int start = bracket + 1;
        int end = token.length() - 1;
        if (start == end) return item.prototype;
        int depth = 0;
        char quote = 0;
        boolean escape = false;
        for (int i = start; i <= end; ++i) {
            char ch = i == end ? ',' : token.charAt(i);
            if (escape) escape = false;
            else if (quote != 0) {
                if (ch == '\\') escape = true;
                else if (ch == quote) quote = 0;
            } else if (ch == '"' || ch == '\'') quote = ch;
            else if (ch == '[' || ch == '{') {
                if (++depth > 64) throw new IllegalArgumentException("Item component nesting limit exceeded");
            } else if (ch == ']' || ch == '}') {
                if (--depth < 0) throw new IllegalArgumentException("Invalid item components");
            } else if (ch == ',' && depth == 0) {
                String pair = token.substring(start, i);
                int equals = pair.indexOf('=');
                if (equals <= 0 || equals == pair.length() - 1) {
                    throw new IllegalArgumentException("Expected item component=value");
                }
                String name = CommandJson.id(pair.substring(0, equals).trim(), "component");
                if (!seen.add(name)) throw new IllegalArgumentException("Duplicate item component: " + name);
                if (seen.size() > MAX_COMPONENTS) throw new IllegalArgumentException("Too many item components");
                item.components.put(name, Snbt.parse(pair.substring(equals + 1).trim()));
                start = i + 1;
            }
        }
        if (quote != 0 || depth != 0 || start != end + 1) throw new IllegalArgumentException("Invalid item components");
        return item.finish();
    }

    Material material() { return prototype.getType(); }

    int max() {
        if (components.get("minecraft:max_stack_size") instanceof Nbt.IntTag max) {
            return Math.min(64, Math.max(1, max.value()));
        }
        return Math.min(64, prototype.getMaxStackSize());
    }

    void type(ItemStack replacement) {
        prototype = replacement;
        count = Math.min(count, max());
    }

    ItemStack finish() {
        if (count <= 0) return null;
        if (count > max()) throw new IllegalArgumentException("Item count exceeds maximum for " + id(prototype));
        if (components.isEmpty()) {
            ItemStack item = prototype.clone();
            item.setAmount(count);
            return item;
        }
        if (components.entries().size() > MAX_COMPONENTS) {
            throw new IllegalArgumentException("Too many item components");
        }
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeByte(Nbt.TAG_COMPOUND);
            out.writeUTF("");
            new Nbt.CompoundTag().put("components", components).writePayload(out);
            return ContainerStackCodec.decodeDiskStack(id(prototype), count, bytes.toByteArray());
        } catch (IOException | IllegalStateException | IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Invalid or unsupported item components for " + id(prototype)
                    + ": " + invalid.getMessage(), invalid);
        }
    }
}
