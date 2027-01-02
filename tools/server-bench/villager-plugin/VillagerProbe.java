package probe;

import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.UUID;
import com.destroystokyo.paper.entity.villager.ReputationType;
import org.bukkit.Location;
import org.bukkit.entity.memory.MemoryKey;
import org.bukkit.Bukkit;
import org.bukkit.Registry;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.VillagerCareerChangeEvent;
import org.bukkit.event.entity.VillagerReplenishTradeEvent;
import org.bukkit.plugin.java.JavaPlugin;

@SuppressWarnings({"deprecation","removal"})
public final class VillagerProbe extends JavaPlugin implements Listener {
    private String mode = "-", reason = "-", error = "-";
    private int careers, births, vetoes, refills;
    private boolean trades, trust;
    private Villager cancelled;
    private UUID chosen;

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this,this);
        if (java.nio.file.Files.isRegularFile(java.nio.file.Path.of("veto-first.flag"))) mode="first";
    }

    private void require(boolean ok,String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    @EventHandler public void spawn(CreatureSpawnEvent event) {
        if (!(event.getEntity() instanceof Villager v)) return;
        try {
            require(Bukkit.isPrimaryThread() && !v.isValid(),"pending");
            require(v.getVillagerLevel() == 1 && v.getVillagerType() != null && v.getProfession() != null,"initial");
            ++births;
            reason = event.getSpawnReason().name();
            if (mode.equals("reject") || mode.equals("first") && births == 1) {
                v.setVillagerExperience(211);
                cancelled = v;
                ++vetoes;
                event.setCancelled(true);
            } else if (mode.equals("pending")) {
                v.setProfession(Villager.Profession.ARMORER);
                v.setVillagerType(Villager.Type.TAIGA);
                v.setVillagerLevel(4);
            }
        } catch (Throwable failure) {
            error = failure.getClass().getSimpleName();
            failure.printStackTrace();
        }
    }

    @EventHandler public void career(VillagerCareerChangeEvent event) {
        ++careers;
        reason = event.getReason().name();
        if (!Bukkit.isPrimaryThread() || !event.getEntity().isValid()) error = "career";
        if (mode.equals("cancel")) event.setCancelled(true);
        if (mode.equals("replace")) event.setProfession(Villager.Profession.BUTCHER);
        if (mode.equals("changed")) event.getEntity().setVillagerExperience(31);
        if (mode.equals("remove")) event.getEntity().getWorld().getBlockAt(1,151,0)
                .setType(org.bukkit.Material.AIR,false);
    }

    @EventHandler public void restock(VillagerReplenishTradeEvent event) {
        ++refills;
        if (!Bukkit.isPrimaryThread() || !event.getEntity().isValid() || event.getRecipe().getUses()<=0)
            error="refill";
        if (mode.equals("deny")) event.setCancelled(true);
    }

    private static String point(Villager actor,MemoryKey<Location> key) {
        Location value=actor.getMemory(key);
        if (value==null) return "-";
        if (value.getWorld()!=actor.getWorld()) throw new AssertionError("wrong-site-world");
        String text=value.getBlockX()+","+value.getBlockY()+","+value.getBlockZ();
        value.setY(-500);
        if (actor.getMemory(key).getY()==-500) throw new AssertionError("memory-alias");
        return text;
    }

    private void registries() {
        require(MemoryKey.values().size()==46,"memory-count");
        require(MemoryKey.HOME.getMemoryClass()==Location.class,"memory-value");
        for (var key : MemoryKey.values()) {
            require(key==MemoryKey.getByKey(key.getKey()),"memory-key");
            require(key==Registry.MEMORY_MODULE_TYPE.get(key.getKey()),"memory-registry");
        }
        require(Bukkit.getRegistry(Villager.Profession.class) == Registry.VILLAGER_PROFESSION, "job-registry");
        require(Bukkit.getRegistry(Villager.Type.class) == Registry.VILLAGER_TYPE, "type-registry");
        require(Villager.Profession.values().length == 15 && Villager.Type.values().length == 7, "counts");
        for (var value : Villager.Profession.values()) {
            require(value == Registry.VILLAGER_PROFESSION.get(value.getKey()),"job-identity");
            require(value == Villager.Profession.valueOf(value.name()),"job-name");
            require(value.translationKey().endsWith("." + value.getKey().getKey()),"job-translation");
        }
        for (var value : Villager.Type.values()) {
            require(value == Registry.VILLAGER_TYPE.get(value.getKey()),"type-identity");
            require(value == Villager.Type.valueOf(value.name()),"type-name");
        }
    }

    private static void invalid(Runnable operation) {
        try { operation.run(); }
        catch (IllegalArgumentException expected) { return; }
        throw new IllegalStateException("invalid mutation accepted");
    }

    // No additional implementation dependencies at compile time. This part
    // separately tests the host's internal optimistic merchant bridge.
    private void book(Villager v, boolean create) throws ReflectiveOperationException {
        var api = Class.forName("com.mcchajian.rt.entity.VillagerState");
        var read = api.getMethod("read",Villager.class);
        var bytes = api.getMethod("book");
        var apply = api.getMethod("apply",int.class,int.class,int.class,byte[].class);
        var state = read.invoke(null,v);
        byte[] pattern = new byte[262144];
        for (int n=0; n<pattern.length; ++n) pattern[n] = (byte)(n*37 + n/113);
        if (create) {
            var commit = api.getMethod("commit",int.class,int.class,int.class,byte[].class);
            var after = commit.invoke(state,4,78,1,pattern);
            require(after != null && Arrays.equals(pattern,(byte[])bytes.invoke(after)),"write");
            require((int)api.getMethod("experience").invoke(after) == 78, "atomic-result");
            require(commit.invoke(state,1,0,0,new byte[0]) == null, "stale-commit");
            require(bytes.invoke(state) == null,"stale-read");
            require(!(boolean)apply.invoke(state,2,1,0,new byte[0]),"stale-write");
            state = read.invoke(null,v);
            try {
                apply.invoke(state,1,0,0,new byte[262145]);
                throw new IllegalStateException("accepted-oversize");
            } catch (InvocationTargetException bad) {
                require(bad.getCause() instanceof IllegalArgumentException, "wrong-rejection");
            }
        }
        byte[] copy = (byte[])bytes.invoke(state);
        require(Arrays.equals(pattern,copy), "payload");
        copy[5] ^= 3;
        require(Arrays.equals(pattern,(byte[])bytes.invoke(state)), "payload-leak");
        if (!create) {
            require((boolean)apply.invoke(state,4,78,1,new byte[0]),"clear");
            require(((byte[])bytes.invoke(read.invoke(null,v))).length == 0, "cleared-length");
        }
    }

    private static void boundary(Villager v) {
        invalid(() -> v.setVillagerLevel(0));
        invalid(() -> v.setVillagerLevel(6));
        invalid(() -> v.setVillagerExperience(-1));
        invalid(() -> v.setRestocksToday(-1));
        invalid(() -> v.setProfession(null));
        invalid(() -> v.setVillagerType(null));
        invalid(() -> v.increaseLevel(Integer.MAX_VALUE));
        invalid(() -> v.addTrades(0));
    }

    @Override public boolean onCommand(CommandSender sender, Command ignored, String label, String[] args) {
        try {
            Player player = (Player)sender;
            var world = player.getWorld();
            var residents = world.getEntitiesByClass(Villager.class).stream()
                    .sorted(Comparator.comparingDouble(v -> v.getLocation().distanceSquared(player.getLocation()))).toList();
            if (args[0].equals("pick")) chosen = args[1].equals("-") ? null : UUID.fromString(args[1]);
            var v = chosen == null ? residents.isEmpty() ? null : residents.getFirst() : (Villager)world.getEntity(chosen);
            switch (args[0]) {
                case "state","pick" -> {}
                case "farm" -> {
                    require(world.getBlockAt(6,89,-9).getType().name().equals("RED_BED"),"bed");
                    require(world.getBlockAt(8,89,-10).getType().name().equals("RED_BED"),"bed-2");
                    require(world.getBlockAt(6,89,-8).getType().name().equals("COMPOSTER"),"composter");
                    require(world.getBlockAt(7,89,-11).getType().isAir(),"entrance");
                    require(world.getBlockAt(10,89,-11).getType().name().equals("WHEAT"),"wheat");
                    require(world.getBlockAt(11,89,-11).getType().name().equals("CARROTS"),"carrots");
                }
                case "registries" -> registries();
                case "mode" -> {
                    mode = args[1];
                    reason = "-";
                    careers = births = vetoes = refills = 0;
                }
                case "set" -> {
                    v.setVillagerType(Villager.Type.valueOf(args[1]));
                    v.setProfession(Villager.Profession.valueOf(args[2]));
                    v.setVillagerLevel(Integer.parseInt(args[3]));
                    v.setVillagerExperience(Integer.parseInt(args[4]));
                    v.setRestocksToday(Integer.parseInt(args[5]));
                }
                case "trust" -> {
                    trust=true;
                    if (args.length>1) {
                        var account=player.getUniqueId();
                        var score=v.getReputation(account);
                        score.setReputation(ReputationType.MAJOR_POSITIVE,Integer.parseInt(args[1]));
                        v.setReputation(account,score);
                    }
                }
                case "home","jobsite","candidate" -> {
                    var key=switch(args[0]) {
                        case "home" -> MemoryKey.HOME;
                        case "jobsite" -> MemoryKey.JOB_SITE;
                        default -> MemoryKey.POTENTIAL_JOB_SITE;
                    };
                    v.setMemory(key,args.length==1 ? null : new Location(world,
                            Double.parseDouble(args[1]),Double.parseDouble(args[2]),Double.parseDouble(args[3])));
                }
                case "badsite" -> {
                    invalid(() -> v.setMemory(MemoryKey.HOME,new Location(world,0,151,1)));
                    invalid(() -> v.setMemory(MemoryKey.HOME,new Location(world,Double.NaN,151,1)));
                    invalid(() -> v.setMemory(MemoryKey.HOME,new Location(world,33554445,151,1)));
                    invalid(() -> v.setMemory(MemoryKey.HOME,new Location(world,0,10000,1)));
                    invalid(() -> v.setMemory(MemoryKey.JOB_SITE,new Location(world,0,151,1)));
                    invalid(() -> v.setMemory(MemoryKey.POTENTIAL_JOB_SITE,new Location(world,0,151,1)));
                }
                case "trading" -> {
                    var api = Class.forName("com.mcchajian.rt.entity.VillagerState");
                    require((boolean)api.getMethod("trading",Villager.class,int.class)
                            .invoke(null,v,Boolean.parseBoolean(args[1]) ? player.getEntityId() : 0),"trading");
                }
                case "shake" -> v.shakeHead();
                case "invalid" -> boundary(v);
                case "use" -> {
                    trades=true;
                    require(v.getRecipeCount()>0,"no-offers");
                    var recipe=new org.bukkit.inventory.MerchantRecipe(v.getRecipe(0));
                    recipe.setUses(1);
                    v.setRecipe(0,recipe);
                }
                case "trades" -> trades=true;
                case "book" -> book(v,true);
                case "verify" -> book(v,false);
                default -> throw new IllegalArgumentException("Unknown action");
            }
            if (cancelled != null) {
                require(!cancelled.isValid() && world.getEntity(cancelled.getUniqueId()) == null, "stale-pending");
                try {
                    cancelled.setVillagerLevel(2);
                    throw new AssertionError("stale-edit");
                } catch (IllegalStateException expected) { }
            }
            if (v != null) {
                require(v.isValid() && world.getEntity(v.getUniqueId()) == v, "world-uuid");
                require(Bukkit.getEntity(v.getUniqueId()) == v,"server-uuid");
            }
            String summary = residents.stream().map(e -> e.getUniqueId()+"~"+e.getProfession().name())
                    .collect(java.util.stream.Collectors.joining(","));
            sender.sendMessage("VP residents="+summary+" mode="+mode+" count="+residents.size()+" reason="+reason+
                    " births="+births+" veto="+vetoes+" careers="+careers+" error="+error+
                    (trust && v!=null ? " trust="+v.getReputation(player.getUniqueId()).getReputation(ReputationType.MAJOR_POSITIVE)
                        +" prices="+v.getRecipeCount() : "")+
                    (v!=null ? " home="+point(v,MemoryKey.HOME)+" site="+point(v,MemoryKey.JOB_SITE)+
                            " pending="+point(v,MemoryKey.POTENTIAL_JOB_SITE) : "")+
                    " refills="+refills+(trades && v!=null && v.getRecipeCount()>0
                            ? " uses="+v.getRecipe(0).getUses()+" offers="+v.getRecipeCount() : "")+
                    (v == null ? " wire=-" : " wire="+v.getEntityId()+" uuid="+v.getUniqueId()+
                    " x="+v.getLocation().getX()+" y="+v.getLocation().getY()+" z="+v.getLocation().getZ()+
                    " origin="+v.getEntitySpawnReason().name()+" kind="+v.getVillagerType().name()+
                    " job="+v.getProfession().name()+" level="+v.getVillagerLevel()+" xp="+v.getVillagerExperience()+
                    " stocks="+v.getRestocksToday())+" end");
        } catch (Throwable error) {
            error.printStackTrace();
            sender.sendMessage("VP error="+error.getClass().getSimpleName()+" end");
        }
        return true;
    }
}
