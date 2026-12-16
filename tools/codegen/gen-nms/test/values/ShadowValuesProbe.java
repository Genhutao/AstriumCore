package valuesprobe;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.mojang.datafixers.Products.P4;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.*;

/** A genuine mod entrypoint. Tests run after class-loader transformations and native slot allocation. */
@SuppressWarnings({"unchecked", "rawtypes"})
public final class ShadowValuesProbe {
    private static int checked;
    private static void require(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        ++checked;
    }
    private static void rejects(Class<? extends RuntimeException> expected, Runnable task) {
        try { task.run(); } catch (RuntimeException e) {
            require(expected.isInstance(e), "wrong exception " + e.getClass());
            return;
        }
        throw new AssertionError("expected " + expected);
    }
    private static void network() {
        ByteBuf b = Unpooled.buffer();
        try {
            for (int n : new int[]{0, 1, 127, 128, 16383, 16384, 2097152, Integer.MAX_VALUE, -1, Integer.MIN_VALUE}) {
                b.clear();
                require(class_8703.method_53017(b, n) == b, "buffer identity");
                require(b.readableBytes() == class_8703.method_53015(n), "varint size");
                if (n < 0) require(b.readableBytes() == 5, "negative varint");
                require(class_8703.method_53016(b) == n && !b.isReadable(), "varint roundtrip");
            }
            b.clear().writeByte(128);
            rejects(IndexOutOfBoundsException.class, () -> class_8703.method_53016(b));
            b.clear().writeBytes(new byte[]{-1,-1,-1,-1,-1,0,42});
            rejects(RuntimeException.class, () -> class_8703.method_53016(b));
            require(b.readableBytes() == 1 && b.readUnsignedByte() == 42, "varint boundary");
        } finally { b.release(); }
        RuntimeException cause = new IllegalArgumentException("test");
        try { throw new class_10941(cause); } catch (io.netty.handler.codec.DecoderException e) {
            require(e.getCause() == cause && e instanceof class_10942, "decoder cause");
        }
        try { throw new class_2548("skip"); } catch (io.netty.handler.codec.EncoderException e) {
            require("skip".equals(e.getMessage()) && e instanceof class_9136.class_10944, "encoder marker");
        }
    }
    private static void properties() {
        class_1767 white = class_1767.field_7952, blue = class_1767.field_7966;
        class_2769 p = class_2754.method_11849("shade", class_1767.class, new class_1767[]{blue, white});
        require(p.method_11898().equals(List.of(blue, white)) && p.method_64218(white) == 1, "enum order");
        require(p.method_64218(class_1767.field_7946) == -1 && p.method_11900("orange").isEmpty(), "excluded");
        require(p.method_11900("blue").orElseThrow() == blue && p.method_11901(white).equals("white"), "name");
        require(class_2754.method_11848("shade", class_1767.class, v -> v != blue).method_11898().size() == 15, "predicate");
        require(class_2754.method_11850("shade", class_1767.class).method_11898().size() == 16, "all dyes");
        rejects(IllegalArgumentException.class, () -> class_2754.method_11847("shade", class_1767.class, List.of(white, white)));
        rejects(IllegalArgumentException.class, () -> p.method_30042(class_1767.field_7946));
        Codec<Comparable> codec = p.method_35308();
        require(codec.parse(JsonOps.INSTANCE, new JsonPrimitive("blue")).getOrThrow() == blue, "dfu parse");
        require(codec.parse(JsonOps.INSTANCE, new JsonPrimitive("red")).error().isPresent(), "dfu invalid");
        require(codec.encodeStart(JsonOps.INSTANCE, white).getOrThrow().getAsString().equals("white"), "dfu encode");
        class_2769 n = class_2758.method_11867("age", 2, 4);
        require(n.method_11898().equals(List.of(2,3,4)) && n.method_11900("5").isEmpty(), "integer range");
        require(n.method_64218(4) == 2 && n.method_11901(3).equals("3"), "integer bridge");
        rejects(IllegalArgumentException.class, () -> class_2758.method_11867("age", 2, 2));
        class_2769 flag = class_2746.method_11825("lit");
        require(flag.method_11900("true").orElseThrow() == Boolean.TRUE && flag.method_11900("True").isEmpty(), "boolean");
    }
    private static void records() {
        class_2960 first = class_2960.method_60654("z:a"), second = class_2960.method_60654("a:b");
        require(((Comparable)first).compareTo(second) < 0, "identifier uses path first");
        require(class_8051.field_41934.method_56690(7) == 77 && class_8051.field_41934.method_48399() == class_1304.field_6169, "helmet");
        class_6862 tag = new class_6862();
        class_5321 key = new class_5321();
        class_6880 holder = new class_6880() {};
        Map<?,?> map = Map.of(class_8051.field_41934, 2);
        class_1741 m = new class_1741(9, map, 11, holder, 1.75f, .25f, tag, key);
        require(m.comp_3166() == 9 && m.comp_2298() == map && m.comp_3167() == 11 && m.comp_2300() == holder, "material first four");
        require(m.comp_2303() == 1.75f && m.comp_2304() == .25f && m.comp_2301() == tag && m.comp_3168() == key, "material indexed loads");
        require(m.getComp_3168() == key && m.getComp_2301() == tag, "last reference slots");
        class_1299 type = class_1299.class_1300.method_5903(null, class_1311.field_6302).method_5905(key);
        var spawn = new class_5483.class_1964(type, 2, 5);
        require(spawn.comp_3488() == type && spawn.getComp_3488() == type && type.method_5891() == class_1311.field_6302, "spawn type");
        require(spawn.comp_3489() == 2 && spawn.comp_3490() == 5, "spawn counts");
        var misc = class_1299.class_1300.method_5903(null, class_1311.field_17715).method_5905(key);
        require(class_1299.field_6093 != null && new class_5483.class_1964(misc, 1, 2).comp_3488() == class_1299.field_6093, "MISC -> pig");
        class_9139 wire = new class_9139() {};
        class_9331 component = class_9331.method_57873().method_57881(Codec.INT).method_57882(wire).method_75507().method_57880();
        require(component.method_57875() == Codec.INT && component.method_57878() == wire, "component codecs");
        require(component.method_75506() && !component.method_57877(), "persistent and ignore swap");
        require(class_9331.method_57873().method_57882(wire).method_57880().method_57877(), "stream only");
        var base = class_10712.field_56318;
        var hidden = base.method_67215(component, true);
        require(base.method_67214(component) && !hidden.method_67214(component), "tooltip isolation");
        require(hidden.method_67215(component, true) == hidden && hidden.method_67215(component, false).method_67214(component), "tooltip restore");
        var template = class_8052.method_48418(new class_1792.class_1793());
        require(template.method_48423().size() == 4 && template.method_48413().size() == 7, "trim icons");
        require(template.method_48413().get(1).toString().equals("minecraft:container/slot/redstone_dust") && template.method_48421() != null, "trim label");
    }
    private static void placement() {
        class_6862 tag = new class_6862();
        var fluids = class_7923.field_41173;
        var water = class_3612.field_15910;
        var flowing = class_3612.field_15909;
        require(fluids.method_10204() == 5 && fluids.method_10200(2) == water && fluids.method_10200(4) == class_3612.field_15908, "fluid lookup and IDs");
        require(fluids.method_10200(6) == class_3612.field_15906 && class_3612.field_15906.method_15785().method_15769(), "empty default");
        require(water.method_15785().method_15771() && !flowing.method_15785().method_15771()
                && water.method_40178().comp_349() == water && water.method_15785().method_39360(water), "fluid identity");
        class_5281 level = new class_5281() {
            @Override public class_2680 method_8320(class_2338 pos) {
                require(pos.method_10263() == -5 && pos.method_10264() == 61 && pos.method_10260() == 10, "offset");
                return new class_2680() {
                    @Override public boolean method_26164(class_6862 actual) { return actual == tag; }
                    @Override public class_2248 method_26204() { return class_2246.field_10382; }
                    @Override public class_3610 method_26227() { return water.method_15785(); }
                };
            }
        };
        class_2338 pos = new class_2338(-7, 64, 6);
        class_2382 offset = new class_2382(2, -3, 4);
        var condition = class_6646.method_39908(offset, tag);
        require(class_6658.method_39618(condition).method_38918(new class_5444(level, null, Optional.empty()), null, pos), "placement");
        require(!class_6646.method_39908(offset, new class_6862()).test(level, pos), "nonmatching placement");
        require(class_6646.method_43289(offset, new class_3611[]{water, flowing}).test(level, pos), "water match");
        require(!class_6646.method_38886(offset, List.of(flowing)).test(level, pos), "water is not flowing");
        require(class_6646.method_43288(offset, new class_2248[]{class_2246.field_10382}).test(level, pos), "block match");
        require(!class_6646.method_38881(offset, List.of(class_2246.field_10124)).test(level, pos), "non-matching block");
        require(class_6646.method_43291(new class_3611[]{water}).test(level, new class_2338(-5, 61, 10)), "zero offset");
    }
    private static void loot() {
        require(class_3852.field_17056 == class_3852.method_66691("farmer")
                && class_3852.field_17056 == class_5321.method_29179(class_7924.field_41234, class_2960.method_60656("farmer")), "farmer key identity");
        require(class_3852.field_17053.method_29177().toString().equals("minecraft:butcher"), "butcher ID");
        var tables = class_39.method_270();
        require(tables.size() == 149 && tables == class_39.field_600 && tables.contains(class_39.field_842), "literal and dye tables");
        require(class_39.field_16751 == class_5321.method_29179(class_7924.field_50079, class_2960.method_60656("chests/village/village_cartographer")), "cartographer loot key");
        require(class_39.field_842.method_29177().toString().equals("minecraft:chests/stronghold_corridor"), "stronghold ID");
        require(class_39.field_52692.size() == 16 && class_39.field_52693.size() == 16
                && class_39.field_52692.get(class_1767.values()[3]) == class_5321.method_29179(class_7924.field_50079, class_2960.method_60656("entities/sheep/light_blue")), "dye tables");
        rejects(IllegalArgumentException.class, () -> class_39.method_269("chests/stronghold_corridor"));
        rejects(UnsupportedOperationException.class, tables::clear);
        Codec<class_85> codec = RecordCodecBuilder.create(instance -> {
            P4<RecordCodecBuilder.Mu<class_85>, Integer, Integer, List<class_5341>, List<class_117>> fields = class_85.method_53290(instance);
            return fields.apply(instance, class_85::new);
        });
        var defaults = codec.parse(JsonOps.INSTANCE, new JsonObject()).getOrThrow();
        require(defaults.field_995 == 1 && defaults.field_994 == 0 && defaults.field_988.isEmpty() && defaults.field_996.isEmpty(), "loot defaults");
        var type = new class_5342[1];
        class RequiresTool implements class_5341, java.util.function.Predicate<class_47> {
            @Override public class_5342 method_29325() { return type[0]; }
            @Override public java.util.Set method_293() { return java.util.Set.of(class_181.field_1229); }
            @Override public boolean test(class_47 ctx) { return ctx != null; }
        }
        class_5341 custom = new RequiresTool();
        type[0] = new class_5342(MapCodec.unit(custom));
        class_2378 registry = class_7923.field_41135;
        class_2378.method_10230(registry, class_2960.method_60654("probe:condition"), type[0]);
        boolean seen = false;
        for (Object entry : registry) if (entry == type[0]) seen = true;
        require(seen, "registry iteration");
        var input = JsonParser.parseString("{\"quality\":-2,\"weight\":7,\"conditions\":[{\"condition\":\"probe:condition\"}]}");
        var populated = codec.parse(JsonOps.INSTANCE, input).getOrThrow();
        require(populated.field_988.getFirst() == custom && populated.field_994 == -2 && populated.field_995 == 7, "typed loot");
        require(codec.encodeStart(JsonOps.INSTANCE, populated).getOrThrow().equals(input), "loot roundtrip");
        require(codec.parse(JsonOps.INSTANCE, JsonParser.parseString("{\"functions\":[{\"function\":\"probe:missing\"}]}")).error().isPresent(), "unknown function");
        var tool = class_181.field_1229;
        var params = class_173.field_51802;
        require(class_173.field_1178.size() == 25 && class_173.field_45856.parse(JsonOps.INSTANCE, new JsonPrimitive("enchanted_item")).getOrThrow() == params, "parameter set registry");
        require(params.method_778().equals(java.util.Set.of(tool, class_181.field_51805)) && params.method_777().equals(params.method_778()), "enchanted item keys");
        require(class_173.field_51801.method_778().size() == 4 && class_173.field_51801.method_777().size() == 6, "damage optional keys");
        require(tool.method_746().toString().equals("minecraft:tool") && !params.method_777().contains(class_169.method_64964("tool")), "context identity");
        var builder = new class_176.class_177().method_781(tool);
        rejects(IllegalArgumentException.class, () -> builder.method_780(tool));
        var copy = builder.method_782();
        builder.method_780(class_181.field_1224);
        require(copy.method_777().size() == 1 && builder.method_782().method_777().size() == 2, "context set snapshot");
        rejects(UnsupportedOperationException.class, () -> copy.method_778().clear());
        Codec<class_9698> effects = class_9698.method_60004(Codec.INT, params);
        var data = JsonParser.parseString("{\"effect\":14,\"requirements\":{\"condition\":\"probe:condition\"}}");
        var effect = effects.parse(JsonOps.INSTANCE, data).getOrThrow();
        require(effect.comp_2680().equals(14) && effect.comp_2681().get() == custom && effect.method_60006(new class_47()) && !effect.method_60006(null), "typed condition");
        require(effects.encodeStart(JsonOps.INSTANCE, effect).getOrThrow().equals(data), "conditional round-trip");
        require(effects.parse(JsonOps.INSTANCE, JsonParser.parseString("{\"effect\":1}")).getOrThrow().method_60006(null), "no requirements");
        require(effects.parse(JsonOps.INSTANCE, new JsonObject()).error().isPresent(), "effect required");
        var forbidden = class_9698.method_60004(Codec.INT, class_173.field_51801);
        require(forbidden.parse(JsonOps.INSTANCE, data).error().isPresent(), "tool not supplied by damage");
        var inline = JsonParser.parseString("{\"effect\":9,\"requirements\":[{\"condition\":\"probe:condition\"}]}");
        require(forbidden.parse(JsonOps.INSTANCE, inline).error().isPresent() && !effects.parse(JsonOps.INSTANCE, inline).getOrThrow().method_60006(null), "inline nested condition validation");
    }
    private static void blockTypes() {
        var spawner = class_2591.field_47352;
        var vault = class_2591.field_48859;
        var original = spawner.field_19315;
        var block = new class_2248();
        require(spawner.method_20526(class_2246.field_47336.method_9564()), "vanilla trial spawner");
        require(vault.method_20526(class_2246.field_48851.method_9564()), "vanilla vault");
        require(!spawner.method_20526(class_2246.field_48851.method_9564()), "vault is not a trial spawner");
        require(!spawner.method_20526(block.method_9564()), "unregistered block");
        spawner.addSupportedBlock(block);
        spawner.addSupportedBlock(block);
        require(!original.contains(block) && spawner.field_19315.size() == original.size() + 1, "copy on write");
        require(spawner.getField_19315() == spawner.field_19315, "valid set slot");
        require(spawner.method_20526(block.method_9564()) && !vault.method_20526(block.method_9564()), "per type support");
        require(!spawner.method_20526(new class_2248().method_9564()), "separate mod identities");
        rejects(UnsupportedOperationException.class, () -> spawner.field_19315.clear());
        require(class_9848.method_61318(1, .5f, .25f, 0) == 0xff7f3f00, "ARGB order and floor");
        var box = new class_238(1, .75, .5, .25, 0, .125);
        require(box.field_1323 == .25 && box.field_1325 == .75 && box.field_1321 == .125, "normalized AABB");
        var shape = class_259.method_1078(box);
        var same = class_2248.method_9541(4, 0, 2, 16, 12, 8);
        require(!shape.method_1110() && !class_259.method_1074(shape, same, class_247.field_16892), "AABB equals block box under XOR");
    }

