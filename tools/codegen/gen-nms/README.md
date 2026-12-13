# gen-nms — NMS 影子类生成器（M-A）

从 Minecraft 映射文件生成 `net.minecraft.*` 影子类（Java 桩），供 Mixin 注入 / 模组编译期引用 /
Java 转接口层使用。**全新目录，不修改任何既有文件。**

```
tools/codegen/gen-nms/
  src/gen_nms/
    MappingSet.java        # 统一命名空间模型（official/intermediary/named...）+ 同名多命名空间合并
    MappingParser.java     # Mojang ProGuard 映射解析（server.txt / client.txt 格式）
    TinyV2Parser.java      # Tiny v2 解析（Fabric / Paper remapper 格式）
    ClassFileIndex.java    # 无依赖 class 文件读取：继承 / static / interface / enum / @Deprecated
    HierarchyHints.java    # 映射里没有的继承信息 side-car（样例/离线时用）
    ShadowGenerator.java   # 生成器 + CLI
  samples/                 # 自造样例映射（ProGuard 2 命名空间；Tiny v2 两份合并 → 3 命名空间）
  out/                     # 生成物（样例 + 真实映射）
  reports/                 # 实跑证据
  test/shadow/             # 影子内存端到端测试（probe.tiny + classfile fixture + Java/JNI + 运行脚本）
  verify.sh                # 一键端到端验证（生成器编译 → 两个样例 → 真实映射 → javac → Mixin/内存检查）
```

## 1. 设计要点（四个硬约束）

### 1.1 薄桩 + 常量 slot，禁止通用运行期分发

架构审查实测：`dispatch(int, Object...)` 的 varargs + 装箱为 **5–20 ns/次**，
会毁掉 4.98 ns 的方块读路径；JNI 约 **90 ns/次**。因此生成物是：

```java
public class Level extends gen_nms.shadow.ShadowBase {
    public Level() { this(48); }               // 从 C++ 块池分配影子对象（构造时 1 次 JNI）
    protected Level(int shadowBytes) { super(shadowBytes); }

    private long ticks;

    // A 类（只读 getter）→ Unsafe 绝对地址直读：ptr + 编译期常量 slot，0 JNI
    public long getTicks() {
        return gen_nms.shadow.ShadowMemory.readI64(this, gen_nms.shadow.ShadowSlots0.S_2D229BBC);
    }

    // B 类（简单写）→ 同一个 slot 写回：getTicks/setTicks 共享一个存储格
    public void setTicks(long value) {
        gen_nms.shadow.ShadowMemory.writeI64(this, gen_nms.shadow.ShadowSlots0.S_2D229BBC, value);
    }

    // C 类（复杂语义）→ M-A 阶段先留显式占位，等 C++ 分发表接线
    public void tick() {
        throw new UnsupportedOperationException("shadow: not wired");
    }
}
```

| 要求 | 实现 |
| --- | --- |
| 方法体 ≤1 条转发语句 | 是。A/B 类各一条 `ShadowMemory.read*/write*` 调用；C 类一条 `throw` |
| 参数/返回不装箱 | 是。`readI32/readI64/readF32/readF64/readZ/readC/readI8/readI16` + `readRef` 重载，无 `Object...` |
| slot 编译期常量、可被 JIT 折叠 | 是。`gen_nms.shadow.ShadowSlotsN.S_XXXXXXXX` 为 `static final int`（按存储格分片，每片 ≤8000 个）；get/set 与字段访问器共享同一常量 |
| 方法非 `final` / 非 `abstract`（Mixin 可注入） | 是。生成器从不输出这两个关键字；接口方法生成为 `default`（有方法体才能被 Mixin 改写） |
| 热路径 getter 不跨 JNI | 是。A/B 方法体只调用 `ShadowMemory.read*/write*`，内部是 `Unsafe.getInt/putInt(ptr + slot)`（`sun.misc.Unsafe` 经反射 + `MethodHandle` 取得，编译 0 warning）；1M 次读循环 JNI 计数实测 delta=0 |
| 引用槽不伪造 | 引用槽用 Java 侧句柄表承载（C++ 槽只存 `int` 句柄，对象在 GC 可见表里）：往返返回同一对象，释放后的句柄明确抛异常而不是 null；对象释放/GC 回收时释放其字段句柄（§8.4） |

方法分类（A/B/C 由方法名 + 形状启发式判定，`ShadowGenerator.classify`）：

* **A 只读**：`0 参数 && 非 void && ^(get|is|has|should|can)[A-Z0-9_]` → Unsafe 直读
* **B 简单写**：`1 参数 && void && ^set[A-Z0-9_]` → Unsafe 直写
* **C 复杂**：其余 → `throw new UnsupportedOperationException("shadow: not wired")`（M-A 占位，
  后续由 C++ 分发表按 `methodId` 接线；分发表形态按审查结论用常量 ID switch/直索引，不用 varargs）

字段：`private` 声明 + 自动 getter/setter 骨架（与映射里已有方法不冲突、且不覆盖继承来的同名方法才生成）。

### 1.2 多命名空间 = 同一份实现，多套名字

`MappingSet` 是命名空间无关模型：一个类/方法持有 1..N 个名字（official / intermediary / named /
spigot / srg / custom）。**存储格（slot）布局由 canonical 模型计算**：类名 + 去前缀后的成员名哈希成
`S_XXXXXXXX` 常量，偏移在每个类内按宽度对齐（i8 1B / i16 2B / i32 4B / i64 8B，引用槽 8B）。因此同一个
成员在任意命名空间生成的**常量名与偏移完全相同**，三套影子类访问同一份 C++ 内存
（`reports/31-methodid-consistency.txt`、`reports/43-real-methodid-consistency.txt`）。
methodId（`ShadowIdsN.M_XXXXXXXX`）仍保留给 C 类未来分发表；A/B 类已不再依赖它。

```
MappingSet (Tiny v2 / ProGuard，可 merge)
   └── ClassMapping { names[official, intermediary, named], fields[], methods[], superName, interfaces[] }
           └── MethodMapping { names[...], id, constName, isStatic, ... }
```

命名空间角色可用 CLI 指定：`--role left=spigot --role right=named --primary named`。

### 1.3 多来源合并

