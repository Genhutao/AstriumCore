# AstriumClient 1.21.11 模组加载器共装验收

## 安装与启动

保留所选加载器原有的启动配置，在启动器的 **JVM 参数**中添加以下两项。把示例路径换成自己的绝对路径；如果路径含空格，保留引号。

```text
-javaagent:"J:\MC-chajian\dist\agent.jar" -Dastrium.mods.dir="J:\MC-chajian\my-astrium-mods"
```

使用 Forge 或 NeoForge 的 1.21.11 安装器生成的游戏归档时，再添加 `-Dastrium.minecraft.version=1.21.11`。原版可以按官方客户端 JAR 自动识别版本。Astrium 的插件放在 `-Dastrium.mods.dir` 指定的独立目录；不要把 agent JAR 或 Astrium 插件放入 Fabric、Forge 或 NeoForge 的 `mods` 目录，也不要重复添加 `-javaagent`。

## 修复与结果

旧发布包在 Fabric 测试中于 `premain` 提前用混淆名绑定网络类，被回归断言拒绝；已经有 Fabric 修复的旧候选仍只认识混淆名和 intermediary，无法在实际 Forge、NeoForge 的 Mojang 命名游戏类上命中钩子。新候选按启动路径和定义游戏类的加载器选择映射，managed 分支延迟到客户端启动钩子再完成反射绑定。三套路径共用 premain 所在的 Astrium API、事件及插件注册表，不在游戏加载器中复制 agent 或引入第二份公共 ASM。

工作区[发布包](<../dist/agent.jar>) SHA-256：`5001f9d933b79950e90d6f58135ae5f5d63a3fdee06c5a5459fce095ac1a3e65`。发布时直接采用通过下列验收的同一份二进制，没有重新打包。[发布指纹、旧包归档及证据索引](<../build/tmp/astriumclient/coexistence-round23/local-release-01/result.json>) · [当前源码重建与 82 个归档条目的逐项比对](<../build/tmp/astriumclient/coexistence-round23/source-parity-named-01/result.json>)。

