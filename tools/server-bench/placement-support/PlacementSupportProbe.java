package org.astrium.probe;

import com.mcchajian.rt.bukkit.BlockPlacementSupport;
import com.mcchajian.rt.bukkit.McBlockState;
import com.mcchajian.rt.bukkit.McWorld;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Use only in the disposable world created by placement_support_probe.py. */
public final class PlacementSupportProbe extends JavaPlugin implements Listener {
    private boolean armed;
    private Block target;
    private Block source;
    private Material hand;
    private boolean offhand;
    private int startingCount;
    private BlockFace face;
    private Material before;
    private Material aboveBefore;
    private int multiples;
    private int breaks;
    private int activations;
    private int activationErrors;
    private String mode;
    private int interactions;
    private int attempts;
    private int errors;

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    private static boolean same(Block a, Block b) {
        return a != null && b != null && a.getWorld() == b.getWorld()
                && a.getX() == b.getX() && a.getY() == b.getY() && a.getZ() == b.getZ();
    }

    private static ItemStack enchanted(Material material, int level) {
        ItemStack stack = new ItemStack(material, 5);
        stack.addUnsafeEnchantment(Enchantment.UNBREAKING, level);
        return stack;
    }

    private boolean tagged() {
        return mode.startsWith("tag");
    }

    private org.bukkit.inventory.EquipmentSlot usedHand() {
        return offhand ? org.bukkit.inventory.EquipmentSlot.OFF_HAND : org.bukkit.inventory.EquipmentSlot.HAND;
    }

    private ItemStack activeItem(Player actor) {
        return offhand ? actor.getInventory().getItemInOffHand() : actor.getInventory().getItemInMainHand();
    }

    private void setActiveItem(Player actor, ItemStack stack) {
        if (offhand) actor.getInventory().setItemInOffHand(stack);
        else actor.getInventory().setItemInMainHand(stack);
    }

    private static String stackText(ItemStack item) {
        return item == null || item.isEmpty() ? "AIRx0" : item.getType() + "x" + item.getAmount();
    }

