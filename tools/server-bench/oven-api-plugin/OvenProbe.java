package probe;

import com.destroystokyo.paper.event.player.PlayerPickupExperienceEvent;
import io.papermc.paper.datacomponent.DataComponentTypes;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.block.BlastFurnace;
import org.bukkit.block.Block;
import org.bukkit.block.BrewingStand;
import org.bukkit.block.Furnace;
import org.bukkit.block.Smoker;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.inventory.BlastingRecipe;
import org.bukkit.inventory.CampfireRecipe;
import org.bukkit.inventory.CookingRecipe;
import org.bukkit.inventory.FurnaceRecipe;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.SmokingRecipe;
import org.bukkit.inventory.recipe.CookingBookCategory;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionType;

/** Loaded by a real host. No Astrium internals are on the compiler's classpath. */
@SuppressWarnings({"deprecation","removal"})
public final class OvenProbe extends JavaPlugin implements Listener {
    private record Batch(int x, Material block, String key, Class<?> recipe, Material input,
                         Material output, int amount, int previous, int ticks, double speed) {
        NamespacedKey id() { return NamespacedKey.minecraft(key); }
        int total() { return amount + previous; }
        int period() { return (int)Math.ceil(ticks / speed); }
    }

    // Each final recipe count gives an integral payout even though none of
    // the inputs has an integral value. Extraction count is deliberately different.
    private static final Batch[] BATCHES = {
        new Batch(2,Material.FURNACE,"iron_ingot_from_smelting_raw_iron",FurnaceRecipe.class,
                Material.RAW_IRON,Material.IRON_INGOT,2,8,200,4.0),
        new Batch(4,Material.BLAST_FURNACE,"iron_nugget_from_blasting",BlastingRecipe.class,
                Material.IRON_SWORD,Material.IRON_NUGGET,1,9,100,2.5),
        new Batch(6,Material.SMOKER,"cooked_beef_from_smoking",SmokingRecipe.class,
                Material.BEEF,Material.COOKED_BEEF,2,18,100,2.0)
    };

    private static final Batch PAUSED = new Batch(3,Material.FURNACE,"glass",FurnaceRecipe.class,
            Material.RED_SAND,Material.GLASS,1,0,200,3.0);

    private static final Batch FAST = new Batch(7,Material.FURNACE,"sponge",FurnaceRecipe.class,
            Material.WET_SPONGE,Material.SPONGE,1,0,200,200.0);

