# 全项目逻辑审计 · 第五轮（逻辑正确性 + 跨模块接线完整性）

> **审计对象**：`J:\MC-chajian`（AstriumCore v0.17.0，31/31 缺口清零后）
> **审计时间**：2026-12-10 23:25 – 2026-12-11 00:30（+08）
> **写域**：只读审计；仅写 `docs/audits/2026-12-10-logic-audit.md` 与 `build/tmp/audit-logic/**`。
> **未修改任何产品代码 / native 代码 / 构建脚本 / 门禁。**
> **本轮口径**：重点不是"单模块内部对不对"，而是 **"已实现但没接上"** 与 **"接了但语义不对"**。
> 复现脚本与原始输出全部在 `build/tmp/audit-logic/`（见 §9）。
>
> ⚠️ **快照说明（重要）**：审计期间仓库有**并发 agent 正在改同一批文件**（`Bootstrap.java` 00:17、
> `PlayerRegistry.java` 23:35、`event/PlayerEventDispatcher.java` 23:40、`org/bukkit/event/**` 23:2x-00:2x）。
> 因此本报告对每一条结论都标注了**验证时点**；"§1-2 进/退服事件"这一条在审计开始时（23:30）
> 事实为"零派发"，审计中途被并发 agent 落盘修复——本报告按**落盘后状态复核**，并列出新代码自身的残留缺口。
> 引用行号以 00:30 快照为准（并发改动可能使其漂移）。

---

## 0. 摘要（先看这 7 个数字）

| 指标 | 数值 | 口径 |
| --- | --- | --- |
| **接线断层（已实现但没接上 / 接了但语义不对）** | **12 条**（P0 1、P1 7、P2 4）；另有 1 条 P0 在审计中段被并发修复（§1.2） | §1 |
| 修正后 **JNI 描述符失配** | **0 / 89** | `javap -s` 逐条比对：NativeBridge 24 + ShadowMemory 7 + ShadowDispatch 22 + upcall 36 = **89**；另有 `NativePlayerData` 34 个名字绑定单独核对（§2） |
| C++ → Java 事件（`EV_*`）覆盖 | **4/4 有消费者**（EV_TICK/BLOCK/BLOCK2/BLOCK_PLACE） | §2 |
| Java → C++ upcall 描述符 | **36/36 逐字符一致** | §2 |
| 「已实现事件类」无真实生产者 | **2 类**（`PlayerInteractEvent`、`EntityDamageEvent/EntityDeathEvent` 仅探针；`PlayerJoin/Quit/Move` 于审计中段已补接线） | §1-2、§2.3 |
| 项目自带权限自测 | **52/54 FAIL**（#34 功能、#54 性能） | §7 |
| 数字复测 | **10 项：4 项通过 / 2 项口径被混淆 / 1 项不合格 / 3 项未复测（写明原因）** | §7 |

**一句话结论**：JNI/事件环/描述符这一层是干净的（89/89、4/4）；**断层全部集中在"网络实体 ↔ Java 对象"的身份传递上** —— 掉落物拾取丢了 `entity_id`（**P0，多玩家进错背包**）、破块事件没有 `entity_id`、世界边界只做一次性广播、`PlayerMoveEvent` 取消不生效、`PlayerQuitEvent` 在玩家离线后才派发。这些正是"多 agent 各自交付、都在单连接场景下自测通过"留下的典型断层。

---

## 1. 接线断层清单（最重要）

> 判定标准：**实现存在**（有类/有方法/有导出）但**没有任何生产调用者**，或**调用者存在但传递的身份/语义缺失**，导致该功能在真实多连接/真实玩家场景下不生效。

### 1.1 【P0】掉落物拾取不按 `entity_id` 路由 —— 多玩家时物品进错背包

| 项 | 内容 |
| --- | --- |
| 证据链 | ① C++ 生产调用点已拿到"哪个玩家"：`native/src/net/acceptor.cpp:3288` `mc_itemdrop_pickup(found->second, kItemDropPickupRange)`（`found->second` = 该玩家的实体池槽）。<br>② 但 upcall 丢掉了身份：`native/src/bridge/itemdrop.cpp:220` `int java_collect_item(int item_id, int count)`，JNI 签名 `McItem.collectItem (II)I`（`itemdrop.cpp:192`）。<br>③ Java 侧因此只能"猜"背包：`java/rt/src/com/mcchajian/rt/entity/McItem.java:1044-1045` `InventoryBridge.current()`。<br>④ `current()` 的语义是**最近登记**：`java/rt/src/com/mcchajian/rt/inventory/InventoryBridge.java:91-99` `registerForPlayer()` 末尾 `registered = inventory;`（注释自己写着"默认实例指向最近登记的连接背包"）。<br>⑤ 断线**不回收**该默认实例：`InventoryBridge.java:103-105` `unregisterForPlayer()` 只删 `BY_ENTITY_ID`，不动 `registered`。 |
| 真实后果 | 2 个以上玩家在线时：**A 走到掉落物上把它"捡掉"（世界里的实体被 despawn），物品却进入最后进服的那个玩家的背包**；最后进服的玩家退服后，`registered` 仍指向他的 `PlayerInventoryImpl`（对象与其中的 `ItemStack` 不回收，后续拾取继续写进离线玩家背包）。单玩家场景完全正常——这正是 L-P1-10「网络已接线（拾取 + 合并）」e2e 能通过的原因。 |
| 为什么本轮才发现 | `L-P2-04` 的隔离测试只覆盖"放块/破块/私聊/BossBar/背包同步"，**没有覆盖掉落物拾取**；`L-P1-10` 的拾取测试是单玩家。 |
| 修法（1 处改 3 处） | `mc_itemdrop_pickup()` 已有 `player_slot`，取 `entity_id` → `java_collect_item(entity_id, item, count)` → Java `collectItem(int entityId,int itemId,int count)` → `InventoryBridge.inventoryOf(entityId)`；并在 `unregisterForPlayer()` 里若 `registered == 被注销实例` 则置 `null`。 |

### 1.2 【P0→已修复】真实玩家进服 / 退服事件：审计开始时零派发，审计中段被并发 agent 接线，**但残留 3 个语义缺口**

> **时点声明**：23:30 复核时 `PlayerQuitEvent` 全仓除自身定义外 **0 引用**、`PlayerJoinEvent` 只有 tick0 合成
> （`Bootstrap.java` 旧 :936-940 + `dispatchJoin()`）→ 属 **P0 阻断**（仓库 22:08 的 `Paper比对缺口报告.md:260-263,483` 已列为 P0-3）。
> 23:35–00:17 并发 agent 落盘 `java/rt/src/com/mcchajian/rt/event/PlayerEventDispatcher.java`（+ `PlayerRegistry` 23:35、`Bootstrap` 00:17），
> 现在 **已接线**：`PlayerRegistry.onJoin → dispatcher.onJoin`（:363）、`onMove → dispatcher.onMove`（:194）、`onLeave → dispatcher.onQuit`（:221），
> `Bootstrap.onTick` 在 tick 线程 `PlayerEventDispatcher.pump()`（:951）。**22:08 的 P0-3 在 00:17 后不再成立**。