    private static void registration() {
        var root = class_7923.field_41167;
        var loc = class_2960.method_60654("probe:block");
        var key = class_5321.method_29180(loc);
        var registry = new class_2370(key, com.mojang.serialization.Lifecycle.stable());
        require(root.method_63535(loc) == null && registry.method_46765() == key, "no builtin path collision");
        var writable = class_7923.field_41170;
        var registered = writable.method_10272(key, registry, null);
        require(registered.comp_349() == registry && root.method_63535(loc) == registry, "shared writable root");
        require(root.method_10223(loc).orElseThrow() == registered && root.method_17966(loc).orElseThrow() == registry, "holder vs value");
        require(root.method_63535(class_2960.method_60654("minecraft:block")) == class_7923.field_41175, "defaulted registry identity");
        var getter = class_7923.method_62715(registry);
        var entryId = class_2960.method_60654("probe:cluster");
        var entryKey = class_5321.method_29179(key, entryId);
        var before = getter.method_46747(entryKey);
        require(!before.method_40227() && !registry.method_10223(entryId).isPresent(), "unbound forward reference");
        var value = new Object();
        var holder = class_2378.method_47984(registry, entryKey, value);
        require(before == holder && before.method_40227() && before.comp_349() == value, "forward binding");
        require(registry.method_46746(entryKey).orElseThrow() == holder && registry.method_47983(value) == holder, "holder identity");
        require(registry.method_10206(value) == 0 && registry.method_10200(0) == value && registry.method_10200(1) == null, "numeric lookup");
        require(registry.method_10204() == 1 && !registry.method_35863() && registry.iterator().next() == value, "mapped registry iteration");
        require(registry.method_42017().findFirst().orElseThrow() == holder && registry.method_10220().findFirst().orElseThrow() == value, "registry streams");
        rejects(IllegalStateException.class, () -> class_2378.method_10230(registry, entryId, new Object()));
        var tag = class_6862.method_40092(key, class_2960.method_60654("probe:clusters"));
        var named = getter.method_46735(tag);
        require(named == getter.method_46733(tag).orElseThrow() && !named.method_62680() && named.method_40251() == tag, "forward tag");
        rejects(IllegalStateException.class, named::method_40247);
        named.method_40250(List.of(holder));
        require(named.method_62680() && named.method_40240(0) == holder && named.method_40247() == 1, "bound tag");
        var block = new class_2248();
        var direct = class_6885.method_40242(List.of(class_6880.method_40223(block)));
        var tool = new class_9424(List.of(class_9424.class_9425.method_58427(direct),
                class_9424.class_9425.method_58434(direct, 7.5f), class_9424.class_9425.method_58431(direct, 12)), 1, 2, false);
        require(tool.method_58425(block.method_9564()) == 7.5f && !tool.method_58426(block.method_9564()), "speed and drops use separate first match");
        require(tool.method_58425(new class_2248().method_9564()) == 1 && tool.comp_2500() == 2, "default speed and durability");
    }