`MappingSet.mergeFrom()` 通过共享命名空间（先按 label、再按 role）合并两份映射，
例如 `official+intermediary` 与 `intermediary+named` 合并即获得三套名字。
样例 `samples/sample-tiny3-a.tiny` + `sample-tiny3-b.tiny` 就是这样跑通三命名空间的。

### 1.4 影子对象内存（0-JNI 直读/直写）

```
C++  native/src/bridge/shadowmem.h/.cpp
     mc_shadow_obj_alloc(size_t bytes) -> void*   // 256B 块池（>256B 走 tracked calloc），零初始化、16B 对齐
     mc_shadow_obj_free(void*)                    // 回池 / free；线程安全
     mc_shadow_pool_used() / _peak() / _allocs() / _frees()   // 遥测

Java 每个影子对象 = gen_nms.shadow.ShadowBase 子类，持有 `long nativePtr`
     ShadowMemory.readI32(Object self, int slot)
       = ((ShadowBase) self).nativePtr + slot  ->  Unsafe.getInt(null, addr)   // 0 JNI
     write 同理；static 槽位落在进程级静态区域（SHADOW_STATIC_BYTES）
```

- 对象内存由 C++ 池分配；影子对象构造函数一次性取得指针（构造/释放各 1 次 JNI，**读写路径 0 次**）：
  `new Level()` → `Level(int)` → `ShadowBase(int)` → `ShadowMemory.allocate(bytes)`。
- `nativePtr` 是 `ShadowBase` 的包内可见字段（`ShadowMemory` 同包直读，热路径不额外调用方法），
  所有影子类继承持有；公开生命周期 API 为 `shadowPtr()/shadowBind(long)/shadowRelease()`。
- 子类布局从生成的父类 `instanceBytes` 之后开始，因此 **子类对象包含继承字段的存储**，
  父类 getter 在子类对象上仍然读到正确偏移。
- 布局清单 `gen_nms/shadow/shadow-layout.tsv` 每次生成都会写出：
  `namespace, class, storage(instance|static), slotConstant, offset, width, members, flags(ref|prim)`，
  C++ 侧/测试可按成员名查偏移（`reports/80-shadow-memory-wiring.txt`）。
- **引用槽（Object/数组）已实现**：C++ 槽里只存 `int` 句柄，对象本身在 Java 侧 GC 可见句柄表
  （`ShadowMemory`：Object[] + 空闲栈 + 世代号，释放后读旧句柄明确抛异常，绝不返回 null 假装）；
  每个含引用槽的影子类带 `REF_SLOTS` + `refSlots()`，对象释放（显式 `shadowRelease()` 或
  `java.lang.ref.Cleaner` 回收）时释放其字段里的句柄。详见 §8.5。
- JNI 符号注意：包名 `gen_nms` 含下划线，JNI 名字改编为 `Java_gen_1nms_shadow_ShadowMemory_*`
  （`/`→`_`，`_`→`_1`），写错会在首次调用时 `UnsatisfiedLinkError`。
- 端到端测试：`bash test/shadow/run-shadow-test.sh`（C++ 写 → Java 读、Java 写 → C++ 读、
  static 槽、继承槽、引用槽往返/显式释放/Cleaner 回收、0-JNI 计数、ns/op、free 回池）。

## 2. 本地映射来源（不联网）

| 资产 | 路径 | 用途 |
| --- | --- | --- |
| **Tiny v2 映射（真实）** | `_testserver/plugins/.paper-remapped/mappings/reversed/*.tiny`（6.5 MB） | `right` = Mojang named，`left` = Spigot runtime 名；7732 类 / 31938 字段 / 48886 方法 |
| **Mojang 命名 server jar（真实）** | `_testserver/versions/1.21.11/paper-1.21.11.jar` | `--classfile-index`：继承关系 + static/interface/enum 标志 + `@Deprecated` |
| Mojang 官方混淆 server jar | `build/tmp/server-1.21.11.jar`（由 `_testserver/cache/mojang_1.21.11.jar` bundler 提取，19.7 MB） | 实测为**混淆 jar**（单字母顶层类）；**与 TSRG 的 obf 命名空间（ns0）对齐**，可作 `--classfile-index --classfile-index-ns obf` 从真实字节码恢复字段描述符 / static 标志 / 继承 |
| **Forge TSRG2（真实，含官方 id）** | `reference/mappings/joined-1.21.11.tsrg`（7.5 MB）→ 转换器 `tools/maps/tsrg2_to_tiny.py` → `reference/mappings/joined-1.21.11.tiny`（6.2 MB） | header `tiny 2 0 obf intermediary srg`；10291 类 / 45679 字段 / 89557 方法；**一份 TSRG 同时给出 intermediary 与 SRG 两套名字**；字段行无描述符（需 classfile 恢复） |

**本地没有**：`server.txt` / `client.txt` / `*.srg`、intermediary 映射、SRG（MCPConfig）映射。
生成器不联网，`MappingSet` 保留 official/intermediary/named 三个名字槽位与 `--mappings` 多文件合并接口，
补齐后只需把对应映射作为参数传入即可（无需改生成器代码）。

## 2.5 TSRG2 → intermediary + SRG（真实数据，2026-12-10 解锁）

`reference/mappings/joined-1.21.11.tiny` 由 lead 提供的 `tools/maps/tsrg2_to_tiny.py` 从 Forge
MCPConfig 的 `joined.tsrg` 生成，命名空间为 `obf / intermediary / srg`（Mojang 官方 id 同时编码在
intermediary 的 `class_/method_/field_` 与 SRG 的 `C_/m_/f_` 名里）。生成器直接消费它：

```bash
java -cp build/tmp/nmsg gen_nms.ShadowGenerator   --mappings reference/mappings/joined-1.21.11.tiny   --classfile-index build/tmp/server-1.21.11.jar --classfile-index-ns obf   --only-classfile-indexed   --namespace intermediary --namespace srg   --filter net/minecraft --limit 200 --split --out build/tmp/out-tsrg
```

### 2.5.1 TSRG 的两个数据缺口与对应修复