按"接了但语义不对"复核新代码，仍有 3 个缺口（下表 1.11–1.13）。

### 1.3 【P1】世界边界只做"一次性全局广播"，`sendInitialTo` 零调用者

| 项 | 内容 |
| --- | --- |
| 证据 | `Bootstrap.java:961` 每 tick 调 `McWorldBorder.joinSyncTick()`；`McWorldBorder.java:196-206` 内 `initialSyncDone` 是**进程级一次性标志**，且只在 `sendInitial() > 0`（当刻至少 1 个连接）时置位。<br>**逐连接进服接口已实现但无人调用**：`McWorldBorder.java:230` `public int sendInitialTo(final int entityId)`，全仓 0 调用者（该文件 :34 的注释自述"供 native 一行接入"——这一步没做）。 |
| 真实后果 | 第一个连接收到 `InitializeBorder(0x2A)`；**之后每个进服的玩家都收不到**（客户端边界退回默认 29999984 格）。真实客户端"可见壁障并随 setCenter 移动"的验收（L-P1-07）是单客户端，掩盖了此断层。 |
| 修法 | 在 C++ 进 PLAY 的位置（`acceptor.cpp:5889` 附近，`t_inventory_entity_id = play_session.entity_id;` 之后）upcall `McWorldBorder.sendInitialTo(entity_id)`；`joinSyncTick` 的一次性标志改为诊断计数即可。 |

### 1.4 【P1】放块不校验"目标方块可替换" → 可覆盖固体方块

| 项 | 内容 |
| --- | --- |
| 证据 | `native/src/net/play_state.cpp:1670` `play_validate_block_target()` 只校验：y 高度域 / store 已挂载 / 区块已装载 / 区块已发给该客户端 / 距离 ≤ 6 格（`:936` `kPlayMaxInteractionDistance=6.0`）。**全程没有 replaceable 判定**，随后直接 `store_write_block(...)`。<br>Java 侧也没有该判据可用：`McBlock.java:486` `isReplaceable()` → `UnsupportedOperationException`（"缺 blocks.json replaceable 字段"）。 |
| 真实后果 | 改客户端可把任意方块（石/基岩除外仅因客户端自己拦截）替换成手里方块：世界完整性被破坏，且与 vanilla `state.canBeReplaced()` 语义直接冲突（"放置的目标校验"是咬合最紧的语义点之一）。 |
| 修法 | 生成期把 `replaceable` 位补进 `RegAttrs`（或先落一份 25 个常见 replaceable 的最小表并显式 UOE 其余），native 放置路径读该位；`McBlock.isReplaceable()` 走同一位。 |

### 1.5 【P1】`BlockBreakEvent` 的 player 恒为 `null`

| 项 | 内容 |
| --- | --- |
| 证据 | `Bootstrap.java:1415`（EV_BLOCK）与 `Bootstrap.java:1448`（EV_BLOCK2，真实网络破块）都是 `new BlockBreakEvent(block, null)`。<br>根因在 ABI：`native/include/mcchajian/bridge/abi.h:96-97` `MC_EV_BLOCK2` 的字段是 `a=坐标, b=新 state, reserved=旧 state`，**没有身份字段**（对比 `MC_EV_BLOCK_PLACE` 用 `reserved` 高位带了 `entity_id`，见 `EventRing.java:51-70` 与 `Bootstrap.java:1106-1124` 的解码）。 |
| 真实后果 | 插件在 `BlockBreakEvent` 里 `getPlayer()` 拿到 null（NPE 或"无法判断是谁破坏"）；破块/掉落/领地逻辑不可用。放块事件有身份、破块事件没有——**同一类事件双向不对称**。 |
| 修法 | append-only 新事件类型（type=5，`EV_BLOCK_BREAK`）或在 `EV_BLOCK2` 的 `reserved` 高位追加 `entity_id`（保留旧解码兼容），Java 侧用 `PlayerRegistry.get(entityId)` 构造真实 `Player`。 |

### 1.6 【P1】BossBar 的玩家集合在断线时从不清理

| 项 | 内容 |
| --- | --- |
| 证据 | `McBossBar.java:57` `private final Set<Player> players = new LinkedHashSet<>()`；`McBossBar.sendToPlayers()`（:329-345）按集合内每个玩家的 `getNetworkEntityId()` 定向发送。<br>断线路径 `PlayerRegistry.onLeave()`（:200-232）只做 `BY_ENTITY_ID/BY_NAME/BY_UUID/ONLINE` 注销 + `markOffline()` + 背包注销 + `player.remove()`，**没有任何 boss-bar 解绑**；全仓 `PlayerQuitEvent` 0 引用（见 1.2），也就不可能有 quit 钩子。 |
| 真实后果 | vanilla/Paper 在玩家退服时把该玩家从所有 `ServerBossEvent` 移除；本运行时集合永久保留离线 `McPlayer`（小内存泄漏 + 之后每次 ADD/进度更新都向已消失的 entity_id 发一次空包，`sendPlayPacket` 返回 0）。若将来 entity_id 不再"进程内单调"（如复用连接号），会变成串台。 |
| 修法 | `PlayerRegistry.onLeave` 里遍历 `BossRegistry` 所有 bar → `bar.removePlayer(offline)`；或在 `onLeave` 尾部派发 quit 事件后由 `McServer` 统一清理。 |

### 1.7 【P1】非默认权限组对任何玩家都不可达（组/继承/负权限形同虚设）

| 项 | 内容 |
| --- | --- |
| 证据 | `org/bukkit/permissions/PermissibleBase.java:238-300` `recalculatePermissions()` 只注入 `PermissionService.defaultGroupPermissions()`（:258）——即**只有 `default: true` 的组**。`PermissionGroup`（含继承/负权限）没有任何"玩家 → 组"的解析入口（`PermissionService` 里无 `groupsOf/groupsFor`）。 |
| 可复现证据 | 项目自带自测直接红：`PermissionSelfTest` → `[perm] selftest 34 yml-map-style-negative FAIL (group={bukkit.command.help=false} playerHelp=true)`；`yml-map-style-negative`（`PermissionSelfTest.java:481-487`）断言 `mapperPlayer.hasPermission("bukkit.command.help")==false`，但 `mapper` 组是 `default: false`（`PermissionSelfTest.java:434`），而玩家 "Mapper" 不是 OP → 永远只吃默认组 → 返回 true。**组本身解析是对的（`group={...=false}`），错的是"玩家不可能属于该组"**。 |
| 后果 | `permissions.yml` 的组/继承/负权限只在 `PermissionService.getGroup()` 这个"内存视图"里成立，**对任何真实玩家的 `hasPermission()` 都不生效**。P2-06 的"组继承/负权限"交付在玩家维度未接线。 |

