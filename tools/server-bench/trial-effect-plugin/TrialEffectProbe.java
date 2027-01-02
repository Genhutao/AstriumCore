package probe;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.GameRule;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Silverfish;
import org.bukkit.entity.Slime;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import static org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.POTION_EFFECT;

@SuppressWarnings({"deprecation","removal"})
public final class TrialEffectProbe extends JavaPlugin implements Listener {
    private final Set<String> errors = new LinkedHashSet<>();
    private final List<LivingEntity> vetoed = new ArrayList<>();
    private final List<org.bukkit.block.Block> changes = new ArrayList<>();
    private final List<Integer> released = new ArrayList<>();
    private String mode = "-", origin = "-", actor = "-", hitter = "-";
    private int slimes, fish, deaths, hits, attempts;
    private org.bukkit.Location deathPoint;
    private double hp, y;
    private int blasts, knocks, bukkit, levers, targets, blocks;
    private String impact = "-";
    private int attributed, pushed;
    private org.bukkit.entity.Entity pig;
    private double startX;

    @EventHandler public void attacker(com.destroystokyo.paper.event.entity.EntityKnockbackByEntityEvent event) {
        if (!event.getEntity().getName().equals("EffectRunner")) return;
        if (event.getCause() != io.papermc.paper.event.entity.EntityKnockbackEvent.Cause.EXPLOSION) return;
        require(event.getHitBy() == event.getPushedBy(), "actor");
        ++attributed;
    }

    @EventHandler public void push(io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent event) {
        if (event.getCause() == io.papermc.paper.event.entity.EntityKnockbackEvent.Cause.EXPLOSION &&
                event.getEntity().getName().equals("EffectRunner")) ++pushed;
    }

    @EventHandler public void blast(org.bukkit.event.entity.EntityExplodeEvent event) {
        if (event.getExplosionResult() != org.bukkit.ExplosionResult.TRIGGER_BLOCK) return;
        ++blasts;
        impact = event.getEntity().getType().name();
        require(event.getEntity().getWorld() == event.getLocation().getWorld(), "blast-world");
        var selected = event.blockList();
        blocks = selected.size();
        for (var block : List.copyOf(selected)) {
            if (block.getType() != Material.LEVER) continue;
            ++levers;
            if (mode.equals("trim")) selected.remove(block);
            if (mode.equals("overwrite")) block.setType(Material.GOLD_BLOCK);
            if (mode.equals("duplicate")) {
                selected.add(block);
                selected.add(block.getWorld().getBlockAt(13,151,0));
            }
        }
        if (mode.equals("cancelblast")) event.setCancelled(true);
    }

    @EventHandler public void bukkit(org.bukkit.event.entity.EntityKnockbackByEntityEvent event) {
        require(event.getSourceEntity() != null, "actor-source");
        if (event.getCause() == org.bukkit.event.entity.EntityKnockbackEvent.KnockbackCause.EXPLOSION &&
                event.getEntity().getName().equals("EffectRunner")) ++bukkit;
    }

    @EventHandler public void paper(io.papermc.paper.event.entity.EntityKnockbackEvent event) {
        if (event.getCause() != io.papermc.paper.event.entity.EntityKnockbackEvent.Cause.EXPLOSION) return;
        if (event.getEntity().getType() == org.bukkit.entity.EntityType.PIG) {
            ++targets;
            pig = event.getEntity();
            startX = pig.getLocation().getX();
            event.setKnockback(new org.bukkit.util.Vector(.65,.4,0));
        }
        if (!event.getEntity().getName().equals("EffectRunner")) return;
        ++knocks;
        if (mode.equals("windcancel")) event.setCancelled(true);
        if (mode.equals("windedit")) event.setKnockback(new org.bukkit.util.Vector(.2,.35,-.15));
    }

    private static String readSwitch(int x,int y,int z) {
        var data = Bukkit.getWorlds().getFirst().getBlockAt(x,y,z).getBlockData();
        if (data instanceof org.bukkit.block.data.Openable gate) return gate.isOpen() ? "on" : "off";
        if (data instanceof org.bukkit.block.data.Powerable power) return power.isPowered() ? "on" : "off";
        if (data instanceof org.bukkit.block.data.Lightable flame) return flame.isLit() ? "on" : "off";
        return data.getMaterial().name();
    }

    private String controls() {
        if (blasts == 0) return "";
        return " lever="+readSwitch(-1,151,0)+" button="+readSwitch(0,151,-1)+" door="+readSwitch(0,151,1)
            +" upper="+readSwitch(0,152,1)+" iron="+readSwitch(1,151,-1)+" candle="+readSwitch(-1,151,-1)
            +" remoteLever="+readSwitch(13,151,0);
    }

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private void require(boolean condition, String error) {
        if (!condition) errors.add(error);
    }

    private void validate(LivingEntity entity) {
        require(entity.getEntitySpawnReason() == POTION_EFFECT, "origin");
        if (entity instanceof Slime slime) {
            require(slime.getSize() == 2, "size");
            require(Math.abs(slime.getWidth() - 1.04) < .001 && Math.abs(slime.getHeight() - 1.04) < .001, "bounds");
            require(slime.getMaxHealth() == 4, "maxHP");
        } else require(entity instanceof Silverfish, "species");
    }

