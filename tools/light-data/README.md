# Minecraft 1.21.11 light metadata

Generate from a local copy of the official bundled 1.21.11 server. Python 3.11 and Java 21 or newer are required. The exporter initializes the block registry in a temporary directory using the server and dependencies embedded in the bundle. It verifies the bundle and member hashes before loading their classes.

```bash
python -B tools/light-data/gen_light_data.py --server-bundle _testserver/cache/mojang_1.21.11.jar
python -B tools/light-data/gen_light_data.py --server-bundle _testserver/cache/mojang_1.21.11.jar --check
```

The exporter checks all 29,671 IDs, canonical property assignments, and default states against the input of the native block registry generator. `--blocks` accepts another location for that input. The input digest must match the digest in the generated native registry.

The extractor calls `BlockState.getLightBlock()`, `BlockState.getLightEmission()`, and `LightEngine.getOcclusionShape(state, direction)` in the pinned server bytecode. It verifies the direction order `[down, up, north, south, west, east]` and opposite indices `direction ^ 1`. All in-plane face coordinates lie on 1/16 steps. Before compression the extractor compares the 16×16 masks with `Shapes.faceShapeOccludes` for 10,448 pairs of opposing shapes in both argument orders. Two masks can share a class when their full closure rows are identical. The generated arrays occupy 30,636 bytes before linker alignment. They contain 29,671 state-to-profile bytes, 123 seven-byte profiles, and 26 32-bit face closure rows.

For a downward direct-sky edge, the lower state must have zero `getLightBlock()`, and the upper state's `DOWN` face and lower state's `UP` face must leave some part of the square open. Both layers' ordinary edges require an open face and spend `max(1, target.getLightBlock())` light levels. For example, dry oak bottom slab state 13131 has zero scalar opacity and a fully closed `DOWN` face. Dry oak fence states 6779 and 6795 also have zero scalar opacity and their effective light faces are empty. Light crosses the air-to-slab edge from above at level 15. The next downward edge closes, and adjacent sky columns supply level 14 to the fences below.
