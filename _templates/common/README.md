# {{PLUGIN_NAME}}

Minecraft 插件工程，基于 **{{BUILD_TOOL}}** 构建。

## 目标平台

| 目标 | 命令（Maven） | 命令（Gradle） | Java |
| --- | --- | --- | --- |
| Paper 1.21.x（默认） | `mvn -Ppaper121 package` | `gradle build` | 21 |
| Paper 1.20.x | `mvn -Ppaper120 package` | `gradle build -Ptarget=paper120` | 17 |
| Folia 1.21.x | `mvn -Pfolia121 package` | `gradle build -Ptarget=folia121` | 21 |
| Spigot 1.20.x | `mvn -Pspigot120 package` | `gradle build -Ptarget=spigot120` | 17 |

## 构建

```powershell
# Maven
mvn clean package

# Gradle
gradle clean build
```

产物位于 `target/` 或 `build/libs/`，只把**不带 `-sources` / `-dev` / `-original` / `-plain` 后缀**的那个 jar 放进服务端 `plugins/`。

## 目录结构

```
{{ARTIFACT_ID}}/
├─ src/main/java/{{PACKAGE_PATH}}/{{PLUGIN_CLASS}}.java
├─ src/main/resources/plugin.yml
├─ src/main/resources/config.yml
└─ {{BUILD_FILE}}
```

## 注意

- 服务端 API 使用 `provided` / `compileOnly`，**不要**把它打进 jar。
- Folia 下不能使用 `BukkitScheduler`，需改用 `GlobalRegionScheduler` / `RegionScheduler` / `AsyncScheduler`。
- `plugin.yml` 中的 `folia-supported` 由构建参数自动写入。
- 在 PowerShell 5.1 里手敲命令时，含小数点的参数（如 `-Pfoo-1.21`）会被拆成两段，所以本工程的目标参数统一用 `paper121` 这种不含点的写法。