    private static final Set<Material> IRON = EnumSet.of(
            Material.IRON_PICKAXE,Material.IRON_SHOVEL,Material.IRON_AXE,Material.IRON_HOE,
            Material.IRON_SWORD,Material.IRON_SPEAR,Material.IRON_HELMET,Material.IRON_CHESTPLATE,
            Material.IRON_LEGGINGS,Material.IRON_BOOTS,Material.IRON_HORSE_ARMOR,
            Material.IRON_NAUTILUS_ARMOR,Material.CHAINMAIL_HELMET,Material.CHAINMAIL_CHESTPLATE,
            Material.CHAINMAIL_LEGGINGS,Material.CHAINMAIL_BOOTS);
    private int checks, held, paid, gained;
    private boolean release;
    private UUID owner;
    private String pickupFault;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this,this); }

    private void check(boolean ok,String what) {
        ++checks;
        if (!ok) throw new AssertionError(what);
    }

    private void reject(Runnable action,String what) {
        try { action.run(); }
        catch (IllegalArgumentException expected) { check(true,what); return; }
        throw new AssertionError("accepted " + what);
    }

    private static boolean empty(ItemStack stack) {
        return stack == null || stack.getType().isAir() || stack.getAmount() == 0;
    }

    private void item(ItemStack value,Material expected,int count) {
        if (count == 0) check(empty(value),"expected empty, got " + value);
        else check(!empty(value) && value.getType() == expected && value.getAmount() == count,
                "expected " + expected + "*" + count + ", got " + value);
    }

    private CookingRecipe<?> recipe(String id,Class<?> type) {
        var key = NamespacedKey.minecraft(id);
        var raw = Bukkit.getRecipe(key);
        check(type.isInstance(raw),id + " type " + (raw == null ? "null" : raw.getClass()));
        var row = (CookingRecipe<?>)raw;
        check(key.equals(row.getKey()),id + " key");
        return row;
    }

    private void inspect(String id,Class<?> type,Set<Material> inputs,Material result,
                         int duration,float xp,String group,CookingBookCategory category) {
        var r = recipe(id,type);
        check(r.getCookingTime() == duration,id + " ticks " + r.getCookingTime());
        check(Math.abs(r.getExperience()-xp) < .00001f,id + " xp " + r.getExperience());
        check(group.equals(r.getGroup()),id + " group " + r.getGroup());
        check(r.getCategory() == category,id + " category " + r.getCategory());
        item(r.getResult(),result,1);
        var output = r.getResult();
        output.setAmount(7);
        item(r.getResult(),result,1);
        check(inputs.contains(r.getInput().getType()),id + " default input");
        var input = r.getInputChoice();
        check(input instanceof RecipeChoice.MaterialChoice,id + " input class " + input.getClass());
        var choices = ((RecipeChoice.MaterialChoice)input).getChoices();
        check(choices.size() == inputs.size() && inputs.containsAll(choices),id + " candidates " + choices);
        for (var choice : inputs) check(input.test(new ItemStack(choice)),id + " missing " + choice);
        check(!input.test(new ItemStack(Material.DIAMOND_SWORD)),id + " accepted wrong metal");
        long found = Bukkit.getRecipesFor(new ItemStack(result)).stream()
                .filter(other -> type.isInstance(other) && ((CookingRecipe<?>)other).getKey().equals(r.getKey()))
                .count();
        check(found == 1,id + " result index count " + found);
    }

    // These constructors have distinct JVM descriptors. Using the real Paper
    // classpath catches, for example, a Collection overload standing in for List.
    private void choices() {
        var sword = new ItemStack(Material.IRON_SWORD);
        var iron = new RecipeChoice.MaterialChoice(Material.IRON_SWORD);
        check(iron.getChoices().equals(List.of(Material.IRON_SWORD)) && iron.test(sword),"one material");
        var pair = List.of(Material.RED_SAND,Material.SAND);
        var sand = new RecipeChoice.MaterialChoice(pair);
        var sandCopy = sand.clone();
        check(sand.getChoices().equals(pair) && sand.getItemStack().getType() == pair.get(0),"material order");
        check(sand.equals(new RecipeChoice.MaterialChoice(Material.RED_SAND,Material.SAND)),"material varargs");
        check(sandCopy != sand && sandCopy.equals(sand) && sand.hashCode() == sandCopy.hashCode(),
                "material clone");
        var tag = new RecipeChoice.MaterialChoice(Tag.ITEMS_SMELTS_TO_GLASS);
        check(tag.getChoices().size() == 2 && tag.getChoices().containsAll(pair),"material tag");
        check(tag.test(new ItemStack(Material.RED_SAND)) && !tag.test(sword),"tag predicate");

        var exact = new RecipeChoice.ExactChoice(sword);
        check(exact.test(sword) && !exact.test(new ItemStack(Material.DIAMOND_SWORD)),"one exact item");
        var raw = new ItemStack(Material.RAW_IRON);
        var list = new RecipeChoice.ExactChoice(List.of(sword,raw));
        var clone = list.clone();
        check(list.getChoices().equals(List.of(sword,raw)) && list.test(raw),"exact order");
        check(list.equals(new RecipeChoice.ExactChoice(sword,raw)),"exact varargs");
        check(clone != list && clone.equals(list) && list.hashCode() == clone.hashCode(),"exact clone");
        var display = clone.getItemStack();
        display.setAmount(5);
        item(list.getItemStack(),Material.IRON_SWORD,1);
        reject(() -> new RecipeChoice.MaterialChoice(List.of()),"empty material list");
        reject(() -> new RecipeChoice.ExactChoice(List.of()),"empty exact list");
    }

    private void recipes() {
        choices();
        var misc = CookingBookCategory.MISC;
        var food = CookingBookCategory.FOOD;
        inspect("iron_nugget_from_smelting",FurnaceRecipe.class,IRON,Material.IRON_NUGGET,200,.1f,"",misc);
        inspect("iron_nugget_from_blasting",BlastingRecipe.class,IRON,Material.IRON_NUGGET,100,.1f,"",misc);
        inspect("iron_ingot_from_smelting_raw_iron",FurnaceRecipe.class,Set.of(Material.RAW_IRON),
                Material.IRON_INGOT,200,.7f,"iron_ingot",misc);
        inspect("iron_ingot_from_blasting_raw_iron",BlastingRecipe.class,Set.of(Material.RAW_IRON),
                Material.IRON_INGOT,100,.7f,"iron_ingot",misc);
        inspect("glass",FurnaceRecipe.class,Set.of(Material.SAND,Material.RED_SAND),Material.GLASS,
                200,.1f,"",CookingBookCategory.BLOCKS);
        inspect("cooked_beef",FurnaceRecipe.class,Set.of(Material.BEEF),Material.COOKED_BEEF,200,.35f,"",food);
        inspect("cooked_beef_from_smoking",SmokingRecipe.class,Set.of(Material.BEEF),
                Material.COOKED_BEEF,100,.35f,"",food);
        inspect("cooked_beef_from_campfire_cooking",CampfireRecipe.class,Set.of(Material.BEEF),
                Material.COOKED_BEEF,600,.35f,"",food);
    }

    private Block block(Player p,int x) { return p.getWorld().getBlockAt(x,221,2); }

    private Furnace oven(Player p,Batch b) {
        var oven = (Furnace)block(p,b.x).getState();
        check(oven.getType() == b.block,"bad block " + b.block);
        check((oven instanceof Smoker) == (b.block == Material.SMOKER),"smoker type");
        check((oven instanceof BlastFurnace) == (b.block == Material.BLAST_FURNACE),"blast type");
        return oven;
    }

    private void history(Furnace f,Batch b,int expected) {
        check(f.hasRecipeUsedCount(b.id()) == (expected > 0),b.key + " presence");
        check(f.getRecipeUsedCount(b.id()) == expected,b.key + " count " + f.getRecipeUsedCount(b.id()));
        var map = f.getRecipesUsed();
        check(map.size() == (expected == 0 ? 0 : 1),b.key + " size " + map);
        if (expected != 0) {
            var entry = map.entrySet().iterator().next();
            check(b.recipe.isInstance(entry.getKey()) && entry.getKey().getKey().equals(b.id()),
                    b.key + " mapped recipe");
            check(entry.getValue() == expected,b.key + " mapped count");
            check(entry.getKey().getCookingTime() == b.ticks,b.key + " registry duration mutated");
        }
        check(f.getRecipeUsedCount(NamespacedKey.minecraft("unknown_probe")) == 0,"unknown count");
    }

    private void stage(Player p,Batch b) {
        var f = oven(p,b);
        var current = recipe(b.key,b.recipe);
        check(f.getCookSpeedMultiplier() == 1.0,"default speed");
        check(f.getInventory().canSmelt(new ItemStack(b.input)),b.key + " rejected ingredient");
        check(f.getInventory().canSmelt(new ItemStack(Material.IRON_SWORD)) != (f instanceof Smoker),
                b.key + " accepted wrong item family");
        history(f,b,0);
        reject(() -> f.setCookSpeedMultiplier(-.1),"negative speed");
        reject(() -> f.setCookSpeedMultiplier(200.01),"excessive speed");
        reject(() -> f.setCookSpeedMultiplier(Double.NaN),"NaN speed");
        reject(() -> f.setCookSpeedMultiplier(Double.POSITIVE_INFINITY),"infinite speed");
        for (double value : new double[]{0,200}) {
            f.setCookSpeedMultiplier(value);
            check(f.getCookSpeedMultiplier() == value,"speed boundary");
        }
        f.setRecipeUsedCount(current,3);
        history(f,b,3);
        var old = f.getRecipesUsed();
        f.setRecipeUsedCount(current,0);
        history(f,b,0);
        check(old.values().iterator().next() == 3,"history view aliased");
        try {
            old.clear();
            throw new AssertionError("mutable recipe history");
        } catch (UnsupportedOperationException expected) { check(true,"immutable history"); }
        f.setRecipeUsedCount(current,3);
        f.setRecipeUsedCount(current,-1);
        history(f,b,0);
        var missing = new FurnaceRecipe(NamespacedKey.minecraft("unregistered_oven_probe"),
                new ItemStack(Material.IRON_INGOT),Material.RAW_IRON,1,200);
        reject(() -> f.setRecipeUsedCount(missing,1),"unknown recipe key");

        var extra = recipe("glass",FurnaceRecipe.class);
        f.setRecipesUsed(Map.of(extra,1,current,2));
        check(f.getRecipesUsed().size() == 2 && f.getRecipeUsedCount(extra.getKey()) == 1,"two recipes");
        var replacement = new LinkedHashMap<CookingRecipe<?>,Integer>();
        replacement.put(current,b.previous - 1);
        f.setRecipesUsed(replacement);
        replacement.clear();
        check(!f.hasRecipeUsedCount(extra.getKey()),"stale recipe after replacement");
        history(f,b,b.previous - 1);
        f.getSnapshotInventory().setSmelting(new ItemStack(b.input,b.amount));
        f.setCookSpeedMultiplier(b.speed);
        check(f.getCookSpeedMultiplier() == b.speed,"snapshot speed");
        check(f.getCookTimeTotal() == b.period(),b.key + " period " + f.getCookTimeTotal());
        var before = oven(p,b);
        check(before.getCookSpeedMultiplier() == 1,"premature speed change");
        history(before,b,0);
        item(before.getInventory().getSmelting(),b.input,0);
        check(f.update(),"snapshot update");
        var published = oven(p,b);
        check(published.getCookSpeedMultiplier() == b.speed,"published speed");
        history(published,b,b.previous - 1);
        // Exercise a standalone ledger edit. The omitted inventory and timer
        // fields must retain the values from the first snapshot update.
        published.setRecipeUsedCount(current,b.previous);
        check(published.update(),"single recipe update");
        published = oven(p,b);
        check(published.getCookTimeTotal() == b.period(),"history changed timer");
        history(published,b,b.previous);
        item(published.getInventory().getSmelting(),b.input,b.amount);
        item(published.getInventory().getFuel(),Material.COAL,0);
        item(published.getInventory().getResult(),b.output,0);
    }

    private Furnace paused(Player p,boolean initialize) {
        var f = oven(p,PAUSED);
        if (initialize) {
            var inventory = f.getSnapshotInventory();
            inventory.setSmelting(new ItemStack(PAUSED.input));
            inventory.setFuel(new ItemStack(Material.COAL));
            f.setCookSpeedMultiplier(0);
            check(f.update(),"pause update");
            f = oven(p,PAUSED);
        }
        check(f.getCookSpeedMultiplier() == 0,"lost pause");
        check(f.getBurnTime() == 0 && f.getCookTime() == 0,"paused furnace ran");
        history(f,PAUSED,0);
        item(f.getInventory().getSmelting(),PAUSED.input,1);
        item(f.getInventory().getFuel(),Material.COAL,1);
        item(f.getInventory().getResult(),PAUSED.output,0);
        return f;
    }

    private void brew(Player p,boolean init) {
        var stand = (BrewingStand)block(p,8).getState();
        if (init) {
            check(stand.getRecipeBrewTime() == 400,"default brew length");
            var snapshot = stand;
            reject(() -> snapshot.setRecipeBrewTime(0),"zero brew length");
            reject(() -> snapshot.setRecipeBrewTime(-1),"negative brew length");
            reject(() -> snapshot.setRecipeBrewTime(32768),"oversize brew length");
            stand.setRecipeBrewTime(32767);
            check(stand.getRecipeBrewTime() == 32767,"maximum persisted brew length");
            stand.setRecipeBrewTime(137);
            stand.setFuelLevel(11);
            check(stand.getRecipeBrewTime() == 137,"staged brew length");
            check(((BrewingStand)block(p,8).getState()).getRecipeBrewTime() == 400,"premature brew length");
            check(stand.update(),"stand update");
            stand = (BrewingStand)block(p,8).getState();
        }
        check(stand.getRecipeBrewTime() == 137 && stand.getBrewingTime() == 0,"stand time");
        check(stand.getFuelLevel() == 11,"stand fuel");
    }

    private void potion(BrewingStand stand,PotionType expected) {
        var stack = stand.getSnapshotInventory().getItem(0);
        item(stack,Material.POTION,1);
        var value = stack.getData(DataComponentTypes.POTION_CONTENTS);
        check(value != null && value.potion() == expected,"expected " + expected + ", got " + value);
    }

    private void swap(Player p) {
        var stand = (BrewingStand)block(p,8).getState();
        int left = stand.getBrewingTime();
        check(0 < left && left <= 100 && stand.getFuelLevel() == 10,"wrong swap phase " + left);
        potion(stand,PotionType.WATER);
        item(stand.getSnapshotInventory().getIngredient(),Material.SUGAR,1);
        stand.getInventory().setIngredient(new ItemStack(Material.NETHER_WART));
        item(stand.getInventory().getIngredient(),Material.NETHER_WART,1);
    }

    private void fast(Player p) {
        // One tick for each recipe. Swapping a wet sponge in a lava-fired
        // furnace must preserve both the mixed output and the bucket remainder.
        var f = oven(p,FAST);
        var inventory = f.getSnapshotInventory();
        inventory.setSmelting(new ItemStack(FAST.input));
        inventory.setFuel(new ItemStack(Material.LAVA_BUCKET));
        f.setCookSpeedMultiplier(FAST.speed);
        check(f.getCookTimeTotal() == 1 && f.update(),"single-tick furnace update");
        var stand = (BrewingStand)block(p,8).getState();
        potion(stand,PotionType.AWKWARD);
        stand.setRecipeBrewTime(1);
        stand.getSnapshotInventory().setIngredient(new ItemStack(Material.SUGAR));
        check(stand.getRecipeBrewTime() == 1 && stand.update(),"single-tick brewer update");
    }

    private void finished(Player p) {
        state(p,FAST,false);
        var f = oven(p,FAST);
        check(f.getCookTimeTotal() == 1 && f.getCookTime() == 0,"single-tick furnace result");
        item(f.getInventory().getFuel(),Material.WATER_BUCKET,1);
        var stand = (BrewingStand)block(p,8).getState();
        check(stand.getRecipeBrewTime() == 1 && stand.getBrewingTime() == 0,"single-tick brewer result");
        check(stand.getFuelLevel() == 8,"one fuel cost per initiated batch");
        item(stand.getInventory().getIngredient(),Material.SUGAR,0);
        potion(stand,PotionType.SWIFTNESS);
        rewards(p,15);
    }

    private void state(Player p,Batch b,boolean emptied) {
        var f = oven(p,b);
        check(f.getCookSpeedMultiplier() == b.speed,b.key + " speed after tick");
        history(f,b,emptied ? 0 : b.total());
        var inv = f.getInventory();
        item(inv.getSmelting(),b.input,0);
        item(inv.getResult(),b.output,emptied ? 0 : b.amount);
        item(f.getSnapshotInventory().getResult(),b.output,emptied ? 0 : b.amount);
    }

    private int progress(Player p) {
        int done = 0;
        for (var b : BATCHES) {
            var f = oven(p,b);
            check(f.getCookSpeedMultiplier() == b.speed,b.key + " lost speed");
            int made = f.getRecipeUsedCount(b.id()) - b.previous;
            check(made >= 0 && made <= b.amount,b.key + " intermediate count " + made);
            item(f.getSnapshotInventory().getResult(),b.output,made);
            item(f.getSnapshotInventory().getSmelting(),b.input,b.amount-made);
            if (made == b.amount) ++done;
            else if (f.getCookTime() > 0) {
                check(f.getCookTimeTotal() == b.period(),b.key+" active period " + f.getCookTimeTotal());
                check(f.getCookTime() < b.period() && f.getBurnTime() > 0,b.key + " active timers");
            }
        }
        return done;
    }

    @EventHandler public void collect(PlayerPickupExperienceEvent event) {
        var orb = event.getExperienceOrb();
        if (!Bukkit.isPrimaryThread() || orb.getSpawnReason() != ExperienceOrb.SpawnReason.FURNACE ||
                !event.getPlayer().getUniqueId().equals(owner) || orb.getExperience() <= 0) {
            pickupFault = "pickup " + event.getPlayer().getName() + " source " + orb.getSpawnReason();
        }
        if (!release) {
            ++held;
            event.setCancelled(true);
        } else {
            ++paid;
            gained += orb.getExperience();
        }
    }

    private void rewards(Player p,int xp) {
        check(p.getTotalExperience() == xp,"total " + p.getTotalExperience() + " wanted " + xp);
        var contents = new HashMap<Material,Integer>();
        for (var item : p.getInventory().getStorageContents())
            if (!empty(item)) contents.merge(item.getType(),item.getAmount(),Integer::sum);
        for (var batch : BATCHES) {
            check(contents.getOrDefault(batch.output,0) == batch.amount,batch.key + " stored " + contents);
        }
    }

    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        if (!(sender instanceof Player p) || !p.isOp()) return false;
        try {
            checks = 0;
            owner = p.getUniqueId();
            check(Bukkit.isPrimaryThread(),"async");
            check(pickupFault == null,pickupFault);
            String extra = "";
            switch (args[0]) {
                case "recipes" -> recipes();
                case "stage" -> {
                    p.getInventory().clear();
                    p.setExperienceLevelAndProgress(0);
                    p.setTotalExperience(0);
                    p.updateInventory();
                    for (var b : BATCHES) stage(p,b);
                    paused(p,true);
                    brew(p,true);
                }
                case "ignite" -> {
                    for (var b : BATCHES) {
                        var f = oven(p,b);
                        history(f,b,b.previous);
                        f.getInventory().setFuel(new ItemStack(Material.COAL));
                    }
                }
                case "progress" -> extra = " done=" + progress(p);
                case "cooked", "cleared" -> {
                    for (var b : BATCHES) state(p,b,args[0].equals("cleared"));
                    paused(p,false);
                    brew(p,false);
                    if (args[0].equals("cleared")) rewards(p,15);
                    else check(p.getTotalExperience() == 0,"premature reward");
                }
                case "resume" -> {
                    var f = paused(p,false);
                    f.setCookSpeedMultiplier(PAUSED.speed);
                    check(f.getCookTimeTotal() == PAUSED.period(),"nonintegral duration");
                    check(f.update(),"resume update");
                    check(oven(p,PAUSED).getCookTimeTotal() == 67,"resumed timer");
                }
                case "swap" -> swap(p);
                case "fast" -> fast(p);
                case "finished" -> finished(p);
                case "brewed" -> {
                    state(p,PAUSED,false);
                    var stand = (BrewingStand)block(p,8).getState();
                    check(stand.getRecipeBrewTime() == 137 && stand.getBrewingTime() == 0,"brew time reset");
                    check(stand.getFuelLevel() == 9,"wrong brew cost after swap");
                    potion(stand,PotionType.AWKWARD);
                    item(stand.getSnapshotInventory().getIngredient(),Material.NETHER_WART,0);
                    item(stand.getInventory().getItem(0),Material.POTION,1);
                    rewards(p,15);
                }
                case "hold" -> {
                    release = false;
                    held = paid = gained = 0;
                    state(p,BATCHES[Integer.parseInt(args[1])],false);
                }
                case "pack", "unpack" -> {
                    var inventory = p.getInventory();
                    if (args[0].equals("pack")) {
                        for (var slot : inventory.getStorageContents()) check(empty(slot),"non-empty before pack");
                        for (int i=0; i<36; ++i) inventory.setItem(i,new ItemStack(Material.COBBLESTONE,64));
                    } else {
                        for (var slot : inventory.getStorageContents()) item(slot,Material.COBBLESTONE,64);
                        inventory.clear();
                    }
                    p.updateInventory();
                }
                case "blocked" -> {
                    state(p,BATCHES[Integer.parseInt(args[1])],false);
                    check(held == 0 && paid == 0 && gained == 0,"premature pickup");
                    check(p.getTotalExperience() == Integer.parseInt(args[2]),"XP leaked from rejected transfer");
                }
                case "release" -> {
                    state(p,BATCHES[Integer.parseInt(args[1])],true);
                    check(p.getTotalExperience() == Integer.parseInt(args[2]),"premature XP");
                    check(held > 0 && paid == 0,"pickup not deferred");
                    release = true;
                }
                case "status" -> extra = " held=" + held + " paid=" + paid + " xp=" + gained;
                case "settled" -> {
                    state(p,BATCHES[Integer.parseInt(args[1])],true);
                    check(paid > 0 && gained == Integer.parseInt(args[2]),"paid " + gained);
                    check(p.getTotalExperience() == Integer.parseInt(args[3]),"XP after payout");
                }
                default -> throw new IllegalArgumentException(args[0]);
            }
            p.sendMessage("OVEN " + args[0] + " ok " + checks + extra);
        } catch (Throwable error) {
            error.printStackTrace();
            p.sendMessage("PROBE ERROR " + error);
        }
        return true;
    }
}
