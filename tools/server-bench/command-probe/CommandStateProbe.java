package probe;

import java.util.Locale;
import java.util.Map;

import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.McBlock;
import com.mcchajian.rt.inventory.ItemRegistryIds;

/**
 * Read-only in-host state probe for tools/server-bench/command_probe.py.
 *
 * <p>Runs inside the real host JVM (so {@code StoreView} / {@code NativeBridge} /
 * {@code PlayerInventory} / ops.json are the runtime's real state) and answers
 * {@code /cmdstate <kind> ...} queries with plain text that the protocol probe
 * asserts on. It never mutates world/player state.
 */
public final class CommandStateProbe extends JavaPlugin {

    @Override
    public boolean onCommand(final CommandSender sender, final Command command,
                             final String label, final String[] args) {
        try {
            if (args.length == 0) {
                reply(sender, "CMDSTATE usage: block <x> <y> <z> | effect <player> <effect> | "
                        + "xp <player> | hand <player> | op <player>");
                return true;
            }
            final String kind = args[0].toLowerCase(Locale.ROOT);
            switch (kind) {
                case "block":
                    return block(sender, args);
                case "effect":
                    return effect(sender, args);
                case "xp":
                    return xp(sender, args);
                case "hand":
                    return hand(sender, args);
                case "op":
                    return op(sender, args);
                default:
                    reply(sender, "CMDSTATE unknown kind " + args[0]);
                    return true;
            }
        } catch (Throwable t) {
            final String msg = "CMDSTATE ERROR " + t.getClass().getSimpleName() + ": " + t.getMessage();
            System.out.println("[cmdstate] " + msg);
            reply(sender, msg);
            return true;
        }
    }

    private void reply(final CommandSender sender, final String text) {
        System.out.println("[cmdstate] " + text);
        sender.sendMessage(text);
    }

    private World worldOf(final CommandSender sender) {
        if (sender instanceof Player) {
            return ((Player) sender).getWorld();
        }
        final Server server = getServer();
        return (server == null || server.getWorlds().isEmpty()) ? null : server.getWorlds().get(0);
    }

    private boolean block(final CommandSender sender, final String[] args) {
        if (args.length != 4) {
            reply(sender, "CMDSTATE usage: block <x> <y> <z>");
            return true;
        }
        final int x = Integer.parseInt(args[1]);
        final int y = Integer.parseInt(args[2]);
        final int z = Integer.parseInt(args[3]);
        final World world = worldOf(sender);
        if (world == null) {
            reply(sender, "STATE " + x + " " + y + " " + z + " = ERROR no-world");
            return true;
        }
        final Block block = world.getBlockAt(x, y, z);
        if (!(block instanceof McBlock)) {
            reply(sender, "STATE " + x + " " + y + " " + z + " = ERROR not-mcblock");
            return true;
        }
        final int state = ((McBlock) block).rawStateId();
        String canonical;
        try {
            canonical = NativeBridge.blockStateString(state);
        } catch (Throwable t) {
            canonical = null;
        }
        if (canonical == null || canonical.isEmpty()) {
            canonical = "stateid=" + state + ";type=" + block.getType();
        }
        reply(sender, "STATE " + x + " " + y + " " + z + " = " + canonical);
        return true;
    }

    private boolean effect(final CommandSender sender, final String[] args) {
        if (args.length != 3) {
            reply(sender, "CMDSTATE usage: effect <player> <effect>");
            return true;
        }
        final Player player = getServer().getPlayer(args[1]);
        if (player == null) {
            reply(sender, "EFFECT " + args[1] + " " + args[2] + " = ERROR player-not-found");
            return true;
        }
        PotionEffectType type = PotionEffectType.getByName(args[2].toLowerCase(Locale.ROOT));
        if (type == null) {
            reply(sender, "EFFECT " + args[1] + " " + args[2] + " = ERROR unknown-effect-type");
            return true;
        }
        final PotionEffect live = player.getPotionEffect(type);
        if (live == null) {
            reply(sender, "EFFECT " + args[1] + " " + args[2] + " = absent");
            return true;
        }
        reply(sender, "EFFECT " + args[1] + " " + args[2] + " = amp=" + live.getAmplifier()
                + " dur=" + live.getDuration() + " particles=" + live.hasParticles()
                + " icon=" + live.hasIcon());
        return true;
    }

    private boolean xp(final CommandSender sender, final String[] args) {
        if (args.length != 2) {
            reply(sender, "CMDSTATE usage: xp <player>");
            return true;
        }
        final Player player = getServer().getPlayer(args[1]);
        if (player == null) {
            reply(sender, "XP " + args[1] + " = ERROR player-not-found");
            return true;
        }
        final int needed = player.getExperiencePointsNeededForNextLevel();
        final int points = (int) Math.floor((double) player.getExp() * (double) needed);
        reply(sender, "XP " + args[1] + " = level=" + player.getLevel() + " points=" + points
                + " total=" + player.getTotalExperience() + " exp=" + player.getExp()
                + " needed=" + needed);
        return true;
    }

    private boolean hand(final CommandSender sender, final String[] args) {
        if (args.length != 2) {
            reply(sender, "CMDSTATE usage: hand <player>");
            return true;
        }
        final Player player = getServer().getPlayer(args[1]);
        if (player == null) {
            reply(sender, "HAND " + args[1] + " = ERROR player-not-found");
            return true;
        }
        final ItemStack item = player.getInventory().getItemInMainHand();
        if (item == null || item.isEmpty()) {
            reply(sender, "HAND " + args[1] + " = empty");
            return true;
        }
        final Material type = item.getType();
        String id;
        try {
            final int itemId = ItemRegistryIds.idOf(type);
            id = itemId > 0 ? ItemRegistryIds.nameOf(itemId).toLowerCase(Locale.ROOT)
                    : type.name().toLowerCase(Locale.ROOT);
        } catch (Throwable t) {
            id = type.name().toLowerCase(Locale.ROOT);
        }
        final StringBuilder ench = new StringBuilder();
        final Map<Enchantment, Integer> map = item.getEnchantments();
        for (final Map.Entry<Enchantment, Integer> e : map.entrySet()) {
            if (ench.length() > 0) {
                ench.append(',');
            }
            ench.append(e.getKey().getName()).append(':').append(e.getValue());
        }
        reply(sender, "HAND " + args[1] + " = item=" + id + " count=" + item.getAmount()
                + " enchants=" + (ench.length() == 0 ? "none" : ench));
        return true;
    }

    private boolean op(final CommandSender sender, final String[] args) {
        if (args.length != 2) {
            reply(sender, "CMDSTATE usage: op <player>");
            return true;
        }
        final Player online = getServer().getPlayer(args[1]);
        final OfflinePlayer target = (online != null) ? online : getServer().getOfflinePlayer(args[1]);
        reply(sender, "OP " + args[1] + " = " + target.isOp()
                + " online=" + (online != null));
        return true;
    }
}
