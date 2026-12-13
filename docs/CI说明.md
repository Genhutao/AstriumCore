# CI 说明（本地 / GitHub Actions）

> 状态：**配置就绪、待推仓库**。
> 仓库根 `J:\MC-chajian` 不是 git 仓库，所以 `.github/workflows/ci.yml` 从未在 GitHub runner 上实际运行过；
> 本地等价流水 `scripts/ci-local.ps1` 现在覆盖 **13 步**全量门禁，并支持 **两档**（`-Tier fast|full`）；
> 默认 `full` 串行行为与旧版一致（`CI RESULT: PASS (13/13, …)`），`fast` 为日常短回路（< 30s）。
> `-Jobs N` 参数保留但并行已搁置（`-Jobs>=2` 回退串行）；分档用法与并行搁置原因见 **§1.5**。
> 推仓库后第一次运行请按 §10 的顺序核对。

---

## 1. 一分钟上手（本地）

```powershell
# 在仓库根（J:\MC-chajian）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\ci-local.ps1
```

正常输出末尾两行：

```
  总耗时 29.3s
============================================================
CI RESULT: PASS (6/6, 29.3s)
```

退出码：`0` = PASS，`1` = 某步 FAIL，`2` = 参数错误。CI 直接看退出码，脚本末行的
`CI RESULT: ...` 只是人读的契约（也便于 `grep`）。

常用变体：

```powershell
# 只跑前 3 步（改 C++ 时的短回路）
powershell ... -File scripts\ci-local.ps1 -Only bom,env,native

# 只跑 Java 侧（已有 native 产物）
powershell ... -File scripts\ci-local.ps1 -Only g1,api,g2

# 跳过需要 JDK 运行时的步骤（g1/api/g2）
powershell ... -File scripts\ci-local.ps1 -SkipJava

# native 步追加 ctest
powershell ... -File scripts\ci-local.ps1 -RunTests

# 单步超时放宽到 30 分钟（默认 900s，0 = 不限）
powershell ... -File scripts\ci-local.ps1 -TimeoutSec 1800
```

---

## 1.5 两档（-Tier）与 -Jobs（并行已搁置）

### 档位 `-Tier fast|full`（默认 full）

