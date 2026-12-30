import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.GZIPOutputStream;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.SupportType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Build-time only, on a mapped Paper 1.21.11 classpath without bridge classes. */
public final class ShapeProbe {
    private static final int STATES = 29671;
    private static final int TYPES = 5;
    private static final BlockPos[] POSITIONS = {
            BlockPos.ZERO, new BlockPos(73, 128, -117), new BlockPos(-25593, 88, 25594),
            new BlockPos(29999901, -63, -29999975), new BlockPos(9, 1, 5)
    };

    /** Records any dependency on neighbours or a block entity during export. */
    private static final class Cell implements BlockGetter {
        final Set<String> dynamic = new TreeSet<>();
        BlockPos pos;
        BlockState state;
        int type;
        boolean stacked;
        @Override public int getMinY() { return -64; }
        @Override public int getHeight() { return 384; }

        private void note(String query, BlockPos p) {
            if (type < 4) {
                String key = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
                dynamic.add((key.endsWith("shulker_box") ? "shulker_box" : key)
                        + "/" + type + "/" + query + "/" + p.subtract(pos).toShortString());
            }
        }

        @Override public BlockEntity getBlockEntity(BlockPos p) {
            note("tile", p);
            return null;
        }
        @Override public BlockState getBlockState(BlockPos p) {
            if (p.equals(pos)) return state;
            note("state", p);
            return stacked && p.equals(pos.above()) ? state : Blocks.AIR.defaultBlockState();
        }
        @Override public BlockState getBlockStateIfLoaded(BlockPos p) { return getBlockState(p); }
        @Override public FluidState getFluidIfLoaded(BlockPos p) { return getFluidState(p); }
        @Override public FluidState getFluidState(BlockPos p) { return getBlockState(p).getFluidState(); }

        VoxelShape get(int type, BlockPos at) {
            pos = at;
            this.type = type;
            return switch (type) {
                case 0 -> state.getCollisionShape(this, pos);
                case 1 -> state.getShape(this, pos);
                case 2 -> state.getVisualShape(this, pos, CollisionContext.empty());
                case 3 -> state.getInteractionShape(this, pos);
                case 4 -> state.getFluidState().getShape(this, pos);
                default -> throw new AssertionError(type);
            };
        }
    }

    private record Shape(float horizontal, float vertical, List<AABB> boxes) {
        static Shape capture(Cell cell, int type) {
            List<AABB> raw = cell.get(type, BlockPos.ZERO).toAabbs();
            if (!raw.isEmpty() && cell.state.hasOffsetFunction()
                    && !raw.equals(cell.get(type, POSITIONS[1]).toAabbs())) {
                Vec3 offset = cell.state.getOffset(BlockPos.ZERO);
                return new Shape((float) -offset.x, (float) -offset.y,
                        raw.stream().map(box -> box.move(offset.reverse())).toList());
            }
            return new Shape(0f, 0f, raw);
        }

        void write(DataOutputStream out) throws IOException {
            out.writeFloat(horizontal);
            out.writeFloat(vertical);
            writeBoxes(out, boxes);
        }
    }

    private static void writeBoxes(DataOutputStream out, List<AABB> boxes) throws IOException {
        if (boxes.size() > 255) throw new IllegalStateException("too many boxes");
        out.writeByte(boxes.size());
        for (AABB b : boxes) {
            out.writeDouble(b.minX); out.writeDouble(b.minY); out.writeDouble(b.minZ);
            out.writeDouble(b.maxX); out.writeDouble(b.maxY); out.writeDouble(b.maxZ);
        }
    }

    private static int support(Cell cell) {
        // The face sequence is shared with Bukkit BlockDataFaces. Never infer
        // redstone conduction from full faces (glass and TNT are exceptions).
        var state = cell.state;
        int flags = state.isRedstoneConductor(cell, BlockPos.ZERO) ? 1 << 18 : 0;
        int shift = 0;
        for (var direction : Direction.values()) {
            for (var type : new SupportType[] {SupportType.FULL, SupportType.CENTER, SupportType.RIGID}) {
                if (state.isFaceSturdy(cell, BlockPos.ZERO, direction, type)) flags |= 1 << shift;
                ++shift;
            }
        }
        return flags;
    }