    private static void vanillaValues() {
        var sounds = class_7923.field_41172; // Exercise registry access before GETSTATIC SoundEvents.
        require(sounds.method_10204() == 1838, "complete sound registry");
        require(sounds.method_10200(0) == class_3417.field_38365 && sounds.method_10200(329) == class_3417.field_14982, "sound protocol IDs");
        var horn = (class_3414) sounds.method_10200(808);
        require(horn.comp_3319().toString().equals("minecraft:item.goat_horn.sound.0"), "factory-only sound ID");
        var drink = class_3417.field_20613;
        require(drink.method_40227() && drink == class_3417.getField_20613(), "sound reference slot");
        require(sounds.method_10223(class_2960.method_60654("entity.generic.drink")).orElseThrow() == drink, "sound reference identity");
        require(((class_3414) drink.comp_349()).comp_3319().toString().equals("minecraft:entity.generic.drink"), "drink sound path");
        require(sounds.method_47983(class_3417.field_15191.comp_349()) == class_3417.field_15191, "base Holder field identity");
        var eventId = class_2960.method_60654("probe:bell");
        var variable = class_3414.method_47908(eventId);
        var fixed = class_3414.method_47909(eventId, 3.25f);
        require(variable.comp_3320().isEmpty() && fixed.comp_3320().orElseThrow().equals(3.25f) && !fixed.equals(variable), "sound range");
        Codec<Object> codec = sounds.method_39673(), refs = sounds.method_40294();
        var json = new JsonPrimitive("probe:bell");
        require(codec.parse(JsonOps.INSTANCE, json).error().isPresent() && codec.encodeStart(JsonOps.INSTANCE, variable).error().isPresent(), "unknown sound");
        var custom = class_2378.method_47985(sounds, eventId, variable);
        require(sounds.method_10206(variable) == 1838 && codec.parse(JsonOps.INSTANCE, json).getOrThrow() == variable, "live sound codec");
        require(refs.parse(JsonOps.INSTANCE, json).getOrThrow() == custom && refs.encodeStart(JsonOps.INSTANCE, custom).getOrThrow().equals(json), "live holder codec");
        require(refs.encodeStart(JsonOps.INSTANCE, class_6880.method_40223(variable)).error().isPresent(), "direct is not an entry");
        var health = class_5134.field_23716; // Also exercise the opposite initialization order.
        var attrs = class_7923.field_41190;
        var max = (class_1329) health.comp_349();
        var key = class_2960.method_60654("minecraft:max_health");
        require(attrs.method_10204() == 35 && attrs.method_10223(key).orElseThrow() == health && attrs.method_10206(max) == 19, "attribute ID and holder");
        require(health.method_40226(key) && !health.method_40225(class_5321.method_29179(sounds.method_46765(), key)), "registry part of holder key");
        require(max.method_26830().equals("attribute.name.max_health") && max.method_6169() == 20 && max.method_6168(), "max health");
        require(max.method_35061() == 1 && max.method_35062() == 1024 && max.getField_23697() == 20, "health bounds and slot");
        require(max.method_6165(Double.NaN) == 1 && max.method_6165(-5) == 1 && max.method_6165(2000) == 1024, "health clamp");
        require(!((class_1320) class_5134.field_23727.comp_349()).method_6168() && ((class_1320) class_5134.field_51579.comp_349()).field_51884 == class_1320.class_9764.field_51887, "attribute flags");
        rejects(IllegalArgumentException.class, () -> new class_1329("probe", 5, 0, 4));
        rejects(IllegalArgumentException.class, () -> new class_1329("probe", 5, 8, 3));
        var food = class_10128.method_62858().method_62851();
        var water = class_10128.method_62859().method_62851();
        require(food.comp_3085() == 1.6f && food.comp_3086() == class_1839.field_8950 && food.comp_3087() == class_3417.field_20614 && food.comp_3088(), "food defaults");
        require(water.comp_3086() == class_1839.field_8946 && water.comp_3087() == drink && !water.comp_3088(), "drink defaults");
        require(food.method_62841() == 32 && food.method_62842(24) && !food.method_62842(28) && !food.method_62842(23), "particle timing");
        var fast = class_10128.method_62859().method_62852(.8f).method_62857(custom).method_62851();
        require(fast.method_62841() == 16 && ((class_10136) fast.comp_3089().getFirst()).comp_3098() == custom && food.comp_3089().isEmpty(), "isolated effect lists");
    }

