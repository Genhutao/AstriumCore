package net.minecraft;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSortedMap;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 1.21.11 block item components. Property names are persisted, property identity selects a state. */
@SuppressWarnings({"unchecked", "rawtypes"})
final class ShadowBlockItems {
    private ShadowBlockItems() {}

    static final class_5321 EQUIPMENT_ROOT = class_5321.method_29180(class_2960.method_60656("equipment_asset"));

    static class_5321 equipment(String name) {
        return class_5321.method_29179(EQUIPMENT_ROOT, class_2960.method_60656(name));
    }

    static Map<class_1767, class_5321> equipmentByDye(String suffix) {
        var result = new java.util.EnumMap<class_1767, class_5321>(class_1767.class);
        for (var color : class_1767.values()) result.put(color, equipment(color.method_15434() + suffix));
        return result;
    }

    static class_9275 with(class_9275 item, class_2769 property, Comparable value) {
        var properties = ImmutableMap.<String, String>builderWithExpectedSize(item.comp_2381.size() + 1)
                .putAll(item.comp_2381).put(property.method_11899(), property.method_11901(value)).buildKeepingLast();
        return new class_9275(properties);
    }

    static Comparable get(class_9275 item, class_2769 property) {
        String text = (String)item.comp_2381.get(property.method_11899());
        return text == null ? null : (Comparable)property.method_11900(text).orElse(null);
    }

    static class_2680 apply(class_9275 item, class_2680 state) {
        var definition = state.method_26204().method_9595();
        Map<String, String> properties = item.comp_2381;
        for (var entry : properties.entrySet()) {
            var property = definition.method_11663(entry.getKey());
            if (property != null) state = class_9275.method_57417(state, property, entry.getValue());
        }
        return state;
    }

    static class_2680 update(class_2680 state, class_2769 property, String text) {
        var value = property.method_11900(text);
        return value.isEmpty() ? state : (class_2680)state.method_11657(property, (Comparable)value.get());
    }

    static Codec<class_9275> codec() {
        return Codec.unboundedMap(Codec.STRING, Codec.STRING).xmap(class_9275::new, item -> item.comp_2381);
    }

    static String readString(ByteBuf buf, int limit) {
        int size = class_8703.method_53016(buf);
        if (size < 0 || size > ByteBufUtil.utf8MaxBytes(limit) || size > buf.readableBytes())
            throw new DecoderException("Invalid UTF-8 byte count: " + size);
        String text = buf.toString(buf.readerIndex(), size, StandardCharsets.UTF_8);
        buf.skipBytes(size);
        if (text.length() > limit) throw new DecoderException("Decoded string too long: " + text.length());
        return text;
    }

    static void writeString(ByteBuf buf, CharSequence value, int limit) {
        if (value.length() > limit) throw new EncoderException("String too long: " + value.length());
        int bytes = ByteBufUtil.utf8Bytes(value);
        if (bytes > ByteBufUtil.utf8MaxBytes(limit)) throw new EncoderException("UTF-8 string too long: " + bytes);
        class_8703.method_53017(buf, bytes);
        ByteBufUtil.writeUtf8(buf, value);
    }

    static final class PropertyWire implements class_9139 {
        @Override public Object decode(Object source) {
            var buf = (ByteBuf)source;
            int count = class_8703.method_53016(buf);
            // Even two empty strings occupy two VarInts. Bound allocation before accepting input.
            if (count < 0 || count > buf.readableBytes() / 2) throw new DecoderException("Invalid property count: " + count);
            var result = new Object2ObjectOpenHashMap<String, String>(Math.min(count, 65536));
            for (int i = 0; i < count; i++) result.put(readString(buf, 32767), readString(buf, 32767));
            return result;
        }
        @Override public void encode(Object dest, Object value) {
            var buf = (ByteBuf)dest;
            Map<String, String> properties = (Map<String, String>)value;
            class_8703.method_53017(buf, properties.size());
            for (var entry : properties.entrySet()) {
                writeString(buf, entry.getKey(), 32767);
                writeString(buf, entry.getValue(), 32767);
            }
        }
    }

