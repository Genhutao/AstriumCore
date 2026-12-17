# 第 32 轮审计：`/data`（命令存储全量 + 玩家实体 NBT 只读子集 + 原版错误语义）

日期：2026-12-18
基线：`94a3f3a`（第 31 轮；执行器 80，占位 3；`/data` 仍是"缺实体/方块实体 NBT 读写数据源"占位）。
目标：实现 `/data` 的真实可用数据面：
1. **命令存储** `storage <namespace:path>` 全量：`get [path] [scale]`、`merge <nbt>`、`remove <path>`、
   `modify <path> <append|insert <index>|merge|prepend|set> <value <snbt>|from storage <id> [path]|from entity <player> [path]>`
   —— SNBT 解析/序列化 + NBT 路径（键 / `[n]` / `[]` 读）+ 原版文案 + 落盘 `<world>/data/command_storage_<ns>.dat`
   （gzip NBT，根 `{data:{...}}`），重启保持；
2. **玩家实体 NBT 只读子集**（真实数据源）：`Health`（实体池真实血量）、`Pos`、`Rotation`（真实位置/朝向）、
   `UUID`、`Dimension`（`"minecraft:overworld"`）；`get [path] [scale]` 全套文案/错误；`merge/modify/remove entity`
   按原版对玩家报 `Unable to modify player data`；
3. **明确不支持**：`block` 分支（本运行时无方块实体 NBT 视图，读/写均明确报错）、`modify` 的 `string` 源、
   路径复合过滤 `[{...}]`/引号键、写入/删除的 `[]` 路径、非玩家实体（选择器层仅玩家）。

## 结果

- 真实执行器 **80 → 81**；"明确报错"占位 **3 → 2**：`place recipe`。
- `CommandExecutionSelfTest`：**453/453 PASS**（416 + 37 项 `/data` 断言）；`CommandSelfTest` 35/35、
  `TabTrim` 12/12、`PermissionSelfTest` 54/54。
- `heavy_join_probe`（fish-of-thieves，真实宿主）新增检查 `server.data_command` 与 `server.data_persist`
  **PASS**（见下）；其他目标同样运行。

## 实现

| 组件 | 说明 |
|---|---|
| `Snbt`（新，`com.mcchajian.rt.command`） | SNBT 解析：Compound/List/类型数组 `[B;]/[I;]/[L;]`、双/单引号字符串 + 转义、无引号安全串、数值后缀 `b/s/l/f/d`、`true/false` → byte；SNBT 序列化（无空格文本：`{a:1,b:"x:y",c:[1,2,3],d:{x:1.5d}}`；安全串不加引号，含 `:`/空/特殊字符加引号转义）；NBT 路径解析与求值（键、`[n]`、`[]` 读；`get`/`remove`/`numericValue`；复合过滤/引号键/负下标明确报错）。 |
| `CommandStorage`（新） | 存储 id 规范化（`namespace:path`，缺命名空间补 `minecraft:`）；按命名空间落盘 `<world>/data/command_storage_<ns>.dat`（gzip；标准 NBT 文件带空根名 `{data:{...}}`，读取兼容带/不带根名）；世界目录：`mcchajian.storage.dir` → `MCCHAJIAN_LEVEL_DAT` 父目录（宿主真实 world 目录）→ `NativePlayerData.serverDir()` → cwd；`peek`（只读，不落盘）/`open`（修改用）/`save`（`.tmp` 原子替换，失败抛错）/`reload`/`resetForTest`；缓存按命名空间。 |
| `DataCommand`（新） | `get/merge/remove/modify` × `block/entity/storage`；消息对齐原版：`Storage %s has the following contents: %s`、`%s has the following entity data: %s`、`%s in storage %s after scale factor of %.2f is %d`、`%s on %s after scale factor of %.2f is %d`、`Modified storage %s`、`Can't get %s; tag doesn't exist`、`Can't get %s; only numeric tags are allowed`、`Nothing changed. The specified properties already have these values`、`This argument accepts a single NBT value`、`Expected a list: got %s`、`Expected an object: got %s`、`Invalid list index: %s`、`Unable to modify player data`；显式错误：`Block-entity NBT access is not implemented ...`、`The 'string' source of /data modify is not implemented ...`、`No entity was found: <token>`、`Invalid NBT: ...`、`Invalid NBT path: ...`；SNBT 参数按余下 token 以空格拼接（`{a: 1, b: 2}` 形式可用；引号内空格在命令分词层无法保留，见边界）；`set` 自动创建缺失中间 compound、列表下标越界/元素类型不匹配明确报错。权限 `minecraft.command.data`。 |
| `BuiltinCommandRegistry` | `IMPLEMENTED` 80→81；删除 `data` 占位（剩余 2）。 |
| `CommandExecutionSelfTest` | `EXPECTED_IMPLEMENTED` 81；13j：37 项断言（独立临时存储目录，含 usage/未知动作/目标、实体不存在、block 读/写不支持、空存储查询、merge、整读 SNBT、单路径/scale/字符串引号、缺失路径/非数值 scale、merge 无变化、append/insert/prepend/set 下标/merge 操作/from storage、remove 下标/缺失、列表类型不匹配、非法 NBT、string 源不支持、set 标量、落盘文件存在、清缓存后从磁盘重载）；`gap` 测试保留 `/recipe`。 |
| `heavy_join_probe` | 4b-quaterdecies：`/data` 错误路径 + 存储全流程（merge→整读/单路径/scale/字符串引号→append/insert/prepend/set c[1]/merge d/from storage/remove c[2]/set a=5）+ 玩家实体 `get`（Health 10.0f、Pos、Pos[0]、Pos[0] 缩放、Health 缩放、Dimension、整体文档、缺失路径）+ `merge/modify/remove entity` → `Unable to modify player data` + block 读/写不支持；5b 重启后 `bot3` 读 `probe:test` 的 `a=5` 与 `c=[0,11,2,3,4]`，校验 `world/data/command_storage_probe.dat` 存在；`server.data_command`、`server.data_persist`。 |

