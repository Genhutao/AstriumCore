# round 128：`/locate biome` 升级为「已载入存档 attrs + 世界生成」混合最近搜索（半径 1024）

- 日期：2026-12-28 15:50–17:35 +08:00
- 目标：objective 第 1 项（剩余原版命令）。round 128 最终报告 §2.5 记录：`/locate biome` 仅 ±64 已载入存档扫描（`LocateCommand`），`/locate structure` 不支持。本轮把 `/locate biome` 扩为：
  1. **真实混合数据源**：已载入存档区块用真实存档群系（attrs side 表）；其余区块在非 flat 世界用世界生成列群系 cell；**flat 世界不搜索 worldgen**（不编造未载入群系）；
  2. 半径 ±64 → **1024**；最近代表点 = origin 在该 4×4 cell 内的最近点（返回坐标必属目标群系 cell）；`(d2, x, z)` 确定性取最近；
  3. 新增纯世界生成 C ABI `mc_worldgen_locate_biome`（供探针独立 brute-force 校验）与宿主 JNI `worldLocateBiome`（混合 attrs+worldgen）。
- 分支/提交：`protocol-393-play-verifier`（父提交 `9da211c` B4-107；只推该分支；`FabricApiClassLoader.java` 既有脏文件不暂存）。
- 轮次：goal round 128。

## 0. 结论（先看）