    private static void interactions() {
        var map = class_5620.field_27776;
        require(map.comp_1981().equals("water") && class_5620.field_27775.comp_1981().equals("empty") && class_5620.field_27777.comp_1981().equals("lava") && class_5620.field_28011.comp_1981().equals("powder_snow"), "cauldron names");
        var name = new JsonPrimitive("probe");
        var custom = class_5620.method_32206("probe");
        Codec<class_5620.class_8821> codec = class_5620.field_46590;
        require(codec.parse(JsonOps.INSTANCE, name).getOrThrow() == custom && codec.encodeStart(JsonOps.INSTANCE, map).getOrThrow().equals(new JsonPrimitive("water")), "cauldron codec");
        require(codec.parse(JsonOps.INSTANCE, new JsonPrimitive("missing")).error().isPresent(), "unknown cauldron");
        var item = new class_1792();
        Map<class_1792, class_5620> actions = map.comp_1982();
        var fallback = actions.get(item);
        require(fallback.interact(null, null, null, null, null, null) == class_1269.field_52423, "unknown cauldron item");
        actions.put(item, (s, w, p, player, hand, stack) -> class_1269.field_5812);
        require(actions.get(item).interact(null, null, null, null, null, null) == class_1269.field_5812 && !custom.comp_1982().containsKey(item), "isolated interaction");
        actions.remove(item);
        require(actions.get(item) == fallback, "remove restores fallback");
        var success = class_1269.field_5812;
        require(success.method_23665() && !class_1269.field_5811.method_23665() && !class_1269.field_52423.method_23665(), "consumes action");
        require(success.method_61395() && !success.method_61394().method_61395() && success.comp_2909() == class_1269.class_9861.field_52427, "swing and item context");
        var stack = new class_1799();
        require(success.method_61393(stack).method_61396() == stack && success.method_61396() == null, "transformed stack");
    }

