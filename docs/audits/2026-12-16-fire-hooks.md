# Fabric 1.21.11 火钩复核（task-199）

核对 `0.141.7+1.21.11` 内的 `fabric-content-registries-v0-10.2.15+4fc5413f3e`：`get()` 在查表未命中时才调用 `FireBlockHooks.fabric_getVanillaEntry`，并非在 `getEntryMap()` 调用。`remove` 写入 `(0,0)` 哨兵，`clear` 才恢复原版。按 `FireBlockMixin.class` SHA-256 精确启用织入；影子加载器仅委托真实接口、Entry、Impl 三个类。保留 Fabric 原始 `instanceof`、强转和注册表。原版赔率来自 1.21.11 `FireBlock.bootStrap` 的 206 对，顺序为 `getIgniteOdds` / `getBurnOdds`。

在 r8e 真实树、独立 Java classes 和 1024 MiB / 4 核本地宿主复验：

```text
python -B tools/server-bench/fire_hooks_probe.py <intermediary-classes> <host.exe> --classes <rt-classes> --named-shadow <named-classes> --oracle <1.21.11-FireBlock.java>
```

- 实际 API 检查通过：206 项、非火方块拒绝、注册覆盖/查询、独立火、含水、移除和恢复。用 `--standalone` 替代 `--oracle <路径>` 也通过：不装 API 时的默认态 owner、专服 `@Environment(CLIENT)` 字段/方法/类型边界、7 组材料标签、形状的 16 个布尔算子及重叠和边界。MixinSelfTest 37/37。
- 严格模式两根均越过火钩，未把宿主成功计作根初始化。该轮 Farmers 在 `Tool.Rule.deniesDrops`、Fish 在 `Structure.simpleCodec` 停止；其余 API 模块中 data-attachment 和 screen-handler 仍失败。
- 范围仅限已核对的 mixin，不是通用 `@Unique`；未验证数据包标签重载。几何测试不涵盖任意 AABB、旋转或碰撞系统。专服裁剪不推断未标注成员，也未处理 `@EnvironmentInterface`。
