# 命令执行、物品操作、地物放置与函数调度

本轮覆盖 Java 命令分派、原生容器仓库和客户端协议。验证使用独立 JVM 类目录、临时世界副本、独立端口与命令存储。文中的数字是该次运行的实测值。

## 可直接验证的行为

| 命令 | 结果 |
| --- | --- |
| `/execute store result score A out store success score B out if data storage demo:test items[]` | 列表含两项时分别写入 2 和 1。空列表使条件失败，两个结果均为 0。 |
| `/execute store result block ~ ~ ~ Items[{Slot:11b}].count int 2 if entity @a` | 在执行维度把匹配玩家数乘 2，写入真实容器槽 11。目标在 store 声明位置解析，后续 positioned 不改变目标。 |
| `/execute if items entity @s weapon.* *` | 返回主手和副手中匹配物品的总件数。支持主背包、快捷栏、盔甲和容器槽组。 |
| `/execute if data entity @s Inventory[{Slot:-106b}].count` | 读取真实副手。背包 NBT 使用存档槽号，装备为 100 到 103，副手为 -106。 |
| `/execute in the_nether run locate biome nether_wastes` | 进入下界时 X/Z 乘 1/8，离开时乘 8。显式 positioned 按出现顺序应用。 |
| `/loot replace block 20 100 30 container.11 2 loot minecraft:blocks/conduit` | 两个目标槽只收到一栈时清空尾槽。越界范围在修改之前拒绝。 |
| `/data modify storage demo:test name set string block 20 100 30 Items[-1].id 10` | 取列表最后一个物品 id 的子串。支持负索引和尾端不包含的结束位置。 |
| `/place feature minecraft:oak 31 176 44` | 检查树干、树冠、土壤和跨区块范围，成功后可在 X=32 读回树叶。 |
| `/place feature example:shrine/marker ~ ~ ~` | 查找启用数据包或已加载模组中的 `data/example/worldgen/configured_feature/shrine/marker.json`，没有对应定义时返回错误。 |
| `/execute on passengers run tag @s add aboard` | 对每个直接乘客分别执行，保留调用者位置、维度和结果保存上下文。 |
| `/particle dust{color:[1.0,0.5,0.0],scale:1.25} ~ ~1 ~ 0 0 0 0 2 force @s` | 下发带 RGB 和缩放值的两颗粒子，按 512 格范围筛选执行者。 |
| `/playsound minecraft:block.note_block.bell block @a ~ ~ ~ 1 1 0.25` | 同维度的远处玩家收到按各自位置调整的最小音量包。 |

### 执行结果

- 每个线程复用基本类型数组作为命令结果栈。权限拒绝仍符合 Bukkit 的“已处理”约定，成功标志独立记录。合法结果包括 -1、整数最小值和 0。
- 终止条件和带 run 的条件共用求值。实体、NBT 标签、物品件数和方块比较分别报告实际匹配数量。masked 比较跳过空气，零个参与比较的方块仍可匹配成功。unless 成立时返回 1。
- score 支持记分项互比、带开口的区间、已有整数比较语法。未设置的分数不会当作 0。存储数值会检查整型范围和浮点溢出。
- /data get 的路径结果取数值向下取整、字符串长度、列表或类型数组长度、复合标签键数。/function 与 /return run 透传显式返回值和失败标志。未显式报告结果的普通成功命令仍返回 1。
- 函数栈共享 `max_command_sequence_length` 预算。内层耗尽预算后，外层不会在命令适配器捕获异常后继续执行余下指令。选择器扩大上下文列表前检查 `max_command_forks`，同一同步调用树内的多层 execute 按新增分支数共同计费。超限时停止后续分支，不回滚之前已生效的独立命令。另有 128 层同步分派深度上限，限制不经过函数的递归。

### 执行者、目标和传送

- 控制台用 `execute positioned 4 90 8` 或 `execute at <玩家>` 建立坐标源。后续 `~` 和 `^`、最近玩家与距离筛选读取该位置。控制台不会因此拥有玩家身份，依赖 `@s` 的命令仍需真实玩家。缺少位置源时拒绝相对坐标。
- `execute run`、函数行和 `return run` 共用维度分派。嵌套命令继承位置、朝向、锚点和维度。调用者的 `store` 只保存最外层分支的最终结果。跨维度适配检查注册的内置执行器身份和权限，拒绝未接入的命令。
- `/spreadplayers` 支持相对中心、`under` 高度上限和同队同点。查询当前维度已加载区块，每次至多取样 1,024 列，先排除危险或空间不足的位置，再搜索满足间距条件的分组落点。找不到完整方案时不移动任何人。逐玩家传送时若有人断开或插件否决，不回滚已成功的独立传送。

- 网络命令通过回执代理发送。解析维度时使用玩家真实实体 ID，显式执行位置和维度由执行上下文提供。需要发包或访问玩家背包时只剥离运行时自身创建的代理，保留原命令发送者的权限检查。修复后在下界对 `@s` 读取维度、查询群系、传送、切换模式、私聊和观察目标均可识别网络玩家。
- 玩家选择器支持 name、tag、team、gamemode、scores、level、distance、x/y/z、dx/dy/dz、x_rotation、y_rotation、limit 和 sort 等参数，逐项解析后再筛选。玩家写入命令使用 @e、@n 时要求显式指定 type=player 或成员仅有玩家的正向类型标签。每个选择器最多 64 项参数。
- `/tp` 与 `/teleport` 支持绝对、相对和局部坐标，以及朝向坐标或目标实体。非零仰角下的局部上方向已校正。切维度请求把目标维度、位置和可选朝向一起传给连接线程，协议 0x46 与服务器保存的玩家朝向一致。
- `/tp`、`/teleport` 和 `/spreadplayers` 的真实玩家目标通过 `PlayerTeleportEvent` 提交，原因是 `COMMAND`。事件可修改位置与朝向。取消时保留玩家原位置与朝向，不发送传送包。
- `/ride`、Bukkit 乘客 API 及 `execute on vehicle|passengers` 使用同一组双向乘坐关系。命令目标限在线同维度玩家。重复、自乘、循环和超容量会失败。插件转移乘客时先校验新载具，失败保留原关系。死亡确立、退出和切换维度均会解绑。
- 原生乘客视图复用装备同步的在线快照，按观察者检查维度、已下发的区块和 64 格水平距离。协议 `0x69` 只在可见列表变化时发送，重新进入范围和新加入的玩家可接收当前有效关系。现有玩家网络槽最多同时发布 64 个带乘客的载具，每个载具最多 4 名玩家乘客。
- `/give`、`/item give` 和 `/loot give` 优先写入玩家的 36 个普通存储槽。背包装满后按玩家所在维度生成有所有者的掉落物，成功发布后才计入交付。断线、掉落容量不足等错误会分别给出已入包、已掉落及未交付数量。`/clear` 和 `/execute if items` 共用物品 ID、标签、数量和受支持组件的匹配逻辑。

### PvP、计分板与客户端血量

- `/damage` 和 `/kill` 先解析 `@s`、`/execute` 和网络捕获包装下的真实玩家。非致死命令伤害在实际扣血后向受伤者同步 0x66，取消、伤害为零及旁观者不会收到本次血量变更。死亡及重生继续由生命周期处理。
- 本地 1.21.11 的 `Player.canHarmPlayer` 与两个调用位置分别核对。玩家互攻使用攻击者正在使用的计分板，飞行箭矢挑选碰撞目标时使用该候选玩家的计分板。队伍禁友伤且双方在对应板内同队时阻止该阶段。主记分板与插件给玩家单独设置的板各自独立。珍珠不参与箭矢的队伍筛选。
- 每块计分板按成员名索引所属队伍。单个、批量、重复加入及注销会维护唯一归属，批量移动按原队伍合并离队通知，再发一次入队。非法空条目在修改前拒绝。独立 `ScoreboardSelfTest` 通过 76/76。索引查询无需按队伍数扫描。
- 新宿主可选调用 `networkArrowTarget`。仅已进行轨迹相交与实际可见性检查的玩家进入判断，调用前已释放观察者锁。拒绝时继续查同一段轨迹的下一个目标。旧宿主保留 Java 碰撞和伤害回调处的判断，无法保证同一段内的第二候选。
- 早期 r247 捕获了 PvP 命中后测试线程晚于固定窗口收到报文，以及两次伤害之间饱和回血。现先确认禁止攻击的报文及宿主拒绝证据，允许攻击时按 0x19、0x29 和真实 0x66 到齐判定。仅在精确伤害序列临时关闭自然回血，保持 20→16→14→13 断言并恢复原规则。增强测试还暴露了命令伤害漏发 0x66，修复后仅目标收到正确顺序，定位后的 `@s` 同样收到自身同步。
- snapshot163 + java-q117 增量的双人 PvP 专项通过 44/44，完整 `command_probe.py --all-feature-presets --give-overflow` 通过 1985/1985。相同快照的 `functional_probe.py` 按目标坐标、拆除序号、窗口 ID 和真实内容等待，管理员通过 54/54、普通玩家通过 45/45。snapshot167 + java-q119 增量的 `player_death_probe.py --crossbow` 全部 9 组通过，含非穿透箭跳过受保护队友命中其后玩家、射手私有计分板阻止近战且无插件伤害回调，以及切板后恢复攻击。

### 计分板运算、触发器与队伍

- `/scoreboard players operation` 支持赋值、加、减、乘、整除、取余、最小值、最大值、交换。算术使用有符号 32 位整数，负数按向下取整计算。先在独立表依序计算目标与来源的组合，全部成功后写回。后面遇到除零时不修改前面的分数，也不为缺失来源建立零分。每次运算最多处理 65,536 对。
- `*` 只展开已有分数的计分板成员。分数读取和选择器过滤不创建空记录。玩家以名称计分，其他实体使用 UUID，离线名称与虚拟名称保持原样。多目标运算把分数之和交给 `/execute store result`。触发型目标默认上锁，`/scoreboard players enable` 只解锁选中的成员，成功的 `/trigger` 消耗一次授权，失败的解析不消耗。分数及解锁状态仍属于运行期主计分板。
- `/team modify` 管理显示名、前后缀、颜色、友伤、友军隐身可见、名称标签、死亡消息和碰撞规则。文本支持普通文字和当前聊天编码器可表达的 JSON 组件。保留旧的 `/team option` 与指定队名的退队写法。省略入队成员时取执行玩家。跨队转移按来源队伍批量移除，再向新队伍发送一次加入通知。客户端收到规则值不代表服务端实体碰撞和死亡消息的所有路径均已采用这些设置。
- 同队保护版本通过完整命令探针 1,987 项。新增用例在 snapshot174、java-q122 和独立命令类覆盖层通过 1,404 项命令自测、85 项计分板自测和 101 项双客户端检查。检查包括 `0x6B` 的转队顺序、标志位、可见性、碰撞、颜色复位与彩色前缀，也验证离线名称、同一玩家的 UUID 与名字、跨队操作、权限拒绝和分数结果。

### 退出与在线存档

- `/save-all flush` 与玩家退服并发时，原生连接在退出事件和菜单结算结束后通知 Java，再取消在线存档会话注册。服务端批量保存按玩家实例串行化在线检查点和退出写入。已经开始退出保存时，读取同一次写盘的结果，避免重复开启关闭中的会话。实体 ID 复用不会沿用上次结果。插件直接调用 `Player.saveData()` 时仍需有效在线会话。
- 整批等待退出结果的总预算是两秒。调用方持有玩家、背包、末影箱或能力状态监视器时拒绝等待。超时、中断、文件变化、写盘错误、快照不完整均保留失败状态。旧宿主缺少可选回调时沿用在线检查点路径。
- `tools/server-bench/PlayerSaveGateTest.java` 验证失败、超时、持锁、中断和复用场景。常规 `command_probe.py` 保留两人在线保存，再让 ProbeB 退出后立即执行一次 flush，从压缩 NBT 读取第 9 格的 37 枚紫水晶碎片。原先同一时序的双客户端测试曾出现 60/61，修正后重放通过，并在后续带存档检查的 65 项和 101 项测试中继续通过。

