# Paper / vanilla 基础设施比对缺口报告

> **目标**：系统性地把 AstriumCore 的服务端基础设施与成熟实现（Paper 1.21.11 / vanilla 1.21.11）比对，
> 找出**真实缺口**——尤其是「方法级 UOE 之外」的**子系统级缺失**与**静默缺失**。
>
> **写域声明**：本报告只读分析，仅写入 `docs/Paper比对缺口报告.md` 与 `build/tmp/paper-gap/**`；
> **未修改任何产品代码 / native 代码 / scripts**。
>
> 快照时间：2026-12-10 22:0x（+08）· 仓库 `J:\MC-chajian` · Paper API `1.21.11-R0.1-20260511.115010-91` ·
> Paper 服务端 `paper-1.21.11.jar`（Mojang 映射）· 我方构建 `java/rt/build/classes`（2026-12-10 20:51，2626 类）

---

## 0. 摘要（先看这 8 个数字）

| 指标 | 数值 | 说明 |
| --- | --- | --- |
| 比对维度 | **79** | ≥40 达标；覆盖 API 树 + Paper/DS 扩展 + 子系统 |
| Paper 能力面 | **2236 类 / 12731 方法** | paper-api jar 全签名（javap）口径 |
| 我方签名面 | **2150 类 / 13526 方法** | 生成壳 4779 + 诚实 UOE 229 + 真实现 2983 + 抽象声明 5472 + 假值/空实现 63 |
| 我方运行时实现 | **273 个具体类 / 4482 方法** | 真实现 3021，诚实 UOE **1005**，假值 98 |
| **零运行时实现的维度** | **60 / 79** | 类/方法在，但**没有任何实现对象**（最危险） |
| 类级静默缺失 | **113**（其中真实 6，107 为 `$N` 匿名内部类） | 生成器覆盖率高，但不是 100% |
| 方法级静默缺失 | **326** | 插件调用 → `NoSuchMethodError`（Bukkit 门面独占 191） |
| Paper 有真实现、我方只有壳 | **4679** | 其中大量是**纯 Java 库**可直接移植的默认实现 |

**一句话结论**：**签名面（99.7%）与「世界数据 + 网络 + 存档 + 插件宿主」已成熟，但「玩法子系统」几乎整体缺失；
真正的危险不是 1005 处诚实 UOE，而是 60 个维度无实现、约 320 种事件注册成功却永不触发、191 个 Bukkit 门面方法干脆不存在。**

---

## 0.1 审计口径与方法（可复现）

### 数据源（全部本地，未联网）

| 用途 | 文件 |
| --- | --- |
| Paper API 全签名（权威"应有能力"清单） | `reference/api/paper-api-1.21.11-R0.1-20260511.115010-91.jar` |
| Paper/vanilla 真实实现（语义证据） | `_testserver/versions/1.21.11/paper-1.21.11.jar`（Mojang 映射，9983 类） |
| 我方运行时类（字节码真值） | `java/rt/build/classes`（2626 类） |
| 我们的生成 API 声明 | `tools/codegen/gen-api/**`（1648 文件） |
| 手写实现 | `java/rt/src/**`（391 文件 / 98k LOC） |

### 方法（脚本全部在 `build/tmp/paper-gap/`）

1. `paper_side.py` → `paper_dims.json`：按 79 个维度前缀归类 Paper 类/方法数。
2. `bytecode_audit.py` → `ours.json`、`paper_api_code_all.json`：
   对**每一个类**跑 `javap -p -c -s`，按字节码把**每个方法**判成 5 类：
   - `real`（真干活）· `abstract`（接口声明无体）· `empty`（void 空体）
   - `shell`（**生成壳**：方法体恰为 `throw new UOE("stub")`，通过字节码里的 `// String stub` 判定）
   - `uoe`（**诚实否决**：抛 UOE 且带**写明的理由**字符串，可能是条件分支）
   - `fake`（**假值**：纯常量返回 null/false/0，无字段读取、无调用）
3. `aggregate_final.py` → `dims_final.json / dims_final.tsv`：按维度汇总 + 类/方法级差集 + 实现类归属。
4. `subsystem_scan.py` → `subsystem_scan.tsv`：跨 native/Java 树的子系统关键词证据扫描（仅作线索，结论以读代码为准）。
5. `evidence_javap.py` → `evidence/*.txt`：Paper 关键实现的**方法级字节码骨架**（只保留 invoke/field/分支），用于行为语义核对。

### 复现命令（摘）

```bash
python build/tmp/paper-gap/paper_side.py
python build/tmp/paper-gap/bytecode_audit.py          # ~3-4 min（2626 + 2236 类 javap）
python build/tmp/paper-gap/aggregate_final.py
python build/tmp/paper-gap/evidence_javap.py
javap -p -c -cp _testserver/versions/1.21.11/paper-1.21.11.jar net.minecraft.server.level.ServerLevel
javap -p -c -cp reference/api/paper-api-*.jar org.bukkit.event.HandlerList
```

### 已知局限（不粉饰）

- **审计快照 = 20:51 完整构建（2626 类）**。审计/写作期间仓库仍在被并发构建（22:07 已出现 2631 类的更新构建），
  本报告计数对应该快照；重跑 `bytecode_audit.py + aggregate_final.py` 即刷新。关键结论已按**当前源码**复核：
  `HandlerList` 仍无实现类、`Bukkit` 仍只有 35 个 `public static`、`McWorld` 仍 44 处「缺 Chunk」、
  `McServer` 仍 3 处「缺多世界管理系统」、`blockupdates` 仍未被宿主引用 —— 头号缺口未变。
- `java/rt/build/classes` 为 **20:51 的完整构建**；有 **4 个源文件**在构建后改动
  （`McPlayer.java`、`McBlock.java`、`BlockRegistry.java`、`FabricApiSurface.java`），对本报告计数影响 <1%；
  这 4 个文件的行为结论另按**源码**复核（§4）。
- `skip-runtime.txt`（手写白名单 282 条）里被生成器跳过的 181 个类，Paper 侧签名由**直接 javap jar**补齐，
  因此 Paper 口径是「jar 全量」，不是「api-index 的 2055」。
- `fake` 判定会把「合法常量 getter」一并纳入（例如 `World.getMaxHeight()=320`），§3 只列**语义上会骗人**的那些。
- Paper 侧「有真实现」含 paper-api 自带的**纯 Java 库**（YAML/序列化/Vector/noise 等），不是服务端基础设施，§6 单列。

---

## 1. 维度总览表（79 维度）

> 列口径：`Paper 类/方法` = paper-api jar；`我们声明` = 我们运行期实际加载的类（生成壳+手写）；
> `声明层桩+UOE` = 声明了但抛 UOE（`shell` + 诚实 `uoe`）；
> `运行时实现类` = `com.mcchajian.rt.*` 里**真的实现了该维度 Bukkit 接口**的具体类数（同机 infra 类不计）；
> `实现真方法` = 上述实现类里的 `real` 方法数；
> `类级缺失`/`方法级缺失` = 相对 Paper 的差集（插件侧 → `NoClassDefFoundError` / `NoSuchMethodError`）；
> `Paper有实现我们只桩` = Paper 该类该方法**有真实现**（默认方法或库实现），我们只是抛 UOE —— **不需要服务端基础设施就能补**。

