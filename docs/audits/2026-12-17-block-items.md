# 方块物品状态、蜂箱和兴趣点

使用 Minecraft Java 1.21.11 原版服务端字节码和官方映射生成属性计划。在独立的 Windows 进程中用 Lite 模式运行测试，每个进程的 Job Object 上限为 1024 MiB、4 核。工作目录与生产世界隔离。

## 实现及验证

- 从原版的静态初始化读取 51 个布尔、32 个整数和 40 个枚举属性，解析 29 个枚举的文本值、筛选后的方向和铁轨取值范围以及 284 个跨类字段别名。测试遍历 123 个属性、每个值的文本往返和取值下标，单独检查取值顺序、同一属性的别名、12 个装备键及两组 16 种颜色的键。
- 直接调用 Block(Properties) 的子类由实际覆盖方法生成属性，按属性名字排序。状态切换按各属性取值个数计算下标，复用不可变状态列表。原版蜂巢和蜂箱每种 24 个状态，依次核对北、南、西、东各六个蜂蜜等级的编号 21566–21613。模组状态保持 -1，禁止借用原版编号。
- BLOCK_STATE 使用有序不可变更新，支持 DFU 字符串映射和 VarInt 长度的 UTF-8 对。直接缓冲区测试检查精确字节、截断、重复键、越界、非 ASCII、未知属性及非法属性值。BEES 只支持空列表，非空占用数据显式报错。测试还检查物品原型、堆叠复制和修改隔离。
- 兴趣点建立不可变状态集合。按状态建立反向索引之前先检查冲突。测试用独立注册表键验证完整查询、重复绑定拒绝和原映射保留。没有已知状态定义的方块不能登记空兴趣点。
- 原先全局强引用句柄能使临时方块和整个状态图在 8 次 GC 后仍然存活。只对方块默认状态、状态定义、定义的所有者及状态列表、状态的所有者这五个字段，改由普通 Java 字段保活，用弱引用镜像已有槽位。修复后两个临时对象都能回收，仍持有状态时仍能读回方块、定义和 12 个合法状态。普通句柄和原生内存布局保持不变。

## 实测范围

生成树 r9a 编译 6873 个类，Java 与 C++ 分发表指纹均为 `0x55807477F5213032`，布局指纹 `0x6BECA8462D450A65`。`shadow_values_probe.py` 通过 3078 项。`farmer_offers_probe.py` 开启和关闭配置分别通过 222 与 89 项。`fire_hooks_probe.py` 对照通过原版 206 项。

真实 Friends & Foes 5.0.7 独立观察器在模组入口执行之后运行，读回 11 种蜂箱及方块物品、蜂蜜等级 0、空蜂群、最大堆叠 64、11 个兴趣点各 24 个互不重叠的状态、12 个蟹卵状态及默认值，另验证了两个自定义生成类别。观察器不手动调用模组的注册回调。

该版本严格单模组测试为 37/38，根模组 0/1。注册 ReachStatusEffect 时缺少 MobEffect.addAttributeModifier，模组未执行后面的反向索引回调，实际绑定为 0/264。整包加载 95、初始化 85、失败 10，根模组 11/19，jar-errors 为 0。两次 `--require-roots` 都以 1 退出。观察器一旦检测到根模组成功，会要求 264 个状态的反向查询都指向正确的原始 holder。

此处未验证有蜜蜂的蜂箱载荷、所有原版方块的状态图、原生世界内模组方块交互、模组客户端同步或 ARM64 持续负载。

## 复跑

```bash
SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh build/fabric-r9a
base=build/fabric-r9a/classes-real-intermediary
host=build/lite-host/heavy-r5/final/mcchajian_host.exe
named=J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
for test in shadow_values spawn_group farmer_offers; do
    python -B -X utf8 tools/server-bench/${test}_probe.py "$base" "$host" --named-shadow "$named"
done
python -B -X utf8 tools/server-bench/fire_hooks_probe.py "$base" "$host" --named-shadow "$named" --oracle J:/MC-chajian/build/tmp/decompiled/net/minecraft/world/level/block/FireBlock.java
python -B -X utf8 tools/server-bench/screen_heavy.py "$base" "$host" --pinned --named-shadow "$named" --only friends-and-foes --require-roots
python -B -X utf8 tools/server-bench/screen_heavy.py "$base" "$host" --pinned --named-shadow "$named" --only large --require-roots
```