### 声音与粒子

- `/playsound`、`/stopsound`、`/particle`、Bukkit 的 Player 和 World 方法以及 Adventure 声音接口共用定向投递。命令使用执行源维度、朝向与坐标，支持 `~` 与 `^`。原生发送前在连接锁内再次检查维度和切换状态。返回值为实际成功入队的玩家数。相同内容只编码一次。单人按实体编号直达，多人按最多 256 个目标分批跨 JNI。空表和无效目标不会触发广播。每批在目录锁内取得连接引用，随后逐连接校验，仍由各自写线程处理压缩和加密。
- 协议 774 的 1,838 个内置声音可按注册名、Bukkit 静态字段、`Sound.valueOf`、`Sound.values`、`Registry.SOUND_EVENT` 与 `Registry.SOUNDS` 访问。运行 `python tools/codegen/sound_fields.py --check` 可验证字段与编号。位置声音用 `0x73`，跟随在线玩家的声音用 `0x72`，停止声音用 `0x75`。`/playsound`、Bukkit 的字符串和 Adventure 接口均支持资源包命名空间。命令省略音源时默认 `master`，省略目标时只发送给玩家执行者。合法但未注册的声音名使用内联标识符，省略命名空间时按 `minecraft` 处理。服务端无法知道接收客户端是否已安装对应资源。
- 世界广播与命令声音半径为 `16 × max(1, volume)` 格。超距且 `minVolume` 大于 0 时为每名听众单独计算朝声源方向 2 格的备用位置。普通粒子和强制粒子分别以 32 格和 512 格检查玩家所在方块中心。直接向 Player 发送的声音和粒子仍检查对应维度。`Player.stopSound` 作用于该玩家自己当前的世界。
- `0x2E` 覆盖 115 个注册类型，包括 97 个无参数类型和 18 个带参数类型。命令支持含空格的 SNBT、颜色整数及向量、粉尘过渡、法术、方块状态、物品栈、轨迹和振动目标。`Particle.builder()` 支持接收者、来源、距离、颜色、额外数据与独立克隆。类型、浮点数、目的地和粒子参数先校验再发送。
- 实体声音源与振动实体目的地当前限已联网的玩家。振动也支持方块目的地。物品粒子复用既有物品组件编解码，限可编码的原版栈。没有通用模组实体跟踪或自定义粒子注册功能。

### 玩家专属的方块预览与世界效果

- `Player.sendBlockChange`、`sendBlockChanges`、`sendMultiBlockChange`、`sendBlockDamage` 和 `sendSignChange` 只向指定玩家发送协议包。原生在连接锁内核验维度和已发送的区块范围。客户端正在切换视野、没有稳定区块范围或目标区块在视距外时不发送。预览不改服务端方块、光照和存档，也不会在客户端重新加载区块后自动重放。
- 单个预览使用 `0x08`。列表或映射请求先验证输入，再按每个 16 × 16 × 16 区段分组发送 `0x52`。同一格最后一次出现的状态生效。`0x05` 支持指定破坏者 ID，进度为零会清除裂纹。告示牌 `0x06` 支持四行普通文本和 Adventure 文本、颜色、发光及格式。现有文本编码器支持文本和翻译组件，交互事件和超长的 NBT 字符串会报错。
- `Material + byte` 重载仅接受默认数据值 0。其他状态使用 `BlockData`。告示牌接口目前发送普通告示牌的正面内容，没有实现任意方块实体载荷。
- `World.playEffect` 和 `Player.playEffect` 发送 `0x2D`。保留 95 个 API 枚举常量和 82 个当前 ID 映射。13 个历史常量已退出当前 ID 表，发送时拒绝，避免同 ID 的无关效果。支持原始整数及适用的朝向、轴、物品类别、方块状态、布尔值和颜色参数。世界效果默认半径为 64 格，也可指定半径。

### 方块操作和跨维度存档

- `/setblock`、`/fill`、`/clone` 使用执行源的维度。支持 `~`、`^`、`execute positioned` 和 `execute in`。坐标先校验再计算体积和目标边界，覆盖范围内每个区块必须已经装入。区域体积上限取 max_block_modifications 与 262144 中的较小值。移动可以额外清除相同数量的源位置。
- `/fill ... replace #minecraft:logs[axis=x]`、`/clone ... filtered #logs` 和 `/execute if block ... #logs` 共用原生标签表。未知标签被拒绝。克隆可选 normal、force 或 move，默认 normal 拒绝重叠。force 与 move 在写入前读取完整源，move 只清空实际参与复制且不同时充当目标的位置。
- Java 阶段先读取批量快照，再派发可取消的 BlockPlaceEvent。所有维度的事件都使用实际注册的 Bukkit 世界，方块、邻居和状态快照来自目标维度。取消或禁止放置会拒绝整批。原生提交重新检查所有目标和复制源的状态及容器版本，再准备容器节点与脏区块。写入失败会逆序尝试撤销当前批次，成功后才登记本维度的 0x08/0x52 更新。插件在回调中自行触发的外部操作不在撤销范围。
- 受管理容器复制保留物品完整 NBT、计时器和扩展字段，改写 x/y/z 后分配新的容器版本。单批最多触及 8192 个容器位置，冷读 32 次，实体数据读取预算 32 MiB。未开封战利品、损坏容器、复制或破坏已知但未支持的方块实体、destroy 替换非空容器会明确拒绝。允许用空白状态放置未托管类型，命令仍不能读写它们的完整实体数据。普通 destroy 的物品生成在方块提交后发生，容量耗尽会报告掉落中止。
- `/execute if blocks` 在目标维度比较最多 32768 个方块，受管理容器同时比较槽位、计时器和自定义字段。单次冷读最多 32 次、数据读取预算 16 MiB。其他方块按状态比较。下界和末地的命令修改会保存到各自区块并向对应玩家广播。火把在两个维度的方块光照以及移除后的变化已单独验证。

`/data`、`/item`、`/loot` 与 `/execute store ... block` 解析执行维度，显式改变维度后，先前绑定的目标保持原维度。原生读、写、复制与载荷接口保留主世界委托。脏区块按实际存储维度标记，已验证纯物品变更也能写回对应的区域文件。

### 谓词、天气与世界对象

- /execute if predicate 和 unless predicate 与物品修饰器共用条件解析。读取启用数据包或模组的 predicate 与 predicates 目录，支持 reference、inverted、all_of、any_of、random_chance、固定整数 value_check、time_check、weather_check、entity_scores、entity_properties 及 location_check。只允许 this 玩家作为实体源。位置可检查范围、整数偏移、维度、群系或群系标签、方块 ID 或标签、精确属性。未知字段和循环引用会在执行前拒绝。
- 玩家选择器允许重复 predicate 选项，支持取反，例如 `@a[predicate=demo:ready,predicate=!demo:blocked]`。每个条件都以候选玩家及其实际坐标为执行源。同一个选择器中的条件共享输入和展开预算。即使候选为空，仍先验证全部引用。
- entity_properties 支持 mainhand、offhand、head、chest、legs、feet 六个玩家装备槽。items 可用物品 ID、现有原生物品标签或列表，空槽按 air、数量 0 处理。count 使用整数或上下界，components 和 predicates 分别比较完整值与受支持的部分值。物品身份和数量匹配后才为需要组件的条件取背包副本。
- 独立谓词最多展开 128 个节点，深度上限 16。单份资源限 128 KiB，合计 512 KiB。自动 load 与 tick 函数按数据包代次缓存已解析条件及物品修饰器，上限共 64 项和估算 4 MiB。执行者、位置、天气、随机数和查询结果仍按每次调用重新获取。物品条件与外层修饰器共用读取及展开预算。
- 手动命令出现多个执行分支时，所有分支及嵌套调用共用一个临时命令解析缓存。这个缓存对谓词和修饰器使用相同的 64 项与 4 MiB 限制，按资源类型和完整 ID 区分同名资源。同时保留最多 32 个、合计不超过 32,768 字符的选择器解析结果。每次分支重新检查选择器权限、读取玩家列表、求值和绑定执行者。数据包重载会使旧程序失效，最外层命令返回时释放临时缓存。直接编辑文件而未重载时，手动命令的下次独立分派会重新读取。
- /weather 和 Bukkit 世界设置方法在主线程派发 WeatherChangeEvent 与 ThunderChangeEvent。若事件被取消，或监听器自行修改了原天气或时长，外层操作停止发布。命令取消可用 execute store success 检查。插件可以单独读取和修改晴天、降水和雷暴计时，正常停服保存到 level.dat。各维度沿用同一套世界时钟。原生天气即将自然切换时才跨 JNI 派发 NATURAL 事件，事件处理过程中仍可读取切换前的天气。取消后按当前阶段的固定周期延后再次尝试，其余未到期计时器照常推进。插件主动重设计时或暂停自然天气循环时优先保留插件的更改。当前沿用项目已有的固定天气周期。
- world_handle_probe.py 从两个网络玩家触发普通 Bukkit 插件。插件按名称、UUID、NamespacedKey 和 Adventure Key 取得相同的世界对象，校验玩家所属维度、环境与可用高度。它对三个世界的同一位置分别设置不同方块，再核实事件取消、失效快照更新被拒、有效快照提交、最高方块、群系和火把亮度。重启后重复只读查询。

### 容器与背包

- `mc_be_data_snbt_versioned` 在读取权威快照时同时返回版本和实际槽数。没有持久化实体的容器方块可读为空快照。酿造台的五个槽均可寻址，包括燃料槽。
- `mc_container_commit_items` 在一次仓库加锁下验证完整槽表、版本、来源槽唯一性和物品身份，构造候选后才发布差异。旧版本返回 -2，非法更新返回 -1。原地改数量或移动条目保留对应的原生组件负载。显式战利品替换创建新栈。
- /data merge、modify、remove 和 /execute store block 共用容器写入逻辑。非 Items 字段不能修改。/loot insert 先提交整批槽位，成功后再生成溢出掉落物。掉落物生成失败会单独报告，不能撤销已经提交的容器写入。
- 玩家背包的命令读取仅返回值视图或独立副本。读取不暴露活跃 ItemStack，也不会把可交易的槽位标成不可信。普通 Bukkit getter 仍按原有契约公开可变引用。无法完整解码的物品可查询身份和数量，复制其组件时明确拒绝。
- /data modify ... from 复制源树，避免自引用与跨字段共享可变对象。列表支持负下标、通配符和有类型的复合过滤，键可带引号。字符串来源支持字符串和数值。命令存储写入失败时丢弃未提交缓存，自测存储根使用自动清理的临时目录。

### 末影箱命令与玩家数据

- `/item replace|modify|clear` 和 `/loot replace entity` 识别 `enderchest.0` 至 `enderchest.26`。末影箱独立于普通背包和世界坐标。玩家名、选择器与执行代理使用同一私人存储。范围替换只重编码目标槽和插件已改动的活引用，并且只提交一次菜单修订。
- `/execute if items entity @a enderchest.* apple` 统计实际物品件数，支持物品组件过滤。`/data get entity <玩家> EnderItems` 与 `/data modify storage ... set from entity ... EnderItems` 读取有大小和深度限制的独立 NBT 副本。损坏或无法往返编码的存档拒绝读取和命令写入，原始数据继续保留。
- snapshot138 + java-q92 通过 1291 项命令自测和完整协议探针 1813/1813。双人同时开箱后，命令复制带耐久的剑、替换连续槽位和清空物品，只有目标窗口出现预期内容。旧修订点击被拒绝，切换三维后写入两枚苹果，冷启动能再次读取。第三个账号的受保护末影箱在四条读写命令被拒后仍保持原字节。`ender_chest_probe.py` 共 169 项检查和 144 项插件断言。结果见 `build/tmp/continuation/commands/command-ender01/result.json` 及 `endermenu-01.log`。

### 已加载实体的只读查询

