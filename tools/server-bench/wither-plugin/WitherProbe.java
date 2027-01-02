package probe;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarFlag;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.entity.Wither;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.ExplosionPrimeEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

@SuppressWarnings({"removal","deprecation"})
public final class WitherProbe extends JavaPlugin implements Listener {
    private static final String PLAYER="WitherBuilder";
    private Wither witness;
    private String mode="-", errors="-", origin="-", last="-";
    private int placed, attempts, base, initialTicks, regen, prime, blasts, dead, xp, stars;
    private int hits, blastHits;
    private int x=16,y=-59,z=3,dx=1,dz=0;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this,this); }

    private void check(boolean ok,String key) {
        if (!ok && !errors.contains(key)) errors+="_"+key;
    }

    private void reset(String value) {
        mode=value;
        placed=attempts=base=initialTicks=regen=prime=blasts=dead=xp=stars=hits=blastHits=0;
        origin=last="-";
        witness=null;
    }

    @EventHandler public void place(BlockPlaceEvent e) {
        if (e.getItemInHand().getType()!=Material.WITHER_SKELETON_SKULL) return;
        ++placed;
        last=e.getBlockPlaced().getType().name();
        if (last.equals("WITHER_SKELETON_WALL_SKULL"))
            check(e.getBlockPlaced().getBlockData().getAsString().contains(dx==1?"facing=north":"facing=west"),"wall");
        else if (e.getPlayer().getLocation().getYaw()==0)
            check(e.getBlockPlaced().getBlockData().getAsString().contains("rotation=0]"),"rotation");
        if (mode.equals("placecancel") && placed==3) e.setCancelled(true);
    }

    @EventHandler public void spawn(CreatureSpawnEvent e) {
        if (!(e.getEntity() instanceof Wither boss)) return;
        ++attempts;
        witness=boss;
        try {
            origin=e.getSpawnReason().name();
            initialTicks=boss.getInvulnerabilityTicks();
            base=(int)boss.getHealth();
            check(Bukkit.isPrimaryThread() && !boss.isValid(),"pending");
            check(boss.getEntitySpawnReason()==e.getSpawnReason(),"origin");
            check(!boss.canTravelThroughPortals(),"portal");
            check(boss.getMaxHealth()==300 && boss.getInvulnerableTicks()==initialTicks,"health");
            var bar=boss.getBossBar();
            check(bar!=null && bar.getColor()==BarColor.PURPLE && bar.hasFlag(BarFlag.DARKEN_SKY),"bar");
            if (e.getSpawnReason()==CreatureSpawnEvent.SpawnReason.BUILD_WITHER) {
                check(initialTicks==220 && base==100 && boss.isCharged(),"constructor");
                check(boss.getX()==x+.5 && Math.abs(boss.getY()-y-.55)<.001 && boss.getZ()==z+.5,"position");
                check(altar(boss.getWorld()).equals("asa/sss/hhh"),"premature");
            }
            if (mode.equals("veto")) e.setCancelled(true);
            if (mode.equals("edit")) boss.getWorld().getBlockAt(x+dx,y,z+dz).setType(Material.STONE,false);
            if (mode.equals("replace")) boss.getWorld().getBlockAt(x,y,z).setType(Material.OBSIDIAN,false);
            if (mode.equals("short")) boss.setInvulnerabilityTicks(24);
        } catch(Throwable t) {
            check(false,"spawn_"+t.getClass().getSimpleName());
            t.printStackTrace();
        }
    }

    @EventHandler public void heal(EntityRegainHealthEvent e) {
        if (!(e.getEntity() instanceof Wither)) return;
        if (e.getRegainReason()==EntityRegainHealthEvent.RegainReason.WITHER_SPAWN) {
            ++regen;
            check(e.getAmount()==10,"regen");
            if (mode.equals("short")) {
                if (regen==1) e.setCancelled(true);
                else e.setAmount(2);
            }
        }
    }
    @EventHandler public void prime(ExplosionPrimeEvent e) {
        if (!(e.getEntity() instanceof Wither)) return;
        ++prime;
        check(e.getRadius()==7f && !e.getFire(),"radius");
        if (mode.equals("short")) e.setCancelled(true);
        else if (!mode.equals("natural")) e.setRadius(1);
    }
    @EventHandler public void blast(EntityExplodeEvent e) {
        if (e.getEntity() instanceof Wither) {
            ++blasts;
            if (mode.equals("natural")) e.setCancelled(true);
        }
    }
    @EventHandler public void damage(EntityDamageByEntityEvent e) {
        if (e.getEntity() instanceof Wither && e.getDamager() instanceof Player) {
            ++hits;
            if (mode.equals("duel")) e.setDamage(500);
        }
        if (e.getDamager() instanceof Wither && e.getEntity() instanceof Player) {
            ++blastHits;
            check(e.getCause()==org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_EXPLOSION,"blastCause");
            e.setDamage(1);
        }
    }
    @EventHandler public void death(EntityDeathEvent e) {
        if (!(e.getEntity() instanceof Wither)) return;
        ++dead;
        if (mode.equals("duel") && dead==1) {
            e.setCancelled(true);
            e.setReviveHealth(123.);
        }
        xp=e.getDroppedExp();
        stars=e.getDrops().stream().filter(s->s.getType()==Material.NETHER_STAR).mapToInt(ItemStack::getAmount).sum();
    }
    private String altar(World world) {
        StringBuilder result=new StringBuilder();
        for (int r=0;r<3;r++) {
            if (r>0) result.append('/');
            for (int k=-1;k<=1;k++) {
                Material m=world.getBlockAt(x+dx*k,y+r,z+dz*k).getType();
                result.append(switch (m) {
                    case AIR,CAVE_AIR,VOID_AIR -> 'a';
                    case SOUL_SAND,SOUL_SOIL -> 's';
                    case WITHER_SKELETON_SKULL,WITHER_SKELETON_WALL_SKULL -> 'h';
                    case STONE -> 't';
                    case OBSIDIAN -> 'o';
                    default -> '?';
                });
            }
        }
        return result.toString();
    }

    private static int held(Player p) {
        var stack=p.getInventory().getItemInMainHand();
        return stack!=null && stack.getType()==Material.WITHER_SKELETON_SKULL ? stack.getAmount() : 0;
    }

    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        try {
            var player=Bukkit.getPlayerExact(PLAYER);
            var world=player.getWorld();
            switch (args[0]) {
                case "setup" -> {
                    reset(args[1]);
                    dx=args[2].equals("x") ? 1 : 0; dz=1-dx;
                    x=dx==1?16:3; z=dx==1?3:16;
                    for (int i=-1;i<=1;i++) {
                        for (int j=0;j<3;j++) {
                            var m=j==1 || j==0 && i==0 ? i==0 && j==1 ? Material.SOUL_SOIL :
                                    Material.SOUL_SAND : Material.AIR;
                            boolean wall=args.length>3 && args[3].equals("wall");
                            world.getBlockAt(x+i*dx,y+j,z+i*dz).setType(m,false);
                            world.getBlockAt(x+i*dx+dz,y+j,z+i*dz+dx).setType(wall && j==2 ? Material.STONE : Material.AIR,false);
                        }
                    }
                    player.getInventory().setItemInMainHand(new ItemStack(Material.WITHER_SKELETON_SKULL,6));
                    player.updateInventory();
                }
                case "watch" -> witness=world.getEntitiesByClass(Wither.class).iterator().next();
                case "state" -> { }
                case "duel" -> {
                    mode="duel";
                    player.setCanPickupItems(false);
                }
                case "star", "expire" -> {
                    var drops=world.getEntitiesByClass(org.bukkit.entity.Item.class).stream()
                            .filter(it->it.getItemStack().getType()==Material.NETHER_STAR).toList();
                    check(drops.size()==1,"starCount");
                    var reward=drops.getFirst();
                    check(reward.getItemStack().getAmount()==1 && !reward.isUnlimitedLifetime() &&
                            reward.willAge() && reward.getTicksLived()>=0,"lifetime");
                    if (args[0].equals("expire")) reward.setTicksLived(5997);
                    else reward.setPickupDelay(32767);
                    sender.sendMessage("WB errors="+errors+" elapsed="+reward.getTicksLived()+
                            " wire="+reward.getEntityId()+" end");
                    return true;
                }
                case "arm" -> {
                    Player helper=Bukkit.getPlayerExact("WitherHelper");
                    helper.getInventory().setItemInMainHand(new ItemStack(Material.WITHER_SKELETON_SKULL,6));
                    helper.updateInventory();
                }
                case "phase" -> witness.enterInvulnerabilityPhase();
                case "ticks" -> witness.setInvulnerableTicks(Integer.parseInt(args[1]));
                case "portal" -> witness.setCanTravelThroughPortals(Boolean.parseBoolean(args[1]));
                case "api" -> {
                    try { witness.setInvulnerabilityTicks(-1); check(false,"negative"); }
                    catch (IllegalArgumentException expected) {}
                    for (var head:Wither.Head.values()) {
                        witness.setTarget(head,player);
                        check(witness.getTarget(head)==player,"head_"+head);
                        witness.setTarget(head,null);
                        check(witness.getTarget(head)==null,"clear_"+head);
                    }
                    witness.setTarget(player);
                    check(witness.getTarget()==player,"target");
                    witness.setTarget(null);
                    check(witness.getTarget()==null,"clear");
                }
                default -> throw new IllegalArgumentException(args[0]);
            }
            var all=world.getEntitiesByClass(Wither.class);
            boolean live=witness!=null && witness.isValid();
            var bar=live ? witness.getBossBar() : null;
            if (live) check(world.getEntity(witness.getUniqueId())==witness,"uuid");
            sender.sendMessage("WB mode="+mode+" errors="+errors+" placed="+placed+" attempts="+attempts+
                " origin="+origin+" last="+last+" init="+initialTicks+" base="+base+" held="+held(player)+
                " altar="+altar(world)+" bosses="+all.size()+" valid="+live+
                " id="+(live?witness.getEntityId():0)+" ticks="+(live?witness.getInvulnerabilityTicks():-1)+
                " hp="+(live?witness.getHealth():0)+" charged="+(live&&witness.isCharged())+
                " portal="+(live&&witness.canTravelThroughPortals())+" viewers="+(bar==null?0:bar.getPlayers().size())+
                " progress="+(bar==null?0:bar.getProgress())+" source="+(live?witness.getEntitySpawnReason():"-")+
                " regen="+regen+" prime="+prime+" blasts="+blasts+" dead="+dead+" xp="+xp+" stars="+stars+
                " hits="+hits+" blastHits="+blastHits+
                " helper="+(Bukkit.getPlayerExact("WitherHelper")==null?-1:held(Bukkit.getPlayerExact("WitherHelper")))+
                " tick="+Bukkit.getCurrentTick()+" end");
            return true;
        } catch (Throwable t) {
            t.printStackTrace();
            sender.sendMessage("WB errors="+t.getClass().getSimpleName()+" end");
            return true;
        }
    }
}
