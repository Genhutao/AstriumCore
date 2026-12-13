# 系统性风险：JNI 描述符随并发改动漂移

## 已发生 3 次

| # | 事件 | 后果 |
| --- | --- | --- |
| 1 | `wire-multiconn` 手写 `onMove` 描述符 `(IDDDDFF)V`（4 double），Java 实际 `(IDDDFF)V` | `GetStaticMethodID` 失败 → 整个 `PlayerRegistryJni.available=false` → **`onJoin` 全 skipped**，多连接隔离整体失效 |
| 2 | `fix-pickup-routing` 期间另一 agent 把 `PlayerRegistry.onMove` 改成返回 `boolean` | 旧 .class 与新 `(IDDDFF)Z` 描述符失配 → `onJoin` 又被 skip |
| 3 | `creative-place-fix` / `hotpath-log-off` 期间 `play_state.h` 命名空间冲突、`kPlayDefaultGamemode` 未定义 | 构建中断 |

## 根因

**JNI 描述符是"字符串字面量"，编译期不校验**：
- C++ 侧 `JNINativeMethod { name, descriptor, fn }` 是纯运行期字符串
- Java 侧 `public static native Xxx(...)` 的签名在 .class 里
- **两边不一致时**：
  - `RegisterNatives` 整体失败（宿主启动崩，只剩 4 行输出）
  - `GetStaticMethodID` 返回 null（静默，函数不可用）
- **编译器不会报错** —— 只有运行时才知道

## 防护措施（必须在 CI 里做）

### 1) 自动化描述符一致性检查
```
对每个 JNINativeMethod 表项：
  1. 从 C++ 源码提取 (name, descriptor)
  2. 从 Java .class 用 javap -s 提取 (name, descriptor)
  3. 逐字符比对
  4. 不一致 → FAIL（指出哪一项）
```
**覆盖范围**（当前 89 项）：
- `NativeBridge` 24
- `ShadowMemory` 7
- `ShadowDispatch` 22
- C++→Java upcall 36（`CallStaticXxxMethod` 的 `GetStaticMethodID`）

### 2) upcall 方向也要检查
C++ 用 `CallStaticVoidMethod`/`CallStaticIntMethod` 调 Java 时，`GetStaticMethodID` 的描述符也要与 Java 一致。
- **尤其是返回类型**（`(IDDDFF)V` vs `(IDDDFF)Z` 这种，改了返回类型就失配）

### 3) 加进 `scripts/verify-jni.ps1`
- 每次构建后自动跑
- 不一致 → **硬 FAIL**（不是 WARN）
- 输出：`[jni] MISMATCH NativeBridge.onMove: C++ "(IDDDFF)V" != Java "(IDDDFF)Z"`

### 4) 减少手写描述符
**根因是"手写"**。更好的做法：
- 生成器从 `NativeBridge.java` 的 `javap -s` 输出**自动生成** C++ 的 `JNINativeMethod` 表
- 消除手写环节 → 结构性消除这类错误

## 验收标准

`scripts/verify-jni.ps1` 必须：
1. 提取全部 89 项 `(name, descriptor)` 对
2. 逐字符比对
3. 0 失配 → PASS
4. 人为改坏一项 → FAIL 并准确指认
5. 纳入 CI（`ci-local.ps1`）

## 当前状态

`r1-conflict-audit` 已做了一次全量比对：**JNI 描述符失配 0 / 89**（全部 `javap -s` 逐字符一致）。
**但这只是一次性手工审计，不是持续门禁**。必须固化成脚本。
