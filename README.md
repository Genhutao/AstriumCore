# AstriumCore

> **C++ 世界与网络内核，嵌入式 JVM 插件宿主**

AstriumCore 以 Minecraft 1.21.11（协议 774）为默认版本。C++ 处理区块、物理、网络与实时模拟，Java 运行命令、插件及兼容逻辑。两者通过共享内存与原生接口交换数据。

### 服务器开发入口

[当前可玩性和验收范围](docs/audits/2027-01-02-play-status.md) · [开发交接](docs/HANDOVER.md) · [版本覆盖](tools/minecraft-versions/README.md)

协议 774 已用无管理员权限的角色从空背包开始，分段跑通采集、合成、开门、下界狩猎、寻找要塞、击龙、取回首杀经验和回家。续档还验证了用火把收取龙蛋及开箱核对物品。[生存路线](docs/audits/2027-01-01-survival-route.md)记录了固定种子、重试、存档与复现方法。当前仍有玩法、客户端画面、插件接口和跨版本内容需要验证。

- [动物繁殖](docs/audits/2027-01-01-animal-life.md) · [自然刷怪](docs/audits/2027-01-01-mob-spawn.md) · [酿造与投掷药水](docs/audits/2027-01-01-potions.md) · [末影之眼](docs/audits/2027-01-01-ender-eyes.md) · [末影龙](docs/audits/2027-01-01-dragon.md)
- [区块与登录压测](docs/audits/2026-12-30-play-performance.md) · [存档与世界生成](docs/audits/2026-12-29-world-storage.md) · [容器自动化与计时](docs/audits/2027-01-01-cooking.md)
- [可写世界直连、只读预览与代理转接](tools/minecraft-versions/README.md)各自有独立的测试范围和验证结果。

### 插件开发工具链

以下保留原有工具链说明，目录示例使用原开发机器上的路径。

## 目录结构

```
J:\MC-chajian\
├─ _env\                     工具链（自包含，可随目录迁移）
│  ├─ apache-maven-3.10.2\   Maven
│  ├─ gradle-8.14.3\         Gradle 8（默认，插件生态兼容性最好）
│  ├─ gradle-9.9.3\          Gradle 9（需配 shadow 9.x）
│  ├─ PortableGit\           Git 便携版
│  └─ downloads\             安装包备份
├─ _templates\               工程模板
│  ├─ common\                公共源码（主类 / plugin.yml / config.yml / README）
│  ├─ maven\                 pom.xml 模板
│  └─ gradle\                build.gradle + settings.gradle 模板
├─ scripts\                  自动化脚本
│  ├─ env.ps1                激活环境（JAVA_HOME / PATH）
│  ├─ new-plugin.ps1         脚手架：生成新插件工程
│  ├─ build-all.ps1          批量构建所有插件
│  ├─ run-server.ps1         本地测试服（自动下载 Paper）
│  └─ check-env.ps1          环境自检
├─ plugins\                  各插件工程（脚手架生成）
├─ dist\                     批量构建产物汇总
└─ _testserver\              测试服目录（首次运行 run-server.ps1 时生成）
```