- /execute if 或 unless entity、if 或 unless data entity、/data get entity 和 /data modify storage 的 from entity 来源支持按 UUID、@e 和 @n 查找可见于世界 API 的生物、掉落物、经验球、箭与投掷物。玩家从在线注册表枚举，避免世界句柄重复计数。按距离、范围或坐标筛选时只读执行维度，无位置限制时枚举已挂载维度。查询不会为了匹配选择器而生成区块。
- 实体位置、朝向、速度、落地状态、UUID 和维度来自实时句柄。生物可再读 Health，掉落物提供 Item、Age、PickupDelay 及有值的 Owner 和 Thrower，经验球提供 Value、Count 和 Age。生物网络 UUID 仅在当前实例的存活期内稳定。tag 和 predicate 条件目前要求玩家上下文。
- /loot ... kill <目标> 只计算现有生物战利品表，复用执行者主手的抢夺与火焰附加等级，不伤害目标、不消耗耐久。原生只读句柄暂无生物燃烧状态，该条件按未燃烧处理。未暴露的实体类型、没有表的目标、玩家和非生物目标明确失败。
- snapshot141 + java-q95 的独立叠加测试覆盖实际网络 UUID、主世界和下界同位置的两头牛、执行位置、掉落物、数据读取与查询权限，共 59/59。配 java-q96 的 player_death_probe.py --orb-api 通过，包含经验球网络 UUID 查询、合并数量、末地隔离和拾取消失。见 build/tmp/continuation/commands 下的 entity-02/result.json 和 queryorb-01.log。

- 投射物的 Owner、HasBeenShot 与离开发射者后的 LeftOwner 来自真实句柄。普通箭、光灵箭可读取 life、inGround、pickup、damage、crit、PierceLevel、item 和有值的 weapon，光灵箭额外暴露 Duration。末影珍珠、经验瓶、蛋和雪球读取大写的 Item，保留蓝色蛋和棕色蛋的不同物品 ID。查询使用运行期实体 ID 与网络 UUID，无额外模拟实体。

### Bukkit 标签和命令查询

- 协议 774 的静态基础来自项目已有的 Update Tags 数据与同版本注册表顺序。生成器核对完整与精简配置共享的五类集合，另核对完整配置的伤害类型。使用本机版本匹配的服务端和 Paper API，运行 `python tools/codegen/gen-tags/generate_bukkit_tags.py --server <server> --check` 可复查二进制索引、标签常量和 Fluid、GameEvent 的绑定。
- 488 个标签合计 6,239 条成员关系。方块 204 个，物品 198 个，实体类型 46 个，流体 2 个，游戏事件 5 个，伤害类型 33 个。Bukkit 的 Tag 提供前五类的 466 个常量，包括 11 个别名。伤害类型使用 Bukkit.getTag 的 damage_types 名称。实体类型、流体、游戏事件和伤害类型同步提供带 RegistryKey 的 Paper 查询。
- 世界数据包和已发现模组中的标签支持嵌套、追加、replace 和可选条目。按资源代次建立快照，重载或切换数据包后，已持有的标签句柄会读取新成员，原先返回的不可修改集合保持原值。单个损坏或循环的图不会阻断无关标签。没有对应 Bukkit 句柄的模组内容不会创建假对象。内置标签取自已展开的成员集合，未记录的内置父子依赖没有二次展开。此处未更改入服时的客户端静态标签帧。
- `@e[type=#minecraft:arrows]` 与 `@a[ type = ! #example:exclude ]` 使用相同成员图。内置命令允许选择器参数之间出现空格，仍执行权限检查。`/execute if block`、`/fill ... replace`、`/clone ... filtered`、`/execute if items`、`/clear` 以及位置和装备谓词在读取时使用同代的标签成员。方块筛选复用方块索引对应的名称，物品筛选为每个条件仅绑定一次成员集合。旧版原生别名保留后备查询。

### 选择器、进度和实体数据

- `Bukkit.selectEntities` 和 `Server.selectEntities` 返回单独的可修改列表，结果使用真实玩家对象。插件代码以指定发送者为查询原点，按本机 Paper 的插件查询方式解析选择器。直接运行命令仍检查发送者的选择器权限。切换执行者后再次检查有效执行者的权限。
- `advancements={story/mine_stone=true}` 支持完成状态，`advancements={story/mine_stone={get_stone=false}}` 支持各项条件。查询读取当前服务已有的进度定义和玩家进度，不会授予奖励。未知定义和条件在选择写入目标之前被拒绝。
- `nbt=` 可重复并使用否定。复用实体只读投影和 SNBT 的带类型子集比较。按筛选条件指定的顶层键读取，普通背包数量和物品 ID 查询不解码组件。显式查询不透明物品的组件时拒绝执行，防止否定条件反选出数据不可读的玩家。单个选择器最多 8,192 个字符、32 层括号，每次筛选共用 262,144 次 NBT 比较额度。
- 玩家背包和手持物品现在可读取能无损编码的组件。方块容器的 `/data get block` 仍只显示 Slot、id 和 count。验证容器的自定义组件请使用 `/execute if items block`。

### 插件战利品与库存填充

- `Bukkit.getLootTable` 可按键查找内置和活动数据包战利品表。Paper 1.21.11 的 224 个 LootTables 枚举值及其键与项目自带的资源逐项核对。运行 `python tools/codegen/gen-loot/generate_bukkit_loot.py --check` 可复核。枚举键覆盖和表内所有条件、物品变换的求值能力分别统计，未支持的功能仍沿用命令求值器的限制。
- `LootContext.Builder` 捕获位置副本，支持显式幸运值、被掠夺实体、击杀者和抢夺等级。生成使用调用方提供的 Random，包括随机数量、附魔、损伤和物品散布。抽取次数加上向下取整的幸运值与奖励抽取乘积，条目权重按质量与幸运值调整后向下取整，负值按零处理。超出计算预算时拒绝继续。
- `populateLoot` 返回独立物品列表。`fillInventory` 在选择空槽前触发可取消的 LootGenerateEvent，允许监听器替换结果或嵌套填充。仅选择未占用的储存槽。事件和随机回调在库存写锁外执行，提交前重查目标槽。玩家装备和副手不参与。内置容器通过既有的整批写入路径更新，第三方 Inventory 使用其 setStorageContents 实现。物品栈多于空槽时仅填满可用槽，未实现自动重填计时或未开箱战利品种子存档。

### 方块战利品与容器分配

- `/loot give`、`spawn`、`insert`、`replace` 支持 `mine <x> <y> <z> [mainhand|offhand|<物品>]`。例如 `/loot insert 19 145 20 mine 18 145 20 offhand` 取执行维度的方块 ID 和属性，按玩家副手计算战利品，不拆方块、不消耗工具。支持相对和局部坐标，未加载的位置明确失败并保持未加载。
- `/loot insert` 按槽位顺序填入空槽或物品类型、组件字节均相同的堆叠剩余容量。只对物品类型与容量匹配的现有堆叠查验完整组件负载，保留未改动的既有组件原始字节。每次分配用同一容器版本提交。空间不足时只掉落剩余数量，防止部分放入后重复投放整栈。
- 工具快照与实际挖掘共享，支持现有战利品求值器中的物品身份、剪刀、精准采集、时运和方块状态条件。方块实体组件及状态复制、未实现的动态掉落和其它未支持的战利品函数仍受求值器限制。`mine` 不执行破坏事件、掉落经验或容器内容转移。
- snapshot135 + java-q91 的 `command_probe.py --all-feature-presets --give-overflow` 通过 1781/1781，宿主正常退出。新增 62 项覆盖数据包条件、主副手、显式精准采集、双层台阶、同坐标跨维隔离、权限、加载边界与拒绝后不改变目标。发射器仅剩一个空位时投放四粒南瓜种子，实际增加一粒，客户端 0x61 收到另外三粒。结果见 `build/tmp/continuation/commands/command-loot01/result.json`。

### 钓鱼战利品和批量组件

- /loot ... fish <表> <方块坐标> [mainhand|offhand|物品] 支持相对与局部坐标、真实工具附魔和位置条件。按指定位置的方块中心、维度及实际群系匹配。命令未创建鱼钩，开放水域鱼钩条件不会凭空成立。命令上下文的运气取零。已验证 gameplay/fishing、gameplay/fishing/fish、gameplay/fishing/junk 和 gameplay/fishing/treasure。单独调用宝藏表也会使用对应的附魔规则。
- 每次求值按表名复用本次已解析的 JSON。权重抽取先筛掉不符合条件的条目，再从剩余权重中选择，外层条件每轮只抽一次。空条目可以成功终止 alternatives。嵌套引用共享 65,536 的工作预算、128 个唯一表和 1,048,576 个字符，最大输出 512 栈。超限在生成或写入目标前失败。
- 命令战利品的耐久、基础药水、名称、描述、附魔书、自定义数据等复用物品修饰器校验。带组件的槽位通过可选 worldContainerCommitWithPayloads 一次提交，整批新载荷上限 2 MiB。旧版纯物品 ID 和数量路径继续使用原签名。新宿主支持旧运行时，缺少组件批量接口的宿主拒绝带组件的批量写入。
- snapshot144 的 container_command_probe.py 原生测试 155/155，检查两种药水、负长度、总量上限、末条无效载荷、冲突来源、过期版本、磁盘重载。双人钓鱼专项通过 41/41。snapshot147 + java-q100 的 command_probe.py --all-feature-presets --give-overflow 通过 1903/1903，宿主正常退出。见 build/tmp/continuation/commands 下的 container-wire-01.log、fish-01/result.json 和 command-fish01/result.json。

### 战利品数量、熔炼和精确坐标

- `/loot spawn` 仅在 X、Z 是绝对整数时加半格，保留 Y、小数、`~` 和 `^` 的实际位置。通过执行维度的 `World.dropItem` 直接创建物品，保留组件。容器溢出仍沿用随机散落。双端测试核对 0x01 实际 XYZ，Y 允许发布当刻的高度或首次物理更新后下降 0.0392 格的高度。
- 逐条目、池、表、外层引用依次应用函数，最后才按堆叠上限拆栈。支持有名和内嵌嵌套表、常量、均匀和二项分布、`limit_count` 单边和双边范围、抢夺按等级乘浮点提供器后四舍五入再按可选上限裁剪。时运支持矿石、均匀和额外二项试验。多个附魔谓词要求分别满足，单条谓词内的多个候选附魔允许任一匹配。重复表、函数、条件和二项试验共享预算。数量越界、颠倒上下限和超出预算会阻断整次求值。
- `furnace_smelt` 使用当前 RecipeRegistry 中的炉熔炼配方，支持材质、多选、原生物品标签和带组件的精确选择器。输入数量沿用，找不到配方保留原物品。每个注册快照按需构建索引，按输入材质缓存标签候选。增删和覆盖在一次状态发布中同时更新 ID、结果、迭代器和熔炼查询。旧有运行时未注册的模组原料、未知标签与自定义谓词选择器不推测结果。
- snapshot149 + java-q104 增量验证。fish-04 通过 81/81，entity-03 通过 60/60。overlay100 命令自测 1321/1321，`command_probe.py --all-feature-presets --give-overflow` 通过 1944/1944 并正常保存退出。结果见 `build/tmp/continuation/commands/command-fish02/result.json` 和 `build/tmp/continuation/commands/selftest-100/test.log`。

### 战利品附魔与三叉戟

- 战利品和物品修饰器共享 `enchant_randomly`、`enchant_with_levels`。可从单项、列表或附魔标签中选取。随机附魔默认按物品兼容性筛选，等级附魔按修正等级、附魔权重和互斥关系筛选。书本写入储存附魔。候选计划不缓存随机结果。
- 函数与附魔标签共享数据包合并、替换、可选条目、查环和配额。单个标签层最多 128 KiB，一次解析最多 1 MiB、4,096 项、16 层嵌套。启停数据包及 `/reload` 会刷新 Bukkit 宝藏、诅咒、可交易和可发现标记。已验证自定义宝藏标签的启停。
- 修正了把附魔互斥标签展开成两两互斥的错误。三叉戟可同时拥有忠诚和引雷，激流与二者分别互斥。两套生成器使用相同判定。铁砧实测结果槽出现双附魔，消耗 8 级，冲突组合无结果。
- 独立对照程序 `tools/server-bench/enchantment-reference/EnchantmentReference.java` 使用本地 1.21.11 服务端 jar 作为输入。43 种附魔、128 个合法等级、1,504 个物品、64,672 个适用性组合和 1,849 对互斥判定合计 67,838 项全部通过。程序只读参考数据，不分发游戏包。见 `build/tmp/continuation/commands/ench-ref-03/result.log`。
- 实服记录位于 `build/tmp/continuation/commands`。snapshot156 + java-q111 的 fish-07 通过 112/112，world_handle-13 双启通过 423/423，anvil-02 通过 13/13。snapshot161 + java-q113 增量复验 enchanting-02 通过 16/16。附魔台布置仅在相同动词明确收到 Java 命令通道未执行的回执后退避重发两次。超时无回执、待定、限速和执行异常不重发。