    // An occupied hive needs a registry-aware TypedEntityData codec. Never discard occupants.
    static Codec<class_10706> beesCodec() {
        return Codec.PASSTHROUGH.listOf().flatXmap(list -> list.isEmpty()
                        ? DataResult.success(new class_10706(List.of())) : DataResult.error(() -> "Unsupported bee occupant data"),
                bees -> bees.comp_3585.isEmpty() ? DataResult.success(List.of()) : DataResult.error(() -> "Unsupported bee occupant data"));
    }

    static final class BeesWire implements class_9139 {
        @Override public Object decode(Object source) {
            int count = class_8703.method_53016((ByteBuf)source);
            if (count != 0) throw new DecoderException("Unsupported bee occupant count: " + count);
            return new class_10706(List.of());
        }
        @Override public void encode(Object dest, Object value) {
            if (!((class_10706)value).comp_3585.isEmpty()) throw new EncoderException("Unsupported bee occupant data");
            class_8703.method_53017((ByteBuf)dest, 0);
        }
    }

    static class_2689 definition(class_2248 owner) {
        if (owner instanceof class_4481 && owner.field_10646 == null) owner.method_9564();
        // B3：shadow 方块子类构造器只建 shell（field_10647 非空但 field_12315 == null，
        // 且不调用 createBlockStateDefinition）→ 按真实 1.21.11 方块类属性表补建
        // StateDefinition + 默认 state（原生 hive 已由 method_9564 初始化者不重复建）。
        if (owner.field_10647 == null || owner.field_10647.field_12315 == null) {
            if (!(owner instanceof class_4481 && owner.field_10646 != null)) {
                try {
                    initialize(owner, null);
                } catch (final Throwable t) {
                    // 保持旧 shell 行为，不阻断方块注册；诊断开关下打印原因。
                    if (System.getenv("MCCHAJIAN_BLOCK_STATES_DIAG") != null) {
                        System.out.println("[block-states] EX " + owner.getClass().getName() + ": " + t);
                        t.printStackTrace(System.out);
                    }
                }
            }
        }
        if (owner.field_10647 == null) return shell(owner);
        var def = owner.field_10647;
        if (def.field_12317 == null) def.setField_12317(owner);
        return def;
    }

    static class_2680 any(class_2689 def) {
        if (def.field_12315 != null) return (class_2680)def.field_12315.getFirst();
        var state = new class_2680();
        state.setField_24739(def.field_12317);
        state.shadowStateId(-1);
        return state;
    }

    static class_2689 shell(class_2248 owner) {
        var def = new class_2689();
        def.setField_12317(owner);
        owner.setField_10647(def);
        return def;
    }

    private static final java.util.regex.Pattern NAME = java.util.regex.Pattern.compile("[a-z0-9_]+");

    static void validate(class_2689.class_2690 builder, class_2769 property) {
        var name = property.method_11899();
        var domain = property.method_11898();
        if (!NAME.matcher(name).matches() || domain.size() < 2 || builder.field_12319.containsKey(name))
            throw new IllegalArgumentException("Invalid or duplicate property: " + name);
        for (Object value : domain) {
            String label = property.method_11901((Comparable)value);
            if (!NAME.matcher(label).matches()) throw new IllegalArgumentException("Invalid " + name + ": " + label);
        }
    }

    // For native hives the first state is north/0. Only that caller supplies a native
    // base ID. Mod-created instances always stay outside the vanilla state ID space.
    static class_2680 hive(class_4481 owner, class_2680 nativeDefault) {
        synchronized (owner) {
            if (owner.field_10646 == null) initialize(owner, nativeDefault);
            return owner.field_10646;
        }
    }

    /** True if the mod side of the hierarchy (below net.minecraft.*) declares createBlockStateDefinition. */
    private static boolean declaresStateDefinition(final Class<?> c) {
        for (Class<?> cur = c; cur != null && !cur.getName().startsWith("net.minecraft."); cur = cur.getSuperclass()) {
            try {
                cur.getDeclaredMethod("method_9515", class_2689.class_2690.class);
                return true;
            } catch (final NoSuchMethodException ignored) {
                // keep walking up the mod-side hierarchy
            }
        }
        return false;
    }

