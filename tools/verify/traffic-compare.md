# 离线流量比对

比对器读取代理已经生成的抓包。参数接受端点目录，兼容 `capture.jsonl`、`conn*/capture.jsonl` 和 `capture/conn*/capture.jsonl` 三种目录布局。现有抓包运行器仍调用原入口，由它转发到正式源码。

## 两端诊断

```sh
python -B tools/verify/compare_traffic.py --paper <paper> --ours <ours> --out <diagnostic-dir>
```

默认按包数选择主连接，生成 `report.md`、`diff-paper-ours.json` 和时间轴。可加 `--bukkit <bukkit>` 生成第三端主连接差异。退出码 0 表示报告已写出。JSON 记录主连接畸形行数和其余连接名。差异总数与 JSON 样例上限独立，`packets_with_diff` 包含字段或编码有差异的已对齐包对。

## 三端严格验收

```sh
python -B tools/verify/compare_traffic.py --strict --paper <paper> --ours <ours> --bukkit <bukkit> --out <acceptance-dir>
```

- 为三个不同目录中的全部连接读取 `capture.jsonl` 和代理结束时写出的 `meta.json`。有效抓包须非空，两个方向均有数据，序号连续，时间戳单调，元数据计数与抓包一致。损坏行、解码失败、代理错误和缺失抓包均导致失败。
- 按 `conn*` 目录名逐个配对，单文件布局使用 `<direct>`。Paper 和 Bukkit 分别与 AstriumCore 比较。包集合、顺序、字段、编码长度、已记录的压缩信息或时序超出容许值均导致失败。抓包需由相同场景按相同顺序创建连接。
- `--max-timing-delta SECONDS` 指定配对包会话相对时间戳的最大绝对差，默认 2 秒。字段数值差异包含近似相等的浮点值。
- 每次验收写出 `strict-acceptance.json`。退出码 0 表示通过，1 表示证据不完整或存在差异，2 表示参数错误。JSON 保留完整问题计数与有限样例。

严格验收覆盖代理导出的连接、包记录和元数据。tick 对齐、加密链路、原始压缩帧字节、每轮客户端动作和三端环境身份需要独立证据。

## 离线回归

```sh
python -B tools/verify/check-traffic.py
powershell -NoProfile -ExecutionPolicy Bypass -File tools/verify/check-g1.ps1
```

回归使用临时目录和合成夹具。G1 回归启动模拟构建脚本并替换宿主调用。
