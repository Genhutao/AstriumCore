# Fabric：生物属性、修饰运算与实际注册

## 原因与实现

旧 `LivingEntity/Mob/Monster` 创建空 Builder，两个 `add` 仅返回自身，`build` 丢弃所有值；`Animal` 和 `Pillager` 则没有实现。只加这两个工厂不能让模组真正读回数据。本次删除这几处空行为，按本地 1.21.11 服务端 classfile 提取 80 个工厂、254 次属性添加和 92 个实体类型默认表项。仅解析“调用父工厂、顺序追加 holder 或 holder + double、返回”的方法，沿真实父类查找继承的静态工厂，常量以十六进制浮点数精确保留。结构或数量不匹配时中断生成。

`AttributeSupplier` 保留最后一次同属性覆盖、不可变映射、默认实例冻结回调、缺失拒绝和按需复制；`AttributeInstance` 实现基础值、三阶段修饰、范围限制、缓存、脏回调和永久修饰打包。`AttributeMap` 只在请求可写实例时创建副本，跟踪更新与可同步集合。效果按标识移除旧等级、应用新的永久修饰，不累叠。生成槽位镜像不强持有 Builder / AttributeMap → 实例 → 回调 → 所有者的环。没有改共享内存布局、指针或句柄格式。

Fabric 0.141.7 原始 `FabricDefaultAttributeRegistry.register` 经真实 `DefaultAttributesAccessor.getRegistry()` 在同一身份映射表中写入模组值；生成的初始化器先放入 92 个原版值，不再用空 HashMap 覆盖。这里提供的表语义对应 Fabric 的可变表，不声称已经支持任意 `@Final` Mixin。

另提供幂等的按需 `shadowBeePoi()`，为真正加载 POI 标签的调用方建立 `minecraft:beehive` 与 `minecraft:bee_nest` 两个独立的 0 票 / 1 范围兴趣点。各有 24 个原版状态，未提前注册任何模组值。

## 检查

同目录效果审计里的命令将树名换成 `fabric-r9d`，Windows Job 1024 MiB / 4 核，原 Lite 宿主：

- 全树 javac 0 错误，6878 类。Java/C++ 分发表 0x55807477F5213032，布局 0x6BECA8462D450A65。
- `shadow_values_probe` 3281 项通过，之前 3111 项。覆盖所有 92 项生命值与非生物反例；掠夺者、监守者、蝙蝠和玩家具体值；(12+4) × 1.5 × 1.25 = 30；NaN、上限、重复 ID、缺失值、冻结、永久/临时隔离、可回收对象图与 48 个兴趣点状态逐一反查。
- `spawn_group_probe` 的独立观察器读到 92+11 个属性供应者，不含非生物冰块。螃蟹 23 项属性中生命 12、速度 0.225F、攻击 2、步高 0、诱惑范围 10、跟踪范围 16。真实模组的触及效果作用于玩家属性副本后得到 4.5 → 5.5 → 6.5 → 4.5，重复加药没有产生两个修饰符。
- 三个入口均越过属性阶段，随后分别停在 `SpawnEggItemAccessor`、`TextStyles` 和 `CACItems.baseProperties`。`--require-roots` 单包 37/38、根 0/1；大包 85/95、根 11/19、519 MiB，均返回 1。不能把注册或纯 Java 属性变化当成原生生物 AI、真实玩家交互距离变化、客户端同步或整包可玩。
