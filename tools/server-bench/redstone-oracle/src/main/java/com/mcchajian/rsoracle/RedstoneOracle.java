package com.mcchajian.rsoracle;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockSupport;
import org.bukkit.block.Container;
import org.bukkit.block.TileState;
import org.bukkit.block.data.BlockData;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Redstone oracle harness for Paper 1.21.11.
 *
 * -Drs.mode=meta: dump per-block piston reaction / hardness / light / tile-state / face-sturdy.
 * default: run plugins/RedstoneOracle/scenario.txt tick script:
 *   at &lt;tick&gt; &lt;console command...&gt;
 *   probe &lt;tick&gt; &lt;label&gt; &lt;x&gt; &lt;y&gt; &lt;z&gt;
 *   watch &lt;t0&gt; &lt;t1&gt; &lt;label&gt; &lt;x&gt; &lt;y&gt; &lt;z&gt;
 *   end &lt;tick&gt;
 */
public final class RedstoneOracle extends JavaPlugin {
    private long tick = 0;
    private long endTick = Long.MAX_VALUE;
    private final List<String[]> atCmds = new ArrayList<>();
    private final List<String[]> probes = new ArrayList<>();
    private final List<String[]> items = new ArrayList<>();
    private final List<String[]> watches = new ArrayList<>();
    private final Map<String, String> lastWatch = new LinkedHashMap<>();
    private boolean done = false;

    @Override
    public void onEnable() {
        final String mode = System.getProperty("rs.mode", "scenario");
        if ("meta".equals(mode)) {
            runMeta();
            return;
        }
        loadScenario();
        Bukkit.getScheduler().runTaskTimer(this, this::step, 1L, 1L);
    }

    private String stateAt(int x, int y, int z) {
        final World world = Bukkit.getWorlds().get(0);
        return world.getBlockAt(x, y, z).getBlockData().getAsString(false);
    }

    private void runMeta() {
        final World world = Bukkit.getWorlds().get(0);
        final int sx = 100, sy = 250, sz = 100;
        final List<String> out = new ArrayList<>();
        for (Material m : Material.values()) {
            if (!m.isBlock() || m.isAir() || m.isLegacy()) {
                continue;
            }
            BlockData data;
            try {
                data = m.createBlockData();
            } catch (RuntimeException e) {
                continue;
            }
            final String state = data.getAsString(false);
            String reaction = "?";
            String be = "0";
            int mask = 0;
            int center = 0;
            try {
                Block b = world.getBlockAt(sx, sy, sz);
                b.setBlockData(data, false);
                reaction = b.getPistonMoveReaction().name();
                be = (b.getState() instanceof TileState) ? "1" : "0";
                int bit = 0;
                for (BlockFace f : new BlockFace[] {BlockFace.NORTH, BlockFace.EAST,
                        BlockFace.SOUTH, BlockFace.WEST, BlockFace.UP, BlockFace.DOWN}) {
                    if (data.isFaceSturdy(f, BlockSupport.FULL)) {
                        mask |= (1 << bit);
                    }
                    if (data.isFaceSturdy(f, BlockSupport.CENTER)) {
                        center |= (1 << bit);
                    }
                    bit++;
                }
                b.setBlockData(Material.AIR.createBlockData(), false);
            } catch (RuntimeException e) {
                reaction = "ERR:" + e.getClass().getSimpleName();
            }
            out.add(String.format("%s|%s|%s|%d|%s|%d|%d|%s|%s",
                    m.name().toLowerCase(), state, reaction, data.getLightEmission(), be, mask,
                    center, Float.toString(m.getHardness()), data.isOccluding() ? "1" : "0"));
        }
        final File dst = new File(getDataFolder(), "meta.txt");
        getDataFolder().mkdirs();
        try (PrintWriter w = new PrintWriter(dst, StandardCharsets.UTF_8)) {
            for (String line : out) {
                w.println(line);
            }
        } catch (Exception e) {
            getLogger().severe("meta write failed: " + e);
        }
        getLogger().info("[rs-meta] wrote " + out.size() + " materials to " + dst);
        Bukkit.shutdown();
    }

