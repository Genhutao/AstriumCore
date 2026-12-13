# gen-tags —— 网络注册表 id 空间 + Update Tags(0x0D) 预序列化帧生成器

**协议 774 / Minecraft 1.21.11。生成物：`native/src/net/tags_data.{h,cpp}`（已入库、禁止手改）。**

## 为什么需要它

真实 1.21.11 客户端在 CONFIGURATION 状态会校验注册表 tag 绑定，顺序必须是：

```
S→C Registry Data(0x07) × N      ← 注册表 entry（entry id = 发送顺序）
S→C Update Tags(0x0D)           ← tag 名 → entry id（**缺了必失败**）
S→C Finish Configuration(0x03)
```

缺 Update Tags 时客户端抛
`IllegalStateException: Failed to load registries due to errors` /
`Unbound tags in registry minecraft:enchantment: [exclusive_set/...]`。
纯格式解码的测试客户端发现不了（它不做 tag 绑定校验），必须真实客户端验证。

## 线缆格式（反汇编确认，不是猜的）

来源：`_testserver/versions/1.21.11/paper-1.21.11.jar`（Mojang 映射）的
`net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket`（common 包，配置期 ID `0x0D`）：

```
VarInt 注册表数
  每个：Identifier 注册表 key                     （writeResourceKey → Identifier）
        VarInt tag 数
        每个 tag：Identifier tag 名                （writeIdentifier → VarInt 长度 + UTF-8）
                  VarInt entry 数
                  VarInt[] entry id                （writeIntIdList；是注册表 id，不是 Holder）
```

反汇编证据链：`ClientboundUpdateTagsPacket.STREAM_CODEC` → `FriendlyByteBuf.writeMap` +
`writeResourceKey`/`NetworkPayload.write` → `TagNetworkSerialization$NetworkPayload.write`
→ `writeIdentifier` + `writeIntIdList` → `Utf8String.write` + `VarInt.write`。

## 包里有两类注册表（关键！）

1.21.11 的 `RegistrySynchronization.networkSafeRegistries` = **STATIC 层 registries +
networked（动态）注册表**；`TagNetworkSerialization.serializeTagsToNetwork` 只过滤掉空 payload。
所以 Update Tags 必须同时包含：

| 类别 | 注册表 | entry id 空间 |
| --- | --- | --- |
| 动态（Registry Data 下发） | core 路径：biome / damage_type / banner_pattern / enchantment / instrument / dialog / timeline / painting_variant（8 个带 tag）；minimal 路径：biome / damage_type | 我方 Registry Data 的 entry 发送顺序（本仓库生成，见下） |
| STATIC（客户端内置，不经 Registry Data） | block / item / entity_type / fluid / game_event / point_of_interest_type | vanilla 内置注册表 id |

**静态注册表必须发**：客户端解析 enchantment 等动态注册表数据时会用 `TagKey` 查
item/block/entity_type 的 tag，缺了会报
`Missing tag: 'minecraft:enchantable/head_armor' in 'minecraft:item'`。

## 输入（权威数据，全部入库）

| 文件 | 内容 | 来源 |
| --- | --- | --- |
| `data/registries_774.json` | 动态注册表 id 空间（23 个 Registry Data 注册表 + 3 个 minimal 注册表）。entry 顺序即线缆顺序：biome 已恢复 **vanilla 字典序**（badlands … wooded_badlands，plains = 40），与 `chunk_packet.cpp` 的 `kBiomePlains = 40` 一致 | 原 `config_state.cpp` 手写表（Paper 1.21.11 Registry Data 抓包），2026-12-10 迁入本文件；此后是唯一权威 |
| `data/static_registries_774.json` | entity_type / fluid / game_event / point_of_interest_type 的 vanilla id 顺序 | `data/DumpStaticRegistries.java` 在真实 1.21.11 服务端 `Bootstrap` 后导出 `BuiltInRegistries` |
| `reference/mcdata/blocks.json` / `items.json` | block / item 的 vanilla id 顺序 | 仓库既有权威数据（与本次真实服务端导出逐条一致，1166 / 1505 条） |
| `build/tmp/mcclient/install/versions/1.21.11/1.21.11.jar` | 原版 core datapack 的 tag JSON（`data/minecraft/tags/**/*.json`，625 个；本协议用到 602 个 tag） | Mojang 官方客户端（`python build/tmp/mcclient/install_client.py` 安装） |

> 注册表 id 空间与 tag 的 entry id 由**同一次生成、同一份 JSON** 产出，Registry Data 与
> Update Tags 不可能失配（这是把两张表放进同一个生成器的核心理由）。

## 生成 / 校验

```bash
# 生成（会改写 native/src/net/tags_data.{h,cpp}）
python tools/codegen/gen-tags/gen_tags.py

# 只校验磁盘产物与重新生成结果逐字节一致（CI/门禁用）
python tools/codegen/gen-tags/gen_tags.py --check

# 可选：把统计写成 JSON
python tools/codegen/gen-tags/gen_tags.py --report build/tmp/tags_report.json
```

输出确定性：tag 按名字排序、注册表按 JSON 顺序、无时间戳；同一输入两次运行逐字节一致
（`--check` 会验证）。生成器内置**独立解码器自校验**：编码出的包帧用另一条解码路径还原后
与期望结构逐项比对，防止编码 bug 悄悄进产物。