    @EventHandler public void spawn(CreatureSpawnEvent event) {
        if (event.getSpawnReason() != POTION_EFFECT) return;
        try {
            LivingEntity child = event.getEntity();
            require(Bukkit.isPrimaryThread(), "offthread");
            require(!child.getWorld().getEntities().contains(child), "premature");
            validate(child);
            y = child.getLocation().getY();
            origin = child.getWorld().getEnvironment().name();
            if (child instanceof Slime) {
                ++slimes;
                require(child.getHealth() == 4, "slimeHP");
            } else {
                ++fish;
                double speed = child.getVelocity().length();
                require(speed > .299 && speed < .451 && child.getHealth() == 8, "launch");
            }
            if (mode.equals("veto") || mode.equals("first") && slimes + fish == 1) {
                event.setCancelled(true);
                vetoed.add(child);
            } else released.add(child.getEntityId());
        } catch (Throwable failure) {
            errors.add("spawn-" + failure.getClass().getSimpleName());
            failure.printStackTrace();
        }
    }

    @EventHandler public void change(EntityChangeBlockEvent event) {
        if (event.getTo() != Material.COBWEB) return;
        changes.add(event.getBlock());
        actor = event.getEntity().getType().name();
        require(event.getEntity().getWorld() == event.getBlock().getWorld(), "web-world");
        if (mode.equals("webveto")) event.setCancelled(true);
        if (mode.equals("swap")) event.getBlock().setType(Material.GOLD_BLOCK);
    }

    @EventHandler public void hurt(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player p && !p.getName().equals("EffectRunner")) return;
        ++hits;
        if (mode.equals("shield")) event.setCancelled(true);
    }

    @EventHandler public void death(EntityDeathEvent event) {
        ++deaths;
        if (event.getEntity().getType() == org.bukkit.entity.EntityType.COW)
            deathPoint = event.getEntity().getLocation().clone();
        var cause = event.getDamageSource().getCausingEntity();
        hitter = cause == null ? "-" : cause.getName();
        if (mode.equals("revive")) {
            event.setReviveHealth(event.getEntity().getMaxHealth());
            event.setCancelled(true);
            return;
        }
        event.getDrops().clear();
        event.setDroppedExp(0);
        if (mode.equals("reward")) {
            event.getDrops().add(new ItemStack(Material.EMERALD, 2));
            event.setDroppedExp(7);
        }
    }

    private String state() {
        int alive = 0, remote = 0, moving = 0;
        for (World world : Bukkit.getWorlds()) for (LivingEntity entity : world.getLivingEntities()) {
            if (!(entity instanceof Slime || entity instanceof Silverfish) ||
                    entity.getEntitySpawnReason() != POTION_EFFECT) continue;
            validate(entity);
            require(entity.isValid() && !entity.isDead(), "stale");
            if (entity instanceof Slime) {
                if (world.getEnvironment() == World.Environment.NORMAL) ++alive;
                else ++remote;
            } else ++moving;
        }
        for (var child : vetoed) require(!child.isValid(), "cancel-visible");
        int gold = 0, web = 0;
        for (var block : changes) {
            if (block.getType() == Material.COBWEB) ++web;
            if (block.getType() == Material.GOLD_BLOCK) ++gold;
        }
        String point = deathPoint == null ? "-" :
                deathPoint.getX() + "," + deathPoint.getY() + "," + deathPoint.getZ();
        return "TE point=" + point + " mode=" + mode + " origin=" + origin + " actor=" + actor + " killer=" + hitter +
                " slimes=" + slimes + " fish=" + fish + " vetoed=" + vetoed.size() + " alive=" + alive +
                " remote=" + remote + " moving=" + moving + " y=" + y +
                " impact=" + impact + " blasts=" + blasts + " knocks=" + knocks + " bukkit=" + bukkit +
                " direct=" + attributed + " pushed=" + pushed + " moved=" +
                (pig != null && pig.getLocation().getX() > startX + .4) +
                " levers=" + levers + " targets=" + targets + " blocks=" + blocks + controls() +
                " changes=" + changes.size() + " web=" + web + " gold=" + gold +
                " hits=" + hits + " attempts=" + attempts + " hp=" + hp + " deaths=" + deaths +
                " ids=" + (released.isEmpty() ? "-" : String.join(",", released.stream().map(String::valueOf).toList())) +
                " errors=" + (errors.isEmpty() ? "-" : String.join(",",errors)) + " end";
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            switch (args[0]) {
                case "state" -> {}
                case "mode" -> {
                    mode = args[1];
                    origin = actor = hitter = "-";
                    slimes = fish = hits = attempts = deaths = 0;
                    deathPoint = null;
                    hp = y = 0;
                    impact = "-";
                    pig = null;
                    // Packet-test clients do not integrate velocity between casts.
                    var runner = Bukkit.getPlayerExact("EffectRunner");
                    if (runner != null && !runner.isDead()) runner.setVelocity(new org.bukkit.util.Vector());
                    blasts = knocks = bukkit = levers = targets = blocks = pushed = attributed = 0;
                    vetoed.clear();
                    changes.clear();
                    released.clear();
                }
                case "limit" -> {
                    var world = ((Player)sender).getWorld();
                    int cap = Integer.parseInt(args[1]);
                    require(world.setGameRule(GameRule.MAX_ENTITY_CRAMMING, cap), "limit-set");
                    require(world.getGameRuleValue(GameRule.MAX_ENTITY_CRAMMING) == cap, "limit-read");
                }
                case "swarm" -> {
                    var console = Bukkit.getConsoleSender();
                    for (int index = 0; index < 160; index++) {
                        require(Bukkit.dispatchCommand(console, "summon cow 11.5 152 -3.5"), "summon");
                    }
                }
                case "hurt" -> {
                    var target = Bukkit.getPlayerExact("EffectRunner");
                    target.setHealth(20);
                    int total = Integer.parseInt(args[1]);
                    for (; attempts < total && fish == 0; attempts++) target.damage(.05);
                    hp = target.getHealth();
                }
                default -> throw new IllegalArgumentException("Unknown action");
            }
            sender.sendMessage(state());
        } catch (Throwable failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
