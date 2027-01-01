package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.entity.WireEntityUuid;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.BlockFace;
import org.bukkit.boss.DragonBattle;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.EntityType;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.entity.EnderDragonChangePhaseEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.entity.ExplosionPrimeEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** Run without a host. Live CAS, dimension and event tests are in the server-bench Paper probes. */
@SuppressWarnings({"deprecation", "removal"})
public final class EndCrystalTest {
    private static void check(boolean state, String message) {
        if (!state) throw new AssertionError(message);
    }

    private static boolean forbidden() {
        throw new AssertionError("Unusable hand reached native publication");
    }

    private static void invalid(Runnable work) {
        try {
            work.run();
            throw new AssertionError("Malformed input accepted");
        } catch (IllegalArgumentException expected) {
            // Required API contract.
        }
    }

    private static void identity() {
        for (int id : new int[]{1, 16383, 16384, 65535, 65536, 0x0fffffff, 0x10000000, 0x428085c1, Integer.MAX_VALUE}) {
            UUID key = WireEntityUuid.END_CRYSTAL.encode(id);
            check(key.version() == 4 && key.variant() == 2 && WireEntityUuid.END_CRYSTAL.decode(key) == id, "UUID " + id);
            check(key.getLeastSignificantBits() == WireEntityUuid.MOB.encode(id).getLeastSignificantBits(), "wire layout");
            for (var family : WireEntityUuid.values()) if (family != WireEntityUuid.END_CRYSTAL) {
                check(family.decode(key) == 0 && WireEntityUuid.END_CRYSTAL.decode(family.encode(id)) == 0,
                        "family collision " + family);
            }
            check(WireEntityUuid.END_CRYSTAL.decode(new UUID(key.getMostSignificantBits(),
                    key.getLeastSignificantBits() ^ 1)) == 0, "UUID alias");
        }
        check(WireEntityUuid.END_CRYSTAL.encode(1).getMostSignificantBits() == 0x4d43435259534000L,
                "crystal wire prefix");
        check(WireEntityUuid.END_CRYSTAL.decode(null) == 0, "null UUID");
    }

    private static void snapshot() {
        int[] row = {85, -3, 64, 0, 2, 0, 128, 0, 1};
        check(CrystalView.valid(row, 0), "valid crystal snapshot");
        check(!CrystalView.valid(row, 1) && !CrystalView.valid(null, 0) && !CrystalView.valid(row, -1),
                "row truncation");
        for (int[] change : new int[][]{{0,0},{1,-30_000_001},{2,2048},{3,30_000_000},{4,0},{4,26},{4,32},
                {5,-30_000_001},{6,-2049},{7,30_000_001},{8,3}}) {
            int[] bad = row.clone();
            bad[change[0]] = change[1];
            check(!CrystalView.valid(bad, 0), "malformed crystal " + Arrays.toString(bad));
        }
        for (var phase : DragonBattle.RespawnPhase.values()) {
            check(McDragonBattle.validDetails(new int[]{phase.ordinal(), 20, 200}), "end phase " + phase);
        }
        check(McDragonBattle.validDetails(new int[]{5, 0}), "legacy details");
        for (int[] bad : new int[][]{{0},{-1,0},{6,0},{0,-1},{0,21},{0,0,-1},{0,0,201}}) {
            check(!McDragonBattle.validDetails(bad), "corrupt battle " + Arrays.toString(bad));
        }
    }

