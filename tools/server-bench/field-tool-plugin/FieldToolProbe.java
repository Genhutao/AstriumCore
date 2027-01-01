package probe;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Ageable;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerHarvestBlockEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemBreakEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Only a network UseItemOn packet may perform the action under test. */
@SuppressWarnings({"removal", "deprecation"})
public final class FieldToolProbe extends JavaPlugin implements Listener {
    private static final String RUNNER = "FieldRunner";
    private static final NamespacedKey KEY = new NamespacedKey("fieldcheck", "marker");
    private String mode = "none", errors = "-", order = "", before = "-", after = "-", cause = "-";
    private EquipmentSlot hand;
    private Material item;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private void check(boolean ok, String message) {
        if (!ok && errors.equals("-")) errors = message;
    }

    private static boolean runner(Player p) { return p != null && RUNNER.equals(p.getName()); }
    private static boolean empty(ItemStack item) { return item == null || item.isEmpty(); }
    private static int count(ItemStack item) { return empty(item) ? 0 : item.getAmount(); }

    private static String mark(ItemStack item) {
        return empty(item) || !item.hasItemMeta() ? "-" :
                item.getItemMeta().getPersistentDataContainer().getOrDefault(KEY, PersistentDataType.STRING, "-");
    }

    private static int damage(ItemStack item) {
        return !empty(item) && item.getItemMeta() instanceof Damageable meta ? meta.getDamage() : -1;
    }

    private void swap(Player p) {
        var inv = p.getInventory();
        var first = inv.getItemInMainHand();
        var second = inv.getItemInOffHand();
        inv.setItemInMainHand(second);
        inv.setItemInOffHand(first);
        p.updateInventory();
    }