| 档位 | 步骤 | 用途 / 目标 |
|---|---|---|
| `full`（默认） | 全部 13 步：bom,env,native,g1,api,g2,g3a,p3a,p3b,p3c,p4a,p4b,p5a | 提交前 / CI 全量门禁；**行为与旧版一致（串行）** |
| `fast` | bom → env → native → g1 → g3a（5 步） | 改 C++ / 宿主时的短回路；实测约 17s（< 30s） |

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\ci-local.ps1 -Tier fast
```

### `-Jobs N`：默认 1（串行）；N≥2 为实验性开关，本轮回退串行

`-Jobs` 参数保留，默认 `1`。当 `-Jobs >= 2` 时，脚本会打印一行
`[ci] jobs>=2 属实验性，本轮回退串行`，然后**直接按 13 步串行执行**（不做真并行）。

```powershell
# 目前等价于默认串行（仅多一行实验性提示）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\ci-local.ps1 -Tier full -Jobs 4
```

### 为什么并行搁置（本轮不启用）

lane 并行的设想是：lane0 = `api→g2→p3a→p3b→p3c`（生成类串行）、lane1 = `g1→g3a`、
lane2/3/4 = `p4a/p4b/p5a`。实测（`-Tier full -Jobs 4`）暴露两个**架构性冲突**：

1. **生成物写冲突**：`gen-registry.ps1 -Verify` 会写
   `native/gen/block_registry.gen.cpp` 与 `java/rt/src/com/mcchajian/rt/BlockRegistry.java`；
   `gen-api.ps1` 会写 `tools/codegen/{out,gen-api,gen-api-classes,api-index.json}`。
   而 `p4a/p4b/p5a` 内部**嵌套回归**会再次调用 `p3a/p3b/p3c`（进而 `gen-registry -Verify`）。
   于是 lane0 与 lane2/3/4 会**同时写同一批生成文件** → 互相截断/污染、diff 校验失败。
2. **微基准对并发敏感**：`verify-p4a.ps1` 的 `store-bench` 断言 `ns_per_op <= 10`，
   在多 lane 并发（其它 lane 同时跑宿主 / 加载 262144 块）时实测会到 `10.3~11.1` → 误判 FAIL。
   由于 `p4b/p5a` 也嵌套跑 `p4a`，它们的回归会连带失败。

**结论**：并行与“嵌套回归 + 生成物写入”在当前既有脚本下**互斥**；为不引入不稳定，本轮回退串行。

### 后续如何真正并行（下一步）

并行要落地，需先给所有 `verify-*.ps1` 增加统一开关 `-NoRegress`（跳过内部嵌套回归），
让“每一步只跑自己的断言、不再重复跑前序门禁”，再：

- 生成类（`api/g2/p3a/p3b/p3c`）放同一串行 lane（独占生成物写权限）；
- 只读门禁（`g1/g3a/p4a/p4b/p5a`）并行，且全部 `-SkipBuild`；
- `p4a` 的 `store-bench` 改用更宽松阈值或单独串行，避免并发误判。

其中“给所有 `verify-*.ps1` 增加 `-NoRegress`”已由 **P7a** 落地：所有 verifier 与
`ci-local.ps1` 均已接入（见 §1.6）；剩下“生成物写权限 + p4a 微基准”仍需单开任务。

### 输出

- 每步打印 lane 标记（`serial` / `gate`…）与耗时；
- 末行固定（`jobs` 为**实际并发度**，当前恒为 1）：

```
CI RESULT: PASS (5/5, 16.6s, jobs=1)      # -Tier fast
CI RESULT: PASS (13/13, 5m27s, jobs=1)    # 默认 / -Jobs>=2（回退串行）
```

---

## 1.6 去嵌套回归（-NoRegress）：为什么去 + 新耗时

### 为什么去嵌套

`p3a/p3b/p3c/p4a/p4b/p5a/p5b/p6a` 这些 verifier 内部会**再次调用前序的 `verify-*.ps1`**
（例如 `p6a` 的回归里跑 `p5b`，`p5b` 又跑 `p5a`，`p5a` 再跑 `p4b`…），形成层层嵌套。
但 `ci-local.ps1` 本身已经**逐项跑过每一个门禁**，这些嵌套属于**纯冗余**：它把

    1 + 2 + 3 + … + n

次门禁重跑叠加成 **O(n²)** 的总执行量，全量 15 步因此要 **15–20 分钟**。

### 怎么去

- 每个 `scripts/verify-*.ps1` 新增 `[switch]$NoRegress`。
- 带 `-NoRegress` 时，**只跳过“调用其它 verify 脚本”那一段**，该步**自身的断言全部照跑**，
  并打印一行 `[<前缀>] regress skipped (-NoRegress)`（前缀沿用脚本既有前缀，如 `[P6a]`）。
- **不带**该开关时，行为与改造前**完全一致**（回归照跑）。
- `scripts/ci-local.ps1` 对所有 verify 步骤统一追加 `-NoRegress`
  （`bom/env/native/api` 等构建步骤不变）。
- **零改动断言**：判据、阈值、基线全部保持原样——被跳过的只是“重复执行的前序门禁”。

> 说明：`verify-g1.ps1` / `verify-g2.ps1` / `verify-g3a.ps1` 自身不调用其它 verifier，
> 因此带 `-NoRegress` 时不会打印 `regress skipped`（无嵌套可跳），行为不变。
> `verify-g2.ps1` 没有 `-SkipBuild` 开关（无构建阶段），单独验证时用 `-NoRegress` 即可。

### 新耗时（实测）

| 档位 | 命令 | 末行 | 墙钟 |
|---|---|---|---|
| `full`（15 步） | `powershell -File scripts\\ci-local.ps1` | `CI RESULT: PASS (15/15, 2m18s, jobs=1)` | **≈ 2m18s**（改前 15–20 分钟） |
| `fast`（5 步） | `powershell -File scripts\\ci-local.ps1 -Tier fast` | `CI RESULT: PASS (5/5, 25.5s, jobs=1)` | **≈ 25.5s** |

单个 verifier 的隔离验证（11 个全部 `RESULT: PASS`）：

```powershell
# 8 个含嵌套的脚本会打印 [<前缀>] regress skipped (-NoRegress)，自身断言照跑
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\\verify-p6a.ps1 -SkipBuild -NoRegress
# → [P6a] regress skipped (-NoRegress)  /  [P6a] RESULT: PASS (7/7, ~3s)
```

---

## 2. 步骤速查（表中为前 6 步；现行 full 档共 15 步）

> 下表是脚本早期的 6 步说明。现行 `full` 档固定顺序为
> `bom → env → native → g1 → api → g2 → g3a → p3a → p3b → p3c → p4a → p4b → p5a`
> （分档 / 并行见 §1.5，完整口径见脚本头注释）。

| # | 步骤名 | 实际调用 | 判定口径 |
|---|---|---|---|
| 1 | `bom` | `bash scripts/ensure-bom.sh` | 退出码 0 且输出 `missing=0`（所有 `.ps1` 都带 UTF-8 BOM） |
| 2 | `env` | `scripts/check-cpp-env.ps1` | 该脚本**不设退出码**，由 `ci-local.ps1` 扫它的 `[FAIL]` 行判定 |
| 3 | `native` | `scripts/build-native.ps1` | 退出码 0（CMake configure + build） |
| 4 | `g1` | `scripts/verify-g1.ps1` | 退出码 0（G1 门禁：9 条断言 + 退出码 + 耗时 < 30s） |
| 5 | `api` | `scripts/gen-api.ps1` | 退出码 0（生成 858 个接口壳，javac 0 error） |
| 6 | `g2` | `scripts/verify-g2.ps1` | 退出码 0（可编译 / 可重复 / 签名一致 / 规模） |

几个容易踩的点：

- **步骤 2 的判定**：`check-cpp-env.ps1` 只打印 `[FAIL]` 不设退出码，所以 `ci-local.ps1`
  自己扫输出。不要以为“它 exit 0 就是通过”。
- **步骤 4 会再构建一次**：`verify-g1.ps1` 内部会调 `build-java-rt.ps1` 与 `build-native.ps1`
  （它需要 `java/rt` + `java/demo` 的 class 才能嵌入 JVM 跑插件）。所以日志里会出现第二次
  native 构建，增量构建通常 1~2 秒，属正常。
- **步骤 3 与 4 的关系**：`ci-local.ps1` 故意**不**传 `-SkipBuild`。传给 `verify-g1.ps1`
  会让它在干净检出（CI 首次跑）时没有 Java class 产物而误报 FAIL。
- `-SkipJava` 只跳过 `g1/api/g2`；`native` 仍需 JDK 的 JNI 头
  （`native/CMakeLists.txt` 里 `find_package(JNI REQUIRED)`）。

---

## 3. 日志、失败处理

- 每步完整日志：`build/ci-logs/NN-<step>.log`（含开始/结束时间、命令行、退出码、stdout、stderr）。
- 汇总：`build/ci-logs/summary.txt`（同一次运行的步骤结果 + `CI RESULT`）。
- 失败时：
  1. 立即停止（后续步骤标记 `SKIP`），
  2. 打印该步**日志尾部 30 行**，
  3. 打印该步的**排查提示**（缺 `cl.exe` / 缺 `jvm.dll` / 缺 `deps-cp.txt` …），
  4. 末行 `CI RESULT: FAIL (第 k 步)`，退出码 1。

子进程输出按原始字节抓取：先按严格 UTF-8 解，失败则回退 GBK。原因是一个流水里既有 UTF-8
（`pwsh` 7 / bash / javac），也有 Windows PowerShell 5.1 写到管道的 ANSI(GBK) 输出。

---

## 4. GitHub Actions：Windows 作业（全量门禁）

```
checkout → setup-java 21 (temurin) → cache(~/.m2 ~/.gradle)
        → 兼容垫片（F: 路径） → ci-local.ps1 -TimeoutSec 1500 → 失败上传 artifact
