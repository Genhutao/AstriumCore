# 2026-12-17 模组方块进入世界层：从 JAVA-ONLY 到真实可放置

## 结论

本轮把「模组注册的方块只能活在 Java 注册表里」这件事打通了。实测 6 个有方块的根模组全部从
`JAVA-ONLY (world layer not usable)` 变为 `at least one world command succeeded`，服务器对模组
方块返回真实的 `Changed the block at x, y, z`。

这是目标 2（重型模组兼容到可玩）第一次在**世界层**取得可验证进展，而不只是 Java 侧的注册计数。

## 实测证据（真实服务器回复，无伪造）

```
farmers-delight-refabricated  farmersdelight:stove        -> usable | Changed the block at 12, 100, 11
                              farmersdelight:cooking_pot  -> usable | Changed the block at 13, 100, 11
decocraft                     decocraft:000_dpop_razz     -> usable | Changed the block at 12, 100, 11
                              decocraft:001_dpop_profmobius -> usable | Changed the block at 13, 100, 11
cc-tweaked, the-graveyard-fabric, prefab, friends-and-foes -> at least one world command succeeded
```

`/mod-content` 报告里也直接可见（这是 Java 侧读 C++ 运行时表的自证）：

```
farmersdelight:stove [minecraft:block] world-layer-available: mirrored into the C++ runtime
block table (block_index=1166); /setblock and the world layer resolve it
```

`block_index=1166` 正是原版 1166 个方块之后的第一格 —— 运行时表接在生成表尾部。

## 三层缺口，逐个修掉

### 1. C++ 运行时方块表（`native/src/bridge/regstate_runtime.cpp`）

`native/gen/block_registry.gen.cpp` 把 `kBlockCount=1166` 冻结成编译期常量，`mc_reg_*` 全是
`extern "C"` 强定义、无法重定义。新增运行时表，索引接在生成表之后，state 从 40000 起。

**上界不是随手定的**：`worldplay.cpp` 有 `flammable[]` / `passable_extra[]` 两个按 block_index
索引的定长数组，最初的 2048 就是它们的尺寸。decocraft 单个模组注册 **3527 个方块**，882 个空位
（2048-1166）不够，它因此被拒、停在 java_only。把两个数组和全部 6 处 `2048u` 守卫一起提到 8192
后 decocraft 通过。代价是 world 单例里 12 KiB —— 对 1 GiB 目标无意义。

**拒绝而不是截断**：索引耗尽、重名都显式失败。静默截断会让方块「注册成功但行为错乱」，
比拒绝更难排查。

### 2. `/setblock` 的真实解析入口（`BlockStates.java`）

第一版只改了 C++ 的 `find_block`，实测仍然是 `Unknown block type`。原因是 `/setblock` 根本不走
C++ 那条路：真正的解析器是 `BlockStates.resolveInternal`，它有一行

```java
if (lower.isEmpty() || lower.indexOf(':') >= 0) {
    throw new BlockStateException("Unknown block type '" + blockToken + "'");
}
```

直接拒绝任何带冒号的 id。这在只有原版方块时是对的，现在是错的。改为：带命名空间的 id 先查
运行时表，命中就按它的默认 state 解析。原版路径排在最前且逐字不变 —— 原版 id 剥掉
`minecraft:` 前缀后不含冒号，永远进不到新分支。

`Resolved.material` 对这些条目是 **null**，故意的：运行时 state 反查不到 Bukkit `Material`，
伪造一个 `AIR` 会让 `isAir()` 之类说谎。`SetBlockCommand` 只读 `resolved.state`。

### 3. 边界包装要放行（`ModContentBridge.BoundaryCommand`）

`BoundaryCommand` 原本拦截**所有**在 Java 注册表里的模组 id。那在世界层装不下模组方块时是对的，
现在会让已经能放的方块也被拒。改为：`runtimeBlockIndex(id) > 0` 时放行给原版执行器，由世界层
给出真实结果。物品和实体**继续拒绝** —— 它们的 id 空间是静态的，客户端只认 core pack，那部分
边界是真的。

## 动态注册表条目（biome / dimension_type 等 23 个）

`config_state.cpp` 的 Registry Data 帧原本只发 `tags_data.cpp` 里的生成表条目，所以探针看到
`non_minecraft=0`。新增 `native/src/net/registry_runtime.cpp`，把运行时条目**合并进同一帧** ——
每个注册表在 config 阶段只发一帧，同注册表发第二帧会让客户端覆盖前一帧。原版条目仍排在最前，
线缆顺序不变（`chunk_packet.cpp` 的 `kBiomePlains` 等依赖它）。

**但要诚实说明**：这条链路目前**没有实测收益**。当前测试集里没有模组通过 Java
`Registry.register` 注册 biome —— `biomes-o-plenty` / `biomeswevegone` 都走数据包。所以它对
`registry_data_has_mod_namespace_entries` 这个检查项没有产生影响，该检查仍然 FAIL。代码是真实
的，缺的是能触发它的模组。

## 仍然 FAIL 且如实报告的部分

| 检查 | 状态 | 真实原因 |
|---|---|---|
| `content.registry_data_has_mod_namespace_entries` | FAIL `non_minecraft=0` | 见上：无模组经 Java 注册动态注册表 |
| `content.update_tags_has_mod_namespace` | FAIL `mod_tokens=[]` | 同上 |
| `content.mod_items_visible` | FAIL `0/2 java_only=2` | 物品是**静态**注册表，客户端只认 core pack 的 1..1504 |
| `content.mod_entities_visible` | FAIL `0/1 java_only=1` | 实体类型同样是静态注册表 |

物品/实体这两项不是「还没实现」，是协议约束：静态注册表的 id 空间由客户端 core pack 决定，
服务端加条目客户端也不认。要真支持得改客户端侧，不在服务端范围内。

`streams-reflowing` 的 `streamsreflowing:stream` 报 `Unknown block type`：该模组只注册了 8 个
`worldgen/feature`，**没有方块**。探针目标列表把它当方块是目标定义的问题，不是实现缺口。

## 回归

严格屏幕与上一提交完全一致：

```
initialized=89 failed=6 mixin-targets=250
strict root-init=13/19
```

## 复现

```
python -B tools/server-bench/heavy_join_probe.py --slug decocraft \
  --shadow build/fabric-r10e/classes-real-intermediary \
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
```

结果在 `build/heavy-join/<slug>/result.json`，`evidence.content.mod_blocks[].reply` 是服务器的
原始回复文本。
