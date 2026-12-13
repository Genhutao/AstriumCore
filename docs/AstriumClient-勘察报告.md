# AstriumClient 阶段 0 勘察报告（可行性验证）

> 结论先行：**能动真实 1.21.11 客户端，ASM 注入已生效并画出 HUD 文字。**
> 本报告只写实测结果；失败也完整贴出（见 §2.3）。

## 0. 判据对照

| # | 判据 | 结果 | 证据 |
| --- | --- | --- | --- |
| 1 | 注入点清单 ≥8 个（named→obf→描述符） | **14 个** | `docs/AstriumClient-注入点清单.md`、`out/inject-table.tsv` |
| 2 | Java agent 能让客户端启动 | **是**，真实 1.21.11 + host 服务端，20s 无崩溃 | `log/evidence_run_success.log`、`log/host.log:104` |
| 3 | 至少 1 个真实注入生效（截图） | **6 个注入生效**，HUD 两行字 | `evidence/hud_inject_frame31.png`、`evidence/hud_inject_frame91.png` |
| 4 | 混淆映射解析成功 | **是**（premain 打印 + javap 复核 + 运行期反射命中） | §3、`out/astrium-refs.txt` |
| 5 | 明确否决清单 | 是 | §5 |
| 6 | 不静默跳过 | 是（第 1 次真机崩溃已完整记录并修复） | §2.3、`log/evidence_crash_signer_mismatch.txt` |

## 1. 环境与方法

| 项 | 值 |
| --- | --- |
| 机器 | Windows 11 x64 / i5-12400F / Radeon RX 5500 XT 8GB / 1920x1080 |
| JDK | OpenJDK 21.0.3 (Microsoft)，`F:\JDK21\jdk-21.0.3+9` |
| 客户端 | 真实 Mojang `1.21.11.jar`（31,152,600 字节，**签名 jar 原样未改**） |
| 反编译源码 | `build/tmp/decompiled-client/`，6622 个 .java |
| 映射 | `build/tmp/mcclient/client.txt`，11,779,287 字节 |
| ASM | `_env/apache-maven-3.10.2/lib/asm-9.11.1.jar`（打进 fat agent jar） |
| 服务端 | 项目自带 `build/native/msvc-x64-debug/mcchajian_host.exe`（真机 play，非离线） |

注入链路：`-javaagent:astrium-agent.jar`（premain）→ 读 `inject-map.txt`（named→obf 先解析好）
→ `ClassFileTransformer` 按 **obf 类名 + obf 方法名 + obf 描述符** 匹配 → `visitCode()` 插入
`INVOKESTATIC astrium/hook/AstriumHooks.xxx(Ljava/lang/Object;)V`（实例方法先 `ALOAD 0/1`）。
hook 放在**具名包** `astrium.hook`，对 MC 类用 obf 名反射调用（原因见 §2.3/§4）。

## 2. 可行性验证结果

### 2.1 agent 能让客户端启动（真机）

启动命令（全文 `log/client_cmd.txt`）：

```
F:\JDK21\jdk-21.0.3+9\bin\java.exe -Xmx2G -Xms1G
  -Djava.library.path=.../install/natives -Dorg.lwjgl.librarypath=.../install/natives
  -Dfile.encoding=UTF-8
  -javaagent:.../out/astrium-agent.jar=dump=.../out/transformed
  -cp <1.21.11.jar + 107 个 libraries>
  net.minecraft.client.main.Main --username AstriumProbe --version 1.21.11
  --gameDir .../gamedir --assetsDir .../install/assets --assetIndex 29
  --uuid <offline-uuid> --accessToken 0 --userType legacy --userProperties {}
  --width 1280 --height 720 --quickPlayMultiplayer 127.0.0.1:25577
```

关键日志（`log/evidence_run_success.log`）：

| 行 | 内容 |
| --- | --- |
| 8 | `[AstriumAgent] map loaded: 5 classes, 6 injections` |
| 9 | `[AstriumAgent] transformer registered` |
| 29 | `[AstriumAgent] refs validate = true` |
| 31-41 | `transforming class gfh/gsb/gfj` + `dumped transformed class ...` |
| 110 | `HIT#3 ClientPacketListener#handleLogin ... packet=aew`（真加入服务器） |
| 112 | `HIT#1 Gui#render injected into giq.a(Lgir;Lgez;)V, frame=1` |
| 116/117 | `in-game screenshot #1 requested, guiFrame=31` / `#2 ..., guiFrame=91` |

