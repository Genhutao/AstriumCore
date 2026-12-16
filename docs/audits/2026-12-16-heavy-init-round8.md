# Fabric 1.21.11，第八轮：真实值、初始化、进服分开验收

**结果：同一份 19 根整合包从 8/19 提高到 10/19；11 个单根服可以进入 PLAY，9 个根完成入口，没有一个证明自定义方块、物品或实体可用。** 这不是 ARM64 目标机的 20 人负载测试。没有以宿主进程返回 0 代替根验收，也没有开启 init stubs。

## 可复现步骤

在验证 worktree 使用现有只读 1.21.11 server jar、映射、已校验模组归档和具备 987 个原生分派处理器的 Lite 宿主。Java 21，Windows Job Object 限 1024 MiB / 4 核。`--pinned` 读取本地 `screened.json`，固定闭包和 jar 校验；`--require-roots` 与 `--init-stubs` 互斥，要求 summary、G1-OK、干净退出并逐个根 ID 核对 `init - FAILED`。`--all --out-name` 的每个根单独建目录，不再互相覆盖证据。

```sh
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh build/fabric-r8l
TREE=build/fabric-r8l/classes-real-intermediary
HOST=build/lite-host/heavy-r5/final/mcchajian_host.exe
NAMED=J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
python -B tools/server-bench/shadow_values_probe.py "$TREE" "$HOST" --named-shadow "$NAMED"
python -B tools/server-bench/screen_heavy.py "$TREE" "$HOST" --pinned --named-shadow "$NAMED" --only large --require-roots
python -B tools/server-bench/heavy_join_probe.py --all --out-name lead-r8l-real --shadow "$TREE" --named-shadow "$NAMED"
```

最后两项预期非零。将 `large` 换为 `artifacts`、`cc-tweaked`、`farmers-delight-refabricated` 可核对单根。上述构建仅跳过另两轮全量覆盖统计和全量 validate，不跳过 javac、表指纹、真实加载与协议测试。`build/fabric-r8l-build.log`：6049 静态值，6856 class，零编译错误，38112 项生成表两侧 `0x55807477F5213032`。这是新生成表的一致性检查，不是声称预建宿主实际已实现全部项。

## 实现及负向检查

- 构建时从原版 classfile 的构造器、静态初始化及指令序列提取值，拒绝歧义；修复大参数索引/局部覆写、49 个方块实体支持集、工具材料标签、属性、振动、声音、职业及战利品键。注册表持有者、反向映射和数字顺序统一；原版预置不计为模组注册。不是通过执行原版服务端的世界循环来代替 C++。
- 数据组件 104 个类型保持真实次序；物品原型、实例补丁、移除/恢复、空栈和按数量复制、过滤和复合视图按实际状态转换。验证 1/3/11/49/103 等关键 ID、负伤害拒绝、非法耐久叠放、数值网络往返、写时复制；未实现的组件序列化显式拒绝。不是 1505 个原版物品完整原型或任意模组物品网络同步。
- Fabric Item API 扫描的是**变换前** `ItemStack` 方法。构建时提取 31 个原版锚点，仅在目标方法及类 SHA-256 完整吻合时替换扫描来源；保留原 Fabric 注册、排序与后续处理，无模拟 Mixin 服务。149 个战利品表键包含两组各 16 个染色羊键，检查重复注册、不可改视图、身份和路径。修复条件效果、战利品上下文、流体及位置谓词。`build/lead-r8l-values.log`：隔离真实宿主探针 251 项通过。
- 火焰注册见同日 `fire-hooks`、`fire-world` 记录。`build/lead-r8l-fhooks.log` 原版 206 对照，`build/lead-r8l-fstand.log` 独立环境、14 工具标签、16 种形状运算全部通过。原生世界落地另提交，不将这些计为重型模组自定义 ID 可用。

## 观测和剩余阻塞

| 构建 / 本地证据（build/heavy-pack） | 根通过 | 模块 initialized/failed | 进程峰值 |
| --- | ---: | ---: | ---: |
| 基线 screen-xozmhyln/large | 8/19 | 75/20 | — |
| r8k screen-68j7li25/large | 9/19 | 80/15 | 507 MiB |
| r8l screen-fvtox4rv/large | 10/19 | 81/14 | 524 MiB |
| r8l screen-3a930r3i/cc-tweaked | 1/1 | 41/2 | 228 MiB |
| r8l screen-9ufkgw3s/farmers-delight-refabricated | 0/1 | 35/3 | 240 MiB |

整包 32 个外部归档，110 discovered、15 skipped、95 loaded、194 Mixin 目标。通过 roadweaver、cc-tweaked、streams-reflowing、the-graveyard-fabric、roguelikedungeons、decocraft、artifacts、repurposed-structures-fabric、magic-vibe-decorations、prefab。Artifacts 越过振动表，CC:Tweaked 越过提示顺序与强要塞/村庄战利品表。Frostiful 越过装备、组件与提示顺序，但在 Pillager 属性工厂失败。Farmers 已有真实 FARMER 键，失败点后移到 Fabric 复制实验交易表。Fish、Biomes We've Gone 分别缺 Structure/WeightedList 编解码。其余为 ByteBuf 继承校验、tracked_data_handler 监听器、GlitchCore/Biomes O' Plenty、Moderner Beta、Big Globe 等。不要用忽略异常换取过门禁。

`build/lead-r8l-join.log` 和 `build/heavy-join/lead-r8l-real/<slug>/{host.log,result.json,wire.json}`：11/11 登录、9/11 入口，Farmers/Friends 仍失败。CC 单根进入 PLAY 但命令注册在 `UuidArgument.uuid` 失败，电脑和驱动器、磁盘及掌上电脑均无世界成功证据。Artifacts、装饰、墓园、Decocraft 等只能识别 Java 注册，Streams/Prefab 尚有未识别项。只有 Roguelike 的配置命令执行成立。可识别、配置数据、命令返回、真实世界效果必须分别判断，字符串回执不代表世界变化。尚需模组客户端同步、原生注册表、物品持久化及交互。

合并版本：`build/lead8l-{op,nonop,save}/result.json` 为 45/45、36/36、9/9，命令 285/285、35/35、补全 12/12、Mixin 37/37；`build/lead-gap-r8l.log` FAIL 0 / WARN 5 / INFO 2。所有世界均为隔离副本，未写原服，未改变默认启动或冻结共享内存布局。
