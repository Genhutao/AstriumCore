package probe;

import io.papermc.paper.event.entity.EntityInsideBlockEvent;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Cow;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.WitherSkeleton;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

@SuppressWarnings({"deprecation","removal"})
public final class WitherRoseContactProbe extends JavaPlugin implements Listener {
    private Player runner;
    private LivingEntity subject;
    private String mode="-", errors="-";
    private Block rose;
    private int entered, applied, hits, grant, lastDuration, previous, interval;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this,this); }

    private void require(boolean ok,String label) {
        if (!ok && !errors.contains("_"+label)) errors+="_"+label;
    }

    @EventHandler public void spawned(CreatureSpawnEvent e) {
        if (mode.equals("cow") && e.getEntity() instanceof Cow ||
                mode.equals("immune") && e.getEntity() instanceof WitherSkeleton) subject=e.getEntity();
    }

    @EventHandler public void contact(EntityInsideBlockEvent e) {
        if (e.getBlock().getType()!=Material.WITHER_ROSE || e.getEntity()!=subject) return;
        require(rose.getLocation().equals(e.getBlock().getLocation()) &&
                e.getBlock().getWorld()==subject.getWorld() && !subject.isDead(),"contact");
        ++entered;
        if (mode.equals("deny")) e.setCancelled(true);
        if (mode.equals("clear")) e.getBlock().setType(Material.AIR,false);
    }

    @EventHandler public void change(EntityPotionEffectEvent e) {
        if (e.getEntity()!=subject || e.getCause()!=EntityPotionEffectEvent.Cause.WITHER_ROSE) return;
        var effect=e.getNewEffect();
        ++applied;
        grant=effect==null ? -1 : effect.getDuration();
        require(entered>=applied && grant==40 && effect.getType()==PotionEffectType.WITHER &&
                effect.getAmplifier()==0 && rose.getType()==Material.WITHER_ROSE,"effect");
        if (mode.equals("reject")) e.setCancelled(true);
        if (mode.equals("remove")) rose.setType(Material.AIR,false);
    }

    @EventHandler public void hurt(EntityDamageEvent e) {
        if (e.getEntity()!=subject || e.getCause()!=EntityDamageEvent.DamageCause.WITHER) return;
        int now=Bukkit.getCurrentTick();
        if (hits>0) interval=Math.min(interval,now-previous);
        previous=now;
        ++hits;
        require(e.getDamage()==1. && e.getDamageSource().getCausingEntity()==null,"wither");
        if (mode.equals("veto")) e.setCancelled(true);
    }

    private void begin(String next,World world) {
        mode="-";
        runner=Bukkit.getPlayerExact("WitherBuilder");
        var scale=runner.getAttribute(Attribute.SCALE);
        scale.setBaseValue(next.equals("wide") ? 2. : 1.);
        subject=null;
        runner.removePotionEffect(PotionEffectType.WITHER);
        runner.setHealth(20.);
        rose=world.getBlockAt(-16,-59,-16);
        mode=next;
        entered=applied=grant=hits=lastDuration=previous=0;
        interval=Integer.MAX_VALUE;
        if (!mode.equals("cow") && !mode.equals("immune")) subject=runner;
        if (mode.equals("persist")) {
            require(rose.getType()==Material.WITHER_ROSE,"missingSave");
        } else {
            if (!mode.equals("off")) rose.getRelative(0,-1,0).setType(Material.SOUL_SOIL,false);
            rose.setType(mode.equals("off") ? Material.AIR : Material.WITHER_ROSE,false);
        }
        if (mode.equals("strong")) {
            runner.addPotionEffect(new PotionEffect(PotionEffectType.WITHER,230,2));
        }
    }

    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        try {
            if (args[0].equals("uproot")) rose.setType(Material.AIR,false);
            else if (!args[0].equals("state")) begin(args[0],((Player)sender).getWorld());
            var effect=subject==null ? null : subject.getPotionEffect(PotionEffectType.WITHER);
            int left=effect==null?0:effect.getDuration();
            lastDuration=Math.max(lastDuration,left);
            sender.sendMessage("RC mode="+mode+" tick="+Bukkit.getCurrentTick()+
                    " kind="+(subject==null?"-":subject.getType())+" in="+entered+" effects="+applied+
                    " grant="+grant+" left="+left+" level="+(effect==null?-1:effect.getAmplifier())+
                    " hp="+(subject==null?0.:subject.getHealth())+" hits="+hits+
                    " minGap="+(hits<2?-1:interval)+" block="+rose.getType()+" max="+lastDuration+" errors="+errors+" end");
            return true;
        } catch (RuntimeException | LinkageError failure) {
            failure.printStackTrace();
            sender.sendMessage("RC errors=command end");
            return true;
        }
    }
}
