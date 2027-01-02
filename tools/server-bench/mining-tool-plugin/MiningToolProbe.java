package probe;

import com.destroystokyo.paper.event.player.PlayerPickupExperienceEvent;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExpEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemBreakEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** A Paper plugin equips the miner. Only real digging packets may break the block. */
@SuppressWarnings({"removal", "deprecation"})
public final class MiningToolProbe extends JavaPlugin implements Listener {
    private static final String RUNNER = "MinerRunner";
    private static final NamespacedKey KEY = new NamespacedKey("miningcheck", "marker");
    private String mode = "none", errors = "-", order = "", block = "-";
    private int clicks, breaks, wear, broken, amount, requested;
    private Material material;
    private int originalXp, xpEvents, awarded, locked;
    private boolean release;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private void check(boolean ok, String message) {
        if (!ok && errors.equals("-")) errors = message;
    }

    private static String mark(ItemStack item) {
        return item == null || !item.hasItemMeta() ? "-" :
                item.getItemMeta().getPersistentDataContainer().getOrDefault(KEY, PersistentDataType.STRING, "-");
    }

    private static int damage(ItemStack item) {
        if (item == null || item.isEmpty()) return -1;
        return item.getItemMeta() instanceof Damageable meta ? meta.getDamage() : 0;
    }

    private void swap(Player p) {
        var inv = p.getInventory();
        // An identical new value must not inherit the pending wear.
        inv.setItemInMainHand(inv.getItemInMainHand().clone());
        p.updateInventory();
    }

    @EventHandler public void click(PlayerInteractEvent e) {
        if (!RUNNER.equals(e.getPlayer().getName()) || e.getAction() != Action.LEFT_CLICK_BLOCK) return;
        clicks++;
        order += "I";
        if (mode.equals("deny")) e.setCancelled(true);
        if (mode.equals("clickswap")) swap(e.getPlayer());
    }

    @EventHandler public void held(PlayerItemHeldEvent event) {
        if (RUNNER.equals(event.getPlayer().getName()) && mode.startsWith("rapid")) order += "H";
    }

    @EventHandler public void swapped(PlayerSwapHandItemsEvent event) {
        if (RUNNER.equals(event.getPlayer().getName()) && mode.startsWith("rapid")) order += "S";
    }

    @EventHandler public void mine(BlockBreakEvent e) {
        if (!RUNNER.equals(e.getPlayer().getName())) return;
        breaks++;
        order += "M";
        block = e.getBlock().getType().name();
        originalXp = e.getExpToDrop();
        if (mode.startsWith("xp")) {
            e.setExpToDrop(mode.equals("xpzero") ? 0 : mode.equals("xpnegative") ? -2 : 17);
            if (mode.equals("xpsuppress")) e.setDropItems(false);
            if (mode.equals("xpcancel")) e.setCancelled(true);
        }
        if (mode.equals("cancel") || mode.equals("rapid-veto")) e.setCancelled(true);
        if (mode.equals("suppress")) e.setDropItems(false);
        if (mode.equals("swap")) swap(e.getPlayer());
        if (mode.equals("slot")) {
            e.getPlayer().getInventory().setHeldItemSlot(1);
            e.getPlayer().updateInventory();
        }
    }

    @EventHandler public void experience(BlockExpEvent event) {
        if (event instanceof BlockBreakEvent e && e.getPlayer() != null &&
                RUNNER.equals(e.getPlayer().getName())) ++xpEvents;
    }

    @EventHandler public void collect(PlayerPickupExperienceEvent event) {
        var orb = event.getExperienceOrb();
        if (orb.getSpawnReason() != ExperienceOrb.SpawnReason.BLOCK_BREAK) return;
        if (!RUNNER.equals(event.getPlayer().getName())) {
            event.setCancelled(true);
            return;
        }
        check(Bukkit.isPrimaryThread() && orb.getSourceEntityId() == null &&
                event.getPlayer().getUniqueId().equals(orb.getTriggerEntityId()) &&
                orb.getExperience() > 0, "xp-owner");
        if (!release) {
            ++locked;
            event.setCancelled(true);
        } else awarded += orb.getExperience();
    }

    @EventHandler public void damage(PlayerItemDamageEvent e) {
        if (!RUNNER.equals(e.getPlayer().getName())) return;
        wear++;
        order += "W";
        amount += e.getDamage();
        requested += e.getOriginalDamage();
        check(e.getItem().getType() == material && "dig".equals(mark(e.getItem())), "wear");
        if (mode.equals("wearcancel")) e.setCancelled(true);
        if (mode.equals("wearswap")) swap(e.getPlayer());
        if (mode.equals("wearslot")) e.getPlayer().getInventory().setHeldItemSlot(1);
        if (mode.equals("wearrefresh")) e.getPlayer().updateInventory();
        if (mode.equals("double")) e.setDamage(2);
        if (mode.equals("zero")) e.setDamage(0);
    }

    @EventHandler public void broken(PlayerItemBreakEvent e) {
        if (!RUNNER.equals(e.getPlayer().getName())) return;
        broken++;
        order += "B";
        check(e.getBrokenItem().getType() == material && "dig".equals(mark(e.getBrokenItem())), "broken");
        var stack = e.getPlayer().getInventory().getItemInMainHand();
        check(stack == null || stack.isEmpty(), "break-before-commit");
    }

    private void setup(Player player, String[] args) {
        mode = args[0];
        material = Material.valueOf(args[1]);
        int initial = Integer.parseInt(args[2]);
        var stack = new ItemStack(material, 1);
        var meta = stack.getItemMeta();
        meta.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, "dig");
        if (initial > 0) ((Damageable) meta).setDamage(initial);
        if (mode.equals("unbreakable")) meta.setUnbreakable(true);
        if (mode.equals("unbreaking")) meta.addEnchant(Enchantment.UNBREAKING, 1, true);
        if (mode.equals("silk") || mode.equals("rapid-silk")) meta.addEnchant(Enchantment.SILK_TOUCH, 1, true);
        check(stack.setItemMeta(meta) && "dig".equals(mark(stack)), "metadata");
        var inv = player.getInventory();
        inv.clear();
        inv.setHeldItemSlot(0);
        inv.setItem(0, stack);
        inv.setItem(1, stack.clone());
        inv.setItemInOffHand(new ItemStack(Material.CARROT, 7));
        player.updateInventory();
        clicks = breaks = wear = broken = amount = requested = 0;
        xpEvents = originalXp = locked = awarded = 0;
        release = false;
        order = "";
        block = "-";
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            var player = Bukkit.getPlayerExact(RUNNER);
            if (args.length > 0 && args[0].equals("release")) release = true;
            else if (args.length > 0 && !args[0].equals("read")) setup(player, args);
            var inv = player.getInventory();
            var first = inv.getItem(0);
            var second = inv.getItem(1);
            sender.sendMessage("MT mode=" + mode + " clicks=" + clicks + " breaks=" + breaks +
                    " wear=" + wear + " broken=" + broken + " block=" + block + " requested=" + requested +
                    " amount=" + amount + " order=" + (order.isEmpty() ? "-" : order) +
                    " slot=" + inv.getHeldItemSlot() + " damage=" + damage(first) + " spare=" + damage(second) +
                    " offdamage=" + damage(inv.getItemInOffHand()) + " offmark=" + mark(inv.getItemInOffHand()) +
                    " xp=" + originalXp + " xpEvents=" + xpEvents + " locked=" + locked +
                    " paid=" + awarded + " total=" + player.getTotalExperience() +
                    " mark=" + mark(first) + " errors=" + errors + " end");
        } catch (RuntimeException | LinkageError failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
