package probe;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.EntityBlockFormEvent;
import org.bukkit.event.entity.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

@SuppressWarnings({"deprecation","removal"})
public final class WitherRoseProbe extends JavaPlugin implements Listener {
    private String mode="-", errors="-", order="-";
    private int hits, killed, grown, formed, drops, opened;
    private LivingEntity victim;
    private Wither boss;
    private WitherSkull shot;
    private Item item;
    private Block site;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this,this); }

    private void require(boolean ok,String tag) {
        if (!ok && !errors.contains("_"+tag)) errors+="_"+tag;
    }

    @EventHandler public void spawn(CreatureSpawnEvent e) {
        if (e.getEntity() instanceof Cow cow) victim=cow;
        if (e.getEntity() instanceof Wither live) boss=live;
    }

    @EventHandler public void acquire(EntityTargetLivingEntityEvent e) {
        if (e.getEntity()==boss && e.getTarget()!=victim) e.setCancelled(true);
    }

    @EventHandler public void launch(ProjectileLaunchEvent e) {
        if (e.getEntity() instanceof WitherSkull s) {
            if (shot!=null || victim==null) e.setCancelled(true);
            else {
                require(s.getShooter()==boss,"shooter");
                shot=s;
                // The regular combat suite tests the vanilla flight curve. Here
                // limit travel time so random grazing cannot evade the fatal hit.
                var toward=victim.getLocation().add(0,victim.getHeight()*.45,0).toVector()
                        .subtract(s.getLocation().toVector());
                s.setVelocity(toward.normalize().multiply(3.5));
            }
        }
    }

    @EventHandler public void damage(EntityDamageByEntityEvent e) {
        if (e.getDamager()!=shot || e.getEntity()!=victim) return;
        require(e.getDamageSource().getCausingEntity()==boss,"causing");
        if (mode.equals("blast") && e.getCause()==EntityDamageEvent.DamageCause.PROJECTILE) {
            e.setCancelled(true);
            return;
        }
        require(e.getCause()==(mode.equals("blast") ? EntityDamageEvent.DamageCause.ENTITY_EXPLOSION
                : EntityDamageEvent.DamageCause.PROJECTILE),"hit");
        ++hits;
        e.setDamage(100.);
        site=victim.getLocation().getBlock();
        site.getRelative(BlockFace.DOWN).setType(switch(mode) {
            case "stone" -> Material.STONE;
            case "sand" -> Material.SOUL_SAND;
            case "soil" -> Material.SOUL_SOIL;
            case "nether" -> Material.NETHERRACK;
            default -> Material.DIRT;
        },false);
        if (mode.equals("occupied")) site.setType(Material.SHORT_GRASS,false);
    }

    @EventHandler public void prime(ExplosionPrimeEvent e) {
        if (e.getEntity()==shot && !mode.equals("blast")) e.setCancelled(true);
    }

    @EventHandler public void blast(EntityExplodeEvent e) {
        if (e.getEntity()==shot) e.setCancelled(true);
    }

    @EventHandler public void death(EntityDeathEvent e) {
        if (e.getEntity()==victim) {
            ++killed;
            order+="D";
            require(e.getDamageSource().getCausingEntity()==boss,"killer");
            require(e.getDrops().stream().noneMatch(s->s.getType()==Material.WITHER_ROSE),"before");
            if (mode.equals("noloot")) require(e.getDrops().isEmpty(),"noloot");
            e.getDrops().clear();
            if (mode.endsWith("revive")) {
                e.setCancelled(true);
                e.setReviveHealth(10.);
            }
        }
    }

    @EventHandler public void general(BlockFormEvent e) {
        if (e instanceof EntityBlockFormEvent specific && specific.getEntity()==victim) ++grown;
    }

    @EventHandler public void form(EntityBlockFormEvent e) {
        ++formed;
        order+="F";
        require(e.getEntity()==victim && e.getBlock().getLocation().equals(site.getLocation()) &&
                e.getBlock().getType().isAir() && e.getNewState().getType()==Material.WITHER_ROSE &&
                e.getNewState().getLocation().equals(site.getLocation()),"proposed");
        switch (mode) {
            case "edit" -> e.getNewState().setType(Material.POPPY);
            case "cancel","veto","replace" -> e.setCancelled(true);
            case "interfere" -> site.setType(Material.GOLD_BLOCK,false);
            case "support" -> site.getRelative(BlockFace.DOWN).setType(Material.STONE,false);
            case "commit" -> {
                require(e.getNewState().update(true,false),"update");
                e.setCancelled(true);
            }
        }
    }

    @EventHandler public void drop(EntityDropItemEvent e) {
        ++drops;
        order+="I";
        item=e.getItemDrop();
        require(e.getEntity()==victim && item.getWorld()==site.getWorld() &&
                item.getLocation().getBlock().getLocation().equals(site.getLocation()) &&
                item.getItemStack().getType()==Material.WITHER_ROSE && item.getItemStack().getAmount()==1,
                "drop");
        require(item.getWorld().getEntity(item.getUniqueId())==null,"published");
        if (mode.equals("veto")) e.setCancelled(true);
        if (mode.equals("replace")) item.setItemStack(new ItemStack(Material.DIAMOND,2));
    }

    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        try {
            if (!args[0].equals("state")) {
                if (site!=null) {
                    site.setType(Material.AIR,false);
                    site.getRelative(BlockFace.DOWN).setType(Material.DIRT,false);
                }
                if (item!=null && item.isValid()) item.remove();
                mode=args[0];
                victim=mode.startsWith("player") ? Bukkit.getPlayerExact("WitherBuilder") : null;
                site=null;
                boss=null;
                shot=null;
                item=null;
                hits=killed=formed=drops=grown=0;
                order="-";
                if (victim!=null) victim.setHealth(20.);
                ++opened;
            }
            var stack=item!=null && item.isValid()?item.getItemStack():null;
            var published=stack!=null && item.getWorld().getEntity(item.getUniqueId())==item;
            int roses=0;
            if (site!=null) for (Item loose:site.getWorld().getEntitiesByClass(Item.class)) {
                if (loose.getItemStack().getType()==Material.WITHER_ROSE) roses+=loose.getItemStack().getAmount();
            }
            sender.sendMessage("WR mode="+mode+" round="+opened+" tick="+Bukkit.getCurrentTick()+
                    " boss="+(boss!=null && boss.isValid())+" fired="+(shot!=null)+" hits="+hits+
                    " deaths="+killed+" forms="+formed+" general="+grown+" drops="+drops+" order="+order+
                    " dead="+(victim!=null && victim.isDead())+" tile="+(site==null?"-":site.getType())+
                    " floor="+(site==null?"-":site.getRelative(BlockFace.DOWN).getType())+
                    " item="+(stack==null?"-":stack.getType())+" count="+(stack==null?0:stack.getAmount())+
                    " public="+published+" roses="+roses+" errors="+errors+" end");
            return true;
        } catch (RuntimeException | LinkageError problem) {
            problem.printStackTrace();
            sender.sendMessage("WR errors=command end");
            return true;
        }
    }
}
