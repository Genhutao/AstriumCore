# AstriumClient —— 生态客户端模组支持组件（类比 Fabric 的客户端支持）

> 用户指令："跑完以后开始做我们的生态客户端模组支持组件（可以类比 fabric 对客户端那种支持组件）"

## 一、目标

让模组能像 **Fabric** 那样**扩展真实 MC 客户端的客户端侧**：
- 渲染/HUD 叠加
- 输入拦截/注入
- 资源/纹理/模型替换
- 网络包收发钩子
- 配置/UI 嵌入
- **同时**与服务端联动（我们的服务端可下发自定义数据）

**关键约束（沿用铁律）**：
- **不伪造**：能做的真做，不能做的明确 UOE 带原因
- **不影响性能**：客户端帧率不掉；服务端 tick 不受影响
- **一开始就优化到极致**：不发"后续优化"
- **数据溯源自权威**：客户端行为从 **已反编译的 6622 个客户端源码** 取，不猜

## 二、已有资产（这是巨大优势）

| 资产 | 规模 | 用途 |
| --- | --- | --- |
| **客户端反编译源码** | `build/tmp/decompiled-client` **6622 个 .java** | 直接读客户端实现，设计注入点 |
| **客户端 jar** | `1.21.11.jar` 31 MB | 变换目标 |
| **Mojang client mappings** | `build/tmp/mcclient/client.txt` 11.8 MB | obf → named |
| **服务端反编译源码** | `build/tmp/decompiled` 6467 个 .java | 协议对应 |
| **Paper patch 源码** | `reference/paper-src/Paper` 1150 个 .java | 参考实现 |
| 反编译器 | `reference/tools/{vineflower,cfr}.jar` | 可再反编译 |
| 现有模组加载器 | `java/rt/src/com/mcchajian/rt/mod/**` | 服务端侧兼容层 |
| 现有 Mixin 转换器 | `mixin-transform` 交付过 | **已有 ASM 变换基础设施** |

## 三、架构设计（分三层）

### 层 1：客户端启动注入（Launcher / Agent）
```
玩家启动: java -javaagent:AstriumClient.jar -jar 1.21.11.jar
  或:      AstriumLauncher (类似 Fabric Loader 的 launcher)
```
- **Java agent**（`premain`）→ 在 `net.minecraft.client.main.Main` 之前注入
- **ASM ClassFileTransformer** 变换客户端类
- **必须兼容官方启动器 / 第三方启动器**（不修改 jar 文件本身 → 用 agent 更安全）

### 层 2：变换管线（Mixin 等价物）
**已有基础**：`mixin-transform` 交付过 ASM 变换器
需要扩展：
| 能力 | 说明 |
| --- | --- |
| `@Inject` | 在方法头/尾/调用点插入 |
| `@ModifyVariable` | 修改变量 |
| `@Redirect` | 重定向方法调用 |
| `@Overwrite` | 完全替换（谨慎）|
| **客户端专用目标** | `Minecraft`/`GameRenderer`/`Gui`/`Screen`/`EntityRenderDispatcher`/`ClientPacketListener` |
| **混淆映射** | 用 `client.txt` 把 named 目标映射到 obf 名 |

**关键**：Mojang 的客户端是**混淆的**，但 `client.txt` 提供了完整映射 → **可以按 named 名写注入点，运行时按映射表解析**（这正是 Fabric 的做法）

### 层 3：客户端 API 面（模组开发者用的接口）
对标 **Fabric API** 的客户端部分：

| Fabric API 模块 | 我们的对应 |
| --- | --- |
| `fabric-rendering-v1` | `AstriumClient.Render` —— HUD/世界渲染回调 |
| `fabric-screen-api-v1` | `AstriumClient.Screen` —— 屏幕/菜单注册 |
| `fabric-key-binding-api-v1` | `AstriumClient.Input` —— 按键绑定 |
| `fabric-resource-loader-v0` | `AstriumClient.Resources` —— 资源包注入 |
| `fabric-networking-api-v1` | `AstriumClient.Networking` —— 自定义包 |
| `fabric-lifecycle-events-v1` | `AstriumClient.Events` —— 客户端 tick/join/disconnect |
| `fabric-client-tags-api-v1` | `AstriumClient.Tags` |
| `fabric-item-api-v1` | `AstriumClient.Item` —— 物品渲染/模型 |
| `fabric-object-builder-api-v1` | `AstriumClient.BlockEntityRenderer` |
| `fabric-particles-v1` | `AstriumClient.Particles` |