    private static void vibrations() {
        var events = class_7923.field_41171;
        require(events.method_10204() == 60 && events.method_10200(0) == class_5712.field_28174.comp_349(), "event registry first");
        var step = class_5712.field_28155;
        var stepId = class_2960.method_60654("step");
        require(step == class_5712.getField_28155() && events.method_10223(stepId).orElseThrow() == step && events.method_10206(step.comp_349()) == 41, "step identity");
        require(events.method_10137().equals(stepId) && events.method_10200(-1) == step.comp_349() && events.method_60385().orElseThrow() == step, "default event");
        var unknown = class_2960.method_60654("probe:rumble");
        require(events.method_63535(unknown) == step.comp_349() && events.method_17966(unknown).isEmpty(), "default does not affect optional");
        require(((class_5712) step.comp_349()).comp_2193() == 16 && ((class_5712) class_5712.field_39485.comp_349()).comp_2193() == 10 && ((class_5712) class_5712.field_38244.comp_349()).comp_2193() == 32, "event radii");
        var key = class_5321.method_29179(class_7924.field_41273, stepId);
        require(key == step.method_40237() && key == class_5321.method_29179(events.method_46765(), stepId), "interned GameEvent key");
        require(class_8514.method_55783(step) == 1 && class_8514.method_51385(key) == 1 && class_8514.method_55783(class_5712.field_28178) == 15, "event frequencies");
        require(class_8514.method_55783(class_5712.field_38244) == 0 && class_8514.method_55783(class_6880.method_40223(step.comp_349())) == 0, "unknown / direct frequency");
        for (int i = 1; i <= 15; i++) {
            var resonance = class_8514.method_51386(i);
            require(resonance.method_29177().toString().equals("minecraft:resonate_" + i) && class_8514.method_51385(resonance) == i, "resonance " + i);
        }
        rejects(IndexOutOfBoundsException.class, () -> class_8514.method_51386(0));
        rejects(IndexOutOfBoundsException.class, () -> class_8514.method_51386(16));
        require(class_8514.method_51384(0f, 8) == 15 && class_8514.method_51384(4f, 8) == 8 && class_8514.method_51384(8f, 8) == 1, "redstone falloff");
        var custom = class_2378.method_47985(events, unknown, new class_5712(6));
        var map = (it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap) class_8514.field_44639;
        require(map.size() == 55 && map.put(class_5321.method_29179(events.method_46765(), unknown), 6) == 0, "add custom frequency");
        require(class_8514.method_55783(custom) == 6 && map.put(custom.method_40237(), 7) == 6 && class_8514.method_55783(custom) == 7, "custom frequency replacement");
        require(class_5712.field_51910.parse(JsonOps.INSTANCE, new JsonPrimitive("probe:rumble")).getOrThrow() == custom, "event codec");
    }