1. **字段行没有描述符**（TSRG2 不存字段类型）。生成器用
   `--classfile-index <obf server jar> --classfile-index-ns obf` 从真实字节码按
   `(obf 类名, obf 字段名)` 取回精确描述符，再按 `obf → 目标命名空间` 重映射。
   实测：**32405 个字段全部**从字节码恢复（Object 兜底 0 个）；仅客户端类不在 server jar 里，
   用 `--only-classfile-indexed` 排除（它们需要 client jar 才能拿到精确字段类型）。
2. **同名同参不同返回的"幽灵方法"**：TSRG/official 映射会列出 `ACC_SYNTHETIC` 编译器桥方法
   （`javap` 实测如 `is` 的 `b(iz,int)` flags=0x1001）。Java 源码不允许同参不同返回，
   生成器因此读取 class 文件 flag：**去重时优先保留真实方法、丢弃 synthetic/bridge**。
   修前 SRG 全量树有 11802 个此类冲突，修后 javac 0 error。

### 2.5.2 嵌套类结构必须按"目标命名空间"分组

同一逻辑类在不同命名空间里嵌套结构不同：

| 命名空间 | 示例 |
| --- | --- |
| srg | `net/minecraft/src/C_4675_$C_4681_`（保留 `$`） |
| intermediary | `net/minecraft/class_182768$class_398378`（保留 `$`；converter 已修） |
| named | `net.minecraft.world.level.Level$1`（保留 `$`） |

生成器按**目标命名空间**重新分组/放置文件：`net/minecraft/class_182768$class_398378`
被写成 `class_182768.java` 里的 `public static class class_398378`（嵌套类源码形态），
javac 产出的二进制名正好是 `class_182768$class_398378.class` —— 与 Fabric 生产环境一致，
而不是生成一个名为 `class_182768$class_398378.java` 的顶层类（那会产生错误二进制名）。
早前 converter 用 id 列推导 intermediary 名，把嵌套类拉平成 `class_398378`；
2026-12-10 已改为从 SRG 名推导（保留 `$`），`reports/73-nested-classes.txt` 给出二进制名证据。

> **converter 修复记录（2026-12-10，已完成）**：`intermediary_class_from_srg()` 原先对非
> `net/minecraft/src/` 前缀的 101 个未混淆类（`MinecraftServer`、`com/mojang/blaze3d/**` 等）
> 无条件加 `net/minecraft/` 前缀，产生 `net/minecraft/net/minecraft/...`；已改为**保持原名**。
> 复验：mapping 中 `net/minecraft/net/minecraft` 出现 **0** 次，生成树中双前缀路径 **0** 个，
> `MinecraftServer.java` 路径为 `net/minecraft/server/MinecraftServer.java`（`reports/61`、`reports/75`）。

### 2.5.3 实测结果（`verify-tsrg.sh`）

| 项目 | result |
| --- | --- |
| mapping 解析 | 10291 类 / 45679 字段 / 89557 方法 |
| 真实字段类型恢复 | 32405 个字段全部来自字节码（Object 兜底 0） |
| `build/tmp/out-intermediary` | 200 文件 / 343 个类（≥200，嵌套类内联），含 142 条继承 |
| `build/tmp/out-srg` | 200 文件 / 343 个类（≥200），含 142 条继承 |
| 嵌套类二进制名 | javac 产出 `class_1011$class_1012.class` 等 143 个 `$` 二进制类（`reports/73`） |
| lead 指定样例 | `class_182768.java` 内联 2 个嵌套类，编译出 `class_182768$class_398378.class` / `class_182768$class_398622.class`（`reports/74`） |
| converter 双前缀修复 | 生成树中 `net/minecraft/net/minecraft` 路径 **0** 个；`MinecraftServer.java` 路径正确（`reports/75`） |
| 全量 flat 树（intermediary / srg） | 7163 / 7163 类，javac **0 error** |
| ≥200 类 flat 树（intermediary / srg） | javac **0 error**（classpath=全量 flat 树+libraries） |
| methodId 一致性 | 同一方法在 intermediary/srg 两棵树里同一 `static final int` |
| Mixin 兼容 | `final`/`abstract` 0 命中 |

> 说明：SRG/intermediary 命名空间里的方法名是 `m_xxx_`/`method_xxx`，A/B 分类启发式（`get*/set*`）
> 基本失效，因此这两套树的 C 类（占位 throw）占绝大多数；A 类直读骨架主要在 named/spigot 命名空间生效。

## 3. 用法

```bash
# 编译生成器
javac -encoding UTF-8 -d build/tmp/nmsg $(find src -name '*.java')

# 任务书规定的 CLI 形态：<mappings> <outDir> <limit>
java -cp build/tmp/nmsg gen_nms.ShadowGenerator <mappings> <outDir> <limit>

# 样例 A：ProGuard（named + official 两套输出）
java -cp build/tmp/nmsg gen_nms.ShadowGenerator \
  --mappings samples/sample-mojang.txt --hints samples/sample-mojang.hierarchy.txt \
  --out out/sample-mojang --namespace named --namespace official --limit 0

# 样例 B：两份 Tiny v2 合并成三命名空间
java -cp build/tmp/nmsg gen_nms.ShadowGenerator \
  --mappings samples/sample-tiny3-a.tiny --mappings samples/sample-tiny3-b.tiny \
  --hints samples/sample-tiny3.hierarchy.txt \
  --out out/sample-tiny3 --namespace official --namespace intermediary --namespace named --limit 0

# 真实映射 → Mojang named 影子类（200 个顶层类，含继承；limit 0 = 全部）
java -cp build/tmp/nmsg gen_nms.ShadowGenerator \
  --mappings "$REPO/_testserver/plugins/.paper-remapped/mappings/reversed/<hash>.tiny" \
  --role left=spigot --role right=named --primary named \
  --namespace named --filter net/minecraft/ --limit 200 \
  --classfile-index "$REPO/_testserver/versions/1.21.11/paper-1.21.11.jar" \
  --out out/real/named
```

选项：

