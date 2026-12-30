import io.papermc.paper.configuration.BlockDataApiFixture;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BucketPickup;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.material.Fluids;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.Slab;
import org.bukkit.craftbukkit.block.data.CraftBlockData;

/** Resolve the 774 bucket container predicates against a local Paper fixture. */
public final class BucketProfileProbe {
    private static final BlockPos POS = new BlockPos(-1, 82, 16);

    public static void main(String[] args) throws Exception {
        BlockDataApiFixture.bootstrap();
        var level = PlacementProbe.createFakeLevel();
        var player = PlacementProbe.createPlayer(level);
        int states = 0, containers = 0, wet = 0, pickups = 0;
        for (var state : Block.BLOCK_STATE_REGISTRY) {
            level.sample(POS, state, POS.below(), Blocks.STONE.defaultBlockState());
            var block = state.getBlock();
            var data = CraftBlockData.fromData(state);
            boolean accepted = data instanceof Waterlogged
                    && (!(data instanceof Slab slab) || slab.getType() != Slab.Type.DOUBLE);
            boolean water = block instanceof LiquidBlockContainer container &&
                    container.canPlaceLiquid(player, level, POS, state, Fluids.WATER);
            boolean lava = block instanceof LiquidBlockContainer container &&
                    container.canPlaceLiquid(player, level, POS, state, Fluids.LAVA);
            if (accepted != water || lava) throw new AssertionError("Fill " + data);
            var fluid = state.getFluidState();
            boolean pickup = block == Blocks.POWDER_SNOW || fluid.isSource()
                    && (block == Blocks.WATER || block == Blocks.LAVA || block == Blocks.BUBBLE_COLUMN
                        || (data instanceof Waterlogged logged && logged.isWaterlogged()));
            if (pickup != (block instanceof BucketPickup && (block == Blocks.POWDER_SNOW || fluid.isSource()))) {
                throw new AssertionError("Drain " + data);
            }
            if (pickup) pickups++;
            if (water) containers++;
            if (water && fluid.isSource()) wet++;
            states++;
        }
        System.out.printf("Bucket profiles states=%d waterContainers=%d alreadyWet=%d sources=%d%n",
                states, containers, wet, pickups);
    }
}
