# 2026-12-17 重型模组内容层：精确诊断

## 核心结论

13 个根模组全部 `JOIN_OK` + `root init`，但内容层是 **`JAVA-ONLY (commands/registry; world layer
not usable)`** —— 模组注册的方块/物品在 Java 注册表里存在，宿主也能「识别」它们，但**世界层不可用**：
`setblock` 放不下、客户端看不见。

这不是猜测，是 `heavy_join_probe.py --all` 的三态统计（`usable` / `java_only` / `unknown`）
给出的判决。

## 实测数据

```
PASS content.mod_blocks_recognized     10
PASS content.mod_items_recognized       9
PASS content.mod_entities_recognized   10
PASS content.mod_commands_registered   11
PASS content.mod_commands_usable       10
PASS content.command_tree_has_mod_commands 11

FAIL content.mod_items_visible          6  :: 0/2 (java_only=2)
FAIL content.registry_data_has_mod_namespace_entries 11 :: non_minecraft=0 mod_entries=0 raw_mod_tokens=[]
FAIL content.update_tags_has_mod_namespace 11 :: mod_tokens=[] minecraft_tokens=613
```

关键分化：**`recognized` 通过而 `visible` 失败**。

## 两个独立缺口

### 缺口 A：C++ 世界层方块表是编译期常量

`native/gen/block_registry.gen.cpp:4778`：

```cpp
uint32_t mc_reg_block_count(void) { return kBlockCount; }
```

`kBlockCount = 1166`，只含原版方块，**没有任何运行时追加接口**。
`native/include/mcchajian/registry/api.h` 的公开 API 全是只读：

```c
uint32_t    mc_reg_block_count(void);
const char* mc_reg_block_name(uint32_t block_index);
int32_t     mc_reg_find_block(const char* name);
uint32_t    mc_reg_block_of_state(uint32_t state_id);
uint32_t    mc_reg_flags(uint32_t block_index);
...
```

所以 Java 注册的模组方块无法进入 C++ 世界层。探针的诊断文案已写明这一点：
「mod 方块 Java 已注册但世界层不可用（java_only: 2/2；C++ 方块表 1166/29671 仅原版）」。

### 缺口 B：config 阶段注册数据帧是编译期常量

`native/src/net/config_state.cpp:143`：

```cpp
void append_config_registry_data(WriteBuffer& out, bool client_has_core) {
    if (client_has_core) {
        append_known_pack_registry_data(out);
    } else {
        out.append(kFullRegistryData774, sizeof(kFullRegistryData774));
    }
}
```

`kFullRegistryData774` 与 `tags_generated_*`（`native/src/net/tags_data.cpp`）都是构建期生成的
原版静态表。模组运行时注册的动态内容（biome、dimension_type 等 23 个动态注册表）**没有路径**
进入这些帧，所以客户端收到的 `non_minecraft=0`。

## 为什么这两个缺口是同一个根因

网络层的注册数据与 C++ 世界层查表都依赖**构建期生成的静态表**。模组注册走的是 Java 运行时
注册表。两者之间没有桥。

要真正「可进服并在世界中实际使用」，必须新增：Java 注册事件 → C++ 运行时注册表 → 网络帧
（注册数据 + tags）→ 世界层查表的完整链路。这是跨 C++/Java 的架构工作，不是单点修补。

## 本轮已完成（已提交）

| 提交 | 内容 | 验证 |
|---|---|---|
| `2baf628` | `WeightedList.Builder.add` 两个重载真实实现 + `ShadowMemory.ensureInstanceRef` | 字节码确认；BiomesWeveGone 失败点从 `add` 推进到 `build` |
| `145ea3a`（上轮） | `ColorParticleOption.create` 真实实现 | 生成源码确认 |

`ensureInstanceRef` 是通用能力：影子类不执行构造器体，实例 ref 字段需要惰性初始化。与
`ensureStaticRef`（上轮）对称。

## BiomesWeveGone 的推进链（证明修复真实生效）

```
create → add(E,int) → add(E) → result 为 null → build()
```

每修一层就露下一层。当前卡在 `build()`：它需要
`WeightedList(List)` 构造器（ctor-plan 有签名但**字段赋值为空**）+ `WeightedRandom.getTotalWeight`
+ `Flat`/`Compact` 构造器（只有影子构造器，无真实参数版本）。

## 剩余 6 个根模组

