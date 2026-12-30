import io.papermc.paper.configuration.BlockDataApiFixture;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.astrium.probe.BlockDataChecks;
import org.bukkit.craftbukkit.block.data.CraftBlockData;

/** Offline 774 placement observations in an otherwise empty, unpowered neighborhood. */
public final class PlacementProfileProbe {
    private static final BlockPos HIT = new BlockPos(3, 80, 4);
    private static final Direction[] FACES = {Direction.DOWN, Direction.UP, Direction.NORTH,
            Direction.SOUTH, Direction.WEST, Direction.EAST};
    private static final double[] HEIGHTS = {0.25, 0.5, 0.75};

    private static boolean include(String family, String name) {
        return switch (family) {
            case "Slab", "Stairs", "TrapDoor", "Orientable", "Chain", "Lantern", "Gate", "Switch",
                    "LightningRod", "AmethystCluster", "CopperGolemStatue", "Leaves", "Candle", "Snow",
                    "SeaPickle", "TurtleEgg", "FlowerBed", "LeafLitter" -> true;
            case "Directional" -> name.endsWith("_glazed_terracotta") || name.endsWith("anvil")
                    || name.equals("carved_pumpkin") || name.equals("jack_o_lantern");
            default -> false;
        };
    }

    private final PlacementProbe.FakeLevel level;
    private final PlacementProbe.ProbePlayer player;

    private PlacementProfileProbe() throws Exception {
        level = PlacementProbe.createFakeLevel();
        player = PlacementProbe.createPlayer(level);
    }

    private BlockPlaceContext context(ItemStack stack, Direction face, int turn, double height) {
        float yaw = 90f * turn;
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        player.setXRot(face == Direction.UP ? 75 : face == Direction.DOWN ? -75 : 0);
        var click = new Vec3(HIT.getX() + 0.5 + face.getStepX() * 0.5,
                HIT.getY() + (face.getStepY() == 0 ? height : face == Direction.DOWN ? 0 : 1),
                HIT.getZ() + 0.5 + face.getStepZ() * 0.5);
        return new BlockPlaceContext(level, player, InteractionHand.MAIN_HAND, stack,
                new BlockHitResult(click, face, HIT, false));
    }

    private void write(Path target) throws Exception {
        BlockState air = Blocks.AIR.defaultBlockState();
        var backgrounds = new BlockState[] {air, Blocks.WATER.defaultBlockState(),
                CraftBlockData.newData(null, "minecraft:water[level=4]").getState()};
        try (var out = Files.newBufferedWriter(target, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)) {
            var sources = new byte[(Block.BLOCK_STATE_REGISTRY.size() + 7) / 8];
            for (var state : Block.BLOCK_STATE_REGISTRY) {
                if (state.getFluidState().getType() == net.minecraft.world.level.material.Fluids.WATER) {
                    int id = Block.getId(state);
                    sources[id >>> 3] |= (byte) (1 << (id & 7));
                }
            }
            out.write("sources\t" + java.util.Base64.getEncoder().encodeToString(sources) + "\n");
            for (var registered : BuiltInRegistries.ITEM) {
                if (!(registered instanceof BlockItem item)) continue;
                var block = item.getBlock();
                if (!BuiltInRegistries.BLOCK.getKey(block).equals(BuiltInRegistries.ITEM.getKey(item))) continue;
                var base = block.defaultBlockState();
                String name = BuiltInRegistries.BLOCK.getKey(block).getPath();
                String type = BlockDataChecks.type(CraftBlockData.fromData(base));
                String family = type.substring(type.lastIndexOf('.') + 1);
                if (!include(family, name)) continue;
                ItemStack stack = new ItemStack(item);
                StringBuilder values = new StringBuilder("place\t").append(name).append('\t').append(family)
                        .append('\t').append(Block.getId(base));
                for (var background : backgrounds) {
                    for (double height : HEIGHTS) {
                        for (Direction face : FACES) {
                            level.sample(HIT, Blocks.STONE.defaultBlockState(), HIT.relative(face), background);
                            for (int turn = 0; turn < 4; ++turn) {
                                var ctx = context(stack, face, turn, height);
                                if (ctx.replacingClickedOnBlock()) throw new IllegalStateException(name);
                                var placed = block.getStateForPlacement(ctx);
                                values.append('\t').append(placed == null ? -1 : Block.getId(placed));
                            }
                        }
                    }
                }
                out.write(values.append('\n').toString());
                if (switch (family) {
                    case "Slab", "Candle", "Snow", "SeaPickle", "TurtleEgg", "FlowerBed", "LeafLitter" -> true;
                    default -> false;
                }) {
                    for (var previous : block.getStateDefinition().getPossibleStates()) {
                        var row = new StringBuilder("stack\t").append(name).append('\t').append(Block.getId(previous));
                        for (boolean direct : new boolean[] {true, false}) {
                            for (boolean secondary : new boolean[] {false, true}) {
                                player.secondaryUse = secondary;
                                for (double height : HEIGHTS) for (Direction face : FACES) {
                                    level.sample(HIT, direct ? previous : Blocks.STONE.defaultBlockState(),
                                            HIT.relative(face), direct ? air : previous);
                                    var ctx = context(stack, face, 0, height);
                                    var combined = ctx.replacingClickedOnBlock() == direct && ctx.canPlace()
                                            ? block.getStateForPlacement(ctx) : null;
                                    row.append('\t').append(combined == null ? -1 : Block.getId(combined));
                                }
                            }
                        }
                        player.secondaryUse = false;
                        out.write(row.append('\n').toString());
                    }
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || Files.exists(Path.of(args[0]))) throw new IllegalArgumentException("Use a new TSV");
        BlockDataApiFixture.bootstrap();
        new PlacementProfileProbe().write(Path.of(args[0]));
    }
}