### 1.8 【P2】世界数据「近实时」接口的旁路：`inventory_set_creative_item_current` 兼容路径

| 项 | 内容 |
| --- | --- |
| 证据 | `acceptor.cpp:5057-5067`：`inventory_set_creative_item(entity_id,...)` 返回 `-1`（该玩家背包未登记）时**降级**到 `setCreativeItem(current)`（无 entity 重载，写"最近登记"背包）。日志写明"不静默降级"，但**语义仍是把 A 的创造模式物品写进 B 的背包**的窗口（例如 onJoin 未完成的首屏窗口）。 |
| 后果 | 低概率但真实存在（JVM 启动窗口 / 注册窗口内的创造模式槽）。与 1.1 同根：**"无 entity 重载"是串台入口**，应在全部网络路径删除。 |

### 1.9 【P2】零调用者的"接线缝" API（实现存在但没人用）

| API | 位置 | 结论 |
| --- | --- | --- |
| `McWorldBorder.sendInitialTo(int)` | `McWorldBorder.java:230` | 逐连接边界同步（见 1.3），0 调用者 |
| `ScoreboardBridge.sendTo(long,int,byte[])` | `ScoreboardBridge.java:76` | 逐玩家计分板定向（`McScoreboard` 全走广播 `send(0,...)`，类注释自认"v1 一律广播"） |
| `MessageBridge.sendSubtitle/sendTitlesAnimation/sendTabList` | `MessageBridge.java:191/201/213` | 0 调用者；`McPlayer` 自己拼 `MessageWire` 走 `sendToSelf`，属重复实现 |
| `BukkitBridge.playerInventory(Player)` | `BukkitBridge.java:426` | 0 调用者（`McPlayer.getInventory()` 直接返回自身字段 `McPlayer.java:2850`） |
| `McBlock.isReplaceable()` | `McBlock.java:486` | 明确 UOE（缺属性数据，见 1.4） |
| `McItem.collectItem` 的 `current()` | `McItem.java:1045` | **不是死代码，是错误路由**（见 1.1） |

### 1.10 【P2】`registered` 默认背包实例的 stale 泄漏

`InventoryBridge.java:94-99` 在每次 `registerForPlayer` 时把 `registered` 指向最新玩家；`:103-105` 注销时不回收 → 最后一个退服玩家的 `PlayerInventoryImpl`（41 槽 `ItemStack` + 引用链）随进程存活。与 1.1 同一个根因，修 1.1 时一并修净。

---

### 1.11 【P1】`PlayerMoveEvent` 的取消语义不生效
| 项 | 内容 |
| --- | --- |
| 证据 | `PlayerEventDispatcher.pump()`：`final PlayerMoveEvent event = new PlayerMoveEvent(...); pm.call(event); MOVE_DISPATCHED.incrementAndGet();` —— **`pm.call` 之后完全不检查 `event.isCancelled()`**；而入队前位置**已经**写进 C++ 实体池（`PlayerRegistry.onMove:190-196`：先 `applyNetworkPosition` 再 enqueue）。 |
| 真实后果 | 插件写 `@EventHandler public void onMove(PlayerMoveEvent e){ e.setCancelled(true); }`（防走查/区域禁足的标准写法）**完全无效**：玩家继续移动，且没有任何"拉回/纠偏"包。这属于"接了但语义不对"——比没接更危险（插件作者会以为生效）。 |
| 修法 | `pump()` 里 `if (event.isCancelled())` → 用 `from` 位置回写 `applyNetworkPosition` + 发 `Synchronize Player Position` 纠偏（或在 `onMove` 入队时就同步派发、取消则直接拒绝该包）。 |

### 1.12 【P1】`PlayerQuitEvent` 在玩家"已离线 + 实体池槽已回收"之后才派发
| 项 | 内容 |
| --- | --- |
| 证据 | `PlayerRegistry.onLeave`（:216-232）顺序：`BY_ENTITY_ID.remove` → `PlayerEventDispatcher.onQuit(player)`（**仅入队**）→ `BY_NAME/BY_UUID/ONLINE` 移除 → `player.markOffline()` → `InventoryBridge.unregisterForPlayer` → `player.remove()`（despawn 池槽）。而真正派发在**下一 tick** 的 `pump()`（连接线程不派发）。 |
| 真实后果 | 插件在 `PlayerQuitEvent` 里看到的 `event.getPlayer().isOnline()==false`；`getLocation()` 读的是**已回收的实体池槽**（槽复用后可能读到别的实体坐标）；vanilla 在事件期间 player 仍 online。若进程在下一 tick 前退出，quit 事件**直接丢失**（队列随进程销毁）。 |
| 修法 | quit 的"置离线/回收槽"延后到 pump 派发之后（加一个 pending-offline 阶段），或 pump 前先 `markOffline` 顺序调换；至少让 `McPlayer.getLocation()` 在离线后读快照坐标而不是池槽。 |

### 1.13 【P2】tick0 合成 `PlayerJoinEvent` 与真实进服事件重复（且合成玩家是假的）
| 项 | 内容 |
| --- | --- |
| 证据 | `Bootstrap.java:955-957`（`dispatchJoin()` 仍在 `tick==0` 时合成）与 `PlayerEventDispatcher.pump` 的真实 join **同时存在**；合成事件用的是 `bukkitPlayer` 这个**进程内代理玩家**（`Bootstrap.java:1238` `new PlayerJoinEvent(bukkitPlayer)`），不是任何真实连接。原注释理由是"C++ 尚无玩家源"——现在已有（`PlayerRegistry.onJoin`）。 |
| 真实后果 | 有真实客户端时插件会先收到一条**假玩家的 join**（名字 `McPlayer`、坐标 (3.5,5.0,5.5)），再接真实 join；只按 `getPlayer()` 记状态的插件会凭空多出一个玩家。无连接运行（门禁基线 44 行）依赖这条合成事件，所以不能直接删——应按"是否已有真实玩家源"显式门控。 |
| 修法 | 仅在"无真实玩家源（纯 bench/无网络）"时合成；或在文档/输出基线里承认这是 bench 专用事件并改名（`dispatchBenchJoin`）。 |


## 2. 双向一致性失配清单

### 2.1 JNI 描述符：**0 失配 / 89 条**

方法：用 `F:/JDK21/.../javap.exe -s -p` 导出 Java 侧**真实描述符**，与 C++ 的 `JNINativeMethod` 表 / `GetStaticMethodID` 字面量逐条比对（脚本 `build/tmp/audit-logic/verify_descriptors.py`，命令与输出见 §9）。