### 战利品定义缓存与基准

- 真实方块、实体掉落和自动函数按资源版本复用已解析的只读定义。512 槽直接映射缓存同时覆盖不存在的表，只收录 ID 长度不超过 256、源码不超过 4,096 字符、工作量不超过 256 的小表。手动命令按次读文件，单条分叉命令内可复用 32 槽局部缓存。每次实际抽取都重新构建上下文、计数和输出。启停数据包与 `/reload` 令存在和缺失记录一起过期。
- 共享严格 JSON 读取器在创建对象树前拒绝超过 64 层和 65,536 个节点的输入。战利品表单文件另限 1 MiB，数据包内指向包外的链接会被拒绝。读取已选表发生 I/O 错误时不能把低优先级结果缓存为有效定义。8 线程首次读取内置石头表复现了旧版只返回 1/8 的竞态，调整初始化后全部 8/8 读到。试验分别见 `loot-perf-base02` 与 `loot-perf-warm03`。
- 微基准为 `tools/server-bench/LootEvaluationBench.java`，参数为新的空目录路径和 1200。独立 JVM 使用 2 个活动核心、192 MiB 堆、串行 GC 和第 1 级编译。每个场景预热 600 次、测量 1,200 次，交错启动三组 java-q111 和同版加 overlay108，以中位数统计。对照测量两侧都用 `--skip-cold` 单独排除旧版初始化竞态检查。每轮验证实际物品和数量或缺失结果。用时受同机磁盘争用影响，不能换算为整服吞吐量。结果见 `build/tmp/continuation/commands/loot-perf-{base,warm}0{4,5,6}/result.log`。

| 场景 | 旧版 ns/次 | 新版 ns/次 | 旧版 B/次 | 新版 B/次 | 分配减少 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 数据包方块 | 489362 | 9399 | 33824 | 2872 | 91.5% |
| 数据包实体嵌套表 | 678249 | 8255 | 47224 | 2872 | 93.9% |
| 内置石头 | 462665 | 6192 | 76720 | 2552 | 96.7% |
| 缺失方块表 | 342258 | 1322 | 24032 | 512 | 97.9% |
| 手动命令上下文 | 476448 | 274546 | 33896 | 27968 | 17.5% |

### 物品复制和物品修饰器

- `/give ProbeB enchanted_book[stored_enchantments={"minecraft:mending":2}]` 可用 `/clear ProbeB enchanted_book[stored_enchantments={mending:2}] 0` 查询，也可用 `/execute if items` 作等级区间测试。`set_enchantments` 修改附魔书时优先采用储存附魔。读取仅含普通附魔的旧式附魔书时兼容原字段，修改后迁移。两个字段同时存在时保留普通附魔。单本普通书可转为附魔书，整叠转换会因无法容纳剩余书而拒绝。

- `/item replace` 支持玩家槽或执行维度中已加载的容器槽，来源为 `with <item> [count]` 或 `from ... [modifier]`。空源可清除目标。单槽数量上限取实际物品最大堆叠数与 64 的较小值。
- 跨容器的无修饰复制在同一原生锁内复核源、目标两个版本，再复制完整组件字节。玩家与容器互转经 `ContainerStackCodec` 验证可无损往返。不能解码的组件在这些转换及修改中会被拒绝。单槽操作与整批容器提交使用同一个版本源。
- `/give`、`/item give`、`/item replace ... with` 解析内联组件。组件在独立对象上验证，最多 64 个，重复名称、未知组件、类型冲突和超限数量不会覆盖目标。
- `/item modify` 与带修饰器的 `/item replace ... from` 读取启用数据包或模组的 `data/<namespace>/item_modifier/<path>.json`。支持数组、sequence、reference、set_count、limit_count、set_item、set_damage、set_enchantments、enchant_randomly、enchant_with_levels、set_components、set_custom_data、set_name、set_lore、set_potion。已覆盖 constant 和 uniform 数值提供器及 random_chance、inverted、all_of、any_of 条件。引用循环、过深或过大输入和未支持的战利品上下文会显式失败。
- 多目标先准备独立物品后逐玩家写入。命令结果分别以替换目标数和实际修改数计。跨玩家操作没有全局事务。

### 函数、标签与调度

- `/function` 和 `/schedule function` 支持 `#namespace:tag`。合并目录数据包与已加载模组的 `tags/function/*.json`，尊重 replace、可选引用、嵌套和首次出现顺序，重复函数只执行一次。循环、缺少必要成员或超过资源限制时拒绝整组调用。
- 每个成员有独立的 return 帧，函数组共享命令链预算。有成功显式返回时合计这些整数，只有失败返回和未返回成员时报告失败。无显式返回的普通函数沿用项目默认值。
- `/function demo:read {count:3b}` 和 `/function demo:read with block 20 167 20 Items[{Slot:11b}]` 都可以为 `$return $(count)` 提供参数。还支持 `with storage` 和 `with entity`，路径须选出一个复合标签。先展开整组函数，缺参时不执行此前的命令。文本按值替入，整数不带类型后缀，嵌套 NBT 保留类型。单次展开不递归替换参数中的占位符。宏不能直接调度，可以调度传递参数的普通包装函数。
- 单个函数限制为 2 MiB，同组原文合计 8 Mi 个字符。宏展开单行最多 32,767 个字符，整组限 65,536 次替换及 8 Mi 个展开字符。函数调用栈按估算大小限制为 64 MiB。宏预检不等同于完整命令语法预检，运行期命令失败无法回滚早先命令。
- `#minecraft:load` 与 `#minecraft:tick` 读取后保留解析结果。自动标签内部的嵌套函数共用一个按最近使用顺序淘汰的模板缓存，上限 256 项、估算 8 MiB。只缓存源模板，每次调用重新读取宏参数。启用、禁用数据包或 `/reload` 后在下一次世界 tick 刷新。手动调用仍直接读取源文件。
- 调度使用绝对世界游戏刻。时间可用小数和 t、s、d 单位，缺省按游戏刻计算，按最近整数刻取整，拒绝零延迟与溢出。相同名称和截止刻只登记一次，异名同刻按插入顺序执行。冻结不重复执行，回拨后不会重放已消费记录。`schedule clear` 返回移除数量，登记返回截止刻对 2,147,483,647 取余。
- 每世界在 `data/astrium_scheduled_functions.tsv` 写入带校验的操作日志。内存按截止刻及任务名各建一个有序索引，未到期不遍历全队列。最多 65,536 条待执行记录，日志定期压缩。截断、校验失败或检测到外部更改时禁用该队列，保留原始文件供人工检查。独立 JVM 没有存档上下文时只使用内存。
- 正常关服和重启已验证。文件格式为本项目独立格式，未读写原版 `level.dat` 中的 ScheduledEvents。到期记录先写入消费操作再逐项执行，故单个回调运行中断电时可能丢失尚未运行的同批任务。没有跨进程事务、断电原子性或外部任意并发编辑保证。

### 地物放置

命令先按当前数据包顺序查找目录中的 JSON，再查已加载模组的资源索引，最后才使用内置配置。禁用或重新启用目录数据包会影响命令和补全。预置参数按本地 1.21.11 元数据核对，服务端不依赖额外原版资源包。当前有 46 个内置 ID，包括 4 种树、5 种堆、4 种单方块植被、2 种草丛、1 种林地岩石及 30 种矿脉配置。

| 数据包类型 | 当前能力 |
| --- | --- |
| `simple_block`、`block_pile` | 支持固定状态、按权重采样、按轴随机旋转。常见双格植物先检查上下两格，放置时分别写入正确的 half。 |
| `tree` | 直树干、双层空间检查、blob / spruce / pine 三种树冠。计算树叶距树干的距离，拒绝未实现的装饰器与根系。 |
| `forest_rock`、`ore`、`replace_single_block` | 岩石和连通矿脉。矿石支持四个内置石材标签、自然地形白名单匹配、暴露概率及深板岩变体。拒绝针对容器的整块替换。 |
| `random_patch`、`simple_random_selector`、`random_selector`、`random_boolean_selector` | 支持内嵌配置或对已放置地物的引用。可使用无修饰符的放置或原位 matching_blocks 谓词过滤。 |

命令资源按启用顺序读取，JSON 单文件限制为 128 KiB，总计最多 512 KiB。配置引用循环在生成前拒绝。地物、模板、拼图和结构共享稀疏方块计划。首次访问按 4×4×4 对齐区域读取，最多缓存 512 页。只有实际读取过的位置进入复核，单次最多 32,768 个坐标。写入数取 20,000 和游戏规则上限中的较小值。插件事件全部通过后，原生提交同时核对支撑、空间、目标和容器版本。取消时不发布方块或网络包。插件主动执行的独立副作用由插件负责。

树冠、石堆与矿脉采用独立近似算法，未实现按世界种子逐方块复现、全部方块存活规则、完整世界生成注册表、任意标签覆盖或所有放置修饰符。模组属性需能从运行时反查后才接受。无匹配方块、位置被占用或生成计划无变更时返回失败。

### 结构、拼图与容器载荷

- `palettes` 支持至多 64 套同宽调色板，模板种子决定本次使用哪一套。单个命令内所有模板最多 524,288 个标签。拼图池权重须为正整数，用指数分布抽样排序后逐项匹配，候选不会按权重数值复制。首个候选缺少匹配连接点时继续尝试其余候选。

- `/place template` 支持现代 `structure/` 和旧版 `structures/` 数据目录、模组资源、gzip 或未压缩输入、命名或无根名 NBT。单文件压缩前后均限 4 MiB，每次命令解压后累计 12 MiB，单模板最多 64 层、262,144 个标签。在申请数组内存前核对声明长度与剩余字节。尺寸、重复位置、索引、截断、重复键与尾随内容均有校验。
- `/place jigsaw` 和 `/place structure` 共用模板、模板池和缺失资源缓存。最多查找 128 个模板或池、匹配 131,072 次，回退池最多 8 层，最多 48 个拼图片。已选父片和子片在全部检查完成后一次发布。已匹配子片越界、未加载或发生事件取消时，父片也不会留下。
- 模板可带箱子、木桶、潜影盒、熔炉、酿造台等受管理容器的物品和额外字段。旧版 Count 转为 count，槽位与物品数量验证通过后，将命名 NBT 附到同一原生事务。每批最多 1,024 份，单份 512 KiB，总计 4 MiB。目标坐标由原生写入。即使容器状态相同也替换其内容并更新版本。内容中的未识别组件保存在原始载荷中，未解析战利品表和非法物品明确拒绝。
- 已实现 jigsaw 结构子集、单模板池元素和常见朝向变换。未实现所有处理器、实体生成、地形投影、任意方块实体与原版完整拼图算法。默认模式提示跳过的未知状态或实体数据，严格模式拒绝无法解析的属性和未支持的方块实体数据。

## 边界