    private static void events() {
        var world = new McWorld(2);
        var view = CrystalView.pending(world, 33, -3, 64, 0);
        EnderCrystal crystal = view.handle();
        check(EntityType.END_CRYSTAL.getEntityClass() == EnderCrystal.class && crystal.getType() == EntityType.END_CRYSTAL,
                "crystal entity API");
        check(!crystal.isDead() && !crystal.isValid() && !crystal.isInWorld() && !crystal.isShowingBottom()
                && crystal.getBeamTarget() == null && !crystal.isInvulnerable(), "proposed state");
        var into = new Location(null, 0, 0, 0, 90, 80);
        check(crystal.getLocation(into) == into && into.getWorld() == world && into.getX() == -2.5
                && into.getY() == 65 && into.getZ() == .5 && into.getPitch() == 0 && into.getYaw() == 0,
                "base anchor");
        check(crystal.getWidth() == 2 && crystal.getHeight() == 2 && crystal.getBoundingBox().getMinX() == -3.5
                && crystal.getBoundingBox().getMaxY() == 67, "bounds");
        crystal.setShowingBottom(true);
        crystal.setInvulnerable(true);
        var target = new Location(world, -.1, 128.1, 4.9);
        crystal.setBeamTarget(target);
        target.add(7, 7, 7);
        check(crystal.getBeamTarget().equals(new Location(world, -1, 128, 4))
                && crystal.isShowingBottom() && crystal.isInvulnerable(), "mutable metadata");
        invalid(() -> crystal.setBeamTarget(new Location(new McWorld(), 0, 1, 2)));
        invalid(() -> crystal.setBeamTarget(new Location(world, Double.NaN, 1, 2)));
        invalid(() -> crystal.setBeamTarget(new Location(world, 1, 2048, 2)));
        crystal.setBeamTarget(null);
        check(crystal.getBeamTarget() == null && crystal.isShowingBottom(), "clear beam");
        var block = world.getBlockAt(-3, 64, 0);
        var place = new EntityPlaceEvent(crystal, null, block, BlockFace.UP, EquipmentSlot.OFF_HAND);
        var spawn = new EntitySpawnEvent(crystal);
        place.setCancelled(true);
        check(place.getEntity() == crystal && place.getHand() == EquipmentSlot.OFF_HAND && place.getBlock() == block
                && place.isCancelled() && !spawn.isCancelled() && place.getHandlers() != spawn.getHandlers(), "placement");
        var explosion = new ExplosionPrimeEvent(crystal, 6f, false);
        explosion.setRadius(1.5f);
        explosion.setFire(true);
        check(DragonEvents.explosion(explosion.getRadius(), explosion.getFire()) == (1L << 32 | 0x3fc00000L),
                "explosion descriptor");
        check(DragonEvents.explosion(-1f, false) < 0 && DragonEvents.explosion(Float.NaN, true) < 0
                && DragonEvents.explosion(Float.POSITIVE_INFINITY, false) < 0, "invalid explosion");
        var phase = new EnderDragonChangePhaseEvent(null, EnderDragon.Phase.CIRCLING, EnderDragon.Phase.STRAFING);
        invalid(() -> phase.setNewPhase(null));
        phase.setNewPhase(EnderDragon.Phase.HOVER);
        phase.setCancelled(true);
        check(phase.getNewPhase() == EnderDragon.Phase.HOVER && phase.getCurrentPhase() == EnderDragon.Phase.CIRCLING
                && phase.isCancelled(), "phase veto");
        var destination = world.getBlockAt(4, 59, -8);
        var fromTo = new BlockFromToEvent(block, destination);
        fromTo.setCancelled(true);
        check(fromTo.getFace() == BlockFace.SELF && fromTo.getToBlock() == destination && fromTo.isCancelled(),
                "egg movement");
        var adjacent = new BlockFromToEvent(block, BlockFace.NORTH);
        check(adjacent.getToBlock().getZ() == -1 && adjacent.getToBlock() == adjacent.getToBlock(), "relative target");
        view.finish(false);
        check(crystal.isDead() && !crystal.isValid(), "released reservation");
    }

    private static void inventory() {
        var inv = new PlayerInventoryImpl(null);
        inv.setItemInMainHand(new ItemStack(Material.END_CRYSTAL, 8));
        inv.setItemInOffHand(new ItemStack(Material.END_CRYSTAL, 1));
        var main = inv.handSlot(EquipmentSlot.HAND);
        var off = inv.handSlot(EquipmentSlot.OFF_HAND);
        check(!inv.commitEndCrystal(main, true, () -> false) && inv.currentHandSlot(main), "rollback");
        check(inv.commitEndCrystal(main, false, () -> true) && inv.currentHandSlot(main), "creative debit");
        check(inv.commitEndCrystal(off, true, () -> true) && inv.getItemInOffHand() == null, "offhand debit");
        check(!inv.commitEndCrystal(off, true, EndCrystalTest::forbidden), "stale hand");
        check(inv.commitEndCrystal(main, true, () -> true) && inv.getItemInMainHand().getAmount() == 7,
                "main hand debit");
        var named = new ItemStack(Material.END_CRYSTAL);
        var meta = named.getItemMeta();
        meta.setDisplayName("Keep");
        named.setItemMeta(meta);
        inv.setItemInMainHand(named);
        check(!inv.commitEndCrystal(inv.handSlot(-1), true, EndCrystalTest::forbidden), "named crystal");
        check(!PlayerInventoryImpl.plainGlassBottle(named) && !PlayerInventoryImpl.plainEnderEye(named), "material gate");
        var bottles = new ItemStack(Material.GLASS_BOTTLE, 2);
        check(PlayerInventoryImpl.plainGlassBottle(bottles), "bottle input");
        inv.setItemInOffHand(bottles);
        var hand = inv.handSlot(EquipmentSlot.OFF_HAND);
        var next = new ItemStack(Material.GLASS_BOTTLE);
        var output = new ItemStack(Material.DRAGON_BREATH);
        check(inv.commitBucket(hand, next, output, () -> false) == 0 && inv.currentHandSlot(hand)
                && !inv.contains(Material.DRAGON_BREATH), "rejected cloud");
        var debit = new AtomicInteger();
        check(inv.commitBucket(hand, next, output, () -> debit.incrementAndGet() == 1) == 1
                && inv.contains(Material.DRAGON_BREATH) && inv.getItemInOffHand().getAmount() == 1
                && inv.commitBucket(hand, next, output, EndCrystalTest::forbidden) == 0 && debit.get() == 1,
                "one cloud debit");
        bottles.setItemMeta(meta);
        check(!PlayerInventoryImpl.plainGlassBottle(bottles), "named bottle");
    }

    public static void main(String[] args) {
        identity();
        snapshot();
        events();
        inventory();
        System.out.println("PASS crystal UUID, staged view, End battle, events, egg, inventory and breath rollback");
    }
}
