# 方块规范化字符串与差分哈希 v1（P3c）

> 状态：**冻结** · 2026-12-09 · 目的：让 **C++ 解码** 与 **Bukkit API** 对同一世界产生同一哈希
> 这是"我们的世界 == 插件看到的世界"的**外部实现证明**，也是 G3 的最后一块。

---

## 1. 规范化字符串（Canonical Block String）

```
minecraft:<name>                         // 无属性
minecraft:<name>[<k1>=<v1>,<k2>=<v2>]    // 有属性，按键名字典序升序，无空格
```

规则：

| 项 | 规则 |
| --- | --- |
| 命名空间 | 固定 `minecraft:` |
| 名字 | NBT `Name` 去掉 `minecraft:` 前缀后的小写名 |
| 属性顺序 | **键名 ASCII 升序** |
| 属性值 | 原样小写（`true`/`false`/数字/枚举名） |
| 空气 | `minecraft:air` |
| 分隔符 | `,`；无空格；`[]` 内不换行 |

样例：

```
minecraft:air
minecraft:bedrock
minecraft:dirt
minecraft:grass_block[snowy=false]
minecraft:oak_fence[east=false,north=false,south=false,waterlogged=false,west=false]
```

> Bukkit 侧用 `BlockData#getAsString()` 直接产出同格式；若实测出现差异（例如属性顺序、命名空间缺省），以 **Bukkit 输出为准**并回改本契约——外部实现是基准。

## 2. 哈希算法

```
h = 0xcbf29ce484222325            // FNV-1a 64 offset basis
for block in index order:          // index = x | (z<<6) | (y_world<<12)
    for byte b in utf8(canonical_string):
        h = (h XOR b) * 0x100000001b3
    h = (h XOR 0x00) * 0x100000001b3   // 每个方块后追加 0x00 分隔，避免拼接歧义
```

- 迭代顺序必须严格按 `index` 升序（`x` 最快、`z` 次之、`y_world` 最慢）
- 世界 y=0..63 对应存档 y=-64..-1

## 3. 两侧接口

### C++（`native/src/bridge/worldload.cpp`）

```c
uint64_t mc_world_string_hash(mc_bridge* b);   // 装载后调用
```

### Bukkit 插件（`plugins/WorldHashProbe`）

- 插件 enable 时执行一次，输出到控制台：
```
[whash] blocks=<n> fnv=0x<16 位大写>
[whash] sample: minecraft:air | minecraft:bedrock | ...
```
- 遍历范围：`chunkX ∈ [0,4)`、`chunkZ ∈ [0,4)`，`y ∈ [-64,-1]`
- 映射：`wx = cx*16+lx`、`wz = cz*16+lz`、`wy = y+64`
- 索引：`index = wx | (wz<<6) | (wy<<12)`
- 字符串：`block.getBlockData().getAsString()`
- 结束后可 `Bukkit.shutdown()`（便于无人值守）

## 4. 宿主 CLI

```
mcchajian_host.exe --load-world <region_dir> --world-strhash
[wload] chunks=.. blocks=.. fallbacks=..
[strhash] fnv=0x<16 位大写> blocks=262144
```

## 5. 验收（P3c）

| # | 判据 |
| --- | --- |
| 1 | C++ 侧 `--world-strhash` 两次一致 |
| 2 | Paper 侧插件输出 `[whash] fnv=0x...` 且 `blocks=262144` |
| 3 | **两侧 fnv 完全相等** |
| 4 | 插件样例字符串与 C++ 前若干方块字符串一致（不一致时用于定位） |
| 5 | 插件在 4×4 区域外不读、不写世界（只读探针） |
| 6 | 回归：CI 九步全绿 |