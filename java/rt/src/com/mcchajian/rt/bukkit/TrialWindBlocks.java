package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.Bootstrap;
import com.mcchajian.rt.NativeBridge;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.PriorityQueue;
import org.bukkit.ExplosionResult;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.SoundCategory;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.Lightable;
import org.bukkit.block.data.Openable;
import org.bukkit.block.data.Powerable;
import org.bukkit.event.entity.EntityExplodeEvent;

/** Trigger interactions only. No block destruction or drops. */
final class TrialWindBlocks {
    private TrialWindBlocks() {}

    private record Cell(int x, int y, int z) {
        Cell above() { return new Cell(x,y+1,z); }
        Location center(McWorld world) { return new Location(world,x+.5,y+.5,z+.5); }
    }

    private record Release(long due, McWorld world, Cell cell, int pressed, int unpressed, boolean wood) {}
    private static final PriorityQueue<Release> releases = new PriorityQueue<>(Comparator.comparingLong(Release::due));

    static int apply(TrialEffects.Result source, Location center, int[] cells) {
        if (cells == null || cells.length % 4 != 0) return 0;
        var world = source.world();
        var sampled = new HashMap<Cell,Integer>(cells.length / 3);
        var blocks = new ArrayList<Block>(cells.length / 4);
        for (int i = 0; i < cells.length; i += 4) {
            var cell = new Cell(cells[i],cells[i+1],cells[i+2]);
            if (sampled.putIfAbsent(cell,cells[i+3]) == null) {
                blocks.add(world.getBlockAt(cell.x,cell.y,cell.z));
            }
        }
        var event = new EntityExplodeEvent(source.source(),center.clone(),blocks,1f, ExplosionResult.TRIGGER_BLOCK);
        var manager = BukkitBridge.pluginManager();
        if (manager != null) manager.call(event);
        if (event.isCancelled()) return 0;
        // A plugin can remove any sampled block. Never follow an injected
        // position into another world or toggle the same switch twice.
        var selected = new LinkedHashSet<Cell>();
        for (var block : blocks) {
            if (block == null || block.getWorld() != world) continue;
            var cell = new Cell(block.getX(),block.getY(),block.getZ());
            if (sampled.containsKey(cell)) selected.add(cell);
        }
        for (var cell : selected) {
            int old = sampled.get(cell);
            var type = BukkitBridge.materialOfState(old);
            if (type == Material.IRON_DOOR || type == Material.IRON_TRAPDOOR) continue;
            boolean door = Tag.DOORS.isTagged(type);
            if (door && sampled.containsKey(cell.above()) && !selected.contains(cell.above())) continue;
            trigger(world,cell,old,type,door,sampled.getOrDefault(cell.above(),-1));
        }
        return selected.size();
    }

    private static void trigger(McWorld world, Cell cell, int old, Material type, boolean door, int upper) {
        if (type == Material.BELL) {
            if (state(world,cell) == old) sound(world,cell,"bell.use",1f);
            return;
        }
        boolean button = Tag.BUTTONS.isTagged(type);
        boolean gate = Tag.FENCE_GATES.isTagged(type);
        boolean trap = Tag.TRAPDOORS.isTagged(type);
        boolean candle = Tag.CANDLES.isTagged(type) || Tag.CANDLE_CAKES.isTagged(type);
        if (!(door || button || gate || trap || candle || type == Material.LEVER)) return;
        var data = BukkitBridge.blockDataOf(old);
        if (candle && data instanceof Lightable lit && lit.isLit()) {
            lit.setLit(false);
            if (set(world,cell,old,BukkitBridge.stateOfData(data))) sound(world,cell,"candle.extinguish",1f);
        } else if (data instanceof Powerable power) {
            if (type == Material.LEVER) {
                power.setPowered(!power.isPowered());
                if (set(world,cell,old,BukkitBridge.stateOfData(data)))
                    sound(world,cell,"lever.click",power.isPowered() ? .6f : .5f);
            } else if (!power.isPowered() && button && releases.size() < 4096) {
                boolean wood = Tag.WOODEN_BUTTONS.isTagged(type);
                power.setPowered(true);
                int pressed = BukkitBridge.stateOfData(data);
                if (set(world,cell,old,pressed)) {
                    releases.add(new Release(Bootstrap.playerTick()+(wood ? 30 : 20),world,cell,pressed,old,wood));
                    sound(world,cell,wood ? "wooden_button.click_on" : "stone_button.click_on",.6f);
                }
            } else if (!power.isPowered() && data instanceof Openable open) {
                open.setOpen(!open.isOpen());
                int changed = BukkitBridge.stateOfData(data);
                if (door) {
                    if (!(data instanceof Bisected side) || side.getHalf() != Bisected.Half.BOTTOM) return;
                    if (!door(world,cell,old,changed,upper,type,open.isOpen())) return;
                } else if (!set(world,cell,old,changed)) return;
                String key = gate ? "fence_gate" : (type.name().contains("COPPER") ? "copper_" : "wooden_")
                        + (trap ? "trapdoor" : "door");
                sound(world,cell,key+(open.isOpen() ? ".open" : ".close"),1f);
            }
        }
    }

    private static int state(McWorld world, Cell cell) {
        return NativeBridge.worldStateInDimension(world.dimensionId(),cell.x,cell.y,cell.z);
    }

    private static boolean set(McWorld world, Cell cell, int old, int next) {
        long[] row = McBlock.prepareChange(world,cell.x,cell.y,cell.z,next);
        return row != null && row[1] == old && McBlock.commitChange(world,row);
    }

    private static boolean door(McWorld world, Cell cell, int old, int next, int upper, Material type, boolean open) {
        if (upper < 0) upper = state(world,cell.above());
        if (upper < 0 || BukkitBridge.materialOfState(upper) != type) return false;
        var top = BukkitBridge.blockDataOf(upper);
        if (!(top instanceof Bisected side) || side.getHalf() != Bisected.Half.TOP ||
                !(top instanceof Powerable power) || power.isPowered() ||
                !(top instanceof Openable other) || other.isOpen() == open) return false;
        other.setOpen(open);
        long[] lower = McBlock.prepareChange(world,cell.x,cell.y,cell.z,next);
        long[] higher = McBlock.prepareChange(world,cell.x,cell.y+1,cell.z,BukkitBridge.stateOfData(top));
        if (lower == null || higher == null || lower[1] != old || higher[1] != upper) return false;
        long[] both = java.util.Arrays.copyOf(lower,12);
        System.arraycopy(higher,0,both,6,6);
        return NativeBridge.worldApplyCommandBlocks(world.dimensionId(),both,2,false) == 2;
    }

    static void tick(long now) {
        while (!releases.isEmpty() && releases.peek().due <= now) {
            var button = releases.remove();
            if (set(button.world,button.cell,button.pressed,button.unpressed))
                sound(button.world,button.cell,button.wood ? "wooden_button.click_off" : "stone_button.click_off",.5f);
        }
    }

    private static void sound(McWorld world, Cell cell, String effect, float pitch) {
        world.playSound(cell.center(world),"minecraft:block."+effect,SoundCategory.BLOCKS,.6f,pitch);
    }
}
