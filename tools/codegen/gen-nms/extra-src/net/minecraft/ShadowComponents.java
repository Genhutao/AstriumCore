package net.minecraft;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import io.netty.buffer.ByteBuf;
import it.unimi.dsi.fastutil.objects.*;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Stream;
import net.minecraft.class_9323.class_9324;
import net.minecraft.class_9323.class_9324.class_9325;
import net.minecraft.class_9326.class_9484;

/** Component prototypes, identity-keyed patches and their immutable views. Only the
 * generated class loader owns these objects. There is no global stack side table. */
@SuppressWarnings({"unchecked", "rawtypes"})
public final class ShadowComponents {
    private ShadowComponents() {}

    /** The loader calls this in DataComponents registration order, before setting fields. */
    public static class_9331 type(String path) {
        if (path.equals("block_state")) return new class_9331.class_9332.class_9333(
                class_9275.field_49285, class_9275.field_49286, false);
        if (path.equals("bees")) return new class_9331.class_9332.class_9333(
                class_10706.field_56298, class_10706.field_56299, false);
        Codec<?> codec = switch (path) {
            case "creative_slot_lock", "map_post_processing" -> null; // transient
            case "max_stack_size" -> Codec.intRange(1, 99);
            case "max_damage" -> Codec.intRange(1, Integer.MAX_VALUE);
            case "damage", "repair_cost" -> Codec.intRange(0, Integer.MAX_VALUE);
            case "minimum_attack_charge" -> Codec.floatRange(0, 1);
            case "potion_duration_scale" -> Codec.floatRange(0, Float.MAX_VALUE);
            case "enchantment_glint_override" -> Codec.BOOL;
            case "unbreakable", "glider", "intangible_projectile" -> com.mojang.serialization.MapCodec.unitCodec(class_3902.field_17274);
            case "rarity" -> Codec.STRING.flatXmap(ShadowComponents::rarity,
                    v -> DataResult.success(RARITIES.get(v.ordinal())));
            // A registered type is not permission to silently serialize an arbitrary
            // Java object as a string. Fail on actual unsupported payloads in either direction.
            default -> Codec.PASSTHROUGH.flatXmap(x -> DataResult.error(() -> "Unsupported component: " + path),
                    x -> DataResult.error(() -> "Unsupported component: " + path));
        };
        return new class_9331.class_9332.class_9333(codec, new Wire(path), path.equals("damage"));
    }

    private static final List<String> RARITIES = List.of("common", "uncommon", "rare", "epic");
    private static DataResult<class_1814> rarity(String name) {
        int i = RARITIES.indexOf(name);
        return i < 0 ? DataResult.error(() -> "Unknown rarity: " + name) : DataResult.success(class_1814.values()[i]);
    }

    private record Wire(String path) implements class_9139 {
        public Object decode(Object source) {
            ByteBuf in = (ByteBuf)source;
            return switch (path) {
                case "damage", "repair_cost", "max_damage", "max_stack_size" -> class_8703.method_53016(in);
                case "minimum_attack_charge", "potion_duration_scale" -> in.readFloat();
                case "enchantment_glint_override" -> in.readBoolean();
                case "unbreakable", "glider", "creative_slot_lock" -> class_3902.field_17274;
                case "rarity" -> {
                    int id = class_8703.method_53016(in);
                    yield id >= 0 && id < RARITIES.size() ? class_1814.values()[id] : class_1814.field_8906;
                }
                default -> throw new UnsupportedOperationException("No component decoder for " + path);
            };
        }
        public void encode(Object target, Object value) {
            ByteBuf out = (ByteBuf)target;
            switch (path) {
                case "damage", "repair_cost", "max_damage", "max_stack_size" -> class_8703.method_53017(out, (Integer)value);
                case "minimum_attack_charge", "potion_duration_scale" -> out.writeFloat((Float)value);
                case "enchantment_glint_override" -> out.writeBoolean((Boolean)value);
                case "unbreakable", "glider", "creative_slot_lock" -> {
                    if (value != class_3902.field_17274) throw new IllegalArgumentException("Expected Unit");
                }
                case "rarity" -> class_8703.method_53017(out, ((class_1814)value).ordinal());
                default -> throw new UnsupportedOperationException("No component encoder for " + path);
            }
        }
    }

    static class_9304 emptyEnchantments() {
        class_9304 empty = new class_9304();
        empty.setField_49389(empty.field_49389 = new Object2IntOpenHashMap<>());
        return empty;
    }

