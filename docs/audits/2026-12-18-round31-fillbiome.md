# 第 31 轮审计：`/fillbiome`（真实群系覆盖 + 区块重发 + `biomes.dat` 持久化）

日期：2026-12-18
基线：`761d186`（第 30 轮；执行器 79，占位 4；`/fillbiome` 仍是"缺群系写回通道"占位）。
目标：实现真实 `/fillbiome <from> <to> <biome>`：按原版 4 格量化 cell 语义覆盖区块群系；覆盖叠加在
存档 region NBT 或 worldgen 基础群系之上（不改写原 base）；写入后让所有在线连接重发已发送区块
（`Level Chunk With Light 0x2C`，客户端看到新群系）；覆盖持久化到 `<world>/biomes.dat` 侧车，重启保持。

## 结果

- 真实执行器 **79 → 80**；"明确报错"占位 **4 → 3**：`data place recipe`。
- `heavy_join_probe`（fish-of-thieves，真实宿主）新增检查 `server.fillbiome_command`（16/16 子条件）与
  `server.fillbiome_persist` **PASS**（见下）；其他目标同样运行。
- `CommandExecutionSelfTest`：**416/416 PASS**（406 + 10 项 `/fillbiome` 断言）；`CommandSelfTest` 35/35、
  `TabTrim` 12/12、`PermissionSelfTest` 54/54。

## 实测证据（fish-of-thieves，`evidence.server_fillbiome`，16/16 子条件全真）

| 命令 / 观测 | 实际结果 |
|---|---|
| `/fillbiome` | `Usage: /fillbiome <x1> <y1> <z1> <x2> <y2> <z2> <biome>` |
| `/fillbiome 0 -64 0 15 -49 15 minecraft:nope` | `Unknown biome: minecraft:nope` |
| `/fillbiome 0 -64 0 15 -49 15 #minecraft:is_forest` | `Biome tags are not supported by /fillbiome in this runtime: #minecraft:is_forest (...)` |
| `/fillbiome 0 -64 0 15 -49 15 replace minecraft:desert` | `Biome filter replacement (/fillbiome ... replace <filter>) is not supported ...` |
| `/fillbiome 0 -100 0 15 15 15 minecraft:desert` | `That position is out of this world!` |
| `/fillbiome -8000 -64 -8000 8000 319 8000 minecraft:desert` | `Too many blocks in the specified volume (maximum 32768, but specified 97548192381)` |
| `/fillbiome 2000 -64 2000 2015 -49 2015 minecraft:desert` | `That position is not loaded` |
| `/fillbiome ~ ~ ~ ~ ~ ~ minecraft:jungle`（bot 服务端位置 (0.5,-59,0.5) → 量化 `0,-60,0`） | `1 biome entry/entries set between 0, -60, 0 and 0, -60, 0`；重发 `0x2C` 后区块 (0,0) 第 0 段 cell 16 = wire id 28（`minecraft:jungle`，由 config Registry Data 的 `minecraft:worldgen/biome` 条目序独立推出） |
| `/fillbiome 0 -64 0 15 -49 15 minecraft:desert` | `64 biome entry/entries set between 0, -64, 0 and 12, -52, 12`；host.log `biome resync: resent 49 chunk(s) Level Chunk With Light(0x2C)`；重发后区块 (0,0) 第 0 段 64 cell 全为 wire id 14（`minecraft:desert`）；第 5 段保持原值（与 join 时一致）；原第 0 段首 cell=40（plains） |
| `/fillbiome 16 -64 0 31 -49 15 minecraft:taiga` | `64 biome entry/entries set between 16, -64, 0 and 28, -52, 12`；重发后区块 (1,0) 第 0 段 64 cell 全为 wire id 55（`minecraft:taiga`） |
| 重启后重连（`5b`，`evidence.restart_persist.biome`） | `<world>/biomes.dat`（420 字节，2 区块）存在；host2.log `[biomes] 侧车已加载: 2 个区块的群系覆盖`；新会话首屏 `0x2C` 解码：区块 (0,0) 第 0 段全 14、区块 (1,0) 第 0 段全 55（`desert_ok=true`, `taiga_ok=true`） |

