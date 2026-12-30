package probe;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import net.kyori.adventure.key.Key;
import org.bukkit.Bukkit;
import org.bukkit.FeatureFlag;
import org.bukkit.GameRule;
import org.bukkit.GameRules;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

/** Compile only against Paper. No runtime-specific class references in the plugin. */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation", "removal"})
public final class GameRuleProbe extends JavaPlugin {
    private static void check(boolean ok, Object label) {
        if (!ok) throw new AssertionError(label);
    }

    private static <T extends Keyed> int roundTrip(Registry<T> registry) {
        check(registry.size() > 0, registry);
        int n = 0;
        for (T entry : registry) {
            var id = registry.getKeyOrThrow(entry);
            check(entry.getKey().equals(id), id);
            check(registry.getOrThrow(id) == entry, id);
            check(registry.get(Key.key(id.asString())) == entry, id);
            check(registry.getOrThrow(entry.key()) == entry, id);
            n++;
        }
        check(n == registry.size() && n == registry.stream().count()
                && n == registry.keyStream().distinct().count(), registry);
        return n;
    }

    private static int registries() {
        var access = RegistryAccess.registryAccess();
        check(access.getRegistry(RegistryKey.GAME_RULE) == Registry.GAME_RULE, "by key");
        check((Object) access.getRegistry(GameRule.class) == Registry.GAME_RULE, "by class");
        check(access.getRegistry(RegistryKey.BIOME) == Registry.BIOME, "biome");
        check(Registry.MATERIAL.match("Oak Log") == Material.OAK_LOG, "material");
        check(Registry.GAME_RULE.match("keep inventory") == GameRules.KEEP_INVENTORY, "rule");
        check(Registry.GAME_RULE.get(RegistryKey.GAME_RULE.typedKey("keep_inventory"))
                == GameRule.KEEP_INVENTORY, "typed");
        check(Registry.GAME_RULE.get(NamespacedKey.minecraft("missing_rule")) == null, "missing");
        try {
            Registry.GAME_RULE.getOrThrow(Key.key("missing_rule"));
            throw new AssertionError("missing key accepted");
        } catch (NoSuchElementException expected) { }
        var forest = RegistryKey.BIOME.tagKey("is_forest");
        check(Registry.BIOME.hasTag(forest), "forest tag");
        check(Registry.BIOME.getTag(forest).contains(RegistryKey.BIOME.typedKey("forest")), "forest member");
        check(Registry.BIOME.getTagValues(forest).contains(Biome.FOREST), "forest values");
        check(Registry.BIOME.getTags().size() == 68, "tag count");
        for (var tag : Registry.BIOME.getTags()) {
            check(tag.size() == tag.resolve(Registry.BIOME).size(), tag.tagKey());
        }
        int n = 0;
        for (var registry : List.<Registry<?>>of(Registry.GAME_RULE, Registry.MATERIAL,
                Registry.ENTITY_TYPE, Registry.ART, Registry.BIOME, Registry.ENCHANTMENT,
                Registry.ATTRIBUTE, Registry.PARTICLE_TYPE, Registry.MOB_EFFECT, Registry.POTION,
                Registry.TRIM_MATERIAL, Registry.TRIM_PATTERN, Registry.DAMAGE_TYPE, Registry.STATISTIC,
                Registry.BANNER_PATTERN, Registry.JUKEBOX_SONG)) {
            n += roundTrip(registry);
        }
        return n;
    }

    private static void rules(World w) {
        check(GameRule.values().length == 59 && Registry.GAME_RULE.size() == 59, "count");
        var copy = GameRule.values();
        copy[0] = null;
        check(GameRule.values()[0] != null, "defensive copy");
        check(GameRule.getByName("unknown") == null && GameRule.getByName("custom:pvp") == null,
                "unknown lookup");
        check(GameRules.ADVANCE_TIME == GameRule.DO_DAYLIGHT_CYCLE, "alias identity");
        check(GameRule.DO_MOB_LOOT == GameRules.MOB_DROPS, "mob alias");
        check(w.getGameRuleDefault(GameRule.DO_FIRE_TICK), "legacy fire default");
        check(!w.getGameRuleDefault(GameRule.ALLOW_FIRE_TICKS_AWAY_FROM_PLAYER), "away default");
        check(!w.getGameRuleDefault(GameRule.DISABLE_RAIDS), "inverted raids");
        check(w.getGameRuleDefault(GameRules.RAIDS), "raids default");
        check(w.getGameRuleDefault(GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER) == 128, "radius default");
        check(w.getGameRuleDefault(GameRules.MAX_BLOCK_MODIFICATIONS) == 32768, "block default");
        check(GameRules.MAX_MINECART_SPEED.requiredFeatures().equals(Set.of(FeatureFlag.MINECART_IMPROVEMENTS)),
                "minecart flag");
        check(!w.isEnabled(GameRules.MAX_MINECART_SPEED) && w.isEnabled(GameRules.PVP), "world flags");
        for (GameRule<?> rule : GameRule.values()) {
            check(rule.getName().equals(rule.getKey().toString()), rule);
            check(rule.translationKey().equals("gamerule.minecraft." + rule.getKey().getKey()), rule);
            check(GameRule.getByName(rule.getName()) == (Object) rule, rule);
            check(rule.getType().isInstance(w.getGameRuleDefault(rule)), rule);
            check(rule.getType().isInstance(w.getGameRuleValue(rule)), rule);
        }
    }

