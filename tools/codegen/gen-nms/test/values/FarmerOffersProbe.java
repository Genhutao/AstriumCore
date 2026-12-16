package offersprobe;

import com.mojang.datafixers.util.Pair;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.*;
import vectorwing.farmersdelight.common.registry.ModBlocks;
import vectorwing.farmersdelight.common.registry.ModItems;

/** Read only what the mod and Fabric installed. No re-registration or synthetic trade callbacks. */
@SuppressWarnings({"unchecked", "rawtypes"})
public final class FarmerOffersProbe {
    private static int checks;
    private static final boolean ENABLED = Boolean.parseBoolean(System.getenv("PROBE_EXPECT_TRADES"));
    private static void require(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        ++checks;
    }

    private static void quote(class_3853.class_1652 factory, class_1792 input, int count, class_1792 output,
                              int max, int xp) {
        require(factory.getClass().getName().equals("vectorwing.farmersdelight.common.event.VillagerEvents$FDItemListing"),
                "not the mod factory: " + factory.getClass().getName());
        var offer = factory.method_7246(null, null, null);
        if (!ENABLED) {
            require(offer == null, "disabled listing still quoted");
            return;
        }
        require(offer != null && offer.method_8246().method_7909() == input && offer.method_19272().method_7947() == count
                && offer.method_8247().method_7960(), "wrong input or disabled offer");
        require(offer.method_8248() == max && offer.method_19279() == xp && offer.method_19278() == 0.05F, "stock/xp/rate");
        var result = offer.method_18019();
        require(result.method_7909() == output && result.method_7947() == 1, "wrong output");
        result.method_7939(0);
        require(offer.method_8250().method_7947() == 1, "aliased result");
        var wrong = new class_1799(output, count);
        var empty = class_1799.field_8037;
        require(!offer.method_16953(wrong, empty) && wrong.method_7947() == count, "charged incorrect item");
        var shortStack = new class_1799(input, count - 1);
        require(!offer.method_16953(shortStack, empty) && shortStack.method_7947() == count - 1, "partial charge");
        var payment = new class_1799(input, count + 1);
        require(offer.method_16952(payment, empty) && offer.method_16953(payment, empty) && payment.method_7947() == 1,
                "incorrect payment");
        offer.method_8244();
        require(offer.method_8249() == 1 && factory.method_7246(null, null, null).method_8249() == 0, "shared stock");
    }

    private static void farmer(Map trades) {
        var levels = (Int2ObjectMap)trades.get(class_3852.field_17056);
        var a = (class_3853.class_1652[])levels.get(1);
        var b = (class_3853.class_1652[])levels.get(2);
        // This pinned Fabric version aliases non-rebalanced professions when filling the experimental map.
        require(a.length == 9 && b.length == 7, "farmer levels " + a.length + "/" + b.length);
        require(a[0].method_7246(null, null, null).method_8246().method_7909() == class_1802.field_8861, "lost wheat");
        var emerald = class_1802.field_8687;
        for (int i = 0; i < 4; i += 2) {
            quote(a[5+i], ModItems.ONION.get(), 26, emerald, 16, 2);
            quote(a[6+i], ModItems.TOMATO.get(), 26, emerald, 16, 2);
            quote(b[3+i], ModItems.CABBAGE.get(), 16, emerald, 16, 5);
            quote(b[4+i], ModItems.RICE.get(), 20, emerald, 16, 5);
        }
    }

    private static void compost(float chance, String ids) {
        for (String id : ids.split(" ")) {
            var item = class_7923.getField_41178().method_63535(class_2960.method_12829("farmersdelight:" + id));
            require(item != null && item != class_1802.field_8162 && class_3962.field_17566.getFloat(item) == chance,
                    "incorrect compost chance for " + id);
        }
    }