    private static void stacks() {
        var types = class_7923.field_49658;
        require(types.method_10204() == 104, "component registry first");
        var lore = class_9334.field_49632;
        var max = class_9334.field_50071;
        var repair = class_9334.field_49639;
        var damage = class_9334.field_49629;
        require(types.method_10200(11) == lore && lore == class_9334.getField_49632(), "lore identity");
        require(types.method_10206(max) == 1 && types.method_10206(damage) == 3, "component protocol IDs");
        require(types.method_10221(types.method_10200(103)).toString().equals("minecraft:shulker/color"), "last component");
        require(damage.method_75506() && !max.method_75506() && !lore.method_57877(), "component flags");
        require(class_9334.field_49640.method_57877() && class_9334.field_49640.method_57875() == null, "transient component");
        rejects(IllegalStateException.class, () -> class_9334.field_49640.method_57876());
        Codec<Integer> bounded = max.method_57876();
        require(bounded.parse(JsonOps.INSTANCE, new JsonPrimitive(0)).error().isPresent()
                && bounded.parse(JsonOps.INSTANCE, new JsonPrimitive(100)).error().isPresent()
                && bounded.parse(JsonOps.INSTANCE, new JsonPrimitive(99)).getOrThrow() == 99, "stack limit codec");
        require(types.method_10206(class_9334.field_49651) == 49, "potion contents protocol ID");
        require(class_9334.field_49651.method_57876().parse(JsonOps.INSTANCE, new JsonObject()).error().isPresent(), "no fake potion codec");
        var order = ShadowTooltipOrder.scrape();
        require(order.size() == 31 && order.get(19) == lore && order.get(20) == class_9334.field_49636 && order.getLast() == damage, "original ItemStack tooltip order");
        rejects(UnsupportedOperationException.class, order::clear);
        var b = Unpooled.buffer();
        try {
            damage.method_57878().encode(b, 320);
            require(b.readableBytes() == 2 && damage.method_57878().decode(b).equals(320) && !b.isReadable(), "damage wire");
        } finally { b.release(); }
        var common = class_9334.field_49627;
        require(common.method_57835() == 10 && common.method_58694(max).equals(64) && common.method_58694(lore) == class_9290.field_49340, "default prototype");
        require(common.method_58694(class_9334.field_56399) == class_3417.field_15075
                && class_9304.field_49385.method_57543() && class_9290.field_49340.comp_2400().isEmpty(), "default values");
        require(class_12127.field_63416.comp_5230() && class_12127.field_63416.comp_4978() == 0.2F
                && class_12126.field_63413.comp_4976() == 6, "use and swing");
        var empty = class_1799.field_8037;
        require(empty != null && empty.method_7960() && empty.method_7909() == class_1802.field_8162 && empty.method_7909() != null, "empty stack AIR");
        require(empty.method_57353() == class_9323.field_49584 && empty.method_57380() == class_9326.field_49588 && empty.method_7972() == empty, "empty view");
        require(class_1799.method_57355(null) == 0 && class_1799.method_57355(empty) == 31 * (31 + class_1802.field_8162.hashCode()) + class_9323.field_49584.hashCode(), "empty hash");
        var id = class_2960.method_60654("probe:bundle");
        var key = class_5321.method_29179(class_7924.field_41197, id);
        var props = new class_1792.class_1793().method_63686(key).method_7889(16);
        var item = new class_1792(props);
        var block = new class_2248();
        var bi = new class_1747(block, new class_1792.class_1793().method_7889(8));
        require(bi.field_7901 == block && bi.getField_7901() == block && bi.method_7711() == block && block.method_8389() == bi, "BlockItem association");
        require(new class_1799(bi, 3).method_7914() == 8 && bi.method_7882() == 8, "BlockItem prototype");
        require(item.method_57347().method_58694(class_9334.field_54199).equals(id) && item.method_7882() == 16, "model and stack limit");
        var stack = new class_1799(item, 9);
        require(stack.method_7909() == item && stack.method_7947() == 9 && stack.method_7914() == 16 && stack.method_7946(), "stack constructor");
        require(stack.getField_8038() == item && stack.getField_8031() == 9 && stack.getField_49270() == stack.field_49270, "stack native slots");
        props.method_7889(32);
        require(stack.method_7914() == 16 && stack.method_65359() == item.method_57347(), "immutable item prototype");
        require(stack.method_57379(repair, 4).equals(0) && stack.method_57381(lore) == class_9290.field_49340, "set and remove");
        var patch = stack.method_57380();
        var frozen = stack.method_65359();
        require(patch.method_57847() == 2 && patch.method_57845(max) == null && patch.method_57845(lore).isEmpty(), "three patch states");
        require(patch.method_58759().comp_2554().method_58694(repair).equals(4) && patch.method_58759().comp_2555().contains(lore), "split patch");
        require(patch.method_58757(k -> k == lore).method_57847() == 1, "forget removal");
        stack.method_7912(3);
        var copy = stack.method_7972();
        require(copy != stack && class_1799.method_7973(copy, stack) && copy.method_7965() == 3, "copy values");
        require(copy.field_49270.field_49655 == stack.field_49270.field_49655, "shared patch before write");
        int hash = class_1799.method_57355(copy);
        require(hash == 31 * (31 + item.hashCode()) + item.method_57347().hashCode() + 31 * patch.hashCode(), "stack hash");
        require(class_1799.method_57361(List.of(copy, empty)) == 31 * hash + class_1799.method_57355(empty), "list hash");
        require(stack.method_57368(repair, 0, i -> (Integer)i + 5).equals(4) && stack.method_58694(repair).equals(9), "update old value");
        require(!class_1799.method_31577(copy, stack) && class_1799.method_75222(copy, stack, k -> k == repair), "ignore component");
        require(frozen.method_58694(repair).equals(4) && copy.method_58694(repair).equals(4) && patch.method_57845(repair).get().equals(4), "copy-on-write");
        var part = copy.method_7971(3);
        require(part.method_7947() == 3 && copy.method_7947() == 6 && !class_1799.method_7973(copy, part) && class_1799.method_31577(copy, part) && class_1799.method_57355(part) == hash, "split/hash ignores count");
        var old = part.method_51164();
        require(old.method_7947() == 3 && part.method_7960() && part.method_7909() == class_1802.field_8162 && part.method_7947() == 0, "empty views after clear");
        part.method_7939(3);
        require(part.method_7909() == item && class_1799.method_7973(old, part), "restore count retains original item and data");
        var holder = class_6880.method_40223(item);
        require(new class_1799(holder).method_7909() == item && new class_1799(holder, 2).method_7947() == 2 && new class_1799(item).method_31574(item), "constructor overloads");
        require(class_1799.method_7973(new class_1799(holder, 6, patch), copy), "patch constructor");
        copy.method_57379(repair, 0);
        copy.method_57379(lore, class_9290.field_49340);
        require(copy.method_57380() == class_9326.field_49588 && !copy.method_65797(lore), "sanitize restored defaults");
        var edits = class_9326.method_57841().method_57853(damage).method_57854(repair, 0).method_57854(max, 5);
        var target = new class_1799(holder, 1, edits.method_57852());
        require(target.method_57380().method_57847() == 1 && target.method_7914() == 5, "sanitize patch constructor");
        target.method_57366(patch);
        require(!target.method_57826(lore) && target.method_58694(repair).equals(4) && target.method_7914() == 5, "merge patch");
        require(target.method_57353().method_57833().count() == target.method_57353().method_57835() && target.method_57353().method_57831().size() == 11, "iteration and size");
        require(target.method_66876(repair).comp_2444().equals(4) && target.method_66876(lore) == null, "typed lookup");
        var durable = new class_1792(new class_1792.class_1793().method_7895(32)).method_7854();
        require(durable.method_7963() && !durable.method_7946() && !durable.method_7986(), "durable default instance");
        durable.method_7974(99);
        require(durable.method_61657() && durable.method_7919() == 32 && durable.method_63692(), "damage clamped");
        durable.method_57379(class_9334.field_49630, class_3902.field_17274);
        require(!durable.method_7963(), "unbreakable");
        rejects(IllegalStateException.class, () -> new class_1792(new class_1792.class_1793().method_7895(5).method_7889(2)));
        Codec<class_9323> maps = class_9323.field_50234;
        var json = JsonParser.parseString("{\"minecraft:max_stack_size\":16,\"minecraft:damage\":8}");
        var parsed = maps.parse(JsonOps.INSTANCE, json).getOrThrow();
        require(parsed.method_58694(damage).equals(8) && maps.encodeStart(JsonOps.INSTANCE, parsed).getOrThrow().equals(json), "map codec round-trip");
        require(maps.parse(JsonOps.INSTANCE, JsonParser.parseString("{\"minecraft:damage\":-1}")).error().isPresent(), "reject invalid damage");
    }

    public static void check() {
        vanillaValues(); interactions(); vibrations(); stacks();
        network(); properties(); records(); placement(); loot(); blockTypes(); registration();
        System.out.println("[shadow-values] PASS checks=" + checked);
    }
}
