# 环境坑：旧 AppCDS 归档导致 host 静默用旧 rt.jar

## 现象
`fix-ignored-recv` 排查时发现：
```
build/native/cds/* 的旧 AppCDS 归档
→ host 启动时用旧 rt.jar
→ GetStaticMethodID(networkPlayerRespawn) 报 NoSuchMethod
→ Java 侧新加的方法"看起来加了"，但宿主调不到
```

## 为什么危险
- **Java 代码改了、构建绿了、但运行期用旧类** → **静默失败**
- 表现是 `GetStaticMethodID` 返回 null → 该功能整体不可用
- **和 JNI 描述符漂移是同一类问题**：编译期不校验，运行期才知道

## 根因
`scripts/build-native.ps1` 生成 AppCDS 归档（`-XX:SharedArchiveFile`），归档**绑定了当时的 classpath/类内容**。
Java 侧改动后，归档没重新生成 → host 加载旧归档 → 用归档里的旧类。

## 已做的修复
1. `fix-ignored-recv` 删除了过期归档
2. 当前归档由新 Java 类生成、验证通过

## 应该固化进 CI（未做）
```powershell
# scripts/build-native.ps1 里，CDS 生成前校验：
# 1. 所有 java .class 的 mtime <= 归档 mtime
# 2. 否则强制重新生成归档（而不是跳过）
```

**现有保护**：`scripts/build-native.ps1` 有 `[cds] dump 未完成（运行期回退目录 classpath）` 的提示 —— 但它**只在 dump 失败时提示**，不检测"归档陈旧"。

## 同类风险清单（都在"编译期不校验、运行期才失败"）
| 风险 | 检测方式 |
| --- | --- |
| JNI 描述符漂移 | `scripts/verify-jni.ps1`（建议加，当前靠人工）|
| **AppCDS 归档陈旧** | **本次新发现，无检测** |
| `skip-runtime.txt` 改动后未重跑 gen-api | `Sync-GenApiIfStale`（已有）|
| `BlockRegistry.java` 生成物过期 | `gen-registry.ps1 -Verify`（已有）|
| `tags_data.cpp` 生成物过期 | `gen_tags --check`（已有）|

## 建议
给 `build-native.ps1` 加 **CDS 陈旧检测**：
```
if (归档 mtime < 最晚 .class mtime) { 删除归档; 重新生成 }
```
或更简单：**每次 Java 重建后都删除 CDS 归档**（让 host 走"运行期回退目录 classpath"，慢 −18~20% 但绝对正确）。
