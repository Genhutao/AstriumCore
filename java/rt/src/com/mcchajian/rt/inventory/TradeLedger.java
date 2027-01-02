package com.mcchajian.rt.inventory;

import com.destroystokyo.paper.entity.villager.Reputation;
import com.destroystokyo.paper.entity.villager.ReputationType;
import com.mcchajian.rt.entity.VillagerState;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.inventory.MerchantRecipe;

/** Versioned payload inside one villager's existing world-save transaction. */
record TradeLedger(String profession, List<MerchantRecipe> offers, Map<UUID, Reputation> customers) {
    private static final int MAGIC = 0x41544332; // ATC2
    static final int MAX_CUSTOMERS = 2048;
    private static final ReputationType[] TYPES = {
        ReputationType.MAJOR_NEGATIVE, ReputationType.MINOR_NEGATIVE, ReputationType.MINOR_POSITIVE,
        ReputationType.MAJOR_POSITIVE, ReputationType.TRADING
    };

    static Reputation copy(Reputation original) {
        var result = new Reputation();
        if (original != null)
            for (var type : TYPES) if (original.hasReputationSet(type))
                result.setReputation(type, original.getReputation(type));
        return result;
    }

    static int score(Reputation row) {
        if (row == null) return 0;
        long value = -5L * row.getReputation(TYPES[0]) - row.getReputation(TYPES[1])
                + row.getReputation(TYPES[2]) + 5L * row.getReputation(TYPES[3]) + row.getReputation(TYPES[4]);
        return (int) Math.clamp(value, -4096L, 4096L);
    }

    static Map<UUID, Reputation> traded(Map<UUID, Reputation> rows, UUID customer, int count) {
        if (count <= 0) return rows;
        var after = new LinkedHashMap<>(rows);
        var row = copy(after.remove(customer));
        if (after.size() >= MAX_CUSTOMERS) after.pollFirstEntry();
        row.setReputation(ReputationType.TRADING,
                (int) Math.clamp(row.getReputation(ReputationType.TRADING) + 2L * count, 0L, 25L));
        after.put(customer, row);
        return after;
    }

    byte[] encode() {
        if (offers.size() > McMerchant.MAX_OFFERS || customers.size() > MAX_CUSTOMERS)
            throw new IllegalArgumentException("Too many trades or customer records");
        var buf = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(buf)) {
            out.writeInt(MAGIC);
            out.writeUTF(profession);
            out.writeByte(offers.size());
            for (var live : offers) {
                // Session discounts are never written into the permanent price.
                var offer = new MerchantRecipe(live);
                var costs = offer.getIngredients();
                if (costs.isEmpty() || costs.size() > 2 || !Float.isFinite(offer.getPriceMultiplier()))
                    throw new IllegalArgumentException("Invalid trade");
                out.writeInt(offer.getUses());
                out.writeInt(offer.getMaxUses());
                out.writeInt(offer.getVillagerExperience());
                out.writeInt(offer.getDemand());
                out.writeInt(offer.getSpecialPrice());
                out.writeFloat(offer.getPriceMultiplier());
                out.writeByte((offer.hasExperienceReward() ? 1 : 0) |
                        (offer.shouldIgnoreDiscounts() ? 2 : 0) | (costs.size() == 2 ? 4 : 0));
                MenuImage.writeStack(out, 0, offer.getResult());
                for (int i = 0; i < costs.size(); ++i) MenuImage.writeStack(out, i + 1, costs.get(i));
                checkSize(buf.size());
            }
            out.writeShort(customers.size());
            for (var entry : customers.entrySet()) {
                out.writeLong(entry.getKey().getMostSignificantBits());
                out.writeLong(entry.getKey().getLeastSignificantBits());
                int mask = 0;
                var row = entry.getValue();
                for (int i = 0; i < TYPES.length; ++i)
                    if (row.hasReputationSet(TYPES[i])) mask |= 1 << i;
                out.writeByte(mask);
                for (int i = 0; i < TYPES.length; ++i)
                    if ((mask & (1 << i)) != 0) out.writeInt(row.getReputation(TYPES[i]));
            }
            checkSize(buf.size());
            return buf.toByteArray();
        } catch (IOException problem) { throw new UncheckedIOException(problem); }
    }

    private static void checkSize(int n) {
        if (n > VillagerState.MAX_BOOK_BYTES) throw new IllegalArgumentException("Trade book exceeds storage limit");
    }

    private static org.bukkit.inventory.ItemStack item(DataInputStream in, int slot) throws IOException {
        if (in.readUnsignedByte() != slot) throw new IOException("Wrong trade slot");
        return MenuImage.readStack(in, in.readUnsignedByte());
    }

    static TradeLedger decode(byte[] data) {
        checkSize(data.length);
        try (var in = new DataInputStream(new ByteArrayInputStream(data))) {
            if (in.readInt() != MAGIC) throw new IOException("Unknown trade book format");
            String profession = in.readUTF();
            int count = in.readUnsignedByte();
            var offers = new ArrayList<MerchantRecipe>(count);
            for (int i = 0; i < count; ++i) {
                int uses = in.readInt(), limit = in.readInt(), xp = in.readInt();
                int demand = in.readInt(), special = in.readInt();
                float factor = in.readFloat();
                int flags = in.readUnsignedByte();
                if (!Float.isFinite(factor) || flags > 7) throw new IOException("Invalid price");
                var recipe = new MerchantRecipe(item(in, 0), uses, limit, (flags & 1) != 0,
                        xp, factor, demand, special, (flags & 2) != 0);
                recipe.addIngredient(item(in, 1));
                if ((flags & 4) != 0) recipe.addIngredient(item(in, 2));
                offers.add(recipe);
            }
            count = in.readUnsignedShort();
            if (count > MAX_CUSTOMERS) throw new IOException("Too many customers");
            var customers = new LinkedHashMap<UUID, Reputation>();
            for (int i = 0; i < count; ++i) {
                UUID id = new UUID(in.readLong(), in.readLong());
                var row = new Reputation();
                int mask = in.readUnsignedByte();
                if (mask >= (1 << TYPES.length) || customers.put(id, row) != null)
                    throw new IOException("Invalid customer");
                for (int bit = 0; bit < TYPES.length; ++bit)
                    if ((mask & (1 << bit)) != 0) row.setReputation(TYPES[bit], in.readInt());
            }
            if (in.available() != 0) throw new IOException("Trailing trade data");
            return new TradeLedger(profession, offers, customers);
        } catch (IOException problem) {
            throw new IllegalStateException("Unreadable trade book, preserving stored data", problem);
        }
    }
}
