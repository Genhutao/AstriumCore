# DemoPlugin

Minecraft 插件工程，基于 **maven** 构建。

## 目标平台

| 目标 | 命令（Maven） | 命令（Gradle） | Java |
| --- | --- | --- | --- |
| Paper 1.21.x（默认） | `mvn -Ppaper-1.21 package` | `gradle build` | 21 |
| Paper 1.20.x | `mvn -Ppaper-1.20 package` | `gradle build -PmcVersion=1.20.4-R0.1-SNAPSHOT -PjavaRelease=17` | 17 |
| Folia 1.21.x | `mvn -Pfolia-1.21 package` | `gradle build -Papi=folia` | 21 |
| Spigot 1.20.x | `mvn -Pspigot-1.20 package` | `gradle build -Papi=spigot -PmcVersion=1.20.4-R0.1-SNAPSHOT -PjavaRelease=17` | 17 |

## 构建

```powershell
# Maven
mvn clean package

# Gradle
gradle clean build
```

产物位于 `target/` 或 `build/libs/`，只把**不带 `-sources` / `-dev` / `-original` 后缀**的那个 jar 放进服务端 `plugins/`。

## 目录结构

```
demo-plugin/
├─ src/main/java/com\demo\demo/DemoPlugin.java
├─ src/main/resources/plugin.yml
├─ src/main/resources/config.yml
└─ pom.xml
```

## 注意

- 服务端 API 使用 `provided` / `compileOnly`，**不要**把它打进 jar。
- Folia 下不能使用 `BukkitScheduler`，需改用 `GlobalRegionScheduler` / `RegionScheduler` / `AsyncScheduler`。
- `plugin.yml` 中的 `folia-supported` 由构建参数自动写入。
