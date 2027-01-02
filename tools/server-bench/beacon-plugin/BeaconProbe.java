package probe;

import com.destroystokyo.paper.event.block.BeaconEffectEvent;
import io.papermc.paper.event.block.BeaconActivatedEvent;
import io.papermc.paper.event.block.BeaconDeactivatedEvent;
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
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

@SuppressWarnings({"deprecation","removal"})
public final class BeaconProbe extends JavaPlugin implements Listener {
    private String mode="normal", errors="-";
    private int activates, deactivates, broken, primary, secondary, attempts, strength, duration;
    private Player target;
    private Block block;
    private NamespacedKey owner;
    private Beacon old;

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this,this);
        owner=new NamespacedKey(this,"test");
    }

    private void check(boolean ok,String key) {
        if (!ok && !errors.contains("_"+key)) errors+="_"+key;
    }

    @EventHandler public void activate(BeaconActivatedEvent event) {
        if (!event.getBlock().equals(block)) return;
        activates++;
        check(event.getBeacon()!=null && event.getBeacon().getTier()>0 && Bukkit.isPrimaryThread(),"activated");
    }
    @EventHandler public void deactivate(BeaconDeactivatedEvent event) {
        if (!event.getBlock().equals(block)) return;
        deactivates++;
        if (event.getBeacon()==null) broken++;
        else check(event.getBeacon().getTier()==0,"deactivated");
    }

    @EventHandler public void pulse(BeaconEffectEvent event) {
        if (!event.getBlock().equals(block) || event.getPlayer()!=target) return;
        var effect=event.getEffect();
        check(effect.isAmbient() && effect.hasParticles() && Bukkit.isPrimaryThread(),"pulse");
        if (event.isPrimary()) {
            primary++;
            duration=effect.getDuration();
            strength=effect.getAmplifier();
        } else {
            secondary++;
            check(effect.getType()==PotionEffectType.REGENERATION,"secondary");
        }
        if (mode.equals("veto")) event.setCancelled(true);
        if (mode.equals("rewrite")) event.setEffect(new PotionEffect(PotionEffectType.HASTE,400,2));
        if (mode.equals("obstruct")) block.getRelative(0,3,0).setType(Material.STONE,false);
    }

    @EventHandler public void potion(EntityPotionEffectEvent event) {
        if (event.getEntity()!=target || event.getCause()!=EntityPotionEffectEvent.Cause.BEACON) return;
        attempts++;
        check(event.getNewEffect()!=null,"source");
        if (mode.equals("cancel")) event.setCancelled(true);
        if (mode.equals("destroy")) block.setType(Material.AIR,false);
    }

    private void setup(String action, Beacon beacon) {
        if (action.equals("state")) return;
        if (action.equals("snapshot")) {
            old=beacon;
            return;
        }
        if (action.equals("stale")) {
            old.setPrimaryEffect(PotionEffectType.STRENGTH);
            check(!old.update(true,false),"aba");
            return;
        }
        if (action.equals("edit")) {
            var prior=(Beacon)block.getState();
            beacon.setPrimaryEffect(PotionEffectType.SPEED);
            beacon.setSecondaryEffect(PotionEffectType.SPEED);
            beacon.setCustomName("Aurora");
            beacon.setLock("secret");
            beacon.getPersistentDataContainer().set(owner,PersistentDataType.STRING,"kept");
            check(beacon.update(),"edit");
            prior.setCustomName("stale");
            check(!prior.update(true,false),"stale");
            var detached=(Beacon)beacon.copy();
            detached.setPrimaryEffect(PotionEffectType.JUMP_BOOST);
            detached.setLockItem(new ItemStack(Material.IRON_INGOT));
            check(!detached.isPlaced() && detached.isLocked() && detached.getEntitiesInRange().isEmpty() &&
                    detached.getPrimaryEffect().getType()==PotionEffectType.JUMP_BOOST,"copy");
            return;
        }
        if (action.equals("short")) {
            ((Beacon)block.getState(false)).setEffectRange(1.25);
            return;
        }
        if (action.equals("range")) {
            beacon.resetEffectRange();
            check(beacon.update(),"range");
            return;
        }
        for (var effect : target.getActivePotionEffects()) target.removePotionEffect(effect.getType());
        mode=action;
        primary=secondary=attempts=duration=0;
        strength=-1;
        if (action.equals("strong")) target.addPotionEffect(new PotionEffect(PotionEffectType.SPEED,1200,3));
        if (action.equals("double")) {
            beacon.setSecondaryEffect(PotionEffectType.REGENERATION);
            check(beacon.update(),"secondary-write");
        }
    }

    private String power(PotionEffect effect) {
        return effect==null ? "-" : effect.getType().getKey().getKey()+"."+effect.getAmplifier();
    }

    @Override public boolean onCommand(CommandSender sender,Command cmd,String label,String[] args) {
        try {
            target=Bukkit.getPlayerExact("WitherBuilder");
            block=((Player)sender).getWorld().getBlockAt(0,-55,0);
            setup(args[0],block.getState() instanceof Beacon b ? b : null);
            String details="tier=-1";
            if (block.getState() instanceof Beacon b) {
                var range=b.getEntitiesInRange();
                details="tier="+b.getTier()+" p="+power(b.getPrimaryEffect())+" s="+power(b.getSecondaryEffect())+
                        " range="+b.getEffectRange()+" named="+b.getCustomName()+
                        " locked="+b.getLock()+" data="+b.getPersistentDataContainer().get(owner,PersistentDataType.STRING)+
                        " inside="+range.contains(target)+" targets="+range.size();
            }
            sender.sendMessage("BC mode="+mode+" tick="+Bukkit.getCurrentTick()+" "+details+
                    " on="+activates+" off="+deactivates+" broken="+broken+
                    " first="+primary+" extra="+secondary+" apply="+attempts+" amp="+strength+" ticks="+duration+
                    " speed="+power(target.getPotionEffect(PotionEffectType.SPEED))+
                    " haste="+power(target.getPotionEffect(PotionEffectType.HASTE))+
                    " regen="+power(target.getPotionEffect(PotionEffectType.REGENERATION))+
                    " errors="+errors+" end");
            return true;
        } catch (RuntimeException | LinkageError failure) {
            failure.printStackTrace();
            sender.sendMessage("BC errors=command end");
            return true;
        }
    }
}