    public static void main(String[] args) throws Exception {
        // Deliberately enter these classes in a different order in three fresh JVMs.
        Class.forName(args[0]);
        System.out.println("[rules] API entries=" + registries());
        World world = (World) Class.forName("com.mcchajian.rt.bukkit.McWorld").getConstructor().newInstance();
        rules(world);
        System.out.println("[rules] cold start " + args[0] + " PASS");
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            World w = Bukkit.getWorlds().getFirst();
            var radius = GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER;
            switch (args[0]) {
                case "api" -> {
                    check((Object) Bukkit.getRegistry(GameRule.class) == Registry.GAME_RULE, "Bukkit");
                    rules(w);
                    int n = registries();
                    check(w.setGameRule(GameRule.ALLOW_FIRE_TICKS_AWAY_FROM_PLAYER, true), "away on");
                    check(w.getGameRuleValue(radius) == -1 && w.getGameRuleValue(GameRule.DO_FIRE_TICK), "unlimited");
                    check(w.setGameRule(GameRule.ALLOW_FIRE_TICKS_AWAY_FROM_PLAYER, false)
                            && w.getGameRuleValue(radius) == 128, "reset");
                    check(w.setGameRule(GameRule.DO_FIRE_TICK, false) && w.getGameRuleValue(radius) == 0, "off");
                    check(w.setGameRule(GameRule.DO_FIRE_TICK, true) && w.getGameRuleValue(radius) == 128, "on");
                    check(w.setGameRule(radius, 17) && !w.setGameRule(radius, -2)
                            && w.getGameRuleValue(radius) == 17, "invalid write");
                    check(w.setGameRule(GameRule.RANDOM_TICK_SPEED, 0)
                            && w.getGameRuleValue(GameRules.RANDOM_TICK_SPEED) == 0, "speed");
                    check(w.setGameRule(GameRules.RANDOM_TICK_SPEED, 3), "speed restore");
                    sender.sendMessage("RULE API PASS entries=" + n);
                }
                case "save" -> {
                    w.save();
                    sender.sendMessage("RULE SAVE PASS");
                }
                case "simulation" -> {
                    check(w.setGameRule(GameRules.SPAWN_MONSTERS, false), "spawn monsters");
                    check(w.setGameRule(GameRules.FALL_DAMAGE, false), "fall damage");
                    check(w.setGameRule(GameRule.PLAYERS_NETHER_PORTAL_CREATIVE_DELAY, 91), "creative");
                    check(w.setGameRule(GameRules.PLAYERS_NETHER_PORTAL_DEFAULT_DELAY, 37), "survival");
                    check(!w.setGameRule(GameRules.PLAYERS_NETHER_PORTAL_DEFAULT_DELAY, -1), "bounds");
                    sender.sendMessage("RULE SIMULATION PASS");
                }
                case "verify" -> {
                    check(!w.getGameRuleValue(GameRule.SPAWN_MONSTERS), "spawn reload");
                    check(!w.getGameRuleValue(GameRules.FALL_DAMAGE), "fall reload");
                    check(w.getGameRuleValue(GameRules.PLAYERS_NETHER_PORTAL_CREATIVE_DELAY) == 91, "creative reload");
                    check(w.getGameRuleValue(GameRule.PLAYERS_NETHER_PORTAL_DEFAULT_DELAY) == 37, "survival reload");
                    sender.sendMessage("RULE VERIFY PASS");
                }
                case "state" -> {
                    var p = Bukkit.getPlayerExact(sender.getName());
                    sender.sendMessage("RULE STATE " + w.getGameTime() + " " + p.getHealth());
                }
                case "wear", "remove" -> {
                    var p = Bukkit.getPlayerExact(sender.getName());
                    p.getInventory().setBoots("wear".equals(args[0])
                            ? new org.bukkit.inventory.ItemStack(Material.LEATHER_BOOTS) : null);
                    sender.sendMessage("RULE BOOTS " + args[0]);
                }
                case "block" -> sender.sendMessage("RULE BLOCK " + w.getBlockAt(10, 100, 10).getType().name());
                case "read" -> sender.sendMessage("RULE READ " + w.getGameRuleValue(radius)
                        + " " + w.getGameRuleValue(GameRule.DO_FIRE_TICK) + " "
                        + w.getGameRuleValue(GameRule.ALLOW_FIRE_TICKS_AWAY_FROM_PLAYER));
                default -> throw new IllegalArgumentException("mode");
            }
        } catch (Throwable error) {
            error.printStackTrace();
            sender.sendMessage("PROBE ERROR " + error);
        }
        return true;
    }
}