| 环境 | 实测范围 | 证据 |
| --- | --- | --- |
| Fabric Loader 0.18.4（intermediary） | 正式 Knot 启动、测试模组 preLaunch 和真实 Mixin、11 个钩子、共享 API、Knot 键事件和本地包往返；探针主动调用回调，不打开窗口 | [旧包失败日志](<../build/tmp/astriumclient/coexistence-round23/fabric-published-01/production-fabric-test.log#L9-L31>) · [新候选结果](<../build/tmp/astriumclient/coexistence-round23/fabric-named-01/result.json>) · [新候选日志](<../build/tmp/astriumclient/coexistence-round23/fabric-named-01/production-fabric-test.log>) |
| Minecraft Forge 61.2.4（Mojang 命名） | `ForgeBootstrap → ModLauncher 10.2.6 → TRANSFORMER/minecraft`；无代理基线通过，旧候选命中 0 个钩子，新候选在 6 个类的定义字节中命中全部 11 个。前窗口探针提前驱动 FML 模组构造，另一轮保留实际注入指令但省略原方法体，核对启动、Tick、键位回调各 1 次，以及 12 字节本地负载往返 | [基线](<../build/tmp/astriumclient/coexistence-round23/forge/baseline-1xp64tfy/bootstrap.log#L24-L43>) · [旧候选](<../build/tmp/astriumclient/coexistence-round23/forge/candidate-9zgbj021/bootstrap.log#L31-L53>) · [11 个钩子](<../build/tmp/astriumclient/coexistence-round23/forge/candidate-5dvmscy1/bootstrap.log#L31-L70>) · [回调与负载](<../build/tmp/astriumclient/coexistence-round23/forge/driven-wcix9haz/bootstrap.log#L70-L89>) |
| NeoForge 21.11.48（Mojang 命名） | `net.neoforged.fml.startup.Client → FML 10.0.36 → TransformingClassLoader/minecraft`；正式 FML 构造测试模组并发出 `FMLConstructModEvent`。最终自动复测要求无代理基线和旧候选各命中 0 个钩子，新候选恰好命中 11 个，并核对三项 Astrium API 类身份与模块可读性。独立执行探针在渲染前主动调用钩子，验证启动、Tick、真实游戏 `KeyEvent` 和 12 字节本地负载回调，不额外开放游戏模块包。四组均在指定检查点主动退出（Java `73`，测试器 `0`） | [无代理基线](<../build/tmp/astriumclient/coexistence-round23/neoforge/baseline-6zifd3j9/production-client.log>) · [旧候选 0 个钩子](<../build/tmp/astriumclient/coexistence-round23/neoforge/original-u5jfwq0v/production-client.log>) · [新候选 11 个钩子](<../build/tmp/astriumclient/coexistence-round23/neoforge/named-4n52gpeo/production-client.log>) · [回调与负载](<../build/tmp/astriumclient/coexistence-round23/neoforge/driven-pujw4341/production-client.log>) |
| Mojang 原版 1.21.11（混淆名） | 保留官方 JAR 签名校验，自动识别版本；加载 6 个官方目标类，命中 11 个钩子。探针主动调用启动、Tick、连接、断开和键位钩子，用原版编解码器完成 12 字节本地负载往返 | [原版回归](<../build/tmp/astriumclient/coexistence-round23/vanilla-named-04/result.json>) · [原版日志](<../build/tmp/astriumclient/coexistence-round23/vanilla-named-04/vanilla-test.log#L1-L41>) |
| Astrium 独立前置、官方客户端归档 | 独立模组的依赖顺序、隔离类加载、嵌套库资源、Tick 回调、缺失依赖和错误入口拒收、嵌套 JAR 清理均通过。53 个官方客户端的生命周期转换通过；Java 8/25 用同一候选实际执行 premain 并自动识别 1.12.2/26.4 | [独立前置](<../build/tmp/astriumclient/coexistence-round23/mods-named-01/result.json>) · [53 版日志](<../build/tmp/astriumclient/coexistence-round23/releases-named-retest-01.log#L209-L214>) · [打包及运行时结果](<../build/tmp/astriumclient/coexistence-round23/package-named-01/result.json>) |

这些是固定版本的无 GUI 验收，不等同于带窗口的正常游戏循环、在线登录、加载器联机频道协商、双向回声或 HUD 实际渲染。不能据此宣称其他版本的 Forge/NeoForge/Fabric 或不同加载器混装兼容。

## 复现

使用 Java 21 JDK 和仓库中已按官方元数据校验的 1.21.11 客户端制品。测试在独立目录启动并在图形入口前停止；不会复用玩家的正式配置目录。

```powershell
$batch = 'build/tmp/astriumclient/coexistence-round23'
$agent = "$batch/candidate-named-01/agent.jar"
$java = 'F:/JDK21/jdk-21.0.3+9/bin/java.exe'
python -B tests/astrium-fabric/run.py --java $java test --agent $agent --output "$batch/fabric-retest"
python -B tests/astrium-fabric/run.py --java $java test-vanilla --agent $agent --output "$batch/vanilla-retest"
python -B tests/astrium-mods/run.py --java $java --agent $agent --output "$batch/mods-retest"
# 使用上一轮已安装的隔离副本；新安装步骤见文末 Forge 复现说明。
python -B tests/astrium-forge/run.py boot --java $java --stage "$batch/forge/install-zr9w6axa" --agent $agent --expect-hooks 11 --drive
# NeoForge 使用验收时固定指纹的候选包；首次运行需先执行同一脚本的 stage 子命令。
python -B tests/astrium-neoforge/run.py --java $java named
python -B tests/astrium-neoforge/run.py --java $java driven
```

加载器验收入口：[Fabric 测试器](<../tests/astrium-fabric/run.py>) · [Forge 安装、复现及制品指纹](<../tests/astrium-forge/README.md>) · [NeoForge 安装、复现及制品指纹](<../tests/astrium-neoforge/README.md>)。Mojang 命名方法和编解码器的制品对照：[Forge 方法签名](<../build/tmp/astriumclient/coexistence-round23/named-forge-bindings-01.javap>) · [Forge 自定义包编解码器](<../build/tmp/astriumclient/coexistence-round23/forge-payload-codecs-01.javap>) · [NeoForge 查找顺序](<../build/tmp/astriumclient/coexistence-round23/neo-payload-codecs-01.javap#L392-L418>)。