    @EventHandler public void click(PlayerInteractEvent e) {
        if (!runner(e.getPlayer()) || e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        order += "I";
        check(e.getHand() == hand && e.getClickedBlock() != null, "interact-target");
        check(item.isAir() ? empty(e.getItem()) : e.getItem() != null && e.getItem().getType() == item, "interact-item");
        if (mode.equals("deny")) e.setCancelled(true);
        if (mode.equals("clickswap")) swap(e.getPlayer());
    }

    @EventHandler public void place(BlockPlaceEvent e) {
        if (!runner(e.getPlayer())) return;
        order += "P";
        var block = e.getBlockPlaced();
        before = e.getBlockReplacedState().getType().name();
        after = block.getType().name();
        check(e.getHand() == hand && e.getItemInHand().getType() == item && e.canBuild(), "place");
        check(e.getBlockReplacedState().getWorld() == e.getPlayer().getWorld() &&
                block.getWorld() == e.getPlayer().getWorld(), "world");
        if (mode.equals("cancel")) e.setCancelled(true);
        if (mode.equals("nobuild")) e.setBuild(false);
        if (mode.equals("stale")) block.getRelative(BlockFace.UP).setType(Material.STONE, false);
        if (mode.equals("placeswap")) swap(e.getPlayer());
    }

    @EventHandler public void ignite(BlockIgniteEvent e) {
        if (!runner(e.getPlayer())) return;
        order += "F";
        cause = e.getCause().name();
        check(e.getIgnitingEntity() == e.getPlayer(), "ignite");
        if (mode.equals("ignitecancel")) e.setCancelled(true);
        if (mode.equals("igniteswap")) swap(e.getPlayer());
    }

    @EventHandler public void fertilize(BlockFertilizeEvent e) {
        if (!runner(e.getPlayer())) return;
        order += "G";
        check(e.getBlocks().size() == 1, "proposal");
        var state = e.getBlocks().getFirst();
        check(state.getLocation().equals(e.getBlock().getLocation()) && state.isPlaced() &&
                e.getBlock().getType() == state.getType(), "proposal-position");
        if (mode.equals("cancel")) e.setCancelled(true);
        if (mode.equals("clear")) e.getBlocks().clear();
        if (mode.equals("replace")) state.setType(Material.EMERALD_BLOCK);
        if (mode.equals("ripen")) {
            Ageable age = (Ageable) state.getBlockData();
            age.setAge(age.getMaximumAge());
            state.setBlockData(age);
        }
        if (mode.equals("stale")) e.getBlock().getRelative(BlockFace.DOWN).setBlockData(
                Bukkit.createBlockData("minecraft:farmland[moisture=7]"), false);
    }

    @EventHandler public void harvest(PlayerHarvestBlockEvent e) {
        if (!runner(e.getPlayer())) return;
        order += "H";
        var drops = e.getItemsHarvested();
        check(e.getHand() == hand && drops.size() == 1 && !drops.getFirst().isEmpty(), "harvest");
        if (mode.equals("cancel")) e.setCancelled(true);
        if (mode.equals("invalid")) drops.add(new ItemStack(Material.APPLE, 65));
        if (mode.equals("rewrite")) {
            drops.clear();
            drops.add(new ItemStack(Material.APPLE, 2));
            drops.add(new ItemStack(Material.GOLD_NUGGET, 3));
        }
    }

    @EventHandler public void damage(PlayerItemDamageEvent e) {
        if (!runner(e.getPlayer())) return;
        order += "W";
        check(e.getDamage() == 1 && e.getOriginalDamage() == 1 && e.getItem().getType() == item &&
                "field".equals(mark(e.getItem())), "wear");
        if (mode.equals("wearcancel")) e.setCancelled(true);
        if (mode.equals("wearswap")) swap(e.getPlayer());
        if (mode.equals("clone")) {
            var inv = e.getPlayer().getInventory();
            if (hand == EquipmentSlot.HAND) inv.setItemInMainHand(inv.getItemInMainHand().clone());
            else inv.setItemInOffHand(inv.getItemInOffHand().clone());
        }
        if (mode.equals("double")) e.setDamage(2);
    }

    @EventHandler public void broken(PlayerItemBreakEvent e) {
        if (!runner(e.getPlayer())) return;
        order += "B";
        check(e.getBrokenItem().getType() == item && "field".equals(mark(e.getBrokenItem())), "break");
        var inv = e.getPlayer().getInventory();
        check(empty(hand == EquipmentSlot.HAND ? inv.getItemInMainHand() : inv.getItemInOffHand()), "premature-break");
    }

    private void setup(Player player, String[] args) {
        errors = before = after = cause = "-";
        order = "";
        mode = args[0];
        hand = args[1].equals("off") ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND;
        item = Material.valueOf(args[2]);
        var stack = item.isAir() ? null : new ItemStack(item, Integer.parseInt(args[3]));
        int initial = Integer.parseInt(args[4]);
        if (stack != null && initial >= 0) {
            var meta = stack.getItemMeta();
            meta.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, "field");
            if (initial > 0) ((Damageable) meta).setDamage(initial);
            if (mode.equals("unbreakable")) meta.setUnbreakable(true);
            check(stack.setItemMeta(meta) && "field".equals(mark(stack)), "metadata");
        }
        var inv = player.getInventory();
        inv.clear();
        inv.setHeldItemSlot(0);
        var other = new ItemStack(Material.CARROT, 7);
        inv.setItemInMainHand(hand == EquipmentSlot.HAND ? stack : other);
        inv.setItemInOffHand(hand == EquipmentSlot.HAND ? other : stack);
        player.updateInventory();
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            var player = Bukkit.getPlayerExact(RUNNER);
            if (args.length > 0 && !args[0].equals("read")) setup(player, args);
            var inv = player.getInventory();
            var main = inv.getItemInMainHand();
            var off = inv.getItemInOffHand();
            var active = hand == EquipmentSlot.HAND ? main : off;
            sender.sendMessage("FT mode=" + mode + " order=" + (order.isEmpty() ? "-" : order) +
                    " before=" + before + " after=" + after + " cause=" + cause +
                    " main=" + count(main) + " off=" + count(off) +
                    " damage=" + damage(active) + " mark=" + mark(active) + " errors=" + errors + " end");
        } catch (RuntimeException | LinkageError failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
