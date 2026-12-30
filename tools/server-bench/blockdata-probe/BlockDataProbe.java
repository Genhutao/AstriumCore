package org.astrium.probe;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.McBlockState;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.zip.CRC32;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Instrument;
import org.bukkit.Sound;
import org.bukkit.block.PistonMoveReaction;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.attribute.Attribute;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** One bounded palette window per command, with a first-failure diagnostic. */
public final class BlockDataProbe extends JavaPlugin {
    private final Path observed = Path.of("block-api-observed.tsv");
    private final Path behaviors = Path.of("block-behavior-observed.tsv");
    private int next;
    private final java.util.Set<Material> tested = java.util.EnumSet.noneOf(Material.class);
    private final ItemStack[] tools = java.util.Arrays.stream(BlockDataChecks.toolKeys())
            .map(key -> new ItemStack(Material.valueOf(key.toUpperCase(java.util.Locale.ROOT)))).toArray(ItemStack[]::new);

    private static void require(boolean value, String reason) {
        if (!value) throw new IllegalStateException(reason);
    }

    private static void invalid(Runnable operation) {
        try {
            operation.run();
            throw new IllegalStateException("invalid operation succeeded");
        } catch (IllegalArgumentException expected) {
            // Expected API rejection.
        }
    }

    @SuppressWarnings({"deprecation", "removal"})
    private static void exercise() {
        for (PistonMoveReaction value : PistonMoveReaction.values()) {
            require(value.getId() == value.ordinal() && PistonMoveReaction.getById(value.getId()) == value, "piston id");
        }
        require(PistonMoveReaction.getById(-1) == null && PistonMoveReaction.getById(5) == null, "unknown reaction");
        for (Instrument instrument : Instrument.values()) {
            require(instrument.getType() == instrument.ordinal() && Instrument.getByType(instrument.getType()) == instrument,
                    "instrument id");
            require((instrument.getSound() == null) == (instrument == Instrument.CUSTOM_HEAD), "instrument sound");
        }
        require(Instrument.getByType((byte) -1) == null && Instrument.getByType((byte) 23) == null
                && Instrument.BASS_GUITAR.getSound() == Sound.BLOCK_NOTE_BLOCK_BASS
                && Instrument.DRAGON.getSound() == Sound.BLOCK_NOTE_BLOCK_IMITATE_ENDER_DRAGON, "instrument mapping");
        require(Material.STONE.isOccluding() && !Material.GLASS.isOccluding() && !Material.APPLE.isOccluding(),
                "occlusion");
        require(Material.WATER.createBlockData().getPlacementMaterial() == Material.AIR
                && Material.WHEAT.createBlockData().getPlacementMaterial() == Material.WHEAT_SEEDS
                && Material.OAK_WALL_SIGN.createBlockData().getPlacementMaterial() == Material.OAK_SIGN, "placement");
        var pot = Material.DECORATED_POT.createBlockData("[cracked=true]");
        require(pot.getSoundGroup().getBreakSound() == Sound.BLOCK_DECORATED_POT_SHATTER
                && Material.DECORATED_POT.createBlockData("[cracked=false]").getSoundGroup().getBreakSound()
                    == Sound.BLOCK_DECORATED_POT_BREAK, "cracked pot");
        Stairs partial = (Stairs) Bukkit.createBlockData("minecraft:oak_stairs[facing=east]");
        Stairs wet = (Stairs) Material.OAK_STAIRS.createBlockData(data -> {
            Stairs stairs = (Stairs) data;
            stairs.setWaterlogged(true);
            stairs.setHalf(Bisected.Half.TOP);
            stairs.setFacing(BlockFace.NORTH);
        });
        require("minecraft:oak_stairs[facing=east]".equals(partial.getAsString(true)), "explicit properties");
        Stairs merged = (Stairs) wet.merge(partial);
        require(merged.isWaterlogged() && merged.getHalf() == Bisected.Half.TOP
                && merged.getFacing() == BlockFace.EAST && wet.getFacing() == BlockFace.NORTH, "merge");
        require(merged.matches(partial) && !partial.matches(merged), "asymmetric match");
        Stairs copy = (Stairs) merged.clone();
        copy.setFacing(BlockFace.WEST);
        require(merged.getFacing() == BlockFace.EAST && copy.getFacing() == BlockFace.WEST, "copy isolation");
        invalid(() -> merged.merge(copy));
        invalid(() -> copy.setFacing(BlockFace.UP));
        require(copy.getFacing() == BlockFace.WEST, "failed mutation");
        var other = Material.STONE_STAIRS.createBlockData();
        merged.copyTo(other);
        require(((Stairs) other).getFacing() == BlockFace.EAST && ((Stairs) other).isWaterlogged(), "copyTo");
        var horizontal = (Stairs) Bukkit.createBlockData("minecraft:oak_stairs[facing=south]");
        Bukkit.createBlockData("minecraft:dropper[facing=east]").copyTo(horizontal);
        require(horizontal.getFacing() == BlockFace.SOUTH, "copyTo rejects six-way facing");
        Bukkit.createBlockData("minecraft:furnace[facing=east]").copyTo(horizontal);
        require(horizontal.getFacing() == BlockFace.EAST
                && horizontal.getAsString(true).equals("minecraft:oak_stairs[facing=south]"), "copyTo keeps parse text");
        require(((Stairs) Material.OAK_STAIRS.createBlockData().merge(horizontal)).getFacing() == BlockFace.EAST
                && merged.matches(horizontal), "copyTo live values for merge and matches");
        var selected = (Stairs) Bukkit.createBlockData("minecraft:oak_stairs[waterlogged=true]");
        Bukkit.createBlockData("minecraft:furnace[facing=east]").copyTo(selected);
        var selective = (Stairs) Material.OAK_STAIRS.createBlockData().merge(selected);
        require(selected.getFacing() == BlockFace.EAST && selective.getFacing() == BlockFace.NORTH
                && selective.isWaterlogged(), "copyTo keeps explicit selection");
        var roots = Bukkit.createBlockData("minecraft:beetroots[age=3]");
        var carrots = Bukkit.createBlockData("minecraft:carrots[age=3]");
        var wheat = Bukkit.createBlockData("minecraft:wheat[age=1]");
        wheat.copyTo(roots);
        wheat.copyTo(carrots);
        require(roots.getAsString().equals("minecraft:beetroots[age=3]")
                && carrots.getAsString().equals("minecraft:carrots[age=1]"), "copyTo age domain");
        wheat.copyTo(wheat);
        require(wheat.getAsString(true).equals("minecraft:wheat[age=1]"), "copyTo self");
        var snapshot = merged.createBlockState();
        require(!snapshot.isPlaced() && snapshot.getBlockData().equals(merged), "unplaced");
        var water = (Levelled) Material.WATER.createBlockData("[level=4]");
        require(water.getLevel() == 4 && water.getMaximumLevel() == 15, "level");
        invalid(() -> water.setLevel(16));
        require(water.getLevel() == 4, "failed level update");
        invalid(() -> Material.APPLE.createBlockData());
        invalid(() -> Bukkit.createBlockData("minecraft:stone[axis=x]"));
        invalid(() -> Bukkit.createBlockData("minecraft:oak_stairs[waterlogged=true,waterlogged=false]"));
        invalid(() -> Bukkit.createBlockData(Material.STONE, "minecraft:dirt"));
        invalid(() -> Bukkit.createBlockData("#minecraft:logs"));
        invalid(() -> Bukkit.createBlockData("minecraft:stone{}"));
    }

