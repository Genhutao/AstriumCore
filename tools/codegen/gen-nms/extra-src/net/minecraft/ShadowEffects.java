package net.minecraft;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.DecoderException;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import java.util.Optional;
import net.minecraft.class_1322.class_1323;

/** Effect values used by Fabric registry entries and potion definitions. */
@SuppressWarnings({"unchecked", "rawtypes"})
final class ShadowEffects {
    private ShadowEffects() {}

    static void effect(class_1291 effect, class_4081 category, int color) {
        effect.setField_18270(effect.field_18270 = category);
        effect.setField_5886(effect.field_5886 = color);
        effect.setField_5885(effect.field_5885 = new Object2ObjectOpenHashMap<>());
        effect.setField_50114(effect.field_50114 = Optional.empty());
    }

    static MapCodec<class_1322> modifierCodec() {
        Codec<class_2960> id = Codec.stringResolver(class_2960::toString, class_2960::method_12829);
        Codec<class_1323> operation = class_1323.field_45742;
        return RecordCodecBuilder.mapCodec(instance -> instance.group(
                id.fieldOf("id").forGetter(class_1322::comp_2447),
                Codec.DOUBLE.fieldOf("amount").forGetter(class_1322::comp_2449),
                operation.fieldOf("operation").forGetter(class_1322::comp_2450)
        ).apply(instance, class_1322::new));
    }

    static final class OperationWire implements class_9139 {
        @Override public Object decode(Object source) {
            return class_1323.field_48325.apply(class_8703.method_53016((ByteBuf)source));
        }
        @Override public void encode(Object dest, Object value) {
            class_8703.method_53017((ByteBuf)dest, ((class_1323)value).method_56082());
        }
    }

    static final class ModifierWire implements class_9139 {
        @Override public Object decode(Object source) {
            var buf = (ByteBuf)source;
            var id = class_2960.method_12829(ShadowBlockItems.readString(buf, 32767));
            if (id == null) throw new DecoderException("Invalid attribute modifier id");
            return new class_1322(id, buf.readDouble(), (class_1323)class_1323.field_48326.decode(buf));
        }
        @Override public void encode(Object dest, Object value) {
            var buf = (ByteBuf)dest;
            var modifier = (class_1322)value;
            ShadowBlockItems.writeString(buf, modifier.comp_2447.toString(), 32767);
            buf.writeDouble(modifier.comp_2449);
            class_1323.field_48326.encode(buf, modifier.comp_2450);
        }
    }

    static void copyDetails(class_1293 target, class_1293 source) {
        target.setField_5895(target.field_5895 = source.field_5895);
        target.setField_5893(target.field_5893 = source.field_5893);
        target.setField_5892(target.field_5892 = source.field_5892);
        target.setField_5890(target.field_5890 = source.field_5890);
        target.setField_5889(target.field_5889 = source.field_5889);
    }

    static boolean update(class_1293 active, class_1293 incoming) {
        if (!active.field_5896.equals(incoming.field_5896)) {
            org.slf4j.LoggerFactory.getLogger(class_1293.class).warn("This method should only be called for matching effects!");
        }
        boolean changed = false;
        if (incoming.field_5893 > active.field_5893) {
            // A stronger but shorter effect temporarily hides the old one, including its chain.
            if (incoming.method_48561(active)) {
                var hidden = new class_1293(active);
                hidden.setField_21830(hidden.field_21830 = active.field_21830);
                active.setField_21830(active.field_21830 = hidden);
            }
            active.setField_5893(active.field_5893 = incoming.field_5893);
            active.setField_5895(active.field_5895 = incoming.field_5895);
            changed = true;
        } else if (active.method_48561(incoming)) {
            if (active.field_5893 == incoming.field_5893) {
                active.setField_5895(active.field_5895 = incoming.field_5895);
                changed = true;
            } else if (active.field_21830 == null) {
                active.setField_21830(active.field_21830 = new class_1293(incoming));
            } else {
                active.field_21830.method_5590(incoming);
            }
        }
        if (changed || active.field_5892 && !incoming.field_5892) {
            active.setField_5892(active.field_5892 = incoming.field_5892);
            changed = true;
        }
        if (active.field_5890 != incoming.field_5890) {
            active.setField_5890(active.field_5890 = incoming.field_5890);
            changed = true;
        }
        if (active.field_5889 != incoming.field_5889) {
            active.setField_5889(active.field_5889 = incoming.field_5889);
            changed = true;
        }
        return changed;
    }

    static class_1293.class_9195 details(class_1293 effect) {
        return new class_1293.class_9195(effect.method_5578(), effect.method_5584(), effect.method_5591(),
                effect.method_5581(), effect.method_5592(), Optional.ofNullable(effect.field_21830).map(ShadowEffects::details));
    }

    static class_1293 hidden(class_6880 effect, class_1293.class_9195 details) {
        return details.comp_2297.isPresent() ? new class_1293(effect, (class_1293.class_9195)details.comp_2297.get()) : null;
    }

    static class_1293 scaled(class_1293 effect, float scale) {
        var copy = new class_1293(effect);
        copy.setField_5895(copy.field_5895 = copy.method_48558(ticks -> Math.max(1, (int)Math.floor(ticks * scale))));
        return copy;
    }

    static int hash(class_1293 effect) {
        int hash = 31 * effect.field_5896.hashCode() + effect.field_5895;
        hash = 31 * hash + effect.field_5893;
        hash = 31 * hash + (effect.field_5892 ? 1 : 0);
        hash = 31 * hash + (effect.field_5890 ? 1 : 0);
        return 31 * hash + (effect.field_5889 ? 1 : 0);
    }
}