服务端侧证据（`log/host.log`）：`login success name="AstriumProbe"`（:104）、
`[demo] join player=AstriumProbe`（:116）、`player visible ... Add Entity(0x1)`（:151）、
`conn=2 play stats ... move packets=12 accepted=12`（末行）。
→ 不是"启动到主菜单"，是**真的进了世界**（因此 `Gui#render` 被调用）。

客户端全程无崩溃：`gamedir/crash-reports/` 无本次新增文件；测试结束由脚本主动 terminate（§2.1 的 20s 时长是脚本拿到 2 张截图后的正常收尾）。

### 2.2 注入生效（截图）

两张图都是 hook **从游戏内**用 `Screenshot.grab(File,RenderTarget,Consumer)` 抓的主渲染目标
（1280x720），不是桌面截图，画面即客户端实际帧：

- `evidence/hud_inject_frame31.png`：左上角洋红 **`Astrium Client | HUD inject OK`**，青色第二行
  **`Gui.render hooked (giq.a)  frame=31`**
- `evidence/hud_inject_frame91.png`：同上，第二行变成 `frame=91`（fps 计数在动，证明是逐帧注入）

对应注入点：`net.minecraft.client.gui.Gui#render` → `giq.a(Lgir;Lgez;)V` → 插入
`AstriumHooks.onGuiRender`，内部用 `GuiGraphics#drawString`（`gir.b(Lgio;Ljava/lang/String;III)V`）画字。

### 2.3 第一次真机：默认包 hook 崩溃（不静默跳过）

第 1 版把 hook 写成**默认包**（为了能用真实 obf 类型直接调用、编译期校验描述符）。客户端启动后崩溃：

```
java.lang.SecurityException: class "AstriumHook"'s signer information does not match signer
information of other classes in the same package
  at java.base/java.lang.ClassLoader.checkCerts(ClassLoader.java:1173)
  at java.base/java.lang.ClassLoader.preDefineClass(ClassLoader.java:917)
  ...
  at gfj.d(SourceFile)
  at gfj.j(SourceFile:966)
  at net.minecraft.client.main.Main.main(SourceFile:250)
```

- 完整崩溃报告：`log/evidence_crash_signer_mismatch.txt`
- 原因：客户端 jar 是**签名 jar**，其类都在默认包；同一 runtime package（默认包）里塞一个未签名类，
  签名一致性校验直接抛 `SecurityException`。**这不是注入点/描述符错误**，是类加载约束。
- 修复（已真机验证）：hook 移到具名包 `astrium.hook`，对 MC 类的访问改成
  "named→obf 反射解析"（`astrium-refs.txt`：13 条类/字段/方法映射）。jar 保持签名原样。
  → 这也是 Fabric/ModLauncher 一类方案的真实约束：**hook 类不能进 MC 的包空间**。

### 2.4 第二个坑：HUD 文字"注入了但不显示"（alpha=0 被静默丢弃）

修复崩溃后 hook 已命中（`HIT#1` 每帧执行、无异常），但第一张截图**没有任何文字**。
原因是颜色只写了 24 位 `0xFF55FF` → `GuiGraphics` 内部 `bel.b(color) = color >>> 24` 得 alpha=0，
整个绘制被跳过（不报错）。改成 ARGB `0xFFFF55FF` / `0xFF55FFFF` 后文字正常出现（§2.2 的图）。
→ 阶段 1 的 HUD 绘制规范：**颜色必须带 0xFF alpha**。

## 3. 混淆映射解析验证（named → obf → 描述符）

1. **静态解析**：`tools/gen_table.py` 从 `client.txt` 解析每条注入点，
   生成 `giq#a(Lgir;Lgez;)V` 这类"运行期真实"三元组；14/14 条被 `javap -p -s` 复核存在（`out/inject-table.tsv` 全 OK）。
2. **agent 运行期解析**：premain 打印（`log/evidence_run_success.log:2-8`）：

