# 第 87 轮（B4-31）：父目标优先加载 + 继承链读变换后字节，解锁 CCA 区块组件初始化

基线：`4a94c84`（B4-30：混入 `<clinit>` 静态字段 + WRITABLE_REGISTRY 真实构造；applied 827 /
raw skipped 83 / abstract 5 / targets 453 / direct unavailable 4 / RSS 655）。本轮解决一个
**加载顺序 + 继承解析**组合问题：影子父目标先于子目标完成混入/接口织入后，子目标 direct handler
才能解析父类上由其它混入新增的方法/接口。结果：CCA `MixinWorldChunk` 的 `copyFromProto` 构造器
RETURN hook 正式生效（CCA 区块组件初始化），`direct dispatch unavailable` 4 → **3**，
`mixin inject skipped` 229 → **228**；applied（混入整体应用数）保持 827，新增 **+1 有效
`@Inject`**，19/19 root init、95/95 初始化保持。

## 1. 审计发现

- CCA `chunk.common.MixinWorldChunk` 的 handler `copyFromProto(...)` 在目标 `class_2818`
  （WorldChunk）构造器 RETURN 调用 `getComponentContainer()`；该方法由 CCA `MixinChunk` 在
  **父目标 `class_2791`（Chunk）** 上织入（`mixin interface ...MixinChunk -> class_2791:
  interfaces=1 methods=1 fields=1`，添加 `ComponentProvider` 与 `getComponentContainer()`、
  `components` 字段）。
- B4-29 的 `readHierarchyNode` 只读**原始**影子字节，看不到父类运行时织入的方法；而 B4-30 的
  `preloadAllTargets` 排序未接入实际 host 路径：`ModMixinBinder` 直接按 `registry.targets()` 顺序
  逐个 `loadShadowClass`；且 JVM 在子类 `findClass` 变换阶段尚未加载父类，日志中
  `mixin transform class_2818` 出现在 `class_2791` 之前（screen log 2570 vs 2571 行）。
  因此 CCA `MixinWorldChunk` 仍 `direct dispatch unavailable for copyFromProto`。

## 2. 实现

1. **父目标优先加载顺序**（`ShadowClassLoader` / `ModMixinBinder`）：
   - `ShadowClassLoader.sortedTargetsForLoad()`：读取影子目标原始字节，按 `superName` 链深度
     升序排序（`Object`/`ShadowBase` 深度 0，父类先于子类；同深度保持原顺序）；
   - `preloadAllTargets()` 与 `ModMixinBinder` 实际加载循环（第 87 轮改为
     `shadowLoader.sortedTargetsForLoad()`）共用该顺序；
   - 父目标先完成 `MixinTransformer`/接口织入/`transformedBytes` 记录，再加载子目标。
2. **继承链优先读变换后字节**（`DirectInjectSupport.readHierarchyNode`）：
   - 当 `resolver instanceof ShadowClassLoader` 时，先取
     `transformedBytes(internalName)`；非空则用变换后字节，否则回退 `readShadowBytes`
     原始字节；其他 loader 仍走 `getResourceAsStream`。
   - `hasMethodInHierarchy` / `findFieldInHierarchy` / `collectInterfaceRoots` 因此能看见父目标
     上由其它混入新增的方法/接口/default 方法。
3. **CCA 实际效果**：`MixinWorldChunk.copyFromProto` 直接复制到 `class_2818`，其中
   `getComponentContainer()` 解析为继承自 `class_2791` 的 public 方法（`invokevirtual
   class_2818.getComponentContainer`，JVM 沿父类解析到 MixinChunk 织入的实现/字段）；构造器
   RETURN 执行 `copyFromProto` 完成 CCA 区块组件容器初始化与 `copyFrom`。

## 3. 自测（153 PASS / FAIL 0）

- 新增影子接口 `net.minecraft.world.level.AddedApi`（`default int addedValue() { return 20; }`）
  与父目标混入 `MixinLevelBaseAdded`（`@Mixin(targets=LevelBase) implements AddedApi`，无 handler，
  仅接口织入）。
- `MixinLevelInherited`（目标 `Level`，父目标 `LevelBase`）新增 abstract `addedValue()`，handler
  计算 `baseField = baseField + baseMethod() + addedValue()`；断言 `inheritedSink` 由 41 改为
  **61（11+30+20）**，证明子目标 handler 能通过父目标变换后字节解析父目标混入织入的接口
  default 方法。
- Case 5 由直接 `loadShadowClass(Level)` 改为 `preloadAllTargets()` 后取 `Level`，模拟 host 的
  父目标优先加载顺序；自测仍 **PASS 153 / FAIL 0**（r86 153；新增断言替换旧断言，计数不变）。
- `abstractthis.jar` 追加 `AddedApi.class` 供混入类注册期加载父接口。

## 4. 验证

### 4.1 全量重型屏幕

