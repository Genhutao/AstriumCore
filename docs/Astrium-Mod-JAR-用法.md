# AstriumClient 模组 JAR 用法

## 构建和启动

在仓库根目录用 JDK 21+、Python 3 和 ASM core JAR 构建 agent。此命令使用仓库环境里的 ASM，按需替换 `--asm` 路径。

```sh
python java/client/build-agent.py --asm _env/apache-maven-3.10.2/lib/asm-9.11.1.jar --output dist/agent.jar
```

将客户端模组放入同一个目录。在官方或第三方启动器的 **JVM 参数**中添加下面两项，替换为实际路径。路径含空格时，将对应的整个 JVM 参数放在一对双引号内。

```text
-javaagent:/path/to/agent.jar
-Dastrium.mods.dir=/path/to/client-mods
```

`astrium.mods.dir` 为非空时启用外部模组模式。加载器扫描指定目录直属的 `.jar` 文件，显式指定空目录会加载零个模组。未设置该属性或值全为空白时，沿用内置 ExampleMod。也可在此模式下用 `-Dastrium.example=off` 关闭 ExampleMod。

同一份前置可在 Java 8 及以上加载，并根据 Mojang 客户端 JAR 的长度和 SHA-1 选择版本映射。1.12.2 至 26.4 共 53 个正式版均提供 `Events.onClientStart` 和 `Events.onClientTick`。启动回调在首个 tick 之前运行，此时资源加载可能仍在进行。1.21.11 还提供连接事件、自定义负载、按键和 HUD。模组可通过 `ClientVersion.current().supports(...)` 检查需要的功能。以 Java 8 启动的版本需要把外部模组和依赖编译到相应的 Java 版本，例如 `javac --release 8`。 [多版本验收](../tools/minecraft-versions/README.md)

## 编写模组

将 UTF-8 编码的 `astrium.mod.json` 放在 JAR 根目录。`id`、`version` 和 `entrypoint` 必填，`depends` 和 `jars` 可省略。

```json
{
  "id": "client_greeter",
  "version": "1.0.0",
  "entrypoint": "demo.ClientGreeter"
}
```

入口类位于本模组 JAR 中，须为带公开无参构造器的公开具体类，并实现 `astrium.ClientMod`。`onInitializeClient` 在游戏主类运行前执行一次，适合注册现有 Astrium API 回调。实际客户端加入服务器后，下面的示例通过 `Events.onJoin` 输出消息。

`Events`、`Input` 和 `Networking` 的模组回调使用注册模组的线程上下文类加载器。即使回调实现来自依赖 JAR，`ServiceLoader.load(...)` 和采用当前线程上下文的库也可在回调内访问注册模组的资源。回调结束后恢复原有上下文。

```java
package demo;

import astrium.ClientMod;
import astrium.Events;

public final class ClientGreeter implements ClientMod {
    @Override
    public void onInitializeClient() {
        Events.onJoin(() -> System.out.println("Hello from ClientGreeter"));
    }
}
```

以下示例假定当前目录有 `ClientGreeter.java` 和 `astrium.mod.json`。将构建出的 `client-greeter.jar` 放入外部模组目录，`agent.jar` 由 JVM 参数引用。

```sh
javac --release 21 -encoding UTF-8 -cp dist/agent.jar -d mod-classes ClientGreeter.java
jar --create --file client-greeter.jar -C mod-classes . astrium.mod.json
```

## 依赖和嵌套 JAR

- `id` 以小写英文字母开头，后续可用小写字母、数字、`_`、`-`，长度最长 64 字符。`version` 以字母或数字开头，后续可再用 `.`, `+`, `_`, `-`。
- 用 `"depends": {"client_greeter": "1.0.0"}` 声明必需模组和精确版本。`"*"` 接受任意版本。所有 ID 在顶层和嵌套模组之间全局唯一。解析按依赖拓扑执行，同一时刻可初始化的模组按 ID 字典序选取。
- 用 `"jars": ["META-INF/jars/helper.jar"]` 声明打包在当前 JAR 内的文件。嵌套路径是用 `/` 分隔的相对 JAR 条目名。含 `astrium.mod.json` 的嵌套 JAR 是独立模组，容器可用 `depends` 声明对它的依赖。无元数据的嵌套 JAR 是容器私有类路径的一部分。嵌套模组可继续声明自己的 `jars`。
- 类和资源优先从宿主加载，再按当前模组 JAR、声明顺序中的私有库、按 ID 排序的依赖链查找。入口类必须来自当前模组自己的 JAR。由 `depends` 和 `jars` 显式建模依赖，加载器会拒绝 `Manifest Class-Path` 与 JAR index。
- 嵌套 JAR 在 `java.io.tmpdir` 中使用专属临时目录。正常 JVM 退出时关闭类加载器后删除提取文件。发现、解析或初始化失败时立即执行同样的清理。进程被强制杀死时 JVM 无法执行关闭钩子。

坏 JAR、无效元数据、重复 ID、缺依赖、版本不匹配、依赖环、入口无效或初始化异常会让 agent 启动失败，Java 进程以非零状态退出。元数据、依赖图及入口签名在执行任何模组初始化前检查。初始化按顺序执行，一旦抛错，依赖者和后续模组都不会启动。此前入口产生的外部副作用由相应模组自行管理。

## 客户端与服务端插件通信

外部 AstriumClient 模组可以用 `Networking.registerReceiver` 接收自定义负载，用 `Networking.sendToServerChecked` 发送字节数组。与 Bukkit 插件通道通信时，在 PLAY 会话中发送以 NUL 分隔的 `minecraft:register` 通道名，然后发送业务负载。服务端插件用 Bukkit `Messenger` 注册通道，并用 `Player.sendPluginMessage` 回复。

官方 1.21.11 客户端分别连接 AstriumCore、Paper 和 CraftBukkit，三端均通过实网回声测试。测试负载含 `00` 和 `FF`，原始帧、Bukkit 主线程回调、客户端渲染线程回调及接收后的 Tick 均可复核。[回声验收入口](../tests/astrium-echo/README.md) · [AstriumCore](../build/tmp/astriumclient/echo/live-1/ours/echo-verification.json) · [Paper](../build/tmp/astriumclient/echo/live-1/paper/echo-verification.json) · [CraftBukkit](../build/tmp/astriumclient/echo/live-1/bukkit/echo-verification.json)

## 运行独立测试

```sh
python scripts/test-astrium-mods.py --asm _env/apache-maven-3.10.2/lib/asm-9.11.1.jar
```

测试在临时目录中编译和运行真实的 agent 和模组 JAR。测试进程的类路径只包含启动夹具。agent 转换与 Minecraft 1.21.11 tick 注入点同名同签名的夹具方法，由该方法触发两个模组注册的 tick 回调，验证共存、类共享和嵌套库资源访问。测试还覆盖嵌套独立模组、依赖缺失、版本不匹配、环、重复 ID、入口失败、产物清理及 ExampleMod 默认行为。

[构建脚本](../java/client/build-agent.py) · [入口 API](../java/client/astrium/ClientMod.java) · [测试脚本](../scripts/test-astrium-mods.py)
