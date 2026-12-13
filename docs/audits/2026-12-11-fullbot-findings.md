# 全操作机器人：66/66 serverbound 覆盖 + 缺失分析（2026-12-11）

## 为什么需要它（用户洞察）
> "部分数据必须要有特定操作才能够触发数据回传"

**被动进服客户端永远触发不到**：
- `entity_*`（velocity/move/head_rotation/metadata/attributes）—— 需生物/移动
- `block_destruction` —— 需破坏操作
- `block_event(0x07)` —— 需开箱子
- `container_set_content`/`open_window`/`window_items` —— 需开 GUI
- `update_light(0x2F)` —— 需改方块
- `multi_block_change(0x52)` —— 需同 tick 多块变更
- `sound_effect` —— 需开箱/战斗/爆炸

## 机器人能力
`build/tmp/fullbot/`：
- **66/66 种 serverbound 包**，**133 个真实动作**
- 三端点同脚本（paper/bukkit/ours）
- **decode_fail = 0/0/0**
- 编码器用真实客户端 **2565 个 C2S 包**做 `decode→encode` 字节级回归：**2565/2565 一致**

## 抓包量对比（暴露真实差距）
| 端点 | S2C | C2S |
| --- | --- | --- |
| paper | **3329** | 213 |
| bukkit | 2895 | 213 |
| **ours** | **612** | 182 |
⇒ **我们只发了 Paper 的 18% 的 S2C 流量**

## 缺失清单（53 个组合 / 29 种包）
### Top 5（Paper 有我们完全无）
| # | 包 | Paper | ours | 场景 |
| --- | --- | --- | --- | --- |
| 1 | **`sound_effect(0x73)`** | **41** | **0** | 开箱/战斗/爆炸/羊叫 |
| 2 | **`spawn_entity`** | **22** | **0** | spawn egg/掉落物/自然生成 |
| 3 | `block_change` | 12 | 12 但位置/类型不匹配 | — |
| 4 | `acknowledge_player_digging` | 7 | 11 但序列不完整 | — |
| 5 | **`tile_entity_data`** | **6** | **0** | 告示牌/结构方块 |

### 其它缺失（部分）
`chat_message→player_chat`（我们发 system_chat，**字段结构不同**）· `query_block_nbt→block_action`+`nbt_query_response` · `use_entity→animation`+`damage_event` · `window_click→set_slot`+`window_items` · `close_window→block_action`+`sound_effect` · `update_sign→block_change`+`tile_entity_data` · `block_dig→acknowledge_player_digging`+`block_action`+`block_change`+`multi_block_change` · `block_place→16 种缺失` · `craft_recipe_request→sound_effect` · `held_item_slot→sound_effect` · `advancement_tab→select_advancement_tab` · `test_instance_block_action→spawn_entity`

### 字段级差异（2 条）
1. **`chat_command → system_chat`**：Paper 发 **Component 对象**，ours 发**纯字符串** → **字段结构不同**
2. `tab_complete.matches`：Paper **207** vs ours **88**

## 关键工程发现
### 1) `custom_click_action` 帧格式与 `protocol.json` 不一致（铁律第四条实例）
> `protocol.json` 写 `option anonymousNbt`；1.21.11 实际是 **`Identifier + lengthPrefixed(65536)(Optional<Tag>)`**
> （用 `javap` + 服务端 codec 反解验证）
> **空 payload 必须 `VarInt(1)+0x00`，否则 Paper 立即 DecoderException 断线**

### 2) `protocol.json` 缺口
`Particle.data` 的 switch 无 default → 无数据粒子（`explosion_emitter`）解码报错
→ 在 `proto.py` 加"无 default switch = void"语义回退，**243 次回退写入 `meta.json` 审计**（不静默）

### 3) 3 个包会被服务端语义校验断线
`cookie_response`（无 pending cookie request）· `chat_session_update`（无 Mojang 会话签名）· `configuration_acknowledged`（未请求重配置）
→ 各自**独立连接**发送，保证 66 种都成功发过且不污染其余 64 包

### 4) op 依赖
`query_block_nbt`/`entity_nbt` 需 `COMMANDS_GAMEMASTER`（`javap handleBlockEntityTagQuery`）→ runner 写 `ops.json(level=4)`

### 5) `keep_alive`/`teleport_confirm` 必须用服务端最近下发的真实 id

## 声音修复（按 Paper 真实行为，避免双重音效）
### 关键发现
> **Paper 的 41 次 `sound_effect` 里没有一条是方块破/放音**
> 真实只有：`chest.open/close`、`attack.strong/nodamage`、`sheep.ambient/hurt/step`、`tnt.primed`
> **方块破/放音在 vanilla 是客户端本地预测播放，服务端不发**

### 结果
- `sound_effect(0x73)` 包编码器：`VarInt(registryId+1) + VarInt(source) + **i32 x/y/z（1/8 格定点）** + f32 vol + f32 pitch + i64 seed`
- **Holder 写 id+1**（0 保留给 `Holder.direct`）
- sound 注册表从 jar 导出 **1838 条** → `reference/mcdata/sound_events.json`
- **只接 Paper 真的发的 4 种**：`chest.open`/`chest.close`/`attack.strong`/`hurt`
- **break/place 已移除**（避免双重音）
- 开箱音与 Paper **字节级一致**（前 5 字节 `73 ca02 04` 完全相同）

## 记录：全操作机器人用法
```powershell
powershell -ExecutionPolicy Bypass -File build\tmp\fullbot\run_full_action.ps1 -Round 1
python build\tmp\fullbot\selftest_codec.py            # 2565/2565 字节级
python build\tmp\fullbot\selftest_actions.py          # 66/66 覆盖
```