| 绑定表 | 位置 | 条数 | 结果 |
| --- | --- | --- | --- |
| `com.mcchajian.rt.NativeBridge` | `native/src/host/jvm_host.cpp:1914-1940` | 24 | **24/24 一致**（含曾经的坑 `worldtimeSetWeather` = `(ZZJJ)V`、`entitySpawn` = `(IDDDD)I`、`sendPlayPacket` = `(II[B)I`） |
| `gen_nms.shadow.ShadowMemory` | `native/src/host/jvm_host.cpp:2101-2109` | 7 | 7/7 |
| `gen_nms.shadow.ShadowDispatch` | `native/src/bridge/shadowdispatch.cpp:4245-4277` | 22 | 22/22（对 `tools/codegen/gen-nms/classes-real-named` 的生成类） |
| upcall 缓存（InventoryBridge 17 + itemComponents 4 + PlayerRegistry 3 + ChatBridge 2 + Bootstrap 3 + McWorld 1 + McItem 5 + CommandBridge 1） | `acceptor.cpp:773/1249/1761/2092`、`play_state.cpp:1961-1968`、`jvm_host.cpp:1972-1982,2018`、`itemdrop.cpp:181-197` | 36 | 36/36 |
| `NativePlayerData` 34 个 `Java_com_mcchajian_rt_playerdata_...` 导出 | `native/src/world/playerdata.cpp` | 34 | 34/34 名称集合一致（无遗漏/无多余；非 RegisterNatives，按符号名绑定） |

**结论**：`(IDDDDFF)V` vs `(IDDDFF)V` 那类笔误已全部清零；本轮没有新的描述符失配。

### 2.2 事件环：4/4 双向

| `EV_*` | 值 | C++ 生产者 | Java 消费者 |
| --- | --- | --- | --- |
| `EV_TICK` | 1 | `begin_tick` | `Bootstrap.drainEvents` → `TickEvent` |
| `EV_BLOCK` | 2 | 64³ 覆盖层 commit | → `BlockEvent` + `BlockBreakEvent`（player=null，见 1.5） |
| `EV_BLOCK2` | 3 | store 写/网络破块 | → `BlockBreakEvent`（真实坐标） |
| `EV_BLOCK_PLACE` | 4 | 网络放块 `0x3F` | → `BlockPlaceEvent`（带 entityId/itemId/face/remaining） |

默认 40 tick 实测：`[events] tick=40 block=4 consumed=44 dropped=0`（`build/tmp/audit-logic/host_rel.out`），环水位/丢包计数自洽；Java 对未知 `type` 静默跳过（append-only 兼容成立）。

### 2.3 Java 事件类的"无生产者"清单（注册成功、永不触发）

| 事件类 | 构造/派发点 | 结论 |
| --- | --- | --- |
| `PlayerQuitEvent` | **0**（23:30 时点）→ **已接线**（`PlayerEventDispatcher.java:172`，23:40 落盘） | 审计中段被并发修复；派发时点仍错（§1.12） |
| `PlayerJoinEvent` | tick0 合成（`Bootstrap.java:1238`）+ **真实进服**（`PlayerEventDispatcher.java:150`） | 真实进服已接线；tick0 合成变成重复/假玩家（§1.13） |
| `PlayerMoveEvent` | **0**（23:30 时点）→ **已接线**（`PlayerEventDispatcher.java` MOVES 合并 + pump） | 已接线但**取消不生效**（§1.11） |
| `PlayerInteractEvent` | **0** 构造点（当前仍为 0） | 网络 `use_item_on` 只派发放块/破块事件；交互事件未接 |
| `EntityDamageEvent` / `EntityDeathEvent` | 仅 `CombatProbe.java:307/150/199`、`EntityProbe.java:105/182`（探针） | 真实玩家攻击（`mc_combat_attack`）不派发；`McEntity.damage()` 注释自述"不派发任何事件（由驱动方负责）"，但**没有驱动方** |
| 其余 300+ 事件 | 仅 `SimplePluginManager` 注册 | 与 `docs/Paper比对缺口报告.md:240,253-256` 一致（该报告已把这批列为阻断级） |

> 说明：这不是"新发现"，但它是本轮"接线断层"里**影响面最大的一类**（插件生态）。仓库另一份审计（`Paper比对缺口报告.md`，22:08）已明确记录，而 `docs/31条缺口跟踪表.md` 的「31/31 全清」**不包含**这一维度——两个口径必须并列阅读，否则会得出错误结论。

### 2.4 `HandlerList` 半接线

28 个事件类中只有 **17 个** override `getHandlers()`；其余 11 个的 `Event.getHandlers()` 落到 `Event.java:83-85` 的 UOE。`BlockBreakEvent/BlockPlaceEvent/PlayerJoinEvent` 已 override（`BlockBreakEvent.java:53`、`BlockPlaceEvent.java:136`、`PlayerJoinEvent.java:71`）——即**真正被派发的 5 种事件都在**；但插件 `event.getHandlers()`（少数框架/调试用法）对其余事件类会抛 UOE。严重度低，登记为一致性缺口。

---

## 3. 状态机泄漏清单（断开 / 错误路径未清理）

| # | 泄漏点 | 证据 | 影响 |
| --- | --- | --- | --- |
| 3.1 | **BossBar 玩家集合**（详见 1.6） | `McBossBar.java:57` + `PlayerRegistry.onLeave` 无清理 | 泄漏 + 语义偏差 |
| 3.2 | **默认背包 `registered`**（详见 1.10） | `InventoryBridge.java:103-105` | 离线玩家背包对象常驻 |
| 3.3 | JNI **类 global ref 不释放**：`InventoryBridge/ChatBridge/CommandBridge/PlayerRegistry` 各 1 个（`acceptor.cpp:961/1453/1976/2298`），全仓 `NewGlobalRef=12` vs `DeleteGlobalRef=3` | 只影响宿主 teardown/热重载（`L-P1-09 reload()` 场景会累积） | 低（进程级单例） |
| 3.4 | 玩家实体池槽 | `PlayerRegistry.onLeave` → `player.remove()` 在 `try { } catch (Throwable ignored)`（:228-233）：池不可用时**静默不回收** | 槽位泄漏，池满后新玩家无法建句柄（有注释承认，但无计数） |
| 3.5 | 连接线程 attach/detach | `acceptor.cpp:6105-6109` 成对 detach；`serve_client` 为单出口循环（无中途 `return`，已核 `5919-6250` 区间） | ✅ 无泄漏 |
| 3.6 | 启动窗口的 onJoin 重试 | `acceptor.cpp:5969-5990` 复盘：`player_java_registered` 只在 onJoin 成功后置 true，disconnect 时严格配对（:6098-6104） | ✅ 配对正确 |
| 3.7 | 聊天请求在连接线程超时 | `ChatBridge.submit()`（:330-360）：超时后 `PENDING.remove()` 撤回；已被取走则等 `LATE_GRACE_MS` 再回退；`CountDownLatch` 两段都 `countDown` | ✅ 无泄漏（事件是否派发由 `expired()` 判定，避免迟到副作用） |
| 3.8 | 方块的 place/break 原子性 | 放块：`inventory_place_held_block()`（扣物品）→ store 写 → 事件 → 取消则 `storeApplySilent` 回滚 + 退还物品（`acceptor.cpp:4510-4570`）；破块：先写+广播，再 `EV_BLOCK2` 派发，取消则回滚并通过 `sweep_block_rollback_watches()`（:3069/3497）补发 `Block Update` 补偿客户端 | ✅ 有补偿窗口（已在注释里声明缺点：广播→回滚之间客户端可能瞬见） |

