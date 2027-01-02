package com.mcchajian.rt.inventory;

import static com.mcchajian.rt.inventory.ItemComponentCodec.writeVarInt;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Locale;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;

/** Protocol 774 merchant offers, after the container id. ItemCost is not a Slot. */
final class TradeWire {
    private TradeWire() {}

    static byte[] offers(List<MerchantRecipe> recipes, int level, int xp, boolean restock) {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            writeVarInt(bytes, recipes.size());
            for (var offer : recipes) {
                var costs = offer.getIngredients();
                if (costs.isEmpty() || costs.size() > 2 || !Float.isFinite(offer.getPriceMultiplier()))
                    throw new IllegalArgumentException("Invalid merchant offer");
                stack(bytes, costs.get(0), true);
                stack(bytes, offer.getResult(), false);
                out.writeBoolean(costs.size() == 2);
                if (costs.size() == 2) stack(bytes, costs.get(1), true);
                out.writeBoolean(offer.getUses() >= offer.getMaxUses());
                out.writeInt(offer.getUses());
                out.writeInt(offer.getMaxUses());
                out.writeInt(offer.getVillagerExperience());
                out.writeInt(offer.getSpecialPrice());
                out.writeFloat(offer.getPriceMultiplier());
                out.writeInt(offer.getDemand());
                if (out.size() > 2_000_000) throw new IllegalArgumentException("Merchant offers too large");
            }
            writeVarInt(bytes, level);
            writeVarInt(bytes, xp);
            out.writeBoolean(level > 0);
            out.writeBoolean(restock);
        } catch (IOException problem) {
            throw new UncheckedIOException(problem);
        }
        return bytes.toByteArray();
    }

    private static void stack(ByteArrayOutputStream bytes, ItemStack stack, boolean cost) {
        if (StorageInventory.empty(stack) || stack.getAmount() > stack.getMaxStackSize())
            throw new IllegalArgumentException("Invalid merchant item");
        String id = stack.isModItem() ? stack.getModItemId()
                : "minecraft:" + stack.getType().name().toLowerCase(Locale.ROOT);
        byte[] disk = ContainerStackCodec.encodeDiskStack(stack);
        var encoded = ContainerStackCodec.encode(id, stack.getAmount(), disk);
        byte[] patch = encoded.wirePatch();
        if (!cost) {
            writeVarInt(bytes, stack.getAmount());
            writeVarInt(bytes, encoded.itemId());
            bytes.writeBytes(patch);
            return;
        }
        // The exact predicate contains a list of typed values, with no
        // removal list. The bounded local codec emits <128 additions.
        if (patch.length < 2 || patch[0] < 0 || patch[1] != 0)
            throw new IllegalArgumentException("Unsupported merchant cost predicate");
        writeVarInt(bytes, encoded.itemId());
        writeVarInt(bytes, stack.getAmount());
        bytes.write(patch[0]);
        bytes.write(patch, 2, patch.length - 2);
    }
}
