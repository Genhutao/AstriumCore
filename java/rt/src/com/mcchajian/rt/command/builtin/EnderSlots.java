package com.mcchajian.rt.command.builtin;

import com.mcchajian.rt.inventory.EnderChestInventory;
import com.mcchajian.rt.inventory.Nbt;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.function.Function;
import java.util.stream.IntStream;

/** Keep the ender chest command range separate from the 41 regular inventory slots. */
final class EnderSlots {
    private EnderSlots() {}

    static final int FIRST = 200;
    static final int LIMIT = FIRST + 27;
    static final String PREFIX = "enderchest.";
    static final List<String> NAMES = IntStream.range(0, LIMIT - FIRST).mapToObj(i -> PREFIX + i).toList();

    static boolean contains(int slot) {
        return slot >= FIRST && slot < LIMIT;
    }

    static Integer parse(String token) {
        Integer index = CommandSupport.parseInt(token.substring(PREFIX.length()));
        return index == null || index < 0 || index >= LIMIT - FIRST ? null : FIRST + index;
    }

    private static <T> T access(Player owner, Function<EnderChestInventory, T> operation) {
        if (!(owner.getEnderChest() instanceof EnderChestInventory chest)) {
            throw new IllegalArgumentException("Ender chest unavailable for " + owner.getName());
        }
        // Match the menu's inventory -> personal storage lock order, even for /execute proxies.
        try {
            synchronized (owner.getInventory()) {
                synchronized (chest) {
                    return operation.apply(chest);
                }
            }
        } catch (IllegalStateException unavailable) {
            throw new IllegalArgumentException("Ender chest unavailable for " + owner.getName()
                    + ": " + unavailable.getMessage(), unavailable);
        }
    }

    static Nbt.ListTag entries(Player owner) {
        return access(owner, EnderChestInventory::commandEntries);
    }

    static ItemStack copy(Player owner, int slot) {
        return access(owner, chest -> chest.commandCopy(slot - FIRST));
    }

    static void replace(Player owner, int slot, int count, List<ItemStack> stacks) {
        access(owner, chest -> {
            chest.replaceCommandSlots(slot - FIRST, count, stacks);
            return null;
        });
    }

    static int count(Player owner, int[] slots, CommandItemPredicate predicate) {
        return access(owner, chest -> {
            int total = 0;
            for (int slot : slots) {
                ItemStack stack = chest.commandCopy(slot - FIRST);
                if (stack != null && predicate.accepts(ItemArgument.id(stack))
                        && predicate.test(stack.getAmount(), stack)) {
                    total += stack.getAmount();
                }
            }
            return total;
        });
    }
}
