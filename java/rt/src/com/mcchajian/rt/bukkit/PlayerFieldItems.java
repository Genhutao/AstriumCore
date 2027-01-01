package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.Bootstrap;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.entity.McItem;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.CombatItem;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.HandSlot;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.BlockSupport;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Lightable;
import org.bukkit.block.data.MultipleFacing;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.CaveVinesPlant;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.player.PlayerHarvestBlockEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

/** Host-thread right-click actions with checked support blocks and one inventory/world transaction. */
public final class PlayerFieldItems {
    private PlayerFieldItems() {}

    private enum Kind { HOE, SHOVEL, AXE, WAX, GROW, LIGHT, PICK }
    private static final EnumMap<Material, Kind> ACTIONS = new EnumMap<>(Material.class);
    private static final BlockFace[] SIDES = {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH,
            BlockFace.WEST, BlockFace.UP};

    static {
        for (Material material : Material.values()) {
            String name = material.name();
            if (name.startsWith("LEGACY_")) continue;
            if (name.endsWith("_HOE")) ACTIONS.put(material, Kind.HOE);
            else if (name.endsWith("_SHOVEL")) ACTIONS.put(material, Kind.SHOVEL);
            else if (name.endsWith("_AXE")) ACTIONS.put(material, Kind.AXE);
        }
        ACTIONS.put(Material.FLINT_AND_STEEL, Kind.LIGHT);
        ACTIONS.put(Material.FIRE_CHARGE, Kind.LIGHT);
        ACTIONS.put(Material.HONEYCOMB, Kind.WAX);
        ACTIONS.put(Material.BONE_MEAL, Kind.GROW);
    }

    public static boolean accepts(Material material) { return ACTIONS.containsKey(material); }

    static boolean harvestable(Material block) {
        return block == Material.SWEET_BERRY_BUSH || block == Material.CAVE_VINES || block == Material.CAVE_VINES_PLANT;
    }

    private record Proposal(BlockData data, Sound sound, Particle particles) {}

    private static Proposal replacement(Material material, Sound sound) {
        return new Proposal(BukkitBridge.blockDataOf(BukkitBridge.stateOfMaterial(material)), sound, null);
    }

    private static boolean harvest(BlockData data, Kind action) {
        if (data.getMaterial() == Material.SWEET_BERRY_BUSH) {
            var bush = (Ageable) data;
            return bush.getAge() == bush.getMaximumAge() || bush.getAge() > 1 && action != Kind.GROW;
        }
        return data instanceof CaveVinesPlant vines && vines.hasBerries();
    }

    private static Proposal collect(BlockData data, List<ItemStack> drops) {
        if (data instanceof CaveVinesPlant vine) {
            vine.setBerries(false);
            drops.add(new ItemStack(Material.GLOW_BERRIES));
            return new Proposal(vine, Sound.BLOCK_CAVE_VINES_PICK_BERRIES, null);
        }
        var bush = (Ageable) data;
        int ripeBonus = bush.getAge() == bush.getMaximumAge() ? 1 : 0;
        drops.add(new ItemStack(Material.SWEET_BERRIES, ThreadLocalRandom.current().nextInt(1, 3) + ripeBonus));
        bush.setAge(1);
        return new Proposal(bush, Sound.BLOCK_SWEET_BERRY_BUSH_PICK_BERRIES, null);
    }

    private static final class Changes {
        final McWorld world;
        final List<long[]> rows = new ArrayList<>(3);
        final Block clicked;
        Block affected;
        long[] changed;

        Changes(McWorld world, Block clicked) {
            this.world = world;
            this.clicked = clicked;
            this.affected = clicked;
            this.changed = read(clicked);
        }

        private long[] read(Block block) {
            int x = block.getX(), y = block.getY(), z = block.getZ();
            if (y < world.getMinHeight() || y >= world.getMaxHeight()) return null;
            long key = (long) x << 38 | (long) (z & 0x3ffffff) << 12 | (y & 0xfff);
            for (var row : rows) if (row[0] == key) return row;
            var row = McBlock.prepareChange(world, x, y, z, 0);
            if (row != null) {
                row[3] = row[1];
                rows.add(row);
            }
            return row;
        }

        BlockData neighbor(BlockFace side) {
            var row = read(affected.getRelative(side));
            return row == null ? null : BukkitBridge.blockDataOf((int) row[1]);
        }

        boolean openAbove() {
            var above = neighbor(BlockFace.UP);
            return above != null && above.getMaterial().isAir();
        }

        boolean move(BlockFace face) {
            affected = clicked.getRelative(face);
            changed = read(affected);
            return changed != null;
        }