| # | 维度 | Paper 类/方法 | 我们声明类/方法 | 声明桩(UOE) | 运行时实现类 | 实现真方法 | 类级缺失 | 方法级缺失 | Paper有实现我们只桩 | 判态 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | 实体核心(Entity/LivingEntity/Player) | 241 / 1810 | 239 / 1873 | 173 | 9 | 666 | 2 | 24 | 161 | 🟡 部分(缺类) |
| 2 | 核心 API(Server/World/Location/Material) | 133 / 1715 | 111 / 1571 | 344 | 18 | 518 | 27 | 215 | 250 | 🟡 部分(缺类) |
| 3 | 背包/物品(Inventory/ItemStack) | 74 / 551 | 74 / 624 | 80 | 36 | 312 | 2 | 35 | 48 | 🟡 部分(缺类) |
| 4 | 事件: 实体 | 90 / 526 | 90 / 594 | 473 | 0 | 0 | 0 | 5 | 460 | ❌❌ 无实现 |
| 5 | 事件: 玩家 | 90 / 518 | 90 / 563 | 460 | 0 | 0 | 1 | 0 | 446 | ❌❌ 无实现 |
| 6 | Paper DataComponent 体系 | 117 / 451 | 116 / 454 | 87 | 2 | 12 | 1 | 0 | 87 | ❌ 近壳 |
| 7 | 方块 API 核心(Block/BlockState) | 64 / 432 | 69 / 511 | 27 | 3 | 81 | 0 | 0 | 18 | 🟡 部分 |
| 8 | 物品元数据 ItemMeta | 45 / 421 | 49 / 466 | 9 | 1 | 84 | 0 | 10 | 8 | 🟡 部分 |
| 9 | 插件生命周期/PluginManager | 45 / 336 | 38 / 341 | 114 | 14 | 120 | 8 | 21 | 98 | 🟡 部分(缺类) |
| 10 | Material 旧体系 | 98 / 311 | 68 / 460 | 298 | 0 | 0 | 30 | 0 | 297 | ❌ 废弃API/明确不实现 |
| 11 | Paper 其它扩展 | 85 / 306 | 82 / 310 | 123 | 1 | 10 | 3 | 2 | 119 | ❌ 近壳 |
| 12 | Paper Registry Data(含 dialog) | 77 / 292 | 74 / 297 | 41 | 0 | 0 | 3 | 0 | 41 | ❌❌ 无实现 |
| 13 | 配置(YAML/序列化) | 21 / 279 | 21 / 288 | 1 | 11 | 101 | 0 | 0 | 0 | ✅ 纯Java库(YAML)已移植 |
| 14 | 事件: 方块 | 50 / 271 | 50 / 278 | 249 | 1 | 7 | 0 | 4 | 245 | ❌ 近壳 |
| 15 | Paper 玩家事件 | 46 / 241 | 44 / 251 | 229 | 0 | 0 | 2 | 0 | 227 | ❌❌ 无实现 |
| 16 | 方块数据: 具体类型 | 123 / 232 | 123 / 280 | 9 | 0 | 0 | 0 | 0 | 9 | ❌❌ 无实现 |
| 17 | 工具(Vector/BoundingBox/Face) | 27 / 227 | 27 / 233 | 40 | 0 | 0 | 0 | 0 | 38 | ✅ 纯Java库已移植 |
| 18 | Destroystokyo 其它扩展 | 48 / 225 | 48 / 230 | 124 | 0 | 0 | 0 | 2 | 121 | ❌❌ 无实现 |
| 19 | Destroystokyo 实体事件 | 33 / 161 | 33 / 180 | 159 | 0 | 0 | 0 | 0 | 159 | ❌❌ 无实现 |
| 20 | Paper 实体事件 | 25 / 160 | 25 / 174 | 156 | 0 | 0 | 0 | 0 | 156 | ❌❌ 无实现 |
| 21 | Destroystokyo 玩家事件 | 21 / 156 | 21 / 160 | 152 | 0 | 0 | 0 | 0 | 152 | ❌❌ 无实现 |
| 22 | 事件: 背包 | 31 / 151 | 31 / 170 | 137 | 0 | 0 | 0 | 0 | 137 | ❌❌ 无实现 |
| 23 | 命令体系 | 26 / 140 | 25 / 166 | 55 | 41 | 248 | 1 | 2 | 34 | 🟡 部分(缺类) |
| 24 | 计分板 | 13 / 134 | 12 / 143 | 14 | 14 | 201 | 1 | 0 | 10 | 🟡 部分(缺类) |
| 25 | Paper Brigadier 命令 | 32 / 131 | 31 / 133 | 64 | 0 | 0 | 1 | 1 | 64 | ❌❌ 无实现 |
| 26 | Destroystokyo 服务端事件 | 16 / 128 | 16 / 140 | 128 | 0 | 0 | 0 | 0 | 106 | ❌❌ 无实现 |
| 27 | Timings 性能分析 | 29 / 112 | 21 / 120 | 104 | 0 | 0 | 8 | 0 | 92 | ❌ 明确否决(无timings) |
| 28 | other | 14 / 111 | 12 / 113 | 83 | 0 | 0 | 0 | 0 | 87 | — |
| 29 | Paper Registry API | 32 / 105 | 32 / 110 | 58 | 0 | 0 | 0 | 0 | 58 | ❌❌ 无实现 |
| 30 | 事件: 世界 | 22 / 104 | 22 / 110 | 98 | 0 | 0 | 0 | 0 | 98 | ❌❌ 无实现 |
| 31 | Paper 其它事件 | 21 / 103 | 21 / 107 | 96 | 0 | 0 | 0 | 0 | 96 | ❌❌ 无实现 |
| 32 | 世界生成器 API | 13 / 100 | 12 / 100 | 40 | 1 | 3 | 1 | 0 | 30 | ❌ 近壳 |
| 33 | 对话系统 | 25 / 96 | 24 / 101 | 79 | 0 | 0 | 1 | 0 | 67 | ❌❌ 无实现 |
| 34 | 方块数据: 基础(定向/含水/可模拟) | 26 / 89 | 26 / 97 | 1 | 0 | 0 | 0 | 0 | 1 | ❌❌ 无实现 |
| 35 | 地图渲染 | 12 / 85 | 13 / 97 | 11 | 0 | 0 | 0 | 2 | 9 | ❌❌ 无实现 |
| 36 | Paper 数学工具 | 10 / 77 | 9 / 83 | 46 | 0 | 0 | 1 | 0 | 46 | ❌❌ 无实现 |
| 37 | 药水/效果 | 9 / 74 | 11 / 90 | 10 | 0 | 0 | 0 | 1 | 8 | ❌❌ 无实现 |
| 38 | Paper 方块事件 | 14 / 72 | 14 / 72 | 72 | 0 | 0 | 0 | 0 | 72 | ❌❌ 无实现 |
| 39 | 权限体系 | 9 / 66 | 8 / 87 | 2 | 17 | 172 | 1 | 0 | 0 | 🟡 部分(缺类) |
| 40 | Timings 附属工具 | 9 / 63 | 9 / 69 | 67 | 0 | 0 | 0 | 0 | 61 | ❌ 明确否决(无timings) |
| 41 | 背包视图 | 13 / 61 | 13 / 75 | 0 | 0 | 0 | 0 | 0 | 0 | ❌❌ 无实现 |
| 42 | 事件: 服务端 | 15 / 60 | 15 / 62 | 58 | 0 | 0 | 0 | 0 | 56 | ❌❌ 无实现 |
| 43 | 附魔 | 19 / 55 | 5 / 45 | 25 | 0 | 0 | 15 | 2 | 8 | ❌❌ 无实现 |
| 44 | 调度器 Scheduler | 4 / 55 | 4 / 55 | 0 | 38 | 160 | 0 | 0 | 0 | 🟡 部分 |
| 45 | Paper Tag 工具 | 7 / 53 | 7 / 54 | 36 | 0 | 0 | 0 | 0 | 33 | ❌❌ 无实现 |
| 46 | 噪声/群系源工具(noise) | 6 / 53 | 6 / 53 | 0 | 0 | 0 | 0 | 0 | 0 | ✅ 纯Java库已移植 |
| 47 | Paper Registry Keys | 46 / 46 | 46 / 46 | 46 | 0 | 0 | 0 | 0 | 46 | ❌❌ 无实现 |
| 48 | 事件: 载具 | 11 / 45 | 11 / 45 | 45 | 0 | 0 | 0 | 0 | 45 | ❌❌ 无实现 |
| 49 | BossBar | 7 / 43 | 7 / 48 | 0 | 7 | 83 | 0 | 0 | 0 | 🟡 部分 |
| 50 | 元数据 | 10 / 43 | 10 / 45 | 21 | 0 | 0 | 0 | 0 | 19 | ❌❌ 无实现 |
| 51 | Destroystokyo 方块事件 | 6 / 41 | 6 / 46 | 37 | 0 | 0 | 0 | 0 | 37 | ❌❌ 无实现 |
| 52 | 方块 API 其余(箱子/告示牌/容器) | 8 / 40 | 8 / 46 | 25 | 0 | 0 | 0 | 0 | 24 | ❌❌ 无实现 |
| 53 | Paper 方块扩展 | 16 / 39 | 13 / 33 | 5 | 0 | 0 | 3 | 0 | 5 | ❌❌ 无实现 |
| 54 | 持久化数据容器 | 9 / 39 | 9 / 45 | 20 | 2 | 18 | 0 | 0 | 19 | ❌ 近壳 |
| 55 | 属性/修饰符 | 6 / 37 | 7 / 50 | 0 | 0 | 0 | 0 | 0 | 0 | ❌❌ 无实现 |
| 56 | Paper Datapack API | 9 / 36 | 9 / 40 | 6 | 0 | 0 | 0 | 0 | 6 | ❌❌ 无实现 |
| 57 | Paper 区域调度/ThreadedRegions | 8 / 32 | 8 / 36 | 7 | 0 | 0 | 0 | 0 | 7 | ❌❌ 无区域调度 |
| 58 | 结构 API | 3 / 30 | 3 / 30 | 0 | 0 | 0 | 0 | 0 | 0 | ❌❌ 无实现 |
| 59 | Paper 实体扩展(追踪/击退/包) | 12 / 29 | 12 / 35 | 1 | 0 | 0 | 0 | 0 | 1 | ❌❌ 无实现 |
| 60 | 进度/成就 | 6 / 29 | 6 / 30 | 1 | 0 | 0 | 0 | 0 | 1 | ❌❌ 无实现 |
| 61 | 事件核心(Event/HandlerList/优先级) | 8 / 29 | 7 / 28 | 15 | 17 | 30 | 1 | 0 | 14 | 🟡 部分(缺类) |
| 62 | 伤害类型 | 6 / 25 | 10 / 44 | 2 | 0 | 0 | 0 | 0 | 1 | ❌❌ 无实现 |
| 63 | 事件: 附魔 | 2 / 25 | 2 / 26 | 25 | 0 | 0 | 0 | 0 | 25 | ❌❌ 无实现 |
| 64 | 事件: 天气 | 7 / 25 | 7 / 31 | 19 | 0 | 0 | 0 | 0 | 19 | ❌❌ 无实现 |
| 65 | 帮助系统 | 7 / 25 | 7 / 28 | 19 | 0 | 0 | 0 | 0 | 17 | ❌❌ 无实现 |
| 66 | 战利品表 API | 5 / 23 | 5 / 25 | 15 | 0 | 0 | 0 | 0 | 14 | ❌❌ 无实现 |
| 67 | Paper 连接/玩家会话 | 7 / 21 | 7 / 21 | 0 | 0 | 0 | 0 | 0 | 0 | ❌❌ 无实现 |
| 68 | 实体: 矿车 | 7 / 21 | 7 / 21 | 0 | 0 | 0 | 0 | 0 | 0 | ❌❌ 有类型无行为 |
| 69 | 玩家 Profile | 3 / 19 | 3 / 21 | 0 | 0 | 0 | 0 | 0 | 0 | ❌❌ 无实现 |
| 70 | 事件: 挂饰/画 | 5 / 18 | 5 / 20 | 16 | 0 | 0 | 0 | 0 | 16 | ❌❌ 无实现 |
| 71 | 事件: 袭击 | 6 / 18 | 6 / 20 | 16 | 0 | 0 | 0 | 0 | 16 | ❌❌ 无实现 |
| 72 | Paper 服务端事件 | 4 / 14 | 4 / 18 | 10 | 0 | 0 | 0 | 0 | 10 | ❌❌ 无实现 |
| 73 | 方块: 旗帜模式 | 2 / 13 | 4 / 27 | 6 | 0 | 0 | 0 | 0 | 6 | ❌❌ 无实现 |
| 74 | 事件: 其它(自定义/发现) | 1 / 9 | 1 / 9 | 9 | 0 | 0 | 0 | 0 | 9 | ❌❌ 无实现 |
| 75 | 封禁名单 | 2 / 7 | 2 / 8 | 0 | 0 | 0 | 0 | 0 | 0 | 🟡 实现存在(泛型口径偏差) |
| 76 | Paper 聊天/组件(adventure) | 5 / 6 | 5 / 9 | 5 | 40 | 195 | 0 | 0 | 4 | 🟡 部分 |
| 77 | 实体子类(动物/怪物/弹射物/载具等) | 1 / 4 | 1 / 4 | 4 | 0 | 0 | 0 | 0 | 4 | ❌❌ 有类型无AI |
| 78 | Tag 定义 | 1 / 1 | 1 / 1 | 1 | 0 | 0 | 0 | 0 | 1 | ❌❌ 无实现 |
| 79 | 实体: 船 | 20 / 0 | 20 / 0 | 0 | 0 | 0 | 0 | 0 | 0 | ❌❌ 有类型无行为 |

