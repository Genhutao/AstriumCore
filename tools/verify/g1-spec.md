# G1 自动验收规格（P0 门禁）

> 依据：`docs/contracts/bridge-abi-v1.md` §6
> 验收脚本：`scripts/verify-g1.ps1`
> 产物：`build/native/msvc-x64-debug/mcchajian_host.exe`

## 1. 运行方式

```powershell
# 完整流程（ensure-bom -> build-java-rt(若存在) -> build-native -> 运行 -> 断言）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-g1.ps1

# 只验证已有产物，不重新构建
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-g1.ps1 -SkipBuild

# 可调参数
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-g1.ps1 `
    -Ticks 40 -TimeoutSec 60 -MaxElapsedSec 30
```

退出码：**0 = PASS**，**1 = FAIL**（任一断言/门禁失败）。

### 运行前置（脚本已自动处理）

- **JAVA_HOME / jvm.dll**：宿主与桥在**加载期**需要 `jvm.dll`（位于 `<JDK>\bin\server`，默认不在 PATH 上，否则报 `0xC0000135 STATUS_DLL_NOT_FOUND`）。脚本优先用现成 `JAVA_HOME`，否则 dot-source `scripts/env.ps1` 取得 JDK，并把 `<JDK>\bin\server`、`<JDK>\bin` 前置到 PATH；解析失败时打印风险提示。
- **子进程工作目录 = 仓库根**：宿主默认 classpath 为相对路径 `java/rt/build/classes;java/demo/build/classes`，脚本以仓库根为 exe 的 CWD，避免 `ClassNotFoundException`。
- `bash scripts/ensure-bom.sh` 容错，Java 构建脚本缺失时跳过。Java 构建脚本返回非零，或 native 构建脚本缺失、返回非零，均在宿主启动前退出 1，并打印失败步骤和构建日志尾部。`-SkipBuild` 显式跳过整个构建阶段。

## 2. 判据表

脚本先执行构建，再运行 `mcchajian_host.exe 40 --fast`（超时 60s），
对 **stdout+stderr 合并文本** 逐条做正则断言（大小写敏感），并检查退出码与耗时。表中的六项数值正则均追加 `(?=\s|$)`，要求数值后接空白或输出结尾。

| # | 名称 | 正则 / 条件 | 含义（§6） |
| --- | --- | --- | --- |
| 1 | bridge abi        | `\[host\] bridge abi=1`      | ABI 版本一致（宿主侧读为 1） |
| 2 | jvm created       | `\[host\] jvm created`       | C++ 成功创建并启动 JVM |
| 3 | plugin loaded     | `\[java\] plugin=\S+`        | Java 侧加载插件并报告类名 |
| 4 | plugin ticks      | `pluginTicks=40`             | 插件收到 40 次 tick（=Ticks） |
| 5 | native read ticks | `nativeReadTicks=39`         | 插件经 JNI 读到 `tick_index` = N-1 |
| 6 | unsafe ticks      | `unsafeTicks=39`             | 通过 Unsafe 直读桥内存，值 = N-1 |
| 7 | host ticks        | `\[host\] ticks=40`          | 宿主完成 40 拍（=Ticks） |
| 8 | commands drained  | `commands_drained=2`         | 宿主消费了 Java 提交的命令 |
| 9 | G1-OK             | `G1-OK`                      | 收尾成功标记 |

**门禁（非 9 条断言，但同为 PASS 必要条件）**

| 门禁 | 条件 |
| --- | --- |
| exit code | 进程退出码 = 0 |
| elapsed   | 进程总耗时 < 30s（`-MaxElapsedSec`），且未超时（`-TimeoutSec`，默认 60s） |

> 全部 9 条命中 **且** 两道门禁通过 → 打印 `RESULT: PASS (9/9, X.Xs)`，exit 0；
> 否则打印 `RESULT: FAIL (m/9, X.Xs)`、未命中项明细、构建日志尾部 20 行、宿主输出尾部 40 行，exit 1。

### 输出样例（PASS）

```
[G1] 1/9 bridge abi            PASS
[G1] 2/9 jvm created           PASS
[G1] 3/9 plugin loaded         PASS
[G1] 4/9 plugin ticks          PASS
[G1] 5/9 native read ticks     PASS
[G1] 6/9 unsafe ticks          PASS
[G1] 7/9 host ticks            PASS
[G1] 8/9 commands drained      PASS
[G1] 9/9 G1-OK                 PASS
[G1] gate exit code            PASS
[G1] gate elapsed              PASS (1.2s < 30s)
[G1] RESULT: PASS (9/9, 1.2s)
```

### 输出样例（FAIL，实现未就绪）

```
[G1] build: build-native exit=1
[G1] run: host exe NOT FOUND -> build\native\msvc-x64-debug\mcchajian_host.exe
[G1] 1/9 bridge abi            FAIL
...
[G1] RESULT: FAIL (0/9, 0.0s)
[G1] --- FAIL DETAILS ---
[G1] missing artifact: build\native\msvc-x64-debug\mcchajian_host.exe
[G1] MISS  bridge abi  (regex: \[host\] bridge abi=1)
...
[G1] --- last 20 lines of build output ---
[G1] | ...
```

## 3. 失败排查手册

按“症状 → 定位 → 修复”排查。先看脚本末尾“构建日志尾部”和“宿主输出尾部 40 行”。

### 3.1 Java 类未编译（plugin loaded / pluginTicks 缺失）

- **症状**：`plugin loaded` 或 `plugin ticks` 未命中；宿主日志出现 `ClassNotFoundException` / `NoClassDefFoundError`。
- **定位**：确认 class/jar 已生成（如 `java/rt/build`、`java/demo/build` 下存在 `com/mcchajian/rt/*.class`）；`scripts/build-java-rt.ps1` 是否成功、`javac`/`jar` 是否在 PATH 或 `JAVA_HOME`。
- **修复**：先单独运行 `powershell -NoProfile -File scripts/build-java-rt.ps1` 直到 exit 0；确认编译输出目录与宿主 `-Djava.class.path` / classpath 一致。

### 3.2 RegisterNatives 签名不符（native read ticks / unsafe ticks 缺失，或 JVM 崩溃/异常）

- **症状**：`nativeReadTicks` 或 `unsafeTicks` 未命中；Java 抛 `UnsatisfiedLinkError`，或宿主 `RegisterNatives` 返回非 0。
- **定位**：比对 `docs/contracts/bridge-abi-v1.md` §4：`abiVersion()I`、`readTicks()J`、`submit(JJJ)J` 的名称与签名必须逐字节一致；JNI 导出名/`RegisterNatives` 描述符（`()I`/`()J`/`(JJJ)J`）不得错位；包名 `com.mcchajian.rt.NativeBridge` 必须匹配。
- **修复**：修正签名或 `JNINativeMethod` 表；用 `javap -s` 打印实际签名与 C++ 侧对照。

### 3.3 ring 偏移错（unsafeTicks / nativeReadTicks 数值不对或 commands_drained 缺失）

- **症状**：断言“命中但值错误”通常表现为 FAIL（例如 `nativeReadTicks=39` 未命中，实际为 0 或其他值）；`commands_drained=2` 未命中。
- **定位**：对照 §1 头部偏移表（`tick_index`=16、`commands_pushed`=32、`commands_consumed`=40、`ring_offset`=72、`ring_capacity`=64、记录 32B）与 §2 记录格式；`abi.h` 结构体布局/`offsetof` 是否与文档一致；`seq & (capacity-1)` 取模是否正确。
- **修复**：以 `native/include/mcchajian/bridge/abi.h` 为唯一权威修正偏移/结构体；确认 `sizeof(mc_command)==32`、容量为 2 的幂。

### 3.4 插件类名不符（plugin loaded 缺失 / `[java] plugin=` 不出现）

- **症状**：`\[java\] plugin=\S+` 未命中；日志提示找不到插件实现类。
- **定位**：核对 `Bootstrap.start()` 中实例化的插件完整类名，是否存在于 classpath；`McPlugin` 实现是否 `public` 且有无参构造。
- **修复**：统一插件类名（或加入 classpath）；确保 `name()` 返回非空，宿主/Java 打印 `[java] plugin=<name>`。

### 3.5 Unsafe 不可用（unsafeTicks 缺失或抛异常）

- **症状**：`unsafeTicks` 未命中；Java 侧 `sun.misc.Unsafe` 获取字段失败（`theUnsafe`）或 `getLong` 越界。
- **定位**：确认 JDK 允许反射获取 `Unsafe.theUnsafe`；运行时未加 `--illegal-access` 限制导致失败；确认用 `getLong(baseAddress + offset)` 且地址有效。
- **修复**：通过反射读取 `theUnsafe`；核对基址与偏移；必要时改用契约允许的 JNI 下行（`readTicks()`）作为对照。

### 3.6 进程无输出（所有断言缺失 / tail 为空）

- **症状**：`host output` 尾部为 `<no output>` 或仅少量行；exit code 非 0 或超时。
- **定位**：先 `-SkipBuild` 单独运行 exe 看是否立即崩溃；检查是否缺少 DLL（`mcchajian_bridge.dll`、`jvm.dll`）、`JAVA_HOME` 未设置、参数 `--fast` 未被识别导致提前 `usage` 退出。
- **修复**：确认 `build/native/msvc-x64-debug` 下 `mcchajian_host.exe` 与 `mcchajian_bridge.dll` 同时存在；设置 `JAVA_HOME`；核对 exe 的参数契约（`<ticks> --fast`）。

### 3.7 构建失败 / 产物缺失

- **症状**：`build: build-native exit=1`；`missing artifact: build\native\...\mcchajian_host.exe`。
- **定位**：看脚本打印的“构建日志尾部 20 行”，常见为缺少头文件（`abi.h`/`natives.h`）、未安装 JNI、CMake/Ninja 环境未注入。
- **修复**：`powershell -NoProfile -File scripts/check-cpp-env.ps1` 自检；单独 `powershell -NoProfile -File scripts/build-native.ps1` 直到 exit 0。

## 4. 已知限制

- 断言对 **stdout+stderr 合并文本** 检索；不支持跨行拆分匹配。
- `commands_drained=2` 与 `G1-OK` 为固定期望值（`commands = ticks/20`）；若契约变更（命令条数/收尾标记），需同步修改 `scripts/verify-g1.ps1` 的 `$checks` 表。
- 脚本只验证端到端行为输出（G1 行为门禁），不校验收敛后的字节级内存布局。
- `jvm.dll` 的 PATH 注入依赖 `JAVA_HOME`（或 `scripts/env.ps1` 的 JDK 映射）；若目标机 JDK 不在 `env.ps1` 映射中，需先导出 `JAVA_HOME`。
- 构建日志/宿主输出尾部截断为固定行数（20/40 行），完整日志请直接查看构建目录或单独运行 exe。

## 5. 实测证据（2026-12-09，实现已就绪）

`powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-g1.ps1` 实际运行结果：

```
[G1] build: build-java-rt exit=0
[G1] build: build-native exit=0
[G1] env: JAVA_HOME=F:\JDK21\jdk-21.0.3+9 (bin\server on PATH)
[G1] 1/9 bridge abi           PASS
[G1] 2/9 jvm created          PASS
[G1] 3/9 plugin loaded        PASS
[G1] 4/9 plugin ticks         PASS
[G1] 5/9 native read ticks    PASS
[G1] 6/9 unsafe ticks         PASS
[G1] 7/9 host ticks           PASS
[G1] 8/9 commands drained     PASS
[G1] 9/9 G1-OK                PASS
[G1] gate exit code      PASS
[G1] gate elapsed        PASS (0.1s < 30s)
[G1] RESULT: PASS (9/9, 0.1s)
```

宿主原始输出（仓库根、`JAVA_HOME` 已设）：

```
[host] bridge abi=1 base=0x209F9F20000 bytes=65664
[host] jvm created
[java] abi=1 base=0x209f9f20000
[java] plugin=DemoPlugin
[java] demo tick=0
[java] demo tick=10
[host] cmd op=1 tick=19 seq=0
[java] demo tick=20
[java] demo tick=30
[java] pluginTicks=40 nativeReadTicks=39 unsafeTicks=39 commands=2
[host] cmd op=1 tick=39 seq=1
[host] ticks=40 events_pushed=40 commands_drained=2
G1-OK
```