```

```yaml
- uses: actions/setup-java@v4
  with: { distribution: temurin, java-version: '21' }
- run: pwsh -NoProfile -ExecutionPolicy Bypass -File ./scripts/ci-local.ps1 -TimeoutSec 1500
  shell: pwsh
```

**为什么需要“兼容垫片”步骤**：既有脚本硬编码了本机路径，且本任务不允许改它们：

- `scripts/env.ps1` → `F:\JDK21\jdk-21.0.3+9`
- `scripts/env-cpp.ps1` → `F:\AI-All\OLY\.tools\vsbt`（VS Build Tools）

runner 上既没有 `F:` 盘也没有这两个目录，而 `env-cpp.ps1` 找不到 `vcvarsall.bat` 会直接
`throw`，`build-native.ps1` / `check-cpp-env.ps1` 随之全挂。workflow 用一个 PowerShell 步骤：

1. `subst F:` 把 `$env:RUNNER_TEMP\ci-shim` 挂成虚拟 F: 盘；
2. 建 junction：`F:\JDK21\jdk-21.0.3+9` → `$env:JAVA_HOME`（setup-java 给的 JDK），
   `F:\AI-All\OLY\.tools\vsbt` → `vswhere` 找到的 VS 安装根；
3. 真实路径已存在（本机）时直接短路退出，不影响本地。

于是无需修改任何既有脚本，`ci-local.ps1` 与本地跑的是同一条流水。

---

## 5. GitHub Actions：Linux 作业（native 构建 + G2）

```
checkout → setup-java 21 → apt: g++ cmake ninja-build → cache(~/.m2 ~/.gradle)
        → cmake -S native -B build/native/linux-debug -G Ninja -DCMAKE_CXX_COMPILER=g++
        → mvn dependency:build-classpath（重新解析 Linux 版 deps-cp.txt）
        → javac 编译 ApiGen（生成器）
        → G2 等价断言：生成两次 → SHA-256 比对可重复 → javac 0 error → 规模统计
        → G1 说明（跳过）→ 失败上传 artifact
