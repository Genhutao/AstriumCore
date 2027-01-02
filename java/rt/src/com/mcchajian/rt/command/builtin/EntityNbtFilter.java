package com.mcchajian.rt.command.builtin;

import com.mcchajian.rt.command.Snbt;
import com.mcchajian.rt.inventory.Nbt;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

/** Shared read-only NBT projection for repeated positive and negative selector options. */
final class EntityNbtFilter {
    // A field outside the available projections is an error. Inverted tests must never
    // turn an unsupported query into a blanket match for a mutating player command.
    private static final Set<String> KEYS = Set.of(
            "id", "UUID", "Dimension", "Pos", "Rotation", "Motion", "OnGround", "Health",
            "Tags", "Fire", "Air", "playerGameType", "foodLevel", "foodSaturationLevel",
            "foodExhaustionLevel", "XpLevel", "XpP", "XpTotal", "SelectedItem", "SelectedItemSlot",
            "Inventory", "EnderItems", "Item", "Age", "PickupDelay", "Owner", "Thrower", "Value",
            "Count", "LeftOwner", "HasBeenShot", "life", "inGround", "pickup", "damage", "crit",
            "powered", "ignited", "Fuse", "ExplosionRadius",
            "PierceLevel", "item", "weapon", "Duration", "ExplosionPower", "dangerous", "ShowBottom",
            "beam_target", "Invulnerable");

    private record Test(Nbt.CompoundTag filter, boolean negated) {}

    private final List<Test> tests = new ArrayList<>();
    private final Map<String, Boolean> fields = new LinkedHashMap<>();

    void add(String option) {
        boolean negated = option.startsWith("!");
        String body = negated ? option.substring(1).stripLeading() : option;
        Nbt.CompoundTag filter = Snbt.parseCompound(body);
        for (var field : filter.entries().entrySet()) {
            String name = field.getKey();
            if (!KEYS.contains(name)) throw new IllegalArgumentException("Unsupported entity NBT field: " + name);
            fields.merge(name, needsComponents(name, field.getValue()), Boolean::logicalOr);
        }
        tests.add(new Test(filter, negated));
    }

    private static boolean needsComponents(String name, Nbt.Tag value) {
        if (name.equals("SelectedItem")) {
            return value instanceof Nbt.CompoundTag item && item.get("components") != null;
        }
        if (name.equals("Inventory") && value instanceof Nbt.ListTag list) {
            for (Nbt.Tag entry : list.values()) {
                if (entry instanceof Nbt.CompoundTag item && item.get("components") != null) return true;
            }
        }
        return false;
    }

    boolean test(Entity candidate, Snbt.MatchBudget budget) {
        Player player = candidate instanceof Player p ? CommandSupport.targetPlayer(p) : null;
        Nbt.CompoundTag subject = new Nbt.CompoundTag();
        try {
            for (var field : fields.entrySet()) {
                String key = field.getKey();
                Nbt.CompoundTag slice = player == null ? EntityQueries.nbt(candidate, key)
                        : DataCommand.playerNbt(player, key, field.getValue()
                                ? DataCommand.InventoryMode.REQUIRE_COMPONENTS : DataCommand.InventoryMode.COUNTS);
                Nbt.Tag value = slice.get(key);
                if (value != null) subject.put(key, value);
            }
        } catch (UnsupportedOperationException | IllegalStateException unavailable) {
            throw new IllegalArgumentException("Entity NBT unavailable: " + unavailable.getMessage(), unavailable);
        }
        for (Test test : tests) if (budget.matches(test.filter, subject) == test.negated) return false;
        return true;
    }
}
