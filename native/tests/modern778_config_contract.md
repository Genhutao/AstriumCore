# Minecraft Java 26.4 CONFIGURATION (protocol 778)

The goldens in [modern778_config.hex](modern778_config.hex) come from the stock client and server dispatch codecs and `Varint21LengthFieldPrepender`. The Java 25 generator decodes and re-encodes the packets in memory. It bootstraps built-in registries for codecs that need them. `python native/tests/modern778_config_verify.py --mojang` checks the pinned JAR hashes, verifies the goldens from both stock codecs, and compiles and runs the isolated C++ self-test. On Windows, run it from an x64 Visual Studio developer command prompt or pass an alternate compiler with `--cxx`.

The native codec reads decoded serverbound packet views and writes uncompressed clientbound frames. It rejects malformed UTF-8, enforces the stock UTF-16 length limits, and matches the stock enum and boolean decoding behavior. Its Disconnect appender accepts literal text and encodes the matching anonymous NBT string, including Java modified UTF-8. The shared 774 NBT writer's anonymous-root API takes a compound, and the LOGIN disconnect helper writes JSON, so neither is suitable for this literal packet.

| Direction | ID | Implemented payload |
| --- | --- | --- |
| Serverbound | `0x00` | Locale (UTF-8, max 16 UTF-16 units), signed view byte, chat mode VarInt, chat colors boolean, unsigned model mask byte, main hand VarInt, text filter boolean, server-listing boolean, particle status VarInt. Chat and particle IDs wrap modulo three, unknown main-hand IDs select left, and nonzero booleans are true. |
| Serverbound | `0x07` | VarInt count (max 64), followed by namespace, ID, and version UTF-8 strings for each pack. |
| Serverbound | `0x03` | Empty finish acknowledgement. |
| Clientbound | `0x02` | Trusted context-free NBT Component. A plain reason is `TAG_String` (`0x08`), a big-endian unsigned 16-bit byte count, and modified UTF-8 bytes. |
| Clientbound | `0x03` | Empty finish. |
| Clientbound | `0x0D` | VarInt count and set of feature Identifiers. Stock defaults encode `minecraft:vanilla`. |
| Clientbound | `0x0F` | VarInt count and the same three strings per pack. The stock built-in core descriptor is `minecraft`, `core`, `26.4`. |

## Verified contracts for subsequent work

These packets have fixture coverage for their wire shape and packet IDs. Their native codecs and session behavior are outside this slice.

| Clientbound packet | CONFIGURATION ID | Wire contract |
| --- | --- | --- |
| Registry Data | `0x07` | Registry Identifier, VarInt entry count, then each entry Identifier and a one-byte presence flag followed by anonymous network NBT when present. The registry's own element codec governs the NBT, which can have a non-compound root. |
| Update Tags | `0x0E` | VarInt registry count, then registry Identifier and VarInt tag count for each registry. Each tag has an Identifier, VarInt entry count, and VarInt numeric entry IDs in that registry's ID space. |
| Post Effects | `0x0A` | VarInt count and a list of shader post-effect Identifiers. The same packet is registered in PLAY at `0x54`. |
| Commands | `0x15` | VarInt node count, node records, then root node index VarInt. The same packet is registered in PLAY at `0x11`. |

- `ServerConfigurationPacketListenerImpl.startConfiguration()` sends feature flags before requesting known packs. `SynchronizeRegistriesTask.handleResponse(List<KnownPack>, Consumer<Packet<?>>)` requires exact ordered list equality before using the offered packs. Every other response causes the task to use an empty known-pack set. `RegistrySynchronization.packRegistries` walks `RegistryDataLoader.SYNCHRONIZED_REGISTRIES` and omits NBT only when the entry's own registration pack is known. The task sends registry packets before tags. The stock client accumulates both and builds its registries on Finish Configuration before sending its acknowledgement.
- `ClientboundCommandsPacket` uses a flags byte per node. Low two bits select root `0`, literal `1`, or argument `2`. The other bits are executable `0x04`, redirect `0x08`, custom suggestions `0x10`, and restricted `0x20`. After the flags, it writes the VarInt child count and each child index as a VarInt, then a VarInt redirect index if present. The root has no extra fields. A literal adds its UTF-8 name. An argument adds its UTF-8 name, a `COMMAND_ARGUMENT_TYPE` registry ID VarInt and that type's payload, then a `COMMAND_SUGGESTION_TYPE` registry ID VarInt and type-specific payload if it has custom suggestions. The fixture's executable `word` argument is registry ID `62` with singleton payload and `ask_server` suggestion ID `0` with singleton payload.
- `ClientCommonPacketListenerImpl.handlePostEffects` calls `LocalPlayer.setActivePostEffects(List<Identifier>)`. It throws before `LocalPlayer` exists, so the CONFIGURATION registration is unsuitable for sending post effects during an initial join.
