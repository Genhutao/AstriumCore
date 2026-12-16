package net.minecraft;

import com.google.common.collect.Multimap;
import it.unimi.dsi.fastutil.objects.Object2ObjectArrayMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.class_1322.class_1323;
import net.minecraft.class_1324.class_11345;
import net.minecraft.class_5132.class_5133;

/** AttributeSupplier defaults, lazy per-entity copies and the three modifier stages. */
@SuppressWarnings({"unchecked", "rawtypes"})
final class ShadowAttributes {
    private ShadowAttributes() {}

    static class_1320 type(class_6880 holder) {
        return (class_1320) holder.comp_349();
    }

    static void init(class_1324 a) {
        a.setField_23700(a.field_23700);
        a.setField_23707(a.field_23707);
        a.setField_23701(a.field_23701 = new EnumMap<>(class_1323.class));
        a.setField_23702(a.field_23702 = new Object2ObjectArrayMap<>());
        a.setField_23703(a.field_23703 = new Object2ObjectArrayMap<>());
        a.setField_23704(a.field_23704 = type(a.field_23700).method_6169());
        a.setField_23705(a.field_23705 = true);
    }

    static void init(class_5131 map) {
        map.setField_23711(map.field_23711);
        map.setField_23709(map.field_23709 = new Object2ObjectOpenHashMap<>());
        map.setField_51889(map.field_51889 = new ObjectOpenHashSet<>());
        map.setField_51890(map.field_51890 = new ObjectOpenHashSet<>());
    }

    static class_1324 create(class_5133 builder, class_6880 key) {
        class_1324 a = new class_1324(key, ignored -> {
            if (builder.field_23715) throw new UnsupportedOperationException(
                    "Tried to change value for default attribute instance: " + key.method_55840());
        });
        builder.field_23714.put(key, a);
        return a;
    }

    static class_1324 require(class_5132 supplier, class_6880 key) {
        class_1324 value = (class_1324) supplier.field_23713.get(key);
        if (value == null) throw new IllegalArgumentException("Can't find attribute " + key.method_55840());
        return value;
    }

    static double amount(class_5132 supplier, class_6880 key, class_2960 id) {
        class_1322 modifier = supplier.method_26865(key).method_6199(id);
        if (modifier == null) throw new IllegalArgumentException(
                "Can't find modifier " + id + " on attribute " + key.method_55840());
        return modifier.comp_2449;
    }

    static class_1324 copy(class_5132 supplier, Consumer onDirty, class_6880 key) {
        class_1324 source = (class_1324) supplier.field_23713.get(key);
        if (source == null) return null;
        class_1324 a = new class_1324(key, onDirty);
        a.method_26831(source);
        return a;
    }

    static Map group(class_1324 a, class_1323 op) {
        return (Map) a.field_23701.computeIfAbsent(op, ignored -> new Object2ObjectOpenHashMap<>());
    }

    static void add(class_1324 a, class_1322 modifier, boolean update) {
        var id = modifier.comp_2447;
        if (update) {
            if (a.field_23702.put(id, modifier) == modifier) return;
        } else if (a.field_23702.putIfAbsent(id, modifier) != null) {
            throw new IllegalArgumentException("Modifier is already applied on this attribute!");
        }
        a.method_6193(modifier.comp_2450).put(id, modifier);
        a.method_26838();
    }

    static boolean remove(class_1324 a, class_2960 id) {
        var old = (class_1322) a.field_23702.remove(id);
        if (old == null) return false;
        a.method_6193(old.comp_2450).remove(id);
        a.field_23703.remove(id);
        a.method_26838();
        return true;
    }

    static double calculate(class_1324 a) {
        double base = a.method_6201();
        for (Object m : a.method_26834(class_1323.field_6328)) base += ((class_1322) m).comp_2449;
        double value = base;
        for (Object m : a.method_26834(class_1323.field_6330)) value += base * ((class_1322) m).comp_2449;
        for (Object m : a.method_26834(class_1323.field_6331)) value *= 1.0 + ((class_1322) m).comp_2449;
        return type(a.field_23700).method_6165(value);
    }

    static void replace(class_1324 target, class_1324 source) {
        target.setField_23704(target.field_23704 = source.field_23704);
        target.field_23702.clear();
        target.field_23702.putAll(source.field_23702);
        target.field_23703.clear();
        target.field_23703.putAll(source.field_23703);
        target.field_23701.clear();
        source.field_23701.forEach((op, values) -> target.method_6193((class_1323) op).putAll((Map) values));
        target.method_26838();
    }

    static void apply(class_1324 a, class_11345 packed) {
        a.setField_23704(a.field_23704 = packed.comp_4215);
        for (Object v : packed.comp_4216) {
            var m = (class_1322) v;
            a.field_23702.put(m.comp_2447, m);
            a.method_6193(m.comp_2450).put(m.comp_2447, m);
            a.field_23703.put(m.comp_2447, m);
        }
        a.method_26838();
    }

    static class_1324 instance(class_5131 map, class_6880 key) {
        return (class_1324) map.field_23709.computeIfAbsent(key, k -> map.field_23711.method_26863(
                (Consumer<class_1324>) map::method_26845, (class_6880) k));
    }

    static boolean reset(class_5131 map, class_6880 key) {
        if (!map.field_23711.method_27310(key)) return false;
        var a = (class_1324) map.field_23709.get(key);
        if (a != null) a.method_6192(map.field_23711.method_26864(key));
        return true;
    }

    static void modifiers(class_5131 map, Multimap<class_6880, class_1322> changes, boolean add) {
        changes.forEach((key, mod) -> {
            var a = add ? map.method_45329(key) : (class_1324) map.field_23709.get(key);
            if (a == null) return;
            a.method_6200(mod.comp_2447);
            if (add) a.method_26835(mod);
        });
    }

    static void assign(class_5131 target, class_5131 source, java.util.function.BiConsumer<class_1324, class_1324> copy) {
        for (Object old : source.field_23709.values()) {
            var a = (class_1324) old;
            var dest = target.method_45329(a.method_6198());
            if (dest != null) copy.accept(dest, a);
        }
    }

    static List<class_11345> pack(class_5131 map) {
        var list = new ArrayList<class_11345>(map.field_23709.size());
        for (Object v : map.field_23709.values()) list.add(((class_1324) v).method_71379());
        return list;
    }

    static void apply(class_5131 map, List<class_11345> list) {
        for (var entry : list) {
            var a = map.method_45329(entry.comp_4214);
            if (a != null) a.method_71378(entry);
        }
    }

    static Collection<class_1324> syncable(class_5131 map) {
        var list = new ArrayList<class_1324>();
        for (Object v : map.field_23709.values()) {
            var a = (class_1324) v;
            if (type(a.method_6198()).method_6168()) list.add(a);
        }
        return list;
    }

    static void effect(class_1291 effect, class_5131 map, int level, boolean apply) {
        effect.field_5885.forEach((key, value) -> {
            var a = map.method_45329((class_6880) key);
            if (a == null) return;
            var template = (class_1291.class_8634) value;
            a.method_6200(template.comp_2182);
            if (apply) a.method_26837(template.method_52522(level));
        });
    }
}