## 实测证据（fish-of-thieves，`evidence.server_data`，38/38 子条件全真）

| 命令 / 观测 | 实际结果 |
|---|---|
| `/data` | `Usage: /data <get|merge|modify|remove> <block|entity|storage> ...` |
| `/data bogus storage x` / `/data get bogus x` | `Unknown data action: bogus` / `Unknown data target: bogus` |
| `/data get block 0 100 0`、`/data merge block 0 100 0 {a:1}` | `Block-entity NBT access is not implemented by this runtime (no BlockEntity NBT view; containers/block entities are managed natively); nothing was read or modified.` |
| `/data get storage probe:test`（首次） | `Storage probe:test has the following contents: {}` |
| `/data merge storage probe:test {a:1,b:"x:y",c:[1,2,3],d:{x:1.5d}}` | `Modified storage probe:test` |
| `/data get storage probe:test` | `Storage probe:test has the following contents: {a:1,b:"x:y",c:[1,2,3],d:{x:1.5d}}` |
| `/data get storage probe:test a` / `a 10` | `... contents: 1` / `a in storage probe:test after scale factor of 10.00 is 10` |
| `/data get storage probe:test b` | `Storage probe:test has the following contents: "x:y"` |
| `/data get storage probe:test nope` / `b 10` | `Can't get nope; tag doesn't exist` / `Can't get b; only numeric tags are allowed` |
| `/data merge storage probe:test {a:1}`（无变化） | `Nothing changed. The specified properties already have these values` |
| `/data modify storage probe:test c append value 4` → `get c` | `[1,2,3,4]` |
| `... c insert 1 value 99` → `get c` | `[1,99,2,3,4]` |
| `... c prepend value 0` → `get c` | `[0,1,99,2,3,4]` |
| `... c[1] set value 11` → `get c` | `[0,11,99,2,3,4]` |
| `... d merge value {y:2.5d}` → `get d` | `{x:1.5d,y:2.5d}` |
| `... e set from storage probe:test a` → `get e` | `1` |
| `/data remove storage probe:test c[2]` → `get c` | `Modified storage probe:test` → `[0,11,2,3,4]` |
| `/data remove storage probe:test nope` | `Can't get nope; tag doesn't exist` |
| `... c append value "str"` | `List element type mismatch: expected 3, got 8` |
| `/data merge storage probe:test [1,2]` | `Invalid NBT: Expected a compound tag, got list` |
| `... a set string abc` | `The 'string' source of /data modify is not implemented ...; nothing was modified.` |
| `... a set value 5` → `get a` | `5` |
| `/data get entity HeavyProbe Health` | `HeavyProbe has the following entity data: 10.0f`（真实池血量，前序属性测试钳制为 10） |
| `/data get entity HeavyProbe Pos` | `HeavyProbe has the following entity data: [0.5d,-59.0d,0.5d]` |
| `/data get entity HeavyProbe Pos[0]` / `Pos[0] 2` | `... 0.5d` / `Pos[0] on HeavyProbe after scale factor of 2.00 is 1` |
| `/data get entity HeavyProbe Health 10` | `Health on HeavyProbe after scale factor of 10.00 is 100` |
| `/data get entity HeavyProbe Dimension` | `HeavyProbe has the following entity data: "minecraft:overworld"` |
| `/data get entity HeavyProbe` | `HeavyProbe has the following entity data: {Health:10.0f,Pos:[0.5d,-59.0d,0.5d],Rotation:[0.0f,0.0f],UUID:[I;-1165002893,239219210,-1534726045,501084418],Dimension:"minecraft:overworld"}` |
| `/data get entity HeavyProbe NoSuch` / `Nobody Health` | `Can't get NoSuch; tag doesn't exist` / `No entity was found: Nobody` |
| `/data merge entity HeavyProbe {Health:20.0f}`、`modify entity ...`、`remove entity ...` | 均为 `Unable to modify player data` |
| 重启后（`5b`，`evidence.restart_persist.data`） | `world/data/command_storage_probe.dat`（93 字节）存在；`bot3` 读回 `probe:test a` = `5`、`c` = `[0,11,2,3,4]`（`a_ok=true`, `c_ok=true`） |

