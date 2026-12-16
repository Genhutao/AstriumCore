# task-198 · 酿造台（1.21.11）

- 依据：`native/CMakeLists.txt:18` 为 C++20；只读真源 `J:/MC-chajian/build/tmp/decompiled/net/minecraft/` 下的 `world/inventory/MenuType.java:12-23`（注册序号 11）、`BrewingStandMenu.java:56-72`（0..2 瓶、3 原料、4 燃料、36 个玩家槽）、`world/level/block/entity/BrewingStandBlockEntity.java:145-190,270-288` 和 `world/item/alchemy/PotionBrewing.java`。不按旧原型解释 1/2 槽。
- 一份烈焰粉补 20 次；启动扣一次，设置 400，再递减 400 gt。匹配瓶同批转换，只消耗一份原料；取消不退燃料。`BrewTime`、`Fuel` 和五槽随原区块保存，重载按槽 3 续酿。窗口数据 0/1 分别是剩余时间/燃料，计时更新不改变点击 stateId。
- `minecraft:potion_contents` 为组件 49，水/粗制的注册号为 0/3；无药水内容不是水。支持注册基础药水；自定义颜色、效果、名称等未实现的输入拒绝转换，原存档不被改成普通药水。不改冻结 ABI。

发布版构建后，从仓库根目录运行（只在临时世界副本写入）：

```text
python tools/server-bench/container_round2_probe.py --skip-gui
python tools/server-bench/brewing_menu_probe.py
```

实测：ctypes 32/32，覆盖 400→1→0、20 次耗尽、换料/取消、部分匹配、三种瓶型、中途和成品重载、漏斗及不支持组件原样保留。双宿主协议实测 type 11、41 槽、组件 49、普通点击/快捷移动/数字键交换、酿造途中取放、三瓶只扣一份、关窗与断线重启。无 overlay 的发布包测试中，满背包关窗掉出实体 5，随后生存破块掉出实体 7；两个实体的 0x61 元数据各保留一瓶粗制药水。