```
<mappings>...            映射文件（Tiny v2 或 Mojang ProGuard，可多次给出并合并）
--namespace <sel>        要生成的名字空间（label / role / 下标），可重复
--primary <sel>          canonical/id 命名空间（默认 role NAMED）
--role <sel>=<role>      覆盖命名空间角色 OFFICIAL|INTERMEDIARY|NAMED|SPIGOT|SRG|CUSTOM
--hints <file>           继承 / interface / enum / deprecated side-car（映射文件里没有这些信息）
--classfile-index <jar>  从 class 文件恢复继承 + static/interface/enum + @Deprecated
--filter <substr>        只生成 canonical 名包含该子串的顶层类
--limit N                顶层类数量上限（0 = 全部）
--split                  每个命名空间输出到 <outDir>/<label>/（各自带 runtime 副本）
--no-hierarchy           不输出 extends/implements（javac 对照实验用）
--no-runtime             不输出 gen_nms.shadow.ShadowMemory / ShadowIds*
```

输出布局：`<outDir>/<pkg>/<Top>.java`，嵌套类按 Java 源码规则嵌套在顶层类文件里；
`<outDir>/gen_nms/shadow/` 下是每个输出根共享的 runtime（`ShadowMemory` + `ShadowIdsN`）。

## 4. 真实映射实测（`out/real/named`，limit 200）

* 7732 个映射类全部命中 classfile index（继承 + 标志）。
* 生成 200 个顶层类 / 387 个类（含嵌套）/ 1923 个方法（A=144, B=26, C=1753）/ 1319 字段 / 2457 访问器；
  159 条继承关系（父类/接口都在生成集合内才输出，避免引用不存在的类）。
* 同一批类再以 `spigot` 命名空间生成一遍，methodId 与 named 完全一致（`reports/43-*`）。
* `--no-hierarchy` 版本（`out/real/named-flat`）用本地 Mojang-named server jar + libraries 作 classpath
  可被 javac 编译，**0 error**（`reports/45-real-javac.txt`）。
* 版本锚定：paper jar 的 `version.json` = `1.21.11` / `protocol_version 774`，与 tiny 映射同版本。

## 5. 已知限制（M-A 如实列出）

1. **official（混淆）命名空间不能完整生成 Java 源码**：JVM 允许同名同参数、仅返回类型不同的方法，
   Java 源码不允许。生成器对方法按「名字 + 参数」去重（保留第一个），若上游映射存在这种对，
   official 输出会丢失其中一个；named/intermediary/SRG 命名空间无此问题
   （SRG/intermediary 方法 ID 与描述符一一对应）。
2. **intermediary / SRG 映射本地缺失**：命名空间槽位和合并接口已就绪，缺的只是映射文件；
   补上 `--mappings` 即可，不需要改代码。
3. **注解**：Mojang ProGuard / Tiny v2 映射文件本身不携带注解信息，因此只做 `@Deprecated`（来自
   `--classfile-index` 的 `Deprecated` 属性，或 hints 文件显式声明）。其它注解需要另配注解数据源。
4. **构造器**：映射文件不含 `<init>` 名字（M-A 不生成构造器，桩类依赖隐式无参构造）；影子类最终由
   Mixin/加载器重定义到真实 NMS 类，运行期以真实构造器为准。
5. **enum**：生成 `class` + `public static` 常量字段（去看 `values()`/`valueOf()`/`switch` 的模组不适用）。
6. **访问权限**：为便于模组/注入访问，生成的方法统一 `public`（映射不含访问标志；真实 private 语义由
   Mixin 运行期处理）。字段按任务书要求保持 `private` + getter/setter 骨架。
7. **接口方法**：映射不区分 default/abstract，统一生成 `default` 方法体（Mixin 需要方法体才能改写；
   同时避免实现类被迫实现抽象方法导致编译失败）。
8. **嵌套类**：按 Java 源码规则嵌套输出（`Foo$Bar` → `Foo.Bar`），保证模组按 `Outer.Inner` 引用可编译。
9. **官方混淆 jar** 与 named 映射对不上：本地只有 paper/bundler jar，没有 obf→named 映射文本。
10. **层级保真树的 javac 边界**：带 `extends/implements` 的全量树因三类原因不能独立 javac
    （① 构造器不生成；② 只输出映射内父类/接口，外部 SDK 接口如 `java.lang.Runnable` 被省略；
    ③ enum 以 class + 静态常量生成，不继承 `java.lang.Enum`），因此 javac 证据用同一生成的
    `--no-hierarchy` 平铺树；带继承的树作为 Mixin 目标保真产物保留。
11. **SRG/intermediary 的 A/B 分类**：靠可读方法名（get*/set*）判定，混淆命名空间下基本全判 C。
    后续可按"字节码 + 字段访问模式"生成分类表再接。
12. **匿名嵌套类重命名**：Mojang named 里的匿名嵌套类名（`Foo$1`、`Foo$2`、`Foo$_` 这类）不是合法 Java
    源码标识符，生成器统一安全重命名（`$1`→`._1`、`$_`→`._shadow_`），并保证类型引用与声明一致；
    这些类本来也不是模组/Mixin 可引用的目标，只有具名嵌套类（`Foo$Bar` → `Foo.Bar`）保持原二进制名。

## 6. 验证

```bash
bash verify.sh          # Mojang paper/tiny 映射：全部检查，证据落在 reports/0x-*
bash verify-tsrg.sh     # Forge TSRG2：intermediary + SRG 两棵树，证据落在 reports/6x-*
```

判据对应：

| 判据 | 证据文件 |
| --- | --- |
| 生成器 javac 0 error | `reports/01-generator-javac.txt` |
| 样例 ≥5 类生成 | `reports/10-*`, `reports/20-*` |
| 生成 Java 可 javac（空 classpath） | `reports/11-*`, `reports/21-*` |
| Mixin：方法无 final/abstract | `reports/30-mixin-compat.txt` |
| 三命名空间 methodId 一致 | `reports/31-*`, `reports/43-*` |
| 真实映射类名列表 | `reports/41-real-class-list-20.txt` |
| 真实映射来源/缺失说明 | `reports/02-mapping-scan.txt` |

## 7. 运行时接线（影子树进 classpath + ShadowMemory native 绑定）

本节把"生成物"接到**运行时**：影子类可被模组/Mixin 加载，构造影子对象时由 C++ 池分配内存，
Java getter/setter 直读直写该内存（0 JNI 热路径）。三个产物各司其职，**不复制生成树到 java/rt**：

