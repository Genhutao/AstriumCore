# Fabric 1.21.11：可监听注册表与菜单登记（task-210）

**可监听登记已实测；农夫乐事严格单根 1/1、38/38 模块。Friends&Foes 仍是 0/1、37/38，阻塞在处理器重排，不是可监听接口。** 本轮没有补原版菜单表、处理器身份表或网络同步，不将入口通过等同于玩家能使用菜单。

## 故障与修复

- `build/heavy-pack/screen-xtuim6ia/large/screen.log:785,2013,2019`：真实 Fabric API 0.141.7 的 MappedRegistryMixin 含不支持的 `@Unique`；注册了 MappedRegistryAccessor 并不会移植接口。`Networking.forEachEntry` 在内建代理 `minecraft:menu` 获取添加事件时抛异常；Friends&Foes 5.0.7 为 `friendsandfoes:entity_pose` 调用 `FabricTrackedDataRegistry.register`，在 FabricRegistryBuilder 创建的具体 MappedRegistry `fabric-object-builder-api-v1:tracked_data_handler` 获取重排事件时抛同类异常。两条路径均被真实 `ListenableRegistry.get` 的 `instanceof` 拒绝。私有原始运行时配 r8m 的严格单根 `screen-r3lb67vg/friends-and-foes/screen.log:811,817` 也复现两条异常，36/38。
- 在 Mixin 目标预加载前，单独绑定当前共享模组加载器中的真实 registry-sync 接口和 Fabric Event 类型。只给内建代理及具体 MappedRegistry 加接口，不改 Minecraft Registry 接口或 Fabric 的检查；无对应 Mixin 时不依赖 Fabric 模块。事件由真实 `EventFactory.createArrayBacked` 创建，Fabric 保留注册、排序与 `allEntries` 重放，Java 桥按其监听器数组依序调用。每个登记状态独立持有添加和重排事件；公开根与可写根共享同一状态。
- 普通、返回 holder 及直接可写登记同处更新键值、反向身份映射、rawId 与元数据。登记后在锁外通过当前 invoker 派发一次，拒绝重复键/值，不将添加当作重排。监听器自身异常原样向外传播，已经登记的值不因回调失败而丢失。没有伪造 remap、跳过入口、直接写 Fabric 消费端映射或修改真实模组归档。

## 复现（验证 worktree，Windows、JDK 21、Python 3.12）

从共享运行时复制到一个**新的私有目录**，只对私有副本编译这五个源文件。下例为 PowerShell，已存在的私有输出请换新路径。编译时用工作树已有依赖清单，运行时缓存和 named 树只读。

```powershell
$rt = 'build/listener8/classes'
if (Test-Path $rt) { throw 'choose a fresh private output directory' }
New-Item -Type Directory -Force (Split-Path $rt) | Out-Null
Copy-Item -Recurse java/rt/build/classes $rt
$src = 'java/rt/src/com/mcchajian/rt'
$deps = (Get-Content -Raw tools/codegen/deps-cp.txt).Trim().Trim('"')
javac --release 21 -encoding UTF-8 -proc:none -cp "$rt;$deps" -d $rt "$src/mixin/RealShadowRuntime.java" "$src/mixin/RealShadowSemantics.java" "$src/mixin/ShadowClassLoader.java" "$src/mixin/RegistryEventBridge.java" "$src/mod/ModLoader.java"
if ($LASTEXITCODE) { throw 'javac failed' }
$tree = 'build/fabric-r8p/classes-real-intermediary'
$exe = 'build/lite-host/heavy-r5/final/mcchajian_host.exe'
$named = 'J:/MC-chajian/tools/codegen/gen-nms/classes-real-named'
python -B tools/server-bench/registry_listener_probe.py $tree $exe --named-shadow $named --classes $rt
python -B tools/server-bench/fire_hooks_probe.py $tree $exe --named-shadow $named --classes $rt --standalone
python -B tools/server-bench/screen_heavy.py $tree $exe --pinned --named-shadow $named --classes $rt --only farmers-delight-refabricated --require-roots
python -B tools/server-bench/screen_heavy.py $tree $exe --pinned --named-shadow $named --classes $rt --only friends-and-foes --require-roots
```

## 结果与交接边界

Java 21.0.3 私有编译通过，已有 Unsafe 警告 4 条。每次运行使用独立目录，限制 1024 MiB / 4 核，无 init stubs。最后一条严格命令预期退出 1。

| r8p 证据（相对 `build/`） | 结果 |
|---|---|
| `listener8/registry-d_kc1wo0/registry.log:671,684,690–691,698,719` | 38/38，G1-OK。`[registry-check] PASS menu=registrycheck:extended rawId=0 next=1 FabricNetworking=codec-identity replay=2 mapped=3 listener-error=propagated` |
| `heavy-pack/fire-check-il1m1486/fire.log` | 不安装任何 Fabric API，独立探针通过。 |
| `heavy-pack/screen-rj3a4fzu/farmers-delight-refabricated/screen.log:736,758,771,783,804` | 真实 `farmersdelight`、registry-sync、screen-handler 均 init，38/38，0 failed，严格根 1/1，G1-OK。 |
| `heavy-pack/screen-87xjueou/friends-and-foes/screen.log:811,817,824,845` | 菜单已 init；37/38，根 0/1。G1-OK 及宿主退出 0 不能代替根通过。 |

独立探针校验 pinned Fabric API SHA-512，在宿主中实际装入探针模组。探针用 Registry 登记真实 `ExtendedScreenHandlerType`，回调内核验收到的对象、Identifier、rawId、按键/数字回查及 holder 身份；只读检查原版 Fabric `Networking.CODEC_BY_ID` 中的对象就是该菜单的 codec。随后验证已有 holder 重放、后续登记一次、重复键无通知、可写根与公开根共享状态、独立 mapped 注册表、无错误 remap 以及监听器异常身份。没有直接调用事件 invoker。0、1 是**该影子树实际表内**的连续 rawId，不能当成包含原版 25 项菜单的线路 ID。

Friends&Foes 已越过 `RegistryIdRemapCallback.event` 和 Fabric 中的 Registry 注册，下一条真实异常为 `FabricTrackedDataRegistryImpl.reorderHandlers:99 → class_3513.method_15229 → CrudeIncrementalIntIdentityHashBiMap.clear()V`（`0x09D5C8A0` 未实现）。后续需保留原版 serializer 的真实注册次序及外部条目，再按 Fabric 的重排逻辑还原，不能只把 clear 改为空操作。此处按交接要求停止，未改生成器、native、共享 classes 或已生成树。