    private static final class Sample extends com.mcchajian.rt.bukkit.McBlock {
        private final int[] cells = new int[16];
        private final byte light;

        Sample(BlockSupportChecks.Scenario input, java.util.Map<String, Integer> ids) {
            super(0, 0, 0);
            light = (byte) input.light();
            for (int i = 0; i < cells.length; ++i) {
                cells[i] = ids.computeIfAbsent(input.cells()[i], name ->
                        ((McBlockState) Bukkit.createBlockData("minecraft:" + name).createBlockState()).getStateId());
            }
        }

        @Override public int stateAt(int x, int y, int z) {
            return cells[BlockSupportChecks.slot(x, y, z)];
        }

        @Override public byte getLightLevel() { return light; }
    }

    private Sample[] samples;
    private final Path supports = Path.of("block-support-observed.tsv");

    private String survival(BlockData candidate) {
        if (samples == null) {
            var ids = new java.util.HashMap<String, Integer>();
            samples = BlockSupportChecks.cases().stream().map(input -> new Sample(input, ids)).toArray(Sample[]::new);
        }
        byte[] result = new byte[(samples.length + 7) / 8];
        for (int i = 0; i < samples.length; ++i) {
            boolean supported = candidate.isSupported(samples[i]);
            if (samples[i].canPlace(candidate) != supported) {
                throw new IllegalStateException("isSupported differs from canPlace at sample " + i);
            }
            if (supported) result[i >>> 3] |= (byte) (1 << (i & 7));
        }
        return java.util.Base64.getEncoder().encodeToString(result);
    }

