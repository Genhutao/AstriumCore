package probe;

import io.papermc.paper.event.player.PlayerChangeBeaconEffectEvent;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Beacon;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.view.BeaconView;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffectType;

@SuppressWarnings({"deprecation","removal"})
public final class BeaconMenuProbe extends JavaPlugin implements Listener {
    private String target, mode = "normal", errors = "-", last = "-";
    private Block block;
    private NamespacedKey marker;
    private int opens, closes, clicks, selections;

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this,this);
        marker = new NamespacedKey(this,"test");
    }
    private void check(boolean ok,String what) {
        if (!ok && errors.equals("-")) errors=what;
    }
    private static String key(PotionEffectType type) {
        return type == null ? "-" : type.getKey().getKey();
    }
    private boolean ours(Player player) {
        return player.getName().equals(target);
    }
    private static String item(ItemStack stack) {
        return stack == null || stack.getType().isAir() ? "-" : stack.getType().name()+":"+stack.getAmount();
    }
    private boolean marked(ItemStack stack) {
        return stack != null && stack.hasItemMeta() && "ticket".equals(
            stack.getItemMeta().getPersistentDataContainer().get(marker,PersistentDataType.STRING));
    }
    private ItemStack token(String name,int count,boolean named) {
        var stack=new ItemStack(Material.valueOf(name),count);
        if (named) {
            var meta=stack.getItemMeta();
            meta.getPersistentDataContainer().set(marker,PersistentDataType.STRING,"ticket");
            stack.setItemMeta(meta);
        }
        return stack;
    }

    @EventHandler public void open(InventoryOpenEvent event) {
        if (event.getView().getType()!=InventoryType.BEACON || !event.getPlayer().getName().equals(target)) return;
        opens++;
        check(Bukkit.isPrimaryThread() && event.getView() instanceof BeaconView,"open");
        if (event.getView() instanceof BeaconView menu) {
            var top=menu.getTopInventory();
            check(top.getSize()==1 && top.getMaxStackSize()==1 && top.getItem()==null &&
                top.getLocation().getBlock().equals(block) && menu.getTier()>=0,"inventory");
        }
        if (mode.equals("denyopen")) event.setCancelled(true);
    }
    @EventHandler public void close(InventoryCloseEvent event) {
        if (event.getView().getType()==InventoryType.BEACON && event.getPlayer().getName().equals(target))
            closes++;
    }
    @EventHandler public void click(InventoryClickEvent event) {
        if (event.getView().getType()!=InventoryType.BEACON || !event.getWhoClicked().getName().equals(target)) return;
        clicks++;
        check(Bukkit.isPrimaryThread() && event.getView() instanceof BeaconView,"click");
        if (mode.equals("denyclick")) event.setCancelled(true);
    }
    @EventHandler public void change(PlayerChangeBeaconEffectEvent event) {
        Player player=event.getPlayer();
        if (!ours(player)) return;
        selections++;
        last=key(event.getPrimary())+","+key(event.getSecondary());
        check(Bukkit.isPrimaryThread() && event.getBeacon().equals(block) && event.willConsumeItem(),"event");
        var menu=(BeaconView) player.getOpenInventory();
        check(menu.getTier()>0 && menu.getTopInventory().getItem()!=null,"payment");
        switch (mode) {
            case "cancel" -> event.setCancelled(true);
            case "free" -> {
                event.setConsumeItem(false);
                event.setPrimary(PotionEffectType.HASTE);
                event.setSecondary(PotionEffectType.REGENERATION);
            }
            case "swap" -> menu.getTopInventory().setItem(new ItemStack(Material.EMERALD));
            case "close" -> player.closeInventory();
            case "replace" -> { block.setType(Material.AIR,false); block.setType(Material.BEACON,false); }
            case "rewrite" -> {
                var tile=(Beacon) block.getState();
                tile.setEffectRange(7);
                check(tile.update(),"rewrite");
            }
            case "breakbase" -> block.getRelative(1,-1,1).setType(Material.AIR,false);
        }
    }

    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        String operation=args.length==0 ? "state" : args[0];
        if (operation.equals("setup")) {
            target=args[1];
            block=Bukkit.getPlayerExact(target).getWorld().getBlockAt(
                Integer.parseInt(args[2]),Integer.parseInt(args[3]),Integer.parseInt(args[4]));
        }
        Player player=Bukkit.getPlayerExact(target);
        var inventory=player.getInventory();
        switch (operation) {
            case "mode" -> mode=args[1];
            case "save" -> player.saveData();
            case "reset" -> { inventory.clear(); player.updateInventory(); }
            case "key" -> {
                var item=new ItemStack(Material.PAPER);
                var meta=item.getItemMeta();
                meta.setDisplayName("key");
                item.setItemMeta(meta);
                inventory.setItemInMainHand(item);
                player.updateInventory();
            }
            case "arm" -> {
                inventory.clear();
                inventory.setHeldItemSlot(0);
                inventory.setItem(0,token(args[1],Integer.parseInt(args[2]),args.length>3));
                player.updateInventory();
            }
            case "fill" -> {
                for (int i=0;i<36;i++) inventory.setItem(i,new ItemStack(Material.STONE,64));
                player.updateInventory();
            }
            case "power" -> {
                var menu=(BeaconView) player.getOpenInventory();
                menu.setPrimaryEffect(PotionEffectType.STRENGTH);
                menu.setSecondaryEffect(PotionEffectType.STRENGTH);
            }
            case "lock","unlock" -> {
                var tile=(Beacon) block.getState();
                tile.setLock(operation.equals("lock") ? "key" : null);
                check(tile.update(),"lock");
            }
            case "close" -> player.closeInventory();
        }
        int gems=0, named=0, dropped=0;
        for (var entity : block.getWorld().getNearbyEntities(block.getLocation(),8,8,8)) {
            if (entity instanceof org.bukkit.entity.Item drop && marked(drop.getItemStack()))
                dropped+=drop.getItemStack().getAmount();
        }
        for (var it : inventory.getContents()) if (it!=null && !it.getType().isAir()) {
            if (marked(it)) named+=it.getAmount();
            if (it.getType()==Material.DIAMOND || it.getType()==Material.EMERALD) gems+=it.getAmount();
        }
        var tile=block.getState() instanceof Beacon b ? b : null;
        var menu=player.getOpenInventory() instanceof BeaconView b ? b : null;
        var top=menu==null ? null : menu.getTopInventory().getItem();
        sender.sendMessage("BM mode="+mode+" tier="+(tile==null ? -1 : tile.getTier())+
            " p="+(tile==null || tile.getPrimaryEffect()==null ? "-" : key(tile.getPrimaryEffect().getType()))+
            " amp="+(tile==null || tile.getPrimaryEffect()==null ? -1 : tile.getPrimaryEffect().getAmplifier())+
            " s="+(tile==null || tile.getSecondaryEffect()==null ? "-" : key(tile.getSecondaryEffect().getType()))+
            " range="+(tile==null ? -1 : tile.getEffectRange())+
            " view="+(menu==null ? "-" : key(menu.getPrimaryEffect())+","+key(menu.getSecondaryEffect()))+
            " pay="+item(top)+" marked="+marked(top)+" gems="+gems+" named="+named+
            " dropped="+dropped+" hand="+item(inventory.getItemInMainHand())+" cursor="+(menu==null ? "-" : item(menu.getCursor()))+
            " opens="+opens+" clicks="+clicks+" closes="+closes+" selections="+selections+
            " last="+last+" errors="+errors+" end");
        return true;
    }
}