> `plugins\DemoPlugin`（Maven）与 `plugins\DemoGradle`（Gradle）是两份可构建的示例工程，用来验证工具链，正式生产前可直接删除。`native\` 为 C++ 宿主工程，`build\native\` 是其构建产物（已在 `.gitignore` 中）。

## 工具链版本

| 组件 | 版本 | 位置 |
| --- | --- | --- |
| JDK 21 | 21.0.3 | `F:\JDK21\jdk-21.0.3+9`（Paper 1.21.x 目标） |
| JDK 17 | 17.0.19 | `F:\JDK17`（Paper 1.20.x 目标） |
| Maven | 3.10.2 | `_env\apache-maven-3.10.2` |
| Gradle | 8.14.3 / 9.9.3 | `_env\gradle-8.14.3` / `_env\gradle-9.9.3` |
| Git | 2.56.1（便携版） | `_env\PortableGit` |

## C++ 工具链（native 侧）

| 组件 | 版本 | 位置 |
| --- | --- | --- |
| MSVC（Build Tools） | 14.44.35207 | `F:\AI-All\OLY\.tools\vsbt` |
| Windows SDK | 10.0.26100.0 | `C:\Program Files (x86)\Windows Kits\10` |
| CMake | 3.31.6（VS 自带） | `...\Common7\IDE\CommonExtensions\Microsoft\CMake\CMake\bin` |
| Ninja | 1.12.1（VS 自带） | `...\Common7\IDE\CommonExtensions\Microsoft\CMake\Ninja` |
| JDK 21（JNI） | 21.0.3 | `F:\JDK21\jdk-21.0.3+9`（`include\jni.h`、`lib\jvm.lib`） |
| vcpkg | 2026-05-27 | `F:\vcpkg` |

```powershell
. .\scripts\env-cpp.ps1                 # 激活 MSVC / CMake / Ninja / JNI 环境（仅当前会话）
.\scripts\check-cpp-env.ps1 -Full       # 自检 + 编译冒烟
.\scripts\build-native.ps1 -RunTests    # 构建 native\（Preset: msvc-x64-debug / msvc-x64-rel）
```

产物：`build\native\<preset>\mcchajian_host.exe`、`mcchajian_bridge_probe.dll`。

工程骨架在 `native\`：`CMakeLists.txt` + `CMakePresets.json` + `src\host`（tick 循环骨架）+ `src\bridge`（JNI 探测库）。**本仓库不修改系统级环境**，`env-cpp.ps1` 只在当前会话注入变量。

## 进度：P0–P8 全部通过（世界已统一）；P9a 功能完成、**合规待清理**

> **铁律**：每轮必须有独立审计智能体，审「语言归属 + 算法最优性」。
> **第 10/11 轮审计：`PASS (A=0 B=2 C=21 algoA=0)`** —— A 级违规从 4 降到 **0**，algoA 同样归零，**连续 2 轮通过**。
> 首轮审计：`FAIL (A=4 B=4 C=19 algoA=4)`；第 2 轮：`FAIL (A=4 B=4 C=19 algoA=2)` —— algoA 已 4→2。
> 第 2 轮修掉：世界装载 **4.3–4.7×**（0.39s → 0.08s）、镜像摊平 **~276×**（6.8ms → 0.058ms），均逐字节等价。
> 第 3 轮：`FAIL (A=4 B=4 C=19 algoA=1)` —— 事件派发 **4.3–7.7×、0 分配/事件**（语义 A/B 双跑 diff=0）；algoA 已 4→2→1。
> 第 4 轮：`FAIL (A=3 B=3 C=20 algoA=2)` —— Java 注册表 **1810→220 行**（改生成器，不改产物）。
> 第 5 轮：`FAIL (A=3 B=4 C=21 algoA=1)` —— default state 修正（626/1166 方块）+ `findBlock` **5,461→7.8 ns、0 分配**。
> 第 6 轮：`FAIL (A=2 B=3 C=22 algoA=1)` —— `stateOfMaterial` **20.79→1.05 ns、48→0 B**；A 仅剩镜像副本与战斗计算。
> 第 7 轮：`FAIL (A=2 B=3 C=22 algoA=1)` —— 审计实测**否决"缓存更快"**（直读 0.609 ns < 缓存 0.718–0.959）；删遗留探针（−118 KiB / 启动 −82 ms）。
> 第 8 轮：`FAIL (A=2 B=2 C=21 algoA=2)` —— **A-3 结案**：3.0 MiB 镜像副本 → **3 KiB 段指针表**（零拷贝，4096 区块上限 768 MiB → 768 KiB）；审计抓出写路径 ×670 回退并已修为 O(1)。
> 第 9 轮：`FAIL (A=1 B=3 C=21 algoA=2)` —— **A-4 结案**：血量/死亡计算搬入 C++ 实体池（64×48B，`getHealth` 0 JNI 直读 1.3–2.6 ns）；A-7（取消回滚绕过 C++）本轮已修。
> **第 10 轮：`PASS (A=0 B=2 C=21 algoA=0)`** —— A-7/B-6/池生命周期/O(1) 刷新全部整改并经独立实测；**首次通过**。
> **第 11 轮：持久化打通** —— 写回 `.mca` 往返**逐位相等**（`hash 0x1194D730C7995FD2` / `strhash 0x993B81BCC9028257`）；NBT 外科手术保留全部未知 tag；新增 p11 门禁（24 道）。
> **第 12 轮：规模化 + 装载 3.2×** —— 审计抓出"99.3% 的 section 是纯空气却仍展开 4096 格"，加 air-only 快速通道后 225 区块装载 **1.08s → 0.32s**（哈希逐位不变）；补 R13 写回数据完整性护栏（未解析方块时**拒绝写回**）。
> **第 13 轮：两处"免费优化"** —— region 文件缓存（读量 **201 MiB → 0.94 MiB，225×**）+ 写回全空气段短路（净段 **3.8s → 0.36s，~10×**）；`[store]` 追加 `chunks_with_data` 消除"225 区块"的读数据误导。
> **第 17/18 轮：多核 M1 + 共享内存布局清单** —— 线程池并行区块装载（Release 225 区块 **1→8 线程 31.6→16.8 ms**）、并行写回；统一 `MCLAYOUT` 布局清单取代 5 个分散环境变量，自动尺寸推导 + 预算超限拒绝启动 + `[shm]` 遥测。**否决了用 IAT 钩子绕开 MSVC debug CRT 锁的做法**。
> **第 16 轮：写路径零 JNI** —— 按用户纠正后的判据「让边界根本不存在」，Java 直写 C++ 段内存 + 通知环（`MCCMDRG1`，16384），写路径 **90 ns → ~10 ns（9×）**、稳态 0 JNI；审计拦下一次**末 tick 静默丢事件**的正确性回退，已修（同 tick drain）。数据路径 JNI 归零。
> **第 14 轮：密实世界验证** —— `--store-fill` 填满 1,572,864 格（384/384 段），**密实往返逐位相等**（`0x22DAF457FA32B2F5`）；同时暴露真实问题：**高熵 palette 使密实写回 741 ms/区块（稀疏 40 ms）**，真实世界存档需先优化此项。

C++ 宿主 + 嵌入 JVM + 共享内存桥的最小闭环已打通，验收 9/9：

```powershell
powershell -File scripts/verify-g1.ps1     # 9/9 PASS（build java → build native → 跑 40 tick）
```

目录：`java/`（转接口 + 演示插件）、`tools/verify/`（G1 规格）。
详见 `docs/P0-交付记录.md`、契约 `docs/contracts/bridge-abi-v1.md`（**已冻结**）。

P1/P1.5 代码生成器：从 `paper-api.jar` 生成 **1771 个顶层类型壳**（867 接口 / 786 类 / 84 枚举 / 25 record / 9 注解，35,653 行），javac 0 error、可重复、签名抽样 50/50。

```powershell
powershell -File scripts/gen-api.ps1      # 扫描 + 生成 + 全量编译
powershell -File scripts/verify-g2.ps1    # G2 四类断言
powershell -File scripts/ci-local.ps1 -Tier fast   # 快速档（约 16s）
powershell -File scripts/ci-local.ps1             # 全量二十三步（约 3m50s）
```

详见 `docs/P1-交付记录.md`、`docs/P1.5-交付记录.md`。

P2 世界骨架：世界块 64³ 方块，**A 类读 3–4 ns/op、零 JNI**，B 类写走覆盖层并在 tick 边界提交。

```powershell
powershell -File scripts/verify-g3a.ps1     # G3a 8/8
powershell -File scripts/ci-local.ps1       # 全链路 7 步（约 51s）
```

详见 `docs/P2-交付记录.md`、契约 `docs/contracts/world-layout-v1.md`。

P3a 方块注册表 + Anvil 只读：1,166 方块 / 29,671 状态；真实存档解码 144 区块、14.16 M 方块、调色板全部命中。

```powershell
powershell -File scripts/gen-registry.ps1 -Verify
powershell -File scripts/verify-p3a.ps1     # 7/7
```

详见 `docs/P3a-交付记录.md`、契约 `docs/contracts/registry-v1.md`、`docs/contracts/anvil-read-v1.md`。

P3b 区块池 + 属性 stateId：属性全覆盖 29,671（0 空洞/0 重复），真实存档装载 16 区块 / 262,144 方块，世界哈希稳定。

```powershell
powershell -File scripts/verify-p3b.ps1     # 8/8
```

详见 `docs/P3b-交付记录.md`。

P3c 差分：C++ 与 Bukkit 插件对同一世界（262,144 方块）算出的规范化字符串哈希 **完全相等** `0x993B81BCC9028257` —— 外部实现证明成立。

```powershell
powershell -File scripts/verify-p3c.ps1     # 7/7（含差分核心）
```

详见 `docs/P3c-交付记录.md`、契约 `docs/contracts/blockstring-v1.md`。

P4a 动态区块池 + 附加数据：稀疏 u16 段（空段不分配），与 64³ 世界 **262,144 格 0 差异**，查询 8.5–9.1 ns/op；生物群系/高度图/光照可读。

```powershell
powershell -File scripts/verify-p4a.ps1     # 9/9
```

详见 `docs/P4a-交付记录.md`、契约 `docs/contracts/chunk-store-v1.md`、`docs/contracts/world-attrs-v1.md`。

P4b 事件桥：每 tick 事件带世界哈希、方块写产生 EV_BLOCK（40 tick / 4 写 / 44 消费 / 0 丢包）；方块实体解析就绪。

```powershell
.uild
ative\msvc-x64-debug\mcchajian_host.exe 40 --fast
powershell -File scripts/verify-p4b.ps1     # 7/7
```

详见 `docs/P4b-交付记录.md`、契约 `docs/contracts/events-v1.md`、`docs/contracts/blockentity-v1.md`。

P5a 事件双向闭环：`EV_BLOCK` 带前值 → 监听器取消 → 回写世界 → `rawState` 验证（`[demo] revert ... ok=1`、`cancelled=1`）。

```powershell
powershell -File scripts/verify-p5a.ps1     # 7/7
```

详见 `docs/P5a-交付记录.md`、契约 `docs/contracts/events-v2.md`。

P5b Bukkit 事件映射：插件用 `@EventHandler` + `registerEvents` 注册，4 条方块事件全部映射为 `BlockBreakEvent`，取消生效并改回世界。

```powershell
powershell -File scripts/verify-p5b.ps1     # 8/8
```

详见 `docs/P5b-交付记录.md`、契约 `docs/contracts/bukkit-event-subset-v1.md`。

P6a 真实句柄 + PlayerJoinEvent：`McBlock.getType()` **3.7 ns**（原代理 27 ns）；`listeners=2 dispatched=5`。

```powershell
powershell -File scripts/verify-p6a.ps1     # 7/7
```

详见 `docs/P6a-交付记录.md`、契约 `docs/contracts/bukkit-event-subset-v2.md`。

P6b `BlockPlaceEvent` + 真实 `Location`：放置事件在**写入前**拦截（取消即零写入），`listeners=3 dispatched=6 cancelled=2`。
P7b 结构化计数：`[bukkit.json] {...}`，门禁由事件行**推导**期望值 —— 新增事件类型无需改基线。

```powershell
powershell -File scripts/verify-p6b.ps1 -NoRegress   # 7/7（约 3s）
```

详见 `docs/P6b-交付记录.md`、契约 `docs/contracts/bukkit-event-subset-v3.md`。

P6c 实体层：`McEntity`（真实类，154 抽象方法全实现）+ `EntityDamageEvent`/`EntityDeathEvent`，伤害可取消、致死触发死亡事件。

```powershell
powershell -File scripts/verify-p6c.ps1 -NoRegress   # 7/7（约 3s）
```

详见 `docs/P6c-交付记录.md`、契约 `docs/contracts/entity-damage-v1.md`。

P6d 句柄统一：`McWorld`（419 方法全覆盖）+ `McPlayer extends McEntity`，`Location.getWorld()` 不再为 null。

```powershell
powershell -File scripts/verify-p6d.ps1 -NoRegress   # 7/7（约 3s）
```

详见 `docs/P6d-交付记录.md`、契约 `docs/contracts/handle-unify-v1.md`。

P7c store 视图：插件第一次看见**真实存档**——3.0 MiB 镜像、0 JNI、4–6 ns 读一个方块，并与 64³ 视图 262,144 格 **diffs=0** 交叉校验。

```powershell
.uild
ative\msvc-x64-debug\mcchajian_host.exe --store-attach "fixtures\world-20261209
egion" --store-area 4 5 --fast
powershell -File scripts/verify-p7c.ps1 -SkipBuild   # 8/8（约 15s）
```

详见 `docs/P7c-交付记录.md`、契约 `docs/contracts/store-view-v1.md`。

P8a store 镜像写入：`(5,-59,5)` 由空气写为 DIRT（`prev=0 → state=10`），同 tick 读回；**`prev != state` 是硬判据**（防空心断言）。

```powershell
powershell -File scripts/verify-p8a.ps1 -SkipBuild   # 8/8（约 20s）
```

详见 `docs/P8a-交付记录.md`、契约 `docs/contracts/store-write-v1.md`。

P8b-1 C++ store 写入：`(5,-59,5)=10` 写入前后 storehash 变化、越界 `ok=0` 不变、写回空气幂等回基线。

```powershell
powershell -File scripts/verify-p8b.ps1 -SkipBuild   # 6/6（约 23s）
```

详见 `docs/P8b-1-交付记录.md`、`docs/P8b-基线迁移清单.md`、契约 `docs/contracts/store-set-v1.md`。

P8b-2 store 覆盖层 + `EV_BLOCK2`：真实坐标打包 `x|z<<6|(y+64)<<12`（实测 65 / 20,805 / 524,287），事件带前值（85/0/0）；32B 记录布局不变。

```powershell
powershell -File scripts/verify-p8b2.ps1 -SkipBuild -NoRegress   # 7/7（约 4s）
```

详见 `docs/P8b-2-交付记录.md`、契约 `docs/contracts/store-event-v1.md`。

P8b-3 双解码：`EV_BLOCK2` 在 Java 侧解码为**真实坐标**（`(1,-64,1)`、`(5,-59,5)`、`(63,63,63)`），旧 `type=2` 路径逐字不动。

```powershell
powershell -File scripts/verify-p8b3.ps1 -SkipBuild -NoRegress   # 7/7（约 5s）
```

详见 `docs/P8b-3-交付记录.md`、契约 `docs/contracts/event-dual-decode-v1.md`。

P8b-4a `storeSet` 下调用：插件写**经 C++**（写 1 次 JNI，读仍 0 JNI），attach 模式事件由真实写入驱动（`bl2` 3→6）；非挂载逐字不变。

详见 `docs/P8b-4a-交付记录.md`、契约 `docs/contracts/store-set-jni-v1.md`。

P8b-5 64³ 职责退役：attach 模式世界 = store（真实存档），64³ 降级为"非挂载自检世界"——**零基线迁移**。

详见 `docs/P8b-5-交付记录.md`、契约 `docs/contracts/retire-64cube-v1.md`。

P9a 注册表反解：`state → (名字, 属性)` 全量**29,671 往返自洽**（写回 `.mca` 的前置）。

```powershell
.uild
ative\msvc-x64-debug\mcchajian_host.exe --reg-reverse
```

详见 `docs/P9a-交付记录.md`、`docs/audits/2026-12-09-cpp-priority.md`。

## 快速开始

```powershell
# 0. 环境自检（确认工具链与仓库都通）
.\scripts\check-env.ps1