---

## 4. 语义偏差清单（vs vanilla，按严重度）

| 严重度 | 项 | 我方实现 | vanilla/Paper | 证据 |
| --- | --- | --- | --- | --- |
| **高** | 放块目标校验 | 只校验高度/区块/距离，**无 replaceable**；可覆盖固体方块 | `state.canBeReplaced()` 才允许放置 | `play_state.cpp:1670-1720`；`McBlock.java:486` UOE |
| **高** | `PlayerMoveEvent` 取消 | 已派发（`PlayerEventDispatcher.pump()`），但**忽略 `isCancelled()`**、无回拉/纠偏；位置在派发前已写池 | 取消 → 拉回原位（`Player#teleport`） | §1.11；`PlayerEventDispatcher.java` pump 段 |
| **中** | 真实 join/quit 派发时点 | 已接线（见 §1.2），但 quit 在 `markOffline()+remove()` **之后**才 pump，move 事件不纠偏 | join 时在线、quit 时仍在线并最后派发 | §1.12 |
| 低 | 掉落物拾取判据 | **以玩家脚部点为心、半径 1.5 的球**（`acceptor.cpp:3072`、`itemdrop.cpp:643-680`） | `Player.tick()` 用 `getBoundingBox().inflate(1.0, 0.5, 1.0)` 取实体：水平 ±1.3、垂直 [脚−0.5, 脚+2.3] | **形状/口径偏差**（不是"更远"）：水平略宽（1.5 > 1.3）、垂直明显更窄（1.5 < 2.3，站在 2 格高的物品上方无法拾取）。另：`pickup_delay` 由 `mc_itemdrop_set_pickup_delay` 提供，默认值本轮未核 |
| **中** | 玩家移动校验 | 只做有限值/世界边界/单包位移 ≤100 格（`play_state.h:580`、`play_state.cpp:814-870`）；无 tick 配额、无重模拟纠偏 | 速率/飞行/贴地校验 + 服务端重模拟 + 拉回 | 仓库已文档化（`Paper比对缺口报告.md:386-392`），与本轮一致 |
| **中** | `BlockBreakEvent.getPlayer()` | 恒 null | 破坏者玩家 | §1.5 |
| **中** | 非默认权限组 | 只对 `default:true` 组生效 | 玩家可属于多个组（继承/负权限） | §1.7（且自测红） |
| 低 | `getHighestBlockYAt` | 仅 `WORLD_SURFACE`；空列返回 `getMinHeight()`（-64） | 其他 HeightMap 与空列语义：返回最低 y 亦为 vanilla 口径（`OCEAN_FLOOR/MOTION_BLOCKING` 明确 UOE） | `McWorld.java:1287-1324`；语义本身**未发现偏差**，但覆盖窄 |
| 低 | 计分板 display slot | 0x60 真实下发、`setDisplaySlot(null)` 清理；`ScoreboardBridge` 全广播 | vanilla 同样广播（同一 objective 对所有人一致） | `McObjective.java:141-166`、`McScoreboard.java:134-260`；**未发现偏差**（逐玩家定向 `sendTo` 未接线，见 1.9） |
| ✅ 正确 | 光照 `skyDarken` | 完整 vanilla 公式（昼夜曲线 + 雨 5/16 + 雷 1/2，缓存按 day_time/weather 失效），`packed = sky\|block<<4\|skyDarken<<8`，`getLightLevel=max(sky-skyDarken,block)` | 同 | `jvm_host.cpp:1240-1320`、`McWorld.java:592-601` |
| ✅ 正确 | 聊天长度 | 774 `readUtf(256)`：字节 ≤ 768 + UTF-16 码元 ≤ 256 + 严格 UTF-8 校验 | 同 | `play_state.cpp:1544-1556`、`:1340-1370` |
| ✅ 正确 | `maxStackSize` | item 注册表 `maxStack` 表 + 创造槽 `count>max` 明确拒绝（-4），不夹取 | vanilla 忽略超量 | `InventoryBridge.java:563-600`、`ItemComponentCodec.java:45` |
| ✅ 正确 | 命令参数切分 | 走 `SimpleCommandMap.dispatch`（Bukkit legacy 语义：空白切分，无引号） | CraftBukkit 同 | 无引号是 Bukkit legacy 一致行为，非偏差 |
| ✅ 正确 | 传送 | `/tp` 写真实实体池坐标；可见性由 view-distance 差集重发（`Bootstrap`/chunk 视图逻辑），非"传送即全量重发" | vanilla 由 ticket/chunk 系统加载 | `TeleportCommand.java:85` |

---

## 5. 并发风险清单