| 产物 | 生成/构建 | 说明 |
| --- | --- | --- |
| `out/real/named/**.java` | `verify.sh` 第 7 步（生成器，单一来源） | 影子类源码 |
| `classes-real-named/**.class` | `build-real-classes.ps1` | 稳定 classpath 目录；classpath=本地 paper 命名 jar + `_testserver/libraries`，`-proc:none`，**0 warning 才算成功** |
| `gen_nms/shadow/ShadowMemory.class` | 同上（生成器模板输出） | 运行时绑定层：`ensureNativeLoaded()` + 7 个 native 包装 |

### 7.1 ShadowMemory 的 native 绑定（生成器模板，非手写）

`ShadowMemory` 在**类初始化**时调用 `ensureNativeLoaded()`（幂等，永不抛异常），顺序：

1. **宿主权威**：先 `nJniCalls()` 探针——宿主若已 `RegisterNatives` 过本类，直接成功，**不加载任何库**；
2. 绝对路径候选：系统属性 `mcchajian.shadow.library` / `mcchajian.bridge.library`、
   环境变量 `MCCHAJIAN_SHADOW_LIBRARY` / `MCCHAJIAN_BRIDGE_LIB`，以及**宿主可执行文件同目录**的
   `mcchajian_bridge.dll`（`ProcessHandle.current().info().command()`），相对路径会先转绝对路径；
3. `System.loadLibrary("mcchajian_bridge")` 兜底。

重复加载（JVM 报 "already loaded in another classloader"）会被**记录并容忍**，不抛异常；只有真正
调用 native 时才失败，报错信息含 `nativeLoadStatus()`（尝试过的路径与原因）。宿主侧可用
`-Dmcchajian.shadow.native.bound=true` 明确声明"由宿主绑定"，此时只走第 1 步。

### 7.2 宿主需要接的两处（main.cpp / jvm_host.cpp）

> `native/CMakeLists.txt`、`tools/codegen/deps-cp.txt` **无需改动**：`shadowmem.cpp` 已被
> `src/bridge/*.cpp` glob 进 `mcchajian_bridge`，且 `mc_shadow_*` / `Java_gen_1nms_shadow_*`
> 已由 `WINDOWS_EXPORT_ALL_SYMBOLS`+`JNIEXPORT` 导出（`dumpbin /exports` 已实测）。

1. `main.cpp` 的 `build_classpath()`：把 `tools/codegen/gen-nms/classes-real-named` 追加进 classpath
   （存在才加；`MCCHAJIAN_SHADOW_CLASSES` 可覆盖），见 `reports/85-runtime-wiring.txt` 的补丁片段。
2. `jvm_host.cpp` + `jvm_host.h`：新增 `bind_shadow()`，在 `bind_bridge()` 之后调用
   `RegisterNatives(gen_nms.shadow.ShadowMemory, 7 个方法 → mc_shadow_* C API)`；
   并在 `create()` 加 `-Dmcchajian.shadow.native.bound=true`。类不在 classpath 时**记一条日志并跳过**
   （不阻断宿主启动，既有门禁不受影响）。

### 7.3 实跑验证

```bash
# 影子树 -> classpath 目录（javac 0 error / 0 warning）
powershell -NoProfile -ExecutionPolicy Bypass -File build-real-classes.ps1 -Clean

# 端到端：host 模式（RegisterNatives）/ load 模式（System.load + 重复加载容忍）/ 独立 java 模式
bash test/shadow/run-runtime-e2e.sh
#   证据：reports/82-real-classes-build.txt、reports/83-shadow-runtime-e2e.txt

# Mixin 转换器 37/37（真实影子树 + 生产 bridge DLL）
bash test/shadow/run-mixin-selftest.sh
#   证据：reports/84-mixin-selftest-runtime.txt
```

`run-runtime-e2e.sh` 的判定（每个模式 38 项断言）：C++ 池分配影子对象（`shadowPtr!=0`）、
C++ 写 → Java 生成 getter 读（Z/I8/I32/I64/F32/F64/C 均有真实生成访问器；I16 该 200 类窗口无
short 字段访问器，用 `ShadowMemory.readI16/writeI16` 同一代码路径覆盖）、Java 生成 setter →
C++ 读回、静态槽（SystemReport I64）、mod jar 的 `@Mixin/@Inject(HEAD)` 经 `MixinRegistry` +
`MixinTransformer` + `ShadowClassLoader` 改写影子类后 handler 执行且 `getPercent()` 返回 C++
写入的 float。

> **陷阱（实测）**：`ShadowClassLoader` 的 shadow source 目录里同时含 `gen_nms/shadow/**`
> 运行时类时，它会把 `ShadowBase/ShadowMemory` 也定义到子加载器，产生第二份未绑定
> `ShadowMemory`（JVM 拒绝把同一个 native 库映射进两个类加载器）。运行时接线/测试必须让
> shadow source **排除 `gen_nms/**`**（留给父加载器），`run-runtime-e2e.sh` 的 driver 已做过滤。

## 8. C 类影子方法的 C++ 分发表（dispatch ABI v3：含引用参数/返回值与扩展调用入口）

C 类方法（复杂语义）不再 `throw "not wired"`：生成器**同时**产出 C++ 分发表骨架，方法体变成
一条转发调用，未实现的方法由 native 明确抛 UOE 并说明缺什么。

```
tools/codegen/gen-nms/
  dispatch/curated-methods.txt      # 人工维护：canonicalKey <TAB> C++ handler 符号（唯一"已实现"来源）
  out/cpp/shadow_dispatch_table.h   # 生成：mc_shadow_method_entry[]（id/sigHash/cls/name/desc/fn）
  out/cpp/shadow_dispatch_table.cpp # 生成：可独立编译/独立告警检查的 TU
native/src/bridge/shadowdispatch.h/.cpp   # 手写：O(1) 分派 + curated handler + JNI + 实体绑定
```

### 8.1 生成物形态