    private void loadScenario() {
        final File file = new File(getDataFolder(), "scenario.txt");
        if (!file.isFile()) {
            getLogger().severe("[rs-scene] missing " + file);
            Bukkit.shutdown();
            return;
        }
        try {
            for (String raw : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                final String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                final String[] parts = line.split("\\s+");
                switch (parts[0]) {
                    case "at":
                        atCmds.add(new String[] {parts[1], line.substring(line.indexOf(' ') + 1).substring(parts[1].length()).trim()});
                        break;
                    case "probe":
                        probes.add(new String[] {parts[1], parts[2], parts[3], parts[4], parts[5]});
                        break;
                    case "item":
                        items.add(new String[] {parts[1], parts[2], parts[3], parts[4], parts[5], parts[6], parts[7]});
                        break;
                    case "watch":
                        watches.add(new String[] {parts[1], parts[2], parts[3], parts[4], parts[5], parts[6]});
                        break;
                    case "end":
                        endTick = Long.parseLong(parts[1]);
                        break;
                    default:
                        getLogger().warning("[rs-scene] unknown line: " + line);
                }
            }
        } catch (Exception e) {
            getLogger().severe("[rs-scene] read failed: " + e);
            Bukkit.shutdown();
        }
    }

    private void step() {
        if (done) {
            return;
        }
        for (String[] c : atCmds) {
            if (Long.parseLong(c[0]) == tick) {
                try {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), c[1]);
                } catch (RuntimeException e) {
                    getLogger().warning("[rs-scene] cmd failed @" + tick + ": " + c[1] + " -> " + e);
                }
            }
        }
        for (String[] it : items) {
            if (Long.parseLong(it[0]) == tick) {
                final int x = Integer.parseInt(it[1]), y = Integer.parseInt(it[2]), z = Integer.parseInt(it[3]);
                final int slot = Integer.parseInt(it[4]);
                final Material m = Material.matchMaterial(it[5]);
                final int count = Integer.parseInt(it[6]);
                final Block b = Bukkit.getWorlds().get(0).getBlockAt(x, y, z);
                final org.bukkit.block.BlockState st = b.getState();
                if (m != null && st instanceof Container c) {
                    c.getInventory().setItem(slot, new ItemStack(m, count));
                    c.update(true, false);
                } else {
                    getLogger().warning("[rs-scene] item failed @" + tick + " " + it[5] + " state=" + st.getClass().getSimpleName());
                }
            }
        }
        for (String[] p : probes) {
            if (Long.parseLong(p[0]) == tick) {
                final int x = Integer.parseInt(p[2]), y = Integer.parseInt(p[3]), z = Integer.parseInt(p[4]);
                getLogger().info(String.format("[rs-probe] tick=%d %s @ (%d,%d,%d) = %s",
                        tick, p[1], x, y, z, stateAt(x, y, z)));
            }
        }
        for (String[] w : watches) {
            final long t0 = Long.parseLong(w[0]), t1 = Long.parseLong(w[1]);
            if (tick < t0 || tick > t1) {
                continue;
            }
            final int x = Integer.parseInt(w[3]), y = Integer.parseInt(w[4]), z = Integer.parseInt(w[5]);
            final String cur = stateAt(x, y, z);
            final String prev = lastWatch.get(w[2]);
            if (prev == null || !prev.equals(cur)) {
                getLogger().info(String.format("[rs-watch] tick=%d %s = %s", tick, w[2], cur));
                lastWatch.put(w[2], cur);
            }
        }
        if (tick >= endTick) {
            done = true;
            getLogger().info("[rs-scene] END tick=" + tick);
            Bukkit.getScheduler().runTaskLater(this, Bukkit::shutdown, 2L);
        }
        tick++;
    }
}