**口径修正（读代码后的人工判定，覆盖上表自动判态）**

| 维度 | 自动判态 | 实际判定 | 依据 |
| --- | --- | --- | --- |
| `util` / `util.noise` | XX-no-impl | **✅ 已实现** | `Vector/BoundingBox/noise` 是手写纯 Java 类，无独立"实现类"是对的 |
| `configuration` | partial | **✅ 已实现** | `YamlConfiguration` 等 16 类全实（javap：16 real） |
| `ban` | XX-no-impl | **🟡 有实现** | `McBanList/McBanEntry`（`com.mcchajian.rt.playerdata`）存在；泛型解析把它归到了 `core` |
| `material` | XX-no-impl | **❌ 明确不实现** | 废弃 API；98 类只留 68 类签名，属"明确否决"而非疏漏 |
| `timings` / `timings.util` | XX-no-impl | **❌ 明确否决** | 无 timings 系统（`useTimings` UOE）；见 §5 |
| `paper.threadedregions` | XX-no-impl | **❌❌ 真缺失** | 无区域调度（服务端单 tick 线程） |
| `entity.boat/minecart/sub` | XX-no-impl | **❌❌ 真缺失** | 有 `EntityType` 枚举，无实体行为/AI/物理 |
| `blockdata.*` | XX-no-impl | **🟡 数据有/API 壳** | `stateId→properties` 有真数据，`BlockData` 对象无实现类 |

---

## 2. 深层子系统缺口（最重要 —— 不是方法级，是子系统级）

> 判定：✅ 有且可用 · 🟡 部分/有数据缺行为 · ❌ 完全没有 · ⚠️ 有但有语义偏差
> 严重度：**阻断**（没有它就不算"可用服务端"）/ 玩法 / 体验 / 理论
> 可执行性：**能做**（无前置）/ **需前置**（依赖别的子系统）/ **明确否决**（有理由，不算缺口）
> 工作量：S(<1 周) / M(1–3 周) / L(1–2 月) / XL(>2 月，单人)

