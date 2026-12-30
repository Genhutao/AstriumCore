import io.netty.buffer.Unpooled;
import java.nio.file.Path;
import java.util.HashSet;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainerFactory;

/** Export the exact 26.3 block-state and biome ID spaces from the pinned local stock server. */
final class Modern777ProjectionMojang {
    private static void require(boolean ok, String detail) {
        Modern778RegistryMojang.require(ok, detail);
    }

    public static void main(String[] args) throws Exception {
        require(Runtime.version().feature() == 25, "Expected Java 25");
        Modern778RegistryMojang.bootstrap(777);
        try (var loaded = Modern778RegistryMojang.loadVanilla()) {
            var output = Path.of(args[0]);
            new Modern778RegistryMojang().generate(output, loaded);
            var access = loaded.layers().compositeAccess();
            var factory = PalettedContainerFactory.create(access);
            require(factory.blockStatesStrategy().entryCount() == 4096 && factory.biomeStrategy().entryCount() == 64,
                    "Unexpected 26.3 section layout");
            var types = BuiltInRegistries.BLOCK_ENTITY_TYPE;
            require(types.getId(types.getValue(Identifier.parse("minecraft:chest"))) == 1 &&
                    types.getId(types.getValue(Identifier.parse("minecraft:mob_spawner"))) == 9,
                    "Unexpected chest or spawner type");
            var map = Block.BLOCK_STATE_REGISTRY;
            var codec = ByteBufCodecs.idMapper(map);
            int blocks = map.size();
            require(blocks > 32768 && blocks < 65535, "Non-16-bit block registry");
            var table = new StringBuilder("ASTRIUM-777-TERRAIN-1\nblocks\t" + blocks + "\n");
            var names = new HashSet<String>();
            var wire = new RegistryFriendlyByteBuf(Unpooled.buffer(), access);
            try {
                for (int id = 0; id < blocks; id++) {
                    var state = map.byId(id);
                    require(state != null && map.getId(state) == id && Block.stateById(id) == state, "Wrong ID " + id);
                    var key = BlockStateParser.serialize(state);
                    require(names.add(key), "Duplicate block state " + key);
                    var disk = BlockState.CODEC.encodeStart(NbtOps.INSTANCE, state).getOrThrow();
                    require(BlockState.CODEC.parse(NbtOps.INSTANCE, disk).getOrThrow() == state, "Disk mismatch " + key);
                    codec.encode(wire, state);
                    require(VarInt.read(wire) == id && !wire.isReadable(), "Wire mismatch " + id);
                    wire.clear();
                    int flags = (state.isAir() ? 1 : 0) | (state.getFluidState().isEmpty() ? 0 : 2)
                            | (state == state.getBlock().defaultBlockState() ? 4 : 0);
                    table.append(key).append('\t').append(flags).append('\n');
                }
            } finally {
                wire.release();
            }
            var biomes = access.lookupOrThrow(Registries.BIOME);
            require(biomes.size() > 64 && biomes.size() <= 128, "Expected seven-bit biome IDs");
            table.append("biomes\t").append(biomes.size()).append('\n');
            for (int id = 0; id < biomes.size(); ++id) {
                var entry = biomes.get(id).orElseThrow();
                require(biomes.asHolderIdMap().getId(entry) == id, "Wrong biome holder " + id);
                table.append(entry.key().identifier()).append('\n');
            }
            Modern778RegistryMojang.write(output.resolve("terrain-777.tsv"), table);
            System.out.printf("PASS stock 26.3 registry blocks=%d biomes=%d biome_seed=%d%n",
                    blocks, biomes.size(), BiomeManager.obfuscateSeed(123456789L));
        }
    }
}
