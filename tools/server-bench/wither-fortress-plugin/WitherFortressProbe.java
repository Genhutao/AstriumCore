package probe;

import java.util.EnumMap;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.WitherSkeleton;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffectType;

@SuppressWarnings({"deprecation","removal"})
public final class WitherFortressProbe extends JavaPlugin implements Listener {
    private final Map<EntityType,Integer> seen=new EnumMap<>(EntityType.class);
    private WitherSkeleton actor;
    private Player hunter;
    private String mode="hold", errors="-";
    private int hits, effects, ticks, deaths, skulls, xp, decay, total, switches;
    private double damage;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this,this); }

    private void check(boolean ok,String tag) {
        if (!ok && !errors.contains("_"+tag)) errors+="_"+tag;
    }

    @EventHandler public void spawn(CreatureSpawnEvent e) {
        if (e.getSpawnReason()!=CreatureSpawnEvent.SpawnReason.NATURAL) return;
        var mob=e.getEntity();
        var level=mob.getWorld();
        var at=mob.getLocation();
        if (mode.equals("hold") || level.getEnvironment()!=World.Environment.NETHER ||
                level.getBlockAt(at.getBlockX(),at.getBlockY()-1,at.getBlockZ()).getType()!=Material.NETHER_BRICKS) {
            e.setCancelled(true);
            return;
        }
        check(!mob.isValid() && mob.getEntitySpawnReason()==CreatureSpawnEvent.SpawnReason.NATURAL,"pending");
        total++;
        seen.merge(mob.getType(),1,Integer::sum);
        if (mob instanceof WitherSkeleton swordsman) {
            check(level.getBlockAt(at.getBlockX(),at.getBlockY()+2,at.getBlockZ()).getType().isAir(),"roof");
            check(!mode.equals("low") && Math.abs(mob.getHeight()-2.4)<1e-5,"shape");
            if (mode.equals("admit") && actor==null) {
                actor=swordsman;
                return;
            }
        }
        e.setCancelled(true);
    }

    @EventHandler public void damage(EntityDamageByEntityEvent e) {
        if (actor!=null && e.getDamager()==actor && e.getEntity()==hunter) {
            if (!mode.equals("contact") || hits>=3) {
                e.setCancelled(true);
                return;
            }
            ++hits;
            damage=e.getDamage();
            check(e.getCause()==EntityDamageEvent.DamageCause.ENTITY_ATTACK && damage==8.,"sword");
            if (hits==1) e.setCancelled(true);
            else e.setDamage(1.);
        }
        if (e.getDamager()==hunter && e.getEntity()==actor) ++switches;
    }

    @EventHandler public void potion(EntityPotionEffectEvent e) {
        var effect=e.getNewEffect();
        if (e.getEntity()!=hunter || effect==null || effect.getType()!=PotionEffectType.WITHER) return;
        ++effects;
        ticks=effect.getDuration();
        check(e.getCause()==EntityPotionEffectEvent.Cause.ATTACK && effect.getAmplifier()==0 &&
                ticks==200 && hits==effects+1,"wither");
        if (effects==1) e.setCancelled(true);
    }

    @EventHandler public void tick(EntityDamageEvent e) {
        if (e.getEntity()==hunter && e.getCause()==EntityDamageEvent.DamageCause.WITHER) ++decay;
    }

    @EventHandler public void death(EntityDeathEvent e) {
        if (actor==null || e.getEntity()!=actor) return;
        ++deaths;
        xp=e.getDroppedExp();
        skulls=0;
        check(e.getDamageSource().getCausingEntity()==hunter,"killer");
        for (var item:e.getDrops()) {
            check(item.getAmount()>0 && item.getAmount()<=item.getMaxStackSize(),"count");
            if (item.getType()==Material.WITHER_SKELETON_SKULL) skulls+=item.getAmount();
        }
        if (mode.equals("veto")) {
            e.setCancelled(true);
            e.setReviveHealth(20.);
        }
        if (mode.equals("edit")) e.getDrops().removeIf(i->i.getType()==Material.WITHER_SKELETON_SKULL);
    }

    private int count(EntityType type) { return seen.getOrDefault(type,0); }

    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        try {
            hunter=Bukkit.getPlayerExact("FortressHunter");
            if (!args[0].equals("state")) {
                mode=args[0];
                if (mode.equals("admit") || mode.equals("low") || mode.equals("pool")) {
                    check(actor==null || !actor.isValid(),"busy");
                    actor=null;
                    seen.clear();
                    hits=effects=deaths=decay=ticks=total=skulls=switches=0;
                    if (mode.equals("admit")) {
                        hunter.setCanPickupItems(false);
                        hunter.setHealth(20.);
                        hunter.removePotionEffect(PotionEffectType.WITHER);
                        var sword=new ItemStack(Material.NETHERITE_SWORD);
                        // Guarantee the rare pool so packet and cancellation checks
                        // do not depend on hundreds of random kills.
                        sword.addUnsafeEnchantment(Enchantment.LOOTING,100);
                        sword.addUnsafeEnchantment(Enchantment.SHARPNESS,50);
                        hunter.getInventory().setItemInMainHand(sword);
                        hunter.updateInventory();
                    }
                }
                if (mode.equals("veto") || mode.equals("edit") || mode.equals("kill")) {
                    hunter.removePotionEffect(PotionEffectType.WITHER);
                    hunter.setHealth(20.);
                }
                if (mode.equals("pickup")) {
                    hunter.setCanPickupItems(true);
                }
            }
            boolean live=actor!=null && actor.isValid();
            String weapon="-";
            if (live) {
                var eq=actor.getEquipment();
                weapon=eq.getItemInMainHand().getType().name();
                check(eq.getItem(EquipmentSlot.HAND).getType()==Material.STONE_SWORD &&
                      actor.getEntitySpawnReason()==CreatureSpawnEvent.SpawnReason.NATURAL,"gear");
            }
            int ground=0,inventory=0;
            for (var item:hunter.getWorld().getEntitiesByClass(Item.class))
                if (item.getItemStack().getType()==Material.WITHER_SKELETON_SKULL) ground+=item.getItemStack().getAmount();
            for (var item:hunter.getInventory().getStorageContents())
                if (item!=null && item.getType()==Material.WITHER_SKELETON_SKULL) inventory+=item.getAmount();
            var effect=hunter.getPotionEffect(PotionEffectType.WITHER);
            sender.sendMessage("FT errors="+errors+" mode="+mode+" tick="+Bukkit.getCurrentTick()+
                " id="+(live?actor.getEntityId():0)+" weapon="+weapon+" total="+total+
                " x="+(live?actor.getX():0)+" y="+(live?actor.getY():0)+" z="+(live?actor.getZ():0)+
                " blaze="+count(EntityType.BLAZE)+" piglin="+count(EntityType.ZOMBIFIED_PIGLIN)+
                " swords="+count(EntityType.WITHER_SKELETON)+" skeleton="+count(EntityType.SKELETON)+
                " magma="+count(EntityType.MAGMA_CUBE)+" kinds="+seen.size()+
                " hits="+hits+" raw="+damage+" hp="+hunter.getHealth()+" effects="+effects+
                " applied="+ticks+" left="+(effect==null?0:effect.getDuration())+" decay="+decay+
                " deaths="+deaths+" skulls="+skulls+" xp="+xp+" ground="+ground+" attacks="+switches+
                " bag="+inventory+" op="+hunter.isOp()+" end");
            return true;
        } catch (Throwable t) {
            t.printStackTrace();
            sender.sendMessage("FT errors="+t.getClass().getSimpleName()+" end");
            return true;
        }
    }
}