| # | 子系统 | 状态 | 证据（文件:行 / 实测） | 严重度 | 可执行性 | 工作量 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | **区块生成 worldgen** | ❌ | 全仓无 `ChunkGenerator` 实现；`McWorld.canGenerateStructures` UOE「level.dat 缺 WorldGenSettings」；`generateTree` UOE「无 TreeType→模板」；native 只有 Anvil **读**与 attrs 数据 | **阻断** | 需前置（需噪声/结构数据/生成管线） | XL |
| 2 | **生物群系源（生成）** | 🟡 | 群系**数据**全链路真实：`attrs` 表 + `McWorld$NativeBiomeProvider` + `getBiome`(已装载区块) 真返回（`McWorld.java:430-500`）；但**未装载区块 → UOE**，无生成器 | 玩法 | 能做（读侧）/ 需前置（生成侧） | M |
| 3 | **实体 AI / 寻路** | ❌ | native/Java 均无 `pathfind/navigation/Goal`（扫描 0 命中）；实体池只有状态字段，`EntityProbe` 是自检 | 玩法 | 能做（但工作量大） | XL |
| 4 | **红石 tick** | ❌ | `native/src/world/blockupdates.h:34` 明确 TODO(G2+)「真实红石供电…尚未实现，当前没有硬编码任何假语义」 | 玩法 | 能做 | L |
| 5 | **流体 tick** | ❌ | 同上（`blockupdates.h:34-36` 流体流动 TODO）；`server LevelTicks.fluidTicks` 无对应物 | 玩法 | 能做 | L |
| 6 | **方块刻引擎** | ⚠️ | 引擎**已实现**：`blockupdates.cpp:522 mc_world_updates_init` / `:595 mc_world_updates_tick`（FIFO 邻居队列 + 延迟堆 + 去重上限）；**但宿主主循环从未调用**（全仓引用仅本 TU）→ 等于没接线 | 玩法 | **能做（接线即可）** | S |
| 7 | **结构生成 / 结构方块** | ❌ | `structure_gen` 0 命中；`org.bukkit.structure` 3 类全壳；无模板/jigsaw/NBT 结构装载 | 玩法 | 需前置（worldgen） | XL |
| 8 | **多世界** | ❌ | `McServer.java:534-544`：`createWorld/unloadWorld` 双重重载 4 个 UOE「缺多世界管理系统实现」；`getWorlds` 只返回单世界；`Join Game` 维度名是**固定表** `join_game.cpp:33-50`（overworld/nether/end 1–3 个，仅注册名） | **阻断**（小游戏/多场景） | 能做（但要先有 #1/#17） | L |
| 9 | **世界边界** | ✅ | `McWorldBorder` 38 方法 36 real + `InitializeBorder(0x2A)` 广播（`Bootstrap.onTick` joinSyncTick）；`warningTime` 等过程语义未实测 | 体验 | 能做 | S |
| 10 | **玩家会话数据恢复** | ✅ / ❌ | **数据**恢复有：`acceptor.cpp:5838-5856` 进服 `mc_playerdata_session_begin`（读 `.dat`），`:5319-5350` 退服 `session_end` 写回；**连接级会话续存/重连恢复没有** | 体验 | 能做 | M |
| 11 | **Watchdog（卡死检测）** | ❌ | 全仓无 watchdog（仅 `play_state.cpp:501` keepalive 超时 + `acceptor.cpp:5233 client_timeout_guard`）；单 tick 卡死无告警/强杀 | 阻断（生产） | 能做 | S |
| 12 | **Timings / 性能分析** | ❌ | `co.aikar.timings.*` 全壳；`SimplePluginManager.useTimings` UOE；无 spark/`/timings`；只有零散计数器 | 体验（运维） | 能做 | M |
| 13 | **反作弊** | ❌ | 无速度/飞行/攻击频率校验；移动只做边界 clamp + NaN 拒绝（`play_state.h:558`「拒绝时不修改当前位置」）；无 tick 配额/纠偏封包 | 体验/安全 | 能做 | M |
| 14 | **聊天签名（1.19+）** | ❌ | `acceptor.cpp:4003` `handle_play_chat` 只解析 `chat.message`，**无 signature/链/校验**；`McPlayer` `deleteMessage` UOE「缺聊天签名/删除消息发包通道」 | 体验（正版服） | 能做 | M |
| 15 | **实体追踪范围** | ✅ | `acceptor.cpp:3101/3533-3541` 按 `view_distance` 维护**增量 tracked_chunks**；`acceptor.cpp:2234-2290` 逐连接下发 `Add Entity`；`view_distance` 由客户端包 clamp 2..32 | 玩法 | 能做 | S |
| 16 | **Chunk ticket 系统** | ❌ | `McWorld.java:198`「本运行时无 plugin chunk-ticket 子系统，ticket 必然注册不上」；`addPluginChunkTicket` 返回 **fake false** | 玩法 | 能做（需 #17） | M |
| 17 | **区块按需加载/卸载** | ❌ | 区块池只**预载固定 area×area**（`worldload.h`：`mc_world_load_area(area 1..64)`）；视野内未装载区块发**全 air**（`play_state.h` 注明"协议正确行为"）；`getChunkAt` 6 个 + `getChunkAtAsync` 20 个重载全 UOE（`McWorld.java:947-1040`） | **阻断** | 需前置（#16/#1） | L |
| 18 | **玩家传送门 / 维度切换** | ❌ | `McPlayer.java:2948-2952` 跨世界 `teleport` **明确 UOE**（"静默把坐标写进池但 getWorld() 不变 = 伪造成功传送，故明确拒绝"） | 玩法 | 需前置（#8） | M |
| 19 | **世界生成器 API（自定义）** | ❌ | `WorldCreator`/`ChunkGenerator` 只有签名（10 个 fake getter 默认值）；无 generator 管线 | 玩法 | 需前置（#1） | L |
| 20 | **地图持久化** | ❌ | 无 `MapItemSavedData/map_<id>.dat` 读写；`MapCursor/MapFont` 仅纯 Java 类 | 玩法 | 能做 | M |
| 21 | **成就/进度持久化** | ❌ | `advancement` 6 类全壳；无 player advancement 存读 | 玩法 | 能做 | M |
| 22 | **服务器列表 ping** | 🟡 | `status.cpp:57-71` 有 version/players(max,online)/description；**无 favicon**、无 player sample、无 secure-chat 标志；`status.h` 注释 protocol 写 767（实际 774）= 过期注释 | 体验（对外可见） | 能做 | S |
| 23 | **白名单 / 封禁** | ✅ | `bans.cpp`（531 关键词命中，纯 C++）+ `WhitelistSource/OpsJsonSource` 解析；`/whitelist` 命令族未逐条实测 | 阻断 | 能做 | S |
| 24 | **资源包** | ✅ | `ResourcePackBridge/Wire` + `config_state`（已知包/未知包超时回退）；reload-resource 在建 | 玩法 | 能做 | S |
| 25 | **RCON** | ❌ | 0 命中（`rcon` 仅出现在无关字符串） | 体验（运维） | 能做 | S |
| 26 | **Query 协议** | ❌ | 0 命中（`query` 命中全是内部 `query_capability`） | 体验（运维） | 能做 | S |
| 27 | **服务器图标（favicon）** | ❌ | `status.cpp` JSON 无 `favicon` 字段（0 命中） | 体验 | 能做 | **S**（半天） |
| 28 | **玩家数据（存档/统计/usercache）** | ✅ | `playerdata.cpp`（176 关键词）+ 进/退服 session + `PlayerStatistics` 35 方法 | 阻断 | 能做 | S |
| 29 | **网络压缩 / 加密 / 正版校验** | ✅ | `compress.cpp:1-12` zlib 流复用；`crypt.h` AES-128-CFB8 + RSA + `sessionserver/hasJoined` 校验；**与旧状态文档"无加密/压缩"相反 → 文档过期** | 阻断 | 已完成 | — |
| 30 | **光照传播** | ⚠️ | `light.cpp:1-40` 读存档 + BFS 传播**真实存在**，但文件头自述「传播规则（简化，非完整 vanilla）」；且**方块变更后不重新传播**（`blockupdates` 不接光照） | 玩法 | 能做（增量重算） | M |
| 31 | **世界存档（Anvil 写回）** | ✅ | `worldsave.cpp` 逐位往返（hash `0x1194D730C7995FD2`）；外科手术保留未知 tag | 阻断 | 已完成 | — |
| 32 | **插件隔离 / 类加载** | ✅ | `ModClassLoader/FabricApiClassLoader/ShadowClassLoader/MixinTransformer`（27 文件 148 处 ClassLoader） | 阻断 | 已完成 | — |
| 33 | **崩溃恢复 / crash dump** | ❌ | 0 命中（`crash` 仅无关片段）；无 dump、无 watchdog 联动 | 阻断（生产） | 能做 | S |
| 34 | **掉落物实体** | ✅ | `itemdrop.h:1-30` 128 槽侧车 + 与实体池同一 id 分配 + 拾取延迟/5 分钟超时（`itemdrop.cpp:964-978`）；**旧状态文档"掉落物实体不存在"已过期** | 玩法 | 已完成 | — |
| 35 | **自然刷怪 / spawn 规则** | ❌ | `serverprops.cpp:512-516` 只解析 `max-players/view-distance/online-mode/allow-flight`；`allow-animals/monsters/spawn-limits` 未解析 → `McWorld.getAllowAnimals` 等 UOE | 玩法 | 能做（解析+规则） | M |
| 36 | **天气 / 时间** | ✅ | `worldtime.cpp` + `Set Time(0x6F)` / `Game Event(0x26)` 实测；`level.dat` 驱动 | 玩法 | 已完成 | — |
| 37 | **游戏规则 / 难度** | 🟡 | `leveldat` 驱动（gamerules 命中 57 Java）；部分 setter UOE | 玩法 | 能做 | S |
| 38 | **药水/附魔运行时效果** | 🟡 | `PotionEffectType/PotionEffect/Enchantment` 是手写数据类；`ItemMetaImpl` 存附魔；**无 tick 效果/战斗结算应用** | 玩法 | 能做 | M |
| 39 | **BossBar / 计分板** | ✅ | `boss` 7 类 83 real；`scoreboard` 14 类 201 real + `ScoreboardWire` 下包 | 玩法 | 已完成 | — |
| 40 | **命令 / 权限 / 插件生命周期** | ✅ | `command` 41 类 248 real（含 `/tp /give /time /gamemode` 等 builtin）；`permissions` 17 类 172 real（ops.json/whitelist/`PermissionService`）；`plugin` 14 类 120 real（jar 加载/依赖/disable） | 阻断 | 已完成 | — |
| 41 | **主循环 tick 顺序 / 世界 tick** | ❌ | `Bootstrap.onTick`：`McScheduler.tick → plugin.onTick → chat 队列 → (tick0 合成 join) → 边界同步 → 写事件 drain → 桥事件 drain`；**没有任何世界 tick**（无方块刻/流体/随机刻/实体 tick/天气 tick 接入）；对照 vanilla `ServerLevel.tick` 顺序见 §4-1 | **阻断** | 能做 | L |
| 42 | **事件派发（Bukkit 语义）** | ⚠️ | 优先级/`ignoreCancelled` 在 `SimplePluginManager.java:32-48` 自实现；但 **`HandlerList/RegisteredListener` 未实现**（`BlockBreakEvent.java:53` 等 `getHandlerList` UOE）；**只有 ~5 种事件真的派发**（见 §3-A） | **阻断**（插件生态） | 能做 | M |