        boolean commit(int proposed) {
            changed[3] = proposed;
            long[] batch = new long[6 * rows.size()];
            for (int i = 0; i < rows.size(); ++i) System.arraycopy(rows.get(i), 0, batch, i * 6, 6);
            return NativeBridge.worldApplyCommandBlocks(world.dimensionId(), batch, rows.size(), false) == rows.size();
        }
    }

    private static Proposal hoe(Changes changes, Material type, BlockFace face, List<ItemStack> drops) {
        if (type == Material.ROOTED_DIRT) {
            drops.add(new ItemStack(Material.HANGING_ROOTS));
            return replacement(Material.DIRT, Sound.ITEM_HOE_TILL);
        }
        Material result = switch (type) {
            case GRASS_BLOCK, DIRT_PATH, DIRT -> Material.FARMLAND;
            case COARSE_DIRT -> Material.DIRT;
            default -> null;
        };
        return result == null || face == BlockFace.DOWN || !changes.openAbove() ? null :
                replacement(result, Sound.ITEM_HOE_TILL);
    }

    private static boolean campfire(Material type) {
        return type == Material.CAMPFIRE || type == Material.SOUL_CAMPFIRE;
    }

    private static Proposal shovel(Changes changes, BlockData data, BlockFace face) {
        if (face == BlockFace.DOWN) return null;
        if (campfire(data.getMaterial()) && data instanceof Lightable fire && fire.isLit()) {
            fire.setLit(false);
            return new Proposal(data, Sound.BLOCK_FIRE_EXTINGUISH, Particle.SMOKE);
        }
        return switch (data.getMaterial()) {
            case GRASS_BLOCK, DIRT, COARSE_DIRT, PODZOL, MYCELIUM, ROOTED_DIRT -> changes.openAbove()
                    ? replacement(Material.DIRT_PATH, Sound.ITEM_SHOVEL_FLATTEN) : null;
            default -> null;
        };
    }

    private static Proposal preserve(BlockData data, String name, Sound sound, Particle particles) {
        Material next = Material.getMaterial(name);
        if (next == null) return null;
        var result = BukkitBridge.blockDataOf(BukkitBridge.stateOfMaterial(next));
        if (result.getMaterial() != next) return null;
        data.copyTo(result);
        return new Proposal(result, sound, particles);
    }

    private static Proposal axe(BlockData data, boolean wax) {
        String name = data.getMaterial().name();
        if (!wax && !name.startsWith("STRIPPED_") && (name.endsWith("_LOG") || name.endsWith("_WOOD") ||
                name.endsWith("_STEM") || name.endsWith("_HYPHAE") || name.equals("BAMBOO_BLOCK"))) {
            return preserve(data, "STRIPPED_" + name, Sound.ITEM_AXE_STRIP, null);
        }
        // Paired doors and block entities need a separate transaction for the other half or NBT.
        if (!name.contains("COPPER") || name.endsWith("_DOOR") || name.endsWith("_CHEST") ||
                name.endsWith("_STATUE")) return null;
        if (wax) return preserve(data, "WAXED_" + name, Sound.ITEM_HONEYCOMB_WAX_ON, Particle.WAX_ON);
        if (name.startsWith("WAXED_"))
            return preserve(data, name.substring(6), Sound.ITEM_AXE_WAX_OFF, Particle.WAX_OFF);
        String earlier = name.startsWith("OXIDIZED_") ? "WEATHERED_" + name.substring(9) :
                name.startsWith("WEATHERED_") ? "EXPOSED_" + name.substring(10) :
                name.equals("EXPOSED_COPPER") ? "COPPER_BLOCK" :
                name.startsWith("EXPOSED_") ? name.substring(8) : null;
        return earlier == null ? null : preserve(data, earlier, Sound.ITEM_AXE_SCRAPE, Particle.SCRAPE);
    }

    private static Proposal fertilize(Changes changes, BlockData data) {
        if (data instanceof CaveVinesPlant vine && !vine.hasBerries()) {
            vine.setBerries(true);
        } else if (data instanceof Ageable crop && crop.getAge() < crop.getMaximumAge()) {
            int amount;
            switch (data.getMaterial()) {
                case WHEAT, CARROTS, POTATOES, BEETROOTS -> {
                    var ground = changes.neighbor(BlockFace.DOWN);
                    if (ground == null || ground.getMaterial() != Material.FARMLAND) return null;
                    amount = ThreadLocalRandom.current().nextInt(2, 6);
                    if (data.getMaterial() == Material.BEETROOTS) amount /= 3;
                }
                case SWEET_BERRY_BUSH, COCOA -> amount = 1;
                default -> { return null; }
            }
            crop.setAge(Math.min(crop.getMaximumAge(), crop.getAge() + amount));
        } else return null;
        return new Proposal(data, Sound.ITEM_BONE_MEAL_USE, Particle.HAPPY_VILLAGER);
    }