- 玩家名、玩家选择器和 UUID 仍用于玩家写入命令。只读查询另可查找已暴露的生物、掉落物、经验球、箭与投掷物。玩家 NBT 可读子集包括 Health、Pos、Rotation、UUID、Dimension、食物、经验、选中物品、背包投影和 EnderItems。玩家与生物 NBT 的直接写入都拒绝。
- 普通玩家背包和方块容器的 Items 投影仅有 id、count 和适用时的 Slot。不能通过投影复制任意隐藏组件。普通数据命令以单个容器为事务边界。区域复制和模板放置支持单次跨区块提交。多个 store 目标、多个玩家及后续掉落物生成各自处理。
- 跨维度 run 支持 tp、teleport、locate、fillbiome、spawnpoint、setblock、fill、clone、data、item、loot、place、summon、spreadplayers、execute、function、return、scoreboard、tag、team、random、say、ride、forceload、particle、playsound 和 stopsound。if biome 使用当前维度的真实 wire id，也支持已有的群系标签。
- 输入路径的类型数组支持按下标或通配符读取。类型数组元素写入、任意位置的复合谓词和含空白的命令路径仍未完整支持。条件函数沿用本项目的显式 return 成功语义，未显式返回的函数保留现有默认结果。未覆盖全部原版战利品上下文、实体与组件谓词。

## 自动函数微基准

`tools/server-bench/FunctionTickBench.java` 按每个世界 tick 分派一条计数命令，另一场景经嵌套函数再分派同一条命令。每个场景验证 5,500 次真实分派。使用同一台 Windows 机器、相同 Java 21 类路径及 `-Xms64m -Xmx256m -XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1`。每场景预热 500 刻，采集 5 组，每组 1,000 刻，表中为各组单刻均值的中位数。

| 场景 | 优化前耗时 | 优化后耗时 | 优化前线程分配 | 优化后线程分配 |
| --- | ---: | ---: | ---: | ---: |
| 直接调用 | 250,772.6 ns | 851.5 ns | 7,680 B | 296 B |
| 一层嵌套 | 563,308.5 ns | 2,687.9 ns | 15,000 B | 752 B |

对照为命令覆盖类 overlay14 与 overlay16，底层均为 java-q7。中间版本 overlay15 只缓存了顶层函数，嵌套函数逐刻做真实路径校验，一度退化至 3,724,540.4 ns。最终版本对嵌套模板增加了数据包代次内的有界缓存。原始日志位于 `build/tmp/continuation/commands/tick-bench-overlay{14,15,16}.log`。压测屏蔽终端写入，不启动网络、原生宿主或世界模拟。该结果只适用于上述函数分派负载，不能换算为整服 TPS。

## 多分支命令微基准

工具为 tools/server-bench/SelectorDispatchBench.java。使用独立 Java 21 进程与 12 个模拟在线玩家，按真实命令注册表分派。磁盘数据包中的 ready 谓词引用 candidate 玩家谓词并检查数值。每条命令都校验结果，单分支返回 12，12 个分支各自筛选 12 位玩家时返回 144。脚本仅使用临时数据包，未加载真实网络或原生方块。

以 java-q33 为底层，overlay40 为优化前，overlay41 为引入分支缓存后。JVM 使用 -Xms48m -Xmx152m -XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1。每版运行三个独立进程，每个进程预热 10 条，采集 5 组、每组 24 条命令。以下取各进程中位数的中位数。

| 场景 | 优化前耗时 | 优化后耗时 | 优化前线程分配 | 优化后线程分配 |
| --- | ---: | ---: | ---: | ---: |
| 单次谓词 | 11.31 ms | 12.28 ms | 55,776 B | 55,520 B |
| execute as @a if entity 加谓词 | 127.78 ms | 8.68 ms | 662,800 B | 95,984 B |
| execute as @a run execute if entity 加谓词 | 107.21 ms | 6.24 ms | 671,368 B | 104,552 B |

- 同机磁盘读写有明显波动。单分支每次仍读取文件，最慢的一轮中位数为 30.93 ms。另一个按已知文件长度直接读取的试验在部分场景中变慢，未并入项目代码。
- 不读磁盘的名称过滤单独用参数 12 500 1000 name 验证，两版各 5,500 次，耗时 71,707.7 ns 与 67,896.1 ns，线程分配 31,656 B 与 23,128 B。
- 修饰器用参数 12 5 10 modifier 分别在 overlay41、overlay43 运行，各 55 次。每次先给所有玩家放置苹果，再分 12 个执行源执行受数据包条件控制的数量修改，要求结果 12。耗时 256.89 ms 与 20.91 ms，线程分配 980,800 B 与 160,944 B。两个版本间的磁盘和运行环境噪声未做校正，不能据此换算整服 TPS。
- 原始日志在 build/tmp/continuation/commands/selector-bench-*.log，base1 至 base3、reuse1 至 reuse3、name-old、name-reuse、modifier-old 和 modifier-reuse 分别记录各场景。独立类目录 overlay43 的命令自测 1215/1215，包括同名谓词与修饰器、分支间动态玩家变化、取消缓存及重载。

### 玩家排序与数量限制

同一微基准使用参数 128 1250 2250 rank，每个场景预热 1,250 条命令，采集 5 组，每组 2,250 条。基准与优化版本按 A、B、B、A 顺序各运行两个进程。JVM 使用 -Xms96m -Xmx160m -XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1。下表列出两次中位数的范围及每条命令的线程分配量。基准为 java-q122，优化版为叠加选择器类的 overlaysel02。测量使用 128 个位置固定的玩家代理和真实命令分派。

| 查询 | 优化前 μs | 优化后 μs | 优化前 B | 优化后 B |
| --- | ---: | ---: | ---: | ---: |
| 最近 1 人 | 52.1–62.5 | 29.5–30.7 | 12,688 | 6,688 |
| 最远 8 人 | 49.4–55.3 | 33.0–34.4 | 12,920 | 8,056 |
| 随机 1 人 | 32.0–35.9 | 28.5–28.9 | 12,120 | 6,640 |
| 原序 128 人 | 34.1–40.9 | 28.4–29.9 | 12,624 | 8,984 |

最近或最远一人使用一次遍历，少量排序目标用有界堆，距离相同时保留原顺序。随机选择使用蓄水池抽样，原序查询省略排序记录。数值包含选择器外的命令分派成本，不推算网络延迟或服务器 TPS。

## 多人定向投递实测

`tools/server-bench/effect_delivery_probe.py` 启动独立主机和四名协议客户端。每种实现各预热 4 轮，交替先后顺序实测 20 轮，每轮对同一批听众发送 96 个等长 `0x75` 停止声音包。每名客户端须依次收到全部预期包和结束标记后，才开始下一次计时。未选择的客户端只能收到结束标记。时间为服务端完成 JNI 调用和入队的中位数，按一次完整的多人投递计，不含客户端读取和游戏逻辑。

| 接收人数 | 逐人单播 | 批量投递 | 每轮配对耗时比中位数 |
| ---: | ---: | ---: | ---: |
| 2 | 1,559 ns | 1,587 ns | 0.99 |
| 4 | 3,440 ns | 2,063 ns | 1.57 |

snapshot71 与 java-q43 的该次测量通过 490/490。两人基本持平，四人批量投递的中位时间下降约 40%。这是单机、固定小包的样本，不能推算整服 TPS。见 `build/tmp/continuation/commands/batch-02/result.json`。早期 `batch-01` 在同一条命令里连续运行两组，会受前一组尚未写完的队列干扰，未并入上表。

## 方块状态、属性和模板朝向

`Bukkit.createBlockData`、`Material.createBlockData` 和世界读回都使用原生状态 ID。`BlockStateCatalog` 按方块惰性构造属性域与状态反查表，`RegistryBlockData` 保存可变快照。解析得到的部分属性支持 `getAsString(true)`、`merge` 和非对称 `matches`。非法值在提交前拒绝，克隆、世界读回和未放置的 `BlockState` 相互隔离。`BlockStateTransforms` 由 API 和 `/place template` 共用，模板先解析缺省状态，再执行镜像和旋转。变换结果在首次需要时按状态缓存。

`BlockDataTypes`、`BlockDataFlags`、`BlockDataMetadata` 和 `BlockDataFaces` 由独立进程观察的公开属性生成。即使方块种类相同，随机刻资格、地图颜色和声音也可能受状态影响。生成器单独记录这些差异，例如成熟作物、朝向不同的原木和破裂陶罐。方块发光表从原生照明数据一次传入，替换资格复用现有逐状态位图。形状使用 `BlockBehavior.collisionShape`，输入取整到方块位置，输出边界为局部坐标。运行时使用自身的音效注册表，生成物没有音频。

常规验证用 `tools/server-bench/blockdata_probe.py`、`tools/server-bench/blockdata-probe/` 和随仓库保存的窗口校验值。为避免污染存档，必须提供空输出目录。测试会克隆夹具世界，在主世界、下界、末地同位置写入不同朝向的楼梯，用插件快照写回含水状态，再用命令读取。每次最多扫描 256 个状态。

```powershell
python -B tools/server-bench/blockdata_probe.py --host $hostPath --classes $runtimeClasses --world-dir $fixture --out $freshOutput
```

可选的独立对照需要本地 Paper 1.21.11 测试安装和配套库。`$paperClasspath` 只包含该本地安装，不能包含本项目的运行时。`$referenceDir` 是新的临时目录，四个 TSV 路径必须不同且尚不存在。Windows 下类路径太长时可改用 JDK 的参数文件。以下命令从仓库根目录执行。

```powershell
$reference = Join-Path $referenceDir "palette.tsv"
$behavior = Join-Path $referenceDir "behavior.tsv"
$rules = Join-Path $referenceDir "rules.tsv"
$cases = Join-Path $referenceDir "cases.tsv"
javac --release 21 -encoding UTF-8 -proc:none -cp $paperClasspath -d $referenceDir tools/server-bench/blockdata-probe/BlockDataChecks.java tools/server-bench/blockdata-probe/BlockSupportChecks.java tools/server-bench/BlockDataApiFixture.java tools/server-bench/BlockSupportApiFixture.java
Push-Location $referenceDir
try {
    java -cp "$referenceDir;$paperClasspath" io.papermc.paper.configuration.BlockDataApiFixture $reference $behavior
    java -cp "$referenceDir;$paperClasspath" io.papermc.paper.configuration.BlockSupportApiFixture $rules $cases
} finally {
    Pop-Location
}
python -B tools/codegen/block_data_types.py $reference $behavior --check
python -B tools/codegen/block_support_profiles.py $rules $cases --check
python -B tools/server-bench/blockdata_probe.py --host $hostPath --classes $runtimeClasses --world-dir $fixture --out $freshOutput --reference $reference --behavior-reference $behavior --support-reference $cases
```

`--check` 只核对生成文件。省略时会重新生成上述四个类、`BlockSupportProfiles`、`expected.json` 与 `support-expected.json`。参照程序在独立进程里启用默认配置和内建注册表，未启动线上世界。常规的 CRC32 窗口检查用于定位差异，有参照文件时还会逐字节核对三个完整输出。附带索引的 getter 和 setter 选择北面或槽位 0，每个 setter 独立克隆当前状态，写入该材料默认状态对应的值。它们不穷举每个参数与状态的笛卡尔积。碰撞抽样还包括空位置、空世界、空气、整块、下半砖和负坐标竹子位移。此处没有覆盖所有 Bukkit 接口、任意插件自定义实现或其他协议的注册表。

### 方块属性复制与支撑

`copyTo` 按属性名和完整取值集合判断兼容性。四向朝向无法复制到六向朝向，生长阶段范围不同的作物也不会互相覆盖。向解析所得的快照复制时，`getAsString(true)` 保留原始的显式文本，`merge` 和 `matches` 按原来选中的键读取当前值。独立参照程序对 1,984 个属性逐个检查目标材料，得到 314,300 组兼容结果。

`BlockData.isSupported(Block)`、`BlockData.isSupported(Location)` 和 `Block.canPlace` 只检查候选状态能否在此处生存，不要求目标为空，也不会在世界中放置候选方块。方块和位置均不能为空，位置还需要附带世界。接口从当前维度读取邻居和亮度。

本地离线参照将 29,671 个状态分为 22,507 个直接成立、7 个直接不成立、6,043 个单邻居判断、1,114 个多邻居或环境判断。单邻居候选会逐一在全部 29,671 个邻居状态上求值。代码生成器根据所有测试位合并等价邻居，并逐位验证重建结果。含辅助条件在内共有 127 组测试和 304 类邻居。复杂规则涉及 25 种材料，例如蘑菇亮度、甘蔗近水、仙人掌净空、莲叶下方的流体、脚手架距离以及紫颂枝干。多面附着的地衣、树脂团与幽匿脉络需要保留全部支撑面，藤蔓可由一个附着面或上方藤蔓支撑。