    private static void supportChecks(org.bukkit.World world) {
        var target = world.getBlockAt(19, 239, 20);
        var below = target.getRelative(BlockFace.DOWN);
        var west = target.getRelative(BlockFace.WEST);
        var above = target.getRelative(BlockFace.UP);
        var previous = new org.bukkit.block.Block[] {target, below, west, above};
        var old = java.util.Arrays.stream(previous).map(org.bukkit.block.Block::getBlockData).toArray(BlockData[]::new);
        try {
            for (var block : previous) block.setType(Material.AIR, false);
            var torch = Material.TORCH.createBlockData();
            invalid(() -> target.canPlace(null));
            invalid(() -> torch.isSupported((org.bukkit.block.Block) null));
            invalid(() -> torch.isSupported((org.bukkit.Location) null));
            invalid(() -> torch.isSupported(new org.bukkit.Location(null, 0, 0, 0)));
            var spot = new org.bukkit.Location(world, 19.75, 239.5, 20.25);
            require(!target.canPlace(torch) && !torch.isSupported(spot), "torch in air");
            below.setType(Material.STONE, false);
            target.setType(Material.STONE, false);
            require(target.canPlace(torch) && torch.isSupported(target) && torch.isSupported(spot), "occupied torch");
            below.setType(Material.OAK_SLAB, false);
            require(!torch.isSupported(spot), "bottom slab");
            below.setBlockData(Bukkit.createBlockData("minecraft:oak_slab[type=top]"), false);
            require(torch.isSupported(spot), "top slab");
            var lichen = Bukkit.createBlockData("minecraft:glow_lichen[down=true,west=true]");
            require(!lichen.isSupported(target), "missing second attachment");
            west.setType(Material.GLASS, false);
            require(lichen.isSupported(target), "all faces attached");
            require(Bukkit.createBlockData("minecraft:vine[west=true,north=true]").isSupported(target),
                    "vine survives with a remaining attachment");
            require(target.canPlace(Bukkit.createBlockData("minecraft:wall_torch[facing=east]"))
                    && !target.canPlace(Bukkit.createBlockData("minecraft:wall_torch[facing=west]")), "wall attachment");
            var upper = Bukkit.createBlockData("minecraft:oak_door[half=upper]");
            below.setType(Material.OAK_DOOR, false);
            require(upper.isSupported(target), "door half");
            below.setType(Material.BIRCH_DOOR, false);
            require(!upper.isSupported(spot), "wrong door");
            below.setType(Material.SAND, false);
            var cactus = Material.CACTUS.createBlockData();
            require(!target.canPlace(cactus), "cactus obstruction");
            west.setType(Material.AIR, false);
            require(cactus.isSupported(spot), "clear cactus");
            above.setType(Material.WATER, false);
            require(!target.canPlace(cactus), "water above cactus");
            require(target.getType() == Material.STONE, "support check changed target");
        } finally {
            for (int i = 0; i < previous.length; ++i) previous[i].setBlockData(old[i], false);
        }
    }