## 顺序语义（为什么 tag / 注册表顺序无法与 Paper 抓包逐项对齐）

Update Tags 的**内容**（注册表集合、每个注册表的 tag 集合、每个 tag 的 entry id 列表）
是确定的；但**外层顺序**（先发哪个注册表、注册表内先发哪个 tag）在两个层面都**无语义**：

1. 反汇编 `TagNetworkSerialization.serializeTagsToNetwork`：外层
   `Collectors.toMap` → `HashMap<ResourceKey<? extends Registry>, NetworkPayload>`，
   内层 `serializeToNetwork` 里也是 `new HashMap`；写入/读取都 `Map.forEach` / `values()`。
   客户端 `deserializeTagsFromNetwork` 也按名字重建 Map——顺序不参与任何语义。
2. `ResourceKey` 没有覆写 `hashCode/equals`（= 对象 identity hash），`TagKey` 是 record
   （hash 组合了 `ResourceKey` 的 identity hash）→ **HashMap 迭代顺序每次 JVM 启动都不同**。
   实测同一 Paper 1.21.11 的 4 次独立运行（`build/tmp/traffic/round1..4/paper`）：
   外层 14 个注册表的顺序、各注册表内 tag 顺序**每轮都不同**，而内容（602 tag /
   7264 entry id）逐项一致。

所以生成器保持**确定性**排序（注册表按 JSON 顺序、tag 按名字排序），不做
「按某次抓包顺序硬编码」——那是拟合单次运行，会让下一次比对必然飘。
比对时应**忽略这两层顺序**（见 `build/tmp/tags-fix/semantic_tags_check.py`：
按注册表/tag 名归并后，602 tag / 7264 entry id 与 Paper 抓包 0 差异）。

## 不伪造

tag 的 `values` 支持 `"id"`、`"#nested/tag"`、`{"id": ..., "required": false}` 三种形态；
嵌套 tag 递归展开为 entry id 并去重。某个 entry 在目标注册表 id 空间不存在时
**跳过并统计**（`skip_required` / `skip_optional`），未定义的嵌套 tag 也跳过并统计，
绝不编造 id。当前 1.21.11 数据：core 路径 0 跳过、静态 0 跳过；minimal 路径 152 次
（minimal 的 damage_type id 空间只有 1 个 `minecraft:generic`，33 个伤害类型 tag
大多指向不存在的 damage_type entry —— 这是预期且安全的，minimal 路径只给无 core 包的
测试客户端用；biome 的 65 个群系已在 minimal 表里全量给出，不再有群系 tag 跳过）。

## 性能设计（第一版就最优）

生成物里直接是**完整包帧字节**（`VarInt 包长 + VarInt 包 ID 0x0D + body`），运行期
`append_config_update_tags()` 只做一次 `WriteBuffer::append()`（一次 memcpy），
没有 VarInt / 字符串 / tag 遍历开销；理论下限就是这段字节的 memcpy 时间。

实测（`build/tmp/tags_bench`，本轮 core 帧 29653 B，9 轮 × 50000 次取均值）：

| 场景 | 耗时 |
| --- | --- |
| `/O2` append（缓冲已预分配） | **0.624 µs/次**（理论下限 memcpy 0.591 µs，**1.06x**） |
| `/Od` append（门禁 Debug 档） | 0.674 µs/次（1.19x） |
| 冷缓冲（含一次扩容分配） | 0.786 µs/次（/O2） |

理论下限 = 同一段 29653 字节的 `std::memcpy`（0.591 µs，≈50 GB/s）；预序列化后运行期
已无 VarInt/字符串/tag 遍历，实测与 memcpy 下限几乎重合（差距 1.06x 为测量噪声级别）。

## 修改流程

1. 改 `data/*.json`（注册表 id 空间）或换客户端 jar（tag 数据）；
2. `python tools/codegen/gen-tags/gen_tags.py`；
3. `python tools/codegen/gen-tags/gen_tags.py --check`（应 OK）；
4. 重新构建 + **用真实客户端**验证（纯格式客户端测不出 tag 绑定）：
   `python build/tmp/mcclient/run_test.py`，看 `client.log` 无 `Unbound tags` /
   `Missing tag`，`server.log` 有 `config: ... -> PLAY`。

## 重新导出静态注册表 id（换 Minecraft 版本时）

```bash
cd build/tmp
python - <<'PY'
import glob, os
root = os.path.abspath(os.path.join('..', '..'))
libs = glob.glob(os.path.join(root, '_testserver/libraries/**/*.jar'), recursive=True)
cp = os.pathsep.join([os.path.join(root, '_testserver/versions/1.21.11/paper-1.21.11.jar')] + libs)
open('cp.txt', 'w').write(cp)
PY
javac -proc:none -encoding UTF-8 -cp "$(cat cp.txt)" -d . tools/codegen/gen-tags/data/DumpStaticRegistries.java
java -cp ".;$(cat cp.txt)" DumpStaticRegistries > registries_dump.tsv
# 把 entity_type/fluid/game_event/point_of_interest_type 的 id 顺序写进
# data/static_registries_774.json；block/item 与 reference/mcdata 比对（应逐条一致）
```