    private static boolean burnable(BlockData data) {
        return !(data instanceof Waterlogged wet && wet.isWaterlogged()) && data.getMaterial().isBurnable();
    }

    private static Proposal light(Changes changes, BlockData data, BlockFace face, Material item) {
        Sound sound = item == Material.FIRE_CHARGE ? Sound.ITEM_FIRECHARGE_USE : Sound.ITEM_FLINTANDSTEEL_USE;
        Material type = data.getMaterial();
        if ((campfire(type) || type.name().endsWith("CANDLE") || type.name().endsWith("CANDLE_CAKE")) &&
                data instanceof Lightable lit && !lit.isLit() &&
                !(data instanceof Waterlogged wet && wet.isWaterlogged())) {
            lit.setLit(true);
            return new Proposal(data, sound, null);
        }
        if (!changes.move(face) || !BukkitBridge.materialOfState((int) changes.changed[1]).isAir()) return null;
        var below = changes.neighbor(BlockFace.DOWN);
        if (below == null) return null;
        if (below.getMaterial() == Material.SOUL_SAND || below.getMaterial() == Material.SOUL_SOIL)
            return replacement(Material.SOUL_FIRE, sound);
        var result = replacement(Material.FIRE, sound);
        if (below.isFaceSturdy(BlockFace.UP, BlockSupport.FULL) || burnable(below)) return result;
        var fire = (MultipleFacing) result.data;
        boolean lit = false;
        for (var side : SIDES) {
            var neighbor = changes.neighbor(side);
            if (neighbor == null) return null;
            if (burnable(neighbor)) {
                fire.setFace(side, true);
                lit = true;
            }
        }
        return lit ? result : null;
    }

    private static boolean valid(McPlayer player, McWorld world, PlayerInventoryImpl inventory,
                                 HandSlot source, GameMode mode, Location eye, Block affected) {
        return !player.isSleeping() && (source.before() == null || !player.hasCooldown(source.before())) &&
                PlayerBuckets.current(player, inventory, source, world, mode, eye) &&
                world.getWorldBorder().isInside(affected.getLocation());
    }

    /** All reservations stay invisible until the innermost operation has committed. */
    private static boolean reserve(McWorld world, Location position, List<ItemStack> drops, int index,
                                   BooleanSupplier commit) {
        if (index == drops.size()) return commit.getAsBoolean();
        var stack = drops.get(index);
        if (stack == null || stack.isEmpty() || stack.getAmount() > stack.getMaxStackSize()) return false;
        return McItem.spawnPrepared(stack, position, world, 10, world.dimensionId(), null, null,
                () -> reserve(world, position, drops, index + 1, commit)) != null;
    }

    private static int approve(Kind kind, McPlayer player, Changes change, int proposed, HandSlot source,
                               EquipmentSlot hand, Material item, List<ItemStack> drops) {
        var plugins = BukkitBridge.pluginManager();
        if (plugins == null) return proposed;
        if (kind == Kind.PICK) {
            var event = new PlayerHarvestBlockEvent(player, change.clicked, hand, drops);
            plugins.call(event);
            return event.isCancelled() || drops.size() > 16 ? -1 : proposed;
        }
        if (kind == Kind.GROW) {
            var block = change.affected;
            List<BlockState> states = new ArrayList<>(1);
            states.add(new McBlockState(change.world, block.getX(), block.getY(), block.getZ(), proposed));
            var event = new BlockFertilizeEvent(block, player, states);
            plugins.call(event);
            if (event.isCancelled() || states.size() != 1 || !(states.getFirst() instanceof McBlockState result) ||
                    !result.isPlaced() || result.getWorld() != change.world || result.getX() != block.getX() ||
                    result.getY() != block.getY() || result.getZ() != block.getZ() ||
                    result.getType() != BukkitBridge.materialOfState(proposed)) return -1;
            if (result.getBlockData() instanceof Ageable next &&
                    BukkitBridge.blockDataOf((int) change.changed[1]) instanceof Ageable old &&
                    next.getAge() < old.getAge()) return -1;
            return result.getStateId();
        }
        if (kind == Kind.LIGHT) {
            var reason = item == Material.FIRE_CHARGE ? BlockIgniteEvent.IgniteCause.FIREBALL :
                    BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL;
            var event = new BlockIgniteEvent(change.affected, reason, player);
            plugins.call(event);
            if (event.isCancelled() || !PlayerProtection.inventory(player).currentHandSlot(source)) return -1;
        }
        return Bootstrap.allowItemBlockChange(change.world, change.affected, (int) change.changed[1], proposed,
                change.clicked, source.proposal(), player, hand) ? proposed : -1;
    }