测试插件和本地参照使用相同的 256 组混合场景。插件为模拟邻居覆盖 `McBlock.stateAt` 和亮度入口，同时检查新旧两种 Bukkit 调用方式。实服还在主世界、下界及末地验证半砖、墙上火把、门、仙人掌和多面附着等实例。静态夹具不携带正在移动的活塞方块实体，未穷举多邻居规则的全部组合。该查询本身不处理物品消耗、实体碰撞、方块替换或插件事件。

### 玩家实际放置与物品归属

对需要支撑的普通方块，协议 774 的使用物品包先在对应玩家的背包锁内解析候选状态，不提前扣除物品。该分支使用可选 JNI 入口，预览标记占打包结果第 50 位。旧签名保持原来的扣除约定。无支撑要求且不需要事件预览的直通路径、模组方块和床的双格事务分别保留。

主线程按玩家所属维度读取已加载的邻居。插件先收到交互事件，支撑有效时再收到方块放置事件。监听器可取消，或在回调中移除支撑、替换主手物品。提交时再次核对支撑与手中物品，目标方块的期望状态匹配且提交成功后才会扣除。缺少邻格区块时，受检读取会拒绝提交，不强行加载远端区块。失败给本人发送方块纠正、预测序号确认和生存模式的物品栏更新。旁观者只会看到已提交的方块。

放置前的交互和放置事件分别获得主手副本。手持火把点墙时，方块为 `WALL_TORCH`，两份事件的物品均为 `TORCH`。同名同数量物品在监听器期间换为另一附魔也会使原操作失效。此处验证了物品副本、提交时的目标状态和两次支撑读取。更新相邻支撑与最终目标方块不在同一个多格原子事务中。

`tools/server-bench/placement_support_probe.py` 使用 `--host <exe> --world-dir <只读测试世界> --out <空目录>` 和可选的 `--classes <Java 类路径>`。随附插件只在复制的测试世界中布置方块，两个真实协议客户端验证跨维度隔离、数量及附魔线缆字节、监听器导致的失败和回滚。`dig_progress_probe.py` 也使用同一套参数。

### 点击方向、含水与叠合

协议 774 的放置规则覆盖取样范围内 320 种物品。离线构造空气、水源、流动水三种目标，逐次设置 6 个面、4 个朝向和三个点击高度。叠合取样区分点击原格或相邻格、普通使用或次要使用，并遍历每种原有状态。69,120 条普通放置和 51,840 条叠合记录压缩为 19 组规则。生成器会重建每条记录并核对结果。服务端按默认状态常数时间查表，另行验证目标、物品栏和支撑。相同材质合并时保留实际点击面和被替换的旧状态。此组物品在存在交互或放置监听器时使用事件预览，监听器看到扣除前的手中物品。

复现取样时沿用上文的本地安装与临时目录。以下 C++ 核对命令使用配置过 MSVC 的开发者 PowerShell，临时目录中不能已有同名 TSV。

```powershell
$placement = Join-Path $referenceDir "placement.tsv"
javac --release 21 -encoding UTF-8 -proc:none -cp $paperClasspath -d $referenceDir tools/server-bench/blockdata-probe/BlockDataChecks.java tools/server-bench/BlockDataApiFixture.java tools/codegen/lootgen/probe/PlacementProbe.java tools/codegen/lootgen/probe/PlacementProfileProbe.java
Push-Location $referenceDir
try {
    java -cp "$referenceDir;$paperClasspath" PlacementProfileProbe $placement
} finally {
    Pop-Location
}
python -B tools/codegen/placement_profiles.py $placement --check
cl.exe /nologo /std:c++20 /W4 /EHsc /utf-8 /O2 "/Fo:$referenceDir/placement_check.obj" "/Fe:$referenceDir/placement_check.exe" tools/server-bench/placement_profiles_check.cpp
& "$referenceDir/placement_check.exe" $placement
```

取样环境周围为空气且没有红石信号。方向、上下半部和含水属性的对照不能推出楼梯拐角、树叶距离、红石通电或任意邻居更新已经完整实现。实服探针另行构造有供给的水平流水与下落水柱，对每次点击比对插件所见状态和两名客户端收到的方块更新编号，取消时检查相邻玩家未收到原操作产生的方块更新。

### 点击可替换方块

点击短草、蕨、藤蔓和单层雪时，原生通道先根据被点击格、实际手中方块和点击面查询 `mc_reg_gen_state_ctx_foreign`。同类台阶及层数合并仍使用专门规则。普通主手方块在直接覆盖时也经过主线程预检，监听器拿到被点击的实际格、替换前的快照和原物品副本。取消、监听器换物和不合法的支撑都不会扣除方块。移除箱子后其所在格可能仍有尚未存盘的版本号，后续门、高花和床均记录该版本后再核验，避免误判为过期。

放置前同时记录被替换高草或大型蕨的另一半。如果新方块自身已覆盖第二格，无须重复处理。否则把仍匹配的旧半格与新方块放在同一写锁内提交。遇到插件改写的另一半、容器状态变化或主格写入失败，保留外部写入，尝试恢复本次已清理的格子。实际改动才向旁观者广播。适用范围为这里记录的普通双格植物，不包括高海草等水生双格方块。

### 双格方块、门类交互与副手

门和双格植物共用床的双格比较写入。每个动作记录维度、两格坐标和旧状态。主线程在写入前再次核对当前玩家、背包和两个位置。第二格写入失败时，仅在第一格仍是本次写入的值时回滚。成功提交后逐格登记存档脏标志、更新光照并向所在维度的观察者广播。这个辅助类型只处理无方块实体的方块。它与不经过同一把写锁的外部写入方之间没有跨格原子性保证。

独立参照包括全部 21 种门及向日葵、丁香、玫瑰丛、牡丹、瓶子草、高草和大型蕨，共 1,358 个状态。对门分别测试 4 个朝向、2 种供电输入、左右各 6 种障碍组合、横向和纵向各 3 个点击区间。双格植物使用同样的朝向、电源和点击区间，周围留空。生成器和 C++ 独立检查器均遍历 54,936 条结果。是否为满碰撞方块还在 29,671 个状态上取样。门放置时才在主线程读取实际维度的邻居和电源，确保同刻较早提交的相邻门能够影响门轴。

```powershell
$vertical = Join-Path $referenceDir "vertical.tsv"
javac --release 21 -encoding UTF-8 -proc:none -cp $paperClasspath -d $referenceDir tools/server-bench/blockdata-probe/BlockDataChecks.java tools/server-bench/BlockDataApiFixture.java tools/codegen/lootgen/probe/PlacementProbe.java tools/codegen/lootgen/probe/VerticalPlacementProbe.java
Push-Location $referenceDir
try {
    java -cp "$referenceDir;$paperClasspath" VerticalPlacementProbe $vertical
} finally {
    Pop-Location
}
python -B tools/codegen/vertical_profiles.py $vertical --check
cl.exe /nologo /std:c++20 /W4 /EHsc /utf-8 /O2 "/Fo:$referenceDir/vertical_check.obj" "/Fe:$referenceDir/vertical_check.exe" tools/server-bench/vertical_profiles_check.cpp
& "$referenceDir/vertical_check.exe" $vertical
```

`BlockMultiPlaceEvent` 与 `BlockPlaceEvent` 共享监听列表。事件携带触发手、放置预览和两个旧状态的只读列表。取消、回调期间撤掉下方支撑或改写上半格均会中止放置。挖掘任意半格时仅删除配对的另一半，原位置上的无关方块会保留。正常一对最多掉一件物品，上半格孤立时不会额外出物品。铁门和铜门的 1.21.11 本地参照中 `requiresCorrectToolForDrops` 均为假。实服验证了未持镐破铁门、持镐破铜门和插件禁止掉落。测试未覆盖耐久附加行为、所有双高植物、门安装后的完整红石网络或任意模组方块。

完整高草或大型蕨使用剪刀采集时产出两株短草或蕨，普通采集按本地 1.21.11 对应方块战利品表的 1/8 概率产出小麦种子。匹配另一半、插件允许掉落和世界掉落规则仍是前提。实服检查使用剪刀采集和插件禁止掉落，不将单次随机结果当作概率分布证明。

木门、铜门、可手动开合的活板门和栅栏门在启用新交互桥时通过主线程触发 `PlayerInteractEvent`。点击面、手、物品副本、局部命中点和绝对命中点来自实际操作。只禁止物品使用仍允许开门，禁止方块交互会阻止开门。若监听器先改写另一半，主机不会覆盖这次修改。对面外邻格的预测纠正只发给本人。潜行手持方块时可以贴着箱子、活板门和拉杆放置。此处未覆盖所有功能方块的右键事件。

副手方块使用 40 号内部槽位，与主手同样核对候选状态、物品类型、数量与组件。事件和提交阶段都识别实际使用的手。副手请求只进入需要预览和确认的路径，缺少新方法的宿主不会尝试改扣主手。冒险模式暂时保守拒绝普通放置，未解释 `can_place_on` 组件。副手专项只验证普通方块、容器、门和高花等放置行为，未覆盖模组副手方块、末影之眼或打火石的副手特殊动作。

`vertical_placement_probe.py`、`offhand_placement_probe.py` 和 `placement_support_probe.py` 共用同一份测试插件和命令行参数。三项分别需要独立的空输出目录。

### 水桶、岩浆桶与细雪桶

协议 774 的 `0x40` 自带玩家使用物品时的视角。新主机将视角交给 Java 主线程做射线检测，旧入口仍能使用上一次移动视角。空桶采集水源、岩浆源、含水方块、气泡柱及细雪，流动液体不能作为桶源。已含水的半砖会原地接收重复注水，潜行时跳过被点击的含水容器。下界的普通水桶倒出只产生蒸发反馈。

插件先收到 `PlayerInteractEvent`，然后收到 `PlayerBucketFillEvent` 或 `PlayerBucketEmptyEvent`。事件分别暴露手、点击方块、命中面、实际影响位置及可改写的结果物品。提交前复查玩家、维度、手中完整物品、方块状态和容器版本，邻格放置还在同一把写锁下复核支撑。多个空桶叠放且背包已满时，先预留带归属的掉落物，再提交世界变更和扣桶。取消、过期和无效结果都不会重复扣除物品。

本地 1.21.11 Paper 参考检查 `tools/codegen/lootgen/probe/BucketProfileProbe.java` 与 `PlacementProbe.java` 共用假世界和 `BlockDataApiFixture` 引导。29,671 种状态中，20,852 种接受水，其中 10,426 种已经含水，10,493 种可提供桶源。参考检查覆盖容器许可、可取水属性和双层台阶，未模拟任意邻居及物理更新。

`tools/server-bench/bucket_probe.py` 使用与放置探针相同的命令行参数，独立启动两次。snapshot120 + java-q80 通过 436/436，含两手与两个客户端、连续 `0x3F` 和 `0x40` 序号回执、插件取消与自定义结果、支撑变动、满包掉落和重启。重启后同坐标三维状态分别核对，含水箱内 3 个带自定义数据的苹果保留。证据位于 `build/tmp/continuation/commands/bucket-03/result.json`。

当前不会在桶操作中破坏原本不可替换的非实心方块，也未处理水与岩浆接触反应、鱼桶、生物捕获或冒险模式的 `can_place_on` 许可。该专项未验证任意未管理方块实体的磁盘字段。

### 炼药锅、玻璃瓶和采蜜

`0x3F` 的方块交互将真实玩家、维度、手、点击面、局部坐标及命中时的方块状态交给主线程。炼药锅先派发 `PlayerInteractEvent`，使用桶时继续派发桶事件，再将尚未提交的快照交给 `CauldronLevelChangeEvent`。插件可取消、改写输出物品或调整候选液位，改写为非炼药锅时本次操作拒绝。提交时检查背包和世界版本，上方被水覆盖的炼药锅拒绝倒入岩浆或细雪。