    /** Called after the final type has been bound, never from DataComponents.<clinit>. */
    public static class_9323 common() {
        class_9323 result = class_9323.method_57827()
                .method_57840(class_9334.field_50071, 64)
                .method_57840(class_9334.field_49632, class_9290.field_49340)
                .method_57840(class_9334.field_49633, class_9304.field_49385)
                .method_57840(class_9334.field_49639, 0)
                .method_57840(class_9334.field_63634, class_12127.field_63416)
                .method_57840(class_9334.field_49636, class_9285.field_49326)
                .method_57840(class_9334.field_50073, class_1814.field_8906)
                .method_57840(class_9334.field_56399, class_3417.field_15075)
                .method_57840(class_9334.field_56400, class_10712.field_56318)
                .method_57840(class_9334.field_63633, class_12126.field_63413).method_57838();
        if (result.method_57835() != 10) throw new IllegalStateException("Incomplete common item components");
        return result;
    }

    static class_9323 emptyMap() {
        return new class_9323() {
            public Object method_58694(class_9331 type) { return null; }
            public Set method_57831() { return Set.of(); }
            public Iterator iterator() { return Collections.emptyIterator(); }
        };
    }

    static class_9323 composite(class_9323 base, class_9323 overrides) {
        return new class_9323() {
            public Object method_58694(class_9331 type) {
                Object x = overrides.method_58694(type);
                return x != null ? x : base.method_58694(type);
            }
            public Set method_57831() {
                return com.google.common.collect.Sets.union(base.method_57831(), overrides.method_57831());
            }
        };
    }

    static class_9323 filter(class_9323 map, Predicate filter) {
        return new class_9323() {
            public Object method_58694(class_9331 type) { return filter.test(type) ? map.method_58694(type) : null; }
            public Set method_57831() {
                return com.google.common.collect.Sets.filter(map.method_57831(), filter::test);
            }
        };
    }

    static class_9324 addAll(class_9324 builder, class_9323 src) {
        for (Object key : src.method_57831()) builder.field_49587.put(key, src.method_58694((class_9331)key));
        return builder;
    }

    static class_9323 build(Map src) {
        if (src.isEmpty()) return class_9323.field_49584;
        class_9325 result = new class_9325();
        result.setComp_2440(result.comp_2440 = src.size() < 8
                ? new Reference2ObjectArrayMap(src) : new Reference2ObjectOpenHashMap(src));
        return result;
    }

    static Codec<class_9331> persistentTypes() {
        Codec<class_9331> types = class_9331.field_49600;
        return types.validate(k -> k.method_57877() ? DataResult.error(() -> "Transient component: " + k)
                : DataResult.success(k));
    }

    static Codec<class_9323> mapCodec(Codec<class_9331> keys) {
        return fromMapCodec(Codec.dispatchedMap(keys, class_9331::method_57876));
    }

    static Codec<class_9323> fromMapCodec(Codec<Map<class_9331, Object>> codec) {
        return codec.xmap(ShadowComponents::build, map -> {
            Map<class_9331, Object> values = new Reference2ObjectArrayMap<>();
            for (Object k : map.method_57831()) {
                class_9331 key = (class_9331)k;
                if (!key.method_57877()) values.put(key, map.method_58694(key));
            }
            return values;
        });
    }

    static Stream<class_9336> stream(class_9323 map) {
        return java.util.stream.StreamSupport.stream(Spliterators.spliterator(map.iterator(), map.method_57835(),
                Spliterator.SIZED | Spliterator.DISTINCT), false);
    }

    static Iterator<class_9336> iterator(class_9323 map) {
        Iterator<class_9331> keys = map.method_57831().iterator();
        return new Iterator<>() {
            public boolean hasNext() { return keys.hasNext(); }
            public class_9336 next() {
                class_9331 k = keys.next();
                return new class_9336(k, map.method_58694(k));
            }
        };
    }

    private static class_9326 patch(Reference2ObjectMap values) {
        var p = new class_9326();
        p.setField_49591(p.field_49591 = values);
        return p;
    }
    static class_9326 emptyPatch() { return patch(Reference2ObjectMaps.emptyMap()); }
    static class_9326 snapshot(Reference2ObjectMap values) {
        return values.isEmpty() ? class_9326.field_49588 : patch(new Reference2ObjectArrayMap(values));
    }
    static class_9326 forget(class_9326 src, Predicate remove) {
        var values = new Reference2ObjectArrayMap(src.field_49591);
        values.keySet().removeIf(remove);
        return values.isEmpty() ? class_9326.field_49588 : patch(values);
    }
    static class_9484 split(class_9326 p) {
        if (p.field_49591.isEmpty()) return class_9484.field_50235;
        var added = class_9323.method_57827();
        var removed = new ReferenceArraySet<class_9331>();
        p.field_49591.forEach((k,v) -> {
            var opt = (Optional<?>)v;
            if (opt.isPresent()) added.method_57840((class_9331)k, opt.get());
            else removed.add((class_9331)k);
        });
        return new class_9484(added.method_57838(), removed);
    }