    private static int traits(Cell cell) {
        if (cell.state.isAir()) return 8;
        FluidState fluid = cell.state.getFluidState();
        if (fluid.isEmpty()) return 0;
        int kind = fluid.getType().isSame(Fluids.WATER) ? 1 : fluid.getType().isSame(Fluids.LAVA) ? 2 : 0;
        if (kind == 0) throw new IllegalStateException("Unknown fluid " + fluid);
        cell.stacked = true;
        VoxelShape filled = cell.get(4, BlockPos.ZERO);
        List<AABB> view = cell.get(2, BlockPos.ZERO).toAabbs();
        cell.stacked = false;
        if (!view.equals(cell.get(2, BlockPos.ZERO).toAabbs())) {
            if (!view.equals(List.of(new AABB(0, 0, 0, 1, 1, 1)))) {
                throw new IllegalStateException("Unexpected stacked visual " + fluid + " " + view);
            }
            kind |= 32;
        }
        if (filled.toAabbs().equals(List.of(new AABB(0, 0, 0, 1, 1, 1)))) kind |= 16;
        else if (!filled.toAabbs().equals(cell.get(4, BlockPos.ZERO).toAabbs())) {
            throw new IllegalStateException("Unexpected stacked fluid shape " + fluid);
        }
        return kind | (fluid.isSource() ? 4 : 0);
    }

    private static DataOutputStream open(String path) throws IOException {
        return new DataOutputStream(new BufferedOutputStream(
                new GZIPOutputStream(Files.newOutputStream(Path.of(path))), 65536));
    }

