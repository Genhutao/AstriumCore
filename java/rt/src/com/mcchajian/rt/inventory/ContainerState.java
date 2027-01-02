package com.mcchajian.rt.inventory;

import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McBlockState;
import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.recipe.RecipeRegistry;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.*;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.*;
import org.bukkit.loot.LootTable;
import org.bukkit.persistence.PersistentDataContainer;
import static com.mcchajian.rt.inventory.Nbt.*;
import static com.mcchajian.rt.inventory.TileImage.*;

/** A block state captures just one block. Only Chest.getInventory joins its two halves. */
public abstract class ContainerState extends McBlockState implements Container {
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();
    final InventoryType type;
    private final boolean snapshot;
    private TileImage image;
    private TileInventory stored;
    private McPersistentDataContainer data;
    private Component name;
    private CompoundTag lock;
    private int dirty;
    final int[] numbers = new int[7];
    double speed = 1.0;
    int brewLength = 400;
    CompoundTag history;

    public static BlockState capture(McWorld world, int x, int y, int z, int state, boolean snapshot) {
        Material material = BukkitBridge.materialOfState(state);
        if (material == Material.BEACON) return BeaconState.CODEC.capture(world, x, y, z, state, snapshot);
        if (material == Material.END_GATEWAY) return EndGatewayState.CODEC.capture(world, x, y, z, state, snapshot);
        if (material == Material.SPAWNER) return CreatureSpawnerState.CODEC.capture(world, x, y, z, state, snapshot);
        var kind = TileImage.type(material);
        if (kind == null) return null;
        if (org.bukkit.Bukkit.isPrimaryThread()) TileInventory.flushBorrowed();
        TileImage tile;
        try {
            tile = TileImage.read(world, x, y, z, false);
        } catch (UnsatisfiedLinkError noHost) {
            return null;
        }
        if (tile == null || TileImage.type(BukkitBridge.materialOfState(tile.first.state())) != kind) return null;
        return from(tile, snapshot);
    }

    public static void flushInventoryEdits() {
        try {
            TileInventory.flushBorrowed();
        } catch (RuntimeException rejected) {
            System.err.println("[inventory] discarded stale block inventory alias: " + rejected);
        }
    }

    static ContainerState from(TileImage tile, boolean snapshot) {
        var first = tile.first;
        return from(tile, snapshot, new Location(tile.world, first.x(), first.y(), first.z()));
    }

    private static ContainerState from(TileImage tile, boolean snapshot, Location location) {
        var source = new Source(tile, snapshot, location);
        return switch (TileImage.type(BukkitBridge.materialOfState(tile.first.state()))) {
            case CHEST -> new Box(source);
            case BARREL -> new BarrelState(source);
            case SHULKER_BOX -> new Shulker(source);
            case DISPENSER -> new Dispense(source);
            case DROPPER -> new Drop(source);
            case HOPPER -> new Funnel(source);
            case FURNACE -> new Oven(source);
            case SMOKER -> new Smoke(source);
            case BLAST_FURNACE -> new Blast(source);
            case BREWING -> new Brew(source);
            default -> throw new IllegalArgumentException("Not an inventory block");
        };
    }

    private record Source(TileImage image, boolean snapshot, Location location) {}

    private ContainerState(Source src) {
        super(src.location.getWorld(), src.location.getBlockX(), src.location.getBlockY(),
                src.location.getBlockZ(), src.image.first.state());
        image = src.image;
        snapshot = src.snapshot;
        type = TileImage.type(getType());
        var root = image.first.nbt();
        var values = root.get(DATA);
        if (values != null && !(values instanceof CompoundTag))
            throw new IllegalArgumentException("Invalid " + DATA);
        attach(values == null ? new CompoundTag() : copyCompound((CompoundTag) values));
        name = component(root.get("CustomName"));
        if (root.get("lock") instanceof CompoundTag key) lock = key;
        else if (root.get("Lock") instanceof StringTag old && !old.value().isEmpty())
            lock = namedKey(LEGACY.deserialize(old.value()));
        numbers[0] = number(root, "lit_time_remaining", 0);
        numbers[1] = number(root, "lit_total_time", 0);
        numbers[2] = number(root, "cooking_time_spent", 0);
        numbers[3] = number(root, "cooking_total_time", type == InventoryType.FURNACE ? 200 : 100);
        numbers[4] = number(root, "TransferCooldown", 0);
        numbers[5] = number(root, "BrewTime", 0);
        numbers[6] = number(root, "Fuel", 0);
        if (root.get("Paper.CookSpeedMultiplier") instanceof DoubleTag value &&
                value.value() >= 0 && value.value() <= 200) speed = value.value();
        if (root.get("RecipesUsed") instanceof CompoundTag used) history = copyCompound(used);
        int duration = number(root, "Astrium.RecipeBrewTime", 400);
        if (duration > 0 && duration <= Short.MAX_VALUE) brewLength = duration;
    }

