package net.minecraft;

import java.util.List;
import java.util.Optional;
import net.minecraft.class_3853.*;

/** Shared by the generated vanilla tables and real Fabric ItemListing constructors.
 * Keep the public intermediary fields and the shadow slots in lockstep. */
final class ShadowTrades {
    private ShadowTrades() {}

    static class_1652 dynamic(String location) {
        return (level, trader, random) -> {
            throw new UnsupportedOperationException("Dynamic trade not implemented: " + location);
        };
    }

    // ItemCost. The component predicate creates a prototype, not a reference to a player's stack.
    static void init(class_9306 cost, class_1935 item) {
        init(cost, item, 1);
    }
    static void init(class_9306 cost, class_1935 item, int count) {
        init(cost, item.method_8389().method_40131(), count, class_9329.field_49597);
    }
    static void init(class_9306 cost, class_6880 item, int count, class_9329 required) {
        init(cost, item, count, required, class_9306.method_57553(item, count, required));
    }
    static void init(class_9306 cost, class_6880 item, int count, class_9329 required, class_1799 stack) {
        cost.setComp_2424(cost.comp_2424 = item);
        cost.setComp_2425(cost.comp_2425 = count);
        cost.setComp_2426(cost.comp_2426 = required);
        cost.setComp_2427(cost.comp_2427 = stack);
    }

    // MerchantOffer. Checking and consuming do not advance stock; the merchant does that on trade.
    static void init(class_1914 o, class_1914 other) {
        init(o, other.field_9146, other.field_9143, other.field_9148.method_7972(), other.field_9147,
             other.field_9144, other.field_9145, other.field_18676, other.field_18677, other.field_18678, other.field_18679);
    }
    static void init(class_1914 o, class_9306 a, class_1799 out, int max, int xp, float rate) {
        init(o, a, Optional.empty(), out, max, xp, rate);
    }
    static void init(class_1914 o, class_9306 a, Optional b, class_1799 out, int max, int xp, float rate) {
        init(o, a, b, out, 0, max, xp, rate);
    }
    static void init(class_1914 o, class_9306 a, Optional b, class_1799 out, int uses, int max, int xp, float rate) {
        init(o, a, b, out, uses, max, xp, rate, 0);
    }
    static void init(class_1914 o, class_9306 a, Optional b, class_1799 out, int uses, int max, int xp, float rate, int demand) {
        init(o, a, b, out, uses, max, true, 0, demand, rate, xp);
    }
    static void init(class_1914 o, class_9306 a, Optional b, class_1799 out, int uses, int max, boolean reward,
                     int special, int demand, float rate, int xp) {
        o.setField_9146(o.field_9146 = a);
        o.setField_9143(o.field_9143 = b);
        o.setField_9148(o.field_9148 = out);
        o.setField_9147(o.field_9147 = uses);
        o.setField_9144(o.field_9144 = max);
        o.setField_9145(o.field_9145 = reward);
        o.setField_18676(o.field_18676 = special);
        o.setField_18677(o.field_18677 = demand);
        o.setField_18678(o.field_18678 = rate);
        o.setField_18679(o.field_18679 = xp);
    }
    static boolean matches(class_1914 o, class_1799 a, class_1799 b) {
        if (!o.field_9146.method_57552(a) || a.method_7947() < o.method_57555(o.field_9146)) return false;
        if (o.field_9143.isEmpty()) return b.method_7960();
        var second = (class_9306)o.field_9143.get();
        return second.method_57552(b) && b.method_7947() >= second.comp_2425;
    }

    // EmeraldForItems
    static void init(class_4161 f, class_1935 item, int count, int max, int xp) {
        init(f, item, count, max, xp, 1);
    }
    static void init(class_4161 f, class_1935 item, int count, int max, int xp, int emeralds) {
        init(f, new class_9306(item, count), max, xp, emeralds);
    }
    static void init(class_4161 f, class_9306 cost, int max, int xp, int emeralds) {
        f.setField_45130(f.field_45130 = cost);
        f.setField_18550(f.field_18550 = max);
        f.setField_18551(f.field_18551 = xp);
        f.setField_18549(f.field_18549 = emeralds);
        f.setField_18552(f.field_18552 = 0.05F);
    }
    static class_1914 offer(class_4161 f) {
        return new class_1914(f.field_45130, new class_1799(class_1802.field_8687, f.field_18549),
                              f.field_18550, f.field_18551, f.field_18552);
    }