host.log 每次修改均记录 `[data] 命令存储已写回: <world>/data/command_storage_probe.dat`。

## 边界与未覆盖（如实）

- **`block` 分支未实现**：无方块实体 NBT 视图；`/data get|merge|modify|remove block ...` 明确报
  `Block-entity NBT access is not implemented ...`，不伪造 `The target block is not a block entity`。
- **玩家实体 NBT 仅只读子集**：`Health/Pos/Rotation/UUID/Dimension`；不含 `Inventory`、属性、PDC、`Air/Fire/OnGround`
  等无真实数据源字段；非玩家实体（`@e`/生物/掉落物）不在选择器层内 → `No entity was found`；玩家修改按原版
  `Unable to modify player data`。
- **SNBT/路径子集**：`modify` 的 `string` 源未实现（明确报错）；路径复合过滤 `[{...}]`、引号键、负下标未实现
  （明确报错）；`[]` 仅 get/from 读；`merge` 顶层对非 compound 报 `Invalid NBT: Expected a compound tag, got ...`；
  `modify ... merge` 无变化时按 `Nothing changed...` 报错（原版该操作是否报错未逐字节核对，属边界）。
- **命令分词**：运行时命令分词按空白切分且不做引号处理；SNBT 值通过余下 token 以单空格拼接恢复（`{a: 1, b: 2}`
  可解析），但**引号内多空格会被压缩为一个**（如 `"a  b"` → `"a b"`），且含 `"` 后跟空格的复杂值不保证逐字保留。
- **存储文件格式**：`{data:{...}}` gzip NBT（无 `DataVersion` 字段；本运行时自身读写不依赖它）；不参与
  `--region-write-dir` 导出；与单玩家旧版 `command_storage_*.dat` 兼容未验证。
- 序列化输出为无空格 SNBT 纯文本（原版为着色组件 `TextComponentTagVisitor`，可能带不同空格/颜色）；
  字符串引号规则按安全字符集近似（`true/false`/数字形字符串加引号）。
## 回归

- 三目标 join：`fish-of-thieves` / `artifacts` / `big-globe` 均 `JOIN_OK`；`server.data_command`（38/38）与
  `server.data_persist` 全部 PASS；既有 `fillbiome` / `debug` / `publish` / `attribute` / `setidletimeout` /
  `idle_kick` / `modblock_persistence` / `spectate` / `transfer` 等保持 PASS；仅剩 2 项静态注册表边界失败。
- 全量严格屏幕（heavy-r12 + r12z）：`initialized=95 failed=0`、`strict root-init=19/19`、exit=0。
- 本轮为 Java-only（无 native 改动）；native 相关回归沿用第 31 轮同一二进制（`worldgen_probe` 59/59、红石
  44/44、流体 12/12、`mob_probe` pass、`functional_probe` 41/41 & 32/32、`container_round2` 57/57）。
- 自测：`CommandExecutionSelfTest` **453/453**、`CommandSelfTest` 35/35、`TabTrim` 12/12、
  `PermissionSelfTest` 54/54。

- 剩余 2 个占位：`place recipe`。