```
[AstriumAgent] map: net.minecraft.client.gui.Gui#render(GuiGraphics,DeltaTracker)  ==>  giq#a(Lgir;Lgez;)V ...
[AstriumAgent] map: net.minecraft.client.Minecraft#runTick(boolean)               ==>  gfj#d(Z)V ...
[AstriumAgent] map: net.minecraft.client.Minecraft#tick()                         ==>  gfj#x()V ...
[AstriumAgent] map: ClientPacketListener#handleLogin(ClientboundLoginPacket)      ==>  hig#a(Laew;)V ...
[AstriumAgent] map: Screen#init()                                                 ==>  gsb#bg_()V ...
[AstriumAgent] map: KeyMapping#isDown()                                           ==>  gfh#f()Z ...
[AstriumAgent] map loaded: 5 classes, 6 injections
```

3. **字节码层证据**：`evidence/transformed-giq.javap.txt:273`

```
1: invokestatic  #1820   // Method astrium/hook/AstriumHooks.onGuiRender:(Ljava/lang/Object;)V
```

（在原 `giq.a(Lgir;Lgez;)V` 的偏移 1 处；`javap` 直接读 agent dump 出来的变换后 class。）

4. **反射调用证据**：`out/astrium-refs.txt` 13 条（`Minecraft#getInstance → gfj.V()Lgfj;`、
   `Minecraft#font → gfj.g`、`GuiGraphics#drawString → gir.b(Lgio;Ljava/lang/String;III)V`、
   `Screenshot#grab → gfs.a(Ljava/io/File;Lfxt;Ljava/util/function/Consumer;)V` 等）；
   真机画字/截图成功即证明运行期解析命中。

## 4. 风险清单

| 级别 | 风险 | 实测依据 / 缓解 |
| --- | --- | --- |
| 高 | **混淆名逐版本全变**（1.21.11 的 `giq` 在下一版是别的名） | 硬编码 obf 必崩；缓解：每版本从官方 `client.txt` 重新生成 `inject-map/refs`，premain 做 `validate`，不匹配就 fail-loud |
| 高 | **描述符不匹配 = 静默不注入**（客户端不崩，但没有效果，最容易误判"成功"） | transformer 已打印 `WARNING: no match`；阶段 1 必须把"注入数为 0"升级成启动失败 |
| 高 | **签名 jar 约束**：未签名类不能进默认包 | §2.3 实测崩溃；解决=具名包 hook 或 de-sign jar（后者改客户端完整性，不建议） |
| 中 | hook 内部抛异常会带崩每帧渲染 | 所有 hook 全 `try/catch Throwable`（已实现，实测 error 也不会传播） |
| 中 | 颜色 alpha=0 静默丢弃 | §2.4 实测；所有 `drawString` 用 `0xFFxxxxxx` |
| 中 | `Gui#render` 只在 in-world 调用（`GameRenderer` 条件 `level != null`） | 标题界面无 HUD 注入；需要菜单层就注入 `Screen#render`（签名已验证） |
| 中 | 反射开销在热路径（`KeyMapping.isDown` 每帧多次） | 阶段 0 用缓存 `Method` 已够；阶段 1 建议 `MethodHandle` 或 ASM 直调（hook 用字节码直连默认包类是可行的：JVM 只查 public，javac 才禁止） |
| 中 | 与其它 transformer / mod loader 顺序冲突 | 用唯一类名前缀 + 只碰指定 `(name,desc)`；阶段 1 需与 Mixin 共存策略 |
| 低 | 官方启动器不允许自定义 JVM 参数 | 真实发布需要自研 launcher / Fabric 式 mod loader 承载 `-javaagent` |
| 低 | authlib 401（离线 token） | 只影响皮肤/属性，不影响启动与进服（日志已见，无害） |
| 低 | 混淆类 `private` 方法也可注入，但语义脆弱 | 只选 public/宽接口注入点（本清单全是 public 或稳定入口） |

**不可变/不建议动**：LWJGL / OpenGL 原生层、GPU 驱动层、Mojang 签名本身、
客户端 jar 内的 `META-INF` 签名文件；`Minecraft#d(Z)` 这类热循环方法不要做重逻辑（只做计数/分发）。