    static void init(class_9335 m, class_9323 base) {
        m.setField_49654(m.field_49654 = Objects.requireNonNull(base));
        share(m, Reference2ObjectMaps.emptyMap());
    }
    private static void share(class_9335 m, Reference2ObjectMap data) {
        m.setField_49655(m.field_49655 = data);
        if (!m.field_49656) m.setField_49656(m.field_49656 = true);
    }
    static void own(class_9335 m) {
        if (m.field_49656) {
            m.setField_49655(m.field_49655 = new Reference2ObjectArrayMap(m.field_49655));
            m.setField_49656(m.field_49656 = false);
        }
    }
    /**
     * DataComponentGetter.getOrDefault(type, default): real vanilla semantics is
     * {@code T value = get(type); return value != null ? value : defaultValue;}.
     * (The generated default delegated to the component map's getOrDefault, which recursed.)
     */
    static Object getOrDefault(class_9322 getter, class_9331 type, Object defaultValue) {
        final Object value = getter.method_58694(type);
        return value != null ? value : defaultValue;
    }

    static Object get(class_9335 m, class_9331 k) {
        Optional<?> opt = (Optional<?>)m.field_49655.get(k);
        return opt == null ? m.field_49654.method_58694(k) : opt.orElse(null);
    }
    static Object set(class_9335 m, class_9331 k, Object value, boolean remove) {
        own(m);
        Object base = m.field_49654.method_58694(k);
        Optional prev = (Optional)(Objects.equals(base, value) ? m.field_49655.remove(k)
                : m.field_49655.put(k, Optional.ofNullable(value)));
        return prev == null ? base : prev.orElse(remove ? null : base);
    }
    static class_9335 fromPatch(class_9323 base, class_9326 p) {
        class_9335 m = new class_9335(base);
        for (Object k : p.field_49591.keySet()) {
            if (Objects.equals(base.method_58694((class_9331)k), ((Optional)p.field_49591.get(k)).orElse(null))) {
                apply(m, p);
                return m;
            }
        }
        share(m, p.field_49591);
        return m;
    }
    static void apply(class_9335 m, class_9326 p) {
        p.field_49591.forEach((k, opt) -> set(m, (class_9331)k, ((Optional)opt).orElse(null), false));
    }
    static void setAll(class_9335 m, class_9323 src) {
        for (Object k : src.method_57831()) set(m, (class_9331)k, src.method_58694((class_9331)k), false);
    }
    static void restore(class_9335 m, class_9326 p) { share(m, p.field_49591); }
    static class_9326 asPatch(class_9335 m) {
        if (m.field_49655.isEmpty()) return class_9326.field_49588;
        m.setField_49656(m.field_49656 = true);
        return patch(m.field_49655);
    }
    static class_9335 copy(class_9335 m) {
        class_9335 copy = new class_9335(m.field_49654);
        if (!m.field_49656) m.setField_49656(m.field_49656 = true);
        share(copy, m.field_49655);
        return copy;
    }
    static int size(class_9335 m) {
        int n = m.field_49654.method_57835();
        for (Object k : m.field_49655.keySet()) {
            boolean added = ((Optional)m.field_49655.get(k)).isPresent();
            if (added != m.field_49654.method_57832((class_9331)k)) n += added ? 1 : -1;
        }
        return n;
    }
    static Set keys(class_9335 m) {
        Set base = m.field_49654.method_57831();
        if (m.field_49655.isEmpty()) return base;
        Set result = new ReferenceArraySet(base);
        m.field_49655.forEach((k, v) -> {
            if (((Optional)v).isPresent()) result.add(k); else result.remove(k);
        });
        return result;
    }
    static Iterator patchedIterator(class_9335 m) {
        if (m.field_49655.isEmpty()) return m.field_49654.iterator();
        List<class_9336> values = new ArrayList<>(size(m));
        m.field_49655.forEach((k, v) -> ((Optional)v).ifPresent(x -> values.add(new class_9336((class_9331)k, x))));
        for (Object k : m.field_49654.method_57831()) {
            if (!m.field_49655.containsKey(k)) values.add(m.field_49654.method_66876((class_9331)k));
        }
        return values.iterator();
    }
}