| # | 风险 | 证据 | 评估 |
| --- | --- | --- | --- |
| 5.1 | **网络线程入口无异常护栏**：`acceptor.cpp` / `play_state.cpp` **`catch` 计数 = 0**；连接线程在 `acceptor.cpp:5901` 直接 `std::thread(&Acceptor::serve_client,...).detach()`，无 try/catch 包装。任何 C++ 异常（`bad_alloc`/`std::string`/`system_error`）→ `std::terminate` → **整进程退出，且该连接的清理路径（onLeave/实体池/背包注销）不会执行** | `grep -c catch acceptor.cpp` = 0；对比 `threadpool.cpp` 的 `guarded_call` / `itemdrop.cpp` 的 ABI `catch(...)` | **高**（概率低但后果是整进程） |
| 5.2 | **JNI 热入口无 `try/catch`**：`jvm_host.cpp`（24 个 NativeBridge 入口，含 `mc_jni_sendPlayPacket` 的 `std::vector::resize`，`jvm_host.cpp:1435-1470`）与 `shadowdispatch.cpp`（22 个入口）catch 计数均为 0 → C++ 异常可越过 JNI 边界（UB）。而仓库自己的铁律（`jni_exports.cpp:5`）是"任何情况下不得让 C++ 异常越过 JNI 边界" | `jvm_host.cpp` 0 catch；`jni_exports.cpp` 3 catch | **中**（与自述规则不一致） |
| 5.3 | 锁顺序 | 未发现自死锁：`play_slots_mutex()` 始终是叶子锁（`acceptor.cpp:670-690`），`play_slots_add/remove/snapshot` 在持锁后只访问无锁 accessor（`play_slots()` 本身不加锁）；4 个 `jni.init_mutex` 只在"类/方法解析"期间持有，**不在 Java 调用期间持有**（`inventory_call0` 先 `ensure()` 返回再 CallStatic，`acceptor.cpp:793-810`） | ✅ 无 ABBA 风险 |
| 5.4 | 连接线程阻塞式 upcall（聊天） | `acceptor.cpp:4729-4736` 注释明写"**连接线程**调 Java，阻塞 ≤500ms 等 tick 线程派发；绝不能在 tick 线程调用"；tick 线程 `Bootstrap.onTick` → `ChatBridge.processPending()` 消费 | 设计正确；风险=超时回退（不丢消息，:4740-4746 回退旧广播）。**但若 tick 线程被插件长任务卡住 >500ms，聊天会持续降级**（无告警节流，只有 `logOnce`） |
| 5.5 | `thread_local t_inventory_entity_id` | `acceptor.cpp:973,5889`：路由键靠"每连接一线程"成立。当前 accept 模型确为一连接一线程（`std::thread`），故成立；**但一旦改为线程池/复用**，同一 worker 上多个连接会共享最后一个值 → 静默串台。属于"隐性架构耦合"，应加断言/文档 | 中（现状安全） |
| 5.6 | `ConcurrentHashMap` 复合操作 | `PlayerRegistry` 的"重复 entityId 清理 + 新建"整体在 `CREATE_LOCK`（:312-347）内，`ONLINE` 用 `CopyOnWriteArrayList` → 原子性可接受。`ChatBridge.PENDING_COUNT` 是"先 `add` 再 `incrementAndGet`，超限则 `remove`"（:330-340）→ 计数可瞬时超 `MAX_PENDING`（有界、无损坏） | 低 |
| 5.7 | 线程池优雅关闭 | `threadpool.cpp:98,134-150`：`stop=true` + `join()`；宿主 `main.cpp:1068` RAII guard 退出时 `mc_threadpool_shutdown()` | ✅ |
| 5.8 | 实体池 / 掉落物 / BossBar 回收 | 实体池：despawn 有；掉落物：拾取/合并/超时/虚空回收均有计数（`itemdrop.cpp`）；BossBar：**见 1.6 未回收** | 中 |

---

## 6. 错误处理一致性清单

| 项 | 结果 |
| --- | --- |
| **真正空 catch（`catch(...){}`）** | **Java 0 处；C++ 0 处**（脚本 `build/tmp/audit-logic/empty_catch.py`） |
| **"仅注释"catch** | Java **34** 处、C++ **4** 处；抽查全部有明确理由（例：`HandlerList.java:92` StackWalker 诊断缺失、`SimplePluginManager.java:158` logger 不可用、`threadpool.cpp:61` 记录失败、`jni_exports.cpp:56` 末 tick 兜底）→ **不属于吞异常** |
| **该失败的失败** | 大量正向样本：`worldtime*` 未接线/非 tick 线程 → `IllegalStateException`（`jvm_host.cpp:997-1015`）；`world*LightAt` 未接线 → `IllegalStateException`；`getHighestBlockYAt` 无数据源 → UOE（`McWorld.java:1322-1324`）；`place/break` 非法目标 → 拒绝且 `store` 不变；`collectItem` 背包不可用 → 返回 -1/0 且物品**不消失**（`itemdrop.cpp:678-690`） |
| **该成功的成功** | 未发现"正常路径多余 UOE"（UOE 均为缺数据源类，且消息写明缺什么） |
| **不一致 1** | 定向发包到不存在连接 → `sendPlayPacket` 返回 0，**无任何日志**（`MessageBridge` 仅在 debug 开关下记录，`MessageBridge.java:328`）。与"不伪造送达"精神一致，但与"失败要可观测"不一致 |
| **不一致 2** | 网络层完全无异常护栏（§5.1/5.2）：同一仓库里 `threadpool/itemdrop/jni_exports` 都做了 `catch(...)` 边界，**最热的网络与 JNI 层反而没有** |
| **不一致 3** | `PlayerRegistry.onLeave` 里 `player.remove()` 的 `catch (Throwable ignored)`（:228-233）没有计数/日志，池满时无法观测（与 §3.4 同一处） |

---

## 7. 数字复测表（声称 vs 实测）

> **读数规则（沿用 `docs/性能基线-Release.md §0.2`）**：只认同窗口 min/median；本仓库当前多 agent 并行构建，负载 27–73% 波动，**跨窗口数字不可直接比较**。本轮测量统一用 `build/native/msvc-x64-rel/`（`RelWithDebInfo /O2`）+ 现场采样 `psutil.cpu_percent`。
> **权威参照优先级**：真实 vanilla/Paper jar 对拍 > 同二进制现场实测 > 项目内自测断言 > 文档声称。

