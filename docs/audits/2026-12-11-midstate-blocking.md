# 系统性流程问题：并发中间态阻塞（已发生 10+ 次）

## 现象
多 agent 并发编辑同一文件时，一个 agent 的**半成品**会让全仓构建失败，阻塞其它所有人。

## 已发生的 10 次
| # | Agent | 表现 | 阻塞对象 |
| --- | --- | --- | --- |
| 1 | `shadow-abi-v3` | `mth_clamp_f` 先用后定义（C3861） | 全体 |
| 2 | `tab-complete` | `CommandSuggestions.java` 未捕获 IOException | `entity-combat` |
| 3 | `itemdrop.cpp` | `&JNI_GetCreatedJavaVMs` 静态导入 → 宿主 `0xC0000135` | 全体 |
| 4 | `block-behavior` | `BlockBehaviorData.java` 20+ 语法错误 | `creative-place-fix` |
| 5 | `itemstack-nbt` | `InventoryBridge` 引用不存在的 `ItemMetaSelfTest` | `bossbar-scoreboard` |
| 6 | `perm-persist` | `PermissionSelfTest.java:698` `new HashMapFloor()` | 全体 |
| 7 | `wire-multiconn` | `broadcast_inventory_slot_sync` 未定义 | 全体 |
| 8 | `fix-scoreboard-kick` | 留下 `BossBridge.TARGET_ALL` 未限定名 | 全体 |
| 9 | `fix-range-time`/`fix-client-state-packets` | `play_state.h:715` 用 `kPlayEyeHeightStanding` 早于定义 | `fix-place-face2` |
| 10 | `fix-event-producer` | `play_state.cpp` 中间态 → `acceptor.cpp` obj 未重编 → LNK2019 | `fix-coord-cancel-p0` |

## 根因
1. **单文件多人编辑**（`acceptor.cpp` / `play_state.cpp` / `main.cpp` / `McPlayer.java` 被 6+ agent 改）
2. **编辑器是"文本替换"而非"原子提交"** —— 中间态必然存在
3. **构建是全局的** —— 任何一个 TU 坏，链接就失败
4. **没有"我改完了"的信号机制**

## 缓解措施（已做）
- ✅ 构建锁（`fix-build-hygiene`）
- ✅ staging + 原子发布（不杀运行中的宿主）
- ✅ 每个 agent 被反复要求"每次编辑后立刻构建"
- ✅ 写域声明（`fix-coord-cancel-p0` 主动声明占用）
- ✅ 失败后 tolerant：重试构建

## 根治方案（建议）
### 1) 文件级"编辑租约"（File Lease）
```
build/.leases/<file>.lease  —— 内容：agent 名 + 开始时间 + 预计时长
agent 编辑前先抢租约；抢不到就等或选别的文件
```
### 2) 原子提交（Staged Commit）
```
agent 改在 build/.staging/<agent>/ 下的副本
改完 + 构建通过 → 一次性 mv 到正式位置
```
**但这与"直接编辑产品文件"的工作流不兼容**（代价大）。

### 3) 最实用：**分层构建 + 快速反馈**
- 把 `acceptor.cpp`/`play_state.cpp`/`main.cpp` 拆成更小的 TU（降低单文件冲突面）
- 或：给每个 agent 一个 `build-native -OnlyMyTU` 的快速语法检查
  - `cl /c /std:c++20 <file>` 单 TU 编译（1-2 秒）→ 立刻知道有没有语法错
  - **不需要链接** → 不会因别人坏而失败

### 4) 信号机制
- agent 完成一组编辑 → 立刻 `build-native` → 回 "build green"
- 我作为 lead 在收到 green 后才派依赖它的任务

## 判定：这是**协作成本**，不是代码缺陷
- 不影响产品正确性
- 但会**显著降低并行效率**（每次阻塞 10-30 分钟）
- **10 轮流量比对循环中已损失约 3 小时**

## 建议下一轮改进
1. 给 `build-native.ps1` 加 `-SyntaxOnly`（`cl /c` 单 TU 语法检查，不链接）
2. 让 agent 在"编辑中"状态时明确广播 "editing <file>, will report green in N min"
3. lead 严格串行化"高冲突文件"的派单