16 项子条件：usage、未知群系、tag、replace、越界、过大、未装载、相对坐标回复、相对 cell 为 jungle、
desert 回复、desert 重发 0x2C、desert 第 0 段全 desert、其他段不变、taiga 回复、taiga 重发 0x2C、
taiga 第 0 段全 taiga 全部为真。

## 实现

| 组件 | 说明 |
|---|---|
| `native/src/bridge/biome_overrides.{h,cpp}`（新） | 每区块稀疏覆盖表（`cell index(0..1535) → wire biome id(0..64)`）；`fill_region(已量化 bbox, wire_id)`：先全量校验涉及区块已装载（全有或全无）→ 按步长 4 遍历 4×4×4 cell 原点写入 cell → bump generation → 请求 chunk 重发 → 原子写回侧车；`apply_chunk(cx,cz,cells_1536)` 叠加覆盖并返回被覆盖段掩码；`set_region_dir`（由 store 在 `load_region` 时传入 region 目录，推导 `<world>/biomes.dat` 并加载；目录变化清空重载）；`generation()`/`save()`/`reset()`/`chunk_count()`。侧车格式：`MCBIOME1` + u32 chunk 数 + 每区块 `i32 cx, i32 cz, u32 n, n×(u16 cell, u8 wire)`（小端、排序确定、`.tmp` 原子替换、损坏/截断明确告警并保持空表）。 |
| `store.h/.cpp` | `mc_store_chunk_is_loaded(s,cx,cz)`（`lookup_chunk` 非空；越界/未载入=0）；`mc_store_load_region` 调 `set_region_dir(region_dir)`。 |
| `worldgen.h/.cpp` | `mc_worldgen_biome_wire_id(key)`：任意群系 key → 线缆 biome id（tag 生成注册表 `minecraft:worldgen/biome` 条目序）；未知 -1。 |
| `chunk_packet.cpp` | `ChunkSideCache` 记录覆盖代际（变化即清空已解析存档侧数据缓存）；`apply_biome_overrides(cx,cz,side)` 把覆盖叠加到基础群系（存档 NBT 解码的 `load_chunk_side` 与 worldgen `fill_worldgen_side` 两条路径；未解码段先铺 plains(40) 再叠加，仅拷贝被覆盖段，避免未初始化 cell 上线）；`biome_sections` 掩码并入被覆盖段。 |
| `play_state.h` / `acceptor.cpp` | `PlaySlot::chunk_resync_requested` 原子标志；`play_request_chunk_resync_all()` 给所有在线槽置位；连接线程 ≤200ms 循环内取 flag → 用 `send_play_chunk_delta` 重发 `chunk_view.sent` 中全部区块（Chunk Batch Start → `Level Chunk With Light 0x2C` → Finished），日志记录重发数量。 |
| `jvm_host.cpp` / `NativeBridge` | JNI `worldBiomeWireId(String)`、`worldFillBiome(minX..maxZ, wireId, int[] counts)`（0=成功；-1 未装载；-2 非法；-3 已应用/重发但侧车写回失败）。 |
| `FillBiomeCommand`（新） | 原版 1.21.11 语义：坐标量化 `(v>>2)<<2`；bbox 三轴跨度体积 vs gamerule `max_block_modifications`（默认 32768）；y ∈ [-64,319]；区块未装载；成功文案 `%s biome entry/entries set between %s, %s, %s and %s, %s, %s`（数量=cell 数、坐标为量化 bbox min/max）；错误 `Unknown biome: X`、`That position is not loaded`、`That position is out of this world!`、`Too many blocks in the specified volume (maximum N, but specified M)`；`~`/`~N` 以玩家发送者位置为基准；`#tag` 与 `replace <filter>` 明确报不支持；补全群系 key。权限 `minecraft.command.fillbiome`。 |
| `BuiltinCommandRegistry` | `IMPLEMENTED` 79→80；删除 `fillbiome` 占位（剩余 3）。 |
| `CommandExecutionSelfTest` | `EXPECTED_IMPLEMENTED` 80；10 项断言：usage、缺 biome、tag 不支持、replace 过滤不支持、y 越界、体积过大、控制台相对坐标明确拒绝、非法坐标、独立 JVM 无 native 明确报不可用、量化函数静态断言。 |
| `heavy_join_probe` | 引入 `worldgen_probe.parse_chunk_payload`；`biome_wire_ids_from_registry(config Registry Data)` 得真实 wire id；`decode_chunk_biomes()` 解析 `0x2C` 群系调色板；4b-duodecies：错误路径（未知群系/tag/replace/越界/过大/未装载）、相对坐标填充（bot 位置量化 cell = jungle）、区块 (0,0) 第 0 段全 desert、区块 (1,0) 第 0 段全 taiga、重发 `0x2C` 帧校验、其他段保持不变；5b 重启后从重连首屏 `0x2C` 校验 desert/taiga 持久化。 |