| # | 声称值 | 来源 | 本轮实测 | 判定 |
| --- | --- | --- | --- | --- |
| 1 | `getDrops` **7.66 ns** | `docs/31条缺口跟踪表.md:49` | `block.getDrops` = **10.41 ns**（`drops.stone`=8.10）；7.66 ns 在权威基线里是**另一个指标**：`docs/性能基线-Release.md:84` 的"原生 `block_get`（宿主 API 表）7.66 ns/op" | ❌ **数字错配**（同一数字被贴到三个不同指标上：C++ `block_get` / `drops.stone` / Java `Block#getDrops`） |
| 2 | `sendMessage` **15.64 ns** | `build/tmp/_perf5_msgbench_after.log:2`（Debug 口径） | Release 现场 3 次：19.56 / 19.84（单跑）、min **16.83 ns**（2 跑取 min，负载 58.5–73.2%）；权威基线 `性能基线-Release.md:102` 用另一 harness 为 min 25.41 / median 34.64 | ⚠️ **弱复测**：与 Debug 声称差 +8%（同向偏慢）；但与 Release 基线口径**不可比**（不同 harness/负载） |
| 3 | `sendPlayPacket` **12.00 ns** | 同上 log | min **11.30 ns**（单跑）/ 14.13（高负载） | ✅ 复测通过（-6%，负载内合理） |
| 4 | `isInside` **100,013 点 0 失配** | `docs/31条缺口跟踪表.md:53` | **100,013 / 0 失配**（用 `_testserver/versions/1.21.11/paper-1.21.11.jar` 的**真实 vanilla `WorldBorder.isWithinBounds`** 对拍，脚本见 §9） | ✅ **权威参照复测通过**（不是自洽） |
| 5 | `getState()` **5.74 ns** | `docs/31条缺口跟踪表.md:34` | **未复测**：仓内找不到针对 `McBlockState.getState()` 的微基准 harness（`Module` 内无 bench 分支）；最近似指标 `[hold] getType` = **5.07 ns**（同为 state→Material 读，但**不是同一方法**） | ⚠️ 未复测（原因明确），不冒充 |
| 6 | `mc_combat_attack` **5.4 / 14.04 ns** | `docs/31条缺口跟踪表.md:123`（5.4–7.3）+ 审计口径 14.04 | 现场 `[combat-bench] ops=2000000 rounds=9`：`ns_per_op=**14.36**`、`fresh_target=**5.83**`、`immunity_fastpath=2.42`、`entity_damage=1.91` | ⚠️ **列名混淆**：14.36≈14.04（口径对）；但文档把 **5.4（fresh_target 子路径）当成"mc_combat_attack 总价"**，真实总价是它的 **2.5×** |
| 7 | `entityId` 查找 **17.2 ns** | `docs/31条缺口跟踪表.md:72` | `[players] lookup n=1000000 ns_per_op=**11.2**` | ✅ 复测通过（实际更快，声称偏保守） |
| 8 | `hasPermission` **33.34 ns** | 审计口径（审计前误报 0.5–0.9） | `PermissionSelfTest` 自测：hit=**37.48**、default-miss=**49.95**、group-hit=**47.40**、HashMap 地板 2.21；其中 **group-hit 47.40 > 阈值 40 → 自测 FAIL** | ❌ **不合格**：真值 ~37–50 ns（不是 33.34，更不是 0.5–0.9）；且跟踪表 `:129` **仍留着 0.5–0.9 ns 假值**（"已纠正"没落盘） |
| 9 | 高熵写回 **19.0 ms/区块** | `docs/性能基线-Release.md:102` | **未复测**：复现命令需 `--store-fill --region-write`，**会写 region 文件**，超出本轮"严格只读"约束 | ⚠️ 未复测（原因=只读约束） |
| 10 | 区块编码 **6.05 µs/区块** | `docs/31条缺口跟踪表.md:123` | `chunk_payload_probe`（R4 二进制 + `_testserver/world/region`）：**5.860 µs/区块**（min 5.86，avg 146.5 µs / 25 区块） | ✅ 复测通过（-3%，同一 harness 同口径） |
| 附 | 默认 40 tick 门禁 | — | `build/tmp/audit-logic/host_rel.out` = **44 行、`G1-OK`、`[events] tick=40 block=4 consumed=44 dropped=0`**、`[bukkit] dispatched=10 cancelled=3 exceptions=0` | ✅ 基线未被本轮工作影响 |
| 附 | 权限自测 | 声称"15/15 / 74/74 PASS" | **52/54 FAIL**：`#34 yml-map-style-negative`（功能，见 1.7）、`#54 perf-group-path`（47.40 > 40） | ❌ 项目自测当前是红的 |

**数字口径总结**：10 项声称里 **4 项复测通过**（sendPlayPacket / isInside / entityId / chunk encode），**2 项口径被混淆**（getDrops 7.66 张冠李戴；combat 5.4 是子路径），**1 项不合格**（hasPermission），**3 项未复测且原因已在表内写明**（getState、高熵写回、部分 sendMessage）。

---

## 8. Top 10 必须修的问题（按影响排序）

| 排名 | 问题 | 影响 | 修法要点 | 证据 |
| --- | --- | --- | --- | --- |
| **1** | 掉落物拾取不按 entity_id 路由（多玩家进错背包 + 离线默认实例 stale） | 多连接数据串台/物品归属错误；单机测试永远发现不了 | `mc_itemdrop_pickup` 传 `entity_id`；`McItem.collectItem` 加 entity 参数走 `inventoryOf()`；`unregisterForPlayer` 清 `registered` | `itemdrop.cpp:220,676`；`McItem.java:1044-1045`；`InventoryBridge.java:91-105`；`acceptor.cpp:3288` |
| **2** | `PlayerMoveEvent` 取消不生效（已接线、语义错）；`PlayerQuitEvent` 在离线/池槽回收后才派发 | 插件施法/禁足逻辑**静默失效**（比没接更危险）；quit 监听读到已回收坐标 | `pump()` 检查 `isCancelled()` → 回写 `from` 并下发 Teleport 纠偏；quit 的"置离线/回收槽"延后到派发之后（或离线后 `getLocation()` 读快照） | `PlayerEventDispatcher.java`（pump 段）；`PlayerRegistry.java:190-196,216-232` |
| **3** | 放块不校验 replaceable（可覆盖固体方块） | 世界完整性/反作弊；vanilla 语义直接冲突 | 补 `replaceable` 属性位（RegAttrs）+ `play_validate_block_target` 校验；`McBlock.isReplaceable()` 同源 | `play_state.cpp:1670`；`McBlock.java:486` |
| **4** | 网络线程 / JNI 热入口无异常护栏（`catch=0`） | C++ 异常 → `std::terminate`（整进程、无清理）；越过 JNI 边界属 UB，且违反仓库自述铁律 | `serve_client` 线程入口加 `try/catch`（照 `threadpool.guarded_call`）；`jvm_host.cpp`/`shadowdispatch.cpp` 的每个 JNIEXPORT 加 `catch(...)` 返回错误码/抛 Java 异常 | `acceptor.cpp:5901`、`play_state.cpp`、`jvm_host.cpp:1435`、`shadowdispatch.cpp` 均 0 catch |
| **5** | 世界边界只一次性广播，`sendInitialTo` 未接线 | 第 2+ 个玩家看不到真实边界（壁障位置错） | C++ 进 PLAY 时 upcall `sendInitialTo(entity_id)` | `McWorldBorder.java:196-206,230`；`Bootstrap.java:961` |
| **6** | `BlockBreakEvent.player` 恒 null（破块事件无身份） | 插件破块逻辑 NPE/不可用；与放块事件不对称 | ABI append-only 补 `entity_id`（新 type 或 reserved 高位），Java 侧 `PlayerRegistry.get()` 还原 Player | `Bootstrap.java:1415,1448`；`abi.h:96-97` |
| **7** | 非默认权限组对玩家不可达（自测 52/54 红） | `permissions.yml` 组/继承/负权限对玩家无效；门禁自测失败 | 实现"玩家→组"解析（ops 等级/插件分配），注入 `recalculatePermissions()` | `PermissibleBase.java:238-300`；`PermissionSelfTest.java:434,481-487` |
| **8** | BossBar 玩家集合断线不清理 | 小泄漏 + 定向空发 + entity_id 复用风险 | `onLeave` 遍历 `BossRegistry` 解绑（或 quit 事件后统一清理） | `McBossBar.java:57,329-345`；`PlayerRegistry.java:200-232` |
| **9** | 拾取判据形状偏差（球形 1.5 vs vanilla AABB inflate）+ 创造模式无 entity 兼容路径 | 玩法偏差（高 2 格物品拾不到）/ 串台窗口 | 按 vanilla AABB 判据实现（水平 ±1.3、垂直 [−0.5,+2.3]）；删除 `setCreativeItem(current)` 兼容路径 | `acceptor.cpp:3072,5057-5067`；`itemdrop.cpp:643-680` |
| **10** | 数字/文档口径纠正（本轮回归依据） | 后续轮次会基于错误数字做决策 | ① `getDrops` 7.66 → 10.41（并标注 7.66 是 `block_get`）；② combat 5.4 标注为 fresh_target 子项、总价 14.36；③ `hasPermission` 33.34→实测 37–50、删掉 `31条缺口跟踪表.md:129` 的 0.5–0.9；④ 把「31/31 全清」与 `Paper比对缺口报告` 的 60 维度/320 事件缺口语义并列 | §7 |