---

## 3. 静默缺失清单（最危险：不报错、不抛 UOE、行为是空的）

> 判别：插件**不会崩**、API 返回"合理值"或监听器**注册成功**，但功能实际不生效。
> 与"明确 UOE"的区别：UOE 至少让开发者立刻看到边界；静默缺失会烂在线上。

### A. 【最危险】事件体系：**458 个事件类，只有 5 种真的派发**（❌❌❌）

- **规模**：paper-api 里**类名以 `Event` 结尾的事件类共 458 个**（事件维度合计 524 个类 / 2875 个方法）；我方**签名齐全**（全部生成壳/手写类都在）。
- **实际派发的事件只有 ~5 种**（`Bootstrap.java:960-1090`、`ChatBridge`）：
  `BlockBreakEvent`（EV_BLOCK/EV_BLOCK2）、`BlockPlaceEvent`（EV_BLOCK_PLACE）、
  `PlayerJoinEvent`（**tick 0 合成一次**）、`AsyncPlayerChatEvent/AsyncChatEvent`、`PlayerCommandPreprocessEvent`。
- **其余 450+ 种**（`PlayerMoveEvent`、`EntityDamageEvent`、`PlayerInteractEvent`、`InventoryClickEvent`、`PlayerDeathEvent`、
  `PlayerQuitEvent`、`WorldLoadEvent`…）**监听器注册全部成功、永不回调**。
- **根因不是"忘了写事件类"，而是没有"事件产生源"**：世界/实体/背包的行为子系统缺失 → 没有地方 call 事件。
- 严重度：**阻断插件生态**；可执行性：能做（按事件源逐个接）；工作量：M（先接最常用 20 种）。

### B. 【最危险】**PlayerJoinEvent 语义完全错**：只在 `tick==0` 合成一次（❌❌）

- `Bootstrap.java:936-940`「P6a：tick 0 合成一次 PlayerJoinEvent（**C++ 尚无玩家源**）」→ `dispatchJoin()` 用**进程内合成 Player 代理**派发一次。
- 真实网络玩家进服**不触发** `PlayerJoinEvent`；`ASTRIUM_EV_PLAYER_JOIN/LEAVE` 枚举存在但宿主未派发（`plugin.h:315-318` 自述）。
- 后果：所有"进服给物品/设权限/welcome 消息/计分板"的插件逻辑**静默失效**，且**无任何报错**。
- 严重度：阻断（插件）；可执行性：能做（native 已有 join 事件点即可派发）；工作量 S。

### C. 【最危险】**Bukkit 门面缺 191 个方法** → `NoSuchMethodError`（❌❌）

- 实测：我方 `org.bukkit.Bukkit` **只声明 36 个方法**（javap），Paper **223 个** → **缺 191 个**（缺失明细见 `md_missing_methods.md`）。
- 缺的恰是插件最常用的一批：`getMinecraftVersion/getMaxPlayers/setMaxPlayers/getPort/getWorld/broadcast/...`
- 而 `McServer`（`Server` 接口）**已有 212 个方法**（78 real）→ 这 191 个只是**静态转发**，`org.bukkit.Bukkit` 手写文件没有跟上。
- 严重度：**阻断**（插件 `<clinit>`/调用即崩）；可执行性：**能做（纯机械转发）**；工作量 **S**（半天–1 天）。

### D. **60 个维度"零运行时实现"**（❌❌，API 存在但永远拿不到实现对象）

典型：`event.*`（11 个事件维度，0 实现）、`advancement`、`structure`、`loot`、`map`、`metadata`、`conversations`、
`help`、`tag`、`attribute`、`damage`、`potion`、`enchantments`、`registry`、`paper.registry.*`、`paper.datacomponent`（仅 2 类 12 真方法）、
`blockdata.*`、`inventory.view`、`paper.event.*`、`paper.command.brigadier`、`paper.threadedregions`、`timings`。
- 这些维度我方**声明齐全**（不会 NoClassDefFound），但 `Bukkit.getX()`/事件/实现对象**返回 null 或抛 UOE**。
- 严重度：玩法/体验；可执行性：分维度（数据类 S、行为类 L）。

### E. **98 处假值方法（含 12 处 McWorld 假值）**（❌ 静默）

`McWorld` 12 处：`getTileEntityCount=0`、`getTickableTileEntityCount=0`、`hasRaids=false`、`getRaid=null`、
`addPluginChunkTicket=false`（无 ticket 却返回 false 而非 UOE）、`removePluginChunkTicket=false`、
`getMaxHeight/getMinHeight/getSeaLevel` 常量（这几处属合法常量）、`getWorldBorder` 之外的若干默认值。
`McPlayer`：`canBreatheUnderwater=false`、`canUseEquipmentSlot=false`、`getPlayer()=null`（应为 `this` 语义）等。
`WorldCreator` 10 个 getter 返回默认值；`McConsoleCommandSender` 6 处。
- **判定**：`getTileEntityCount=0`、`hasRaids=false`、`addPluginChunkTicket=false` 这三类**会骗到插件**；
  `getPlayer()=null` 在 `Player` 上下文里更应返回自身。
- 严重度：体验→玩法；可执行性：能做；工作量 S（逐条改成"真实返回或明确 UOE"）。

### F. **世界是"预载盒子"**：走出预载区 = 全 air，无报错（❌❌）