玻璃瓶从水炼药锅装水，每次减少一级。水药水倒回空锅或未满水锅，每次增加一级。普通水源和含水方块通过 `0x40` 装水，不移除水源。装满蜂蜜的蜂巢与蜂箱通过 `0x3F` 采集蜂蜜瓶，保留原朝向。没有接入洗涤、降水积累、龙息收集、剪刀采蜜、蜜蜂出巢或蜂群行为。

`tools/server-bench/cauldron_probe.py` 与放置探针参数一致，使用一次性测试插件 `cauldron-probe`。snapshot123 + java-q83 的两个客户端通过 508/508。覆盖三维度、实际主副手、玻璃瓶叠放、药水回填、蜂巢、事件顺序、取消和中途换物。测试直接解析玩家背包 `0x12` 及水药水组件 49 的注册表编号 0，另核对旁观者的方块和背包隔离。证据位于 `build/tmp/continuation/commands/cauldron-02/result.json`。

### 工具与玩家状态

`BlockData.isPreferredTool` 和 `getDestroySpeed` 复用 `BlockHarvest` 的组件规则。工具检查按材料取一次状态，覆盖 38 种原生工具、空手和苹果，逐项比对合适性、默认速度、开启附魔计算时的速度。参照 JVM 需要加载本地安装的内建数据包标签，否则石头与钻石镐会被误判为不匹配。`BlockDataApiFixture` 先验证工具清单和石头用钻石镐的速度为 8，然后生成结果。现有 `gen_block_harvest_data.py` 已将速度精度提高到九位有效数字，使竹子和剑对应的最大有限单精度值可往返。用原有 1.21.11 采掘输入重新生成后与运行时表一致。

插件测试使用移动包切换玩家的落地状态。`Block.getBreakSpeed` 给出每刻的进度比例，考虑主手、效率附魔、挖掘相关属性、急迫、潮涌能量、挖掘疲劳、眼部水面、水下速掘与离地惩罚。液柱上方存在同种水时，流体高度按整格判定。流动水的光线碰撞形状可能仍未覆盖整格。眼部流体读取与射线几何因此分别处理。未测自定义工具组件或自定义附魔。命令探针会保留三维度方块和姿态测试，工具边界通过单独的采掘协议探针验证。

### 实服采掘进度

网络侧在收到开始挖掘包时，按连接当前维度读取目标、眼部及眼部上方的方块。Java 提供按当前姿态和缩放计算的眼高，结合客户端最近的落地标记、主手工具和已发布的角色属性，复用插件查询的每刻进度计算预计用时。旧版 Java 入口保留为兼容回退。原生端不会在连接线程开放主线程专属世界读写。

裂纹包 `0x05` 以实际破坏者的实体 ID 区分同时开挖的玩家。只有同维度、已收到所在区块、正在追踪该玩家且与方块相距不足 32 格的其他玩家能看到裂纹。暂存的接收者为弱引用。切换目标、中止、完成、目标状态变化、离线与跨维度切换会清除先前的进度。中止包即使带着另一个坐标，仍以原目标清除。活动中的目标状态检查限为每 50 毫秒一次。

`dig_progress_probe.py` 用四个协议 774 客户端验证同时开挖、距离过滤、无效目标、进度排序、上一次接收者的清除、创造模式秒破和跨维度隔离。传送后先等观察者收到目标玩家的实体生成包，再发送开始挖掘包。耗时检查同时读取服务端的预计刻数与毫秒数。此处没有强制生存模式等足预计时长才接受完成包，服务端原有的完成与掉落行为仍由采掘测试独立检查。

### 材质和工具查找开销

`tools/server-bench/BlockMaterialBench.java` 用固定的 16 个方块材料和 8 个物品栈测试重复查询。每项 20 万次操作，6 次预热，11 次采样取中位数。使用 `-XX:ActiveProcessorCount=2 -Xms64m -Xmx96m -XX:+UseSerialGC` 启动四个独立 JVM，按旧、新、新、旧的顺序对照。旧版为 java-q52，新版在同一版本前置 overlay69。线程分配量由 JDK `ThreadMXBean` 直接计数，四次运行输出校验和均相同。此结果只反映固定小数组在缓存预热后的查找开销，不能外推到开服时间或整服 TPS。

| 每次调用 | 旧版两次中位纳秒 | 新版两次中位纳秒 | 平均分配字节变化 |
|---|---:|---:|---:|
| `Material.getKey()` | 71.477 / 78.644 | 1.449 / 2.191 | 77 → 0 |
| `BlockHarvest.heldOf(stack)` | 129.118 / 131.068 | 3.125 / 2.423 | 86 → 0 |

`Material` 缓存不可变的命名空间键。`BlockHarvest` 按材料缓存原生工具规则引用，仍按每个物品栈读取附魔，模组物品继续按自身 ID 分析。原始记录见 `build/tmp/continuation/commands/block-material-bench-01.log`。

## 验证记录

- snapshot187 + java-q133 原样运行 `tools/server-bench/tag_api_probe.py` 双玩家实服 88/88 通过，命令自测 1,446/1,446。检查覆盖插件选择器身份与权限、授予和撤销进度、嵌套背包组件、全部 224 个战利品枚举键、正负幸运值、可重复随机结果、事件取消和嵌套、随机回调抢占槽位、数据包切换，以及木桶、玩家背包、末影箱的独立写入。用 `/execute if items block` 对照木桶原槽的自定义组件与数量，写入前后均一致。
- snapshot185 + java-q130 叠加只读查询和 NBT 选择器运行 `player_death_probe.py --hatch` 全部场次通过，冻结状态下按 Item.id 区分蓝色蛋、棕色蛋和雪球，含后续重启及容量场景。

- r249 的两条地物失败来自请求回复等待不足。服务器首个地物调用耗时 6,523 ms，两条延迟结果都出现在后一条命令的记录中。command_probe.py 默认等待调整为 10 秒，保留显式超时和原始断言，不重发命令。snapshot179 + java-q127 实测全预置地物与物品溢出在内 2,083/2,083 通过。
- BukkitTagsSelfTest 通过 15,560 条断言，覆盖 466 个常量和六类全量标签成员、旧别名、非法类型、循环、集合不可修改和代次更新。snapshot179 + java-q129 叠加三个命令类在 tag_api_probe.py 通过 50/50，插件仅依赖 Paper API 编译。两个真实客户端检验命令权限、跨区块复制、带属性替换、清理前数量、拒绝非法写入、禁用和重启用数据包及 /reload。同期 Java 命令自测 1,422/1,422，计分板 85/85。
- snapshot185 + java-q130 叠加投掷物查询后，player_death_probe.py --bottles 三次启动完整通过。使用网络 UUID 和选择器确认冻结的经验瓶及其 Item、Owner，满容量重启后仍可查询，恢复容量并命中后实体消失。

- snapshot130、java-q88 的主手放置 671/671、副手放置 410/410、双格交互 604/604。验证高草下半格、蕨的上半格、邻接点击、取消和插件改写另一格、普通箱子覆盖后存取物品，以及整株替换成竹门。独立结果位于 `build/tmp/continuation/commands/place-09`、`offhand_placement-04` 和 `vertical_placement-10`。

- snapshot129、java-q87 的 `vertical_placement_probe.py` 通过 604/604，包含高草和大型蕨的地面要求、上下格采收、剪刀掉落及禁止掉落。记录在 `build/tmp/continuation/commands/vertical_placement-09/result.json`。
- snapshot125、java-q84 主手放置通过 600/600。副手新案例发现移除过箱子的位置无法放门，修复后 snapshot126、java-q85 的 `offhand_placement_probe.py` 通过 386/386，原有 `vertical_placement_probe.py` 通过 510/510。证据在 `build/tmp/continuation/commands/place-08`、`offhand_placement-03` 与 `vertical_placement-08`。

- snapshot115、java-q76 的 `offhand_placement_probe.py` 一次通过 327/327。26 场实际点击覆盖空手、食物、末件扣除、附魔替换、上半格、叠合、容器、三维度及模式限制，见 `build/tmp/continuation/commands/offhand_placement-01/result.json`。
- snapshot112、java-q75 的 `vertical_placement_probe.py` 通过 510/510，覆盖 35 次布置、6 次开关及从不同半格开挖，见 `build/tmp/continuation/commands/vertical_placement-07/result.json`。先前的测试插件错误地假设空副手总会返回非空物品对象，已在测试报告中兼容空槽。
- snapshot110、java-q74 复跑 `placement_support_probe.py` 518/518、当时的 `vertical_placement_probe.py` 421/421 及 `player_death_probe.py --bed-placement` 三组真实交互。见 `build/tmp/continuation/commands/place-07/result.json`、`vertical_placement-04/result.json` 和 `pair_bed-02.log`。此前注册共享监听列表的多方块事件会使插件停用，已补上显式注册入口，复测验证两个事件类型都能接收同一次操作。
- snapshot105、java-q69 加 overlay75 的双人放置验证通过 518/518，结果在 `build/tmp/continuation/commands/place-06/result.json`。首轮测试的准备步骤会触发上一场的放置监听器，孤立的流水也会在点击前干涸。已将准备阶段与玩家事件隔离，补足供水并断言实际水位。独立 C++ 验证器通过 320 种物品的 120,960 条取样，并检查负朝向、旋转多圈、非法点击面及非有限数。
- snapshot101 和 java-q65 在同一组完整联编产物下顺序通过 `managed_dimension_probe.py`（8 次会话、24 个动作和重启）、`placement_support_probe.py` 254/254、`dig_progress_probe.py` 150/150 及 `blockdata_probe.py` 三文件逐字节对照 523/523。证据在 `build/tmp/continuation/commands/` 的 `managed-01.log`、`place-04/result.json`、`dig-07/result.json` 和 `palette-11/result.json`。最初墙上火把的物品种类来自方块状态，改为读取真实主手后通过。测试插件同时避免把自己修改支撑产生的嵌套方块事件误算成玩家放置。
- snapshot98 和 java-q63 的 `palette-09` 实服输出三份文件一致，保存时收到结果待定且进程会话中断。相同快照在 `palette-10` 重新完整运行，包含存档和正常关服的 523 项均通过。
- snapshot91、java-q57 与 overlay71 的 `blockdata_probe.py` 搭配三份逐字节对照通过 523/523。每轮包含 7,595,776 次支撑场景，三个真实维度的放置查询与既有工具、形状及属性检查一并通过。此前 `palette-07` 发现 342 个多面附着状态与参照不符，修复后见 `build/tmp/continuation/commands/palette-08/result.json`。
- snapshot91 与 java-q57 的 `dig_progress_probe.py` 连续两次通过 150/150。手持效率 II 钻石镐采石耗时 4 刻，离地或水下分别为 18 刻，缩放设为 2 且眼部露出水面时恢复 4 刻，急迫 II 为 3 刻。下界同坐标的黑曜石为 116 刻。首轮观察到传送与玩家追踪包的时序差异，改为等待玩家追踪包后稳定通过。证据在 `build/tmp/continuation/commands/dig-04/result.json`、`dig-05/result.json`。复测参数为 `--host <exe> --world-dir <只读测试世界> --out <新的临时目录>`，另可指定 `--classes <Java 类路径>`。
- snapshot91 和 java-q57 的 `blockdata_probe.py` 搭配两份本地参照文件通过 403/403。相同构建的 `harvest_probe.py` 通过 61/61，包括空手采石 150 刻、木镐采石 23 刻、铁镐采钻石矿 15 刻、钻石镐采黑曜石 188 刻。上版在连接线程尝试通过主线程专属入口读取水面，导致 6 条耗时检查均回退。改用实际连接维度的样本后恢复，见 `palette-06/result.json`、`harvest-01.log` 和 `harvest-02.log`。
- snapshot88、java-q53 与 overlay69 的 `blockdata_probe.py` 独立对照通过 403/403，两个文件分别 6,311,509 和 7,859,264 字节。新增 534,078 次面支撑判断，共 57 组组合，另有 46,640 组工具检查。`palette-04` 曾暴露连续流动水的眼高判断错误，修复后 `palette-05/result.json` 记录了所有真实维度的浅水、连续水、离地、属性和附魔测试。
- snapshot86 与 java-q51 的 `command_probe.py --all-feature-presets --give-overflow --seconds 640 --startup-timeout 240` 通过 1,719/1,719，主机退出码 0。见 `wire-47/result.json`。新增镜像加旋转模板，核对省略默认朝向的楼梯、内角楼梯、弯轨、栅栏和原木。`wire-45` 发现自动重生掉落点离出生中心约 7.78 格，处于经验球吸附范围内。`wire-46` 同时搬走了需要旁人拾取的手动重生掉落点，破坏该独立场景。最终只移动两次自动重生掉落位置，并保留死亡前和重生后均为 7 级的严格断言。
- snapshot85、java-q50 与 overlay65 的世界句柄双启动插件实测通过 413/413，见 `world-10/result.json`。`playNote` 的世界接口保留小数坐标，面向单一玩家的接口按方块位置发送，同时核对仿生音效固定音高、自定义头颅无内建声音、无效输入和跨维度隔离。