    // ItemsForEmeralds
    static void init(class_4165 f, class_1792 item, int price, int count, int xp) {
        init(f, item, price, count, 12, xp);
    }
    static void init(class_4165 f, class_1935 item, int price, int count, int max, int xp) {
        init(f, new class_1799(item), price, count, max, xp);
    }
    static void init(class_4165 f, class_1799 stack, int price, int count, int max, int xp) {
        init(f, stack, price, count, max, xp, 0.05F);
    }
    static void init(class_4165 f, class_1792 item, int price, int count, int max, int xp, float rate) {
        init(f, new class_1799(item), price, count, max, xp, rate);
    }
    static void init(class_4165 f, class_1792 item, int price, int count, int max, int xp, float rate, class_5321 ench) {
        init(f, new class_1799(item), price, count, max, xp, rate, Optional.of(ench));
    }
    static void init(class_4165 f, class_1799 stack, int price, int count, int max, int xp, float rate) {
        init(f, stack, price, count, max, xp, rate, Optional.empty());
    }
    static void init(class_4165 f, class_1799 stack, int price, int count, int max, int xp, float rate, Optional ench) {
        stack.method_7939(count);
        f.setField_18571(f.field_18571 = stack);
        f.setField_18572(f.field_18572 = price);
        f.setField_18574(f.field_18574 = max);
        f.setField_18575(f.field_18575 = xp);
        f.setField_18576(f.field_18576 = rate);
        f.setField_51619(f.field_51619 = ench);
    }
    static class_1914 offer(class_4165 f) {
        if (f.field_51619.isPresent()) throw new UnsupportedOperationException("Enchantment provider trade");
        return new class_1914(new class_9306(class_1802.field_8687, f.field_18572), f.field_18571.method_7972(),
                              f.field_18574, f.field_18575, f.field_18576);
    }

    // ItemsAndEmeraldsToItems
    static void init(class_4164 f, class_1935 in, int n, int price, class_1792 out, int count, int max, int xp, float rate) {
        init(f, in, n, price, new class_1799(out), count, max, xp, rate);
    }
    static void init(class_4164 f, class_1935 in, int n, int price, class_1799 out, int count, int max, int xp, float rate) {
        init(f, new class_9306(in, n), price, out.method_46651(count), max, xp, rate, Optional.empty());
    }
    static void init(class_4164 f, class_1935 in, int n, int price, class_1935 out, int count, int max, int xp, float rate, class_5321 ench) {
        init(f, new class_9306(in, n), price, new class_1799(out, count), max, xp, rate, Optional.of(ench));
    }
    static void init(class_4164 f, class_9306 cost, int price, class_1799 out, int max, int xp, float rate, Optional ench) {
        f.setField_18563(f.field_18563 = cost);
        f.setField_18565(f.field_18565 = price);
        f.setField_18566(f.field_18566 = out);
        f.setField_18568(f.field_18568 = max);
        f.setField_18569(f.field_18569 = xp);
        f.setField_18570(f.field_18570 = rate);
        f.setField_51618(f.field_51618 = ench);
    }
    static class_1914 offer(class_4164 f) {
        if (f.field_51618.isPresent()) throw new UnsupportedOperationException("Enchantment provider trade");
        return new class_1914(new class_9306(class_1802.field_8687, f.field_18565), Optional.of(f.field_18563),
                              f.field_18566.method_7972(), f.field_18568, f.field_18569, f.field_18570);
    }

    // SuspiciousStewForEmerald
    static void init(class_4166 f, class_6880 effect, int duration, int xp) {
        init(f, new class_9298(List.of(new class_9298.class_8751(effect, duration))), xp, 0.05F);
    }
    static void init(class_4166 f, class_9298 effects, int xp, float rate) {
        f.setField_45756(f.field_45756 = effects);
        f.setField_18579(f.field_18579 = xp);
        f.setField_18580(f.field_18580 = rate);
    }
    static class_1914 offer(class_4166 f) {
        var stew = new class_1799(class_1802.field_8766);
        stew.method_57379(class_9334.field_49652, f.field_45756);
        return new class_1914(new class_9306(class_1802.field_8687), stew, 12, f.field_18579, f.field_18580);
    }
}