    private static void writeRays(String output, Cell cell) throws IOException {
        var random = new java.util.Random(0x59AA789332L);
        int tests = 12;
        int hits = 0;
        try (var out = open(output)) {
            out.writeInt(tests * STATES);
            for (int id = 0; id < STATES; id++) {
                cell.state = Block.stateById(id);
                cell.type = 4;
                for (int variant = 0; variant < tests; variant++) {
                    BlockPos at = POSITIONS[(variant + id) % POSITIONS.length];
                    double u = random.nextDouble(), v = random.nextDouble();
                    Vec3 start = switch (variant) {
                        case 0 -> new Vec3(u, 3, v);
                        case 1 -> new Vec3(-2, u, v);
                        case 2 -> new Vec3(u, v, 3);
                        case 3 -> new Vec3(-1, -1, -1);
                        case 4 -> new Vec3(0.5, 0.5, 0.5);
                        case 5 -> new Vec3(0.5, 0.0, 2);
                        case 6 -> new Vec3(-1, 0.5, 0.5);
                        case 7 -> new Vec3(0, u, v);
                        case 8 -> new Vec3(u, v, 0.5);
                        default -> new Vec3(u * 4 - 1.5, v * 4 - 1.5, random.nextDouble(-1.5, 2.5));
                    };
                    Vec3 end = switch (variant) {
                        case 0 -> new Vec3(u, -2, v);
                        case 1 -> new Vec3(2, u, v);
                        case 2 -> new Vec3(u, v, -2);
                        case 3 -> new Vec3(1.5, 1.5, 1.5);
                        case 4 -> new Vec3(-1, 2, -1);
                        case 5 -> new Vec3(0.5, 0, 0.5);
                        case 6 -> new Vec3(0, 0.5, 0.5);
                        case 7 -> new Vec3(-0.5, u, v);
                        case 8 -> start.add(0, 0, 1.0e-5);
                        default -> new Vec3(1 - u, 1 - v, random.nextDouble());
                    };
                    var mode = (variant + id) % 3;
                    int fluid = variant < 9 ? 0 : variant - 9;
                    ClipContext.Block blockMode = switch (mode) {
                        case 0 -> ClipContext.Block.COLLIDER;
                        case 1 -> ClipContext.Block.OUTLINE;
                        default -> ClipContext.Block.VISUAL;
                    };
                    var fluidMode = switch (fluid) {
                        case 0 -> ClipContext.Fluid.NONE;
                        case 1 -> ClipContext.Fluid.SOURCE_ONLY;
                        default -> ClipContext.Fluid.ANY;
                    };
                    Vec3 from = start.add(Vec3.atLowerCornerOf(at));
                    Vec3 to = end.add(Vec3.atLowerCornerOf(at));
                    cell.pos = at;
                    var context = new ClipContext(from, to, blockMode, fluidMode, CollisionContext.empty());
                    BlockHitResult result = cell.clip(context);
                    out.writeInt(id);
                    out.writeInt(at.getX()); out.writeInt(at.getY()); out.writeInt(at.getZ());
                    out.writeByte(mode); out.writeByte(fluid);
                    out.writeDouble(from.x); out.writeDouble(from.y); out.writeDouble(from.z);
                    out.writeDouble(to.x); out.writeDouble(to.y); out.writeDouble(to.z);
                    boolean hit = result != null && result.getType() == HitResult.Type.BLOCK;
                    out.writeBoolean(hit);
                    if (hit) {
                        hits++;
                        if (!at.equals(result.getBlockPos())) throw new IllegalStateException("Unexpected neighbour hit");
                        Vec3 point = result.getLocation();
                        out.writeUTF(result.getDirection().name());
                        out.writeDouble(point.x); out.writeDouble(point.y); out.writeDouble(point.z);
                    }
                }
            }
        }
        System.out.println("rays=" + tests * STATES + " hits=" + hits);
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        Cell cell = new Cell();
        Map<Shape, Integer> shapes = new LinkedHashMap<>();
        int[] ids = new int[STATES * TYPES];
        byte[] flags = new byte[STATES];
        int[] support = new int[STATES];
        int count = 0;
        for (Block block : BuiltInRegistries.BLOCK) {
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                if (Block.getId(state) != count || count >= STATES) throw new IllegalStateException(state.toString());
                cell.state = state;
                for (int type = 0; type < TYPES; type++) {
                    Shape shape = Shape.capture(cell, type);
                    ids[count * TYPES + type] = shapes.computeIfAbsent(shape, k -> shapes.size());
                }
                support[count] = support(cell);
                flags[count++] = (byte) traits(cell);
            }
        }
        if (count != STATES || shapes.size() > 65535) throw new IllegalStateException("registry drift");
        var supportFile = System.getProperty("astrium.support");
        if (supportFile != null) {
            try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(Path.of(supportFile))))) {
                for (int bits : support) out.writeInt(bits);
            }
        }
        try (var out = open(args[0])) {
            out.writeInt(0x53485031);
            out.writeInt(STATES);
            out.writeInt(TYPES);
            out.writeInt(shapes.size());
            for (Shape shape : shapes.keySet()) shape.write(out);
            for (int id : ids) out.writeShort(id);
            out.write(flags);
        }
        System.out.println("states=" + count + " shapes=" + shapes.size()
                + " positionDependent=" + shapes.keySet().stream().filter(s -> s.horizontal > 0).count()
                + " dependencies=" + cell.dynamic);
        if (args.length > 2) writeRays(args[2], cell);
        if (args.length > 1) {
            // Oracle uses the actual shape calls at every position, with no dictionary or offset math.
            try (var out = open(args[1])) {
                out.writeInt(POSITIONS.length);
                for (BlockPos at : POSITIONS) {
                    out.writeInt(at.getX()); out.writeInt(at.getY()); out.writeInt(at.getZ());
                    for (int id = 0; id < STATES; id++) {
                        cell.state = Block.stateById(id);
                        for (int k = 0; k < TYPES; k++) {
                            writeBoxes(out, cell.get(k, at).toAabbs());
                        }
                    }
                }
            }
        }
    }
}