    static void initialize(class_2248 owner, class_2680 nativeDefault) {
        var builder = new class_2689.class_2690(owner);
        if (nativeDefault != null) {
            owner.method_9515(builder);  // 原生 hive 专用路径（class_4481 真实 body）
        } else {
            final boolean shadowClass = owner.getClass().getName().startsWith("net.minecraft.");
            boolean applied = false;
            if (!shadowClass && declaresStateDefinition(owner.getClass())) {
                // 模组自定义方块类：调用它自己的 createBlockStateDefinition 覆盖；
                // 若其内部调用 super（shadow 子类 native 分发）抛错，回退到真实 schema。
                try {
                    owner.method_9515(builder);
                } catch (final Throwable t) {
                    builder.field_12319.clear();
                }
            }
            if (builder.field_12319.isEmpty()) {
                applied = ShadowVanillaBlockSchemas.apply(owner, builder);
            }
            // 无 schema 的 shadow 类（如抽象基类）保持空壳：不调用会抛 UOE 的 native 空实现。
            if (!applied && builder.field_12319.isEmpty() && !shadowClass) {
                try {
                    owner.method_9515(builder);
                } catch (final Throwable t) {
                    builder.field_12319.clear();
                }
            }
        }
        ImmutableSortedMap<String, class_2769> properties = ImmutableSortedMap.copyOf(builder.field_12319);
        var def = owner.field_10647;
        def.setField_12316(def.field_12316 = properties);
        // Last property changes fastest. Use the same strides as set(), without a
        // second state-by-property transition table for every mod block.
        var keys = properties.values().asList();
        int[] stride = new int[keys.size()];
        int size = 1;
        for (int i = keys.size() - 1; i >= 0; --i) {
            stride[i] = size;
            size = Math.multiplyExact(size, keys.get(i).method_11898().size());
        }
        if (nativeDefault != null && size != 24) throw new IllegalStateException("Unexpected native hive domain");
        var states = ImmutableList.<class_2680>builderWithExpectedSize(size);
        for (int index = 0; index < size; ++index) {
            var state = index == 0 && nativeDefault != null ? nativeDefault : new class_2680();
            var values = new Reference2ObjectArrayMap<>(keys.size());
            for (int i = 0; i < keys.size(); ++i) {
                var key = keys.get(i);
                var domain = key.method_11898();
                values.put(key, domain.get(index / stride[i] % domain.size()));
            }
            state.setField_24739(owner);
            state.setField_24738(state.field_24738 = values);
            // 第 133 轮：真实 stateId 赋给属性态（此前恒 -1，导致 WorldEditor.set 的
            // Level.setBlock 读到占位 carrier）。原生 hive 按 nativeDefault 偏移；其余经
            // runtime resolveShadowBlockStateId（生成表 block+属性精确 state；模组方块 mirror
            // 阶段再回填）。解析失败保持 -1，由上层如实报错，不伪造。
            final int realStateId = nativeDefault != null
                    ? nativeDefault.shadowStateId() + index
                    : resolveBlockStateId(owner, values);
            state.shadowStateId(realStateId);
            states.add(state);
        }
        def.setField_12315(states.build());
        class_2680 defaultState = nativeDefault;
        if (defaultState == null) {
            try {
                defaultState = ShadowVanillaBlockSchemas.pickDefault(owner, def);
            } catch (final Throwable ignored) {
                defaultState = null;
            }
        }
        owner.method_9590(defaultState != null ? defaultState : any(def));
    }