    private void attach(CompoundTag root) {
        data = new McPersistentDataContainer(root, next -> {
            McPersistentDataContainer.encodeStored(next, DATA);
            dirty |= PDC;
            if (!snapshot && !commit(next)) throw new IllegalStateException("Stale tile persistent data");
        });
    }

    @Override public boolean isSnapshot() { return snapshot; }
    @Override public PersistentDataContainer getPersistentDataContainer() { return data; }

    Inventory placed(boolean pair) {
        if (!isPlaced()) return getSnapshotInventory();
        TileInventory.flushBorrowed();
        TileImage live = image.fresh();
        if (pair) {
            live = TileImage.read(image.world, getX(), getY(), getZ(), true);
            if (live == null || live.first.identity() != image.first.identity() &&
                    (live.second == null || live.second.identity() != image.first.identity()))
                throw new IllegalStateException("Chest was replaced");
        }
        return TileInventory.create(this, live, true);
    }

    @Override public java.util.Collection<ItemStack> getDrops(ItemStack tool, org.bukkit.entity.Entity entity) {
        if (!snapshot || type != InventoryType.SHULKER_BOX || !isPlaced()) return super.getDrops(tool, entity);
        var shell = ShulkerBoxes.pack(getType(), image.first.nbt(), name, stored == null ? image.copy() : stored.slots);
        var meta = (ShulkerMeta) shell.getItemMeta();
        meta.boxLock = ShulkerData.lock(lock);
        meta.boxValues = ShulkerData.values(data.root());
        shell.setItemMeta(meta);
        return java.util.List.of(shell);
    }

    final void copyToItem(ShulkerMeta destination) {
        var slots = getSnapshotInventory().getContents();
        var contents = ShulkerBoxes.contents(slots);
        var values = ShulkerData.values(data.root());
        var key = ShulkerData.lock(lock);
        destination.containerContents = contents;
        destination.customName = name;
        destination.boxValues = values;
        destination.boxLock = key;
    }

    @Override public Inventory getInventory() { return placed(false); }
    @Override public Inventory getSnapshotInventory() {
        if (!snapshot) return placed(false);
        if (stored == null) stored = TileInventory.create(this, image, false);
        return stored;
    }

    final void changed(int field) {
        dirty |= field;
        if (!snapshot && !commit(data.root())) throw new IllegalStateException("Stale block state");
    }

    private boolean commit(CompoundTag pdc) {
        var patch = new CompoundTag();
        if ((dirty & PDC) != 0 && !pdc.isEmpty()) patch.put(DATA, pdc);
        if ((dirty & NAME) != 0 && name != null) patch.put("CustomName", text(name));
        if ((dirty & LOCK) != 0 && lock != null) patch.put("lock", lock);
        if ((dirty & SPEED) != 0) patch.put("Paper.CookSpeedMultiplier", new DoubleTag(speed));
        if ((dirty & HISTORY) != 0) patch.put("RecipesUsed", history == null ? new CompoundTag() : history);
        if ((dirty & BREW_LENGTH) != 0) patch.putInt("Astrium.RecipeBrewTime", brewLength);
        var written = image.apply(stored == null ? null : stored.slots, dirty, patch, numbers);
        if (written == null) return false;
        dirty = 0;
        image = written;
        if (type == InventoryType.FURNACE || type == InventoryType.SMOKER || type == InventoryType.BLAST_FURNACE) {
            var root = written.first.nbt();
            numbers[2] = number(root, "cooking_time_spent", 0);
            numbers[3] = number(root, "cooking_total_time", numbers[3]);
        }
        return true;
    }