| 模组 | 阻塞 |
|---|---|
| `frostiful` | 跨加载器 `ClassCastException`（架构） |
| `critters-and-companions` | `arch$tab` 接口 mixin（架构） |
| `fish-of-thieves` | `ClassTinkerers.getEnum`（MixinExtras 特性） |
| `big-globe` | `BigGlobeConfig` 跨加载器（架构） |
| `moderner-beta` | `foliagePlacerParts` 需 `RecordCodecBuilder$Instance`（参考 ABI） |
| `biomeswevegone` | `WeightedList.build()` 依赖链（生成器 ctor-plan 字段提取缺陷） |

## 下一步（具体，按价值排序）

1. **缺口 A 的桥接**：在 `native/src/bridge/regstate.cpp` 加运行时块表覆盖层
   （`mc_reg_add_runtime_block(name, flags, state_base, state_count)`），查表函数先查运行时表。
   这是 `setblock` 能放下模组方块的前提。
2. **缺口 B 的桥接**：`append_config_registry_data` 改为「静态帧 + 运行时追加帧」，
   运行时部分从 Java 注册表取。
3. `ctor_plan.py` 补字段提取，让 `WeightedList(List)` 等构造器带上真实赋值。

## 复现命令

```
python -B tools/server-bench/heavy_join_probe.py --all \
  --shadow build/fabric-r10e/classes-real-intermediary \
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named

python -B tools/server-bench/registry_listener_probe.py \
  build/fabric-r10e/classes-real-intermediary \
  build/lite-host/heavy-r5/final/mcchajian_host.exe \
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
```

后者 PASS（`tracked-check` / `registry-check`），证明注册表监听、codec 往返、重复拒绝、
网络同步身份在 Java 层是真实的 —— 缺的是通往 C++ 世界层与网络帧的那一段。

## 缺口 A 的耦合面（为什么不是单点修复）

进一步勘察后确认，C++ 方块表不是「一张表」，而是散落在 28+ 处的编译期常量契约：

- ：、，
  所有  查表函数都用  做守卫；
- ： 等，
  用  作为**统计数组尺寸**；
- ：
  —— 一处**严格相等自检**，方块数一变就直接失败；
-  另有  与
   的指纹断言。

所以「让模组方块进世界层」不是加一张运行时表就够，而是要把方块数从编译期常量改成
运行时可扩展，并逐处复核这 28+ 个调用点与硬编码断言。这是架构级重构，需要独立的一轮
（或多轮）专项工作与完整回归，不能用局部补丁糊过去。

注意  里的  是**世界体素
总数**，与注册表同名不同义； 的
也是独立的第三个数。改注册表时不能误伤这两个。


## 关于 45/36/9 回归：本轮无法在当前环境复现基线

尝试用 `functional_probe.py` 复现历史基线（`build/lead8t-op/result.json` = 45/45 全通过），
结果不稳定，且失败项与本轮改动无关：

- 用 `fixtures/world-20261209` 跑：30/35，失败 `cmd_seed`、`place_block_update`、
  `gui_chest` / `gui_crafting_table` / `gui_furnace`。查宿主日志，`BlockPlaceEvent` 出现
  **0 次** —— 该 fixture 的地形让放置落点无效，放置根本没触发。
- 用基线自己的世界 `build/lead8t-op/world/region` 跑：宿主日志里 `BlockPlaceEvent` 出现
  **4 次**，参数与基线逐字一致（`pos=(8,101,8) placedState=1 blockAgainst=(8,100,8)`），
  证明放置链路正常；但探针在 `/worldborder get` 处
  `ConnectionAbortedError: [WinError 10053]`，多次重试均在同一位置中止，拿不到 result.json。

即：宿主侧行为正常且与基线一致，中止发生在探针客户端。当前环境（宿主 v0.17.0 + 当前
`java/rt/build/classes`）无法稳定跑完 `functional_probe`，所以它**不能**用作本轮的回归证据。

本轮真正的回归证据是严格屏幕：`initialized=89 failed=6`、`strict root-init=13/19`，与上轮
提交后完全一致（`build/tmp/lead10/screen-r10e.log`）。本轮改的是 `curated-methods.txt` 与
`ShadowGenerator` 的生成逻辑，影响面正是这条屏幕链路，而它没有变化。

`functional_probe` 走 `--plugins`（DemoPlugin / DemoGradle / ListenerProbe），不加载 Fabric
模组、不经过本轮改动的 dispatch/生成路径，因此它本身也不是本轮改动的敏感探针。
