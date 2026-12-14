# 2026-12-15：四个架构方向收尾（活跃位图 / 实体身份 / 布局生成 / 热缓存并行光照）

承接 `2026-12-14-arch-outbox-cold-light.md`（已推送 `732f131`）。本轮补齐剩余方向并修正首轮限制：

1. **掉落物活跃位图**：共享侧车尾部新增 4096 位活跃位图（ABI v4），C++/Java 的认领/释放同步维护；tick/拾取/合并/网络快照/诊断只遍历活跃槽。
2. **实体身份统一**：Astrium 宿主玩家记录复用 Java `McPlayer` 的实体池槽；acceptor 的默认拾取路径也优先复用 Java 槽；20 玩家占用池槽 42→22（22 = 20 在线 + 2 个固定测试玩家）。
3. **玩家上限可配置 + 自适应增长**：移除玩家注册表与宿主玩家表的 512/256 固定数组上限，改为按需增长；`--max-players` / `server.properties max-players` 为显式上限（未配置 = `-1` 不限）；实体池容量从 `layout/sidecar_layout.json` 生成，默认 4096，可按目标内存改 schema 重新生成并重建两端。
4. **共享布局单源生成**：新增 `layout/sidecar_layout.json` + `tools/layout/gen_layout.py`，生成 `native/src/bridge/layout.gen.h` 与 `java/rt/src/com/mcchajian/rt/Layout.java`；实体池、战斗/ext 侧车、掉落物 ABI/容量/步长/偏移不再由两端各自硬编码。`--check` 可验证生成物是否过期。
5. **热缓存安全并行光照**：在首轮冷启动并行基础上，用影子槽元数据模拟旧串行分配；仅当本次所有光照 job 分配到互不相同的槽（无同 tick 复用/驱逐冲突）时整批并行，否则退回旧逐任务路径。既把热 tick 重建降到约一半，又保持槽驱逐、published 基线和 delta 帧不变。

## 验收（Windows x64，4 逻辑核，20 模拟玩家，Lite + wire dedup）

对照基线：`check26`（四方向之前）与 `check27`（outbox 单改）。发布候选 `check37`（`check38` 为 LF 规范化后重建的相同源码）。

| 场景 | 基线 check26 | check37（本轮） |
|---|---|---|
| 1024 掉落物 / 1 GiB | P99 22.27 / P100 288.56 ms，over50 2 | P99 **11.15** / P100 **59.21 ms**，over50 **1** |
| 512 掉落物 / 256 MiB | P99 16.42 / P100 151.24 ms，over50 2 | P99 **11.74** / P100 **63.53 ms**，over50 **1** |
| 76 灯 roof stress | P99 56.16 / P100 73.27 ms，over50 20 | P99 **34.00** / P100 **53.20 ms**，over50 **1** |

- 逐字节一致性：三组运行 `state_hash`、`block_streams`、`light_by_receiver`、`moves_by_receiver` 与 check27/旧版全部相同；76 灯光照哈希仍为 `ec5badda…`。
- 峰值提交内存：1024→233.25 MiB；512/256→227.77 MiB；76 灯→233.57 MiB（4096 实体/玩家容量使 BSS 约增加 0.5 MiB，仍低于 256 MiB 限制）。
- 池槽：`[pool-sample] capacity=4096 online=20 mapped=20 player_slots=22 other_slots=1 free=4073`；22 中 2 个为 Java 固定 EntityProbe/fallback 测试玩家（`slot 0,1`），非泄漏。
- 掉落物活跃位图：`test_itemdrop_capacity.py` 通过 capacity 4096、merge200→4、merge>127、NBT 4096/4097→-4，以及 active_slots 升序枚举/despawn 清位断言。
- 玩家规模：`scripts/test-player-registry.ps1` 注册 700 在线、`max-players=700` 拒绝第 701 个、注销后重填 600 全部通过。
- 布局生成：`python -B tools/layout/gen_layout.py --check` 通过；Java 运行时含 `Layout.java` 编译通过。
- 回归：默认/Lite 启动各 7 项通过；JNI 拾取两种模式 `rc=2 ok=1`；wire replay 通过；104 光照域 11,075,584 B 通过。
- 最终 LF 源码重建 `check38` 复验：容量/位图/NBT、700 玩家注册、布局 `--check` 通过；76 灯 P99 43.20 / P100 56.38 ms / over50 1，光照哈希 `ec5badda…`，池槽 22。

## 配置与自适应说明

- **运行期玩家上限**：`--max-players N` 或 `server.properties max-players=N`；未显式配置时网络层上限为 `-1`（不拒绝登录，按实际资源增长）。实际并发最终受实体池槽位约束。
- **实体池容量**：默认 4096（`layout/sidecar_layout.json` 的 `entity_pool.capacity` / `combat.capacity`）。修改后执行 `python -B tools/layout/gen_layout.py`，重建 native 与 Java 即可（两端 ABI/常量同步）。仍不是无上限动态扩容；如需超过所选容量，调大 schema 或后续做分段池。
- **玩家注册表/宿主表**：`std::vector` 按需增长；纯内存不足时返回明确错误（`-2` / `dropped` 计数），不静默丢弃。

## 仍未覆盖 / 限制

- 实体池仍是固定容量的连续共享侧车（默认 4096）；不是任意时刻动态扩容。
- 热缓存并行仅在“影子分配互不冲突”时启用；冲突时自动退回串行（正确性优先）。
- 全部数据来自 Windows x64、回环客户端、4 逻辑核代理环境；ARM64 机顶盒、64 GB eMMC、100 个大型模组与真实 AI 仍未实测。
- 默认（非 Lite）短测存在既有 fixture 兼容失败（check31 同样失败，与本轮无关）。
- 4,000+ 真实玩家并发、完整 4096 掉落物同场未作为端到端压测场景。