    @Override public boolean update(boolean force, boolean physics) {
        if (!isPlaced()) return true;
        if (getStateId() != image.first.state()) {
            // Changing the material uses the ordinary block placement path.
            if (getType() != BukkitBridge.materialOfState(image.first.state())) return super.update(force, physics);
            if (dirty != 0 || stored != null && image.differs(stored.slots)) return false;
            return super.update(force, physics);
        }
        TileInventory.flushBorrowed();
        return commit(data.root());
    }

    @Override public BlockState copy() { return copy(new Location(null, getX(), getY(), getZ())); }

    @Override public BlockState copy(Location location) {
        Objects.requireNonNull(location, "location");
        TileImage dest = image;
        if (location.getWorld() instanceof McWorld world) {
            dest = TileImage.read(world, location.getBlockX(), location.getBlockY(), location.getBlockZ(), false);
            if (dest == null || BukkitBridge.materialOfState(dest.first.state()) != getType())
                throw new IllegalArgumentException("Copy requires a matching container");
        }
        var copy = from(dest, true, location);
        copy.setBlockData(getBlockData());
        copy.name = name;
        copy.lock = lock == null ? null : copyCompound(lock);
        copy.attach(data.snapshot());
        copy.speed = speed;
        copy.history = history == null ? null : copyCompound(history);
        copy.brewLength = brewLength;
        copy.dirty = dirty;
        if (dest != image) copy.dirty |= PDC | NAME | LOCK | switch (type) {
            case FURNACE, BLAST_FURNACE, SMOKER -> TIMERS | SPEED | HISTORY;
            case HOPPER -> COOLDOWN;
            case BREWING -> BREW | FUEL | BREW_LENGTH;
            default -> 0;
        };
        System.arraycopy(numbers, 0, copy.numbers, 0, numbers.length);
        copy.getSnapshotInventory().setContents(getSnapshotInventory().getContents());
        return copy;
    }

    @Override public Component customName() { return name; }
    @Override public void customName(Component value) { name = value; changed(NAME); }
    @Override public String getCustomName() { return name == null ? null : LEGACY.serialize(name); }
    @Override public void setCustomName(String value) { customName(value == null ? null : LEGACY.deserialize(value)); }

    static CompoundTag namedKey(Component name) {
        return new CompoundTag().put("components", new CompoundTag().put("minecraft:custom_name", text(name)));
    }

    @Override public boolean isLocked() { return lock != null && !lock.isEmpty(); }
    @Override public String getLock() {
        if (lock != null && lock.get("components") instanceof CompoundTag components) {
            Component required = component(components.get("minecraft:custom_name"));
            if (required != null) return LEGACY.serialize(required);
        }
        return "";
    }
    @Override public void setLock(String key) {
        lock = key == null ? null : namedKey(LEGACY.deserialize(key));
        changed(LOCK);
    }
    @Override public void setLockItem(ItemStack item) {
        lock = itemKey(item);
        changed(LOCK);
    }
    static CompoundTag itemKey(ItemStack item) {
        if (StorageInventory.empty(item)) return null;
        var id = item.isModItem() ? item.getModItemId() : "minecraft:" + item.getType().name().toLowerCase(Locale.ROOT);
        var predicate = new CompoundTag().putString("items", id);
        byte[] payload = ContainerStackCodec.encodeDiskStack(item);
        if (payload.length != 0 && fromNamedBytes(payload) instanceof CompoundTag root &&
                root.get("components") != null) predicate.put("components", root.get("components"));
        return predicate;
    }

    static UnsupportedOperationException unavailable(String operation) {
        return new UnsupportedOperationException("No live " + operation + " executor");
    }

    // A pending loot table is never handed out as an empty, writable inventory.
    // A resolved inventory may still carry a seed and unrecognized native tags.
    private abstract static class Loot extends ContainerState
            implements com.destroystokyo.paper.loottable.LootableBlockInventory {
        Loot(Source source) { super(source); }
        @Override public LootTable getLootTable() { return null; }
        @Override public void setLootTable(LootTable table) { if (table != null) throw unavailable("loot refill"); }
        @Override public void setLootTable(LootTable table, long seed) {
            if (table != null || seed != getSeed()) throw unavailable("loot refill");
        }
        @Override public long getSeed() {
            return root().get("LootTableSeed") instanceof LongTag seed ? seed.value() : 0;
        }
        @Override public void setSeed(long seed) { if (seed != getSeed()) throw unavailable("loot refill"); }
        @Override public boolean isRefillEnabled() { return false; }
        @Override public boolean hasBeenFilled() { return getLastFilled() >= 0; }
        @Override public boolean canPlayerLoot(UUID id) { return false; }
        @Override public boolean hasPlayerLooted(UUID id) { return getLastLooted(id) != null; }
        @Override public Long getLastLooted(UUID id) { return null; }
        @Override public boolean setHasPlayerLooted(UUID id, boolean looted) { throw unavailable("loot history"); }
        @Override public boolean hasPendingRefill() { return false; }
        @Override public long getLastFilled() { return -1; }
        @Override public long getNextRefill() { return -1; }
        @Override public long setNextRefill(long value) { throw unavailable("loot refill"); }
    }

