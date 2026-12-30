import io.papermc.paper.configuration.BlockDataApiFixture;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Observe upper/lower pairs, neighboring obstructions and the actual door hinge decision. */
public final class VerticalPlacementProbe {
    private static final BlockPos TARGET = new BlockPos(8, 80, 9);
    private static final Set<String> PLANTS = Set.of("sunflower", "lilac", "rose_bush", "peony", "pitcher_plant",
            "tall_grass", "large_fern");
    private static final Direction[] FACING = {Direction.SOUTH, Direction.WEST, Direction.NORTH, Direction.EAST};
    private static final double[] HIT = {0.25, 0.5, 0.75};
    private final PlacementProbe.FakeLevel level;
    private final PlacementProbe.ProbePlayer player;

    private VerticalPlacementProbe() throws Exception {
        level = PlacementProbe.createFakeLevel();
        level.neighbors = new HashMap<>();
        player = PlacementProbe.createPlayer(level);
        player.setXRot(75);
    }

    private static BlockState half(BlockState state, DoubleBlockHalf half) {
        return state.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, half);
    }

    // The lower neighbor can be air, a solid block or the same door's lower half.
    // Its upper neighbor can independently be air or a full obstruction.
    private void side(Direction direction, int choice, BlockState base) {
        BlockPos neighbor = TARGET.relative(direction);
        if (choice / 2 == 1) level.neighbors.put(neighbor, Blocks.STONE.defaultBlockState());
        if (choice / 2 == 2) level.neighbors.put(neighbor, half(base, DoubleBlockHalf.LOWER));
        if ((choice & 1) != 0) level.neighbors.put(neighbor.above(), Blocks.STONE.defaultBlockState());
    }

    private int sample(BlockItem item, ItemStack stack, double x, double z) {
        var click = new Vec3(TARGET.getX() + x, TARGET.getY(), TARGET.getZ() + z);
        var ctx = new BlockPlaceContext(level, player, InteractionHand.MAIN_HAND, stack,
                new BlockHitResult(click, Direction.UP, TARGET.below(), false));
        if (!ctx.getClickedPos().equals(TARGET)) throw new IllegalStateException("Bad target");
        BlockState result = item.getBlock().getStateForPlacement(ctx);
        if (result == null || result.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) != DoubleBlockHalf.LOWER) {
            throw new IllegalStateException("Unexpected placement " + result);
        }
        return Block.getId(result);
    }

    private void write(Path output) throws Exception {
        try (var out = Files.newBufferedWriter(output, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)) {
            var solid = new byte[(Block.BLOCK_STATE_REGISTRY.size() + 7) / 8];
            for (var state : Block.BLOCK_STATE_REGISTRY) {
                if (!state.isCollisionShapeFullBlock(level, TARGET)) continue;
                int id = Block.getId(state);
                solid[id >>> 3] |= (byte) (1 << (id & 7));
            }
            out.write("solid\t" + java.util.Base64.getEncoder().encodeToString(solid) + "\n");
            for (var registered : BuiltInRegistries.ITEM) {
                if (!(registered instanceof BlockItem item)) continue;
                var block = item.getBlock();
                if (!BuiltInRegistries.BLOCK.getKey(block).equals(BuiltInRegistries.ITEM.getKey(item))) continue;
                String name = BuiltInRegistries.BLOCK.getKey(block).getPath();
                boolean door = block instanceof DoorBlock;
                if (!door && !PLANTS.contains(name)) continue;
                BlockState base = block.defaultBlockState();
                var stack = new ItemStack(item);
                var floor = door ? Blocks.STONE : Blocks.DIRT;
                level.sample(TARGET.below(), floor.defaultBlockState(), TARGET, Blocks.AIR.defaultBlockState());
                var pairs = new StringBuilder(door ? "door" : "plant").append('\t').append(name)
                        .append('\t').append(Block.getId(base));
                for (var state : block.getStateDefinition().getPossibleStates()) {
                    if (state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER) {
                        pairs.append('\t').append(Block.getId(state)).append(',')
                                .append(Block.getId(half(state, DoubleBlockHalf.UPPER)));
                    }
                }
                out.write(pairs.append('\n').toString());
                int options = door ? 6 : 1;
                for (int rot = 0; rot < FACING.length; ++rot) {
                    player.setYRot(rot * 90);
                    player.setYHeadRot(rot * 90);
                    for (boolean powered : new boolean[] {false, true}) {
                        level.powered = powered;
                        var row = new StringBuilder("values\t").append(name).append('\t').append(rot)
                                .append('\t').append(powered ? 1 : 0);
                        for (int left = 0; left < options; ++left) for (int right = 0; right < options; ++right) {
                            level.neighbors.clear();
                            side(FACING[rot].getCounterClockWise(), left, base);
                            side(FACING[rot].getClockWise(), right, base);
                            for (double x : HIT) for (double z : HIT) row.append('\t').append(sample(item, stack, x, z));
                        }
                        out.write(row.append('\n').toString());
                    }
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || Files.exists(Path.of(args[0]))) throw new IllegalArgumentException("Use a fresh TSV");
        BlockDataApiFixture.bootstrap();
        new VerticalPlacementProbe().write(Path.of(args[0]));
    }
}