# 1. 激活环境（新开终端才需要；脚本会自动加载）
. .\scripts\env.ps1

# 2. 新建一个插件工程
.\scripts\new-plugin.ps1 -Name AutoTree -Package com.yourname.autotree

# 3. 构建单个插件
cd .\plugins\AutoTree
mvn -Ppaper121 clean package

# 4. 批量构建全部插件
cd J:\MC-chajian
.\scripts\build-all.ps1 -Clean

# 5. 起一个本地测试服验证插件
.\scripts\run-server.ps1
```

## 多版本目标

同一个工程通过参数切换目标平台，无需改动代码（参数名刻意不含小数点，见文末说明）：

| 目标 | Maven | Gradle | Java |
| --- | --- | --- | --- |
| Paper 1.21.x | `mvn -Ppaper121 package` | `gradle build` | 21 |
| Paper 1.20.x | `mvn -Ppaper120 package` | `gradle build -Ptarget=paper120` | 17 |
| Folia 1.21.x | `mvn -Pfolia121 package` | `gradle build -Ptarget=folia121` | 21 |
| Spigot 1.20.x | `mvn -Pspigot120 package` | `gradle build -Ptarget=spigot120` | 17 |

批量构建时指定目标：`.\scripts\build-all.ps1 -Profile folia121`

## 对系统所做的改动

| 改动 | 内容 | 作用域 |
| --- | --- | --- |
| PATH | 追加 Maven `bin`、Gradle 8 `bin`、Git `cmd` | 当前用户 |
| 执行策略 | `CurrentUser` 设为 `RemoteSigned` | 当前用户 |
| `~/.m2/settings.xml` | 阿里云镜像（仅 central）+ PaperMC / Spigot / CodeMC / JitPack 仓库 | 当前用户 |
| `~/.gradle/init.gradle` | 同上，供 Gradle 构建使用 | 当前用户 |
| `~/.gradle/gradle.properties` | 登记 JDK 17/21 供 toolchain 解析、构建参数 | 当前用户 |

未改动系统级（Machine）配置，也不需要管理员权限。以上改动均可逆：删掉对应目录与 PATH 条目即可还原。

## 说明

- 服务端 API 依赖统一用 `provided` / `compileOnly`，不会被打进插件 jar。
- Folia 下禁止使用 `BukkitScheduler`，需改用 `GlobalRegionScheduler` / `RegionScheduler` / `AsyncScheduler`；`plugin.yml` 里的 `folia-supported` 由构建参数自动写入。
- 依赖下载速度受 PaperMC 官方仓库影响，首次构建较慢，之后走本地缓存 `C:\Users\PC\.m2\repository`。
- **Gradle 版本与 shadow 插件必须配套**：Gradle 8.x 用 shadow `8.3.6`，Gradle 9.x 用 shadow `9.6.1`。用错版本会报 `AdhocComponentWithVariants` 之类的内部错误。切换 Gradle 版本时记得同步改 `build.gradle` 第一行。

## 已知坑

**PowerShell 5.1 会把含小数点的裸参数在 `.` 处拆开。** 例如手敲：

```powershell
mvn -Ppaper-1.21 package     # 实际收到 -Ppaper-1 和 .21 两个参数 → 报错
```

所以本环境的 profile / 目标参数统一用不含点的写法（`paper121`、`paper120`、`folia121`、`spigot120`）。如果确实要传带点的参数（比如临时改版本号），加引号即可：

```powershell
mvn "-Dmc.version=1.20.6-R0.1-SNAPSHOT" package
```

另外，`.ps1` 脚本文件请保持 **UTF-8 带 BOM** 保存，否则 PowerShell 5.1 会按 GBK 解析中文注释，导致脚本语法错误。

**PATH 上的 `cmake` 可能是坏的 Python shim。** 本机 `G:\python3.12\Scripts\cmake.exe` 会静默退出（exit 1、无任何输出）。`env-cpp.ps1` 已把 VS 自带的 CMake/Ninja **强制前置**，并导出 `MCCHAJIAN_CMAKE` / `MCCHAJIAN_CTEST` / `MCCHAJIAN_NINJA`——脚本里请用这三个变量，不要用裸 `cmake`。

**编辑 `.ps1` 后记得补 BOM。** 多数编辑器/写入工具会丢 BOM，一旦丢失 PowerShell 5.1 立刻解析报错。可执行 `bash scripts/ensure-bom.sh` 批量修复。