## 边界与未覆盖（如实）

- **不支持**：`/fillbiome ... replace <filter>`（按群系/标签过滤替换）、群系标签（`#minecraft:is_forest` 等）——明确报错，不静默忽略；仅支持直接群系 id。
- **坐标**：支持绝对整数与玩家 `~`/`~N`；控制台相对坐标明确拒绝（无命令源坐标）；`^` 局部坐标不支持。`/fillbiome` 仅主世界（本运行时无多维度世界存储）。
- **区块装载判定**：`mc_store_chunk_is_loaded`（store 已载入/已生成；非按玩家视距实时过滤）——比原版"已加载区块"略宽（store 载入范围内的未生成空区块也算已装载；区域外/未载入仍报未装载）。
- **群系标签/数据包自定义群系**：wire id 只从内置 tag 生成注册表的 `minecraft:worldgen/biome` 解析；mod/数据包新增群系未注入该表时返回未知群系。
- **覆盖粒度/性能**：覆盖表只记录被填充 cell；`/fillbiome` 后所有在线连接重发其**全部**已发送区块（非仅受影响区块；单玩家 7×7 视距约 225 区块；20 人时成本更高，未做受影响区块差量）；侧车每次写入全量序列化（测试规模足够；超大世界未做分片）。
- **持久化**：`<world>/biomes.dat` 独立侧车（不写入 region NBT 的 section biomes）；`--region-write-dir` 导出路径不携带群系覆盖；`/fillbiome` 不触发区块 dirty 标记（region NBT 本体不因群系变更被重写）。
- 剩余 3 个占位：`data place recipe`。

## 回归

- 三目标 join：`fish-of-thieves` / `artifacts` / `big-globe` 均 `JOIN_OK`；`server.fillbiome_command`
  与 `server.fillbiome_persist` 全部 PASS（fish 16/16；artifacts/big-globe 同样全真）；既有
  `attribute` / `debug` / `publish` / `setidletimeout` / `idle_kick` / `modblock_persistence` /
  `spectate` / `transfer` 等保持 PASS；仅剩 2 项静态注册表边界失败。
- 标准 rel 重建后：`worldgen_probe` **59/59 PASS**（`--out` 用绝对路径；此前用相对 `--out build/wg-r31`
  时 host cwd 与相对 `--store-attach` 组合会导致 bot 段找不到世界而 4 项失败——用第 29 轮 heavy-r11 复跑
  同样 55/59，确认是探针调用路径问题而非本轮代码；绝对路径下 59/59，含 saved fixture 区块字节不变、
  worldgen 群系/高度图/光照全部一致）；红石 44/44、流体 12/12、`mob_probe` pass=True（`failed=[]`）、
  `functional_probe` op 41/41 & nonop 32/32、`container_round2` 57/57。
- 全量严格屏幕（heavy-r12 + r12z）：`initialized=95 failed=0`、`strict root-init=19/19`、exit=0。
- 自测：`CommandExecutionSelfTest` **416/416**（406 + 10 项 `/fillbiome` 断言）、`CommandSelfTest` 35/35、
  `TabTrim` 12/12、`PermissionSelfTest` 54/54。
