// ============================================================================
//  tools/codegen/lootgen/probe/PlacementProbe.java
//
//  构建期探针：从 Paper/Mojang 1.21.11 服务端 jar 的 NMS 真实对象导出
//  「物品 × 点击面 × 玩家 yaw → 放置得到的 BlockState」权威映射。
//
//  为什么必须跑 NMS（铁律第四条：放置规则从 NMS 导出，别猜）：
//    * “物品 → 方块”不是一一对应：TOCH 物品是 StandingAndWallBlockItem
//      （torch + wall_torch 两个方块），具体得到哪个由 BlockItem$getPlacementState
//      的“最近看向方向循环 + canSurvive”决定；
//    * 拉杆/楼梯/陷阱门/告示牌等的 state 组合（face/half/facing/rotation）由各自
//      Block.getStateForPlacement 计算，JSON 里没有映射，只能调真实 NMS。
//
//  与真实服务端安装的差异（诚实声明，不伪造）：
//    · 用一个「空气世界」：只有被点击的那个方块是实心 STONE，其余全 air —— 对应
//      “玩家站在方块旁，对着这个方块的某个面放置”的常见场景；
//    · 跳过 Paper 的 Bukkit BlockCanBuildEvent / 实体碰撞检查（它们只决定“允许/
//      取消”，不改变 state 选择）；canSurvive / 最近看向方向循环 / 属性组合全部
//      走真实 NMS 代码。
//
//  输出 TSV（4 列，制表符分隔）：
//    # version=1.21.11 items=<n>
//    item \t face \t yaw \t stateId \t blockName
//    stateId = -1 表示在该面/该角度下 vanilla 放置失败（不可放置，不伪造）。
//    face = Direction.get3DDataValue()（0=DOWN 1=UP 2=NORTH 3=SOUTH 4=WEST 5=EAST）。
//    yaw = 玩家朝向（MC 约定 0=南 90=西 180=北 270=东；运行时按 90° 分桶）。
//
//  用法：
//    PlacementProbe <out.tsv> [item1,item2,...]
// ============================================================================
import com.mojang.authlib.GameProfile;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.StandingAndWallBlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class PlacementProbe {

    /** 默认探针物品：面/朝向有影响的常见可放置物品（≥10）。 */
    private static final String[] DEFAULT_ITEMS = {
        "torch", "soul_torch", "redstone_torch", "copper_torch",
        "lever", "ladder", "oak_sign", "oak_hanging_sign",
        "oak_stairs", "stone_stairs", "oak_slab", "stone_slab",
        "oak_trapdoor", "iron_trapdoor", "oak_button", "stone_button",
        "oak_fence_gate", "spruce_fence_gate", "bell", "lantern",
        "iron_chain", "end_rod", "scaffolding", "white_banner",
    };

    private static final int HIT_X = 9;
    private static final int HIT_Y = -59;
    private static final int HIT_Z = 9;

    public static void main(final String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        if (args.length < 1) {
            throw new IllegalArgumentException("用法：PlacementProbe <out.tsv> [item1,item2,...]");
        }
        final List<String> items = new ArrayList<>();
        if (args.length >= 2 && !args[1].isEmpty()) {
            for (final String s : args[1].split(",")) {
                if (!s.trim().isEmpty()) {
                    items.add(s.trim());
                }
            }
        } else {
            for (final String s : DEFAULT_ITEMS) {
                items.add(s);
            }
        }

        final FakeLevel level = createFakeLevel();
        final ProbePlayer player = createPlayer(level);
        final BlockPos hitPos = new BlockPos(HIT_X, HIT_Y, HIT_Z);
        setSolid(level, hitPos, Blocks.STONE.defaultBlockState());

        final StringBuilder sb = new StringBuilder();
        sb.append("# version=").append(SharedConstants.getCurrentVersion().name())
          .append(" items=").append(items.size()).append('\n');
        sb.append("# fields: item\tface\tyaw\tstateId\tblockName\tprops\n");

        final Direction[] byFace = {
            Direction.DOWN, Direction.UP, Direction.NORTH,
            Direction.SOUTH, Direction.WEST, Direction.EAST,
        };
        final float[] yaws = {0.0F, 90.0F, 180.0F, 270.0F};

        for (final String name : items) {
            final Identifier id = Identifier.parse(name);
            final Item item = BuiltInRegistries.ITEM.getValue(id);
            if (item == null || item == net.minecraft.world.item.Items.AIR) {
                sb.append("# MISSING item=").append(name).append('\n');
                System.err.println("[placement-probe] item not in registry: " + name);
                continue;
            }
            final String itemKey = BuiltInRegistries.ITEM.getKey(item).getPath();
            for (final Direction face : byFace) {
                for (final float yaw : yaws) {
                    final float pitch = pitchForFace(face);
                    player.setYRot(yaw);
                    player.setYHeadRot(yaw);
                    player.setXRot(pitch);
                    player.setXRot(pitch);
                    final int faceId = face.get3DDataValue();
                    BlockState state = null;
                    try {
                        final BlockHitResult hit = new BlockHitResult(
                            centerOf(hitPos, face), face, hitPos, false);
                        final BlockPlaceContext ctx = new BlockPlaceContext(
                            level, player, net.minecraft.world.InteractionHand.MAIN_HAND,
                            new ItemStack(item), hit);
                        state = placementState(item, ctx, level);
                    } catch (final Throwable t) {
                        sb.append("# ERROR item=").append(itemKey).append(" face=").append(faceId)
                          .append(" yaw=").append((int) yaw).append(" ")
                          .append(t.getClass().getName()).append(": ")
                          .append(String.valueOf(t.getMessage())).append('\n');
                        System.err.println("[placement-probe] ERROR " + itemKey + " face="
                                + faceId + " yaw=" + (int) yaw + " -> " + t);
                        continue;
                    }
                    final int stateId = (state == null) ? -1 : Block.getId(state);
                    final String blockName = (state == null) ? "-"
                            : BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
                    sb.append(itemKey).append('\t').append(faceId).append('\t')
                      .append((int) yaw).append('\t').append(stateId).append('\t')
                      .append(blockName).append('\t').append(propsOf(state)).append('\n');
                }
            }
        }

        final Path out = Path.of(args[0]);
        Files.createDirectories(out.getParent());
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out, StandardCharsets.UTF_8))) {
            w.write(sb.toString());
        }
        System.out.println("[placement-probe] wrote " + out
                + " lines=" + (sb.toString().split("\n").length));
    }

    /** 真实 BlockItem / StandingAndWallBlockItem 的放置 state 选择（去掉 Bukkit 事件）。 */
    private static BlockState placementState(final Item item, final BlockPlaceContext ctx,
                                             final Level level) throws Exception {
        if (item instanceof StandingAndWallBlockItem sw) {
            final BlockState wall = sw.wallBlock.getStateForPlacement(ctx);
            final BlockState standing = sw.getBlock().getStateForPlacement(ctx);
            final Direction attachment = attachmentDirection(sw);
            for (final Direction d : ctx.getNearestLookingDirections()) {
                if (d == attachment.getOpposite()) {
                    continue;
                }
                final BlockState candidate = (d == attachment) ? standing : wall;
                if (candidate != null && candidate.canSurvive(level, ctx.getClickedPos())) {
                    return candidate;
                }
            }
            return null;
        }
        if (item instanceof BlockItem bi) {
            final BlockState state = bi.getBlock().getStateForPlacement(ctx);
            if (state == null) {
                return null;
            }
            if (!state.canSurvive(level, ctx.getClickedPos())) {
                return null;
            }
            return state;
        }
        return null;
    }

    /** state 的属性串（如 facing=north,powered=false；空 state = "-"）。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static String propsOf(final BlockState state) {
        if (state == null) {
            return "-";
        }
        final java.util.Map<net.minecraft.world.level.block.state.properties.Property<?>,
                java.lang.Comparable<?>> values = state.getValues();
        if (values.isEmpty()) {
            return "-";
        }
        final StringBuilder sb = new StringBuilder();
        for (final java.util.Map.Entry<net.minecraft.world.level.block.state.properties.Property<?>,
                java.lang.Comparable<?>> e : values.entrySet()) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(e.getKey().getName()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static Direction attachmentDirection(final StandingAndWallBlockItem item) throws Exception {
        final Field f = StandingAndWallBlockItem.class.getDeclaredField("attachmentDirection");
        f.setAccessible(true);
        return (Direction) f.get(item);
    }

    private static float pitchForFace(final Direction face) {
        if (face == Direction.UP) {
            return 75.0F;   // 站在上方俯视地板
        }
        if (face == Direction.DOWN) {
            return -75.0F;  // 站在下方仰视天花板
        }
        return 0.0F;        // 平视墙面
    }

    private static Vec3 centerOf(final BlockPos pos, final Direction face) {
        return new Vec3(pos.getX() + 0.5D + face.getStepX() * 0.5D,
                        pos.getY() + 0.5D + face.getStepY() * 0.5D,
                        pos.getZ() + 0.5D + face.getStepZ() * 0.5D);
    }

    // ---------------------------------------------------------------- fake world
    private static void setSolid(final FakeLevel level, final BlockPos pos,
                                 final BlockState state) throws Exception {
        final Field posField = FakeLevel.class.getDeclaredField("solidPos");
        final Field stateField = FakeLevel.class.getDeclaredField("solidState");
        posField.setAccessible(true);
        stateField.setAccessible(true);
        posField.set(level, pos);
        stateField.set(level, state);
    }

    static FakeLevel createFakeLevel() throws Exception {
        try {
            return new FakeLevel();
        } catch (final Throwable t) {
            System.out.println("[placement-probe] FakeLevel ctor unavailable (" + t
                    + ") -> Unsafe.allocateInstance");
            return (FakeLevel) allocateInstance(FakeLevel.class);
        }
    }

    static ProbePlayer createPlayer(final Level level) throws Exception {
        try {
            return new ProbePlayer(level);
        } catch (final Throwable t) {
            System.out.println("[placement-probe] ProbePlayer ctor unavailable (" + t
                    + ") -> Unsafe.allocateInstance + field injection");
            final ProbePlayer p = (ProbePlayer) allocateInstance(ProbePlayer.class);
            final Field levelField = net.minecraft.world.entity.Entity.class.getDeclaredField("level");
            levelField.setAccessible(true);
            levelField.set(p, level);
            return p;
        }
    }

    private static Object allocateInstance(final Class<?> type) throws Exception {
        final Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        final Field f = unsafeClass.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        final Object unsafe = f.get(null);
        final java.lang.reflect.Method m =
            unsafeClass.getMethod("allocateInstance", Class.class);
        return m.invoke(unsafe, type);
    }

    /** 空气世界（只有被点击方块是实心 STONE）。 */
    public static final class FakeLevel extends Level {
        private BlockPos solidPos;
        private BlockState solidState;
        private BlockPos secondPos;
        private BlockState secondState;
        java.util.Map<BlockPos, BlockState> neighbors;
        boolean powered;

        @Override public boolean hasNeighborSignal(BlockPos pos) {
            return powered;
        }

        void sample(BlockPos clicked, BlockState hit, BlockPos target, BlockState existing) {
            solidPos = clicked;
            solidState = hit;
            secondPos = target;
            secondState = existing;
        }

        FakeLevel() {
            super(null, null, null, null, false, false, 0L, 0, null, null, null, null, null);
        }

        @Override
        public BlockState getBlockState(final BlockPos pos) {
            if (neighbors != null) {
                var neighbor = neighbors.get(pos);
                if (neighbor != null) return neighbor;
            }
            if (secondPos != null && secondPos.equals(pos)) return secondState;
            return (solidPos != null && solidPos.equals(pos))
                    ? solidState : Blocks.AIR.defaultBlockState();
        }

        @Override
        public FluidState getFluidState(final BlockPos pos) {
            return getBlockState(pos).getFluidState();
        }

        @Override
        public boolean isOutsideBuildHeight(final BlockPos pos) {
            return false;
        }

        @Override
        public boolean isOutsideBuildHeight(final int y) {
            return false;
        }

        @Override
        public int getMinY() {
            return -64;
        }

        @Override
        public int getMaxY() {
            return 320;
        }

        @Override
        public boolean isClientSide() {
            return false;
        }

        @Override
        public boolean isUnobstructed(final BlockState state, final BlockPos pos,
                                      final CollisionContext ctx) {
            return true;
        }

        // ---- 纯空气世界：下列 Level 抽象方法在放置 state 计算里用不到 ----
        @Override
        public net.minecraft.resources.ResourceKey<net.minecraft.world.level.dimension.LevelStem> getTypeKey() {
            return null;
        }

        @Override
        public net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> getUncachedNoiseBiome(
                final int x, final int y, final int z) {
            return null;
        }

        @Override
        public void sendBlockUpdated(final BlockPos pos, final BlockState oldState,
                                     final BlockState newState, final int flags) {
        }

        @Override
        public void playSeededSound(final net.minecraft.world.entity.Entity except,
                                    final double x, final double y, final double z,
                                    final net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> sound,
                                    final net.minecraft.sounds.SoundSource category,
                                    final float volume, final float pitch, final long seed) {
        }

        @Override
        public void playSeededSound(final net.minecraft.world.entity.Entity except,
                                    final net.minecraft.world.entity.Entity source,
                                    final net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> sound,
                                    final net.minecraft.sounds.SoundSource category,
                                    final float volume, final float pitch, final long seed) {
        }

        @Override
        public void explode(final net.minecraft.world.entity.Entity source,
                            final net.minecraft.world.damagesource.DamageSource damageSource,
                            final net.minecraft.world.level.ExplosionDamageCalculator calculator,
                            final double x, final double y, final double z,
                            final float radius, final boolean fire,
                            final net.minecraft.world.level.Level.ExplosionInteraction interaction,
                            final net.minecraft.core.particles.ParticleOptions smallExplosion,
                            final net.minecraft.core.particles.ParticleOptions largeExplosion,
                            final net.minecraft.util.random.WeightedList<net.minecraft.core.particles.ExplosionParticleInfo> blockParticles,
                            final net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> sound) {
        }

        @Override
        public String gatherChunkSourceStats() {
            return "";
        }

        @Override
        public void setRespawnData(final net.minecraft.world.level.storage.LevelData.RespawnData respawnData) {
        }

        @Override
        public net.minecraft.world.level.storage.LevelData.RespawnData getRespawnData() {
            return null;
        }

        @Override
        public net.minecraft.world.entity.Entity getEntity(final int id) {
            return null;
        }

        @Override
        public java.util.Collection<net.minecraft.world.entity.boss.enderdragon.EnderDragonPart> dragonParts() {
            return java.util.List.of();
        }

        @Override
        public net.minecraft.world.TickRateManager tickRateManager() {
            return null;
        }

        @Override
        public net.minecraft.world.level.saveddata.maps.MapItemSavedData getMapData(
                final net.minecraft.world.level.saveddata.maps.MapId id) {
            return null;
        }

        @Override
        public void destroyBlockProgress(final int breakerId, final BlockPos pos, final int progress) {
        }

        @Override
        public net.minecraft.world.scores.Scoreboard getScoreboard() {
            return null;
        }

        @Override
        public net.minecraft.world.item.crafting.RecipeAccess recipeAccess() {
            return null;
        }

        @Override
        public net.minecraft.world.level.entity.LevelEntityGetter<net.minecraft.world.entity.Entity> getEntities() {
            return null;
        }

        @Override
        public java.util.List<net.minecraft.server.level.ServerPlayer> players() {
            return java.util.List.of();
        }

        @Override
        public float getShade(final net.minecraft.core.Direction direction, final boolean shaded) {
            return 1.0F;
        }

        @Override
        public net.minecraft.world.level.lighting.LevelLightEngine getLightEngine() {
            return null;
        }

        @Override
        public int getBlockTint(final BlockPos pos, final net.minecraft.world.level.ColorResolver resolver) {
            return 0;
        }

        @Override
        public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(final BlockPos pos) {
            return null;
        }

        @Override
        public net.minecraft.world.level.border.WorldBorder getWorldBorder() {
            return null;
        }

        @Override
        public net.minecraft.world.ticks.LevelTickAccess<net.minecraft.world.level.material.Fluid> getFluidTicks() {
            return null;
        }

        @Override
        public net.minecraft.world.ticks.LevelTickAccess<net.minecraft.world.level.block.Block> getBlockTicks() {
            return null;
        }



        @Override
        public net.minecraft.world.attribute.EnvironmentAttributeSystem environmentAttributes() {
            return null;
        }

        @Override
        public net.minecraft.world.item.alchemy.PotionBrewing potionBrewing() {
            return null;
        }

        @Override
        public net.minecraft.world.level.block.entity.FuelValues fuelValues() {
            return null;
        }

        // ---- LevelAccessor（纯空气世界：这些在放置 state 计算里用不到）----
        @Override
        public long nextSubTickCount() {
            return 0L;
        }

        @Override
        public net.minecraft.world.level.storage.LevelData getLevelData() {
            return null;
        }

        @Override
        public net.minecraft.server.MinecraftServer getServer() {
            return null;
        }

        @Override
        public net.minecraft.world.level.chunk.ChunkSource getChunkSource() {
            return null;
        }

        @Override
        public net.minecraft.util.RandomSource getRandom() {
            return null;
        }

        @Override
        public void playSound(final net.minecraft.world.entity.Entity except, final BlockPos pos,
                              final net.minecraft.sounds.SoundEvent sound,
                              final net.minecraft.sounds.SoundSource category,
                              final float volume, final float pitch) {
        }

        @Override
        public void addParticle(final net.minecraft.core.particles.ParticleOptions particle,
                                final double x, final double y, final double z,
                                final double dx, final double dy, final double dz) {
        }

        @Override
        public void levelEvent(final net.minecraft.world.entity.Entity source, final int type,
                               final BlockPos pos, final int data) {
        }

        @Override
        public void gameEvent(
                final net.minecraft.core.Holder<net.minecraft.world.level.gameevent.GameEvent> event,
                final net.minecraft.world.phys.Vec3 position,
                final net.minecraft.world.level.gameevent.GameEvent.Context context) {
        }

        @Override
        public net.minecraft.server.level.ServerLevel getMinecraftWorld() {
            return null;
        }

        // ---- LevelReader / BlockGetter 纯读取（用不到的直接 null/false）----
        @Override
        public net.minecraft.world.level.chunk.ChunkAccess getChunk(final int x, final int z,
                final net.minecraft.world.level.chunk.status.ChunkStatus status,
                final boolean load) {
            return null;
        }

        @Override
        public boolean hasChunk(final int x, final int z) {
            return false;
        }

        @Override
        public int getHeight(final net.minecraft.world.level.levelgen.Heightmap.Types type,
                             final int x, final int z) {
            return -64;
        }

        @Override
        public int getSkyDarken() {
            return 0;
        }

        @Override
        public net.minecraft.world.level.biome.BiomeManager getBiomeManager() {
            return null;
        }

        @Override
        public int getSeaLevel() {
            return 63;
        }

        @Override
        public net.minecraft.world.level.dimension.DimensionType dimensionType() {
            return null;
        }

        @Override
        public net.minecraft.core.RegistryAccess registryAccess() {
            return null;
        }

        @Override
        public net.minecraft.world.flag.FeatureFlagSet enabledFeatures() {
            return net.minecraft.world.flag.FeatureFlags.VANILLA_SET;
        }
    }

    public static final class ProbePlayer extends Player {
        boolean secondaryUse;

        @Override public boolean isSecondaryUseActive() {
            return secondaryUse;
        }

        ProbePlayer(final Level level) {
            super(level, new GameProfile(UUID.randomUUID(), "PlacementProbe"));
        }

        @Override
        public GameType gameMode() {
            return GameType.CREATIVE;
        }
    }
}