    @EventHandler public void interact(PlayerInteractEvent e) {
        if (!armed || e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (mode.startsWith("open_")) {
            activation(e);
            return;
        }
        interactions++;
        if (!same(e.getClickedBlock(), source) || e.getBlockFace() != face
                || e.getPlayer().getWorld() != target.getWorld()
                || e.getHand() != usedHand() || e.getItem() == null
                || e.getItem().getType() != hand || e.getItem().getAmount() != startingCount) errors++;
        if (e.getItem() != null) {
            // The subsequent placement and the authoritative slot must retain their own copies.
            if (tagged() && e.getItem().getEnchantmentLevel(Enchantment.UNBREAKING) != 1) errors++;
            e.getItem().setAmount(2);
            if (tagged()) e.getItem().removeEnchantment(Enchantment.UNBREAKING);
        }
        if ("tag_early".equals(mode)) setActiveItem(e.getPlayer(), enchanted(hand, 2));
        if ("interact".equals(mode)) e.setCancelled(true);
        if ("break_early".equals(mode)) source.setType(Material.AIR, false);
    }

    private void activation(PlayerInteractEvent event) {
        activations++;
        boolean off = mode.endsWith("_off");
        var clicked = event.getClickedBlock();
        boolean top = mode.contains("_upper");
        var location = event.getClickedPosition();
        var absolute = event.getInteractionPoint();
        var held = event.getItem();
        if (!same(clicked, top ? target.getRelative(BlockFace.UP) : target)
                || event.getBlockFace() != BlockFace.SOUTH
                || event.getHand() != (off ? org.bukkit.inventory.EquipmentSlot.OFF_HAND
                                           : org.bukkit.inventory.EquipmentSlot.HAND)
                || !Bukkit.isPrimaryThread() || !event.getPlayer().getWorld().equals(target.getWorld())
                || location == null || location.getX() != 0.25 || location.getY() != 0.625 || location.getZ() != 1
                || absolute == null || absolute.getX() != 19.25 || absolute.getY() != (top ? 223.625 : 222.625)
                || absolute.getZ() != 21 || held == null || held.getType() != (off ? Material.APPLE : hand)
                || held.getAmount() != (off ? 2 : 4)) activationErrors++;
        if (held != null) held.setAmount(1);
        if (mode.startsWith("open_cancel")) event.setCancelled(true);
        if (mode.startsWith("open_deny_item")) event.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
        if (mode.startsWith("open_deny_block")) event.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
        if (mode.startsWith("open_replace")) {
            armed = false;
            try {
                target.getRelative(BlockFace.UP).setType(Material.STONE, false);
            } finally {
                armed = true;
            }
        }
    }

    @EventHandler public void place(BlockPlaceEvent e) {
        // Changes made by this listener to the supporting block may raise nested Bukkit events.
        if (!armed || !same(target, e.getBlockPlaced())) return;
        attempts++;
        if (!same(e.getBlockPlaced(), target) || !same(e.getBlockAgainst(), source)
                || e.getPlayer().getWorld() != target.getWorld() || e.getItemInHand().getType() != hand
                || e.getItemInHand().getAmount() != startingCount || e.getBlockReplacedState().getType() != before
                || e.getHand() != usedHand() || activeItem(e.getPlayer()) == null
                || activeItem(e.getPlayer()).getAmount() != startingCount) errors++;
        if (tagged() && e.getItemInHand().getEnchantmentLevel(Enchantment.UNBREAKING) != 1) errors++;
        if ("tag_late".equals(mode)) setActiveItem(e.getPlayer(), enchanted(hand, 3));
        if ("cancel".equals(mode)) e.setCancelled(true);
        if ("break_late".equals(mode)) source.setType(Material.AIR, false);
        if ("race_old".equals(mode)) target.getRelative(BlockFace.UP).setType(Material.STONE, false);
        if ("swap".equals(mode)) setActiveItem(e.getPlayer(), new ItemStack(Material.APPLE, 3));
    }

    @EventHandler public void multi(BlockMultiPlaceEvent e) {
        if (!armed || !same(target, e.getBlockPlaced())) return;
        multiples++;
        var states = e.getReplacedBlockStates();
        if (states.size() != 2 || states.get(0) != e.getBlockReplacedState()
                || !same(states.get(0).getBlock(), target)
                || !same(states.get(1).getBlock(), target.getRelative(BlockFace.UP))
                || states.get(0).getType() != before || states.get(1).getType() != aboveBefore
                || e.getBlockPlaced().getType() != hand || !same(e.getBlockAgainst(), source)
                || e.getHand() != usedHand()) errors++;
        try {
            states.clear();
            errors++;
        } catch (UnsupportedOperationException expected) { /* structural snapshot */ }
        if ("deny_pair".equals(mode)) e.setCancelled(true);
        if ("race".equals(mode)) target.getRelative(BlockFace.UP).setType(Material.STONE, false);
    }

    @EventHandler public void breakBlock(BlockBreakEvent e) {
        // Fixture edits are also delivered as synthetic events without an actor.
        if (!armed || e.getPlayer() == null || !"ProbeA".equals(e.getPlayer().getName())
                || (!same(target, e.getBlock()) && !same(target.getRelative(BlockFace.UP), e.getBlock()))) return;
        breaks++;
        if ("deny_break".equals(mode)) e.setCancelled(true);
        if ("suppress".equals(mode)) e.setDropItems(false);
    }

    private void arm(Player actor, String[] args) {
        // setBlockData can itself dispatch a synchronous placement callback. Do not replay
        // the previous test's cancellation or inventory mutation while preparing this one.
        armed = false;
        target = actor.getWorld().getBlockAt(19, 222, 20);
        actor.getWorld().getBlockAt(19, 220, 20).setType(Material.STONE, false);
        for (var face : new BlockFace[] {BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH,
                BlockFace.WEST, BlockFace.EAST}) target.getRelative(face).setType(Material.AIR, false);
        target.getRelative(BlockFace.EAST).getRelative(BlockFace.DOWN).setType(Material.AIR, false);
        target.setType(Material.AIR, false);
        face = switch (args[1]) {
            case "wall", "same_wall" -> BlockFace.EAST;
            case "ceiling", "same_ceiling" -> BlockFace.DOWN;
            case "back" -> BlockFace.NORTH;
            case "floor", "same" -> BlockFace.UP;
            default -> throw new IllegalArgumentException(args[1]);
        };
        boolean sameCell = args[1].startsWith("same");
        source = sameCell ? target : target.getRelative(face.getOppositeFace());
        Block support = sameCell ? target.getRelative(BlockFace.DOWN) : source;
        support.setBlockData(Bukkit.createBlockData("minecraft:" + args[2]), false);
        // Flowing water dries up without supply between the setup and the click packets.
        if (args[5].equals("water[level=1]")) target.getRelative(BlockFace.WEST).setType(Material.WATER, false);
        if (args[5].equals("water[level=8]")) target.getRelative(BlockFace.UP).setType(Material.WATER, false);
        target.setBlockData(Bukkit.createBlockData("minecraft:" + args[5]), false);
        if (args[5].equals("tall_grass[half=lower]") || args[5].equals("large_fern[half=lower]")) {
            target.getRelative(BlockFace.UP).setBlockData(
                    Bukkit.createBlockData("minecraft:" + args[5].replace("lower", "upper")), false);
        }
        before = target.getType();
        hand = Material.valueOf(args[3]);
        mode = args[4];
        if ("obstruct".equals(mode)) target.getRelative(BlockFace.NORTH).setType(Material.STONE, false);
        if ("neighbor".equals(mode)) target.getRelative(BlockFace.NORTH).setBlockData(
                Bukkit.createBlockData("minecraft:oak_door[half=lower,facing=east]"), false);
        if ("power".equals(mode)) target.getRelative(BlockFace.EAST).setType(Material.REDSTONE_BLOCK, false);
        if ("blocked".equals(mode)) target.getRelative(BlockFace.UP).setType(Material.STONE, false);
        aboveBefore = target.getRelative(BlockFace.UP).getType();
        if ("water".equals(mode)) target.getRelative(BlockFace.EAST).getRelative(BlockFace.DOWN)
                .setType(Material.WATER, false);
        actor.getInventory().setHeldItemSlot(0);
        offhand = "off".equals(args[0]);
        startingCount = "single".equals(mode) ? 1 : 5;
        if (offhand) actor.getInventory().setItemInMainHand(new ItemStack(Material.OAK_PLANKS, 7));
        setActiveItem(actor, hand == Material.AIR ? null : tagged() ? enchanted(hand, 1) : new ItemStack(hand, startingCount));
        interactions = attempts = errors = multiples = breaks = activations = activationErrors = 0;
        armed = true;
    }

    private static boolean unloaded(Player actor) {
        var world = (McWorld) actor.getWorld();
        int x = 1250000;
        int z = -1250000;
        if (world.isChunkLoaded(x >> 4, z >> 4)) return false;
        if (BlockPlacementSupport.mayPlace(-1, world, x, 100, z)
                || BlockPlacementSupport.mayPlace(65536, world, x, 100, z)
                || BlockPlacementSupport.mayPlace(1, world, x, world.getMaxHeight(), z)) return false;
        for (var candidate : new Material[] { Material.TORCH, Material.CACTUS, Material.SUGAR_CANE }) {
            int state = ((McBlockState) candidate.createBlockData().createBlockState()).getStateId();
            if (BlockPlacementSupport.mayPlace(state, world, x, 100, z)) return false;
        }
        return !world.isChunkLoaded(x >> 4, z >> 4);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player actor) || !actor.isOp()) return false;
        try {
            String world = actor.getWorld().getName();
            switch (args[0]) {
                case "unloaded" -> sender.sendMessage("SP unloaded " + world + " " + unloaded(actor));
                case "arm", "off" -> {
                    arm(actor, args);
                    sender.sendMessage("SP arm " + world + " " + hand + " " + mode);
                }
                case "tune" -> {
                    mode = args[1];
                    activations = activationErrors = 0;
                    if (mode.endsWith("_off")) actor.getInventory().setItemInOffHand(new ItemStack(Material.APPLE, 2));
                    if ("pick".equals(mode)) actor.getInventory().setItemInMainHand(new ItemStack(Material.IRON_PICKAXE));
                    if ("shear".equals(mode)) actor.getInventory().setItemInMainHand(new ItemStack(Material.SHEARS));
                    if ("orphan".equals(mode)) target.getRelative(BlockFace.UP).setType(Material.STONE, false);
                    sender.sendMessage("SP tune " + mode);
                }
                case "opens" -> {
                    var primary = actor.getInventory().getItemInMainHand();
                    var off = actor.getInventory().getItemInOffHand();
                    sender.sendMessage("SP opens " + world + " " + activations + "/" + activationErrors
                            + " " + primary.getType() + "x" + primary.getAmount() + " "
                            + (off == null ? "AIRx0" : off.getType() + "x" + off.getAmount()));
                }
                case "hands" -> {
                    var second = actor.getInventory().getItemInOffHand();
                    var upper = target.getRelative(BlockFace.UP);
                    sender.sendMessage("SP hands " + world + " " + interactions + "/" + attempts + "/"
                            + multiples + "/" + errors + " " + stackText(actor.getInventory().getItemInMainHand())
                            + " " + stackText(second) + " level=" + (second == null ? 0
                                : second.getEnchantmentLevel(Enchantment.UNBREAKING))
                            + " ids=" + ((McBlockState) target.getState()).getStateId() + "/"
                            + ((McBlockState) upper.getState()).getStateId()
                            + " " + target.getBlockData().getAsString() + " " + upper.getBlockData().getAsString());
                }
                case "pair" -> {
                    var held = actor.getInventory().getItemInMainHand();
                    var upper = target.getRelative(BlockFace.UP);
                    sender.sendMessage("SP pair " + world + " " + interactions + "/" + attempts + "/"
                            + multiples + "/" + breaks + "/" + errors + " " + held.getType() + "x" + held.getAmount()
                            + " ids=" + ((McBlockState) target.getState()).getStateId() + "/"
                            + ((McBlockState) upper.getState()).getStateId()
                            + " " + target.getBlockData().getAsString() + " " + upper.getBlockData().getAsString());
                }
                case "status" -> {
                    var held = actor.getInventory().getItemInMainHand();
                    sender.sendMessage("SP report " + world + " " + interactions + "/" + attempts + "/" + errors
                            + " " + target.getType() + " " + held.getType() + "x" + held.getAmount()
                            + " " + source.getType() + " " + target.getBlockData().getAsString()
                            + " level=" + held.getEnchantmentLevel(Enchantment.UNBREAKING)
                            + " state=" + ((McBlockState) target.getState()).getStateId());
                }
                default -> throw new IllegalArgumentException(args[0]);
            }
        } catch (RuntimeException | LinkageError ex) {
            ex.printStackTrace();
            sender.sendMessage("SP error " + ex);
        }
        return true;
    }
}