---

## 9. 审计方法、复现与"未复测"声明

### 9.1 方法与工具

| 项 | 做法 | 产物 |
| --- | --- | --- |
| 描述符逐条比对 | `javap -s -p` 导出 Java 真值 → 与 C++ 表逐条 diff（89 条） | `build/tmp/audit-logic/verify_descriptors.py` → `checked=89 ok=89 mismatch=0 class_missing=0` |
| 零调用者扫描 | 全 `java/rt/src` 方法声明 + 词法引用计数 + native 引用计数，剔除 Selftest/Probe/Demo | `build/tmp/audit-logic/zero_callers2.py` → `build/tmp/audit-logic/zero_callers.txt`（949 条候选，人工筛掉 Bukkit 接口面后落 §1.9） |
| 空 catch 扫描 | 正则统计 `catch(...){ }` 与"仅注释"两类（Java+C++） | `build/tmp/audit-logic/empty_catch.py` → Java 0/34、C++ 0/4 |
| isInside 权威对拍 | 复用 `build/tmp/world-border/IsInsideParity.java`，**classpath = 手写运行时 + 真实 paper 1.21.11 jar**，输出路径改到 audit 目录 | `build/tmp/audit-logic/rerun_inside_parity.py` → `isInside parity checks=100013 mismatches=0` |
| 微基准复测 | Release host：`MCCHAJIAN_MSGP_BENCH=1`（消息/发包/JNI）、`MCCHAJIAN_COMBAT_BENCH=2000000`、`MCCHAJIAN_PLAYER_BENCH=1`、`MCCHAJIAN_BLOCKBEHAVIOR_SELFTEST=1`；采样 `psutil.cpu_percent` | `build/tmp/audit-logic/msgbench_remeasure.log`、`selftests_rel.log` |
| 区块编码复测 | `build/tmp/perf-r14/probe_r4/chunk_payload_probe.exe <_testserver/world/region>`（只读 region） | `build/tmp/audit-logic/chunk_probe.out` |
| 权限自测 | `java -cp "java/rt/build/classes;$(tools/codegen/deps-cp.txt)" com.mcchajian.rt.permission.PermissionSelfTest` | `build/tmp/audit-logic/perm_selftest2.out`（52/54 FAIL） |
| 默认门禁基线 | `build/native/msvc-x64-rel/mcchajian_host.exe`（40 tick，默认参数） | `build/tmp/audit-logic/host_rel.out`（44 行、`G1-OK`） |
| 二次复核（应对并发改动） | 00:25–00:30 重新 `grep` 全部关键行号/常量/`catch` 计数，确认 §1、§5 的 C++ 侧结论未漂移（`kItemDropPickupRange=1.5`、`kPlayMaxInteractionDistance=6.0`、`kPlayMaxMoveDistancePerPacket=100`、`NewGlobalRef=12/DeleteGlobalRef=3` 均不变） | 本节结论表 |

### 9.2 未复测项与原因（不编造）

| 项 | 原因 |
| --- | --- |
| `getState()` 5.74 ns | 仓内无该方法的微基准入口（`McBlockState`/`RegAttrs` 无 bench 分支）；用 `[hold] getType`（5.07 ns）只能做**同族参考**，不冒充复测 |
| 高熵写回 19.0 ms/区块 | 复现命令 `--store-fill --region-write` 会**写 region 文件**，超出"严格只读"约束 |
| `sendMessage` 权威口径 | 与 `性能基线-Release.md` 的 25.41/34.64 属不同 harness（MessageSelfTest vs MessageProbe bench），**不同窗口不可比**；本轮只给了同 harness 的 min 16.83 ns 作为方向性对照 |
| 双真实客户端多连接 e2e（如"私聊只到目标/BossBar 只到 Alice"） | 需起真实协议客户端 ×2 + 端口占用，且会写 `_testserver` 日志；本轮以**静态接线证据**替代（§1.1/1.3/1.6），并明确这是静态结论 |

### 9.3 副作用声明

- 运行项目自带 `PermissionSelfTest` 会在 `tmp/perm-selftest/` 下创建其自测夹具（该行为由**产品自测代码**决定，非本审计写入）；本轮未手工删改任何产品文件。所有审计脚本/日志均落在 `build/tmp/audit-logic/`。

---

## 10. 附：本轮"声称已验证、实际没接"的清单（摘要用）

| 声称 | 出处 | 实际 |
| --- | --- | --- |
| 「31/31 缺口全清」 | `docs/31条缺口跟踪表.md` | 31 条**跟踪表口径**全清，但 `Paper比对缺口报告` 的 60 个无实现维度 / ~320 种永不触发事件不在该表内；进/退服事件（P0-3）在审计中段才被并发修复，**修复后仍有 move 取消失效 / quit 时点错**（§1.11-1.12） |
| 「L-P2-04 已接线：背包按 entity 路由」 | 同上 :72 | 放块/破块/同步/创造槽/聊天/BossBar 已按 entity 路由；**掉落物拾取仍走 `current()`**（§1.1）、世界边界只广播一次（§1.3）、BossBar 断线不清理（§1.6） |
| 「L-P1-10 网络已接线（拾取 + 合并）」 | 同上 :63 | 合并/超时/spawn 真接线；**拾取只对"最近登记玩家"生效**（多玩家=错人） |
| 「L-P1-07 真实客户端可见壁障并随 setCenter 移动」 | 同上 :53 | 单客户端成立；**第 2+ 个玩家收不到初始边界**（§1.3） |
| 「`hasPermission` 33.34 ns（0.5–0.9 已纠正）」 | 审计口径 vs 跟踪表 :129 | 实测 37–50 ns，group-hit **超阈值**且自测 FAIL；跟踪表**仍写着 0.5–0.9** |
| 「L-P1-05 消息/标题/Tab 全部真实现」 | 同上 :57 | `McPlayer` 路径成立；`MessageBridge.sendSubtitle/sendTitlesAnimation/sendTabList` 三个入口**零调用者**（§1.9） |

---

*报告结束。所有结论均附 `文件:行号` 或可复现命令；未能复测项已逐条注明原因，未以"自洽验证"替代权威参照（isInside 用真实 vanilla jar、区块编码用同源 probe、战斗/消息用 Release 二进制现场跑）。*