- `worldload.h` 固定 `area×area` 区块装载（默认 4 → 64 区块）；`play_state.h` 对未装载区块发**全 air 区块**（协议上正确，语义上是"空世界"）。
- 玩家走到预载边界：客户端显示空白地形，**服务端不报错、插件 getBlockAt 得到 air**（若越界 native 返回 0）。
- 叠加 #1 无 worldgen → **世界永远只有预载的那一块**。
- 严重度：**阻断**（"可探索世界"不存在）；可执行性：需前置（#1/#16/#17）；工作量 XL。

### G. 其它确认到的静默/半静默项

| 项 | 现象 | 严重度 |
| --- | --- | --- |
| `McWorld.getChunkAt` 6 个 + `getChunkAtAsync` 20 个 | **明确 UOE**（不是静默，但调用面极广，插件加载期即崩） | 阻断 |
| `getBiome` 未装载区块 | UOE（诚实，不编造群系） | 玩法 |
| 服务器 ping 无 favicon / 无 sample | 客户端显示默认图标、无玩家列表预览（不报错） | 体验 |
| `useTimings` UOE | 插件若调用 → 崩；不调用则无感知（但仍无 timings） | 体验 |
| `status.h` 注释 767 / 实际 774 | 文档误导，非行为问题 | 理论 |
| 6 个真实缺失类（见下） | 编译期/运行期直接找不到类 | 体验 |

**§3 静默缺失 · 严重度/可执行性/工作量汇总**

| 条目 | 严重度 | 可执行性 | 工作量 |
| --- | --- | --- | --- |
| A 事件体系 458 类只有 5 种派发 | 阻断（插件） | 能做（按事件源接） | M |
| B PlayerJoinEvent 只在 tick0 合成 | 阻断（插件） | 能做 | S |
| C Bukkit 门面缺 191 方法 | 阻断（插件） | 能做（纯转发） | S |
| D 60 维度零运行时实现 | 玩法/阻断 | 分维度 | S–L |
| E 98 处假值方法 | 体验→玩法 | 能做 | S |
| F 世界=预载盒子（无 worldgen/按需加载） | 阻断（世界） | 需前置 | XL |
| G getChunkAt 26 重载 UOE / ping 字段缺 / 6 类缺失 | 阻断/体验 | 能做 | S–M |


**6 个真实缺失类**（其余 113 个中 107 是 `$N` 匿名内部类，可忽略）：
`io.papermc.paper.event.player.PlayerSignCommandPreprocessEvent`、`org.bukkit.event.Event$Result`、
`org.bukkit.event.player.AsyncPlayerChatPreviewEvent`、`org.bukkit.inventory.RecipeChoice$ItemTypeChoice`、
`org.bukkit.permissions.PermissibleBase$RemoveAttachmentRunnable`、`org.bukkit.plugin.java.JavaPlugin$DummyPluginLoaderImplHolder`。

---

## 4. 语义差异清单（"实现了但行为不对"）

> 依据：对 `paper-1.21.11.jar` 的 `javap -p -c` 方法级骨架（`build/tmp/paper-gap/evidence/*.txt`）
> 与我们的实现逐项对照。**这是比"缺方法"更隐蔽的一类缺口。**

### 4-1. 主循环 / 世界 tick 顺序（❌❌ 子系统级）

**vanilla/Paper `ServerLevel.tick` 顺序**（`ServerLevel.tick` 270 条指令骨架实测，`evidence/paper.net_minecraft_server_level_ServerLevel.txt`）：
```
worldBorder.tick → advanceWeatherCycle → (睡觉/TimeSkipEvent) → tickTime →
blockTicks(LevelTicks.tick, maxBlockTicks) → fluidTicks(LevelTicks.tick, maxFluidTicks) →
raids.tick → getChunkSource().tick(...) → entityTickList.forEach(entity.tick) → ...
```
**我方 `Bootstrap.onTick`**（`Bootstrap.java:900-975`）：
```
McScheduler.tick → plugin.onTick → ChatBridge.processPending → (tick0 合成 join) →
McWorldBorder.joinSyncTick → NativeBridge.drainWrites → drainEvents
```
→ **世界 tick 的五段（方块刻/流体/袭击/区块源/实体）全部没有**；`blockupdates` 引擎存在但**未接线**（§2-6）。
差异后果：方块刻/作物生长/熔炉/红石/流体/实体移动**在服务端不发生**（客户端看到的是静态世界）。
严重度：**阻断**；可执行性：能做（先接线 blockupdates）；工作量 L。

### 4-2. 区块加载/卸载时机（❌）

- **Paper**：`ServerChunkCache.getChunk` 快路径走 `fullChunks`（Moonrise 并发表）→ 否则 `getChunkFallback`（**按需加载**）；
  `ServerChunkCache.tick` = `purgeStaleTickets → runDistanceManagerUpdates → playerChunkLoader.tick → tickChunks → chunkMap.tick`；
  `DistanceManager.runAllUpdates → ChunkHolderManager.processTicketUpdates`（**ticket 驱动**）。
- **我方**：启动时 `mc_world_load_area` 固定装载；无 ticket、无按需、无卸载；`getChunkAt` UOE。
- 严重度：阻断；可执行性：需前置；工作量 L。

### 4-3. 实体 tick 顺序 / 物理（❌）

- **Paper**：`EntityTickList.forEach` 持久化实体顺序 tick；`ServerEntity.sendChanges` 每 tick 计算移动包/传送阈值；`ChunkMap` 负责追踪广播。
- **我方**：实体池 64 槽（+掉落物 128 槽侧车）只是**状态存储**；无逐实体 tick（无物理/重力/碰撞/移动）；实体网络侧有 Add Entity 与位置广播（玩家/掉落物）。
- 严重度：阻断玩法；可执行性：能做；工作量 XL。

### 4-4. 事件派发顺序 / HandlerList（⚠️ 双轨，语义不等价）

- **Paper**：`SimplePluginManager.callEvent` 直接委派真实 `paperPluginManager`（CraftBukkit 实现）；
  `RegisteredListener` 按 `EventPriority` 排序派发，`ignoreCancelled` 跳过；`HandlerList` 提供 `getHandlers/bake/register/unregisterAll`。
- **我方**：`SimplePluginManager.java:32-48` **自己实现了**优先级升序 + 同优先级注册序 + `ignoreCancelled` 跳过 + 异常捕获（语义大体对齐 ✅）；
  **但** `HandlerList` 类没有实现（`BlockBreakEvent.getHandlerList` 等 UOE），`Event.getHandlers()` UOE →
  插件侧 `HandlerList.unregisterAll(plugin)`、`event.getHandlers()`、`new HandlerList()` **全不可用**。
  另外还存在**第二套** `EventBus`（native tick/block 事件走 `EventBus.call`，注册类型序 + 注册序，**无优先级**）→
  原生插件与 Bukkit 插件看到的事件顺序/取消语义**不统一**（旧文档已承认"双轨期"）。
- 严重度：阻断插件兼容；可执行性：能做（补 HandlerList 真实实现并把 SimplePluginManager 改为基于它）；工作量 M。

### 4-5. 调度器 tick 语义（🟡 基本对齐，1 处真实差异）

- **Paper `CraftScheduler.mainThreadHeartbeat`**（153 条指令）：`currentTick++` → async heartbeat → `parsePending` → `isReady(currentTick)` 取 `PriorityQueue` 队头 → 执行 → **异常 → `ServerExceptionEvent`** → 若 `period>0` 则 `setNextRun(period)` **重新入队** → 迟跑告警。
- **我方 `McScheduler`**（`McScheduler.java:35-56` 自述）：`runTask`=下 tick、`runTaskTimer` 首跑 `currentTick+delay`、之后 `执行tick+period`（不漂移）、异步有界池、disable 取消；
  **差异**：任务抛 `Throwable` 时我方「记 SEVERE + **取消该任务**」→ Paper 是「派 `ServerExceptionEvent` + **周期任务继续**」。
  → 依赖"异常后仍继续跑"的插件（每 tick 监控类）行为不同；`ServerExceptionEvent` 我方从不派发。
- 严重度：体验；可执行性：能做；工作量 S。

### 4-6. 玩家移动校验 / 回滚（⚠️ 只做了边界，没做速率/纠偏）