    private static void shapeChecks(org.bukkit.World world) {
        var where = new org.bukkit.Location(world, -2.125, 234.5, -4.25);
        var stone = Material.STONE.createBlockData();
        invalid(() -> stone.isFaceSturdy(null, org.bukkit.block.BlockSupport.FULL));
        invalid(() -> stone.isFaceSturdy(BlockFace.UP, null));
        require(stone.isFaceSturdy(BlockFace.UP, org.bukkit.block.BlockSupport.FULL), "stone support");
        var lower = Material.OAK_SLAB.createBlockData();
        require(lower.isFaceSturdy(BlockFace.DOWN, org.bukkit.block.BlockSupport.FULL)
                && !lower.isFaceSturdy(BlockFace.UP, org.bukkit.block.BlockSupport.FULL), "slab support");
        invalid(() -> stone.getCollisionShape(null));
        invalid(() -> stone.getCollisionShape(new org.bukkit.Location(null, 0, 0, 0)));
        require(Material.AIR.createBlockData().getCollisionShape(where).getBoundingBoxes().isEmpty(), "empty shape");
        var full = stone.getCollisionShape(where).getBoundingBoxes().iterator().next();
        require(full.getMinX() == 0 && full.getMinY() == 0 && full.getMinZ() == 0
                && full.getMaxX() == 1 && full.getMaxY() == 1 && full.getMaxZ() == 1, "local shape");
        var slab = Material.OAK_SLAB.createBlockData().getCollisionShape(where).getBoundingBoxes().iterator().next();
        require(slab.getMinY() == 0 && slab.getMaxY() == 0.5, "bottom slab");
        var bamboo = Material.BAMBOO.createBlockData().getCollisionShape(where).getBoundingBoxes().iterator().next();
        require(Math.abs(bamboo.getMinX() - 0.4895833432674408) < 1e-8
                && Math.abs(bamboo.getMinZ() - 0.22291667014360428) < 1e-8
                && bamboo.getWidthX() == 0.1875 && bamboo.getHeight() == 1, "negative-coordinate offset");
    }

    private static void close(float actual, float expected, String label) {
        require(Math.abs(actual - expected) < 0.000001f, label + " actual=" + actual + " expected=" + expected);
    }