- 目录：`build/heavy-pack/screen-g_79cvor/large/`；`screen-r87b-full.log`
- 摘要：`large 19 32 0 657`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=453`；`strict root-init=19/19`；峰值 RSS **657 MiB**（r86 655）。
- 与 r86（`screen-tjzao6ot`：applied 827、raw skip 83、abstract 5、targets 453、direct unavailable 4）对比：
  - applied 827 → 827（**+0**；`MixinWorldChunk` 此前已 applied，只是 hook 未生效）、lost=0；
  - raw skipped rows 83 → 83；abstract/interface 5 → 5；targets 453 → 453；
  - **`direct dispatch unavailable` 4 → 3**（`org.ladysnake.cca.mixin.chunk.common.MixinWorldChunk`
    `copyFromProto` 不再失败）；
  - `mixin inject skipped` 229 → **228**（-1）；`mixin modifyArg skipped` 30 → 30；
    `mixin interface skipped` 16 → 16；`VerifyError` 4 → 4；handler skipped 0；
  - **+1 有效 `@Inject`**：CCA `MixinsWorldChunk.copyFromProto`（`class_2818` 构造器 RETURN）；
  - 剩余 3 个 `direct dispatch unavailable`：artifacts `LivingEntityMixin.handleEquipmentChanges`
    （abstract helper `getLastEquipmentItems()` 在目标继承链/接口中无实现）、critters
    `LeashableMixin`（既有）、fish `datafix.MixinV3439`（既有）。

### 4.2 真实进服（13 根，`join-r87-final.log`）与 REL 回归

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`；**11 个干净 PASS**（失败集与 r86 一致：cc-tweaked
  `content.command_expectations_met`/`content.mod_commands_usable`、streams-reflowing
  `content.mod_blocks_visible`/`content.mod_blocks_recognized`）；时长：
  big-globe 230.0 s、graveyard 158.7 s、artifacts 120.2 s、friends 123.6 s、farmers 108.0 s、
  magic-vibe 104.9 s、decocraft 122.9 s、roadweaver 101.8 s、roguelike 102.1 s、prefab 105.7 s、
  cc 111.3 s、streams 104.0 s、fish 首轮 280.0 s（全部检查 PASS，但明显高于常规 222–226 s；
  立即单根复跑 `--slug fish-of-thieves`：**224.0 s、failed_checks=[]、bridge_ok=True** →
  判定为一次性机器/磁盘波动，非父目标优先加载回归）；
- CCA 区块混入（`MixinChunk`/`MixinWorldChunk`）仅存在于全量组合闭包，不在 13 个 heavy 根依赖内；
  本轮 `+1` 有效 hook 与 `direct unavailable 4→3` 在全量屏幕（`large`）中验证，进服路径验证的是
  父目标优先加载对 13 根无回归；13 根 `host.log` 运行期错误扫描（`VerifyError|ClassCastException|
  NoSuchMethodError|NoSuchFieldError|ClassFormatError|NoClassDefFoundError|LambdaConversion|
  BootstrapMethodError|mcchajian$direct|Duplicate method|cannot resolve capture|AbstractMethodError|
  IncompatibleClassChangeError`）：**0 命中**；streams 根仍只有既有 `bootstrap deferred [6]`。

REL host：`build/native/msvc-x64-rel/mcchajian_host.exe`；fixture region：
`J:/MC-chajian/fixtures/world-20261209/region`；`command_probe` 带
`--plugins build/cmd-probe/plugins`。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（2372 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

9 项全绿，与 r86 一致；日志在 `build/tmp/lead17/rel-r87-*.log` 与 `build/rel-r87/`。

## 5. 残余边界（如实）

- **模组混入类继承（`extends MixinBase`）仍未建模**：29 个重包混入继承自模组父混入类（CCA
  `MixinServerScoreboard extends MixinScoreboard`、`MixinServerWorld extends MixinWorld`；
  Fabric `attachment.LevelChunkMixin/ImposterProtoChunkMixin extends AttachmentTargetsMixin`、
  `entity.event.ServerPlayerMixin extends LivingEntityMixin`；friends 多个等）。父混入的字段/
  handler/`<clinit>` 不在当前 `MixinInfo` 中，静态初始化合并已显式排除此类混入；完整支持需在
  注册期读取父混入字节、合并字段/方法/注解并扩展 handler 解析到继承方法。
- **剩余 abstract 5**：friends `CarvedPumpkinBlockMixin`（自有 pattern 字段）、graveyard
  `CreeperEntityMixin`（外部 Sponge CallbackInfo 签名）、fabric `ChunkHolderMixin`（自有 event
  level 字段）、fabric `MappedRegistryMixin`（自有事件/缓存字段 + real-semantics 注册表数据 vs
  shadow 映射表）、CCA `MixinServerScoreboard`（父混入字段）。
- **自有实例字段初始化**未复制（B4-27 边界）；`@ModifyArg into constructor` 未实现；
  `artifacts LivingEntityMixin.getLastEquipmentItems()` 无实现来源（abstract helper 无对应目标/
  接口方法）。
- 父目标优先加载目前只解决“父目标已先变换”的方法/接口继承；若父目标不是注册 target（仅作为
  普通影子父类），仍需其自身被加载/变换后才能读取变换后字节；同目标内多个混入按注册顺序
  依次 `prepare`，后注册混入可见先注册混入对同一 `classNode` 的修改（`hasMethodInHierarchy`
  对当前 target ClassNode 直接查 methods）。
- 其余 47 条跳过与既有 cc/streams 内容失败、重型世界层、ARM64/长稳边界保持。

## 6. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
CP="java/rt/build/classes;java/demo/build/classes;$(cat tools/codegen/deps-cp.txt)"
F:/JDK21/jdk-21.0.3+9/bin/java.exe -cp "$CP" com.mcchajian.rt.mixin.selftest.MixinSelfTest
python -B -X utf8 tools/server-bench/screen_heavy.py \
  build/fabric-r12z/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe \
  --pinned --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named \
  --only large --require-roots
python -B -X utf8 tools/server-bench/heavy_join_probe.py --all \
  --shadow build/fabric-r12z/classes-real-intermediary
```