- **Paper `handleMovePlayer`（1233 条指令）**：`containsInvalidValues→disconnect(INVALID_PLAYER_MOVEMENT)` →
  `hasClientLoaded` → 旋转 `wrapDegrees` → `clampHorizontal/clampVertical` → `move()` → `allowedPlayerTicks` →
  服务端**重新模拟**移动（碰撞/贴地）并与客户端比较 → 超阈值**拉回/纠偏** + `PlayerMoveEvent`（可取消）。
- **我方 `handle_play_move`**（`acceptor.cpp:3513-3560`）：解析 4 种 move 包 → `play_apply_move_player`（世界边界 clamp、NaN 拒绝；拒绝时**保持服务端坐标不变**）→ 接受后广播位置；`teleport_id` 固定 1。
  **无**：速度/飞行校验、服务端重模拟、贴地校验、`PlayerMoveEvent`、拉回封包节奏。
- 严重度：玩法/安全；可执行性：能做；工作量 M。

### 4-7. 聊天（⚠️ 功能可用，协议语义缺）

- **Paper**：`AsyncChatEvent`（adventure 组件）+ 遗留 `AsyncPlayerChatEvent`；1.19+ 签名（`PlayerChatMessage` 带签名链/`SignedMessage`），
  `deleteMessage` 可撤销；服务端可 `enforce-secure-profile`。
- **我方**：`ChatBridge` 在 tick 线程派发 `AsyncChatEvent`/`AsyncPlayerChatEvent`/`PlayerCommandPreprocessEvent`（异步阻塞 ≤500ms 等结果），
  结果回填连接线程；`handle_play_chat` **只读文本**，不校验签名；`deleteMessage` UOE；回退路径原样广播。
- 严重度：体验（正版服/举报/审核）；可执行性：能做；工作量 M。

### 4-8. 光照（⚠️ 简化 + 不随方块变更传播）

- `light.cpp:1-40` 自述「简化，非完整 vanilla」：天空光按列向下、`opacity/emission` 用注册表属性表（1166 方块全覆盖），BFS 域为"区块+1 格 halo"。
- **方块变更后不重算/不传播**（`blockupdates` 与 `light` 无耦合）→ 玩家放/破方块后客户端光照与服务端不同步，依赖客户端自算。
- 严重度：玩法（视觉/刷怪条件）；可执行性：能做；工作量 M。

### 4-9. 服务器列表 ping（🟡 字段缺）

- **Paper**：`version{name,protocol}` + `players{max,online,sample[]}` + `description` + `favicon` + `enforcesSecureChat`。
- **我方**（`status.cpp:57-71`）：只有 `version{name,protocol}` + `players{max,online}` + `description{text}`，**无 favicon/无 sample/无 enforcesSecureChat**。
- 严重度：体验（对外形象/服务器列表）；可执行性：能做；工作量 **S**（半天）。

### 4-10. 其它已核对的语义点（对齐 ✅）

- **世界时间/天气**：`Set Time(0x6F)` 每 20 tick/变化即发；`Game Event(0x26)` 雨/雷实测 → 与 vanilla 广播语义一致。
- **世界边界**：`InitializeBorder(0x2A)` 进服首 tick 广播；`McWorldBorder` 36 real。
- **计分板/BossBar**：有 wire 下发（`ScoreboardWire`/`BossWire`），语义按 774 字段核对过。
- **Anvil 写回**：逐位往返哈希一致；未知 tag 保留。

---

**§4 语义差异 · 严重度/可执行性/工作量汇总**

| # | 语义差异 | 严重度 | 可执行性 | 工作量 |
| --- | --- | --- | --- | --- |
| 4-1 | 无世界 tick（方块刻/流体/实体/袭击五段全缺） | 阻断 | 能做（先接线 blockupdates） | L |
| 4-2 | 区块无按需加载/卸载/ticket | 阻断 | 需前置 | L |
| 4-3 | 实体无逐 tick/物理 | 阻断玩法 | 能做 | XL |
| 4-4 | HandlerList 缺失 + 两套事件总线语义不统一 | 阻断插件 | 能做 | M |
| 4-5 | 调度器异常后取消任务（Paper 是保留周期任务+ServerExceptionEvent） | 体验 | 能做 | S |
| 4-6 | 移动只做边界校验，无速率/重模拟/纠偏/PlayerMoveEvent | 玩法/安全 | 能做 | M |
| 4-7 | 聊天无签名/deleteMessage | 体验（正版服） | 能做 | M |
| 4-8 | 光照简化且不随方块变更传播 | 玩法 | 能做 | M |
| 4-9 | server ping 无 favicon/sample/enforcesSecureChat | 体验 | 能做 | S |
| 4-10 | （对齐项：时间/天气/边界/计分板/BossBar/Anvil 写回） | — | 已完成 | — |

## 5. 明确否决清单（有理由、不算缺口的）

> 口径：`uoe`（真实字节码里带**写明理由**字符串）共 **1005 处**（实现类内），按包：
> `bukkit` 752 / `entity` 137 / `inventory` 73 / `command` 18 / `scheduler` 9 / `scoreboard` 7 / `chat` 7 / `redis` 0 …
> 另 API 声明层还有 229 处诚实 UOE。**这些是"诚实的边界"，不是静默缺失**。

| 类别 | 代表 UOE（理由摘录） | 判定 |
| --- | --- | --- |
| 爆炸子系统 | `createExplosion` 19 个重载：「native/Java 均无爆炸规则（方块破坏/实体伤害/粒子/击退），也无 Explosion 事件承载；返回 false 会伪装成功」 | **明确否决（诚实）**，可做（L） |
| 树木生成 | `generateTree` 5 个重载：「native 无 TreeType→结构模板数据/生成器；返回 false 会伪装已生成」 | 明确否决，需前置（结构模板） |
| 雷击 | `findLightningRod/findLightningTarget`：「需 128 格方块扫描/避雷针状态；native 无该查询」 | 明确否决 |
| 区块句柄 | `getChunkAt`×6、`getChunkAtAsync`×20：「生成壳 Chunk 无实现类，native 只导出方块 state，无区块句柄/生命周期」 | **不是否决，是真缺口**（见 §3-G） |
| 多世界 | `createWorld/unloadWorld`×4：「缺多世界管理系统实现」 | 真缺口（§2-8） |
| 跨世界传送 | `teleport`：「静默把坐标写进池但 getWorld() 不变 = 伪造成功传送，故明确拒绝」 | 真缺口（§2-18） |
| 聊天签名 | `deleteMessage`：「缺聊天签名/删除消息发包通道」 | 真缺口（§2-14） |
| 刷怪配置 | `getAllowAnimals/getAllowMonsters/getAmbientSpawnLimit`：「**全仓无 server.properties 解析**」 | **理由已过期**（见下） |
| 资源包/标题/Dialog | `clearResourcePacks/clearTitle/closeDialog`：「缺客户端发包通道」 | 部分已废（资源包通道已有，标题/Dialog 缺） |

### ⚠️ 发现的"理由已过期"（重要：会误导后续排期）

| 位置 | 写着 | 实际（本次核实） | 影响 |
| --- | --- | --- | --- |
| `McWorld.java` `getAllowAnimals` 等 | 「全仓无 `server.properties` 解析」 | **已有**：`native/src/world/serverprops.cpp:512-516` 解析 max-players/view-distance/online-mode/allow-flight | 只是缺 3 个键，不是"没有解析" → 工作量从 M 降为 S |
| `McWorld.java` `addEntity/createEntity` | 「Add Entity(0x01) 未实现（L-P0-01）」 | **已实现**：`acceptor.cpp:2234-2290` 逐连接 Add Entity 模板 + 下发；`2332` 有 `teleport_entity` | 真缺口是 Java 侧**实体工厂/尺寸表**，不是网络 |
| `docs/项目状态-2026-12-10.md` §2.2/§六 | 「网络无加密/压缩」 | **已实现**：`net/crypt.cpp`（AES-CFB8 + Mojang 会话校验）、`net/compress.cpp`（zlib 流复用） | 状态文档过期 |
| 同上 §六-11 | 「掉落物实体子系统不存在」 | **已实现**：`bridge/itemdrop.h` 128 槽 + 与实体池同一 id 分配 | 状态文档过期 |
| `status.h` 顶部注释 | protocol「767」 | 实际常量 = 774（1.21.11） | 注释过期 |

