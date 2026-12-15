# ListenerProbe（Bukkit 插件加载后可用性夹具）

用于 `tools/server-bench/functional_probe.py`：验证一个“第三方风格”的 Bukkit 插件在
`--plugins` 加载后，配置提取、监听器注册/事件派发与 plugin.yml 命令/权限是否真实可用。

构建（仓库根，Windows）：

```powershell
$deps = Get-Content tools/codegen/deps-cp.txt -Raw
& 'F:/JDK21/jdk-21.0.3+9/bin/javac.exe' --release 21 -encoding UTF-8 `
  -cp "java/rt/build/classes;$deps" -d build/listener-plugin/classes ListenerProbe.java
& 'F:/JDK21/jdk-21.0.3+9/bin/jar.exe' --create --file build/listener-plugin/plugins/ListenerProbe.jar `
  -C build/listener-plugin/classes . -C tools/server-bench/bukkit-listener-probe plugin.yml -C tools/server-bench/bukkit-listener-probe config.yml
```

把 `ListenerProbe.jar` 与 `DemoPlugin.jar`/`DemoGradle.jar` 放入同一 `plugins/` 目录后运行
`functional_probe.py --plugins <dir>`，探针会自动追加 `/lp-probe` 检查；宿主日志应出现：

```
LP_ENABLE config=cfg-ok
LP_JOIN ProbeA
LP_CHAT ProbeA:functional-probe-public-chat
LP_PLACE ProbeA STONE
LP_BREAK ProbeA AIR
[command] ... cmd="/lp-probe" ... reply="LP_CMD lp-probe args=0 marker=cfg-ok"
```
