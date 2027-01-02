package probe;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

@SuppressWarnings({"deprecation","removal"})
public final class WitherCombatProbe extends JavaPlugin implements Listener {
    private Player player;
    private WitherSkull source;
    private String mode="-", errors="-", last="-";
    private int acquire, launched, hits, direct, prime, blast, decay, changes, protectedCount;
    private int onset, applied, level, bodies;
    private double raw;
    private Wither boss;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this,this); }

    private void require(boolean ok,String tag) {
        if (!ok && !errors.contains("_"+tag)) errors+="_"+tag;
    }

    @EventHandler public void target(EntityTargetLivingEntityEvent e) {
        if (!(e.getEntity() instanceof Wither)) return;
        ++acquire;
        require(e.getTarget()==player,"target");
        if (mode.equals("targetcancel") || mode.startsWith("body")) e.setCancelled(true);
    }

    @EventHandler public void spawn(CreatureSpawnEvent e) {
        if (e.getEntity() instanceof Wither live) boss=live;
    }

    private void identity(WitherSkull shot) {
        var world=shot.getWorld();
        require(shot.isValid() && !shot.isDead() && shot.getShooter()==boss &&
                shot.getType()==EntityType.WITHER_SKULL && Bukkit.getEntity(shot.getUniqueId())==shot &&
                world.getEntity(shot.getUniqueId())==shot && world.getEntitiesByClass(WitherSkull.class).contains(shot) &&
                world.getNearbyEntities(shot.getBoundingBox()).contains(shot),"identity");
        require(shot.getWidth()==.3125 && shot.getHeight()==.3125 && !shot.hasGravity(),"size");
    }

    @EventHandler public void launch(ProjectileLaunchEvent e) {
        if (!(e.getEntity() instanceof WitherSkull shot)) return;
        ++launched;
        if (source!=null || mode.equals("launchcancel") || mode.startsWith("body")) {
            e.setCancelled(true);
            return;
        }
        source=shot;
        identity(shot);
        require(shot.getYield()==1.f && !shot.isIncendiary(),"base");
        require(Math.abs(shot.getVelocity().length()-.1)<1.e-5,"velocity");
        boolean charged=mode.startsWith("blue") || mode.equals("flip");
        shot.setCharged(charged);
        shot.setIsIncendiary(true);
        shot.setYield(2.f);
        require(shot.isIncendiary() && shot.getYield()==2.f && shot.isCharged()==charged,"update");
        shot.setIsIncendiary(false);
        shot.setYield(1.f);
        require(!shot.isIncendiary() && shot.getYield()==1.f && shot.isCharged()==charged,"restore");
        if (mode.equals("flip")) shot.setVelocity(new Vector(0.,0.,0.));
        if (mode.endsWith("wall")) {
            var location=shot.getLocation();
            var wall=shot.getWorld().getBlockAt(6,location.getBlockY(),location.getBlockZ());
            wall.setType(Material.OBSIDIAN,false);
            shot.setVelocity(new Vector(.15,0.,0.));
        }
    }

    @EventHandler public void hit(ProjectileHitEvent e) {
        if (!(e.getEntity() instanceof WitherSkull shot)) return;
        require(shot==source,"hitId");
        identity(shot);
        ++hits;
        if (mode.endsWith("wall")) {
            require(e.getHitBlock()!=null && e.getHitBlock().getType()==Material.OBSIDIAN,"wall");
            last=e.getHitBlock()==null ? "none" : e.getHitBlock().getType().name();
        } else require(e.getHitEntity()==player,"player");
        if (mode.equals("hitcancel")) e.setCancelled(true);
    }

    @EventHandler public void strike(EntityDamageByEntityEvent e) {
        if (e.getEntity() instanceof Wither && e.getDamager() instanceof Player) {
            ++bodies;
            e.setDamage(5);
        }
        if (!(e.getDamager() instanceof WitherSkull shot)) return;
        if (e.getCause()==EntityDamageEvent.DamageCause.ENTITY_EXPLOSION) {
            e.setCancelled(true);
            return;
        }
        ++direct;
        raw=e.getDamage();
        require(e.getEntity()==player && e.getCause()==EntityDamageEvent.DamageCause.PROJECTILE &&
                e.getDamageSource().getDamageType()==DamageType.WITHER_SKULL &&
                e.getDamageSource().getCausingEntity()==boss && e.getDamageSource().getDirectEntity()==source &&
                shot==source,"damage");
        if (mode.equals("damagecancel")) e.setCancelled(true);
    }

    @EventHandler public void effect(EntityPotionEffectEvent e) {
        if (e.getEntity()!=player || e.getNewEffect()==null ||
                e.getNewEffect().getType()!=PotionEffectType.WITHER) return;
        ++applied;
        onset=e.getNewEffect().getDuration();
        level=e.getNewEffect().getAmplifier();
        require(e.getCause()==EntityPotionEffectEvent.Cause.ATTACK,"cause");
        if (mode.equals("effectcancel")) e.setCancelled(true);
    }

    @EventHandler public void damage(EntityDamageEvent e) {
        if (e.getEntity()==player && e.getCause()==EntityDamageEvent.DamageCause.WITHER) ++decay;
    }

    @EventHandler public void prime(ExplosionPrimeEvent e) {
        if (!(e.getEntity() instanceof WitherSkull shot)) return;
        ++prime;
        require(shot==source && e.getRadius()==1 && !e.getFire(),"prime");
        if (!mode.endsWith("wall")) e.setCancelled(true);
    }

    @EventHandler public void blast(EntityExplodeEvent e) {
        if (!(e.getEntity() instanceof WitherSkull shot)) return;
        ++blast;
        require(shot==source,"blast");
        if (mode.equals("bluecancelwall")) e.setCancelled(true);
    }

    @EventHandler public void block(EntityChangeBlockEvent e) {
        if (!(e.getEntity() instanceof Wither)) return;
        ++changes;
        require(e.getTo()==Material.AIR && e.getEntity()==boss,"change");
        if (e.getBlock().getX()==-1) {
            ++protectedCount;
            e.setCancelled(true);
        } else if (e.getBlock().getZ()==4) e.getBlock().setType(Material.DIAMOND_BLOCK,false);
    }

    private static String sample(World world) {
        StringBuilder row=new StringBuilder();
        for (int i=-1;i<=1;i++) row.append(world.getBlockAt(i,-58,i==0?4:3).getType().name()).append('/');
        return row.append(world.getBlockAt(1,-58,4).getType().name()).toString();
    }

    @Override public boolean onCommand(CommandSender sender,Command command,String name,String[] args) {
        player=Bukkit.getPlayerExact("WitherBuilder");
        var world=player.getWorld();
        try {
            switch(args[0]) {
                case "begin" -> {
                    mode=args[1]; source=null; boss=null; last="-";
                    acquire=launched=hits=direct=prime=blast=decay=changes=protectedCount=0;
                    onset=applied=level=bodies=0;
                    raw=0.;
                    for (var other:world.getEntitiesByClass(WitherSkull.class)) other.remove();
                    for (var effect:player.getActivePotionEffects()) player.removePotionEffect(effect.getType());
                    player.setHealth(20);
                    if (mode.startsWith("body")) {
                        world.getBlockAt(-1,-58,3).setType(Material.STONE,false);
                        world.getBlockAt(0,-58,4).setType(Material.GOLD_BLOCK,false);
                        world.getBlockAt(1,-58,3).setType(Material.OBSIDIAN,false);
                        world.getBlockAt(1,-58,4).setType(Material.BEDROCK,false);
                    }
                }
                case "flip" -> {
                    require(source.getTrackedBy().size()==2,"tracked");
                    source.setCharged(false);
                    require(!source.isCharged(),"flipped");
                }
                case "remove" -> source.remove();
                case "state" -> { }
                default -> throw new IllegalArgumentException(args[0]);
            }
            var potion=player.getPotionEffect(PotionEffectType.WITHER);
            boolean live=boss!=null && boss.isValid();
            String wall="-";
            if (mode.endsWith("wall") && source!=null)
                wall=world.getBlockAt(6,(int)Math.floor(source.getY()),(int)Math.floor(source.getZ())).getType().name();
            sender.sendMessage("WC errors="+errors+" mode="+mode+" tick="+Bukkit.getCurrentTick()+
                    " id="+(live?boss.getEntityId():0)+" z="+(live?boss.getZ():0.)+" y="+(live?boss.getY():0.)+
                    " target="+(live && boss.getTarget()!=null ? boss.getTarget().getEntityId():0)+
                    " acquired="+acquire+" launched="+launched+" hits="+hits+" direct="+direct+
                    " dead="+(source!=null && !source.isValid())+" wire="+(source==null?0:source.getEntityId())+
                    " raw="+raw+" prime="+prime+" blast="+blast+" hp="+player.getHealth()+" decay="+decay+
                    " onset="+onset+" applied="+applied+" level="+level+" left="+(potion==null?0:potion.getDuration())+
                    " changes="+changes+" protected="+protectedCount+" bodies="+bodies+" blocks="+sample(world)+
                    " last="+last+" wall="+wall+" end");
            return true;
        } catch (Throwable ex) {
            ex.printStackTrace();
            sender.sendMessage("WC errors="+ex.getClass().getSimpleName()+" end");
            return true;
        }
    }
}
