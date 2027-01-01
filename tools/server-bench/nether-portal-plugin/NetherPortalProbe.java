package probe;

import java.util.HashSet;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemBreakEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Only equips the player and edits event proposals. The client must actually use the tool. */
@SuppressWarnings({"removal", "deprecation"})
public final class NetherPortalProbe extends JavaPlugin implements Listener {
    private static final String RUNNER = "PortalRunner";
    private static final NamespacedKey KEY = new NamespacedKey("portalcheck", "marker");
    private String mode = "none", errors = "-", order = "", why = "-", target = "-", face = "-";
    private int clicks, ignitions, creates, wear, broken, interior, frame;
    private EquipmentSlot hand;
    private Material material;
    private Block expected;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private void check(boolean ok, String message) {
        if (!ok && errors.equals("-")) errors = message;
    }

    private static String xyz(Block b) { return b.getX() + "," + b.getY() + "," + b.getZ(); }

    private static String mark(ItemStack item) {
        return item == null || !item.hasItemMeta() ? "-" :
                item.getItemMeta().getPersistentDataContainer().getOrDefault(KEY, PersistentDataType.STRING, "-");
    }

    private static int amount(ItemStack item) { return item == null || item.isEmpty() ? 0 : item.getAmount(); }

    private void swap(Player player) {
        var inv = player.getInventory();
        var main = inv.getItemInMainHand();
        var other = inv.getItemInOffHand();
        inv.setItemInMainHand(other);
        inv.setItemInOffHand(main);
        player.updateInventory();
    }

    @EventHandler public void click(PlayerInteractEvent event) {
        if (!RUNNER.equals(event.getPlayer().getName()) || event.getAction() != Action.RIGHT_CLICK_BLOCK ||
                event.getClickedBlock() == null || event.getClickedBlock().getType() != Material.OBSIDIAN) return;
        ++clicks;
        order += "I";
        face = event.getBlockFace().name();
        expected = event.getClickedBlock().getRelative(event.getBlockFace());
        check(Bukkit.isPrimaryThread() && event.getHand() == hand && event.getMaterial() == material &&
                "paid".equals(mark(event.getItem())), "interact");
        if (mode.equals("deny")) event.setCancelled(true);
    }

    @EventHandler public void ignite(BlockIgniteEvent event) {
        Player player = event.getPlayer();
        if (player == null || !player.getName().equals(RUNNER)) return;
        ++ignitions;
        order += "F";
        target = xyz(event.getBlock());
        why = event.getCause().name();
        check(expected != null && target.equals(xyz(expected)) && event.getBlock().getWorld() == player.getWorld() &&
                event.getIgnitingEntity() == player && event.getIgnitingBlock() == null &&
                why.equals(material == Material.FLINT_AND_STEEL ? "FLINT_AND_STEEL" : "FIREBALL"), "ignite");
        if (mode.equals("ignitecancel")) event.setCancelled(true);
        if (mode.equals("swap")) swap(player);
    }

    @EventHandler public void portal(PortalCreateEvent event) {
        if (event.getReason() != PortalCreateEvent.CreateReason.FIRE) return;
        ++creates;
        order += "P";
        var player = Bukkit.getPlayerExact(RUNNER);
        check(event.getEntity() == player && player != null && event.getWorld() == player.getWorld(), "actor");
        Set<Long> unique = new HashSet<>();
        Block side = null;
        boolean found = false;
        for (var state : event.getBlocks()) {
            Block block = state.getBlock();
            check(state.getWorld() == event.getWorld() && unique.add(block.getBlockKey()), "duplicate");
            if (state.getType() == Material.NETHER_PORTAL) {
                ++interior;
                found |= target.equals(xyz(block));
                check(block.isEmpty() || block.getType() == Material.FIRE ||
                        block.getType() == Material.SOUL_FIRE, "early");
            } else {
                ++frame;
                check(block.getType() == Material.OBSIDIAN && state.getType() == Material.OBSIDIAN, "border");
                side = block;
            }
        }
        check(found && side != null, "missing");
        if (mode.equals("portalcancel")) event.setCancelled(true);
        if (mode.equals("replace") && side != null) side.setType(Material.STONE, false);
        if (mode.equals("truncate")) event.getBlocks().clear();
    }

    @EventHandler public void damage(PlayerItemDamageEvent event) {
        if (!RUNNER.equals(event.getPlayer().getName()) || event.getItem().getType() != Material.FLINT_AND_STEEL) return;
        ++wear;
        order += "W";
        check(event.getDamage() == 1 && "paid".equals(mark(event.getItem())), "damage");
        if (mode.equals("wearcancel")) event.setCancelled(true);
        if (mode.equals("wearswap")) swap(event.getPlayer());
        if (mode.equals("double")) event.setDamage(2);
    }

    @EventHandler public void broken(PlayerItemBreakEvent event) {
        if (!RUNNER.equals(event.getPlayer().getName())) return;
        ++broken;
        order += "B";
        check(event.getBrokenItem().getType() == Material.FLINT_AND_STEEL &&
                "paid".equals(mark(event.getBrokenItem())), "break");
    }

    private void setup(Player player, String[] args) {
        mode = args[0];
        hand = args[1].equals("off") ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND;
        material = args[2].equals("tool") ? Material.FLINT_AND_STEEL : Material.FIRE_CHARGE;
        var stack = new ItemStack(material, Integer.parseInt(args[3]));
        var meta = stack.getItemMeta();
        meta.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, "paid");
        if (material == Material.FLINT_AND_STEEL) {
            ((Damageable) meta).setDamage(Integer.parseInt(args[4]));
            if (mode.equals("unbreakable")) meta.setUnbreakable(true);
        }
        check(stack.setItemMeta(meta) && "paid".equals(mark(stack)), "metadata");
        var other = new ItemStack(Material.CARROT, 7);
        var inv = player.getInventory();
        inv.setHeldItemSlot(0);
        inv.setItemInMainHand(hand == EquipmentSlot.HAND ? stack : other);
        inv.setItemInOffHand(hand == EquipmentSlot.HAND ? other : stack);
        player.updateInventory();
        clicks = ignitions = creates = wear = broken = interior = frame = 0;
        order = "";
        target = face = why = "-";
        expected = null;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            var player = Bukkit.getPlayerExact(RUNNER);
            if (args.length > 0 && !args[0].equals("read")) setup(player, args);
            var inv = player.getInventory();
            var main = inv.getItemInMainHand();
            var off = inv.getItemInOffHand();
            var selected = hand == EquipmentSlot.HAND ? main : off;
            int damage = selected != null && selected.getType() == Material.FLINT_AND_STEEL ?
                    ((Damageable) selected.getItemMeta()).getDamage() : -1;
            sender.sendMessage("NP mode=" + mode + " clicks=" + clicks + " ignitions=" + ignitions +
                    " creates=" + creates + " damage=" + damage + " wear=" + wear + " broken=" + broken +
                    " frame=" + frame + " interior=" + interior + " hand=" + hand + " why=" + why +
                    " target=" + target + " face=" + face + " order=" + (order.isEmpty() ? "-" : order) +
                    " main=" + amount(main) + " off=" + amount(off) + " mark=" + mark(selected) +
                    " errors=" + errors + " end");
        } catch (RuntimeException | LinkageError failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