```java
// C 类（可被 ABI 承载）：一条转发语句，无装箱、无 varargs；self 传 Object（静态传 null）
public long getGameTime() {
    return gen_nms.shadow.ShadowDispatch.i64(gen_nms.shadow.ShadowIds7.M_5E744AC1, 0x1F1DF670, this, 0L, 0L);
}

// C 类（引用参数 + 引用返回）：引用参数传影子对象的 nativePtr，引用返回由 handler 在 C++ 侧
// 分配、Java 侧包装成声明的影子类（handler 返回接收者时生成体直接 return this）
public net.minecraft.core.BlockPos offset(net.minecraft.core.Vec3i arg0) {
    long __shadowRef = gen_nms.shadow.ShadowDispatch.ref(
        gen_nms.shadow.ShadowIds6.M_48F44DE7, 0x22559EDF, this,
        gen_nms.shadow.ShadowDispatch.refArg(arg0, "net/minecraft/core/BlockPos#offset:(...)L...;"), 0L);
    if (__shadowRef == 0L) { return null; }
    if (__shadowRef == this.shadowPtr()) { return this; }
    return net.minecraft.core.BlockPos.shadowOf(__shadowRef);
}

// ABI 承载不了的形状（数组/非影子引用类型/未生成的具体类/varargs/>2 参数）：精确拒绝，不是裸 throw
public BlockState getBlockState(BlockPos arg0) {
    throw gen_nms.shadow.ShadowDispatch.cannotDispatch(M_247B2945, "...", 
        "reference return type ...BlockState is not a concrete generated shadow class (...)")
}
```

C++ 表项：

```cpp
struct mc_shadow_method_entry { uint32_t id; uint32_t sig_hash; const char* cls; const char* name;
                                const char* desc; mc_shadow_fn fn; };  // fn == nullptr = 明确未实现
inline int mc_shadow_table_index(uint32_t id) { switch (id) { case 0x...: return 0; ... } }  // O(1)
```

* 表按 `methodId` 排序，查表用**生成的 switch**（跳转表），实测纯查表 **2.3–2.5 ns/lookup**。
* `sig_hash` = canonical JVM descriptor 的 FNV-1a 32；Java 调用点把它作为常量传下去，
  native 先比对 `sig_hash` 与返回类型字符，再调用 handler —— **类型不符就明确报错，不截断**。
* `ShadowDispatch.TABLE_FINGERPRINT`（id 常量集 FNV-1a 64）与 native 表指纹在类初始化时比对：
  Java 树与 C++ 表来自不同 mapping/选项时直接拒绝，而不是返回一个"看起来对"的值。
* 调 `fn == nullptr` 的入口 → `UnsupportedOperationException`，消息含
  `class#member + descriptor + methodId + 缺什么 + 已实现 N/M`；handler 运行时失败（如实体未绑定）
  → `IllegalStateException` 含具体缺的接线。**没有任何静默 0/null/false 路径。**

### 8.2 已实现子集（`dispatch/curated-methods.txt`，只列数据真在 C++ 的）

> 本表是 ABI v2/v3 时期的最初 9 个入口；当前实现数为 **686**（C++ 233 + java_native 453），
> 完整清单见 `dispatch/curated-methods.txt` 与 §8.6。

| 方法 | 数据来源 |
| --- | --- |
| `LevelAccessor.getGameTime()J` | 宿主桥头 `tick_index`（`mc_bridge_begin_tick`） |
| `Entity.getX/getY/getZ()D` | C++ 实体池槽 x/y/z（宿主 `mc_entity_spawn` 后由 `ShadowDispatch.bindEntity(ptr, slot)` 绑定） |
| `Vec3i.setX/setY/setZ(I)LVec3i;` | 写接收者的 int 槽并返回接收者（真实字节码 `putfield; aload_0; areturn`）—— 原语参数 + 引用返回 |
| `BlockPos.offset(LVec3i;)LBlockPos;` | `new BlockPos(x+dx, y+dy, z+dz)`，两个操作数的 x/y/z 都在 C++ 影子内存里 —— 引用参数 + 引用返回 |
| `Entity.blockPosition()LBlockPos;` | 实体池坐标 `BlockPos(Mth.floor(x), floor(y), floor(z))`（`setPosRaw` 缓存的就是这个函数）—— 从 C++ 权威数据返回影子对象 |

**刻意不实现**：`Entity.getYRot/getXRot()`（实体池不存朝向，伪造=撒谎）、`Entity.getId()/getUUID()`
（Java 值语义，不属于 C++ 权威数据）、`Level.getBlockState(BlockPos)`（`BlockPos` 参数可承载，但
`BlockState` 不在生成树里、没有可承载的状态槽 → 生成器显式拒绝并写明缺什么，绝不返回空壳对象）。

### 8.3 用法 / 验证

```bash
# 生成 curated 树 + C++ 表 + shadow_layout.h（真实 mapping；--include 强制收录用到的类）
java -cp build/tmp/nmsg gen_nms.ShadowGenerator \
  --mappings "$REAL_MAPPINGS" --role left=spigot --role right=named --primary named \
  --namespace named --filter net/minecraft/ --limit 200 \
  --include net/minecraft/world/level/Level \
  --include net/minecraft/world/level/LevelAccessor \
  --include net/minecraft/world/entity/Entity \
  --include net/minecraft/core/Vec3i \
  --include net/minecraft/core/BlockPos \
  --classfile-index "$SERVER_JAR" \
  --dispatch-spec dispatch/curated-methods.txt --dispatch-out out/cpp \
  --out build/tmp/dispatch/named

bash test/dispatch/run-dispatch-e2e.sh     # 生成器+javac+C++ 全链，host/load 两模式
# 新报告：build/tmp/dispatch-<timestamp>-<pid>/86-shadow-dispatch-e2e.txt
```

可用 `DISPATCH_E2E_OUT=<新目录>` 指定输出（相对路径从调用目录解析，父目录须存在）；不会复用已有目录。生成表、独立 CMake 构建和报告都留在本次目录，不替换共享生成表或常规 Debug/Release 产物。host/load 两种模式都会核对 DLL 导出的派发表和布局指纹是否与本次生成文件完全一致。

历史归档 [86-shadow-dispatch-e2e.txt](<reports/86-shadow-dispatch-e2e.txt>) 记录每模式 280 项 Java 断言、host 29 / load 28 项 harness 断言；它不是新 runner 的输出。以下是验收覆盖示例（`[1b]` 还逐条校验每个 java_native 行的真实字节码模式）：

