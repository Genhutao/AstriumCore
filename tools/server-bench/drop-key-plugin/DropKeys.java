package probe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Isolate the runtime registry adapter and deliberately vary its ID assignments per boot. */
public final class DropKeys extends JavaPlugin {
    private static final String KEY = "example:items/sky_shard";
    private static final String OTHER = "another:other_shard";
    private static final UUID OWNER = UUID.fromString("0825459b-76c5-483d-9152-50f20cab68a2");
    private int id;

    @Override public void onEnable() {
        try {
            var allocate = Class.forName("com.mcchajian.rt.inventory.ModItemRegistry",
                    true, ItemStack.class.getClassLoader()).getMethod("runtimeIdOrAllocate", String.class);
            String mode = System.getenv("DROP_PROBE_MODE");
            if (!"first".equals(mode)) allocate.invoke(null, OTHER);
            if (!"missing".equals(mode)) id = (Integer) allocate.invoke(null, KEY);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        try {
            var player = (Player) sender;
            var world = player.getWorld();
            if ("seed".equals(args[0])) {
                var stack = (ItemStack) ItemStack.class.getMethod("modItem", String.class, int.class, int.class)
                        .invoke(null, KEY, id, 11);
                Item mod = world.dropItem(player.getLocation().add(0, 3, 0), stack);
                mod.setOwner(OWNER);
                mod.setCanPlayerPickup(false);
                mod.setWillAge(false);
                Item apple = world.dropItem(player.getLocation().add(0, 3, 0), new ItemStack(Material.APPLE, 5));
                apple.setCanPlayerPickup(false);
                apple.setWillAge(false);
            }
            var rows = new ArrayList<String>();
            for (var item : world.getEntitiesByClass(Item.class)) {
                var stack = item.getItemStack();
                String name = (String) ItemStack.class.getMethod("getModItemId").invoke(stack);
                if (name != null) {
                    int runtime = (Integer) ItemStack.class.getMethod("getModItemRuntimeId").invoke(stack);
                    if (runtime != id || !KEY.equals(name) || !OWNER.equals(item.getOwner()))
                        throw new AssertionError("item changed " + name + "/" + runtime + "/" + item.getOwner());
                    rows.add(name + "=" + stack.getAmount() + "@" + runtime);
                    if ("remove".equals(args[0])) item.remove();
                } else if (stack.getType() == Material.APPLE) {
                    rows.add("apple=" + stack.getAmount());
                }
            }
            Collections.sort(rows);
            player.sendMessage("KEYS " + id + " [" + String.join(",", rows) + "]");
        } catch (Throwable ex) {
            ex.printStackTrace();
            sender.sendMessage("PROBE ERROR " + ex);
        }
        return true;
    }
}