    final CompoundTag root() { return image.first.nbt(); }

    private abstract static class Lid extends Loot implements Lidded {
        Lid(Source source) { super(source); }
        @Override public boolean isOpen() {
            return isPlaced() && !getInventory().getViewers().isEmpty();
        }
        @Override public void open() { throw unavailable("forced container lid"); }
        @Override public void close() { throw unavailable("forced container lid"); }
    }

    private static final class Box extends Lid implements Chest {
        Box(Source src) { super(src); }
        @Override public Inventory getBlockInventory() { return placed(false); }
        @Override public Inventory getInventory() { return placed(true); }
        @Override public boolean isBlocked() {
            if (!isPlaced()) return false;
            var group = (TileInventory) getInventory();
            return blocked(group.image.first) || group.image.second != null && blocked(group.image.second);
        }
        private boolean blocked(Part part) {
            return getWorld().getBlockAt(part.x(), part.y() + 1, part.z()).getType().isOccluding();
        }
    }
    private static final class Shulker extends Lid implements ShulkerBox {
        Shulker(Source src) { super(src); }
        @Override public DyeColor getColor() {
            String material = getType().name();
            return getType() == Material.SHULKER_BOX ? null :
                    DyeColor.valueOf(material.substring(0, material.length() - "_SHULKER_BOX".length()));
        }
    }
    private static final class BarrelState extends Lid implements Barrel {
        BarrelState(Source src) { super(src); }
    }
    private static final class Drop extends Loot implements Dropper {
        Drop(Source src) { super(src); }
        @Override public void drop() { throw unavailable("dropper pulse"); }
    }
    private static final class Dispense extends Loot implements Dispenser {
        Dispense(Source src) { super(src); }
        @Override public org.bukkit.projectiles.BlockProjectileSource getBlockProjectileSource() {
            throw unavailable("dispenser projectile");
        }
        @Override public boolean dispense() { throw unavailable("dispenser pulse"); }
    }
    private static final class Funnel extends Loot implements Hopper {
        Funnel(Source src) { super(src); }
        @Override public int getTransferCooldown() { return numbers[4]; }
        @Override public void setTransferCooldown(int ticks) {
            if (ticks < 0) throw new IllegalArgumentException("Negative cooldown");
            numbers[4] = ticks;
            changed(COOLDOWN);
        }
    }