    /** Observe the Consumer's exact arguments and order. This does not emulate a loaded world. */
    private static final class TillingObserver extends class_1937 {
        final class_2338 pos = new class_2338(-3, 64, 9);
        class_2680 changed;
        int events;
        @Override public class_2680 method_8320(class_2338 p) {
            require(p.method_10263() == -3 && p.method_10264() == 65 && p.method_10260() == 9, "queried wrong position");
            return class_2246.field_10124.method_9564();
        }
        @Override public boolean method_8652(class_2338 p, class_2680 state, int flags) {
            require(changed == null && p == pos && flags == 11 && state.method_26204() == ModBlocks.RICH_SOIL_FARMLAND.get(),
                    "rich soil target/position/flags");
            changed = state;
            return true;
        }
        @Override public void method_43276(class_6880 event, class_2338 p, class_5712.class_7397 ctx) {
            require(changed != null && ctx.comp_714() == changed && ctx.comp_713() == null && p == pos
                    && event != null && event == class_5712.field_28733, "missing BLOCK_CHANGE");
            ++events;
        }
    }

    public static void check() {
        farmer(class_3853.field_17067);
        farmer(class_3853.field_45128);
        var common = (org.apache.commons.lang3.tuple.Pair)class_3853.field_17724.get(2);
        var offers = (class_3853.class_1652[])common.getLeft();
        require(offers.length == 76 && common.getRight().equals(5), "common pool weight or size");
        var emerald = class_1802.field_8687;
        quote(offers[73], emerald, 1, ModItems.CABBAGE_SEEDS.get(), 12, 1);
        quote(offers[74], emerald, 1, ModItems.TOMATO_SEEDS.get(), 12, 1);
        quote(offers[75], emerald, 1, ModItems.RICE.get(), 12, 1);
        System.out.println("[farmer-offers] farmer=4 unique crops (standard and experimental) wandering=3");
        require(class_1646.field_18526.equals(Map.of(class_1802.field_8229, 4, class_1802.field_8567, 1,
                class_1802.field_8179, 1, class_1802.field_8186, 1, ModItems.CABBAGE.get(), 1, ModItems.TOMATO.get(), 1,
                ModItems.ONION.get(), 1, ModItems.RICE.get(), 2)), "villager foods");
        var rotten = ModItems.ROTTEN_TOMATO.get();
        var behavior = (class_2965)class_2315.field_10919.get(rotten);
        require(behavior != null && behavior.getField_50243() == rotten
                && behavior.getField_50244() == class_9463.class_9464.field_50147, "rotten tomato config");
        require(class_3962.field_17566.size() == 115 + 38, "compost count " + class_3962.field_17566.size());
        compost(0.3F, "cabbage_seeds rice rice_panicle sandy_shrub straw tomato_seeds tree_bark");
        compost(0.5F, "cabbage_leaf kelp_roll_slice pumpkin_slice");
        compost(0.65F, "cabbage onion pie_crust tomato wild_beetroots wild_cabbages wild_carrots wild_onions wild_potatoes wild_rice wild_tomatoes");
        compost(0.85F, "apple_pie_slice cake_slice chocolate_pie_slice honey_cookie kelp_roll raw_pasta rice_bale rotten_tomato sweet_berry_cheesecake_slice sweet_berry_cookie");
        compost(1F, "apple_pie brown_mushroom_colony chocolate_pie dumplings red_mushroom_colony stuffed_pumpkin_block sweet_berry_cheesecake");
        var actions = (Pair<Predicate<class_1838>, Consumer<class_1838>>)class_1794.field_8023.get(ModBlocks.RICH_SOIL.get());
        var observer = new TillingObserver();
        var hit = new class_3965(new class_243(-2.5, 65, 9.5), class_2350.field_11036, observer.pos, false);
        var context = new class_1838(observer, null, class_1268.field_5808, class_1799.field_8037, hit);
        require(actions != null && actions.getFirst().test(context), "rich soil predicate");
        actions.getSecond().accept(context);
        require(observer.events == 1, "rich soil event count");
        System.out.println("[farmer-offers] PASS enabled=" + ENABLED + " checks=" + checks
                + " foods=8 compost=153 projectile=rotten_tomato till=rich_soil");
    }
}