    /**
     * 第 133 轮：Block.defaultBlockState() 真实语义入口。先确保 StateDefinition 建好
     * （initialize 会给全部属性态赋真实 stateId、owner、values），再返回默认 state；
     * 覆盖 C++ fallback 之前返回无 owner/values 壳导致 setValue 恒 -1 的缺口。
     */
    static class_2680 defaultState(class_2248 owner) {
        try {
            var def = definition(owner);
            if (owner.field_10646 != null) return owner.field_10646;
            var fallback = any(def);
            owner.method_9590(fallback);
            return fallback;
        } catch (final Throwable t) {
            if (System.getenv("MCCHAJIAN_BLOCK_STATES_DIAG") != null) {
                System.out.println("[block-states] defaultState failed for "
                        + owner.getClass().getName() + ": " + t);
                t.printStackTrace(System.out);
            }
            var state = new class_2680();
            state.setField_24739(owner);
            state.setField_24738(new Reference2ObjectArrayMap<>());
            state.shadowStateId(resolveBlockStateId(owner, java.util.Map.of()));
            return state;
        }
    }

    /** 第 133 轮：BlockState.isAir 真实判定（先 stateId → air/cave_air/void_air；否则旧 owner/字段回退）。 */
    static boolean isAir(final class_2688 state) {
        if (state == null) return false;
        if (state instanceof class_2680 s && s.shadowStateId() >= 0) {
            try {
                Class<?> rt;
                try {
                    rt = Class.forName("com.mcchajian.rt.mixin.RealShadowRuntime", true,
                            Thread.currentThread().getContextClassLoader());
                } catch (final Throwable t) {
                    rt = Class.forName("com.mcchajian.rt.mixin.RealShadowRuntime");
                }
                final Object r = rt.getMethod("shadowStateIdIsAir", int.class)
                        .invoke(null, Integer.valueOf(s.shadowStateId()));
                if (Boolean.TRUE.equals(r)) return true;
                // stateId 有效且非 air → false（不依赖未设的 owner 字段）。
                return false;
            } catch (final Throwable ignored) {
                // 反射失败回退旧字段判定
            }
        }
        try {
            if (Boolean.TRUE.equals(state.getClass().getField("field_23169").get(state))) {
                return true;
            }
        } catch (final Throwable ignored) {
            // 字段不在当前 StateHolder 实现上：继续 owner 判定
        }
        Object owner = state.field_24739;
        return owner != null && (owner == net.minecraft.class_2246.field_10124
                || owner == net.minecraft.class_2246.field_10543
                || owner == net.minecraft.class_2246.field_10243);
    }

    /** 第 133 轮：属性态 (block, values, baseState) → 真实 stateId（反射 runtime；失败返回 -1）。 */
    static int resolveBlockStateId(class_2248 owner, java.util.Map values, int baseState) {
        try {
            final int blockIndex = owner.shadowBlockIndex();
            Class<?> rt;
            try {
                rt = Class.forName("com.mcchajian.rt.mixin.RealShadowRuntime", true,
                        Thread.currentThread().getContextClassLoader());
            } catch (final Throwable t) {
                rt = Class.forName("com.mcchajian.rt.mixin.RealShadowRuntime");
            }
            final java.lang.reflect.Method m = rt.getMethod("resolveShadowBlockStateId",
                    int.class, Object.class, int.class);
            final Object r = m.invoke(null, Integer.valueOf(blockIndex), values,
                    Integer.valueOf(baseState));
            return r instanceof Number ? ((Number) r).intValue() : -1;
        } catch (final Throwable t) {
            if (System.getenv("MCCHAJIAN_BLOCK_STATES_DIAG") != null) {
                System.out.println("[block-states] resolve stateId failed for "
                        + owner.getClass().getName() + ": " + t);
            }
            return -1;
        }
    }

    static int resolveBlockStateId(class_2248 owner, java.util.Map values) {
        return resolveBlockStateId(owner, values, -1);
    }

    static String describe(class_2688 state) {
        String owner = String.valueOf(state.field_24739);
        if (state.field_24738 == null || state.field_24738.isEmpty()) return owner;
        var text = new java.util.StringJoiner(",", owner + "[", "]");
        state.field_24738.forEach((key, value) -> {
            var property = (class_2769)key;
            text.add(property.method_11899() + "=" + property.method_11901((Comparable)value));
        });
        return text.toString();
    }

