package com.mcchajian.whash;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.logging.Logger;

/**
 * P3c Paper 侧探针：按 docs/contracts/blockstring-v1.md 计算 4x4 区块
 * (y=-64..-1) 的方块规范化字符串 FNV-1a64 哈希，打印后自动停服。
 *
 * 遍历顺序严格按 index = wx | (wz&lt;&lt;6) | (wy&lt;&lt;12) 升序，
 * 即 wy 最慢、wz 次之、wx 最快（与 C++ 侧一致）。
 */
public final class WorldHashProbe extends JavaPlugin {

    private static final long FNV_OFFSET = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;

    @Override
    public void onEnable() {
        final Logger log = getLogger();
        final World world = Bukkit.getWorlds().get(0);

        long h = FNV_OFFSET;
        long blocks = 0L;
        final Set<String> sample = new LinkedHashSet<>();

        // wy (world y+64) 最慢, wz 次之, wx 最快 => index 严格升序
        for (int wy = 0; wy < 64; wy++) {
            final int y = wy - 64;
            for (int wz = 0; wz < 64; wz++) {
                for (int wx = 0; wx < 64; wx++) {
                    final String s = world.getBlockAt(wx, y, wz).getBlockData().getAsString();

                    for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
                        h = (h ^ (b & 0xFFL)) * FNV_PRIME;
                    }
                    h = (h ^ 0x00L) * FNV_PRIME;

                    blocks++;
                    if (sample.size() < 5) {
                        sample.add(s);
                    }
                }
            }
        }

        log.info(String.format("[whash] blocks=%d fnv=0x%016X", blocks, h));
        log.info("[whash] sample: " + String.join(" | ", sample));

        Bukkit.shutdown();
    }
}
