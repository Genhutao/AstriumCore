# AstriumClient 注入点清单（MC 1.21.11 / Mojang 混淆）

> 阶段 0 产出。**所有条目都不是猜的**：named 名取自 `build/tmp/mcclient/client.txt`（Mojang
> ProGuard 映射，11,779,287 字节），obf 名/描述符由 `tools/gen_table.py` 解析，
> 再用 `javap -p -s` 对 `1.21.11.jar`（31,152,600 字节）逐条复核；
> 源码行号取自 `build/tmp/decompiled-client/`（6622 个 `.java`，按 obf 文件名存放，如 `giq.java`）。
> 生成物：`build/tmp/astriumclient/out/inject-table.tsv`、`out/inject-map.txt`、`out/astrium-refs.txt`。

## 0. 反混淆关键结论（先读，踩过坑）

1. **混淆后所有 MC 类都在默认包**：`net.minecraft.client.gui.Gui` 的 class 文件是 `giq.class`
   （无包名）；反编译源码也以 `giq.java` 命名。`client.txt` 左侧是 named，右侧是 obf。
2. **描述符里的 MC 类型必须换成 obf 名**，否则 ASM 永远匹配不上：
   `Gui#render(GuiGraphics,DeltaTracker)` 在运行期是 `(Lgir;Lgez;)V`，不是
   `(Lnet/minecraft/client/gui/GuiGraphics;...)V`。这是"named 写注入点、运行期按 obf 命中"的关键一步。
3. **重载在混淆后同名**：`ClientPacketListener` 里 8 个 `handleXxx` 全叫 `a`，
   仅靠方法名会注入错方法 → **必须 `(方法名 + 完整描述符)` 双匹配**。
4. 反编译源码里的 `this.x();` 之类是**调用点**不是声明；本文源码位置均已按声明行核对
   （例如 `Minecraft#tick` 是 `gfj.java:1486`，`Screen#init` 是 `gsb.java:376`）。

## 1. 注入点总表（14 条，全部 javap 复核 = OK）

| # | 用途 | named 注入点 | obf 类#方法 | JVM 描述符 | javap | 反编译源码 | 阶段 0 真机 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | **HUD 渲染（主注入点）** | `net.minecraft.client.gui.Gui#render(GuiGraphics,DeltaTracker)` | `giq#a` | `(Lgir;Lgez;)V` | OK | `giq.java:134` | ✅ 已注入+截图 |
| 2 | 客户端主循环（每帧） | `net.minecraft.client.Minecraft#runTick(boolean)` | `gfj#d` | `(Z)V` | OK | `gfj.java:991` | ✅ 已注入（截图触发点） |
| 3 | 客户端 tick（20Hz） | `net.minecraft.client.Minecraft#tick()` | `gfj#x` | `()V` | OK | `gfj.java:1486` | ✅ 已注入（tick=400/800… 日志） |
| 4 | 单例入口 | `net.minecraft.client.Minecraft#getInstance()` | `gfj#V` | `()Lgfj;` | OK | `gfj.java:2150` | 反射调用验证 |
| 5 | 收包：登录 | `net.minecraft.client.multiplayer.ClientPacketListener#handleLogin(ClientboundLoginPacket)` | `hig#a` | `(Laew;)V` | OK | `hig.java:180` | ✅ 已注入（真加入服务器时命中） |
| 6 | 收包：传送/位置同步 | `...ClientPacketListener#handleMovePlayer(ClientboundPlayerPositionPacket)` | `hig#a` | `(Lafp;)V` | OK | `hig.java:461` | 未注入（同构，已验证签名） |
| 7 | 收包：区块+光照 | `...ClientPacketListener#handleLevelChunkWithLight(ClientboundLevelChunkWithLightPacket)` | `hig#a` | `(Laer;)V` | OK | `hig.java:512` | 未注入（同构，已验证签名） |
| 8 | 屏幕初始化 | `net.minecraft.client.gui.screens.Screen#init()` | `gsb#bg_` | `()V` | OK | `gsb.java:376` | ✅ 已注入（标题界面初始化命中） |
| 9 | 屏幕渲染 | `net.minecraft.client.gui.screens.Screen#render(GuiGraphics,int,int,float)` | `gsb#a` | `(Lgir;IIF)V` | OK | `gsb.java:79` | 未注入（签名已验证） |
| 10 | 世界渲染 | `net.minecraft.client.renderer.GameRenderer#render(DeltaTracker,boolean)` | `hob#a` | `(Lgez;Z)V` | OK | `hob.java:359` | 未注入（签名已验证） |
| 11 | 按键状态查询 | `net.minecraft.client.KeyMapping#isDown()` | `gfh#f` | `()Z` | OK | `gfh.java:99` | ✅ 已注入（每帧命中） |
| 12 | 设置当前 Screen | `net.minecraft.client.Minecraft#setScreen(Screen)` | `gfj#a` | `(Lgsb;)V` | OK | `gfj.java:870` | 未注入（签名已验证） |
| 13 | GUI 文字绘制 API（hook 内调用） | `net.minecraft.client.gui.GuiGraphics#drawString(Font,String,int,int,int)` | `gir#b` | `(Lgio;Ljava/lang/String;III)V` | OK | `gir.java:164` | ✅ 真机画出 HUD 文字 |
| 14 | 游戏内截图 API（证据采集） | `net.minecraft.client.Screenshot#grab(File,RenderTarget,Consumer)` | `gfs#a` | `(Ljava/io/File;Lfxt;Ljava/util/function/Consumer;)V` | OK | `gfs.java:15` | ✅ 真机产出 2 张 PNG |