## 5. 明确否决（做不到 / 本期不做，及原因）

1. **否决"默认包 hook"路线**：实测 `SecurityException: signer information does not match`（完整报告已存）。
2. **否决按 named 类名/方法名直接在字节码里匹配**：运行期类名是 `giq/gfj/...`，named 只存在于映射表。
3. **否决只按方法名匹配**：`ClientPacketListener` 里 8 个 `handleXxx` 混淆后全叫 `a`，必须带描述符。
4. **否决"不校验描述符"的注入**（静默无效，比崩溃更危险）。
5. **否决 de-sign 客户端 jar 作为常规方案**：会改变客户端完整性（`Is Modded` 状态、
   与正版启动器/反作弊的兼容性），只适合离线实验；本阶段已证明**不必 de-sign 也能注入**。
6. **否决"必须先把 6622 个类全部反混淆才能做"**：实测只需 14 个注入点 + 13 条引用映射。
7. **本期不做**：跨版本通用注入（需逐版本映射）；Mixin 生态兼容（阶段 1+）；
   原生 GL/驱动级 hook；对已加载类的 retransform（无必要，premain 足够）。

## 6. 阶段 1 实施建议（最小可用版本）

1. **注入点收敛到 4 个**：`Gui#render`（HUD）、`Minecraft#runTick`（帧/自检/截图回归）、
   `Minecraft#tick`（20Hz 逻辑）、`ClientPacketListener#handleLogin + handleLevelChunkWithLight`
   （收包/世界数据，签名已验证）。按键先沿用 `KeyMapping#isDown` 轮询，稳定后再注册 `KeyMapping`。
2. **架构**：`astrium-agent.jar`（Premain-Class + ASM fat jar）+ 每版本 `inject-map/refs`
   （从 `client.txt` 生成）+ `AstriumTransformer`（精确 `class/method/desc` 匹配）+ 具名包 hooks。
   **jar 保持签名原样**，hook 不进默认包。
3. **失败要响**：premain 校验映射齐全 + 变换后校验"每个注入点都命中"，缺一即拒启动
   （避免静默不注入）。
4. **HUD 绘制**：走 `GuiGraphics#drawString`（不要自己开 GL / 不要碰 RenderSystem），
   颜色带 `0xFF` alpha；复杂 HUD 用 `GuiGraphics#fill` + 字体缓存。
5. **回归手段**：沿用本阶段"hook 内 `Screenshot.grab` 自采集 PNG"做可视化回归，
   配合 host 服务端 10 轮进服/移动/区块加载。
6. **下一步**：把 `ClientPacketListener` 所有 `handleXxx`（约 8 个 `a(...)` 重载）补进清单，
   并在真实 Paper 服务端 + 我们的 host 上各跑一轮，确认跨服务端一致。

## 7. 产物

| 路径 | 内容 |
| --- | --- |
| `docs/AstriumClient-注入点清单.md` | 14 条注入点（named→obf→描述符→源码→实测状态） |
| `docs/AstriumClient-勘察报告.md` | 本报告 |
| `build/tmp/astriumclient/out/inject-table.tsv` | 生成+javap 复核的原始表 |
| `build/tmp/astriumclient/out/inject-map.txt` | agent 运行的 named→obf 注入表（6 条） |
| `build/tmp/astriumclient/out/astrium-refs.txt` | hook 反射用的 13 条类/字段/方法映射 |
| `build/tmp/astriumclient/out/astrium-agent.jar` | 可运行的 agent（含 ASM） |
| `build/tmp/astriumclient/out/transformed/` | agent dump 的变换后 class（可 javap 复核） |
| `build/tmp/astriumclient/evidence/hud_inject_frame31.png`、`hud_inject_frame91.png` | **HUD 注入生效截图** |
| `build/tmp/astriumclient/log/evidence_run_success.log` | 成功真机日志（含全部 HIT 行） |
| `build/tmp/astriumclient/log/evidence_crash_signer_mismatch.txt` | 第 1 次失败完整崩溃报告 |
| `build/tmp/astriumclient/log/host.log` | 服务端侧"真进服"证据 |
| `build/tmp/astriumclient/tools/*.py` | 映射解析 / 建 agent / 真机实验脚本（可复现） |
