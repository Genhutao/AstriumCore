# 1.21.11 实体追踪数据：原版编号与 Fabric 重排

## 变更和验证对象

- 不再给 `CrudeIncrementalIntIdentityHashBiMap` 返回空迭代器、零大小或预置空壳。按对象身份线性探测，双向查找、稀疏 ID、扩容、清空、复制和按编号迭代都使用同一份数据。实际字段与共享槽位同步，不增加 ABI 槽。
- `tracked_plan.py` 直接读取原服 `<clinit>` 中 `getstatic/注册调用` 的次序，检查所有字段无重复；还校验类字面量、处理器、`defineId` 和目标字段，生成 39 个处理器及 106 个类的 219 个绑定。父类先于子类初始化，子类从最近祖先最大值继续，兄弟类独立。255 是终止符，不能作为字段编号。
- 对固定 Fabric API 0.141.7 的 `EntityDataSerializersMixin` 校验摘要，只内联该版本的两个回调体，保留开发环境判断，未扩大通用 TAIL 支持。共享加载器中的实际实现类在访问器生效后才解析。旧树没有有序引导时不注入。未由测试代码代为执行 `storeVanillaHandlers` 或 `reorderHandlers`。
- `ShadowValuesProbe` 在宿主中核对独立的 39 项编号表、513 个同值不同身份的对象、稀疏孔洞、扩容/副本、继承和 254 边界。直接 Netty 缓冲区实测 15 种类型：字节、VarInt、VarLong、浮点、UTF-8、布尔、旋转、坐标、可选坐标、朝向、可选无符号整数、姿势、向量、四元数、惯用手；核对精确字节和回读，另测字符串越界、枚举回退、物品栈独立复制及不支持的编码不能写入假载荷。坐标按原版 Vec3i 值相等与哈希。

## 复验结果

- `SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh build/fabric-r8u`：4399 源、6868 类、javac 0 错，38145 项指纹 `0x55807477F5213032` 一致；布局 `0x6BECA8462D450A65`。指纹不表示所有方法均已实现。
- 重建 `scripts/build-java-rt.ps1` 后，运行 `python -B -X utf8 tools/server-bench/registry_listener_probe.py build/fabric-r8u/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named`。由未改动 Fabric API 自行注册和重排，自动快照 39；外部先登记为 39，第一次重排移动到 40，再加一项外部后第二次重排，两个 Fabric 为 39、40，两个外部为 41、42，原版 0–38 身份不变。拒绝重复，实际取出的编码器往返通过。菜单注册、监听异常传递仍通过。`build/lead-r8t-registry_listener.log`。
- 相同参数的 `shadow_values_probe.py` 2093 检查，`farmer_offers_probe.py` 冷启动/关闭配置 222/89，`shadow_netty_probe.py` 80/81，火焰 206 对照及无 Fabric 回归均通过。`build/lead-r8t-self.log`：命令 285/285、35/35、补全 12/12、Mixin 37/37。原生玩家权限和重启 `build/lead8t-{op,nonop,save}/result.json`：45/36/9。
- `screen_heavy.py` 同一映射树、宿主及 named 参数，另加 `--pinned --only large --require-roots`：`screen-zpz7ahvg` 在四核、1024 MiB Job 下 95 加载、85 初始化、10 失败，根模组 11/19，严格退出 1。开发中曾因提前加载 Fabric 实现导致 8/19，修正加载顺序后恢复，未将失败算作通过。`--only friends-and-foes` 的 `screen-eoc8mjcb` 从旧的 identity map clear 异常推进到 `CustomSpawnGroup.getGlaresCategory` 缺少 `FRIENDSANDFOES_GLARES`，严格 0/1。

## 边界

本轮证明处理器编号、真实 Fabric 重排与上述数据类型的读写，不等于整套实体同步。其余 24 种处理器的载荷尚未实现，编码/解码明确抛错。未覆盖客户端注册表协商、实体元数据脏包、模组生物生成/存档、交互及 ARM64 长时负载。原版世界的模组 ID 保护未撤销。