* `getGameTime()` 返回**宿主真实 tick**（4242 → 990001 两次都精确相等）；
* `getX/getY/getZ()` 返回**实体池真实坐标**（两个不同实体/两套坐标），未绑定/解绑后抛
  `IllegalStateException` 并点名 `missing: ShadowDispatch.bindEntity(...)`；
* 未实现方法 → UOE 消息含 `Entity#touchingUnloadedChunk()Z [methodId=0x0468A328] ... missing: no curated handler`；
* 引用签名方法 → UOE 消息含 `cannot carry ... missing: reference parameter type net.minecraft.core.BlockPos`；
* id 漂移/签名不匹配/未知 methodId → 各自明确报错；
* 引用参数/返回：`origin.offset(delta)` 得到 `(x+dx, y+dy, z+dz)` 的新 BlockPos 影子对象；
  `delta.setX(10)` 返回接收者自身；`Entity.blockPosition()` 返回由实体池坐标派生的 BlockPos；
  返回值释放后再次访问、null/未绑定/外来对象参数各自明确报错；
* 生成器确定性：两次生成 `shadow_dispatch_table.h/.cpp`、`shadow_layout.h`、`ShadowDispatch.java`
  以及整棵 Java 影子树（218 个文件 + 布局清单）字节一致；
* 性能：Java→JNI→查表→handler 全链 **74–77 ns/op**，纯 C++ 查表 **2.3–2.8 ns/lookup**。

> 关于 "≤20 ns 含 1 次 JNI"：本仓库既有基线 JNI 单次约 90 ns，**一次 JNI 跨越就已经超过 20 ns**，
> 20 ns 目标只对 `ShadowMemory` 的 0-JNI Unsafe 字段路径成立（实测 0.25 ns）。分发表本身不是瓶颈
> （2.3 ns）；剩余开销是 JNI 跨界，v1 不隐藏这一事实。

### 8.4 引用槽（A 类字段路径，0 JNI）

C++ 影子内存是堆外内存，**不能存 Java 对象指针**（GC 既不追踪也不会更新）。引用槽实现为
**Java 侧句柄表**：

```
C++ 槽:  int32 handle  ──►  ShadowMemory.REF_OBJECTS[handle-1]  =  Java Object (强引用，GC 可见)
                             + 世代号(refGenerations)：释放后 bump，旧句柄读到"已释放"→ 明确抛异常
```

* `writeRef(self, slot, obj) -> int handle`：先释放槽里旧句柄（等价普通字段赋值，不泄漏），写入新句柄；
  `readRef(self, slot)` 返回 `==` 原对象；`handle == 0` 表示 null；
* `refRelease(handle)` 显式释放；读已释放句柄 / 重复释放 → `IllegalStateException` 含
  `handle/slot/ptr + missing: the handle was released ... never returned as null/false`；
* 对象释放时自动释放字段句柄：生成器为每个含引用槽的类产出 `REF_SLOTS`（含继承前缀）+ `refSlots()`
  覆写，`ShadowBase.shadowRelease()` 与 `java.lang.ref.Cleaner` 都走同一条
  `releaseRefSlots(ptr, slots)` → GC 回收影子对象时不会留下悬空强引用；
* 读写全是 Unsafe + synchronized 短临界区，**0 JNI**（实测 100 万次 ref 读 `jni-delta=0`）。

生成物：

```java
// 每个含引用槽的影子类
private static final int[] REF_SLOTS = { gen_nms.shadow.ShadowSlots0.S_5BBDBAA3, ... };
@Override protected int[] refSlots() { return REF_SLOTS; }
// 每个具体影子类（引用返回的包装）
protected Level(long existingPtr) { super(existingPtr); }
public static Level shadowOf(long ptr) { return ptr == 0L ? null : new Level(ptr); }
```

C++ 侧另有 `shadow_layout.h`（`--dispatch-out` 同目录生成，由 `shadow_dispatch_table.h` include）：

```cpp
struct mc_shadow_layout_cell { const char* cls; const char* member; uint32_t offset;
                               uint16_t width; uint8_t is_ref; uint8_t reserved; };
inline const mc_shadow_layout_cell* mc_shadow_layout_find(const char* cls, const char* member);
inline uint32_t mc_shadow_layout_instance_bytes(const char* cls);  // 引用返回要分配多少字节
```

引用参数 = 影子对象 `nativePtr`（`ShadowDispatch.refArg` 拒绝 null/非 ShadowBase/未绑定）；
handler 用 `mc_shadow_layout_find("net/minecraft/core/Vec3i", "x")` 读参数槽，
用 `mc_shadow_obj_alloc(mc_shadow_layout_instance_bytes("...BlockPos"))` 分配返回对象；
native 侧用 `mc_shadow_obj_owned()` 拒绝已释放/外来指针（绝不把坏指针当影子对象解引用）。

证据：运行 `bash tools/codegen/gen-nms/test/shadow/run-shadow-test.sh` 会在新的时间戳目录下写出 `shadow-memory-e2e.txt`（56/56，含 ref 往返/释放/Cleaner/0-JNI；也可用 `SHADOW_TEST_OUT=<新目录>` 指定位置；已有目录会被拒绝）；历史归档 `reports/81-shadow-memory-e2e.txt` 保留为旧轮结果。`reports/86-shadow-dispatch-e2e.txt` 为历史 dispatch 结果（host 29 + load 28 项 harness 断言、每模式 280 项 Java 断言）。

### 8.5 宿主需要接的一处（`jvm_host.cpp`）

`bind_shadow()` 里在 `RegisterNatives(ShadowMemory, 7)` 之后追加：

```cpp
#include "shadowdispatch.h"   // native/src/bridge 已在 host target 的 include path 上

// 影子方法分发表 native 绑定（宿主权威；类不在 classpath 时返回 0，不阻断启动）
const int dispatch_natives = mc_shadow_dispatch_bind_jni(env_);
if (dispatch_natives > 0) {
    std::fprintf(stderr, "[host] ShadowDispatch natives bound (%d methods, table=%u)\n",
                 dispatch_natives, mc_shadow_dispatch_table_size());
} else {
    std::fprintf(stderr, "[host] ShadowDispatch natives not bound (class absent or register failed)\n");
}
```