    static void indexPoi(class_6880 holder, java.util.Set<class_2680> states) {
        Objects.requireNonNull(holder);
        var byState = class_7477.field_39301;
        // Refuse overlaps before publishing any part of the new registration.
        synchronized (byState) {
            for (var state : states) {
                if (byState.containsKey(state)) throw new IllegalStateException(state + " is defined in more than one PoI type");
            }
            for (var state : states) byState.put(state, holder);
        }
    }

    static Map values(class_2688 state) {
        return state.field_24738 == null ? Map.of() : Collections.unmodifiableMap(state.field_24738);
    }

    static Object cycle(class_2688 state, class_2769 property) {
        var values = property.method_11898();
        int current = values.indexOf(state.method_11654(property));
        return state.method_11657(property, (Comparable)values.get((current + 1) % values.size()));
    }

    static Object set(class_2688 state, class_2769 property, Comparable value, boolean optional) {
        boolean present = state.method_28498(property);
        if (!present && optional) return state;
        var owner = state.field_24739;
        var def = owner instanceof class_2248 block ? block.field_10647 : null;
        boolean complete = def != null && def.field_12315 != null;
        final boolean vanillaOwner = owner != null
                && owner.getClass().getName().startsWith("net.minecraft.");
        boolean knownInDef = false;
        if (complete) {
            try {
                var known = def.method_11663(property.method_11899());
                knownInDef = known == property || (known != null && known.equals(property));
            } catch (final Throwable ignored) {
                // 未知名：按缺失处理
            }
        }
        if (!present && complete && !knownInDef && vanillaOwner) {
            if (System.getenv("MCCHAJIAN_BLOCK_STATES_DIAG") != null) {
                System.out.println("[block-states] MISSING-PROP " + property.method_11899()
                        + " ownerCls=" + (owner == null ? "null" : owner.getClass().getName())
                        + " blockIdx=" + (owner instanceof class_2248 ? ((class_2248) owner).shadowBlockIndex() : -999)
                        + " defProps=" + (def == null || def.field_12316 == null ? "null" : def.field_12316.keySet())
                        + " stateId=" + (state instanceof class_2680 ? ((class_2680) state).shadowStateId() : -2)
                        + " stateOwner=" + (state.field_24739 == null ? "null" : state.field_24739.getClass().getName())
                        + " stateVals=" + (state.field_24738 == null ? "null" : state.field_24738.size()));
            }
            throw new IllegalArgumentException("Missing property: " + property.method_11899());
        }
        if (!property.method_11898().contains(value)) throw new IllegalArgumentException("Invalid " + property.method_11899() + ": " + value);
        final boolean haveValues = state.field_24738 != null;
        if (haveValues && present && Objects.equals(state.field_24738.get(property), value)) return state;
        if (complete && haveValues) {
            int index = 0;
            for (Object key : def.field_12316.values()) {
                var p = (class_2769)key;
                var domain = p.method_11898();
                index = index * domain.size()
                        + domain.indexOf(p == property ? value : state.method_11654(p));
            }
            return def.field_12315.get(index);
        }
        // 第 133 轮：C++ 默认态/属性态壳（无 values map）或未完成定义：累加已提供属性，
        // 以 baseStateId 的真实默认位为基线经 C++ mc_reg_state_merge 增量派生精确 stateId。
        // 模组方块在 runtime token 表登记后按 token 解析；未登记时保持 -1（不伪造）。
        if (!(state instanceof class_2680)) throw new UnsupportedOperationException("Missing state definition");
        var copy = new class_2680();
        var values = new Reference2ObjectArrayMap<>();
        if (state.field_24738 != null) values.putAll(state.field_24738);
        values.put(property, value);
        copy.setField_24739(owner);
        copy.setField_24738(copy.field_24738 = values);
        final int baseState = state instanceof class_2680 s ? s.shadowStateId() : -1;
        copy.shadowStateId(owner instanceof class_2248 ownerBlock
                ? resolveBlockStateId(ownerBlock, values, baseState) : -1);
        return copy;
    }
}