```

要求与注意点：

- **不改 `native/CMakeLists.txt`**：GCC 分支走它自带的 `else()` 分支（`-Wall -Wextra -Wpedantic`）。
  编译器用命令行变量指定：`-DCMAKE_CXX_COMPILER=g++`。
- **不用 `CMakePresets.json`**：里面的预设叫 `msvc-x64-*`（Windows 口径、`Ninja` 生成器），
  Linux 直接用 `-S/-B/-G Ninja` + 上面的变量即可，避免改预设文件。
- `find_package(JNI REQUIRED)` 由 `JAVA_HOME`（setup-java 提供）满足：`jni.h` 在
  `<JDK>/include`，`libjvm.so` 在 `<JDK>/lib/server`。
- `tools/codegen/deps-cp.txt` 是 **Windows 路径**（`C:\Users\...\.m2\...`，`;` 分隔），
  Linux 上必须用 `tools/codegen/pom.xml` 重新解析一次（`mvn dependency:build-classpath`），
  否则 javac 的 `-cp` 全部指向不存在的路径。该步骤还会逐个校验依赖文件是否存在。

---

## 6. 为什么 Linux 上 G1 会跳过

G1 的门禁脚本 `scripts/verify-g1.ps1`（既有脚本，不允许改）是 Windows 口径的：

| 依赖点 | 现状 | Linux 后果 |
|---|---|---|
| 宿主产物路径 | 硬编码 `build\native\msvc-x64-debug\mcchajian_host.exe` | Linux 产物是 `build/native/linux-debug/mcchajian_host`（无 `.exe`），脚本判定产物缺失 |
| JVM 库 | 检查 `<JDK>\bin\server\jvm.dll` | Linux 是 `<JDK>/lib/server/libjvm.so`，解析失败 → `0xC0000135` 等价风险 |
| classpath | `java/rt/build/classes;java/demo/build/classes`（`;` 分隔） | Linux JVM 用 `:`，需 `--classes a:b` |
| 启动方式 | 用 `ProcessStartInfo` 直接跑 `.exe` | 可直接跑 ELF，但缺少 `LD_LIBRARY_PATH=<JDK>/lib/server` 时 `libjvm.so` 加载失败 |
| 退出码语义 | `0xC0000135` / `0xC000007B` 等 Windows NTSTATUS | Linux 是 signal/负值，提示表不适用 |

而且 Linux runner 上的 PowerShell（pwsh 7）与脚本预期的 PowerShell 5.1 行为（BOM/GBK 注释、
`powershell.exe` 硬编码调用）不完全一致。

所以 Linux 作业只做 **native 构建 + 生成器编译 + G2**，G1 用一个 `::notice::` 步骤显式注明跳过，
避免"绿得不明不白"。

**想在 Linux/WSL 上手工验一把 G1**（不是门禁，只是探索）：

```bash
cd /path/to/MC-chajian
# 1) 先编译 Java 侧（等价 scripts/build-java-rt.ps1）
javac --release 21 -encoding UTF-8 -d java/rt/build/classes $(find java/rt/src -name '*.java')
javac --release 21 -encoding UTF-8 -cp java/rt/build/classes -d java/demo/build/classes $(find java/demo/src -name '*.java')
# 2) 跑宿主（classpath 用 ':' 分隔，libjvm 用 LD_LIBRARY_PATH）
export LD_LIBRARY_PATH="$JAVA_HOME/lib/server:$LD_LIBRARY_PATH"
build/native/linux-debug/mcchajian_host 40 --fast \
    --classes java/rt/build/classes:java/demo/build/classes