| 项 | 基线（`9da211c` B4-107） | **本轮（B4-108）** |
| --- | --- | --- |
| `/locate biome` 数据源 | 仅已载入存档（`world.getBiome`）±64 格、4 格步长 | **混合**：attrs 已载入存档区块 + 世界生成（非 flat 时）/**1024 格**；flat 世界仅存档且回复注明 `worldgen disabled for flat world` |
| 最近性/坐标 | 采样点 = origin+dx（dx 为 4 的倍数）；±64 外报未找到 | 4×4 cell 网格；代表点 = origin 在 cell 内的最近点；按 `(d2, x, z)` 确定性最近；支持 `badlands`（wire id 0） |
| 未找到 | `... only loaded save biome data is searchable` | 区分 worldgen 启用/禁用：`searched loaded save chunks and worldgen columns within 1024 blocks` / `... loaded save chunks within 1024 blocks; worldgen disabled for flat world ...`（不编造坐标） |
| 纯 C ABI | — | `mc_worldgen_locate_biome(seed, dim, wire_id, ox, oz, radius, outx, outz)`（dim 0/1/2、wire id 0..64、radius 1..8192；0 找到 / 1 未找到 / -1 非法） |
| 探针（worldgen） | 130/130 | **160/160 PASS**（+30：纯 C ABI 12 项对独立 Python brute-force；真实 host+bot `/locate biome` 18 项对独立 Python 混合模型） |
| 自测 | 515/515 | **520/520**（+5：structure 不支持/未知群系/无世界/tab） |
| command_probe（flat fixture） | 499 | **501/501**（+2：flat 存档命中 + 注明 worldgen disabled；缺席群系不编造） |
| 回归 | r183 33/33；heavy 13/13 | **runner r188 33/33 PASS**（`17:17:55–17:36:24`；worldgen **160/160**、command 501、selftest 520、redstone 26、worldtime 24、container 66、managed-early 9、dimension 14、end-portal 17、screen 19/19 95/95 469/RSS 677）；**heavy r188 13/13 首跑全绿**（`17:36–18:14:43`，`failed=[]`；fillbiome + 重启持久化全真） |

**诚实边界**：① `/locate structure` 仍不支持（无结构索引数据源）；② attrs 侧群系 id 空间与 worldgen 线缆 id 不同，经 `mc_attrs_biome_name` → `mc_worldgen_biome_wire_id` 换算；attrs 本地 id 0 既表示「未知」又可能是 badlands，故**已载入存档区块里的 badlands 无法通过 attrs 识别**（`mc_attrs_biome_name(0)=nullptr`，与既有 `worldBiomeAt` 对 0 的处理一致）；非存档区块的 badlands 由 worldgen 正常命中（探针验证 `(132,-17)`）；③ 半径上限 1024（vanilla 6400；未找到时明确报 within 1024，不伪造）；④ `/fillbiome` 运行期覆盖不反映在 locate（读存档/世界生成基础群系）；⑤ worldgen 群系为列群系（y 取发送者 y；当前实现所有维度群系列常量，与 0x2C 群系 cell 一致）。

## 1. 原生实现

### 1.1 纯世界生成 locate（`native/src/world/worldgen.{h,cpp}`）
- `int mc_worldgen_locate_biome(std::int64_t seed, int dimension, int wire_id, int origin_x, int origin_z, int radius, int* out_x, int* out_z)`：
  - 参数校验：`out` 非空、dim∈{0,1,2}、wire_id∈[0,64]（**0 合法 = badlands**）、radius∈[1,8192]、origin 在 ±30,000,000；非法返回 -1。
  - 以 origin 所在 chunk 为中心按 Chebyshev 环（r=0..`(radius+15)/16+2`）遍历 chunk；块包围盒最小距离 > radius（或 > 当前最优）即跳过；每 chunk 用 `chunk_biome_cells_dim` 取 4×4 列群系 cell（24×64 中第 0 段；列常量）。
  - 每个 cell 代表点 `rx=clamp(origin_x, x0, x0+3)`、`rz=clamp(origin_z, z0, z0+3)`；`d2=(rx-ox)²+(rz-oz)²`；≤ radius² 且 cell==wire_id 时按 `(d2, rx, rz)` 确定性取最小。
  - 环终止：第 r 环内任意区块距 origin 的最近可能距离下界 `ring_min = r==0 ? 0 : r*16-15`；`ring_min² > best_d2` 即停。
- `mc_worldgen_chunk_biomes_dim` 未改；复用同一列群系数据源（0x2C 群系 cell 同源）。

### 1.2 宿主混合 locate（`native/src/host/jvm_host.cpp` JNI `worldLocateBiome`）
- 签名 `worldLocateBiome(int wireId, int originX, int originY, int originZ, int radius)` → `int[4]{found, x, z, flags}`（flags bit0=worldgen 启用、bit1=半径内检查过 attrs 区块）；参数非法/无 store 返回 null（Java 回退旧 ±64 已载入扫描）。
- 每 chunk：
  - `mc_attrs_has_biomes(store, cx, cz)`（新增，attrs.cpp：`find_chunk && has_biomes`，全 badlands 的存档区块也算有群系）为真 → **存档优先**：cell 群系取 `mc_attrs_biome(store, rx, originY, rz)`，经 `mc_attrs_biome_name` → `mc_worldgen_biome_wire_id` 转成线缆 id 后与目标比较；
  - 否则：仅当 `mc_store_worldgen_enabled(store)`（新增 getter，= 装载时解析的 worldgen 开关；flat 世界为 0）时用 `mc_worldgen_chunk_biomes_dim(seed,dim,cx,cz)` 的 cell；flat 世界跳过（不搜索未载入区块）；
  - 环遍历/包围盒剪枝/代表点/`(d2,x,z)` 取最近/环终止与纯 worldgen 实现同构。
- 新增 store getter：`mc_store_worldgen_enabled` / `mc_store_worldgen_seed`（store.h/cpp，读取装载时解析的 `worldgen_enabled` / `worldgen_seed`）。
- 新增 attrs API：`mc_attrs_has_biomes`（attrs.h/cpp）。
- 说明：attrs side 表覆盖 store 装载范围内的存档区块（`--store-area` 决定），超出范围区块走 worldgen（或 flat 跳过）；`/fillbiome` 覆盖不参与。

## 2. 命令层（`LocateCommand.java`）

- native 路径（`NativeBridge.worldBiomeWireId(targetKey)` + `worldLocateBiome(..., SEARCH_RADIUS=1024)`）：
  - 找到：`The nearest <key> is at [x, y, z] (D blocks away; searched loaded save + worldgen within 1024 blocks)`；flat：`(D blocks away; searched loaded save chunks within 1024 blocks; worldgen disabled for flat world)`；`D=round(hypot(x-ox, z-oz))`。
  - 未找到：`Could not find biome <key> within 1024 blocks of [ox, oy, oz]; biome at origin is <origin> (searched loaded save chunks and worldgen columns within 1024 blocks).`；flat：`(searched loaded save chunks within 1024 blocks; worldgen disabled for flat world)`（无存档数据时附 `(no saved biome data)`）。
  - 来源探测：先 `world.getBiome(origin)`（真实数据源；不可用则明确报错，不伪装未找到）。
- 回退：native 未绑定/异常（纯 JVM、自测、无世界数据）→ 旧 ±64 已载入扫描（消息保持 `only loaded save biome data is searchable`）。
- 不变：未知群系 `Unknown biome: ...`；`/locate structure` 仍 `Locating structures is not supported: this runtime has no structure generation/index data source (only /locate biome is implemented).`；tab 补全（`biome`/群系名）；权限 `minecraft.command.locate`。
- 类注释更新（混合数据源/1024/代表点/flat/边界）。

## 3. 验证

### 3.1 纯 C ABI 对独立 brute-force（`worldgen_probe.py` 新增 `run_locate_cabi_checks`）
- **12/12 PASS**（`--no-bot` 总 **134/134 PASS**；旧 122）：
  - `locate_cabi.wire_ids`：swamp 54、jungle 28、desert 14、badlands **0**、plains 40、mushroom_fields 33、soul_sand_valley 49、the_end 56；
  - 主世界 origin (0,0) 对独立 Python brute-force（`locate_bruteforce`：4×4 cell 网格、同代表点/同 `(d2,x,z)` 键，直接调 `chunk_biomes_dim`）：swamp `(36,-57)` d2=4545、jungle `(-81,84)` d2=13617、desert `(120,20)` d2=14800、badlands `(132,-17)` d2=17713（**wire id 0 目标**）、plains `(48,20)` d2=2704 —— 全部与 C ABI 输出逐坐标一致；
  - 半径边界：swamp 在 radius=64 → `1`（未找到；代表点距 67.4），radius=68 → `0` 且 `(36,-57)`；
  - 缺席群系 `mushroom_fields`（有效注册 id 33，13 群系世界生成中不存在）radius 1024 → `1`；确定性重复 → 同坐标；
  - 下界（dim=1）`soul_sand_valley` radius 512 → `(64,0)` 与 brute-force 一致；末地（dim=2）`the_end` → origin cell `(0,0)`；
  - 非法参数（dim=3、wire 65、wire -1、radius 0）→ 全 `-1`。

### 3.2 真实 host+bot 运行时（`worldgen_probe.py` 新增 `run_locate_checks`，非 flat 世界）
- 世界：`stage_world(..., region_files={'r.0.0.mca'}, patch_noise=True)`；host `--store-attach world/region --store-area 4` → attrs 覆盖存档区块 (0..3)²=16 chunk（plains），其余走 worldgen（seed 2357701890557313181）；bot spawn (0,-59,0)。
- 独立 Python 混合期望（`locate_hybrid_expected`）：每个 cell 若所在 chunk `mc_attrs_has_biomes` 为真 → attrs 群系（本地 id → name → wire id），否则 worldgen cell；同代表点/同 `(d2,x,z)`。
- **18/18 PASS**（完整 probe **160/160 PASS**，旧 130；`/locate` 全部在真实 host 上由协议 bot 发送命令并解析回执）：
  - `locate.model_wire_ids`；`plains` → `[0,-59,0]` 0 blocks（attrs 命中，worldgen 会给出 (48,20) 54 格）；`swamp` → `[36,-59,-57]` 67 blocks；`badlands` → `[132,-59,-17]` 133 blocks；`jungle` → `[-81,-59,84]` 117 blocks；`desert` → `[120,-59,20]` 122 blocks —— 5 个群系的坐标/距离/y/作用域 3 项断言（共 15）全真；
  - `locate.absent_biome_not_found_within_1024`：`Could not find biome minecraft:mushroom_fields within 1024 blocks of [0, -59, 0]; biome at origin is minecraft:plains (searched loaded save chunks and worldgen columns within 1024 blocks).`；
  - `locate.deterministic_repeat_same_reply`：重复 `/locate biome swamp` 回执逐字一致。

### 3.3 flat 世界（`command_probe.py`，fixture worldgen 禁用）
- **501/501 PASS**（旧 499；新增 2 项 + 既有 locate 5 项保持）：
  - `/locate biome plains` → 仍在已载入存档命中（`[0,-59,0]` 附近，±64 断言通过；回执含 `searched loaded save chunks within 1024 blocks` 与 `worldgen disabled for flat world`）；
  - `/locate biome mushroom_fields` → `Could not find biome minecraft:mushroom_fields within 1024 blocks ... (searched loaded save chunks within 1024 blocks; worldgen disabled for flat world)`（不编造 worldgen 命中）；
  - 既有：found in loaded save / ±64 / distance / deterministic / unknown / structure unsupported / nonop 权限。

### 3.4 自测（独立 JVM，无 native）
- `CommandExecutionSelfTest`：**520/520 PASS**（旧 515；+5）：`locate.structure unsupported explicit`、`locate.unknown biome explicit`、`locate.no world`、`tab.locate action [biome]`、`tab.locate biome names include plains`。

## 4. 回归

- **runner r188（低负载，33 项：A 22 + B 9 + C 2）**：见 §4.2（r185/r186/r187 的慢机探针窗口问题 → 三轮加固，见 §4.3）；**heavy `--all` r187**：见 §4.1。

### 4.1 重型 `--all`（round 128）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`17:36–18:14:43`，独立运行无并发，exit 0）；证据：`build/tmp/lead17/r188-evidence/join-r188-final.log` 与 `slugs/<slug>.json`。

- **13/13 首跑全绿**（`failed=[]`，无重试）：cc-tweaked 117.0s、artifacts 127.6s、farmers-delight 117.6s、magic-vibe 148.8s、graveyard 217.6s、streams-reflowing 133.5s（wire_only）、prefab 131.3s、friends-and-foes 195.2s、decocraft 233.0s、roadweaver 118.6s（wire_only）、roguelikedungeons 119.7s（saved-world diff）、big-globe 386.7s、fish-of-thieves 242.8s；均 `root_init=true join=true`（本机该时段整体偏慢，仍全部首跑通过）。
- 全部 slug 的 `server.fillbiome_command`（含 round 126 tag 6 项）与重启持久化（big-globe/decocraft/fish：`forest_ok/pyramid_ok/desert_ok/taiga_ok`）保持全真；round 127/128 的 worldtime/locate/attrs 改动未引入重型回归。

### 4.2 runner r188（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r188 --log build/tmp/lead17/rel-r188`（`17:17:55–17:36:24`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal **17/17**、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone **26/26**（红石回归 155）、cprobe-worldsim PASS、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting **16/16**、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **520/520**、rel-crafting 15、rel-container 66、rel-command **501/501**、rel-func-op 45、rel-func-nonop 36、rel-harvest **44/44**、rel-mob **14/14**、rel-dimension 14。
- **C 2**：worldgen **160/160**（含 round 128 locate 30 项）；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 677**。
- 证据：`build/tmp/lead17/r188-evidence/`（`runrel-full-r188.log`、`rel-r188/` 日志、`rel-r188-results/`、`worldgen-r184c.log`、`cmdprobe-r184c.log`、`selftest-r184a.log`）。

### 4.3 runner r185 首跑与探针加固（诚实记录）

- r185（`16:03:03–16:22:37`）：**30/33 PASS**，失败 3 项均为**慢机时序/传输稳定性**，非本轮 locate/attrs 语义回归：
  1. `rel-enchanting`：probe 在最后一段（书架/高功率附魔点击）时 `ConnectionAbortedError(10053)`；host 日志显示 host 以 `--hold-seconds 14` 到点正常停服（`holding for 14 s` → `G1-OK`，无崩溃 marker），probe 运行略超 14s。**加固**：`run_rel.sh` 的 rel-enchanting `--seconds 14 → 32`。
  2. `rel-harvest`：`stone.wood_pick.dropped` / `.count1` 在挖掉瞬间采样到 `entity=0 meta=[]`（`0x01 Add Entity`/`0x61 Set Entity Data` 包晚于固定 0.9s 窗口到达；块破坏/变空气断言已通过）。**加固**：`harvest_probe.break_block` 在期望掉落时轮询掉落包至 2.5s（块破坏仍由真实 0x08 更新判定），`case` 传入 `wait_item_id`。
  3. `rel-mob`：`time_midnight` 失败——`/time set midnight` 后固定 `time.sleep(0.6)` 即检查回执含 `18000`，慢机回执未到。**加固**：`mob_probe` 改用 `wait_for(..., 4.0)`。
- 单跑验证（新 host/region，`16:24:37–16:26:35`）：enchanting **16/16 PASS**、harvest **44/44 PASS**、mob **14/14 PASS（failed=[]）**。随后重跑 runner r186 见 §4.2。
- 说明：3 项加固只放宽等待/主机保持时间与轮询掉落包，**不改任何生产语义/断言真值**；r185 的 locate/worldgen/命令/其余项全绿（worldgen 160/160、command 501、selftest 520 亦通过）。
- **r186（`16:26:46–16:45:48`）：30/33 PASS**，失败 3 项（与 r185 不同，仍为慢机/探针窗口问题，均非 locate/attrs 语义回归；host 日志无崩溃 marker、`G1-OK`）：
  1. `rel-end-portal`：`tp_to_stronghold` 的 `wait_sync`（4s）未在窗口内收到入服后第一条 `/tp` 的 `Synchronize Player Position(0x46)`（host 日志确有 `[player] server teleport ... packet46` 与 `Java /tp adopted`）。**加固**：两处 `/tp` 的 `wait_sync` 4s → 6s，超时后重发一次 `/tp` 再等 6s。
  2. `rel-redstone`：`repeater_interact_delay` 失败；host 日志显示交互已真实生效（`old_state=6860 new_state=6876` = `delay=3`），但紧随的 `/cmdstate` 命令在 tick 198 出现 **11.16s** 执行卡顿（`exec_ns=11160865700`），探针 `state()` 原 3.0s 等待返回空/旧值。**加固**：`state()` 等待 3.0s → 12.0s（仍以真实 `/cmdstate` 回执为准）。
  3. `rel-command`：`pardon ProbeB` 时 `ConnectionAborted` / `ProbeB did not reach PLAY`；host 日志显示 `--hold-seconds 60` 到点自动停服（探针 501 检查在慢机下约 63s，到 ban/pardon 段被停服截断）。**加固**：`run_rel.sh` rel-command `--seconds 60 → 120`、超时 300 → 360；`command_probe._start_bot` 对「无明确错误但 timeout 内未到 PLAY」的瞬态也关闭重试（明确错误如重名/白名单仍立即返回）；`run_bot` 返回前关闭失败 bot。
- 加固后单跑（`16:49:47–16:57:13`）：end-portal **17/17 PASS**（`16:49:47`）、redstone **26/26 PASS（failed=[]，`16:53:21–16:57:13`）**、command_probe **501/501 PASS**（`16:52:10–16:53:13`，63s，证明 60s hold 确实不足）。随后全量 runner r187 见下。
- **r187（`16:57:20–17:16:17`）：32/33 PASS**，仅 `rel-command` 失败 1 项：`help.op contains setblock/fill/ban/effect/whitelist` —— `/help` 输出分多条 System Chat 到达，`p.run('/help','Available commands (')` 收到表头即返回，慢机下其余行晚到导致部分文本漏收（help 列表本身的 42 行/分页内容未被改动，`/help ` 单条主题与 nonop 隐藏均通过）。**加固**：新增 `_help_text(bot)` 轮询直到帮助文本连续 ~0.2s 不再增长（或 3s 超时）再断言；`help.op lists new commands` 由 `p.expect` 改为对完整文本的 `p.check`（断言数量不变）。
- 加固后 command_probe 单跑（`17:16:45–17:17:48`）：**501/501 PASS（failed=[]，63s）**。随后全量 runner r188 见 §4.2。

## 5. 调试记录（均非语义失败）

1. attrs 与 worldgen 的群系 id 空间不同：`mc_attrs_biome` 返回 side 表本地 id（`plains=1`），`worldBiomeWireId` 返回线缆 id（`plains=40`）；初版 JNI 直接比较导致存档群系全部不匹配（flat 下 `/locate biome plains` 未找到、非 flat 下 attrs 覆盖被忽略）。修复：`mc_attrs_biome_name` → `mc_worldgen_biome_wire_id` 换算；探针期望模型同步换算后，`plains` 命中 attrs `(0,-59,0)`，其余目标命中 worldgen 与 brute-force 一致。
2. `worldgen_probe` 缺 `import math` 导致 bot locate 段 `NameError`；补 import 后全绿。
3. 行尾：`attrs.{h,cpp}` 按 HEAD LF 规范（避免整文件 CRLF diff）。
4. r185 首跑 3 项失败（enchanting/harvest/mob）均为时序/传输稳定性（host hold 14s 到点、掉落包晚到、时间回执晚到），已加固探针并单跑通过；见 §4.3。

## 6. 边界（诚实）

1. `/locate structure` 仍不支持（无结构生成/索引数据源）；本轮只闭合 `/locate biome`。
2. **已载入存档区块的 badlands**：attrs 本地 id 0 与「无群系/未知」同值，`mc_attrs_biome_name(0)=nullptr` → attrs 分支不能识别 badlands；非 attrs 区块由 worldgen 正常命中（探针 `(132,-17)`）。与既有 `worldBiomeAt` 对 0 的处理一致。
3. 搜索半径 1024（vanilla 6400）；超出报 within 1024，不编造；未找到搜索在 1024 半径内为 O(chunks)（探针实测缺席群系约 1~2s 内返回）。
4. flat 世界搜索仅覆盖已载入存档区块（attrs 覆盖 = store 装载范围 `--store-area` 内存在的 region 区块）；不读取/生成未载入区域。
5. `/fillbiome` 覆盖不反映在 locate；worldgen 群系为列群系（y 取发送者 y）；当前实现所有维度群系列常量，与 0x2C cell 一致。
6. 坐标 y 取发送者 y（非原版 surface sample y）；代表点 = cell 内最近点（非原版中心采样），但返回坐标必在目标群系 cell 内。

## 7. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `9da211c` B4-107）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 入库：`native/src/world/worldgen.{h,cpp}`、`native/src/bridge/store.{h,cpp}`、`native/src/bridge/attrs.{h,cpp}`、`native/src/host/jvm_host.cpp`、`java/rt/src/com/mcchajian/rt/NativeBridge.java`、`java/rt/src/com/mcchajian/rt/command/builtin/LocateCommand.java`、`java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`、`tools/server-bench/worldgen_probe.py`、`tools/server-bench/command_probe.py`、本审计。
- 不暂存 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先：① `/locate structure`（固定站点 + 结构索引，或明确边界）；② `/gamerule randomTickSpeed` / `doFireTick`（接 worldplay 随机刻/火 tick 门控）；③ `/data block`（BE NBT 视图）/`/place feature`；④ 更新最终差距报告（`/locate biome` 闭合、剩余清单）。