- snapshot85 与 java-q50 的 `blockdata_probe.py` 完整参照模式通过 383/383，见 `build/tmp/continuation/commands/palette-03/result.json`。主表 6,311,509 字节，行为表 7,230,137 字节，两表分别与独立参照逐字节相等。覆盖 1,166 种方块、29,671 个状态、114 个接口、148,355 次方向变换、91,700 次属性写入和 122 组声音。`tools/codegen/block_data_types.py --check` 通过。

- snapshot75、java-q44 和 overlay57 的 Java 自测通过 1,280/1,280。双启动 `world_handle_probe.py` 通过 395/395，包括五类客户端方块和世界效果包的字节断言，见 `build/tmp/continuation/commands/world-09/result.json`。探针按指定位置和区段过滤，避免将真实区块里的其他更新混入预览样本。`WorldEffectCodecFixture.java` 在本地 1.21.11 参照环境确认效果 ID、数据转换及负坐标封包。

- snapshot71 与 java-q43 全量命令自测通过 1,274/1,274，命令协议 `--all-feature-presets --give-overflow` 通过 1,712/1,712，主机正常退出。双启动世界句柄插件通过 383/383。新覆盖包括音效默认音源与目标、资源包名称、无效标识符、重复接收者、跨批去重和空表。见 `build/tmp/continuation/commands/wire-44/result.json` 与 `world-07/result.json`。

- snapshot64、java-q39 的命令协议探针带 `--all-feature-presets --give-overflow --seconds 640 --startup-timeout 240` 通过 1,711/1,711，正常退出，见 `build/tmp/continuation/commands/wire-43/result.json`。该次运行早于带参数粒子的加入。
- 同一版本叠加命令类 overlay51，Java 自测通过 1,265/1,265。`tools/server-bench/world_handle_probe.py` 两次启动共通过 365/365，见 `build/tmp/continuation/commands/world-06/result.json`。包含三维度世界对象、玩家列表、插件否决与改写传送、骑乘关系和视距、声音距离与种子、实体发声以及 18 种带参数粒子在命令与 Bukkit 两条路径上的字节断言。
- `tools/server-bench/ParticleCodecFixture.java` 是独立的可选对照程序。编译和运行时类路径只使用本地 Paper 1.21.11 测试安装和依赖，不加载本项目运行时。对照程序用粒子编解码器生成参考字节及参数对象。物品出站需要完整服务器环境，此项单独组装含两个苹果和空组件补丁的数据，再用对照服务端解码。实机探针使用固定预期值，不依赖 Paper。参考日志位于 `build/tmp/continuation/commands/particle-774/reference.log`。

- snapshot57、java-q33 与 overlay40 的真实主机验证通过。weather_command_probe.py 在三次服务启动中通过 114/114，使用 /tick step 逐刻检查自然天气变化、取消、监听器重入与自定义计时读档。world_handle_probe.py 两次启动共通过 141/141，新增筛选候选玩家的实际维度及跨维度执行者过滤。两组结果位于 build/tmp/continuation/commands/weather-06/result.json 和 world-02/result.json。

- 原生天气测试 tools/server-bench/worldtime_probe.py 在 snapshot57 通过 49/49，涵盖自然转换、否决、重入更新以及冻结。此前 snapshot55 的 40 项中有 4 项可复现晴天降水和雷暴倒计时读档丢失，日志在 worldtime-s55.log 与 worldtime-s57.log。独立命令类 overlay40 通过 1197/1197，新增六槽装备匹配、组件、空槽、超大整数和更新后重新筛选等测试。

- java-q31 配合 overlay38 的 Java 命令自测通过 1182/1182，含重复谓词、候选位置、预算和反向条件。共享启动流程下的 snapshot55 与 java-q31 通过天气 72/72、调度 86/86，见 weather-05 与 schedule-07。此时尚未加入晴天自定义计时重启场景。

- snapshot55 和 java-q31 的独立世界句柄插件通过 127/127，协议 774。日志在 build/tmp/continuation/commands/world-01/result.json。首次记录中玩家列表与登录状态共用了同名检查键，后续已分开命名。
- snapshot54、java-q30 与 overlay36 的天气及谓词专项通过 72/72，包括冻结、恢复、事件否决、监听器重入、两种命令结果、数据包条件和保存后重启。见 weather-04/result.json。独立命令类的 Java 自测通过 1173/1173。早期测试预期 time set 24503 回显 24503，已修正为该命令返回的日内刻 503。
- snapshot52 与 java-q29 在双客户端命令全量探针通过 1696/1696，启动参数为 --all-feature-presets --give-overflow --seconds 640 --startup-timeout 240。调度四次启动通过 86/86，覆盖控制台位置、真实容器槽以及未生成虚构玩家身份。证据位于 wire-42/result.json 与 schedule-06/result.json。旧队列版本在两次独立测试中各出现过一次单条命令超时，见 wire-41 和 schedule-05。

- 独立命令类 overlay33 与 java-q28 通过 Java 自测 1146/1146。涵盖三乘三嵌套选择器的分支上限、深度拒绝及下一命令预算重置、控制台位置与权限检查，见 `build/tmp/continuation/commands/selftest-33.log`。
- snapshot52、java-q28 和 overlay32 的双客户端维度专项通过 93/93。下界已挂载后，从主世界运行函数，在下界放置木桶、写入 7 个面包，用相对路径调用宏，执行带眼高的局部坐标，验证主世界同坐标未改动。附魔书专项通过 44/44，包括发放、清除、容器复制、原书不变、修饰器、旧式书迁移和堆叠拒绝。见 `wire-39/result.json` 与 `wire-40/result.json`。
- 专项 `wire-34` 的分散传送通过 64/64，`wire-35` 的结构模板等通过 129/129。空装备测试 `wire-36` 曾在重连后超时，原因是空装备没有自身 0x64 包。修改后等待自身 0x44 玩家列表记录与 0x12 背包同步，`wire-37` 同场景通过 35/35。`wire-38` 尝试写未加载的下界区块时按预期遭到服务端拒绝，后续测试先让玩家进入该维度再离开。

- snapshot47、java-q25 与独立重编命令类 overlay28 的地物、结构、跨维度与容器专项通过 383/383，原生 DLL 直接测试通过 141/141。真实插件分别在模板第二格和拼图子片取消，原有木桶与组件保持，两个客户端均未收到临时方块包。日志在 `build/tmp/continuation/commands/wire-32.log` 和 `native-container-s47.log`。
- 同组 `dimension_probe.py --seconds 48 --startup-timeout 240` 通过 129/129。下界和末地同坐标分别放置模板、地物、拼图和结构。两次停止后直接读三份区域文件，验证目标木桶中的苹果分别为 9 和 4 个，保留未知物品组件和实体扩展字段，主世界同坐标没有容器。见 `dim-07.log`。独立 Java 通过 1075/1075，包含超长数组和非法层级输入。
- snapshot42 和 java-q24 的完整双客户端命令探针在 `--all-feature-presets --give-overflow` 下通过 1535/1535。此前 snapshot39 的高处传送在确定性测试中误累计 184 格落差，修复后专项通过 36/36。修复后的首轮完整复测中一个副手命令排队 1.013 秒而被拒绝，随后保持原有 1 秒超时重新运行通过。见 `wire-26.log` 至 `wire-29.log`。
- snapshot39 和 java-q23 配合 overlay26 验证各维度的普通容器命令和纯物品变化存档，维度测试 104/104，原生 DLL 118/118，命令专项 61/61。

- snapshot36、java-q21 与命令覆盖类 overlay25 验证了方块写入。容器 C ABI 115/115，主世界双客户端 187/187，异维度双客户端插件与掉落实测 41/41。证据为 `build/tmp/continuation/commands/native-container-s36.log`、`wire-21/result.json`、`wire-22/result.json`。容器场景包括写入前版本过期、重复目标、重叠移动、1,536 字节不透明组件和存档回读。
- 同一版本的 `dimension_probe.py --seconds 48 --startup-timeout 240` 完整运行 78/78。在下界和末地同一位置分别放置金块与绿宝石块，主世界仍为空气。重启后解码客户端收到的 0x2C 区块数据，核对两处状态与先前方块更新一致。见 `build/tmp/continuation/commands/dim-04.log`。
- snapshot32 + java-q20 的完整双客户端命令探针通过 1424/1424，使用协议 774。覆盖 46 个地物、满背包所有者掉落与拾取、玩家筛选、物品组件、真实回执代理及朝向。见 `build/tmp/continuation/commands/wire-20/result.json`。

- `tools/server-bench/container_command_probe.py` 在 snapshot08 和 snapshot11 DLL 上各通过 52/52。覆盖药水组件交换、数量调整、过期版本拒绝、槽位越界、重复来源、酿造台尾槽非法导致整批拒绝、1,536 字节不透明组件原样复制及存盘重载。日志位于 `build/tmp/continuation/commands/native-container-s11.log`。
- `CommandExecutionSelfTest` 在独立类目录通过 1047/1047。日志位于 `build/tmp/continuation/commands/selftest-25.log`。
- `tools/server-bench/schedule_command_probe.py` 在 snapshot17、java-q9、overlay16 上通过 77/77。四次启动使用同一临时世界，覆盖冻结排队、重启消费、再次重启不重放、手动制造截断后禁用调度并保留原文件，以及宏输入、玩家生命值、手持物、容器槽、嵌套参数与重载。运行参数为 `--host <exe> --world-dir <只读测试世界> --classes <Java 类路径> --out <新的临时目录>`，可附带 `--plugins <插件目录>`。证据位于 `build/tmp/continuation/commands/schedule-04/result.json`。
- 双客户端 `tools/server-bench/command_probe.py` 在主机副本 snapshot17、Java 快照 java-q9 和独立重编命令类 overlay16 上通过 1254/1254，协议 774，宿主正常退出。复测使用 `--all-feature-presets --seconds 900 --startup-timeout 240`。证据位于 `build/tmp/continuation/commands/wire-13/result.json` 和同目录的 `host.log`。其中 107 项物品检查覆盖跨容器、玩家和多个目标的复制、组件保留、修饰器、数据包启停、无效来源和权限拒绝。
- 其中地物检查 244/244，覆盖全部 46 个预置，含真实地面支撑下的沙砾矿脉、上下两格植物、跨区块树冠、数据包优先级、无效配置及预检失败无残留。旧版中 DemoPlugin 在坐标 (3, 5, 5) 取消第三格树干，先写入的两格树干和草方块均恢复。现行批处理在事件阶段就会拒绝，见上方 383 项专项。拒绝以箱子为替换目标后，原槽 0 中的 3 个苹果仍在。
- 同一机器较早的独立运行曾因冷启动超时、登录重试冲突及个别命令超过等待时间失败。扩展测试最初未给空中沙砾加支撑，导致沙砾受重力下落，现已修正测试地形。最终结果不保证其他机器的冷启动时延、持续负载、其他协议版本或任意插件组合。
- `heavy_join_probe.py` 的旧字符串来源拒绝断言已改为真实子串写入和回读。地物断言检查真实橡树树干，随后清理隔离高度上的测试树。整套集成测试由主线构建单独统计。
