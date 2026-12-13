# Minecraft Java 26.4 PLAY, protocol 778

The [native module](../src/net/modern778_play.h) writes uncompressed clientbound frames and reads complete serverbound `PacketView`s. Run `python native/tests/modern778_play_verify.py --mojang` from an x64 Visual Studio developer command prompt. The verifier checks the pinned client, outer server and inner server JAR digests, compares both JARs against the [fixture](modern778_play.hex), and compiles and runs the C++ test with `/W4 /WX`. The [Java generator](modern778_play_mojang.java) uses Java 25, the original dispatch codecs and `Varint21LengthFieldPrepender`. All work runs offline with in-memory buffers and stock data resources.

| Direction | ID | Packet and wire fields in order |
| --- | --- | --- |
| Clientbound | `0x33` | Join (`ClientboundLoginPacket`) has entity ID `i32`, hardcore boolean, level-key count VarInt and Identifiers, max players VarInt, chunk radius VarInt, simulation distance VarInt, reduced debug info boolean, show death screen boolean, limited crafting boolean, `CommonPlayerSpawnInfo`, online mode boolean and enforces secure chat boolean. |
| Clientbound | `0x55` | Respawn has `CommonPlayerSpawnInfo` followed by one keep-data byte. Attribute modifiers use `0x01` and entity data uses `0x02`. |
| Clientbound | `0x4A` | Player Position has teleport ID VarInt, `x/y/z` as `f64`, `dx/dy/dz` as `f64`, yaw and pitch as `f32`, and relatives as an `i32` mask. Bits 0 through 8 are X, Y, Z, yaw, pitch, delta X, delta Y, delta Z and rotate delta. Zero encodes absolute values. |
| Clientbound | `0x4B` | Player Rotation has yaw `f32`, relative yaw boolean, pitch `f32` and relative pitch boolean. |
| Serverbound | `0x00` | Accept Teleportation has teleport ID VarInt, absolute `x/y/z` as `f64`, yaw `f32` and pitch `f32`. |
| Serverbound | `0x20` | Move Player Rotation has yaw `f32`, pitch `f32` and a flags byte. Bits 0 and 1 give on-ground and horizontal collision. Stock decoders ignore the other six bits. |

`CommonPlayerSpawnInfo` contains the dimension type holder ID VarInt, level key Identifier, current game mode VarInt, previous game mode VarInt, flat boolean, optional last death location, portal cooldown VarInt and sea level VarInt. Game modes use `0` through `3` for survival, creative, adventure and spectator. The previous mode encodes as `0` when absent or `mode + 1` when present. The death location uses a presence byte followed, when present, by its level key and a big-endian packed `BlockPos`. The 26.4 spawn codec drops the 774 hashed-seed and debug fields. Join still has its own reduced-debug-info flag. Level keys are a set in the stock Join record. The fixture emits a deterministic input order and compares the decoded set and the rest of the encoded fields separately because Mojang's decoded hash set can iterate in a different order.

## Registry and world metadata

`DimensionType.STREAM_CODEC` uses `ByteBufCodecs.holderRegistry(Registries.DIMENSION_TYPE)`. Stock `MappedRegistry.listElements()` iterates the `byId` array and `RegistrySynchronization.packRegistries` preserves that sequence. The receiver registers entries in incoming order. Its index is independent of the Join level-key set and of whether the Registry Data entry body came from the known pack or was sent as NBT.

The original registry loader, Registry Data codec and receiver-side loader verify the following IDs from the stock 26.4 data pack. The Java test checks these indices with both an empty known-pack set and the built-in `minecraft:core` pack accepted. The native appender resolves the requested type from the caller's exact CONFIGURATION order. A missing type fails encoding. Stock IDs describe the vanilla data pack, and an active custom data pack can change the table.

| ID | Stock dimension type key |
| --- | --- |
| `0` | `minecraft:overworld` |
| `1` | `minecraft:overworld_caves` |
| `2` | `minecraft:the_end` |
| `3` | `minecraft:the_nether` |

- CONFIGURATION must establish compatible type values and their referenced registries and tags before PLAY binds its codec. Full type payloads use `DimensionType.NETWORK_CODEC`, including references to `infiniburn` block tags, optional timelines and an optional default world clock. The Java fixture builds the stock world registries and static tag lookups in memory for both known-pack paths.
- `ServerPlayer.createCommonSpawnInfo` takes the registered type, level key, flat state and sea level from the destination level, and both game modes, last death location and portal cooldown from the player. Use the loaded level's metadata. Stock normal Overworld and flat Overworld share type ID `0`. Their sea levels are `63` and `-63` respectively. The stock Nether and End generators report `32` and `0`. A custom level key can share one of the registered types, as the `respawn_custom_level` fixture shows.
- `PlayerList.placeNewPlayer` supplies the server's level keys, player limit, distances, hardcore state and rules, then writes `usesAuthentication()` and `enforceSecureProfile()` as the two Join flags. The stock client builds `ClientLevel` from its resolved dimension type, level key, flat flag and sea level. On cross-level Respawn it uses those fields to create the destination `ClientLevel`.

## Teleport handling boundary

The client applies Player Position and returns the resolved player pose in Accept Teleportation. For a passenger it leaves the pose in place and reports that pose. The independent Player Rotation handler updates the look angles and sends Move Player Rotation with both movement flags clear. A future session owns pending ID matching and the authoritative pose. The stock server checks the pending ID and validates the reported movement before clearing its pending position and routing the report through movement handling. The native parser preserves IEEE floating-point values for the caller's movement policy and uses the repository's bounded VarInt reader. This slice leaves connection framing transforms and PLAY lifecycle integration to the caller.
