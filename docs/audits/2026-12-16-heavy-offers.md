# 1.21.11 Fabric：农夫乐事交易、配置与交互注册

**严格整包从 Netty 基线 83/95、10/19 根变成 85/95、11/19 根。** 新增成功项是农夫乐事与 Fabric screen-handler；后者的监听修复独立记录在 `2026-12-16-registry-listener.md`。这是入口和回调验证，不是游戏内村民交易或 20 人容量证明。

## 做了什么

- 用 1.21.11 服务端字节码和 Tiny 抽取 `VillagerTrades`，按正常、实验和流商原顺序保留全部 297 + 69 + 94 个位置。固定 349 项包括全部农夫报价、两输入兑换、六种谜之炖菜；111 个动态位置（含附魔提供者、群系条件等）请求时显式报错并附池和下标，不能用其它物品冒充。每个固定报价均执行一次有效扣款；独立测第二槽组件不符时两槽均不扣、首槽不足拒付、原始价和需求浮动价、上下限、独立产物、补货和库存。此处扣款不代替商人推进使用次数。
- `ComposterBlock` 的 115 个物品和浮点概率从 `bootStrap` 调用取得，未知项为 -1。补齐村民 4 种食物、HoeItem 的 5 个基础动作、命中与使用上下文、发射器登记及配置。测试覆盖六向发射坐标、自定义配置、拒绝非投射物、锄地下侧和上方阻挡等。观察器只记录方块写入与事件回调参数，不代替世界。未覆盖缠根泥土实际掉物。
- 修复 Fabric 的首次取配置目录行为：按需建目录，不创建替代 JSON、不改模组默认值。修前 `farmer-offers-j6ru6cs_/host.log:719` 无法打开 `config/farmersdelight-common.json`，布尔供应器返回 null，首次真实报价即抛异常。现在冷启动由原模组生成文件；关闭两项交易设置后重启，原来的工厂都不再报价。目录不可创建时仍抛异常。
- UUID 参数实现真实 Brigadier 解析、上下文取值和失败游标；CC:Tweaked 现在可注册命令，但 `/computercraft dump` 要求真实服务器实例，不能把命令存在记为可执行。进服探针对该命令要求 `usable`，进程退出码仍只表示登录和根初始化，需同时看逐项判据。

## 复现与实测

Windows，JDK 21，Python 3.12。使用固定 SHA-512 的整包依赖清单、只读外部依赖、独立临时目录。重型探针各限 1024 MiB、4 核，无兼容占位。目录均相对工作树。

```bash
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh build/fabric-r8p
tree=build/fabric-r8p/classes-real-intermediary
host=build/lite-host/heavy-r5/final/mcchajian_host.exe
named=J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
for p in registry_listener farmer_offers shadow_values shadow_netty; do
  python -B -X utf8 tools/server-bench/${p}_probe.py "$tree" "$host" --named-shadow "$named" || exit 1
done
python -B -X utf8 tools/server-bench/screen_heavy.py "$tree" "$host" --pinned --named-shadow "$named" --only large --require-roots
python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --out-name lead-r8q-join --shadow "$tree"
```

| 证据（相对 `build/`） | 结果 |
|---|---|
| `fabric-r8p-build.log:52–69` | 4397 源，6860 类，javac 0 错，38145 项，分派指纹 `0x55807477F5213032` 匹配，布局 `0x6BECA8462D450A65`。这不是 38145 项均已实现。 |
| `lead-r8q-shadow_values.log`、`lead-r8q-shadow_netty.log`、`lead-r8q-registry_listener.log` | 值探针 720；Netty 独立 80 / 宿主 81；真实 Fabric 菜单 codec 身份和登记回调通过。 |
| `farmer-offers-b_mxc5k2/{host,disabled}.log`、`lead-r8q-farmer_offers.log:4–12` | 真实 FarmersDelight 3.6.16+refabricated 加探针，两次均 39/39，分别 222、89 项。农夫洋葱/番茄 26、高丽菜 16、水稻 20 换绿宝石；流商 1 绿宝石换两种种子之一或水稻。检查的是实际登记的 `FDItemListing`，含标准与实验表。另核验 8 项食物、全部 38 个新增堆肥概率、烂番茄投射配置及肥沃土回调写入目标和 BLOCK_CHANGE。 |
| `heavy-pack/screen-ndshblsv/large/screen.log:1950,2013,2035`、`lead-r8q-large.log` | 110 发现，15 跳过，95 加载，85 成功，10 失败。严格进程退出 1：根失败 big-globe、moderner-beta、fish-of-thieves、friends-and-foes、biomes-o-plenty、oh-the-biomes-weve-gone、frostiful、critters-and-companions。506 MiB 为此启动测量，非稳态。 |
| `lead-r8q-join.log:44,132,352,486–497` | 独立 11 组均进 PLAY，10 组根成功，Friends&Foes 未过；进程退出 1。RoguelikeDungeons 配置重载可用，其他未证明世界内容可用。CC 真实命令回调注册后 `heavy-join/lead-r8q-join/cc-tweaked/host.log:754,870` 仍 `handled=false`，`Server cannot be null`。 |
| `lead-r8q-{fire,fire-standalone,self,chests}.log`、`lead8q-{op,nonop,save}/result.json` | 火焰 206、无 Fabric 的 14 个工具标签与 16 种形状运算，命令 285/285、35/35、补全 12/12、Mixin 37/37，双箱两个独立宿主、45/36/9 回归通过。 |

尚未接通模组物品/方块/实体原生注册、客户端同步及持久化、世界内模组耕作和实际发射、村民 AI 和交易窗口、CC 的真实服务器生命周期。没有取消原版世界的 ID 保护，也没有给模组补造配置、命令回复或库存。