`native/CMakeLists.txt` **无需改动**：`src/bridge/*.cpp` GLOB 自动收录 `shadowdispatch.cpp`；
生成的 `shadow_dispatch_table.h` 由 `shadowdispatch.cpp` 用相对路径 `#include`（表缺失时该 cpp
编译为空表，全部调用明确失败，不阻断既有门禁）。

> 实体坐标绑定目前需要宿主/模组在 spawn 后调 `ShadowDispatch.bindEntity(shadowPtr, slot)`；
> 宿主侧尚无"把实体池槽自动映射到影子 Entity"的路径，属于下一块（不在本 brick 伪造）。


### 8.6 shadow-expand 第二批（2026-12）：实现入口 212 → 686

表结构（ABI v3 仍然 **append-only**，ABI 版本号不变）：

* `mc_shadow_call` 末尾追加 `a6/a7`；新增 JNI 入口 `nCall8/nCallE8`，原有 `nCall/nCallE`
  的签名与 0..6 参数路径**逐字节不变**（旧 Java 树仍可绑定）；
* 生成表新增 `mc_shadow_table_kind[]`（0=未实现 / 1=curated C++ / 2=java_native）以及
  `MC_SHADOW_CPP_HANDLER_COUNT` / `MC_SHADOW_JAVA_NATIVE_COUNT` 两个宏；native 暴露
  `mc_shadow_dispatch_cpp_handler_count()` / `mc_shadow_dispatch_java_native_count()` /
  `mc_shadow_dispatch_implemented_count()`（= 两者之和）；
* `curated-methods.txt` 增加第三列：`<canonicalKey> TAB java_native TAB <rule>`，规则为
  `expr:`（`return <表达式>;`）、`stmts:`（逐字语句，必须 return/throw）、`algo:`
  （同 stmts，但标记为"手工验证的算法复刻"，bit parity 由真值表断言）、`singleton:`
  （返回单宿主世界的 `<class>.shadowSingleton()` 进程级实例）。

新增覆盖分组（都只列数据真在 C++ / 或是真实字节码的逐位复刻）：

1. **Block/BlockState carrier + 生成注册表**：`BlockState.asState()`（blockstate-p0 交接补丁，
   handler 复制 `stateId` carrier 槽）、`Block.defaultBlockState()`（blockIndex → 注册表
   default state）、`BlockState.getBlock()/is(Block)`（stateId → `mc_reg_block_of_state`；
   `is` 用注册表方块身份，等价真实 bytecode 的 `getBlock()==block`）。需要
   `--include net/minecraft/world/level/block/state/BlockBehaviour`，
   让 `BlockState extends BlockStateBase` 从而继承 `getBlock/is`。
2. **Direction 枚举桥扩展**：`Direction$Axis`、`Direction$AxisDirection` 也用 `--enum-bridge`
   （Java 侧是真枚举，C++ 只见 ordinal）：`getAxis/getAxisDirection/fromAxisAndDirection/
   get(AxisDirection,Axis)`、`Axis.isHorizontal/isVertical/choose×3/getPositive/getNegative/
   test`、`AxisDirection.getStep/opposite` —— 每张映射表都是 1.21.11 `javap -c` 的复刻。
   桥接枚举的匿名常量体子类（`Direction$Axis$1..3`）不能被继承，生成器显式剪枝。
3. **Entity.level()**：`java_native singleton:` 规则。真实 bytecode 是 `return this.level;`；
   影子层只有一个宿主世界，因此所有实体返回同一个 `Level.shadowSingleton()` 实例
   （Level 的数据来自宿主桥，不依赖实例槽）。
4. **Level.addParticle / addAlwaysVisibleParticle**：真实 dedicated-server 方法体就是
   `return`（只有客户端子类渲染粒子）；7 参数与 8 参数两种形状分别走 `nCall_7` 与新增的
   `nCall8`，9 参数重载仍在生成期明确拒绝（"more than 8 parameters"）。
5. **Mth.sin/cos/atan2**：`java_native algo:` 复刻。**重要事实（javap 实测）**：1.21.11 的
   `Mth.sin/cos` 是 `SIN[65536]` float 查表（`table[i]=(float)Math.sin(i/10430.378350470453)`），
   `Mth.atan2` 是 `ASIN_TAB/COS_TAB + fastInvSqrt` 近似 —— **不是 `Math.sin/Math.atan2`**，
   所以"直接 `(float)Math.sin(x)`"会伪造出与真实服务端不同的值。复刻体通过内联同一表项计算
   与真实 `Mth` 逐位一致（`mth-expected.tsv` 415 行真值，driver 用
   `Float.floatToRawIntBits`/`Double.doubleToRawLongBits` 断言），且在查表网格点上恰好等于
   `(float)Math.sin(x)`（同一 double 输入 → 同一次 libm 调用，逐位相同）。
6. **java_native 字节码模式批**：`test/dispatch/java/BodyPatternScan.java` 用 ASM 扫真实
   server jar，只把下列"简单体"升级为 java_native（生成体 = 该影子类自己的字段槽访问器）：
   `STORE_SEQ`（`<arg>; putfield; return this`，含 `Optional.of(arg)`）、`GETFIELD_RET`
   （`return this.<field>`）、`EMPTY`（就是 `return`）、`SELF`（`return this`）。
7. **验证链**：`run-dispatch-e2e.sh` 新增 `[1b]` 步——编译 `BodyPatternScan`，对生成表做
   `scan` 再对 curated 做 `verify`：每一条 java_native 行都必须有可识别的真实字节码模式
   （`algo:` 行要求方法真实存在，逐位由真值表断言），否则 e2e 直接失败。

历史证据：[91-shadow-expand-coverage.txt](<reports/91-shadow-expand-coverage.txt>)（前后数字 / 新增清单 / 剩余 UOE 原因）、
[86-shadow-dispatch-e2e.txt](<reports/86-shadow-dispatch-e2e.txt>)（含 [1b] 字节码校验、asState/Block/Direction/level/
particle/Mth 断言与性能）。新运行以 `build/tmp/dispatch-<timestamp>-<pid>/86-shadow-dispatch-e2e.txt`（或显式指定目录中的同名文件）为准。