    /** Movement flags come from a real client packet, the fluid and equipment updates use Bukkit. */
    private static String mining(Player player, boolean ground) {
        var inventory = player.getInventory();
        var oldTool = inventory.getItemInMainHand();
        var oldHelmet = inventory.getHelmet();
        var feet = player.getLocation();
        require(feet.getBlockX() == 18 && feet.getBlockY() == 221 && feet.getBlockZ() == 20, "movement");
        require(player.isOnGround() == ground, "ground flag " + player.isOnGround());
        var world = player.getWorld();
        var eye = world.getBlockAt(18, 222, 20);
        var above = world.getBlockAt(18, 223, 20);
        var stone = world.getBlockAt(19, 222, 20);
        var oldEye = eye.getBlockData();
        var oldAbove = above.getBlockData();
        var oldStone = stone.getBlockData();
        var efficiency = player.getAttribute(Attribute.MINING_EFFICIENCY);
        var multiplier = player.getAttribute(Attribute.BLOCK_BREAK_SPEED);
        var oldEfficiency = efficiency.getBaseValue();
        var oldMultiplier = multiplier.getBaseValue();
        try {
            above.setType(Material.AIR, false);
            eye.setType(Material.AIR, false);
            stone.setType(Material.STONE, false);
            require(!player.isUnderWater(), "dry eyes");
            var hand = new ItemStack(Material.APPLE);
            var pick = new ItemStack(Material.DIAMOND_PICKAXE);
            var data = stone.getBlockData();
            invalid(() -> data.isPreferredTool(null));
            invalid(() -> stone.getBreakSpeed(null));
            require(!stone.isPreferredTool(hand) && stone.isPreferredTool(pick), "placed preference");
            close(stone.getDestroySpeed(pick), 8, "pick");
            close(stone.getDestroySpeed(hand), 1, "food");
            float penalty = ground ? 1 : 5;
            inventory.setItemInMainHand(hand);
            close(stone.getBreakSpeed(player), 1 / (150f * penalty), "hand progress");
            pick.addUnsafeEnchantment(Enchantment.EFFICIENCY, 2);
            hand.addUnsafeEnchantment(Enchantment.EFFICIENCY, 2);
            close(stone.getDestroySpeed(hand, true), 1, "ineffective efficiency");
            close(data.getDestroySpeed(pick), 8, "unmodified pick");
            close(stone.getDestroySpeed(pick, true), 13, "efficiency");
            inventory.setItemInMainHand(pick);
            inventory.setHelmet(null);
            float progress = 13 / (45f * penalty);
            close(stone.getBreakSpeed(player), progress, "tool progress");
            efficiency.setBaseValue(2);
            multiplier.setBaseValue(1.5);
            close(stone.getBreakSpeed(player), 22.5f / (45 * penalty), "player attributes");
            efficiency.setBaseValue(oldEfficiency);
            multiplier.setBaseValue(oldMultiplier);
            eye.setBlockData(Material.WATER.createBlockData("[level=7]"), false);
            require(!player.isUnderWater(), "shallow fluid");
            above.setType(Material.WATER, false);
            require(player.isUnderWater(), "continuous fluid");
            above.setType(Material.AIR, false);
            eye.setType(Material.WATER, false);
            require(player.isUnderWater(), "submerged eyes");
            close(stone.getBreakSpeed(player), progress / 5, "water penalty");
            ItemStack helmet = new ItemStack(Material.DIAMOND_HELMET);
            helmet.addUnsafeEnchantment(Enchantment.AQUA_AFFINITY, 1);
            inventory.setHelmet(helmet);
            close(stone.getBreakSpeed(player), progress, "aqua affinity");
            stone.setType(Material.BEDROCK, false);
            close(stone.getBreakSpeed(player), 0, "unbreakable");
        } finally {
            efficiency.setBaseValue(oldEfficiency);
            multiplier.setBaseValue(oldMultiplier);
            above.setBlockData(oldAbove, false);
            eye.setBlockData(oldEye, false);
            stone.setBlockData(oldStone, false);
            inventory.setItemInMainHand(oldTool);
            inventory.setHelmet(oldHelmet);
        }
        return "mining=" + ground;
    }

    private static String surface(Player player) {
        var world = player.getWorld();
        var eye = world.getBlockAt(18, 222, 20);
        var above = world.getBlockAt(18, 223, 20);
        var oldEye = eye.getBlockData();
        var oldAbove = above.getBlockData();
        try {
            above.setType(Material.AIR, false);
            eye.setType(Material.WATER, false);
            require(player.getEyeLocation().getY() > 222.89 && player.getEyeLocation().getY() < 223, "surface height");
            require(!player.isUnderWater(), "eyes above source");
            above.setType(Material.WATER, false);
            require(player.isUnderWater(), "stacked source");
        } finally {
            above.setBlockData(oldAbove, false);
            eye.setBlockData(oldEye, false);
        }
        return "surface=ok";
    }

