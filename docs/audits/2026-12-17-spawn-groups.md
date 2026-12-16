# 生物分类枚举扩展（1.21.11，Friends&Foes 5.0.7）

原基线：实体处理器修复后，`screen-eoc8mjcb` 的 `FriendsAndFoes.init:109` 找不到 `FRIENDSANDFOES_GLARES`。生成的 MobCategory 没有原构造器，`@Shadow` 无法匹配，普通的注入处理器也不会合并枚举常量。

## 实现和限制

- 原版八项按字段恢复构造参数，读取名称、数量上限、友好/持久标志、远近消失距离。初始化枚举数组后才创建 DFU 编解码器，普通模式用序列化名称，压缩模式用 ordinal，非法数据返回错误。
- 仅处理目标为该枚举、仅声明对应 `@Shadow` 构造器且没有注入/访问器的枚举混入。先验证目标构造器和源 `<clinit>` 的逐条字面量声明、字段名、源序号、描述符和尾部数组发布，再在目标 `$VALUES` 发布前用真实构造参数追加对象和枚举字段。原版序号不变，不改运行中 JVM 缓存。非字面量、冲突字段和不匹配的目标在写入前拒绝；不加载模组就不添加任何值。
- 固定包实测的 `AddCustomSpawnGroupMixin.class` SHA-256：`040d7210afc81edc2195f5e93a59306bec99913ee86ffcf8918177637d16adea`。运行时按字节码结构识别，不把模组名称、分类名或上限写入织入器。此次未实现通用枚举混入、原生扩展实体生成或网络注册表协商。

## 独立复验

重建 Java 运行时并执行 `SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh build/fabric-r8v`：4399 源、6869 类，指纹 `0x55807477F5213032` 一致，布局 `0x6BECA8462D450A65`。

- `python -B -X utf8 tools/server-bench/shadow_values_probe.py build/fabric-r8v/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named`：2112 检查通过，无 Friends&Foes 时分类恰好 8 个，额外名称和越界编号被拒绝。
- 同参数的 `spawn_group_probe.py` 使用 SHA-512 校验的原始模组和依赖，加独立观察入口。`build/lead-r8v-groups.log`：原模组的两个 `CustomSpawnGroup` 方法、十个字段、反射、EnumSet、values 副本及文本和压缩编码往返通过；追加的两个分组序号 8/9，上限 15/1。此探针默认只验分类，`--require-root` 额外要求完整入口成功。
- 同参数 `registry_listener_probe.py` 保持 39+2+2 处理器和菜单监听通过。命令 285/285、35/35、补全 12/12、Mixin 37/37。
- 不加观察入口，原始 `screen_heavy.py` 追加 `--pinned --only friends-and-foes --require-roots`，`screen-5am8sz6z` 严格 **0/1**，已推进到 `FriendsAndFoes.init:110`，`registerBeehive:169` 缺 `BlockItemStateProperties.EMPTY`。`--only large` 的 `screen-j9vu2i40` 为 85 初始化、10 失败、根模组 **11/19**，两次严格门禁均退出 1，未视为可玩。
