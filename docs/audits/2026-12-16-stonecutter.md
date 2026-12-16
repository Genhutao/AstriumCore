# 切石机实测 · 1.21.11 / PLAY 774 · task-202

**PASS，宿主及探针均退出 0。** 在工作树根目录运行（PowerShell）：

```powershell
python -B -u tools/server-bench/stonecutter_probe.py --host build/cutterfix-202/native/mcchajian_host.exe --classes 'build/cutterfix-202/rt;build/cutterfix-202/demo' --jar J:/MC-chajian/build/tmp/server-1.21.11.jar
```

复用已编译的私有 exe、同目录 DLL 和两套 classes。探针只读原版 jar 与 fixture，在 `build/stonecutter-*/world` 创建独立副本，仅监听回环地址。本次 `build/stonecutter-5j3ip8il/host.log:10,107–124` 记录协议 774、三次开窗及关窗后的 46 槽背包同步。以下数据来自探针解析的真实包：

- `0x83` 包体 2066 字节。按配方 ID 排序，逐条与 jar 的 `minecraft:stonecutting` 输入、产物和数量比较：254/254，58 种输入；产量 1/2/4/8 分别为 147/67/32/8 条。
- `0x39` 菜单 24、`0x12` 共 38 槽，`0x13` 属性 0 初值 −1。`0x10` 发送窗口和按钮两个 VarInt，石头 7 项、铜块 5 项逐项核对预览及选中值。换料重置；空选、错窗、−1/7/128 越界、向输出写入及不兼容光标均未产生额外成品。
- `0x11` 右键整批、左键叠加、Shift 连取剩余 3 批，5 石头合计 10 石台阶；旧 state 重放和取空后重试不多给。快捷栏交换 1 石头得 1 石砖，Shift 取出 1 铜块得 4 切制铜块。
- Shift 放入 3 铜块，取一批 8 切制铜台阶留在光标，再关窗两次、重开。剩余 2 铜块和 8 台阶各回包一次，未返还预览；对比完整主背包和快捷栏物品总数，光标及新窗口均清空。

范围：全表核对下发数据，实际按钮及取出验证使用石头和铜块；未覆盖自定义数据包、背包满时的掉落与断线恢复。