    private String scan(int start, int count) throws Exception {
        if (start != next || count < 1 || count > 256 || next + count > 29671) {
            throw new IllegalArgumentException("invalid window");
        }
        StringBuilder text = new StringBuilder(count * 240);
        StringBuilder changes = new StringBuilder(count * 160);
        StringBuilder survival = new StringBuilder(count * 54);
        for (int i = 0; i < count; ++i) {
            int state = start + i;
            try {
                String raw = NativeBridge.blockStateString(state);
                BlockData data = Bukkit.createBlockData(raw);
                require(data.equals(data.clone()), "clone mismatch");
                survival.append(state).append('\t').append(survival(data)).append('\n');
                text.append(state).append('\t').append(data.getMaterial().getKey().getKey()).append('\t')
                        .append(BlockDataChecks.type(data)).append('\t').append(data.getAsString()).append('\t')
                        .append(BlockDataChecks.properties(data)).append('\n');
                changes.append(BlockDataChecks.behavior(state, data, data.getMaterial().createBlockData(),
                        copy -> ((McBlockState) copy.createBlockState()).getStateId())).append('\t');
                if (tested.add(data.getMaterial())) changes.append(BlockDataChecks.mining(data, tools));
                changes.append('\n');
                require(raw.equals(data.getAsString()), "mutation affected original");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failed) {
                Throwable cause = failed;
                while (cause.getCause() != null) cause = cause.getCause();
                throw new IllegalStateException("state " + state + " " + cause);
            }
        }
        var mode = start == 0 ? StandardOpenOption.CREATE_NEW : StandardOpenOption.APPEND;
        String first = record(observed, text, mode);
        String second = record(behaviors, changes, mode);
        String third = record(supports, survival, mode);
        next += count;
        return "next=" + next + " crc=" + first + " behavior=" + second + " support=" + third;
    }

    private static String record(Path output, StringBuilder text, StandardOpenOption mode) throws Exception {
        byte[] encoded = text.toString().getBytes(StandardCharsets.UTF_8);
        CRC32 checksum = new CRC32();
        checksum.update(encoded);
        Files.write(output, encoded, mode);
        return Long.toHexString(checksum.getValue());
    }

    @SuppressWarnings("deprecation")
    private String world(String key, int x, BlockFace facing) {
        var world = getServer().getWorld(key);
        shapeChecks(world);
        supportChecks(world);
        var data = Material.OAK_STAIRS.createBlockData();
        ((Directional) data).setFacing(facing);
        world.setBlockData(x, 234, 18, data);
        var block = world.getBlockAt(x, 234, 18);
        var read = (Stairs) block.getBlockData();
        require(read.getFacing() == facing, "world write");
        require(block.getPistonMoveReaction() == read.getPistonMoveReaction(), "placed piston reaction");
        require(block.getBlockSoundGroup().getPlaceSound() == read.getSoundGroup().getPlaceSound()
                && block.getSoundGroup().getHitSound() == read.getSoundGroup().getHitSound(), "placed sounds");
        read.setWaterlogged(true);
        require(!((Stairs) block.getBlockData()).isWaterlogged(), "detached world data");
        var state = block.getState();
        state.setBlockData(read);
        require(state.update(true, false), "world snapshot update");
        require(((Stairs) world.getBlockData(x, 234, 18)).isWaterlogged(), "world snapshot contents");
        return "world=" + key + " facing=" + facing;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            String result = switch (args[0]) {
                case "check" -> { exercise(); yield "ok"; }
                case "mining" -> mining((Player) sender, Boolean.parseBoolean(args[1]));
                case "surface" -> surface((Player) sender);
                case "scan" -> scan(Integer.parseInt(args[1]), Integer.parseInt(args[2]));
                case "world" -> world(args[1], 19, BlockFace.valueOf(args[2]));
                default -> throw new IllegalArgumentException("unknown operation");
            };
            sender.sendMessage("BLOCKAPI " + result);
        } catch (Exception | LinkageError failure) {
            failure.printStackTrace();
            sender.sendMessage("BLOCKAPI failed " + failure);
        }
        return true;
    }
}
