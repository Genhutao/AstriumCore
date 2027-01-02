package probe;

import java.util.Collection;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

@SuppressWarnings({"deprecation", "removal"})
public final class NaturalBreakProbe extends JavaPlugin {
    private int assertions;

    private void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        ++assertions;
    }

    private void only(Collection<ItemStack> drops, Material item, int amount) {
        check(drops.size() == 1, item + " expected one stack, got " + drops);
        var stack = drops.iterator().next();
        check(stack.getType() == item && stack.getAmount() == amount, item + " x" + amount + " got " + stack);
    }

    private static ItemStack tool(String id) {
        var result = new ItemStack(switch (id) {
            case "iron" -> Material.IRON_PICKAXE;
            case "wood" -> Material.WOODEN_PICKAXE;
            case "axe" -> Material.DIAMOND_AXE;
            case "shears" -> Material.SHEARS;
            case "shovel", "silkshovel" -> Material.DIAMOND_SHOVEL;
            default -> Material.DIAMOND_PICKAXE;
        });
        if (id.startsWith("silk")) result.addUnsafeEnchantment(Enchantment.SILK_TOUCH, 1);
        if (id.equals("fortune")) result.addUnsafeEnchantment(Enchantment.FORTUNE, 3);
        return result;
    }

    private void inspect(Player player, Block block) {
        var silk = tool("silk");
        var diamond = tool("diamond");
        var axe = tool("axe");
        var shears = tool("shears");
        var before = block.getState();
        check(before.getType() == Material.STONE, "initial block");
        only(block.getDrops(), Material.COBBLESTONE, 1);
        only(block.getDrops(null, null), Material.COBBLESTONE, 1);
        only(block.getDrops(silk), Material.STONE, 1);
        only(before.getDrops(diamond), Material.COBBLESTONE, 1);
        check(block.getDrops(axe).isEmpty(), "axe harvest");
        check(before.getDrops(new ItemStack(Material.AIR)).isEmpty(), "explicit air");
        var absent = before.copy();
        try {
            absent.getDrops();
            throw new AssertionError("unplaced drops");
        } catch (IllegalStateException expected) {
            check(!absent.isPlaced(), "unplaced remains unplaced");
        }

        block.setType(Material.DIAMOND_ORE, false);
        var ore = block.getState();
        only(before.getDrops(silk, player), Material.STONE, 1);
        only(ore.getDrops(), Material.DIAMOND, 1);
        only(block.getDrops(tool("iron")), Material.DIAMOND, 1);
        check(ore.getDrops(tool("wood")).isEmpty(), "tier");
        only(block.getDrops(silk, player), Material.DIAMOND_ORE, 1);
        var fortune = tool("fortune");
        boolean extra = false;
        for (int i = 0; i < 64; ++i) {
            var drops = ore.getDrops(fortune);
            check(drops.size() == 1, "fortune stack");
            var item = drops.iterator().next();
            check(item.getType() == Material.DIAMOND && item.getAmount() >= 1 && item.getAmount() <= 4,
                  "fortune quantity");
            extra |= item.getAmount() > 1;
            item.setAmount(55);
        }
        check(extra, "no fortune bonus");
        only(ore.getDrops(diamond), Material.DIAMOND, 1);
        check(silk.getEnchantmentLevel(Enchantment.SILK_TOUCH) == 1 && fortune.getAmount() == 1, "tool edited");

        before.setBlockData(Bukkit.createBlockData("minecraft:oak_slab[type=double]"));
        only(before.getDrops(), Material.OAK_SLAB, 2);
        before.setType(Material.OAK_LEAVES);
        only(before.getDrops(shears), Material.OAK_LEAVES, 1);
        only(before.getDrops(silk), Material.OAK_LEAVES, 1);
        before.setType(Material.GLASS);
        check(before.getDrops(diamond).isEmpty(), "unsilked glass");
        only(before.getDrops(silk), Material.GLASS, 1);
        before.setType(Material.WALL_TORCH);
        only(before.getDrops(), Material.TORCH, 1);
        before.setType(Material.BEDROCK);
        check(before.getDrops().isEmpty(), "empty table");
        before.setBlockData(Bukkit.createBlockData("minecraft:snow[layers=3]"));
        check(before.getDrops(tool("shovel")).isEmpty(), "snow requires a breaker");
        only(before.getDrops(tool("shovel"), player), Material.SNOWBALL, 3);
        only(before.getDrops(tool("silkshovel"), player), Material.SNOW, 3);
        before.setType(Material.CHORUS_FLOWER);
        check(before.getDrops().isEmpty(), "flower requires a breaker");
        only(before.getDrops(null, player), Material.CHORUS_FLOWER, 1);
        before.setBlockData(Bukkit.createBlockData("minecraft:tall_grass[half=lower]"));
        check(before.getDrops(shears).isEmpty(), "orphan tall grass");
        var above = block.getRelative(0, 1, 0);
        above.setBlockData(Bukkit.createBlockData("minecraft:tall_grass[half=upper]"), false);
        only(before.getDrops(shears), Material.SHORT_GRASS, 2);
        above.setType(Material.AIR, false);
        check(before.getDrops(shears).isEmpty(), "stale neighbor");
        check(block.getType() == Material.DIAMOND_ORE, "mutated snapshot leaked");
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            assertions = 0;
            Player player = (Player) sender;
            Block block = player.getWorld().getBlockAt(15, -59, 5);
            if (args[0].equals("inspect")) inspect(player, block);
            else throw new IllegalArgumentException(args[0]);
            sender.sendMessage("NB " + args[0] + " ok checks=" + assertions + " state=" + block.getType());
        } catch (Throwable failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + assertions + " " + failure);
        }
        return true;
    }
}