    static int use(McPlayer player, McWorld world, PlayerInventoryImpl inv, HandSlot source,
                   EquipmentSlot hand, int x, int y, int z, int expected, BlockFace face,
                   float cx, float cy, float cz) {
        Material item = source.before() == null || source.before().isModItem() ? Material.AIR : source.before().getType();
        Kind action = ACTIONS.get(item);
        BlockData data = BukkitBridge.blockDataOf(expected);
        if (!player.isSneaking() && harvestable(data.getMaterial()) && harvest(data, action)) action = Kind.PICK;
        if (action == null) return 0;
        var clicked = world.getBlockAt(x, y, z);
        var mode = player.getGameMode();
        var eye = player.getEyeLocation();
        double reach = PlayerProtection.attribute(player, Attribute.BLOCK_INTERACTION_RANGE) +
                (mode == GameMode.CREATIVE ? .5 : 0);
        if ((mode != GameMode.SURVIVAL && mode != GameMode.CREATIVE) || !(reach > 0 && Double.isFinite(reach)) ||
                !Float.isFinite(cx) || !Float.isFinite(cy) || !Float.isFinite(cz) ||
                cx < 0 || cx > 1 || cy < 0 || cy > 1 || cz < 0 || cz > 1 ||
                eye.distanceSquared(clicked.getLocation().add(cx, cy, cz)) > reach * reach + 1e-6 ||
                !valid(player, world, inv, source, mode, eye, clicked)) return 1;
        var changes = new Changes(world, clicked);
        if (changes.changed == null || changes.changed[1] != expected) return 1;
        boolean committed = false;
        try {
            var drops = new ArrayList<ItemStack>();
            Proposal proposal = switch (action) {
                case HOE -> hoe(changes, data.getMaterial(), face, drops);
                case SHOVEL -> shovel(changes, data, face);
                case AXE, WAX -> axe(data, action == Kind.WAX);
                case GROW -> fertilize(changes, data);
                case LIGHT -> light(changes, data, face, item);
                case PICK -> collect(data, drops);
            };
            if (proposal == null) return 0;
            if (!valid(player, world, inv, source, mode, eye, changes.affected)) return 1;
            var sameItem = inv.watchHand(source);
            var plugins = BukkitBridge.pluginManager();
            if (plugins != null) {
                var interact = new PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, source.proposal(),
                        clicked, face, hand, new Vector(cx, cy, cz));
                plugins.call(interact);
                if (interact.useInteractedBlock() == Event.Result.DENY || interact.useItemInHand() == Event.Result.DENY ||
                        !sameItem.getAsBoolean() || !valid(player, world, inv, source, mode, eye, changes.affected)) return 1;
            }
            int proposed = approve(action, player, changes, BukkitBridge.stateOfData(proposal.data),
                    source, hand, item, drops);
            if (proposed < 0 || !sameItem.getAsBoolean() ||
                    !valid(player, world, inv, source, mode, eye, changes.affected)) return 1;
            boolean tool = action == Kind.HOE || action == Kind.AXE || action == Kind.SHOVEL ||
                    action == Kind.LIGHT && item == Material.FLINT_AND_STEEL;
            CombatItem wear = tool ? new CombatItem(source.index(), source.before()) : null;
            ItemStack next = null;
            if (tool) next = PlayerProtection.preparedWear(player, wear, 1, false);
            else if (action != Kind.PICK) {
                next = source.proposal();
                if (mode != GameMode.CREATIVE) next.setAmount(next.getAmount() - 1);
            }
            if (!valid(player, world, inv, source, mode, eye, changes.affected)) return 1;
            final ItemStack result = next;
            var center = changes.affected.getLocation().add(.5, .5, .5);
            var spawn = action == Kind.HOE && !drops.isEmpty()
                    ? center.clone().add(face.getModX() * .7, face.getModY() * .7, face.getModZ() * .7) : center;
            boolean pick = action == Kind.PICK;
            committed = reserve(world, spawn, drops, 0, () -> {
                synchronized (inv) {
                    if (!sameItem.getAsBoolean()) return false;
                    return pick ? changes.commit(proposed)
                            : inv.commitBucket(source, result, null, () -> changes.commit(proposed)) == 1;
                }
            });
            if (!committed) return 1;
            if (tool && next == null) PlayerProtection.broken(player, wear);
            world.playSound(center, proposal.sound, SoundCategory.BLOCKS, 1f, 1f);
            if (proposal.particles != null) world.spawnParticle(proposal.particles, center, 12, .3, .3, .3, .01);
            return 2;
        } finally {
            if (!committed && player.isOnline() && player.getWorld() == world && !PlayerTeleports.transferring(player)) {
                player.updateInventory();
                PlayerBuckets.correct(player, clicked);
                if (changes.affected != clicked) PlayerBuckets.correct(player, changes.affected);
            }
        }
    }
}
