# 世界出生点与酿造台：协议 774 合并回归

`/setworldspawn [x y z [yaw pitch]]` 只更新主世界出生点，不是个人 `/spawnpoint`。命令、Bukkit、加入和重生使用同一份 C++ 快照；广播顺序串行，保存期间不持快照锁。`/save-all` 与停服使用同一存档事务，写失败或保存过程中快照变化时保留脏标记。原 C 结构 `mc_leveldat` 和 `mc_ws_leveldat_patch` 未加尾字段；通过新增入口传入可选俯仰和出生点补丁，旧入口保留。未改共享内存 ABI。

## 本地复验

MSVC C++20 `msvc-x64-rel`、JDK 21，始终在临时世界副本运行。按顺序构建 Java 运行时和原生宿主后：

```text
python -B tools/server-bench/worldspawn_probe.py
python -B tools/server-bench/container_round2_probe.py --out build/container-round4-lead --seconds 30
python -B tools/server-bench/brewing_menu_probe.py
```

- `worldspawn-izstq060` 通过：OP 树、非 OP 拒绝、参数个数、越界及非法数字，负坐标取整、相对及局部坐标、角度规范化；在线玩家收到一次 0x5F 且不被传送；新玩家 0x46/0x5C 和已在线玩家 0x50 后使用新坐标和角度。临时移走副本中的 `level.dat` 后保存报错，恢复原文件再 `save-all flush` 成功，`.bak` 与原档相同。保留无关 NBT；再次改动并重启后新玩家使用新出生点，已有玩家仍回到原位置。
- `container-round4-lead` 57/57，`brew-asphjlyt` 双宿主通过（药水限制见同日酿造台记录）。
- 带监听器的 `functional_probe` OP 45/45、非 OP 36/36，`persistence_probe` 9/9；`command_probe` 带命令插件 466/466。Java 命令执行、命令桥和补全自测 285/285、35/35、12/12。
- 独立回归：生物 13/13、光标 7/7、熔炉 10/10、熔炉持久化默认 10 秒 5/5、漏斗 24/24、世界生成 59/59、流体 12/12、worldsim 两组通过、红石 50/50 与 48/48。熔炉持久化曾以 14 秒运行，离线期间已过 200 刻烧成成品，不满足测试要求的“重启时仍在烧制”，未修改断言或服务器计时。

不涵盖个人床/重生锚、跨维度、出生点避险搜索、任意自定义药水或 ARM64 实机性能。