# 期望输出里出现 G1-OK；若 libjvm.so 加载失败，先 ldd build/native/linux-debug/mcchajian_host
```

要让 G1 真正进 Linux 门禁，需要把 `verify-g1.ps1` 的产物路径/库名/分隔符做成跨平台（属于
"改既有脚本"，超出本任务范围），建议单开任务。

---

## 7. 缓存与 artifact

**缓存**（两个作业都有）：

```yaml
- uses: actions/cache@v4
  with:
    path: |
      ~/.m2
      ~/.gradle
    key: ${{ runner.os }}-m2-gradle-${{ hashFiles('**/pom.xml', '**/*.gradle*') }}
    restore-keys: |
      ${{ runner.os }}-m2-gradle-
```

- `~/.m2`：`tools/codegen/pom.xml` 的 Maven 依赖（paper-api SNAPSHOT + guava 等），
  以及 `deps-cp.txt` 里那一串 jar 的来源。
- `~/.gradle`：Gradle 缓存（当前仓库以 Maven/javac 为主，预留）。
- key 用 `hashFiles` 跟 `pom.xml` 绑定；pom 没变就命中上次缓存，即使 miss 也有
  `restore-keys` 兜底（部分命中仍能省下载）。

**artifact（仅失败时上传）**：

| 作业 | 上传内容 | 名字 |
|---|---|---|
| Windows | `build/`（含 `build/ci-logs/*.log`）、`tools/codegen/reports/`、`tools/codegen/javac-err.txt` | `windows-ci-failure-<run_id>-<attempt>` |
| Linux | `build/`、`tools/codegen/gen-a/`、`tools/codegen/javac-err.txt`、`tools/codegen/deps-cp.txt` | `linux-ci-failure-<run_id>-<attempt>` |

保留 14 天（`retention-days: 14`）。`if-no-files-found: warn` —— 万一某步在产物生成前就死了，
不会因为"没文件"把上传步骤也判失败，真实失败原因仍看作业日志。

---

## 8. 依赖 classpath（`tools/codegen/deps-cp.txt`）

- 该文件是 **Windows 绝对路径 + `;` 分隔**，由 Maven 解析 `tools/codegen/pom.xml` 生成，
  `gen-api.ps1` / `verify-g2.ps1` 都以 `-cp <内容>` 使用它。
- 本机重新生成：

  ```powershell
  cd tools/codegen
  mvn -B -q dependency:build-classpath -Dmdep.outputFile=deps-cp.txt
  ```

- Linux 上用法见 §5（同一命令，路径自动变成 `/home/runner/.m2/...` + `:` 分隔）。
- 若 `mvn` 因为 papermc 的 SNAPSHOT 解析失败：确认能访问
  `https://repo.papermc.io/repository/maven-public/`，或者检查 `pom.xml` 里是否为
  SNAPSHOT 打开了 snapshot 策略。

---

## 9. 本机验证结果（2026-12-09）

一次完整的干净日志运行（`build/ci-logs/` 已清空后重跑），完整输出留档在 `build/last-ci-run.txt`：

```
  root      = J:\MC-chajian
  powershell= C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe (5.1.26100.1591)
  JAVA_HOME = F:\JDK21\jdk-21.0.3+9
  步骤      = bom -> env -> native -> g1 -> api -> g2
  单步超时  = 900s
  日志目录  = J:\MC-chajian\build\ci-logs

[ci] [1/6] bom    ensure-bom.sh（.ps1 UTF-8 BOM 校验/补齐）          PASS  exit=0  1.0s
[ci] [2/6] env    check-cpp-env.ps1（C++/JDK 工具链自检）            PASS  exit=0  1.7s
[ci] [3/6] native build-native.ps1（CMake + MSVC/Ninja 构建）        PASS  exit=0  1.8s
[ci] [4/6] g1     verify-g1.ps1（G1：嵌入 JVM + 桥 + 插件）           PASS  exit=0  4.5s
[ci] [5/6] api    gen-api.ps1（P1 API 壳生成 + javac）               PASS  exit=0  7.0s
[ci] [6/6] g2     verify-g2.ps1（G2：编译/重复/签名/规模）            PASS  exit=0 13.0s

CI RESULT: PASS (6/6, 29.3s)        （脚本退出码 0）
```

被调脚本自己的门禁结论（摘自对应步骤日志）：

```
[G1] RESULT: PASS (9/9, 0.1s)          # 9 条断言全 PASS，宿主退出码 0，耗时 0.1s < 30s
[G2] 1/4 可编译    PASS  javac exit=0, error=0, 源文件=858
[G2] 2/4 可重复    PASS  gen-a=858 文件, gen-b=858 文件, 差异=0
[G2] 3/4 签名一致  PASS  50/50 PASS（抽样范围 5749 个接口方法）
[G2] 4/4 规模统计  PASS  classes=2236 interfaces=1005 methods=12654 fields=19348 files=858 lines=15844
```

另外验证过两条边界路径：

- `-Only g2 -TimeoutSec 1` → `[ci] FAIL timeout>1s`、打印尾部 30 行 + G2 排查提示、
  末行 `CI RESULT: FAIL (第 1 步)`、退出码 1（超时强杀生效）。
- `-SkipJava` → 只剩 `bom -> env -> native` 三步，跳过 g1/api/g2。
- `-Only bogus` → 打印合法取值并 `exit 2`（参数错误）。

环境：Windows + PowerShell 5.1.26100、JDK 21.0.3+9（`F:\JDK21\jdk-21.0.3+9`）、
MSVC 14.44.35207 + Windows SDK 10.0.26100、CMake 3.31.6（VS 自带）、Ninja 1.12.1。

**清空后重跑（等价 CI 的干净检出）**：删掉 `build/native`、`java/rt/build`、`java/demo/build`、
`tools/codegen/{out,gen-api,gen-api-classes,sources.txt,javac-err.txt}` 后再跑一次，
同样 `CI RESULT: PASS (6/6, 33.1s)`，退出码 0；输出留档在 `build/clean-room-run.txt`
（native 步从 1.8s 变 6.4s，全量编译 + 858 个接口壳两次生成仍只用了半分钟量级）。
上面那段的 29.3s 是增量构建口径。

---

### 9.1 分档与 `-Jobs` 实测（2026-12-09）

| 命令 | 末行结果 | 墙钟 |
|---|---|---|
| `-Tier fast` | `CI RESULT: PASS (5/5, 16.6s, jobs=1)` | ≈ 17s（< 30s） |
| 默认（无参数） | `CI RESULT: PASS (13/13, 5m28s, jobs=1)` | ≈ 5m28s（与旧版 5m27s 基本一致） |
| `-Tier full -Jobs 2/4` | 打印 `[ci] jobs>=2 属实验性，本轮回退串行`，随后按 13 步串行 | 同默认 |

> 早前尝试的“真并行”（lane0/lane1/lane2–4 并发）会在 `p4a` 的 `store-bench`
> （`ns_per_op` 超 10）与嵌套 `gen-registry -Verify`（生成物写冲突）上失败，
> 因此本轮已回退串行，原因与后续做法见 §1.5。

## 10. 失败排查

先看 `build/ci-logs/NN-<step>.log`，再看失败步骤下面这段固定提示。常见症状：

| 症状 | 步骤 | 原因 / 处理 |
|---|---|---|
| `未找到 bash` | bom | 装 Git for Windows（含 `bash.exe`）或 MSYS2，把 `bash` 放进 PATH |
| `[FAIL] MSVC cl ... missing` / `找不到 vcvarsall` | env / native | `. scripts\env-cpp.ps1`（本机）或安装 VS Build Tools（MSVC v143 + Windows SDK）；runner 上检查"兼容垫片"步骤日志 |
| `cmake` 静默退出 / 版本怪 | env / native | PATH 上的 `cmake` 可能是 Python 的坏 shim；本仓库统一用 `env-cpp.ps1` 设置的 `$env:MCCHAJIAN_CMAKE` |
| `[FAIL] Ninja` | env / native | VS Build Tools 勾选 CMake/Ninja 组件 |
| `[FAIL] JDK jni.h` / `jvm.lib` | env | `JAVA_HOME` 指向 JDK 21 根目录（不是 JRE），本机 `F:\JDK21\jdk-21.0.3+9` |
| `[FAIL] vcpkg` | env | `F:\vcpkg\vcpkg.exe` 不存在；或把 `check-cpp-env.ps1` 的 `$vcpkgP` 换成本机路径（既有脚本，需另开任务） |
| `0xC0000135` | g1 | 缺 DLL：`jvm.dll`（`<JDK>\bin\server` 要在 PATH）或 `mcchajian_bridge.dll` |
| `0xC000007B` | g1 | 位数不匹配（x64 宿主 + x86 DLL） |
| G1 断言 miss（`bridge abi=1` / `G1-OK`） | g1 | 宿主真跑起来了但断言不符：看 `verify-g1.ps1` 日志里的 `MISS ...` 行；先确认 `java/rt/build/classes` 是新的 |
| `找不到依赖 classpath 文件` | api / g2 | 重建 `tools/codegen/deps-cp.txt`（§8） |
| `找不到输入 jar` | api / g2 | `reference/api/paper-api-*.jar` 不在仓库里 |
| javac 有 error | api / g2 | 生成器（`tools/codegen/src/**`）问题；`tools/codegen/javac-err.txt` 里有前 20 行 |
| G2「可重复」FAIL | g2 | 生成不确定（HashSet/时间戳/文件遍历顺序）；报告 `tools/codegen/reports/g2-report.md` 列出差异文件 |
| G2「签名一致」FAIL | g2 | 生成器参数解析问题；报告里逐条列出 `类.方法 descriptor` 与原因 |
| 单步超时 `timeout>900s` | 任意 | 加大 `-TimeoutSec`；或先单独跑该脚本定位 |

> `tools/codegen/src/**` 与 `scripts/gen-api.ps1` 正被并行修改时，`api` / `g2` 可能**真实失败**。
> 这种情况请看日志确认失败点，不要盲目重跑。

---

## 11. 已知限制

1. **未经 runner 验证**：本机无 git 仓库，`.github/workflows/ci.yml` 只做到"配置就绪"。
   推仓库后建议先 `workflow_dispatch` 手动跑一次，重点看 Windows 的"兼容垫片"步骤与
   Linux 的 Maven 解析步骤。
2. **既有脚本硬编码本机路径**（`F:\JDK21\...`、`F:\AI-All\OLY\.tools\vsbt`、`F:\vcpkg\...`）：
   Windows 作业靠 subst + junction 垫片兼容；若后续允许改 `env.ps1` / `env-cpp.ps1`，
   建议改成"读环境变量优先、本机路径兜底"，垫片即可删除。
3. **G1 仅 Windows**：`verify-g1.ps1` 是 Windows 口径（`.exe`、`jvm.dll`、`;` 分隔 classpath）。
   Linux 门禁覆盖到 native 构建 + 生成器 + G2；G1 的跨平台化需另开任务。
4. **`-SkipJava` 不等于"不需要 JDK"**：`native` 步仍需要 JNI 头。
5. **`check-cpp-env.ps1` 不设退出码**：它的通过/失败由 `ci-local.ps1` 扫 `[FAIL]` 判定；
   若以后该脚本改成 `exit 1`，`ci-local.ps1` 的两层判定仍然兼容（先看退出码，再看 `[FAIL]`）。
6. **Linux 的 G2 是等价实现而非原脚本**：`verify-g2.ps1` 依赖 PowerShell 5.1 与 Windows 路径，
   Linux 作业用 bash 复刻了它的 1)/2)/4) 三类断言（可编译 / 可重复 / 规模），第 3) 类
   "签名一致"（依赖 `javap` 抽样比对）**没有**在 Linux 复刻 —— 该项仍只由 Windows 作业保证。
7. **耗时口径**：`CI RESULT` 里的总耗时是各步墙钟之和（含子进程启动开销），不是 CPU 时间。
8. **`-Jobs` 并行已搁置**：`-Jobs N`（N≥2）当前只打印实验性提示并回退串行；真并行需先给所有
   `verify-*.ps1` 加 `-NoRegress`（跳过嵌套回归），见 §1.5。默认 `full` 仍为 13 步串行。