    private static class Oven extends ContainerState implements Furnace {
        Oven(Source src) { super(src); }
        @Override public FurnaceInventory getInventory() { return (FurnaceInventory) super.getInventory(); }
        @Override public FurnaceInventory getSnapshotInventory() {
            return (FurnaceInventory) super.getSnapshotInventory();
        }
        @Override public short getBurnTime() { return (short) numbers[0]; }
        @Override public short getCookTime() { return (short) numbers[2]; }
        @Override public int getCookTimeTotal() { return numbers[3]; }
        private void timer(int index, int ticks) {
            if (ticks < 0 || ticks > Short.MAX_VALUE) throw new IllegalArgumentException("Invalid furnace timer");
            numbers[index] = ticks;
            changed(TIMERS);
        }
        @Override public void setBurnTime(short ticks) { timer(0, ticks); }
        @Override public void setCookTime(short ticks) { timer(2, ticks); }
        @Override public void setCookTimeTotal(int ticks) { timer(3, ticks); }
        private CompoundTag recipes() {
            return history == null ? new CompoundTag() : history;
        }
        @Override public int getRecipeUsedCount(NamespacedKey key) { return number(recipes(), key.toString(), 0); }
        @Override public boolean hasRecipeUsedCount(NamespacedKey key) { return recipes().get(key.toString()) != null; }
        @Override public Map<CookingRecipe<?>, Integer> getRecipesUsed() {
            var result = new LinkedHashMap<CookingRecipe<?>, Integer>();
            var data = recipes();
            for (var key : data.entries().keySet()) {
                if (RecipeRegistry.getRecipeById(key) instanceof CookingRecipe<?> recipe)
                    result.put(recipe, number(data, key, 0));
            }
            return Collections.unmodifiableMap(result);
        }
        private static void setCount(CompoundTag counts, CookingRecipe<?> recipe, int count) {
            if (recipe == null || recipe.getKey() == null ||
                    !(RecipeRegistry.getRecipe(recipe.getKey()) instanceof CookingRecipe<?>))
                throw new IllegalArgumentException("Expected a registered cooking recipe");
            String key = recipe.getKey().toString();
            if (count > 0) counts.putInt(key, count);
            else counts.entries().remove(key);
        }
        @Override public void setRecipeUsedCount(CookingRecipe<?> recipe, int count) {
            var next = copyCompound(recipes());
            setCount(next, recipe, count);
            history = next;
            changed(HISTORY);
        }
        @Override public void setRecipesUsed(Map<CookingRecipe<?>, Integer> list) {
            var next = new CompoundTag();
            Objects.requireNonNull(list).forEach((recipe, count) -> setCount(next, recipe, count));
            history = next;
            changed(HISTORY);
        }
        @Override public double getCookSpeedMultiplier() { return speed; }
        @Override public void setCookSpeedMultiplier(double value) {
            if (!(value >= 0 && value <= 200)) throw new IllegalArgumentException("Invalid cooking speed");
            speed = value;
            ItemStack input = getSnapshotInventory().getSmelting();
            int duration = 200;
            if (!StorageInventory.empty(input)) {
                var recipes = RecipeRegistry.iterator();
                while (recipes.hasNext()) {
                    if (!(recipes.next() instanceof CookingRecipe<?> recipe)) continue;
                    if (!(switch (type) {
                        case FURNACE -> recipe instanceof FurnaceRecipe;
                        case SMOKER -> recipe instanceof SmokingRecipe;
                        case BLAST_FURNACE -> recipe instanceof BlastingRecipe;
                        default -> false;
                    })) continue;
                    RecipeChoice choice = recipe.getInputChoice();
                    if ((choice instanceof RecipeChoice.MaterialChoice || choice instanceof RecipeChoice.ExactChoice)
                            && choice.test(input)) duration = recipe.getCookingTime();
                }
            }
            numbers[3] = speed == 0 ? Short.MAX_VALUE :
                    Math.clamp((long) Math.ceil(duration / speed), 1, Short.MAX_VALUE);
            changed(SPEED);
        }
    }
    private static final class Smoke extends Oven implements Smoker { Smoke(Source src) { super(src); } }
    private static final class Blast extends Oven implements BlastFurnace { Blast(Source src) { super(src); } }
    private static final class Brew extends ContainerState implements BrewingStand {
        Brew(Source src) { super(src); }
        @Override public BrewerInventory getInventory() { return (BrewerInventory) super.getInventory(); }
        @Override public BrewerInventory getSnapshotInventory() {
            return (BrewerInventory) super.getSnapshotInventory();
        }
        @Override public int getBrewingTime() { return numbers[5]; }
        @Override public int getRecipeBrewTime() { return brewLength; }
        @Override public int getFuelLevel() { return numbers[6]; }
        @Override public void setBrewingTime(int ticks) {
            if (ticks < 0 || ticks > Short.MAX_VALUE) throw new IllegalArgumentException("Invalid brewing time");
            numbers[5] = ticks;
            changed(BREW);
        }
        @Override public void setRecipeBrewTime(int ticks) {
            if (ticks <= 0 || ticks > Short.MAX_VALUE) throw new IllegalArgumentException("Invalid recipe duration");
            brewLength = ticks;
            changed(BREW_LENGTH);
        }
        @Override public void setFuelLevel(int fuel) {
            if (fuel < 0 || fuel > Byte.MAX_VALUE) throw new IllegalArgumentException("Invalid brewing fuel");
            numbers[6] = fuel;
            changed(FUEL);
        }
    }
}