> 补充：`Gui#render` 的调用点在 `GameRenderer#render`（`hob.java:399` 附近
> `new gir(...)` → `this.k.j.a($$8, $$0)`），条件是 `level != null`，**标题界面不调用 HUD 渲染**。

## 2. 运行期实际注入的 6 个（阶段 0 真机跑通）

注入方式：`visitCode()` 处插入一次 `INVOKESTATIC`（实例方法先 `ALOAD 0/1` 推参）。

| 注入目标 | 插入调用 | 推参 | 命中证据 |
| --- | --- | --- | --- |
| `giq#a(Lgir;Lgez;)V` | `AstriumHooks.onGuiRender(Ljava/lang/Object;)V` | arg1 | 日志 `HIT#1`；HUD 两行字（截图） |
| `gfj#d(Z)V` | `AstriumHooks.onRunTick(Ljava/lang/Object;)V` | this | 截图请求 #1/#2（只有该 hook 会触发截图） |
| `gfj#x()V` | `AstriumHooks.onClientTick(Ljava/lang/Object;)V` | this | 日志 `HIT#2`、`client tick alive: 400/800/…` |
| `hig#a(Laew;)V` | `AstriumHooks.onHandleLogin(Ljava/lang/Object;)V` | arg1 | 日志 `HIT#3`，`packet=aew` |
| `gsb#bg_()V` | `AstriumHooks.onScreenInit(Ljava/lang/Object;)V` | this | 日志 `HIT#4`，`screen=grz` |
| `gfh#f()Z` | `AstriumHooks.onKeyIsDown(Ljava/lang/Object;)V` | this | 日志 `HIT#5` |

`out/inject-map.txt`（agent 在 premain 读取，named→obf 的运行期映射）：

```
net.minecraft.client.gui.Gui#render(GuiGraphics,DeltaTracker)  => giq#a(Lgir;Lgez;)V  -> astrium/hook/AstriumHooks.onGuiRender(Ljava/lang/Object;)V  push=arg1
net.minecraft.client.Minecraft#runTick(boolean)               => gfj#d(Z)V             -> ...onRunTick(Ljava/lang/Object;)V              push=this
net.minecraft.client.Minecraft#tick()                         => gfj#x()V             -> ...onClientTick(Ljava/lang/Object;)V            push=this
net.minecraft.client.multiplayer.ClientPacketListener#handleLogin(ClientboundLoginPacket) => hig#a(Laew;)V -> ...onHandleLogin ... push=arg1
net.minecraft.client.gui.screens.Screen#init()                => gsb#bg_()V           -> ...onScreenInit ... push=this
net.minecraft.client.KeyMapping#isDown()                      => gfh#f()Z             -> ...onKeyIsDown ... push=this
```

## 3. 复现

```bash
cd J:/MC-chajian/build/tmp/astriumclient
python tools/gen_table.py      # client.txt -> inject-table.tsv / inject-map.txt / astrium-refs.txt（javap 复核）
python tools/build_agent.py    # 编译 hook + agent，打 fat jar（内含 ASM 9.11.1）
java -javaagent:out/astrium-agent.jar -version   # premain 自检映射
python tools/run_experiment.py # host 服务端 + 真实 1.21.11 客户端，hook 内截图
```