## 四、实施路线（分阶段，每阶段可验收）

### 阶段 0：**勘察 + 可行性验证**（必须先做）
1. **读客户端源码**找注入点：
   - `Minecraft.runTick` / `Minecraft.tick`
   - `Gui.render`（HUD）
   - `GameRenderer.render`
   - `ClientPacketListener.handleXxx`（收包钩子）
   - `Screen.init/render`
   - `KeyMapping`
2. **验证 ASM 变换可行**：对某个简单目标（如 `Gui.render`）做一个 `@Inject` 变换 → **客户端能启动且不崩**
3. **验证混淆映射解析**：`client.txt` → 按 named 找 obf 名
4. **产出**：`docs/AstriumClient-勘察报告.md`

### 阶段 1：**最小可用注入**
- Java agent + ASM transformer
- **一个真实可用的注入**：如 HUD 上叠加一行文字
- **真实客户端启动 + 截图证明**
- 产出：`AstriumClient` 最小可运行版本

### 阶段 2：**变换管线完整化**
- `@Inject`/`@ModifyVariable`/`@Redirect`
- 混淆映射
- 多模组共存（变换按优先级串联）
- 产出：管线 + 单元测试

### 阶段 3：**API 面**
- 按 Fabric API 模块对标实现
- 至少 **5 个模块真实可用**（Render/Screen/Input/Events/Networking）
- 产出：API + 示例模组

### 阶段 4：**与服务端联动**
- 自定义包（`custom_payload`）
- 服务端下发 → 客户端渲染
- 产出：端到端示例

### 阶段 5：**模组分发/加载**
- 模组 jar 格式（`astrium.mod.json`，对标 `fabric.mod.json`）
- jar-in-jar
- 依赖解析
- 产出：加载器

## 五、明确否决（要写清理由，不是遗漏）

| 项 | 理由 |
| --- | --- |
| 完整 Mixin 语法兼容（`@At` 全部 `Shift`/`Slice`/`LocalCapture`）| 月级工作量 |
| Forge 的 `@SubscribeEvent` 客户端事件总线兼容 | 需完整 Forge ModLauncher |
| 客户端模组访问服务端私有 API | 架构不允许 |
| 反混淆完整性（所有类名/字段全还原）| 只需注入点命名，不需全还原 |
| 修改 Mojang 官方 jar 文件本身 | 用 agent 更安全，兼容官方启动器 |
| 跨版本客户端兼容（1.20/1.21 都支持）| 映射表逐版本不同 |

## 六、验收标准

1. **真实 MC 1.21.11 客户端能启动**（`--quickPlayMultiplayer` 进我们的服）
2. **至少 1 个真实注入生效**（截图证明）
3. **至少 5 个 API 模块可用**（有示例模组）
4. **客户端帧率不掉**（对比无注入 vs 有注入的 FPS）
5. **多模组共存**（2+ 模组同时注入不冲突）
6. **与服务端联动**（自定义包来回）
7. **明确否决清单**（有理由）

## 七、风险

| 风险 | 缓解 |
| --- | --- |
| 客户端混淆导致注入点错误 | 用 `client.txt` 映射 + 反编译源码确认 |
| 注入导致客户端崩溃 | 每次变换后**真机启动验证** |
| 与其它客户端模组冲突 | 变换优先级 + 冲突检测 |
| 官方启动器的安全检查 | 用 agent（不改 jar 文件）|
| 客户端源码反编译不完整（6262/6622 有警告）| 关键类逐个确认 |
