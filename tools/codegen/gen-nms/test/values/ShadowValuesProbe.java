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

    private static void uuid() throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        com.mojang.brigadier.arguments.ArgumentType<java.util.UUID> arg = class_5242.method_27643();
        String text = "dd12be42-52a9-4a91-a8a1-11c01849e498";
        require(arg.getExamples().contains(text), "UUID examples");
        var id = java.util.UUID.fromString(text);
        var reader = new com.mojang.brigadier.StringReader("x " + text.toUpperCase(java.util.Locale.ROOT) + " next");
        reader.setCursor(2);
        require(arg.parse(reader).equals(id) && reader.getRemaining().equals(" next"), "UUID reader cursor");
        for (var bad : List.of("-", "0aa", "no", "")) {
            var invalid = new com.mojang.brigadier.StringReader("x " + bad);
            invalid.setCursor(2);
            try { arg.parse(invalid); throw new AssertionError("invalid UUID accepted"); }
            catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
                require(e.getCursor() == 2 && invalid.getCursor() == 2 && e.getInput().equals("x " + bad)
                        && e.getType() == class_5242.field_24318, "UUID failure context");
            }
        }
        var dispatcher = new com.mojang.brigadier.CommandDispatcher<Object>();
        dispatcher.register(com.mojang.brigadier.builder.LiteralArgumentBuilder.literal("machine").then(
                com.mojang.brigadier.builder.RequiredArgumentBuilder.argument("id", arg)
                        .executes(ctx -> id.equals(class_5242.method_27645(ctx, "id")) ? 77 : -1)));
        require(dispatcher.execute("machine " + text, new Object()) == 77, "Brigadier UUID dispatch");
    }

    private static void trades() {
        var normal = class_3853.field_17067;
        var experimental = class_3853.field_45128;
        var wandering = class_3853.field_17724;
        require(normal.size() == 13 && experimental.size() == 2 && wandering.size() == 3, "trade table sizes");
        rejects(UnsupportedOperationException.class, () -> experimental.put(class_3852.field_17056, Map.of()));
        var pools = new java.util.ArrayList<class_3853.class_1652[]>();
        for (var table : List.of(normal, experimental)) {
            for (Object profession : table.values()) {
                var levels = (it.unimi.dsi.fastutil.ints.Int2ObjectMap)profession;
                require(levels.size() == 5, "profession levels");
                for (int i = 1; i <= 5; ++i) pools.add((class_3853.class_1652[])levels.get(i));
            }
        }
        for (int i = 0; i < 3; ++i) {
            var pool = (org.apache.commons.lang3.tuple.Pair)wandering.get(i);
            var entries = (class_3853.class_1652[])pool.getLeft();
            require(entries.length == new int[]{6,15,73}[i] && pool.getRight().equals(i == 2 ? 5 : 2), "trader pool " + i);
            pools.add(entries);
        }
        int fixed = 0, dynamic = 0;
        for (var pool : pools) for (var listing : pool) {
            class_1914 o;
            try { o = listing.method_7246(null, null, null); }
            catch (UnsupportedOperationException e) {
                if (!e.getMessage().startsWith("Dynamic trade not implemented: ")) throw e;
                ++dynamic;
                continue;
            }
            var a = o.method_19272();
            var b = o.method_8247().method_7972();
            require(!a.method_7960() && !o.method_8250().method_7960() && o.method_8248() > 0
                    && o.method_16953(a, b) && a.method_7960() && b.method_7960(), "fixed quote " + fixed);
            ++fixed;
        }
        require(fixed == 349 && dynamic == 111, "unresolved dynamic listings must not quote");
        var farmer = (it.unimi.dsi.fastutil.ints.Int2ObjectMap)normal.get(class_3852.field_17056);
        var level1 = (class_3853.class_1652[])farmer.get(1);
        var wheat = level1[0].method_7246(null, null, null);
        var empty = class_1799.field_8037;
        var emerald = class_1802.field_8687;
        require(level1.length == 5 && wheat.method_8246().method_7909() == class_1802.field_8861
                && wheat.method_8246().method_7947() == 20 && wheat.method_8248() == 16 && wheat.method_19279() == 2
                && wheat.method_8250().method_7909() == emerald && wheat.method_8256(), "20 wheat for emerald");
        var tooFew = new class_1799(class_1802.field_8861, 19);
        require(!wheat.method_16953(tooFew, empty) && tooFew.method_7947() == 19, "no partial payment");
        tooFew.method_7933(2);
        require(!wheat.method_16953(tooFew, new class_1799(emerald)) && tooFew.method_7947() == 21, "reject extra input");
        require(wheat.method_16953(tooFew, empty) && tooFew.method_7947() == 1 && wheat.method_8249() == 0, "take != increaseUses");
        wheat.method_8244();
        require(wheat.method_8249() == 1 && wheat.getField_9147() == 1 && wheat.method_21834(), "uses and shadow slot");
        wheat.method_8254(); wheat.method_19274();
        require(wheat.method_8255() && wheat.method_21725() == 16 && wheat.method_19272().method_7947() == 36, "demand");
        wheat.method_19273(-200);
        require(wheat.method_19272().method_7947() == 1 && wheat.method_8246().method_7947() == 20, "price floor");
        wheat.method_8245(400);
        require(wheat.method_19272().method_7947() == 64, "price cap");
        var copy = wheat.method_53881(); copy.method_8250().method_7939(0); copy.method_19275(); copy.method_19276();
        require(wheat.method_19277() == 200 && wheat.method_8255() && !wheat.method_8250().method_7960()
                && !copy.method_21834() && copy.method_19277() == 0 && copy.method_21725() == 16, "independent copy");
        var bread = level1[4].method_7246(null, null, null);
        require(bread.method_8250().method_7909() == class_1802.field_8229 && bread.method_18019().method_7947() == 6, "bread output");
        var stews = (class_3853.class_1652[])farmer.get(4);
        for (int i = 1; i <= 6; i++) {
            var stew = stews[i].method_7246(null, null, null).method_18019();
            var effects = (class_9298)stew.method_58694(class_9334.field_49652);
            var entry = (class_9298.class_8751)effects.comp_2416().get(0);
            require(stew.method_7909() == class_1802.field_8766 && entry.comp_1838() != null
                    && entry.comp_1839() == new int[]{100,160,140,120,280,7}[i-1], "stew effect " + i);
        }
        var damage = class_9334.field_49629;
        var builder = class_9329.method_57862().method_57872(damage, 3);
        rejects(IllegalArgumentException.class, () -> builder.method_57872(damage, 4));
        var predicate = builder.method_57871();
        builder.method_57872(class_9334.field_50071, 12);
        require(predicate.equals(class_9329.method_66877(damage, 3)) && !predicate.method_57867(), "frozen exact predicate");
        var cost = new class_9306(class_1802.field_8861, 2).method_57554(b -> ((class_9329.class_9330)b).method_57872(damage, 3));
        var two = new class_1914(new class_9306(emerald), Optional.of(cost), new class_1799(class_1802.field_8229, 3), 6, 5, 0.05F);
        var a = new class_1799(emerald, 2); var b = cost.comp_2427().method_7972();
        require(b.method_58694(damage).equals(3) && predicate.test(b) && cost.getComp_2425() == 2, "component patch");
        b.method_57379(damage, 4);
        require(!two.method_16953(a, b) && a.method_7947() == 2 && b.method_7947() == 2, "reject wrong secondary component");
        b.method_57379(damage, 3);
        require(two.method_16953(a, b) && a.method_7947() == 1 && b.method_7960(), "two-input take");
    }

    private static final class ActionObserver extends class_1937 {
        final class_2338 pos = new class_2338(-7, 64, 9);
        class_2680 above;
        class_2680 result;
        int events;
        @Override public class_2680 method_8320(class_2338 where) {
            require(where.method_10263() == -7 && where.method_10264() == 65 && where.method_10260() == 9, "air above");
            return above;
        }
        @Override public boolean method_8652(class_2338 p, class_2680 target, int flags) {
            require(p == pos && flags == 11, "tilling update flags/pos");
            result = target;
            return true;
        }
        @Override public void method_43276(class_6880 event, class_2338 p, class_5712.class_7397 ctx) {
            require(event != null && event == class_5712.field_28733 && p == pos && ctx.comp_713() == null
                    && ctx.comp_714() == result && ctx.getComp_714() == result, "tilling event context");
            ++events;
        }
    }

    private static void farming() {
        var foods = class_1646.field_18526;
        require(foods.equals(Map.of(class_1802.field_8229, 4, class_1802.field_8567, 1,
                class_1802.field_8179, 1, class_1802.field_8186, 1)) && class_1646.field_30602 == 12, "vanilla food points");
        rejects(UnsupportedOperationException.class, () -> foods.put(class_1802.field_8687, 1));
        var compost = class_3962.field_17566;
        require(compost.size() == 115 && compost.defaultReturnValue() == -1F && compost.getFloat(class_1802.field_8687) == -1F,
                "compost defaults");
        var chances = new java.util.HashMap<Float, Integer>();
        for (Object value : compost.values()) chances.merge((Float)value, 1, Integer::sum);
        require(chances.equals(Map.of(0.3F, 45, 0.5F, 11, 0.65F, 46, 0.85F, 11, 1F, 2)), "compost histogram");
        require(compost.getFloat(class_1802.field_8317) == 0.3F && compost.getFloat(class_1802.field_8229) == 0.85F
                && compost.getFloat(class_1802.field_8741) == 1F, "compost vanilla prices");
        var custom = new class_1792();
        class_3962.method_17753(0.2F, custom);
        compost.removeFloat(class_1802.field_8741);
        class_3962.method_17758();
        require(compost.getFloat(class_1802.field_8741) == 1F && compost.removeFloat(custom) == 0.2F, "compost re-bootstrap");
        require(class_3962.field_17565 == class_2741.field_17586 && class_3962.field_17565.method_11898().size() == 9,
                "compost levels");
        var cost = new class_9306(class_1802.field_8861, 2);
        var same = new class_9306(cost.comp_2424(), 2, cost.comp_2426(), cost.comp_2427());
        require(cost.equals(same) && same.equals(cost) && cost.hashCode() == same.hashCode()
                && cost.toString().contains("count=2") && !cost.equals(new class_9306(cost.comp_2424(), 2, cost.comp_2426())),
                "cost record includes prototype identity");
        var world = new ActionObserver();
        var loc = new class_243(-6.5, 65, 9.5);
        var hit = new class_3965(loc, class_2350.field_11036, world.pos, true);
        var down = hit.method_17779(class_2350.field_11033);
        var miss = class_3965.method_17778(loc, class_2350.field_11033, world.pos).method_62876();
        require(miss.method_17783() == class_239.class_240.field_1333 && miss.method_62877() && !miss.method_17781()
                && hit.method_17783() == class_239.class_240.field_1332 && !hit.method_62877() && down.method_17781()
                && hit.method_29328(world.pos.method_10084()).method_17777().method_10264() == 65, "hit copies");
        var stack = new class_1799(custom);
        var upCtx = new class_1838(world, null, class_1268.field_5808, stack, hit);
        var downCtx = new class_1838(world, null, class_1268.field_5808, stack, down);
        require(upCtx.method_17698() == loc && upCtx.method_20287() == class_1268.field_5808 && upCtx.method_17699()
                && upCtx.method_8041() == stack && upCtx.getField_17543() == hit && hit.getField_1329() == loc, "use context");
        var actions = class_1794.field_8023;
        require(actions.size() == 5, "vanilla tillables");
        for (var soil : List.of(class_2246.field_10219, class_2246.field_10194, class_2246.field_10566,
                class_2246.field_10253, class_2246.field_28685)) {
            var pair = (com.mojang.datafixers.util.Pair<java.util.function.Predicate<class_1838>,
                    java.util.function.Consumer<class_1838>>)actions.get(soil);
            boolean rooted = soil == class_2246.field_28685;
            world.above = class_2246.field_10566.method_9564();
            require(pair.getFirst().test(upCtx) == rooted && pair.getFirst().test(downCtx) == rooted, "obstructed tilling");
            for (var air : List.of(class_2246.field_10124, class_2246.field_10243, class_2246.field_10543)) {
                world.above = air.method_9564();
                require(pair.getFirst().test(upCtx) && pair.getFirst().test(downCtx) == rooted, "tilling face");
            }
            if (!rooted) {
                world.result = null;
                pair.getSecond().accept(upCtx);
                require(world.result.method_26204() == (soil == class_2246.field_10253 ? class_2246.field_10566 : class_2246.field_10362),
                        "tilling target");
            }
        }
        require(world.events == 4, "block change count");
    }

    private static final class Projectile extends class_1792 implements class_9463 {
        final class_9464 config = class_9464.method_58663().method_58665(2.5F).method_58669(0.8F)
                .method_58666(1002).method_58667((source, face) -> source.method_53906()).method_58664();
        @Override public class_9464 method_58653() { return config; }
    }

    private static void dispenser() {
        var config = class_9463.class_9464.field_50147;
        require(config.comp_2545() == 6F && config.comp_2546() == 1.1F && config.comp_2547().isEmpty(), "default dispense");
        var projectile = new Projectile();
        var notProjectile = new class_1792();
        rejects(IllegalArgumentException.class, () -> class_2315.method_58681(notProjectile));
        require(!class_2315.field_10919.containsKey(notProjectile), "bad registration must not publish");
        class_2315.method_58681(projectile);
        var behavior = (class_2965)class_2315.field_10919.get(projectile);
        var custom = behavior.getField_50244();
        require(behavior.getField_50243() == projectile && custom == projectile.config && custom.comp_2545() == 2.5F
                && custom.comp_2546() == 0.8F && custom.comp_2547().orElseThrow() == 1002, "projectile override");
        var pos = new class_2338(-5, 62, 16);
        var state = new class_2680();
        var source = new class_2342(null, pos, state, null);
        rejects(IllegalArgumentException.class, () -> state.method_11654(class_2315.field_10918));
        state.setField_24738(state.field_24738 = new it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap());
        int[][] axes = {{0,-1,0}, {0,1,0}, {0,0,-1}, {0,0,1}, {-1,0,0}, {1,0,0}};
        for (var dir : class_2350.values()) {
            int[] normal = axes[dir.ordinal()];
            state.field_24738.put(class_2315.field_10918, dir);
            var v = config.comp_2544().getDispensePosition(source, dir);
            var c = custom.comp_2544().getDispensePosition(source, dir);
            require(Math.abs(v.method_10216() - (-4.5 + normal[0] * 0.7)) < 1e-10
                    && Math.abs(v.method_10214() - (62.6 + normal[1] * 0.7)) < 1e-10
                    && Math.abs(v.method_10215() - (16.5 + normal[2] * 0.7)) < 1e-10
                    && c.method_10216() == -4.5 && c.method_10214() == 62.5 && c.method_10215() == 16.5, "face " + dir.ordinal());
        }
    }

    private static void spawnGroups() {
        var groups = class_1311.values();
        require(groups.length == 8 && groups[7] == class_1311.field_17715, "vanilla category count");
        String[] names = {"monster", "creature", "ambient", "axolotls", "underground_water_creature",
                "water_creature", "water_ambient", "misc"};
        int[] caps = {70, 10, 15, 5, 5, 5, 20, -1};
        Codec<class_1311> codec = class_1311.field_24655;
        for (int i = 0; i < groups.length; ++i) {
            var value = groups[i];
            require(value.ordinal() == i && value.method_6133().equals(names[i]) && value.method_15434().equals(names[i])
                    && value.method_6134() == caps[i] && value.method_6136() == (i != 0)
                    && value.method_6135() == (i == 1 || i == 7) && value.method_27919() == (i == 6 ? 64 : 128)
                    && value.method_27920() == 32, "spawn category " + i);
            var name = new JsonPrimitive(names[i]);
            var id = new JsonPrimitive(i);
            require(codec.encodeStart(JsonOps.INSTANCE, value).getOrThrow().equals(name)
                    && codec.parse(JsonOps.INSTANCE, name).getOrThrow() == value
                    && codec.encodeStart(JsonOps.COMPRESSED, value).getOrThrow().equals(id)
                    && codec.parse(JsonOps.COMPRESSED, id).getOrThrow() == value, "spawn codec " + i);
        }
        rejects(IllegalArgumentException.class, () -> class_1311.valueOf("FRIENDSANDFOES_GLARES"));
        require(codec.parse(JsonOps.INSTANCE, new JsonPrimitive("friendsandfoes:glares")).error().isPresent()
                && codec.parse(JsonOps.COMPRESSED, new JsonPrimitive(8)).error().isPresent()
                && codec.parse(JsonOps.COMPRESSED, new JsonPrimitive(-1)).error().isPresent(), "no implicit extensions");
    }

    private static void identityMaps() {
        var map = class_3513.method_37913(1);
        var sparse = new String("equal");
        var equal = new String("equal");
        map.method_15230(sparse, 128);
        require(map.method_10204() == 1 && map.method_10206(equal) == -1 && map.method_10206(sparse) == 128
                && map.method_10200(127) == null && map.method_10200(128) == sparse, "sparse identity");
        require(map.method_15225(equal) == 0 && map.method_39974(0) == equal && map.method_56158(sparse) == 128,
                "first hole");
        var ordered = new java.util.ArrayList<Object>();
        ordered.add(equal);
        for (int i = 1; i <= 512; ++i) {
            Object item = i == 128 ? sparse : new String("equal");
            if (i != 128) require(map.method_15225(item) == i, "contiguous ID after growth " + i);
            ordered.add(item);
        }
        var copy = map.method_39940();
        map.method_15229();
        require(map.method_10204() == 0 && !map.iterator().hasNext() && !map.method_34904(equal)
                && !map.method_34903(128) && map.method_10200(-1) == null && map.method_10200(100000) == null,
                "clear both directions");
        rejects(IllegalArgumentException.class, () -> map.method_56158(sparse));
        rejects(IllegalArgumentException.class, () -> map.method_39974(0));
        require(map.method_15225(sparse) == 0 && map.getField_15648() == 1 && map.getField_15649() == 1,
                "reuse and slot sync");
        var it = copy.iterator();
        for (int i = 0; i < ordered.size(); ++i) {
            Object item = ordered.get(i);
            require(it.next() == item && copy.method_10200(i) == item && copy.method_10206(item) == i,
                    "copy order/identity " + i);
        }
        require(!it.hasNext() && copy.method_10204() == 513 && copy.getField_15647() != map.getField_15647(),
                "independent indexes");
    }

    private static void trackedWire(ByteBuf b, int id, Object value, String hex) {
        var codec = class_2943.method_12721(id).codec();
        codec.encode(b.clear(), value);
        require(io.netty.buffer.ByteBufUtil.hexDump(b).equals(hex), "wire bytes " + id + ": " + io.netty.buffer.ByteBufUtil.hexDump(b));
        Object restored = codec.decode(b);
        require(value.equals(restored) && !b.isReadable(), "wire restore " + id);
    }

    private static void trackedData() {
        int[] fields = {13319,13327,39965,13320,13326,13317,13325,13322,13323,13316,13324,13315,13321,
            55584,13312,42236,13314,49774,17207,17910,18238,38826,56413,49713,57073,38827,55583,
            56523,64257,38825,39017,42543,47707,61080,61079,42237,42235,63001,64258};
        require(class_2943.field_13328.method_10204() == fields.length && class_2943.method_12721(-1) == null
                && class_2943.method_12721(fields.length) == null, "vanilla serializer count");
        try {
            for (int id = 0; id < fields.length; ++id) {
                var serializer = class_2943.method_12721(id);
                require(serializer != null && class_2943.method_12719(serializer) == id && serializer.codec() != null
                        && class_2943.class.getField("field_" + fields[id]).get(null) == serializer
                        && class_2943.class.getMethod("getField_" + fields[id]).invoke(null) == serializer, "registration " + id);
            }
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        var stack = new class_1799(new class_1792(), 4);
        var copy = (class_1799)class_2943.field_13322.method_12714(stack);
        copy.method_7939(1);
        require(stack.method_7947() == 4 && copy.method_7947() == 1 && stack.method_7909() == copy.method_7909(), "metadata item copy");
        var key = class_1642.field_7425;
        require(class_1297.field_5990.comp_2327() == 0 && class_1297.field_6032.comp_2327() == 1
                && class_1297.field_18064.comp_2327() == 6 && class_1297.field_27858.comp_2327() == 7
                && class_1309.field_6257.comp_2327() == 8 && class_1309.field_6247.comp_2327() == 9
                && class_1309.field_18073.comp_2327() == 14 && class_1308.field_6193.comp_2327() == 15
                && class_1642.field_7434.comp_2327() == 16 && class_1642.field_7427.comp_2327() == 17
                && key.comp_2327() == 18, "villager inheritance");
        require(key.getComp_2327() == key.comp_2327() && key.getComp_2328() == key.comp_2328()
                && key.equals(class_2943.field_13327.method_12717(18)) && key.hashCode() == 18
                && key.toString().equals("<entity data: 18>"), "accessor id equality");
        class Parent {} class A extends Parent {} class B extends Parent {}
        class Limit {}
        var ints = class_2943.field_13327;
        require(class_2945.method_12791(Parent.class, ints).comp_2327() == 0
                && class_2945.method_12791(A.class, ints).comp_2327() == 1
                && class_2945.method_12791(A.class, ints).comp_2327() == 2
                && class_2945.method_12791(B.class, ints).comp_2327() == 1, "siblings do not share counters");
        for (int i = 0; i <= 254; ++i) require(class_2945.method_12791(Limit.class, ints).comp_2327() == i, "tracked id " + i);
        rejects(IllegalArgumentException.class, () -> class_2945.method_12791(Limit.class, ints));
        ByteBuf b = Unpooled.directBuffer();
        try {
            trackedWire(b, 0, (byte)-2, "fe"); trackedWire(b, 1, -1, "ffffffff0f");
            trackedWire(b, 2, Long.MIN_VALUE, "80808080808080808001"); trackedWire(b, 3, 1.25F, "3fa00000");
            trackedWire(b, 4, "火a", "04e781ab61"); trackedWire(b, 8, true, "01");
            trackedWire(b, 9, new class_2379(450, -405, Float.NaN), "42b40000c234000000000000");
            trackedWire(b, 10, new class_2338(-1, -64, -1), "ffffffffffffffc0");
            trackedWire(b, 11, Optional.empty(), "00");
            trackedWire(b, 11, Optional.of(new class_2338(1, 2, 3)), "010000004000003002");
            trackedWire(b, 12, class_2350.values()[4], "04");
            trackedWire(b, 19, java.util.OptionalInt.empty(), "00"); trackedWire(b, 19, java.util.OptionalInt.of(127), "8001");
            trackedWire(b, 20, class_4050.values()[17], "11");
            trackedWire(b, 35, new org.joml.Vector3f(1,2,3), "3f8000004000000040400000");
            trackedWire(b, 36, new org.joml.Quaternionf(), "0000000000000000000000003f800000");
            trackedWire(b, 38, class_1306.values()[1], "01");
            require(class_2943.field_13321.codec().decode(b.clear().writeByte(8)) == class_2350.values()[2]
                    && class_2943.field_18238.codec().decode(b.clear().writeByte(77)) == class_4050.values()[0], "enum fallback");
            rejects(io.netty.handler.codec.EncoderException.class, () -> class_2943.field_13326.codec().encode(b.clear(), "x".repeat(32768)));
            rejects(io.netty.handler.codec.DecoderException.class, () -> class_2943.field_13326.codec().decode(b.clear().writeByte(9)));
            rejects(UnsupportedOperationException.class, () -> class_2943.field_13322.codec().encode(b.clear(), stack));
            require(b.writerIndex() == 0, "no fabricated payload");
            var plus = ints.codec().method_56432(x -> 1 + (int)x, x -> (int)x - 1);
            plus.encode(b.clear(), 301);
            require(io.netty.buffer.ByteBufUtil.hexDump(b).equals("ac02") && plus.decode(b).equals(301), "mapped codec");
            var constant = class_9139.method_56431("alpha");
            rejects(IllegalStateException.class, () -> constant.encode(b.clear(), "beta"));
            require(constant.decode(b).equals("alpha") && constant.method_56430() == constant && !b.isReadable(), "unit codec");
        } finally { b.release(); }
    }

    private static void blockProperties() throws ReflectiveOperationException {
        int bools = 0, ints = 0, enums = 0;
        for (var field : class_2741.class.getDeclaredFields()) {
            if (!class_2769.class.isAssignableFrom(field.getType())) continue;
            var property = (class_2769)field.get(null);
            if (property instanceof class_2746) ++bools;
            if (property instanceof class_2758) ++ints;
            if (property instanceof class_2754) ++enums;
            require(property != null && property.method_11898().size() > 1 && property == class_2741.class
                    .getMethod("getF" + field.getName().substring(1)).invoke(null), "field/slot " + field);
            int index = 0;
            for (Object value : property.method_11898()) {
                String name = property.method_11901((Comparable)value);
                require(name.matches("[a-z0-9_]+") && property.method_11900(name).orElseThrow().equals(value)
                        && property.method_64218((Comparable)value) == index++, "domain " + field + " " + name);
            }
        }
        require(bools == 51 && ints == 32 && enums == 40, "all properties");
        var north = class_2350.field_11043; var south = class_2350.field_11035;
        var west = class_2350.field_11039; var east = class_2350.field_11034;
        var up = class_2350.field_11036; var down = class_2350.field_11033;
        require(class_2741.field_12525.method_11898().equals(List.of(north,east,south,west,up,down))
                && class_2741.field_12545.method_11898().equals(List.of(down,north,south,west,east))
                && class_2741.field_12481.method_11898().equals(List.of(north,south,west,east)), "direction order");
        require(class_2741.field_12542.method_11898().size() == 6 && class_2741.field_12507.method_11898().size() == 10
                && class_2741.field_12542.method_11900("south_west").isEmpty()
                && class_2741.field_12507.method_11900("south_west").isPresent(), "rail shapes");
        require(class_2310.field_10905 == class_2741.field_12489 && class_2465.field_11459 == class_2741.field_12496
                && class_2482.field_11501 == class_2741.field_12485 && class_4481.field_20419 == class_2741.field_12481
                && class_4481.getField_20420() == class_2741.field_20432, "cross-owner aliases");
        var root = class_5321.method_29180(class_2960.method_60656("equipment_asset"));
        require(class_10191.field_55214 == root, "equipment registry");
        var names = "leather copper chainmail iron gold diamond turtle_scute netherite armadillo_scute elytra saddle trader_llama".split(" ");
        var assets = List.of(class_10191.field_54134,class_10191.field_61365,class_10191.field_54135,class_10191.field_54136,
                class_10191.field_54137,class_10191.field_54138,class_10191.field_54139,class_10191.field_54140,
                class_10191.field_54141,class_10191.field_54142,class_10191.field_55981,class_10191.field_54144);
        for (int i = 0; i < names.length; ++i) require(assets.get(i) == class_10191.method_65368(names[i])
                && assets.get(i) == class_5321.method_29179(root, class_2960.method_60656(names[i])), "asset " + names[i]);
        for (var dye : class_1767.values()) require(class_10191.field_54143.get(dye) == class_10191.method_65368(dye.method_15434() + "_carpet")
                && class_10191.field_59750.get(dye) == class_10191.method_65368(dye.method_15434() + "_harness"), "dye asset");
    }

    static final class Eggs extends class_2248 {
        Eggs() { super(new class_4970.class_2251()); }
        @Override public void method_9515(class_2689.class_2690 builder) {
            super.method_9515(builder);
            builder.method_11667(new class_2769[]{class_2741.field_12530, class_2741.field_12509});
        }
    }

    private static void blockItems() {
        var facing = class_4481.field_20419; var honey = class_4481.field_20420;
        var empty = class_9275.field_49284;
        var zero = empty.method_57420(honey, 0);
        var full = zero.method_57420(honey, 5).method_57420(facing, class_2350.field_11034);
        require(empty == class_9275.getField_49284() && empty.method_57414() && empty.method_57418(honey) == null
                && zero.method_57418(honey).equals(0) && full.method_57418(honey).equals(5) && !full.method_57414(), "immutable values");
        require(full.comp_2381().equals(Map.of("facing", "east", "honey_level", "5"))
                && full.getComp_2381() == full.comp_2381() && full.hashCode() == full.comp_2381().hashCode(), "properties map");
        rejects(UnsupportedOperationException.class, () -> full.comp_2381().clear());
        var invalid = new class_9275(Map.of("unknown", "a", "honey_level", "6", "facing", "up"));
        require(invalid.method_57418(honey) == null && invalid.method_57418(facing) == null, "invalid text");
        var owned = new class_4481(new class_4970.class_2251());
        var blocks = List.of(class_2246.field_20421, class_2246.field_20422, owned);
        var unique = new java.util.HashSet<class_2680>();
        for (int i = 0; i < blocks.size(); ++i) {
            var block = blocks.get(i);
            var def = block.method_9595(); var states = def.method_11662(); var first = block.method_9564();
            require(block instanceof class_4481 && def.method_11660() == block && block.getField_10647() == def && states.size() == 24
                    && def.method_11664() == first && first == block.getField_10646() && block.method_9564() == first, "hive " + i);
            require(def.method_11659().size() == 2 && def.method_11663("honey_level") == honey && def.method_11663("facing") == facing
                    && def.method_11663("unknown") == null && invalid.method_57415(first) == first, "state definition");
            require(full.method_57415(first) == states.get(23) && first.method_47968(class_2741.field_12509, 1) == first, "apply all");
            rejects(IllegalArgumentException.class, () -> first.method_11657(honey, 6));
            rejects(IllegalArgumentException.class, () -> first.method_11657(class_2741.field_12509, 1));
            rejects(IllegalArgumentException.class, () -> first.method_11657(facing, class_2350.field_11036));
            rejects(UnsupportedOperationException.class, () -> first.method_11656().clear());
            for (int j = 0; j < 24; ++j) {
                var state = (class_2680)states.get(j);
                int expected = i == 2 ? -1 : 21566 + 24 * i + j;
                require(state.shadowStateId() == expected && unique.add(state) && state.method_26204() == block, "state " + expected + " actual=" + state.shadowStateId());
                require(state.method_11654(honey).equals(j % 6) && state.method_11654(facing) == facing.method_11898().get(j / 6)
                        && state.method_28493(honey) == states.get(j / 6 * 6 + (j + 1) % 6), "cycle " + j);
                require(empty.method_57419(facing, state).method_57419(honey, state).method_57415(first) == state, "canonical transition " + j);
            }
        }
        var eggs = new Eggs();
        require(eggs.method_9595().method_11662().size() == 12 && eggs.method_9564().method_11654(class_2741.field_12509).equals(1)
                && eggs.method_9564().method_11654(class_2741.field_12530).equals(0), "mod override");
        var builder = new class_2689.class_2690(eggs);
        rejects(IllegalArgumentException.class, () -> builder.method_11667(new class_2769[]{honey, honey}));
        rejects(IllegalArgumentException.class, () -> builder.method_11667(new class_2769[]{class_2746.method_11825("BAD")}));
        var stateType = class_9334.field_49623; var beesType = class_9334.field_49624;
        Codec<class_9275> codec = stateType.method_57876(); var wire = stateType.method_57878();
        var json = JsonParser.parseString("{\"honey_level\":\"5\",\"facing\":\"east\"}");
        require(codec == class_9275.field_49285 && wire == class_9275.field_49286 && codec.encodeStart(JsonOps.INSTANCE, full).getOrThrow().equals(json)
                && full.equals(codec.parse(JsonOps.INSTANCE, json).getOrThrow()), "block component DFU");
        require(codec.parse(JsonOps.INSTANCE, JsonParser.parseString("{\"honey_level\":5}")).error().isPresent(), "non-string value");
        var bees = class_10706.field_56300; var beesWire = beesType.method_57878();
        Codec<class_10706> beeCodec = beesType.method_57876();
        require(bees.comp_3585().isEmpty() && bees.equals(beeCodec.parse(JsonOps.INSTANCE, JsonParser.parseString("[]")).getOrThrow())
                && beeCodec.parse(JsonOps.INSTANCE, JsonParser.parseString("[{}]")).error().isPresent(), "bee data guard");
        var b = Unpooled.directBuffer();
        try {
            wire.encode(b, full);
            require(io.netty.buffer.ByteBufUtil.hexDump(b).equals("020b686f6e65795f6c6576656c013506666163696e670465617374")
                    && full.equals(wire.decode(b)) && !b.isReadable(), "component wire");
            b.clear().writeBytes(new byte[]{2,1,'x',1,'a',1,'x',1,'b'});
            require(((class_9275)wire.decode(b)).comp_2381().equals(Map.of("x","b")), "wire last wins");
            var utf = new class_9275(Map.of("é", "蜂巢")); wire.encode(b.clear(), utf);
            require(utf.equals(wire.decode(b)) && !b.isReadable(), "UTF8 byte length");
            rejects(io.netty.handler.codec.DecoderException.class, () -> wire.decode(b.clear().writeBytes(new byte[]{1,0,4,1})));
            rejects(io.netty.handler.codec.DecoderException.class, () -> wire.decode(b.clear().writeBytes(new byte[]{-1,-1,-1,-1,15})));
            rejects(io.netty.handler.codec.EncoderException.class, () -> wire.encode(b.clear(), new class_9275(Map.of("k", "a".repeat(32768)))));
            rejects(io.netty.handler.codec.DecoderException.class, () -> class_8702.method_53012(b.clear().writeBytes(new byte[]{2,97,98}), 1));
            beesWire.encode(b.clear(), bees);
            require(b.readableBytes() == 1 && b.getByte(0) == 0 && bees.equals(beesWire.decode(b)) && !b.isReadable(), "empty bees wire");
            rejects(io.netty.handler.codec.DecoderException.class, () -> beesWire.decode(b.clear().writeByte(1)));
        } finally { b.release(); }
        var item = new class_1747(owned, new class_1792.class_1793().method_7889(64).method_57349(stateType, zero).method_57349(beesType, bees));
        var stack = new class_1799(item, 2); var copy = stack.method_7972();
        require(copy.method_57379(stateType, full) == zero && copy.method_58694(stateType) == full && stack.method_58694(stateType) == zero
                && item.method_57347().method_58694(beesType) == bees && copy.method_7914() == 64, "prototype and patch");
        var states = class_7477.method_43988(owned);
        require(states.size() == 24 && !class_7477.method_46397(owned.method_9564()) && !class_4158.field_39277.test(null), "unregistered POI");
        var mutable = new java.util.HashSet<>(states);
        var key = class_5321.method_29179(class_7924.field_41212, class_2960.method_60654("valuesprobe:hive"));
        var poi = class_7477.method_43993(class_7923.field_41128, key, mutable, 2, 4);
        mutable.clear();
        var holder = class_7923.field_41128.method_10223(key.method_29177()).orElseThrow();
        require(((class_6880)holder).comp_349() == poi && poi.comp_815().equals(states) && poi.getComp_815() == poi.comp_815()
                && poi.comp_816() == 2 && poi.comp_817() == 4 && poi.getComp_817() == 4 && poi.equals(new class_4158(states, 2, 4)), "POI values");
        for (Object candidate : states) {
            var state = (class_2680)candidate;
            require(poi.method_35159(state) && class_7477.method_46397(state) && class_7477.method_43989(state).orElseThrow() == holder, "POI lookup");
        }
        rejects(UnsupportedOperationException.class, () -> poi.comp_815().clear());
        var overlap = new java.util.LinkedHashSet<>(List.of(eggs.method_9564(), owned.method_9564()));
        rejects(IllegalStateException.class, () -> class_7477.method_43990(class_6880.method_40223(new class_4158(overlap, 1, 1)), overlap));
        require(class_7477.method_43989(owned.method_9564()).orElseThrow() == holder && !class_7477.method_46397(eggs.method_9564()), "POI conflict");
    }

    private static java.lang.ref.WeakReference<class_2248> temporaryBlock(boolean fullDefinition) {
        var block = fullDefinition ? new Eggs() : new class_2248();
        return new java.lang.ref.WeakReference<>(block);
    }

    private static void effects() {
        var effect = new class_1291(class_4081.field_18271, 0x456789);
        require(effect.method_5573() && effect.method_18792() == class_4081.field_18271 && effect.method_5556() == 0x456789
                && !effect.method_5561() && !effect.method_5552(20, 1) && effect.getField_50114().isEmpty(), "effect defaults");
        require(effect.method_66222(8) == effect && effect.method_66224() == 8 && effect.method_66225() == 8 && effect.method_66226() == 8,
                "shared blend duration");
        require(effect.method_66223(3, 5, 7) == effect && effect.method_66224() == 3 && effect.method_66225() == 5
                && effect.method_66226() == 7 && effect.getField_55651() == 5, "individual blend durations");
        var attr = class_5134.field_47758;
        var id = class_2960.method_60654("test:reach");
        var add = class_1322.class_1323.field_6328;
        require(effect.method_5566(attr, id, 0.25, add) == effect && attr != null, "attribute registration");
        var mods = new java.util.HashMap<Object, Object>();
        effect.method_55650(3, mods::put);
        var mod = (class_1322)mods.get(attr);
        require(mods.size() == 1 && mod.comp_2447() == id && mod.comp_2449() == 1.0 && mod.comp_2450() == add
                && mod.getComp_2447() == id && mod.getComp_2449() == 1.0 && mod.method_60718(id), "scaled modifier");
        var equal = new class_1322(class_2960.method_60654("test:reach"), 1.0, add);
        require(mod.equals(equal) && mod.hashCode() == equal.hashCode() && !mod.equals(new class_1322(id, 1.5, add)), "modifier equality");
        effect.method_5566(attr, id, -2.0, class_1322.class_1323.field_6330);
        effect.method_5566(class_5134.field_23716, id, 0.5, class_1322.class_1323.field_6331);
        mods.clear();
        effect.method_55650(1, mods::put);
        require(effect.getField_5885().size() == 2 && mods.size() == 2
                && ((class_1322)mods.get(attr)).comp_2449() == -4.0
                && ((class_1322)mods.get(class_5134.field_23716)).comp_2449() == 1.0 && mod.comp_2449() == 1.0,
                "template replacement and independent levels");
        String[] names = {"add_value", "add_multiplied_base", "add_multiplied_total"};
        Codec<class_1322> fmt = class_1322.field_46247;
        Codec<class_1322.class_1323> ops = class_1322.class_1323.field_45742;
        ByteBuf bytes = Unpooled.directBuffer();
        try {
            for (int i = 0; i < names.length; ++i) {
                var op = class_1322.class_1323.values()[i];
                var value = new class_1322(id, 1.0, op);
                require(op.method_56082() == i && op.method_15434().equals(names[i])
                        && class_1322.class_1323.field_48325.apply(i) == op
                        && ops.parse(JsonOps.COMPRESSED, new JsonPrimitive(i)).getOrThrow() == op, "operation id " + i);
                var json = fmt.encodeStart(JsonOps.INSTANCE, value).getOrThrow().getAsJsonObject();
                require(json.size() == 3 && json.get("id").getAsString().equals("test:reach")
                        && json.get("operation").getAsString().equals(names[i]) && json.get("amount").getAsDouble() == 1
                        && fmt.parse(JsonOps.INSTANCE, json).getOrThrow().equals(value), "modifier DFU " + i);
                json.addProperty("operation", "bogus");
                require(fmt.parse(JsonOps.INSTANCE, json).error().isPresent(), "unknown operation");
                json.addProperty("operation", names[i]);
                json.addProperty("id", "Bad:ID");
                require(fmt.parse(JsonOps.INSTANCE, json).error().isPresent(), "invalid modifier id");
                bytes.clear();
                class_1322.field_49233.encode(bytes, value);
                require(io.netty.buffer.ByteBufUtil.hexDump(bytes).equals("0a746573743a72656163683ff00000000000000" + i)
                        && class_1322.field_49233.decode(bytes).equals(value) && !bytes.isReadable(), "modifier wire " + i);
            }
            bytes.clear().writeByte(127);
            require(class_1322.class_1323.field_48326.decode(bytes) == add && class_1322.class_1323.field_48325.apply(-1) == add,
                    "unknown operation wire fallback");
            bytes.clear().writeByte(1).writeByte('X');
            rejects(io.netty.handler.codec.DecoderException.class, () -> class_1322.field_49233.decode(bytes));
        } finally { bytes.release(); }
        var ref = class_6880.method_40223(effect);
        var empty = new class_1293(ref);
        require(empty.method_5579() == ref && empty.method_55654(ref) && empty.method_5584() == 0 && !empty.method_48562()
                && empty.method_48558(n -> 5) == 0 && empty.method_5581() && empty.method_5592() && !empty.method_5591(), "zero-duration effect");
        var infinite = new class_1293(ref, -1, -7, true, false);
        require(infinite.method_48559() && infinite.method_48562() && !infinite.method_48557(Integer.MAX_VALUE)
                && infinite.method_5578() == 0 && infinite.method_5591() && !infinite.method_5581() && !infinite.method_5592()
                && infinite.method_66227(.5f).method_5584() == -1, "infinite duration");
        var longEffect = new class_1293(ref, 121);
        var shortEffect = new class_1293(ref, 4, 300, true, false, true);
        require(shortEffect.getField_5893() == 255 && shortEffect.method_5578() == 255 && longEffect.method_48561(infinite)
                && longEffect.method_66227(0.5f).method_5584() == 60 && shortEffect.method_66227(.1f).method_5584() == 1
                && longEffect.method_48557(121) && !longEffect.method_48557(120), "duration bounds");
        require(longEffect.method_5590(shortEffect) && longEffect.equals(shortEffect) && longEffect.hashCode() == shortEffect.hashCode()
                && longEffect.getField_21830().method_5584() == 121 && longEffect.getField_21830().method_5578() == 0,
                "stronger temporary effect");
        require(!longEffect.method_5590(new class_1293(ref, 150, 0, true, false, true))
                && longEffect.getField_21830().method_5584() == 150, "extend weaker hidden effect");
        var details = longEffect.method_56668();
        var restored = new class_1293(ref, details);
        require(restored.equals(shortEffect) && restored.getField_21830().equals(longEffect.getField_21830())
                && restored.getField_21830() != longEffect.getField_21830() && new class_1293(longEffect).getField_21830() == null,
                "hidden details versus shallow effect copy");
        var instant = new class_1289(class_4081.field_18271, 77);
        require(instant.method_5561() && instant.method_5552(1, 0) && !instant.method_5552(0, 0) && instant.method_5556() == 77,
                "instant effect");
        var array = new class_1293[]{empty};
        var potion = new class_1842("example", array);
        array[0] = new class_1293(class_6880.method_40223(instant), 1);
        require(potion.method_63990().equals("example") && potion.method_8049().equals(List.of(empty)) && !potion.method_8050()
                && new class_1842("instant", array).method_8050(), "potion defensive copy");
        rejects(UnsupportedOperationException.class, () -> potion.method_8049().clear());
    }

    private static java.lang.ref.WeakReference<?>[] temporaryAttributes() {
        var builder = class_5132.method_26861().method_26867(class_5134.field_23716);
        var map = new class_5131(builder.method_26866());
        var instance = map.method_45329(class_5134.field_23716);
        return new java.lang.ref.WeakReference<?>[] { new java.lang.ref.WeakReference<>(builder),
                new java.lang.ref.WeakReference<>(map), new java.lang.ref.WeakReference<>(instance) };
    }

    private static void attributes() {
        var health = class_5134.field_23716;
        var speed = class_5134.field_23719;
        var damage = class_5134.field_23721;
        var follow = class_5134.field_23717;
        var tempt = class_5134.field_52450;
        var reach = class_5134.field_47758;
        var living = class_1309.method_26827().method_26866();
        var mob = class_1308.method_26828().method_26866();
        var animal = class_1429.method_61457().method_26866();
        var monster = class_1588.method_26918().method_26866();
        require(living.getField_23713().size() == 20 && living.method_26864(health) == 20 && !living.method_27310(follow), "living attributes");
        require(mob.getField_23713().size() == 21 && mob.method_26864(follow) == 16 && !mob.method_27310(tempt), "mob attributes");
        require(animal.getField_23713().size() == 22 && animal.method_26862(tempt) == 10 && !animal.method_27310(damage), "animal attributes");
        require(monster.getField_23713().size() == 22 && monster.method_26862(damage) == 2 && !monster.method_27310(tempt), "monster attributes");
        var defaults = class_5135.getField_23730();
        require(defaults == class_5135.field_23730 && defaults.size() == 92 && !class_5135.method_26875(class_1299.field_6052)
                && class_5135.method_26873(class_1299.field_6052) == null, "default suppliers and nonliving item");
        for (Object key : defaults.keySet()) {
            var type = (class_1299)key;
            var attrs = class_5135.method_26873(type);
            require(class_5135.method_26875(type) && attrs.method_27310(health) && attrs.method_26862(health) >= 1, "default health");
        }
        var pillager = class_5135.method_26873(class_1299.field_6105);
        require(pillager.method_26864(health) == 24 && pillager.method_26864(follow) == 32 && pillager.method_26864(damage) == 5
                && pillager.method_26864(speed) == (double)0.35F && class_1604.method_26919().method_26866().method_26864(health) == 24,
                "pillager overrides and float precision");
        require(class_5135.method_26873(class_1299.field_38095).method_26864(health) == 500 && class_5135.method_26873(class_1299.field_6108).method_26864(health) == 6
                && class_5135.method_26873(class_1299.field_6097).method_26864(reach) == 4.5, "warden bat and player");
        var b = class_5132.method_26861().method_26868(health, 6).method_26868(health, 12).method_26867(follow);
        var origin = b.method_26866();
        require(b.getField_23715() && origin.method_26864(health) == 12 && origin.field_23713.size() == 2, "last value wins");
        rejects(UnsupportedOperationException.class, () -> origin.field_23713.clear());
        rejects(IllegalArgumentException.class, () -> origin.method_26862(reach));
        var id = class_2960.method_60654("test:bonus");
        rejects(IllegalArgumentException.class, () -> origin.method_27308(health, id));
        require(!origin.method_27309(health, id) && !origin.method_27309(reach, id) && origin.method_26863(x -> {}, reach) == null,
                "missing attribute and modifier");
        int[] updates = {0};
        var a = origin.method_26863(x -> ++updates[0], health);
        require(a.getField_23700() == health && a.method_6194() == 12 && !a.getField_23705() && updates[0] == 1, "copy and dirty");
        a.method_6192(12);
        var plus = new class_1322(id, 4, class_1322.class_1323.field_6328);
        var base = new class_1322(class_2960.method_60654("test:base"), 0.5, class_1322.class_1323.field_6330);
        var total = new class_1322(class_2960.method_60654("test:total"), 0.25, class_1322.class_1323.field_6331);
        a.method_26837(plus); a.method_26835(total); a.method_55696(base); a.method_55696(base);
        require(updates[0] == 4 && a.getField_23705() && a.method_6194() == 30 && a.getField_23706() == 30
                && a.method_6195().size() == 3 && a.method_61435().equals(java.util.Set.of(plus)), "modifier order and cache");
        rejects(IllegalArgumentException.class, () -> a.method_26835(plus));
        var packed = a.method_71379();
        require(packed.comp_4214() == health && packed.comp_4215() == 12 && packed.comp_4216().equals(List.of(plus))
                && packed.getComp_4216() == packed.comp_4216(), "pack only permanent");
        var map = new class_5131(origin);
        require(map.method_26852(health) == 12 && map.method_26856(health) == 12 && map.getField_23709().isEmpty()
                && !map.method_65115(reach) && map.method_45329(reach) == null, "lazy supplier reads");
        map.method_71381(List.of(packed));
        var h = map.method_45329(health);
        var f = map.method_45329(follow);
        require(map.method_26852(health) == 16 && map.method_45330(health, id) && map.method_45332(health, id) == 4
                && map.method_60497().equals(java.util.Set.of(h)) && map.method_60498().equals(java.util.Set.of(h, f))
                && map.method_26851().equals(List.of(h)) && map.method_71382().size() == 2, "packed copy and selective client sync");
        h.method_6192(Double.NaN);
        require(h.method_6194() == 1 && map.method_65115(health) && h.method_6194() == 16, "NaN and reset");
        h.method_61163(new class_1322(id, 2048, class_1322.class_1323.field_6328));
        require(h.method_6194() == 1024 && h.method_6200(id) && !h.method_6200(id) && h.method_61435().isEmpty(), "clamp and remove");
        a.method_6203();
        require(a.method_6194() == 12 && h.method_6194() == 12 && origin.method_26862(health) == 12, "independent copies");
        var effect = new class_1291(class_4081.field_18271, 1).method_5566(health, id, 2, class_1322.class_1323.field_6328);
        effect.method_5555(map, 1); effect.method_5555(map, 2);
        require(map.method_26852(health) == 18 && h.method_61435().size() == 1, "effect replaces existing level");
        var target = new class_5131(origin);
        target.method_26846(map); effect.method_5562(map);
        require(target.method_26852(health) == 18 && map.method_26852(health) == 12 && !map.method_45330(health, id), "effect removal isolation");
        rejects(UnsupportedOperationException.class, () -> origin.method_26865(health).method_6192(13));
        var weak = temporaryAttributes();
        for (int i = 0; i < 12 && java.util.Arrays.stream(weak).anyMatch(r -> !r.refersTo(null)); ++i) System.gc();
        for (var ref : weak) require(ref.refersTo(null), "attribute graph leaked");
        require(map.getField_23709().get(health) == h && h.getField_23707() != null && b.getField_23714() != null, "live attribute slots");
        class_7477.shadowBeePoi(); class_7477.shadowBeePoi();
        for (var block : List.of(class_2246.field_20421, class_2246.field_20422)) {
            var key = block == class_2246.field_20421 ? class_7477.field_39294 : class_7477.field_39293;
            var holder = (class_6880) class_7923.field_41128.method_10223(key.method_29177()).orElseThrow();
            var poi = (class_4158)holder.comp_349();
            require(poi.comp_816() == 0 && poi.comp_817() == 1 && poi.comp_815().size() == 24, "vanilla bee POI");
            for (Object state : class_7477.method_43988(block)) require(class_7477.method_43989((class_2680)state).orElseThrow() == holder, "bee POI index");
        }
    }

    private static void beaconAndGifts() {
        var tiers = List.of(List.of(class_1294.field_5904, class_1294.field_5917),
                List.of(class_1294.field_5907, class_1294.field_5913), List.of(class_1294.field_5910), List.of(class_1294.field_5924));
        require(tiers.equals(class_2580.field_11801) && class_2580.getField_11801() == class_2580.field_11801
                && class_2580.getField_11798() == class_2580.field_11798 && class_2580.field_11798.size() == 6,
                "beacon tier order and mirrors");
        for (var tier : tiers) for (var effect : tier) require(class_2580.method_53251(effect) == effect, "beacon whitelist");
        require(class_2580.method_53251(class_1294.field_5909) == null && class_2580.method_53251(null) == null, "beacon rejection");
        rejects(UnsupportedOperationException.class, () -> class_2580.field_11801.clear());
        var gifts = class_4243.field_18984;
        require(gifts == class_4243.getField_18984() && gifts.size() == 13 && !gifts.containsKey(class_3852.field_17051)
                && !gifts.containsKey(class_3852.field_17062), "working professions only");
        gifts.forEach((key, gift) -> require(((class_5321)gift).method_29177().toString().equals(
                "minecraft:gameplay/hero_of_the_village/" + ((class_5321)key).method_29177().toString().substring(10) + "_gift"),
                "profession/loot pairing"));
        rejects(UnsupportedOperationException.class, gifts::clear);
    }

    private static void eggs() {
        var eggs = class_1826.method_8017();
        var index = class_1826.field_8914;
        require(index instanceof java.util.IdentityHashMap && index == class_1826.getField_8914()
                && index.size() == 87 && !index.containsKey(null), "vanilla egg table");
        require(class_1826.method_8019(class_1299.field_6093) == class_1802.field_8493
                && class_1826.method_8019(class_1299.field_6116) == class_1802.field_40865
                && class_1826.method_8019(class_1299.field_6050) == class_1802.field_8093
                && class_1826.method_8019(class_1299.field_6085) == class_1802.field_8433
                && class_1826.method_8019(null) == null && class_1826.method_8019(class_1299.field_6097) == null,
                "vanilla and unregistered types");
        var unique = new java.util.HashSet<>();
        for (Object value : eggs) {
            var egg = (class_1826) value;
            var stack = new class_1799(egg);
            var type = egg.method_8015(stack);
            var data = (class_11580)stack.method_58694(class_9334.field_49609);
            require(unique.add(type) && egg.method_8018(stack, type) && egg == class_1826.method_8019(type)
                    && type == data.getField_61362() && data.method_72539() == data.getField_61363()
                    && data.method_72539().method_33133() && stack.method_7914() == 64, "typed egg");
        }
        require(unique.size() == 87, "all vanilla eggs");
        var it = eggs.iterator();
        it.next(); rejects(UnsupportedOperationException.class, it::remove);
        var tag = new class_2487();
        var nested = new class_2487();
        nested.method_10582("id", "outer-only");
        tag.method_10566("nested", nested);
        tag.method_10582("id", "ignored");
        var pig = class_1299.field_6093;
        var data = class_11580.method_72535(pig, tag);
        var copy = data.method_72540();
        require(tag.method_10545("id") && !data.method_72536("id") && data.method_72536("nested")
                && data.method_72539() != tag && data.method_72539() != copy && data.method_72539().equals(copy)
                && data.hashCode() == 31 * pig.hashCode() + copy.hashCode(), "outer id stripped, deep copy");
        var nestedCopy = (class_2487)copy.method_10580("nested");
        nestedCopy.method_10582("changed", "copy");
        require(nestedCopy.method_10545("id") && !nested.method_10545("changed") && !data.method_72539().equals(copy)
                && data.equals(class_11580.method_72535(pig, tag)) && !data.equals(class_11580.method_72535(class_1299.field_6085, tag)),
                "nested tag independence and type identity");
        var cow = (class_1826)class_1802.field_8433;
        var stack = new class_1799(cow);
        stack.method_57379(class_9334.field_49609, data);
        require(cow.method_8018(stack, pig) && !cow.method_8018(stack, class_1299.field_6085)
                && cow.method_8015(new class_1799(cow)) == class_1299.field_6085, "stack overrides do not mutate prototype");
        stack.method_57381(class_9334.field_49609);
        require(cow.method_8015(stack) == null && cow.method_8018(stack, null), "removed entity data");
        var noType = new class_1826(new class_1792.class_1793());
        require(noType.method_8015(new class_1799(noType)) == null && index.size() == 87, "no phantom key");
        var type = new class_1299();
        type.field_40115 = new class_7699();
        var custom = new class_1826(new class_1792.class_1793().method_72499(type));
        require(custom == class_1826.method_8019(type) && custom.method_45322() == type.field_40115
                && com.google.common.collect.Iterables.size(eggs) == 88, "live view and feature delegation");
        var replacement = new class_1826(new class_1792.class_1793().method_72499(type));
        require(replacement == class_1826.method_8019(type) && index.size() == 88, "last egg for same type");
    }

    private static void blockLifetime() {
        var shell = temporaryBlock(false);
        var complete = temporaryBlock(true);
        var alive = new Eggs().method_9564();
        for (int i = 0; i < 8 && (!shell.refersTo(null) || !complete.refersTo(null)); ++i) System.gc();
        require(shell.refersTo(null) && complete.refersTo(null), "retained block shell=" + !shell.refersTo(null)
                + " full=" + !complete.refersTo(null));
        var owner = alive.method_26204();
        require(owner == alive.getField_24739() && owner.getField_10646() == alive
                && owner.getField_10647().getField_12317() == owner && owner.getField_10647().getField_12315().size() == 12,
                "live state retains owner and definition");
    }

    public static void check() throws Exception {
        eggs(); beaconAndGifts(); uuid(); vanillaValues(); interactions(); vibrations(); stacks(); trades(); farming(); dispenser();
        spawnGroups(); identityMaps(); trackedData(); blockProperties(); blockItems(); blockLifetime(); effects(); attributes();
        network(); properties(); records(); placement(); loot(); blockTypes(); registration();
        System.out.println("[shadow-values] PASS checks=" + checked);
    }
}