> 结论：**"明确否决"内容大体可信，但其中 4 条的理由已与代码脱节**；这类"过期理由"比漏实现更危险——
> 会让后续排期按错误前提估算工作量。建议把上述 5 条并入本轮内部更正清单。

---

## 6. 优先修复建议（按"对完全可用服务端的影响"排序）

> 排序原则：**先"插件不崩"，再"世界能动"，再"玩法有内容"，最后"运维可运营"**。
> 每条给严重度 / 可执行性 / 工作量 / 依赖。

### Top 10

| 优先级 | 事项 | 为什么排这里 | 严重度 | 可执行性 | 工作量 | 依赖 |
| --- | --- | --- | --- | --- | --- | --- |
| **P0-1** | **补全 `org.bukkit.Bukkit` 门面 191 个静态转发** | 最常用类缺 191 方法，插件 `<clinit>` 或调用即 `NoSuchMethodError`；后端 `McServer` 已有 212 方法，**纯机械转发**，投入产出比最高 | 阻断 | **能做** | **S（0.5–1 天）** | 无 |
| **P0-2** | **补 `HandlerList/RegisteredListener` 真实实现**，`SimplePluginManager` 改为基于它派发 | 事件系统是目前插件兼容最大断点；`getHandlerList`/`getHandlers`/`unregisterAll` 全 UOE | 阻断 | 能做 | M（3–5 天） | P0-2 独立 |
| **P0-3** | **真实玩家进/退服事件接线**：`PlayerJoinEvent`/`PlayerQuitEvent` 在真实连接点派发（native 已有 join/leave 事件点） | 当前只在 tick0 合成一次，所有 join 逻辑静默失效 | 阻断 | 能做 | **S（1–2 天）** | 无 |
| **P0-4** | **世界 tick 接线**：把已存在的 `mc_world_updates_init/tick` 接入宿主主循环（先只做"邻居更新 + 方块刻"，不写红石规则） | 引擎已实现未接线 = 最便宜的"世界真的会动"；同时为红石/流体/作物铺路 | 阻断 | **能做（接线）** | **S–M（3–5 天）** | 无 |
| **P0-5** | **Chunk 句柄子系统**（`org.bukkit.Chunk` 实现类 + `getChunkAt/Async` 26 个重载 + `isChunkLoaded/unloadChunk`） | 调用面极广（区域保护/箱子锁/区块扫描类插件全部依赖） | 阻断 | 需前置（存储层已有，需句柄层） | M–L（1–3 周） | 无（可先做"只读句柄"） |
| **P0-6** | **区块按需加载 + 卸载 + ticket**（把预载盒子变成"按视距流式"） | 没有它世界只有预载那一块；叠加 P1-1 才谈得上"可探索" | 阻断 | 需前置（P0-5） | L（3–6 周） | P1-1/Anvil 已有 |
| **P1-1** | **worldgen（区块生成 + 生物群系源）** | 一切"新地形/结构/矿/群系"的前提；目前 0 实现 | 阻断 | 需前置（噪声/调色板/结构数据） | **XL（2+ 月）** | 数据已有（`reference/mcdata`） |
| **P1-2** | **多世界管理 + 维度切换/传送门**（`createWorld/unloadWorld`、跨世界 `teleport`） | 小游戏/分世界/网罗末地全部依赖；当前明确 UOE | 阻断 | 需前置（P1-1/P0-6） | L（2–4 周） | 同上 |
| **P1-3** | **实体 AI/寻路 + 自然刷怪 + 实体物理 tick** | "能玩"的最后一大块；目前实体只是静态状态 | 玩法 | 能做（但量最大） | XL（2+ 月） | P0-4 |
| **P1-4** | **光照随方块变更增量重算**（接 `blockupdates` 与 `light`） | 当前放/破方块后客户端光照由客户端自算，视觉与刷怪条件不一致 | 玩法 | 能做 | M（1–2 周） | P0-4 |

### 次优先（低成本、直接提升"像不像正式服"）

| 事项 | 严重度 | 可执行性 | 工作量 |
| --- | --- | --- | --- |
| **事件面扩展**：优先接 `PlayerMove/Interact/Damage/Death/InventoryClick/PlayerQuit/ServerListPing` 等 20 个高频事件源 | 阻断插件 | 能做 | M（2–4 周） |
| **`getTileEntityCount/hasRaids/addPluginChunkTicket` 等假值 → 真值或明确 UOE** | 体验 | 能做 | S |
| **server ping favicon + player sample + enforcesSecureChat** | 体验 | 能做 | **S（半天）** |
| **Watchdog + crash dump** | 阻断生产 | 能做 | S（3–5 天） |
| **Timings/性能面板**（先做 tick 耗时/区块/实体/事件计数，不必完整 spark） | 体验运维 | 能做 | M |
| **聊天签名 + deleteMessage + enforce-secure-profile** | 体验（正版服） | 能做 | M |
| **RCON + Query** | 体验运维 | 能做 | S（各 2–3 天） |
| **世界生成器 API（`ChunkGenerator` 自定义）** | 玩法 | 需前置 P1-1 | L |
| **结构生成/结构方块/战利品表/进度持久化/地图持久化** | 玩法 | 能做（逐个） | 各 M |
| **Paper 纯 Java 库"直接移植"**：`paper-real-we-shell=4679` 中约 2000 条是 paper-api **自带实现**（YAML 已移植，其余如 `Particle/Sound` 构造、`ConfigurationSerializable` 变体等） | 体验 | **能做（把 paper-api 代码搬进来/或改生成器保留默认实现）** | M |

### 明确不建议做（保持"明确否决"）

- `paper.threadedregions`（区域化多线程）—— 与"单 tick 线程 + C++ 直写"架构冲突，**明确否决**（若要，属于架构级重写）。
- `Timings` 的 `co.aikar.timings` 完整兼容 —— 收益低（已被 spark 取代），**建议只做读数占位**。
- 废弃 `org.bukkit.material`（98 类）—— **明确不实现**。
- Forge/NeoForge FML 事件总线/ModLauncher —— 与 Paper 比对无关（属模组端，另有计划）。

---

## 附录 A. 产物清单（均在 `build/tmp/paper-gap/`）

| 文件 | 内容 |
| --- | --- |
| `paper_dims.json` / `dims_final.json` / `dims_final.tsv` | 79 维度明细（Paper vs 我方） |
| `paper_truth.json` | Paper 侧全签名（2236 类 / 12731 方法） |
| `paper_api_code_all.json` | Paper 侧逐方法字节码分类（real/abstract/uoe/fake/empty） |
| `ours.json` | 我方 2626 类的逐方法分类（real/shell/uoe/fake/abstract/empty） |
| `md_dims.md` / `md_missing_methods.md` / `md_fake.md` / `md_stats.md` | 报告内表格的生成件 |
| `subsystem_scan.tsv` | 53 组子系统关键词证据扫描（§2 逐项人工核对 42 项） |
| `evidence/*.txt` | Paper 关键实现的方法级字节码骨架（8 个类） |
| 脚本 | `paper_side.py` / `bytecode_audit.py` / `aggregate_final.py` / `subsystem_scan.py` / `evidence_javap.py` / `emit_md.py` |

## 附录 B. 未覆盖/未验证项（避免过度声称）

1. **真实 Minecraft 客户端**未接入验证（本次仅字节码/协议/代码级比对）。
2. 世界边界 `warningTime/shrink/resize/damage` 的过程语义未逐阶段实测。
3. 白名单/OP 的命令面（`/whitelist add` 等）未逐条跑通。
4. `com.mcchajian.rt.mod`（Fabric/Forge）与 Paper 不可比，未纳入本报告。
5. 本报告所有"Paper 行为"结论来自 **javap 字节码骨架 + Paper 公开语义**，未运行 Paper 作对照实验。
