package com.mcchajian.rt.bukkit;

/**
 * P6d：{@link org.bukkit.entity.Player} 的<b>真实类</b>实现（契约
 * {@code docs/contracts/handle-unify-v1.md} §1）。
 *
 * <p>继承 P6c 的 {@link com.mcchajian.rt.entity.McEntity}（真实类），并实现
 * {@code Player} 接口：{@link #getName()} 由 {@code McEntity} 返回 {@code "McPlayer"}，
 * {@link #isOnline()} 恒为 {@code true}，{@link #getWorld()} 与
 * {@link #getLocation()} 使用构造时注入的 {@link McWorld}（因此
 * {@code Location.getWorld()} <b>不再为 null</b>）。
 *
 * <p><b>Task-121 返回值策略</b>（遵守 {@code docs/C++优先准则与搬运度矩阵.md} §9.2
 * 「永远禁止返回编造的值」，与 {@code McWorld} 同一口径）：
 * <ul>
 *   <li><b>能真实实现</b> → 读 C++ 实体池（血量/坐标/死亡，0 JNI）或读 Java 侧真实状态
 *       字段（经验/等级/饥饿/游戏模式/飞行/速度/时间/显示名/Tab/重生点/朝向…）；</li>
 *   <li><b>不能实现</b> → 抛 {@link UnsupportedOperationException}（消息写明缺什么），
 *       不再返回“看起来合理但错误”的 null / 0 / false / 空操作；</li>
 *   <li><b>空集合/false 确实正确</b>（无客户端连接 ⇒ 无末影珍珠跟踪、Player 不能水下呼吸）
 *       → 保留并就地注释。</li>
 * </ul>
 * <p>尚无数据源的方法按“缺什么”分类抛 UOE：网络会话（ping/address/kick/转移）、
 * 玩家档案（白名单/封禁/统计/首末登录）、GUI 与容器界面、射线/目标选择、物品冷却/配方/进度、
 * 资源包、药水/属性/会话、音效/粒子/方块变更发包等。待办清单见 Task-121 报告。
 *
 * <p><b>P1-05（消息子系统）已接线</b>：{@code sendMessage*} / {@code sendTitle*} /
 * {@code sendActionBar*} / {@code showTitle}/{@code resetTitle}/{@code clearTitle} /
 * {@code sendPlainMessage}/{@code sendRichMessage} / Tab 头尾都走
 * {@link com.mcchajian.rt.chat.MessageBridge} → 774 clientbound 包（System Chat 0x77、
 * Title 0x70/0x6E/0x71/0x0E、Action Bar 0x55、Tab List 0x78），真实到达客户端；
 * Adventure {@code Component} 经 {@link com.mcchajian.rt.chat.MessageWire} 编码为
 * 网络 NBT（支持 text/color/装饰/extra/换行/translate；click/hover 等明确报错，
 * 见该类注释「支持范围」）。
 *
 * <p><b>限制</b>：无网络连接、无 AI/碰撞/持久化；背包是真实 41 槽存储，血量/坐标/死亡在 C++ 池。
 * 消息按「当前逻辑在线玩家 = 所有 PLAY 连接」投递（v1 无 per-connection 玩家身份，
 * 见 {@link com.mcchajian.rt.chat.MessageBridge} 类注释 target 语义）。
 */
public final class McPlayer extends com.mcchajian.rt.entity.McEntity
        implements org.bukkit.entity.Player {

    // L-P2-04：定向发包用到的 774 clientbound 包 ID / payload 编码器（只读别名，
    // 避免每个 send* 方法里重复写长全限定名；MessageBridge.sendTo 已就绪）。
    private static final int PACKET_SYSTEM_CHAT =
            com.mcchajian.rt.chat.MessageWire.PACKET_SYSTEM_CHAT;
    private static final int PACKET_SET_TITLE_TEXT =
            com.mcchajian.rt.chat.MessageWire.PACKET_SET_TITLE_TEXT;
    private static final int PACKET_SET_SUBTITLE_TEXT =
            com.mcchajian.rt.chat.MessageWire.PACKET_SET_SUBTITLE_TEXT;
    private static final int PACKET_SET_ACTION_BAR_TEXT =
            com.mcchajian.rt.chat.MessageWire.PACKET_SET_ACTION_BAR_TEXT;
    private static final int PACKET_SET_TITLES_ANIMATION =
            com.mcchajian.rt.chat.MessageWire.PACKET_SET_TITLES_ANIMATION;
    private static final int PACKET_CLEAR_TITLES =
            com.mcchajian.rt.chat.MessageWire.PACKET_CLEAR_TITLES;
    private static final int PACKET_TAB_LIST =
            com.mcchajian.rt.chat.MessageWire.PACKET_TAB_LIST;

    // ==================================================================
    //  fix-command-visual：「服务端状态变更 → 客户端同步」通道
    //
    //  根因（用户可见）：{@code setGameMode()}/{@code teleport()} 过去只改 Java 字段 /
    //  实体池坐标，**不发包** → 客户端 HUD 模式不刷新、{@code /tp} 后客户端原地不动、
    //  native 的 0x37 创造物品栏闸门也不知道模式变了。
    //
    //  这里按真实 774 codec 布局补发包（复用既有 1 次 JNI 的
    //  {@code NativeBridge.sendPlayPacket} 通道，与 chat/BossBar/WorldBorder 同一条）：
    //
    //  | 状态变更 | 包 | payload（权威来源，不猜） |
    //  |---|---|---|
    //  | {@code setGameMode} | 0x44 player_info_update (UPDATE_GAME_MODE) | VarInt(bitset) + VarInt(count) + UUID + VarInt(gamemode) |
    //  | {@code setGameMode} | 0x3E player_abilities | i8 flags + f32 flyingSpeed + f32 walkingSpeed |
    //  | {@code teleport} | 0x46 synchronize_player_position（774 新格式） | VarInt(teleportId) + Vec3 pos + Vec3 delta + f32 yaw/pitch + i32BE relatives |
    //
    //  包 ID 出处：{@code native/src/net/play_state.h} 的 {@code kPlayClientbound*}
    //  （由真实 Paper 1.21.11 codec 反汇编 + 抓包核对），774 位置包格式出处：
    //  {@code native/src/net/join_game.cpp mc_net_encode_sync_position}（fix-update-tags 已对拍）。
    //  方块/实体传送的 chunk 中心增量由 native 侧（{@code Acceptor}/{@code handle_play_move}）
    //  在下一次移动包里补齐（见 {@link com.mcchajian.rt.Bootstrap#takeServerTeleport}）。
    // ==================================================================

    /** {@code clientbound/minecraft:player_info_update}（774）。 */
    private static final int PACKET_PLAYER_INFO_UPDATE = 0x44;
    /** {@code clientbound/minecraft:player_abilities}（774）。 */
    private static final int PACKET_PLAYER_ABILITIES = 0x3E;
    /** {@code clientbound/minecraft:synchronize_player_position}（774）。 */
    private static final int PACKET_SYNC_POSITION = 0x46;
    /**
     * {@code clientbound/minecraft:set_experience}（774）。
     *
     * <p>与 native {@code play_state.h} 的 {@code kPlayClientboundSetExperience = 0x65}
     * 同值（同一份 774 codec 结论）：{@code f32(progress) + VarInt(level) + VarInt(total)}。
     */
    private static final int PACKET_SET_EXPERIENCE = 0x65;

    /**
     * {@code clientbound/minecraft:disconnect}（774 PLAY，包 ID 0x20）。
     *
     * <p>线缆 id 来源：1.21.11 {@code GameProtocols.CLIENTBOUND_TEMPLATE} 的 clientbound
     * 包序（bundle=0x00、add_entity=0x01 … delete_chat=0x1F、disconnect=0x20、
     * disguised_chat=0x21；与 native {@code kPlayClientboundDisguisedChat = 0x21} 互证）。
     * payload = {@code MessageWire.componentNbt(reason)}（与
     * {@code ClientboundDisconnectPacket} 的 {@code TRUSTED_CONTEXT_FREE_STREAM_CODEC}
     * 同一 Component NBT 编码）。客户端收到后自行断开 TCP；宿主 acceptor 在 socket EOF
     * 时走既有断线清理（PlayerRegistry.onLeave / 存档落盘）。
     */
    private static final int PACKET_DISCONNECT = 0x20;
    /** ClientboundTransfer（774 PLAY common 内联包）：payload = hostname Utf + port VarInt。 */
    private static final int PACKET_TRANSFER = 0x7F;
    /** ClientboundSetCamera：payload = VarInt(camera entity id)。 */
    private static final int PACKET_SET_CAMERA = 0x5B;
    /** ClientboundSetHealth：f32 health + VarInt food + f32 saturation。 */
    private static final int PACKET_SET_HEALTH = 0x66;
    /** ClientboundUpdateAttributes：VarInt entityId + VarInt count + entries。 */
    private static final int PACKET_UPDATE_ATTRIBUTES = 0x81;
    /** 经验同步证据日志预算（首次 64 条；无连接的合成路径完全不打印）。 */
    private static final java.util.concurrent.atomic.AtomicLong XP_SYNC_LOG_BUDGET =
            new java.util.concurrent.atomic.AtomicLong(0L);
    /** {@code Action.UPDATE_GAME_MODE} 序数（{@code ClientboundPlayerInfoUpdatePacket$Action}）。 */
    private static final int ACTION_UPDATE_GAME_MODE = 2;
    // Abilities 位掩码（{@code net.minecraft.world.entity.player.Abilities} 4 个布尔；
    // 与 native 的 kPlayAbilities* 常量逐位同值）。
    private static final int ABILITY_INVULNERABLE = 1;  // bit0
    private static final int ABILITY_FLYING = 2;        // bit1
    private static final int ABILITY_CAN_FLY = 4;       // bit2
    private static final int ABILITY_INSTABUILD = 8;    // bit3
    /** Abilities 默认速度（vanilla {@code Abilities} 默认值；native 同常量）。 */
    private static final float DEFAULT_FLYING_SPEED = 0.05F;
    private static final float DEFAULT_WALKING_SPEED = 0.1F;
    /** 0x46 teleportId 发号器（客户端只要求 Teleport Confirm 原样带回；全局递增即可）。 */
    private static final java.util.concurrent.atomic.AtomicInteger NEXT_TELEPORT_ID =
            new java.util.concurrent.atomic.AtomicInteger(1);

    /** 世界坐标 X（契约 §1：{@code loc=(3.5,5.0,5.5)}）。 */
    public static final double PLAYER_X = 3.5d;
    /** 世界坐标 Y。 */
    public static final double PLAYER_Y = 5.0d;
    /** 世界坐标 Z。 */
    public static final double PLAYER_Z = 5.5d;
    /** 初始血量（占位，与实体一致）。 */
    private static final double FULL_HEALTH = 20.0d;

    /**
     * 玩家背包（真实 41 槽存储：36 主背包 + 4 护甲 + 1 副手）。
     *
     * <p>每个玩家句柄只创建一个实例（否则 {@code getInventory()} 每次返回新实例会让
     * 写入丢在旧实例里）。存储本身是玩家状态，不是世界数据副本。实现类是
     * {@link com.mcchajian.rt.inventory.PlayerInventoryImpl}（真实类，取代 P5 代理壳），
     * 并在构造时注册到 {@link com.mcchajian.rt.inventory.InventoryBridge} 供网络层读取。
     */
    private final org.bukkit.inventory.PlayerInventory inventory;
    /**
     * P1-13：C++ 实体池槽号（构造时捕获）。
     *
     * <p>用途：{@code /tp} 的坐标写路径。实体池契约（{@code entity-pool-v1 §2.1}）的
     * 48 B 槽是 x/y/z 的唯一真值，但 native 侧没有导出坐标写 JNI，且 {@code native/**}
     * 不在命令子系统写域 —— 因此这里按冻结布局 0-JNI 直写池内 x/y/z（{@link #teleport}）。
     */
    private final int poolSlot;

    // ==================================================================
    // L-P2-04：真实连接玩家身份（每连接一个 McPlayer；0 = 合成回退玩家）
    //
    // 多连接共享同一背包/位置/gamemode 的根因是"只有一个 McPlayer 实例"。
    // 现在 C++ 连接线程在进 PLAY 时经 PlayerRegistry upcall 为每个连接创建独立
    // 实例（本类新增构造器），因此：
    //   · networkEntityId = 该连接的 PlaySlot::entity_id（发包定向/事件解析的键）；
    //   · playerUuid = 该玩家真实 UUID（离线派生或正版认证，不伪造）；
    //   · 背包/位置/经验/游戏模式等全部状态都是本实例自己的字段/实体池槽。
    // 合成回退玩家保持 networkEntityId=0、上行为逐字不变（默认 43 行输出、门禁）。
    // ==================================================================

    /** 网络实体 id（{@code >0} = 真实连接；{@code 0} = 合成回退玩家）。 */
    private final int networkEntityId;

    /** 真实玩家 UUID（{@code null} = 合成玩家 → 回落 {@link com.mcchajian.rt.entity.McEntity} 派生 UUID）。 */
    private final java.util.UUID playerUuid;

    /** 在线状态：真实玩家断线后为 {@code false}；合成玩家恒 {@code true}。 */
    private volatile boolean online = true;

    // ==================================================================
    // P1-09：资源包（Player.setResourcePack / addResourcePack / pop）
    //
    // 线缆真值见 com.mcchajian.rt.plugin.ResourcePackWire（774 PLAY
    // resource_pack_push=0x4F / pop=0x4E，真实 codec 实测 + javap 反汇编）。
    // 投递复用 P1-05 已实测的 sendPlayPacket 通道（1 次 JNI/包，native 只加帧）。
    //
    // 状态语义（诚实标注，不伪造客户端状态）：
    //   · resourcePackId/url/hash = "本端最近一次成功写入网络通道的 push"；
    //   · hasResourcePack() 由它派生（不是 client "SUCCESSFULLY_LOADED"）；
    //   · 客户端回执（PlayerResourcePackStatusEvent）无法观测：native 侧尚未转发
    //     serverbound resource_pack 包，且 native/** 不在本任务写域 —— 因此
    //     getResourcePackStatus() 保持明确 UOE（不返回编造的 LOADED 状态）。
    // ==================================================================

    /** 最近一次成功下发的资源包 id（null = 本端未下发过）。 */
    private volatile java.util.UUID resourcePackId;
    /** 最近一次下发的 hash hex（空串 = 客户端不校验）。 */
    private volatile String resourcePackHash = "";
    /** 最近一次下发的 url（诊断用）。 */
    private volatile String resourcePackUrl = "";

    /** 资源包 id 派生（与 paper-api 默认方法一致：{@code nameUUIDFromBytes(url UTF-8)}）。 */
    private static java.util.UUID resourcePackIdFor(final String url) {
        return java.util.UUID.nameUUIDFromBytes(
                url.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** {@code String prompt} → 组件（CraftChatMessage.fromStringOrOptional 同款：§ legacy）。 */
    private static net.kyori.adventure.text.Component resourcePackPrompt(final String prompt) {
        if (prompt == null || prompt.isEmpty()) {
            return null;
        }
        return com.mcchajian.rt.chat.MessageBridge.legacyComponent(prompt);
    }

    /** hash 字节数组 → 小写 hex；null → 空串（CraftPlayer：null = 不校验）。 */
    private static String resourcePackHashHex(final byte[] hash) {
        return com.mcchajian.rt.plugin.ResourcePackWire.sha1Hex(hash);
    }

    /**
     * 下发 {@code resource_pack_push} 的唯一实现点（所有 setResourcePack/addResourcePack
     * 重载最终都收敛到这里）。
     *
     * @param id     资源包 id（不可为 null）
     * @param url    下载地址（不可为 null）
     * @param hash   SHA-1 hex（null/空 = 不校验；≤ 40 字符）
     * @param prompt 提示组件（null = 不下发）
     * @param force  true = 强制接受
     */
    private void pushResourcePack(final java.util.UUID id, final String url, final String hash,
                                  final net.kyori.adventure.text.Component prompt,
                                  final boolean force) {
        final byte[] payload = com.mcchajian.rt.plugin.ResourcePackWire.push(
                id, url, hash, force, prompt);
        // C1（数据泄漏修复）：Player#setResourcePack 是「只发给这个玩家」的语义
        // （CraftPlayer.handlePushResourcePack = 该玩家的 ServerPlayer.connection.send）。
        // 有真实连接身份 → sendPushTo(entityId)；仅合成回退玩家（networkEntityId==0）才广播。
        // Server#setResourcePack 的「所有人」语义仍由 McServer 逐个玩家调用本方法实现。
        final int written = com.mcchajian.rt.plugin.ResourcePackBridge.sendPushTo(
                getNetworkEntityId(), payload);
        // 只有通道真的接受（>=0）才记录状态；未接线（-1）时绝不假装已下发。
        if (written >= 0) {
            this.resourcePackId = id;
            this.resourcePackHash = (hash == null) ? "" : hash;
            this.resourcePackUrl = url;
        }
    }

    /** 下发 {@code resource_pack_pop}（null = 移除全部）。 */
    private void popResourcePacks(final java.util.UUID id) {
        final byte[] payload = com.mcchajian.rt.plugin.ResourcePackWire.pop(id);
        // C1：移除资源包同样只针对本玩家（CraftPlayer.handlePushResourcePack 同款定向）。
        final int written = com.mcchajian.rt.plugin.ResourcePackBridge.sendPopTo(
                getNetworkEntityId(), payload);
        if (written >= 0) {
            final java.util.UUID current = this.resourcePackId;
            if (id == null || current == null || current.equals(id)) {
                this.resourcePackId = null;
                this.resourcePackHash = "";
                this.resourcePackUrl = "";
            }
        }
    }

    /** 最近一次下发的资源包 url（本运行时新增诊断 API；null/空 = 未下发过）。 */
    public String getResourcePackUrl() {
        return this.resourcePackUrl;
    }

    /** 实体池 48 B 槽布局（冻结契约 {@code entity-pool-v1 §2.1}）。 */
    private static final int POOL_SLOT_BYTES = com.mcchajian.rt.Layout.ENTITY_POOL_SLOT_BYTES;
    private static final int POOL_OFF_X = 8;
    private static final int POOL_OFF_Y = 16;
    private static final int POOL_OFF_Z = 24;
    /** 池基址（宿主在 JVM 创建前经 {@code MCCHAJIAN_ENTITY_POOL} 导出）；0 = 不可用。 */
    private static final long POOL_BASE = resolvePoolBase();

    /** 读池基址环境变量（十进制绝对地址）；缺失/非法返回 0（使用时明确报错）。 */
    private static long resolvePoolBase() {
        final String raw = System.getenv("MCCHAJIAN_ENTITY_POOL");
        if (raw == null || raw.trim().isEmpty()) {
            return 0L;
        }
        try {
            final long value = Long.parseLong(raw.trim());
            return (value > 0L) ? value : 0L;
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    /**
     * 权限：真实 {@link org.bukkit.permissions.PermissibleBase}（懒初始化）。
     *
     * <p>数据源：{@link com.mcchajian.rt.permission.OpsOperator}（按玩家名 + UUID 查
     * {@code ops.json} 的真实 OP 状态），因此 {@code hasPermission}/{@code isOp} 不再是
     * UOE、也不是"恒 true/false"的编造值。懒初始化保证默认运行（无人查权限）不加载
     * OP 数据源、不产生日志。
     */
    private volatile org.bukkit.permissions.PermissibleBase permissible;

    // ==================================================================
    // Task-121 补：玩家 Java 侧可变状态（真实字段，不再是 null/0/false 占位）
    //
    // 语义边界：C++ 实体池 48B 槽（契约 entity-pool-v1 §2.1，冻结）只存
    //   id/type/x/y/z/health/dead，血量/坐标/死亡在池里（0 JNI 读、1 JNI 写）；
    //   经验/等级/饥饿/游戏模式/飞行/速度/时间/显示名/Tab/重生点等 Bukkit 玩家状态
    //   本来就不在池里，按同类 McWorld 的口径放在 Java 侧字段，getter 读字段、
    //   setter 写字段。初值是 Bukkit/vanilla 语义的真实初值（exp=0、level=0、
    //   foodLevel=20、gameMode=SURVIVAL、flySpeed=0.05 …），不是占位假值。
    // ==================================================================

    /** 经验进度（0.0–1.0，指向下一级）。 */
    private float exp;
    /** 经验等级。 */
    private int level;
    /** 总经验点（与 level/exp 由 vanilla 公式保持一致）。 */
    private int totalExperience;
    /** 经验变化冷却 tick。 */
    private int expCooldown;
    /** 饥饿值（0–20；vanilla 满饥饿 20）。 */
    private int foodLevel = 20;
    /** 饱和度。 */
    private float saturation = 5.0f;
    /** 消耗度。 */
    private float exhaustion;
    /** 游戏模式（默认生存）。 */
    private volatile org.bukkit.GameMode gameMode = org.bukkit.GameMode.SURVIVAL;
    /** 上一个游戏模式（null = 从未切换，是真实初值）。 */
    private org.bukkit.GameMode previousGameMode;
    /** 是否允许飞行。 */
    private boolean allowFlight;
    /** 是否正在飞行。 */
    private boolean flying;
    /** 飞行速度（Bukkit 默认 0.05）。 */
    private float flySpeed = 0.05f;
    /** 行走速度（Bukkit 默认 0.2）。 */
    private float walkSpeed = 0.2f;
    /** 是否疾跑。 */
    private boolean sprinting;
    /** 最大氧气（vanilla Player 默认 300 tick）。 */
    private int maximumAir = 300;
    /** 剩余氧气。 */
    private int remainingAir = 300;
    /** 最大生命（vanilla 默认 20）。 */
    private double maxHealth = 20.0d;
    /** 玩家属性实例（懒创建；/attribute、AttributeInstance API 与 UpdateAttributes 0x81 的真实状态）。 */
    private final java.util.Map<org.bukkit.attribute.Attribute, AttributeInstanceImpl> attributeInstances =
            new java.util.HashMap<org.bukkit.attribute.Attribute, AttributeInstanceImpl>();
    /** 生命缩放值。 */
    private double healthScale = 20.0d;
    /** 是否启用生命缩放。 */
    private boolean healthScaled;
    /** 伤害吸收量。 */
    private double absorptionAmount;
    // P22（combat-sidecar-v1）：lastDamage / noDamageTicks 的真值已搬入 C++ 战斗侧车
    // （combat.h 的 last_damage / hurt_until_tick），Java 不再持有副本；
    // getter/setter 走 McEntity 的 0-JNI 委托（见下）。
    /** 最大无伤 tick（vanilla 默认 20；纯上限常量，非战斗真值）。 */
    private int maximumNoDamageTicks = 20;
    /** 受击方向（度）。 */
    private float hurtDirection;
    /** 身体朝向 yaw。 */
    private float bodyYaw;
    /** 玩家时间（世界时间偏移，相对/绝对由 {@link #playerTimeRelative} 决定）。 */
    private long playerTime;
    /** 玩家时间是否相对服务器时间。 */
    private boolean playerTimeRelative = true;
    /** 玩家时间偏移。 */
    private long playerTimeOffset;
    /** 玩家天气（null = 跟随服务器天气，是真实初值）。 */
    private org.bukkit.WeatherType playerWeather;
    /** 自定义显示名（null = 未设置 → getDisplayName 回落 getName）。 */
    private String displayName;
    /** Tab 名（null = 未设置 → getPlayerListName 回落 getName）。 */
    private String playerListName;
    /**
     * Tab 名的 Adventure 视图（{@link #playerListName(net.kyori.adventure.text.Component)}）。
     *
     * <p>null = 未设置（0x44 UPDATE_DISPLAY_NAME 发"清除自定义名"）。
     */
    private net.kyori.adventure.text.Component playerListNameComponent;
    /**
     * P1-08：玩家自己的计分板（null = 尚未设置 → getScoreboard 回落主计分板）。
     *
     * <p>与 Bukkit 语义一致：默认主计分板；{@code setScoreboard(newBoard)} 后立即把
     * newBoard 的 objectives/scores/slots/teams 全量重下发（0x68/0x6C/0x60/0x6B）。
     */
    private org.bukkit.scoreboard.Scoreboard scoreboard;
    /** Tab 头/尾（null = 未设置，是真实初值）。 */
    private String playerListHeader;
    /** Tab 尾。 */
    private String playerListFooter;
    /**
     * P1-05：Tab 头/尾的真实<b>组件</b>值（Adventure API 视图 + 0x78 Tab List 的发送源）。
     *
     * <p>null = 从未发送过（{@code playerListHeader()/playerListFooter()} 返回 empty，
     * 与 Bukkit 语义一致）。{@link #sendPlayerListHeader}/{@link #sendPlayerListFooter}
     * 与 legacy {@code setPlayerListHeader*} 都维护这两个字段。
     */
    private net.kyori.adventure.text.Component playerListHeaderComponent;
    private net.kyori.adventure.text.Component playerListFooterComponent;
    /** Tab 排序值。 */
    private int playerListOrder;
    /** Tab 可见性（默认 true）。 */
    private boolean listed = true;
    /** 是否已被跨服转移（{@link #transfer(String, int)} 真实发出 0x7F 后置 true）。 */
    private boolean transferred;
    /** 旁观镜头目标（{@link #setSpectatorTarget(org.bukkit.entity.Entity)} 最近一次下发；null = 自身视角）。 */
    private org.bukkit.entity.Entity spectatorTarget;
    /** 最近一次 Set Camera 下发的 camera entity id（自身 id = 恢复正常视角）。 */
    private int spectatorCameraEntityId;
    /** 客户端 locale（合成玩家无客户端上报 → 构造时取 API 默认 en_US）。 */
    private java.util.Locale locale = java.util.Locale.US;
    /** 主手（默认右手）。 */
    private org.bukkit.inventory.MainHand mainHand = org.bukkit.inventory.MainHand.RIGHT;
    /** 罗盘目标（构造时 = 世界出生点）。 */
    private org.bukkit.Location compassTarget;
    /** 重生点（null = 未设置，是真实初值）。 */
    private org.bukkit.Location respawnLocation;
    /** 床重生点（null = 未设置，是真实初值）。 */
    private org.bukkit.Location bedSpawnLocation;
    /** 最近死亡点（null = 从未死亡，是真实初值）。 */
    private org.bukkit.Location lastDeathLocation;
    /** 被 hidePlayer 隐藏的玩家 UUID（canSee 的数据源）。 */
    private final java.util.Set<java.util.UUID> hiddenPlayers = new java.util.LinkedHashSet<>();
    /** 是否可拾取物品。 */
    private boolean canPickupItems = true;
    /** 远离后是否移除。 */
    private boolean removeWhenFarAway = true;
    /** 是否影响刷怪。 */
    private boolean affectsSpawning = true;
    /** 是否可碰撞。 */
    private boolean collidable = true;
    /** 是否在睡觉。 */
    private boolean sleeping;
    /** 睡眠 tick。 */
    private int sleepTicks;
    /** 是否忽略睡眠。 */
    private boolean sleepingIgnored;
    /** 是否看过胜利界面。 */
    private boolean seenWinScreen;
    /** 滑翔/游泳/激流/跳跃/AI 状态。 */
    private boolean gliding;
    private boolean swimming;
    private boolean riptiding;
    private boolean jumping;
    private boolean ai = true;
    /** 飞行时摔落伤害三态（默认 NOT_SET = 未设置，是真实初值）。 */
    private net.kyori.adventure.util.TriState flyingFallDamage =
            net.kyori.adventure.util.TriState.NOT_SET;
    /** 最近击杀者（null = 未被玩家击杀，是真实初值）。 */
    private org.bukkit.entity.Player killer;
    /** Warden 警告状态。 */
    private int wardenWarningLevel;
    private int wardenWarningCooldown;
    private int wardenTimeSinceLastWarning;
    /** 蜜蜂螫针状态。 */
    private int beeStingersInBody;
    private int beeStingerCooldown;
    private int nextBeeStingerRemoval;
    /** 身上箭状态。 */
    private int arrowsInBody;
    private int arrowsStuck;
    private int arrowCooldown;
    private int nextArrowRemoval;

    /**
     * 合成玩家（世界由 {@code Bootstrap} 注入的 {@code McWorld} 单例）。
     *
     * @param world 所属世界；其 {@code getName()} 为 {@code "world"}
     */
    public McPlayer(final McWorld world) {
        // P1-13：槽号是 /tp 的 0-JNI 坐标写路径需要的真实身份，构造时捕获一次。
        this(world, 0, "McPlayer", null, PLAYER_X, PLAYER_Y, PLAYER_Z,
                com.mcchajian.rt.entity.McEntity.spawn(
                        org.bukkit.entity.EntityType.PLAYER,
                        PLAYER_X, PLAYER_Y, PLAYER_Z, FULL_HEALTH));
    }

    /**
     * L-P2-04：<b>真实连接玩家</b>（每网络连接一个实例，互不共享任何状态）。
     *
     * @param world          所属世界
     * @param networkEntityId 网络实体 id（{@code PlaySlot::entity_id}，必须 {@code >0}）
     * @param name           登录验证过的真实玩家名
     * @param uuid           真实 UUID（{@code null} = 不可用 → 回落派生 UUID）
     * @param x              首帧服务端坐标 X
     * @param y              首帧服务端坐标 Y
     * @param z              首帧服务端坐标 Z
     */
    public McPlayer(final McWorld world, final int networkEntityId, final String name,
                    final java.util.UUID uuid, final double x, final double y, final double z) {
        // 每玩家各自占一个 C++ 实体池槽（位置/血量/死亡独立，0 JNI 读）。
        this(world, networkEntityId, (name != null && !name.isEmpty()) ? name : "McPlayer",
                uuid, x, y, z,
                com.mcchajian.rt.entity.McEntity.spawn(
                        org.bukkit.entity.EntityType.PLAYER, x, y, z, FULL_HEALTH));
    }

    /** 池槽已由 {@link com.mcchajian.rt.entity.McEntity#spawn} 占好的构造器。 */
    private McPlayer(final McWorld world, final int networkEntityId, final String name,
                     final java.util.UUID uuid, final double x, final double y,
                     final double z, final int slot) {
        super(name, org.bukkit.entity.EntityType.PLAYER,
                x, y, z,
                // P9-2：玩家也是池里的实体（1 次 JNI spawn），血量/死亡状态在 C++ 侧。
                slot,
                world);
        this.networkEntityId = (networkEntityId > 0) ? networkEntityId : 0;
        this.playerUuid = uuid;
        this.poolSlot = slot;
        // 事件生产者修复（2026-12-11）：把"网络 entity_id ↔ 本玩家的 C++ 实体池槽"登记给
        // native。真实客户端攻击实体（Use Entity 0x19 mouse=attack）由 C++ tick 线程用
        // mc_combat_attack 结算，需要这张映射才能找到受害者/攻击者的血量槽。
        // 纯 JVM 自检（无宿主 RegisterNatives）时静默跳过 —— 不影响任何既有路径。
        if (this.networkEntityId > 0 && slot >= 0) {
            try {
                com.mcchajian.rt.NativeBridge.playerBindSlot(this.networkEntityId, slot);
            } catch (Throwable unbound) {
                // 无宿主绑定：跳过（不打印，避免纯 JVM 路径多出日志）
            }
        }
        // 背包：真实类（41 槽），不再是 P5 的动态代理壳；构造后立即
        //  1) 授予可配置的默认起始物品（系统属性/环境变量，见 InventoryDefaults），
        //  2) 注册到 InventoryBridge：网络层（C++ acceptor 连接线程经 JNI）
        //     读取主手物品/切槽/扣减/进服同步都用这份真实存储。
        // L-P2-04：真实玩家按 entityId 注册（网络层所有背包 JNI 调用都带 entity_id，
        // 路由到各自实例）；合成回退玩家（entityId=0）仍注册为默认实例。
        this.inventory = new com.mcchajian.rt.inventory.PlayerInventoryImpl(this);
        final com.mcchajian.rt.inventory.PlayerInventoryImpl realInventory =
                (com.mcchajian.rt.inventory.PlayerInventoryImpl) this.inventory;
        com.mcchajian.rt.inventory.InventoryDefaults.apply(realInventory);
        if (this.networkEntityId > 0) {
            com.mcchajian.rt.inventory.InventoryBridge.registerForPlayer(this.networkEntityId,
                    realInventory);
        } else {
            com.mcchajian.rt.inventory.InventoryBridge.register(realInventory);
        }
        com.mcchajian.rt.inventory.InventoryBridge.runSelfTestIfRequested();
        // 罗盘目标初值 = 世界真实出生点（McWorld.getSpawnLocation 是真实实现）。
        this.compassTarget = world.getSpawnLocation();
    }

    // ==================================================================
    // L-P2-04：网络身份 / 位置同步 / 定向发包
    // ==================================================================

    /**
     * 网络实体 id（{@code PlaySlot::entity_id}）；{@code 0} = 合成回退玩家（无连接）。
     *
     * <p>{@link com.mcchajian.rt.player.PlayerRegistry} 以它为键，事件
     * {@code getPlayer()} 按事件里的 entity_id 解析到本实例；发包按它定向。
     */
    public int getNetworkEntityId() {
        return this.networkEntityId;
    }

    /**
     * 移除该玩家：先解绑 native 的"网络 entity_id → 实体池槽"映射，再走基类 despawn。
     *
     * <p>为什么必须先解绑：C++ 实体池槽在 despawn 后可被复用；若映射残留，之后真实客户端
     * 攻击（Use Entity）可能按陈旧映射结算到别的实体。解绑后 tick 线程查不到槽 →
     * 明确不结算（不伪造）。
     */
    @Override
    public void remove() {
        // fix-potion-equip：先释放本玩家在 ext 侧车的效果/乘客槽（网络 entity id 即将
        // 解绑，之后不再有人会消费这些条目；不发 0x82/0x4C —— 连接自己已关闭）。
        releaseExtState();
        if (this.networkEntityId > 0) {
            try {
                com.mcchajian.rt.NativeBridge.playerBindSlot(this.networkEntityId, -1);
            } catch (Throwable unbound) {
                // 无宿主绑定：跳过
            }
        }
        super.remove();
    }

    @Override
    public java.util.UUID getUniqueId() {
        // 真实玩家返回其真实 UUID；合成玩家保持 McEntity 的确定性派生 UUID。
        return (this.playerUuid != null) ? this.playerUuid : super.getUniqueId();
    }

    @Override
    public int getEntityId() {
        // Bukkit 语义：客户端可见的服务端实体 id = 该连接的 PlaySlot::entity_id。
        // 合成玩家保持既有 Java 侧 id（默认输出/事件不受影响）。
        return (this.networkEntityId > 0) ? this.networkEntityId : super.getEntityId();
    }

    /**
     * 网络层接受一次移动后同步该玩家<b>自己的</b> C++ 实体池槽坐标/朝向（0 JNI）。
     *
     * <p>只写本实例的槽，因此两个玩家的 {@code getLocation()} 互不影响（修复
     * 「多连接共享同一位置」）。池未挂载（纯 JVM 自检）时静默跳过（坐标本来也没有
     * 权威数据源，绝不伪造）。
     *
     * @param x    服务端权威 X
     * @param y    服务端权威 Y
     * @param z    服务端权威 Z
     * @param yaw  朝向 yaw（{@code NaN} = 该包不带朝向，保持原值）
     * @param pitch 朝向 pitch（{@code NaN} = 保持原值）
     */
    public void applyNetworkPosition(final double x, final double y, final double z,
                                    final float yaw, final float pitch) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return;  // 非法坐标（网络层已校验；这里双保险，绝不写入伪造坐标）
        }
        if (POOL_BASE != 0L && this.poolSlot >= 0) {
            final long address = POOL_BASE + (long) this.poolSlot * POOL_SLOT_BYTES;
            com.mcchajian.rt.UnsafeAccess.putDouble(address + POOL_OFF_X, x);
            com.mcchajian.rt.UnsafeAccess.putDouble(address + POOL_OFF_Y, y);
            com.mcchajian.rt.UnsafeAccess.putDouble(address + POOL_OFF_Z, z);
        }
        if (!Float.isNaN(yaw) && !Float.isNaN(pitch)) {
            setRotation(yaw, pitch);
        }
    }

    /** 断线标记（{@link com.mcchajian.rt.player.PlayerRegistry#onLeave(int)} 调用）：{@code isOnline()=false}。 */
    public void markOffline() {
        this.online = false;
    }

    /**
     * 只发给本玩家自己连接的一个已编码包（L-P2-04 定向发包）。
     *
     * <p>{@link com.mcchajian.rt.chat.MessageBridge#sendTo(long, int, byte[])} 直接接受
     * {@code target = entityId}：native 侧只写 {@code PlaySlot::entity_id == target} 的
     * 那一个 socket。合成玩家（entityId=0）保持 {@code target=0}（= 所有 PLAY 连接），
     * 与改造前单玩家语义逐字一致。
     *
     * @return 实际写出连接数（0 = 该玩家已断线；-1 = 未接线）
     */
    private int sendToSelf(final int packetId, final byte[] payload) {
        final int target = (this.networkEntityId > 0) ? this.networkEntityId : 0;
        return com.mcchajian.rt.chat.MessageBridge.sendTo(target, packetId, payload);
    }

    /**
     * 只发给本玩家自己连接的一个已编码包（L-P2-04 定向发包）。
     *
     * <p>与 {@link #sendToSelf} 同一条 {@code NativeBridge.sendPlayPacket} 通道，但
     * {@code target=0} = <b>广播给所有 PLAY 连接</b>（Tab 列表里的游戏模式图标
     * 对所有观察者可见，vanilla {@code PlayerList.broadcastAll} 同语义）。
     *
     * @return 实际写出连接数（0 = 无 PLAY 连接；-1 = 未接线）
     */
    private int sendToAll(final int packetId, final byte[] payload) {
        return com.mcchajian.rt.chat.MessageBridge.sendTo(0, packetId, payload);
    }

    // ==================================================================
    //  fix-xp-blockcast A1：Experience(0x65) 运行中同步
    //
    //  根因（客户端可见）：{@code setLevel}/{@code setExp} 过去只写 Java 字段，
    //  **不发包** → 插件改等级/经验后客户端 XP 栏/等级停在旧值（重连才刷新）。
    //
    //  修法：状态变更点**立即**下发一次 0x65（低频，不在 tick 热路径；不新增
    //  tick 线程工作）。Paper 语义是"变更后下一次 tick 下发"，这里改为变更即下发，
    //  客户端最终状态一致；帧布局逐字节对齐 vanilla 774 codec：
    //    f32(progress) + VarInt(level) + VarInt(totalExperience)
    //  帧布局出处：native/src/net/play_state.h {@code kPlayClientboundSetExperience}
    //  与 acceptor.cpp 首屏 {@code append_play_set_experience}（同一编码器）。
    //
    //  语义对齐（重要，字节证据口径）：Paper {@code CraftPlayer#setLevel} **只写**
    //  {@code experienceLevel}，不动 {@code totalExperience}/{@code experienceProgress}
    //  —— 所以 {@code setLevel(5)} 后 {@code setExp(0.5)} 的 0x65 = {@code 65 3f000000 05 00}
    //  （total 仍是 0）。旧实现在 {@code setLevel} 里按等级重算 totalExperience，
    //  会让 total 字段偏离 Paper（0x28 vs 0x00），已按 Paper 语义改正。
    // ==================================================================

    /** 0x65 {@code set_experience} payload：f32(progress) + VarInt(level) + VarInt(total)。 */
    private static byte[] experiencePayload(final float progress, final int level,
                                            final int total) {
        final int levelSize = com.mcchajian.rt.chat.MessageWire.varIntSize(level);
        final int totalSize = com.mcchajian.rt.chat.MessageWire.varIntSize(total);
        final byte[] out = new byte[4 + levelSize + totalSize];
        int pos = writeFloatBE(out, 0, progress);
        pos = com.mcchajian.rt.chat.MessageWire.writeVarInt(out, pos, level);
        com.mcchajian.rt.chat.MessageWire.writeVarInt(out, pos, total);
        return out;
    }

    /**
     * 把当前经验状态（progress/level/total）下发给本玩家自己的连接（0x65）。
     *
     * <p>无连接（合成玩家 / 该连接尚未进入 PLAY）时 native 写出 0 条连接 → 返回 0，
     * 不产生任何网络字节，也不打印日志（与 {@link #sendToSelf} 既有"不伪造送达"语义一致）。
     *
     * @param reason 触发点（仅日志用，字面常量，无分配）
     * @return 实际写出连接数（0 = 无连接；{@code -1} = 未接线）
     */
    private int syncExperience(final String reason) {
        final byte[] payload = experiencePayload(this.exp, this.level, this.totalExperience);
        final long start = System.nanoTime();
        final int written = sendToSelf(PACKET_SET_EXPERIENCE, payload);
        final long cost = System.nanoTime() - start;
        if (written > 0 && XP_SYNC_LOG_BUDGET.incrementAndGet() <= 64L) {
            System.err.println("[player] experience sync entity_id=" + this.networkEntityId
                    + " reason=" + reason
                    + " progress=" + this.exp
                    + " level=" + this.level
                    + " total=" + this.totalExperience
                    + " packet65=[" + java.util.HexFormat.of().formatHex(payload) + "]"
                    + " written=" + written + " ns=" + cost);
        }
        return written;
    }

    /**
     * {@link org.bukkit.GameMode} → 774 线缆 ordinal（0=survival 1=creative
     * 2=adventure 3=spectator，与 Join Game 的 gamemode 字段同口径）。
     */
    private static int gamemodeOrdinal(final org.bukkit.GameMode mode) {
        if (mode == null) {
            return 0;
        }
        switch (mode) {
            case CREATIVE:
                return 1;
            case ADVENTURE:
                return 2;
            case SPECTATOR:
                return 3;
            case SURVIVAL:
            default:
                return 0;
        }
    }

    /**
     * 游戏模式 → vanilla {@code Abilities} flags。
     *
     * <p>与 native {@code acceptor.cpp play_abilities_for_gamemode()} <b>逐位一致</b>
     * （同一份反汇编结论）：creative = invulnerable|can_fly|instabuild（{@code 0x0D}），
     * spectator = invulnerable|flying|can_fly（{@code 0x07}），其余 {@code 0}。
     */
    private static int abilitiesFlagsFor(final org.bukkit.GameMode mode) {
        if (mode == null) {
            return 0;
        }
        switch (mode) {
            case CREATIVE:
                return ABILITY_INVULNERABLE | ABILITY_CAN_FLY | ABILITY_INSTABUILD;
            case SPECTATOR:
                return ABILITY_INVULNERABLE | ABILITY_FLYING | ABILITY_CAN_FLY;
            case SURVIVAL:
            case ADVENTURE:
            default:
                return 0;
        }
    }

    /**
     * 0x44 {@code player_info_update} 的 {@code UPDATE_GAME_MODE} payload（单条目）。
     *
     * <pre>
     *   VarInt(actions bitset) = 1 &lt;&lt; UPDATE_GAME_MODE(=2) = 0x04
     *   VarInt(count)          = 1
     *   UUID                   = 16 字节大端（{@code FriendlyByteBuf.writeUUID} 同序）
     *   VarInt(gamemode)       = 0..3
     * </pre>
     *
     * <p>UUID 必须是该玩家在 native {@code ADD_PLAYER} 条目里登记的同一个
     * （真实连接 = {@link #getUniqueId()}，离线模式玩家 = 登录名离线 UUID）。
     */
    private static byte[] playerInfoUpdateGameMode(final java.util.UUID id, final int gamemode) {
        final byte[] out = new byte[1 + 1 + 16 + 1];
        out[0] = (byte) (1 << ACTION_UPDATE_GAME_MODE);  // bitset VarInt（0x04，单字节）
        out[1] = 1;                                       // VarInt count = 1
        final long most = id.getMostSignificantBits();
        final long least = id.getLeastSignificantBits();
        for (int i = 0; i < 8; i++) {
            out[2 + i] = (byte) (most >>> ((7 - i) * 8));
            out[2 + 8 + i] = (byte) (least >>> ((7 - i) * 8));
        }
        out[18] = (byte) (gamemode & 0xFF);               // VarInt(0..3) = 单字节
        return out;
    }

    /** 0x3E {@code player_abilities} payload：i8 flags + f32 flyingSpeed + f32 walkingSpeed。 */
    private static byte[] playerAbilities(final int flags) {
        final byte[] out = new byte[9];
        out[0] = (byte) (flags & 0xFF);
        writeFloatBE(out, 1, DEFAULT_FLYING_SPEED);
        writeFloatBE(out, 5, DEFAULT_WALKING_SPEED);
        return out;
    }

    /**
     * 0x46 {@code synchronize_player_position} payload（<b>774 新格式</b>）。
     *
     * <pre>
     *   VarInt(teleportId)
     *   Vec3 position      f64 x, y, z
     *   Vec3 deltaMovement f64 dx, dy, dz   （绝对传送 = 0）
     *   f32 yaw, f32 pitch
     *   i32BE relatives    = 0（全部绝对；774 {@code Relative.SET_STREAM_CODEC}）
     * </pre>
     *
     * <p>格式出处：{@code native/src/net/join_game.cpp mc_net_encode_sync_position}
     * （反汇编 774 {@code ClientboundPlayerPositionPacket} 后的结论，fix-update-tags 已对拍）。
     */
    private static byte[] syncPlayerPosition(final int teleportId, final double x,
                                             final double y, final double z,
                                             final float yaw, final float pitch) {
        final int idSize = com.mcchajian.rt.chat.MessageWire.varIntSize(teleportId);
        final byte[] out = new byte[idSize + 24 + 24 + 8 + 4];
        int pos = com.mcchajian.rt.chat.MessageWire.writeVarInt(out, 0, teleportId);
        pos = writeDoubleBE(out, pos, x);
        pos = writeDoubleBE(out, pos, y);
        pos = writeDoubleBE(out, pos, z);
        pos = writeDoubleBE(out, pos, 0.0);   // deltaMovement dx
        pos = writeDoubleBE(out, pos, 0.0);   // dy
        pos = writeDoubleBE(out, pos, 0.0);   // dz
        pos = writeFloatBE(out, pos, yaw);
        pos = writeFloatBE(out, pos, pitch);
        out[pos] = 0;                          // relatives i32BE = 0（全部绝对）
        out[pos + 1] = 0;
        out[pos + 2] = 0;
        out[pos + 3] = 0;
        return out;
    }

    /** 写大端 f64（{@code FriendlyByteBuf.writeDouble} 同序），返回下一偏移。 */
    private static int writeDoubleBE(final byte[] out, final int offset, final double value) {
        final long bits = Double.doubleToRawLongBits(value);
        for (int i = 0; i < 8; i++) {
            out[offset + i] = (byte) (bits >>> ((7 - i) * 8));
        }
        return offset + 8;
    }

    /** 写大端 f32（{@code FriendlyByteBuf.writeFloat} 同序），返回下一偏移。 */
    private static int writeFloatBE(final byte[] out, final int offset, final float value) {
        final int bits = Float.floatToRawIntBits(value);
        for (int i = 0; i < 4; i++) {
            out[offset + i] = (byte) (bits >>> ((3 - i) * 8));
        }
        return offset + 4;
    }

    /** 字节数组 → 小写十六进制（证据日志用；只在下发成功/真实连接时调用）。 */
    private static String hex(final byte[] bytes) {
        final StringBuilder text = new StringBuilder(bytes.length * 3);
        for (final byte b : bytes) {
            if (text.length() > 0) {
                text.append(' ');
            }
            final int v = b & 0xFF;
            if (v < 0x10) {
                text.append('0');
            }
            text.append(Integer.toHexString(v));
        }
        return text.toString();
    }

    /**
     * 真实连接玩家（{@code networkEntityId > 0}）的「服务端状态变更 → 客户端同步包」汇总。
     *
     * <p>合成回退玩家（{@code entityId=0}）<b>不发包、不打印</b>：默认 40 tick 输出
     * （43 行）逐字不变；无连接时发包本身也只会写出 0 字节。
     */
    private void sendGameModeSync() {
        final int ordinal = gamemodeOrdinal(this.gameMode);
        final int flags = abilitiesFlagsFor(this.gameMode);
        final long t_encode = System.nanoTime();
        final byte[] info = playerInfoUpdateGameMode(getUniqueId(), ordinal);
        final byte[] abilities = playerAbilities(flags);
        final long encode_ns = System.nanoTime() - t_encode;
        final long t_send = System.nanoTime();
        final int sentInfo = sendToAll(PACKET_PLAYER_INFO_UPDATE, info);
        final int sentAbilities = sendToSelf(PACKET_PLAYER_ABILITIES, abilities);
        final long send_ns = System.nanoTime() - t_send;
        // 本地能力状态与真实下发的 flags 一致（不再编造"可飞"）。
        this.allowFlight = (flags & ABILITY_CAN_FLY) != 0;
        this.flying = (flags & ABILITY_FLYING) != 0;
        System.out.println("[player] gamemode sync entity_id=" + this.networkEntityId
                + " mode=" + this.gameMode + " ordinal=" + ordinal
                + " flags=0x" + Integer.toHexString(flags)
                + " packet44=[" + hex(info) + "]"
                + " packet3E=[" + hex(abilities) + "]"
                + " written=" + sentInfo + "/" + sentAbilities
                + " encode_ns=" + encode_ns
                + " send_2packets_ns=" + send_ns);
    }

    /**
     * {@code /tp} 的客户端同步：发 {@code Synchronize Player Position(0x46)}，并把
     * 服务端权威位置交给 native 采纳（{@link com.mcchajian.rt.Bootstrap#noteServerTeleport}）。
     *
     * <p><b>为什么 native 也要采纳</b>：连接局部权威位置（{@code PlayRuntime::position}）
     * 与 {@code PlaySlot::position} 是 C++ 侧的唯一真值 —— 只发 0x46 会让客户端先走、
     * 服务端仍停在旧位置（后续区块中心/其它玩家看到的坐标都会错）。native 在下一次
     * 移动包里采纳本位置后按既有增量逻辑发 {@code Set Center Chunk(0x5C)} + 区块差集，
     * 并继续广播 {@code Teleport Entity(0x7B)}（{@code /tp} 的区块加载由此闭环）。
     */
    private void sendServerTeleport(final double x, final double y, final double z) {
        final float yaw = getYaw();
        final float pitch = getPitch();
        final int teleportId = NEXT_TELEPORT_ID.updateAndGet(
                value -> (value >= 0x7FFFFF00) ? 1 : value + 1);
        final long t_encode = System.nanoTime();
        final byte[] payload = syncPlayerPosition(teleportId, x, y, z, yaw, pitch);
        final long encode_ns = System.nanoTime() - t_encode;
        final long t_send = System.nanoTime();
        final int written = sendToSelf(PACKET_SYNC_POSITION, payload);
        final long send_ns = System.nanoTime() - t_send;
        // native 侧采纳（PlaySlot.position + 区块中心增量）；只对真实连接登记。
        com.mcchajian.rt.Bootstrap.noteServerTeleport(this.networkEntityId,
                x, y, z, yaw, pitch);
        System.out.println("[player] server teleport entity_id=" + this.networkEntityId
                + " pos=(" + x + "," + y + "," + z + ") yaw=" + yaw + " pitch=" + pitch
                + " teleport_id=" + teleportId
                + " packet46=[" + hex(payload) + "]"
                + " written=" + written
                + " encode_ns=" + encode_ns
                + " send_ns=" + send_ns);
    }

    /**
     * vanilla 升级所需经验公式（0–15 级 {@code 2L+7}、16–30 级 {@code 5L-38}、
     * 31+ 级 {@code 9L-158}）。
     *
     * <p>真实计算，不是查表假值：{@link #getExperiencePointsNeededForNextLevel()}、
     * {@link #getExpToLevel()}、{@link #calculateTotalExperiencePoints()} 共用。
     */
    private static int expToNextLevel(final int level) {
        if (level >= 31) {
            return 9 * level - 158;
        }
        if (level >= 16) {
            return 5 * level - 38;
        }
        return 2 * level + 7;
    }

    @Override
    public java.util.Locale locale() {
        return this.locale;
    }

    @Override
    public net.kyori.adventure.identity.Identity identity() {
        // 真实实现：Adventure Identity 由真实 UUID 派生。
        return net.kyori.adventure.identity.Identity.identity(getUniqueId());
    }

    @Override
    public java.net.InetSocketAddress getAddress() {
        throw new UnsupportedOperationException("not implemented: getAddress（缺网络连接层：本实现玩家为合成句柄，无真实 socket 地址）");
    }

    /**
     * 真实跨服转移：向本玩家连接发送 774 {@code ClientboundTransfer(0x7F)}（hostname Utf +
     * port VarInt），随后发送 Disconnect(0x20)（"Transferred to host:port"）——与原版 Paper
     * {@code PlayerGameConnection.transfer} 的 "Transfer + disconnect" 顺序一致。
     *
     * <p>服务端不做本地迁移：玩家数据在本连接离开时按正常退服流程写回；客户端收到 Transfer
     * 后自行连接目标地址。合成玩家（无网络连接）抛 {@link IllegalStateException}，不伪造送达。
     */
    @Override
    public void transfer(java.lang.String p0, int p1) {
        if (p0 == null || p0.isEmpty() || p0.length() > 255) {
            throw new IllegalArgumentException("Invalid transfer host: " + p0
                    + " (expected 1..255 characters)");
        }
        for (int i = 0; i < p0.length(); i++) {
            final char c = p0.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                throw new IllegalArgumentException("Invalid transfer host: " + p0
                        + " (must not contain spaces or control characters)");
            }
        }
        if (p1 < 1 || p1 > 65535) {
            throw new IllegalArgumentException("Invalid transfer port: " + p1
                    + " (expected 1..65535)");
        }
        if (this.networkEntityId <= 0) {
            throw new IllegalStateException("Player is not connected (no network entity id;"
                    + " cannot send Transfer)");
        }
        final byte[] hostBytes = p0.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        final java.io.ByteArrayOutputStream out =
                new java.io.ByteArrayOutputStream(hostBytes.length + 8);
        writeVarInt(out, hostBytes.length);
        out.write(hostBytes, 0, hostBytes.length);
        writeVarInt(out, p1);
        final int sent;
        try {
            sent = sendToSelf(PACKET_TRANSFER, out.toByteArray());
        } catch (final UnsatisfiedLinkError unbound) {
            throw new IllegalStateException("Transfer packet channel is not available"
                    + " (NativeBridge.sendPlayPacket unbound)");
        }
        if (sent <= 0) {
            throw new IllegalStateException("Player is not connected (Transfer packet was not"
                    + " written to any PLAY connection)");
        }
        this.transferred = true;
        // 与原版一致：Transfer 之后断开当前连接（客户端按 Transfer 信息重连目标服务器）。
        this.kickPlayer("Transferred to " + p0 + ":" + p1);
    }

    /** Minecraft VarInt 编码（Unsigned LEB128，最多 5 字节）。 */
    private static void writeVarInt(final java.io.ByteArrayOutputStream out, int value) {
        while ((value & ~0x7F) != 0) {
            out.write((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out.write(value & 0x7F);
    }

    @Override
    public void displayName(net.kyori.adventure.text.Component p0) {
        this.displayName = (p0 == null)
                ? null
                : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(p0);
    }

    @Override
    public net.kyori.adventure.text.Component displayName() {
        // 真实实现：显示名的 Adventure 视图。
        return net.kyori.adventure.text.Component.text(getDisplayName());
    }

    @Override
    public java.lang.String getDisplayName() {
        // 真实实现：自定义显示名，未设置时回落到 getName()（Bukkit 语义）。
        return this.displayName != null ? this.displayName : getName();
    }

    @Override
    public java.lang.String getLocale() {
        // 真实实现：Java 侧 locale 字段（合成玩家无客户端上报，构造时取 API 默认 en_US）。
        return this.locale.toLanguageTag().toLowerCase(java.util.Locale.ROOT).replace('-', '_');
    }

    @Override
    public int getLevel() {
        return this.level;
    }

    @Override
    public void setLevel(int p0) {
        // A1：与 Paper CraftPlayer#setLevel 逐字一致 —— 只写 experienceLevel，
        // 不动 exp 进度 / totalExperience（0x65 的 total 字段因此与 Paper 同值 0）。
        // 旧实现在这里重算 totalExperience（= calculateTotalExperiencePoints），
        // 会让 0x65 的 total 偏离 Paper（实测 Paper 为 0x00），已按 Paper 语义改正。
        this.level = Math.max(0, p0);
        syncExperience("setLevel");
    }

    @Override
    public int getExperiencePointsNeededForNextLevel() {
        return expToNextLevel(this.level);
    }

    @Override
    public void removeCustomChatCompletions(java.util.Collection p0) {
        // no-op
    }

    @Override
    public void addAdditionalChatCompletions(java.util.Collection p0) {
        // no-op
    }

    @Override
    public void removeAdditionalChatCompletions(java.util.Collection p0) {
        // no-op
    }

    @Override
    public void setWardenTimeSinceLastWarning(int p0) {
        this.wardenTimeSinceLastWarning = Math.max(0, p0);
    }

    @Override
    public void sendPotionEffectChangeRemove(org.bukkit.entity.LivingEntity p0, org.bukkit.potion.PotionEffectType p1) {
        throw new UnsupportedOperationException("not implemented: sendPotionEffectChangeRemove（缺网络发包/药水子系统）");
    }

    @Override
    public int getWardenTimeSinceLastWarning() {
        return this.wardenTimeSinceLastWarning;
    }

    @Override
    public void setExperienceLevelAndProgress(int p0) {
        // 真实计算：把总经验反解成 level + exp 进度（与 calculateTotalExperiencePoints 互逆）。
        int remaining = Math.max(0, p0);
        int lv = 0;
        while (remaining >= expToNextLevel(lv)) {
            remaining -= expToNextLevel(lv);
            lv++;
        }
        this.level = lv;
        this.exp = (float) remaining / (float) expToNextLevel(lv);
        this.totalExperience = Math.max(0, p0);
        // A1：giveExp / setTotalExperience 都收敛到本方法 —— 变更即下发 0x65。
        syncExperience("setExperienceLevelAndProgress");
    }

    @Override
    public int calculateTotalExperiencePoints() {
        // 真实计算：vanilla 总经验 = 各级门槛累加 + 当前级进度。
        int total = 0;
        for (int lv = 0; lv < this.level; lv++) {
            total += expToNextLevel(lv);
        }
        total += (int) (this.exp * expToNextLevel(this.level));
        return total;
    }

    @Override
    public void applySkinToPlayerHeadContents(net.kyori.adventure.text.object.PlayerHeadObjectContents.Builder p0) {
        // no-op
    }

    @Override
    public boolean breakBlock(org.bukkit.block.Block p0) {
        throw new UnsupportedOperationException("not implemented: breakBlock（缺方块破坏链路：破坏→掉落→进背包子系统不存在）");
    }

    @Override
    public void sendMap(org.bukkit.map.MapView p0) {
        throw new UnsupportedOperationException("not implemented: sendMap（缺地图子系统/网络发包通道：无 MapView 与连接客户端）");
    }

    @Override
    public void playNote(org.bukkit.Location p0, org.bukkit.Instrument p1, org.bukkit.Note p2) {
        throw new UnsupportedOperationException("not implemented: playNote（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void playNote(org.bukkit.Location p0, byte p1, byte p2) {
        throw new UnsupportedOperationException("not implemented: playNote（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void showTitle(net.md_5.bungee.api.chat.BaseComponent[] p0, net.md_5.bungee.api.chat.BaseComponent[] p1, int p2, int p3, int p4) {
        // P1-05：Bungee 数组 → legacy 文本 → 真实标题包（0x71 + 0x70 + 0x6E）。
        sendTitle(p0 == null ? null : net.md_5.bungee.api.chat.TextComponent.toLegacyText(p0),
                p1 == null ? null : net.md_5.bungee.api.chat.TextComponent.toLegacyText(p1),
                p2, p3, p4);
    }

    @Override
    public void showTitle(net.md_5.bungee.api.chat.BaseComponent p0) {
        showTitle(p0, null, -1, -1, -1);
    }

    @Override
    public void showTitle(net.md_5.bungee.api.chat.BaseComponent p0, net.md_5.bungee.api.chat.BaseComponent p1, int p2, int p3, int p4) {
        sendTitle(p0 == null ? null : p0.toLegacyText(),
                p1 == null ? null : p1.toLegacyText(), p2, p3, p4);
    }

    @Override
    public void showTitle(net.md_5.bungee.api.chat.BaseComponent[] p0) {
        showTitle(p0, null, -1, -1, -1);
    }

    @Override
    public void saveData() {
        // no-op
    }

    @Override
    public void playEffect(org.bukkit.Location p0, org.bukkit.Effect p1, java.lang.Object p2) {
        throw new UnsupportedOperationException("not implemented: playEffect（缺特效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void playEffect(org.bukkit.Location p0, org.bukkit.Effect p1, int p2) {
        throw new UnsupportedOperationException("not implemented: playEffect（缺特效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void stopSound(org.bukkit.SoundCategory p0) {
        throw new UnsupportedOperationException("not implemented: stopSound（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void stopSound(java.lang.String p0, org.bukkit.SoundCategory p1) {
        throw new UnsupportedOperationException("not implemented: stopSound（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void stopSound(java.lang.String p0) {
        throw new UnsupportedOperationException("not implemented: stopSound（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void stopSound(org.bukkit.Sound p0) {
        throw new UnsupportedOperationException("not implemented: stopSound（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void stopSound(org.bukkit.Sound p0, org.bukkit.SoundCategory p1) {
        throw new UnsupportedOperationException("not implemented: stopSound（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void loadData() {
        // no-op
    }

    @Override
    public void giveExp(int p0, boolean p1) {
        // 真实实现：累加总经验后按 vanilla 公式重算 level/exp；无客户端故无可播放提示。
        if (p0 == 0) {
            return;
        }
        final long target = (long) this.totalExperience + (long) p0;
        setExperienceLevelAndProgress((int) Math.max(0L, Math.min(Integer.MAX_VALUE, target)));
    }

    @Override
    public void giveExp(int p0) {
        // 真实实现：转调 giveExp(int, boolean)；不发客户端提示（本运行时无连接客户端）。
        giveExp(p0, false);
    }

    @Override
    public float getExp() {
        return this.exp;
    }

    @Override
    public void sendLinks(org.bukkit.ServerLinks p0) {
        throw new UnsupportedOperationException("not implemented: sendLinks（缺网络发包通道：无连接客户端）");
    }

    @Override
    public void hideTitle() {
        // Bukkit 旧 API 别名：隐藏标题/副标题（保留自定义时长）。
        clearTitle();
    }

    @Override
    public void setExp(float p0) {
        this.exp = Math.max(0.0f, Math.min(1.0f, p0));
        // A1：Paper 在变更后下发 Set Experience(0x65)；这里变更即下发。
        syncExperience("setExp");
    }

    @Override
    public void hidePlayer(org.bukkit.plugin.Plugin p0, org.bukkit.entity.Player p1) {
        if (p1 != null) {
            this.hiddenPlayers.add(p1.getUniqueId());
        }
    }

    @Override
    public void hidePlayer(org.bukkit.entity.Player p0) {
        if (p0 != null) {
            this.hiddenPlayers.add(p0.getUniqueId());
        }
    }

    @Override
    public void playSound(org.bukkit.Location p0, org.bukkit.Sound p1, org.bukkit.SoundCategory p2, float p3, float p4, long p5) {
        throw new UnsupportedOperationException("not implemented: playSound（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void playSound(org.bukkit.Location p0, java.lang.String p1, org.bukkit.SoundCategory p2, float p3, float p4, long p5) {
        throw new UnsupportedOperationException("not implemented: playSound（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void playSound(org.bukkit.entity.Entity p0, org.bukkit.Sound p1, float p2, float p3) {
        throw new UnsupportedOperationException("not implemented: playSound（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void playSound(org.bukkit.entity.Entity p0, java.lang.String p1, float p2, float p3) {
        throw new UnsupportedOperationException("not implemented: playSound（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void playSound(org.bukkit.Location p0, java.lang.String p1, float p2, float p3) {
        throw new UnsupportedOperationException("not implemented: playSound（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void playSound(org.bukkit.Location p0, org.bukkit.Sound p1, float p2, float p3) {
        throw new UnsupportedOperationException("not implemented: playSound（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void playSound(org.bukkit.Location p0, org.bukkit.Sound p1, org.bukkit.SoundCategory p2, float p3, float p4) {
        throw new UnsupportedOperationException("not implemented: playSound（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void playSound(org.bukkit.Location p0, java.lang.String p1, org.bukkit.SoundCategory p2, float p3, float p4) {
        throw new UnsupportedOperationException("not implemented: playSound（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void playSound(org.bukkit.entity.Entity p0, java.lang.String p1, org.bukkit.SoundCategory p2, float p3, float p4, long p5) {
        throw new UnsupportedOperationException("not implemented: playSound（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void playSound(org.bukkit.entity.Entity p0, org.bukkit.Sound p1, org.bukkit.SoundCategory p2, float p3, float p4, long p5) {
        throw new UnsupportedOperationException("not implemented: playSound（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void playSound(org.bukkit.entity.Entity p0, java.lang.String p1, org.bukkit.SoundCategory p2, float p3, float p4) {
        throw new UnsupportedOperationException("not implemented: playSound（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void playSound(org.bukkit.entity.Entity p0, org.bukkit.Sound p1, org.bukkit.SoundCategory p2, float p3, float p4) {
        throw new UnsupportedOperationException("not implemented: playSound（缺音效播放/网络发包通道：无连接客户端）");
    }

    // ==================================================================
    // P1-05：消息 / 标题 / 动作栏 / Tab 头尾（真实 clientbound 包）
    //
    // 链路：Bukkit/Adventure API → MessageBridge（投递 + 诊断）
    //       → MessageWire（Component → 774 网络 NBT payload）
    //       → NativeBridge.sendPlayPacket（1 次 JNI）→ C++ 加帧写 socket。
    // 包 ID 与 payload 布局均有 paper-1.21.11.jar 真实 codec 实测记录
    // （build/tmp/msg-system/msg774.txt）。
    //
    // 语义要点（与 Paper/CraftBukkit 对齐，逐条注释）：
    //   · sendMessage(String) / sendTitle(String,*) / sendActionBar(String) 里的 '§'
    //     是 legacy 格式码 → 先 LegacyComponentSerializer 转 Component 再编码；
    //   · sendPlainMessage(String) 按字面发送（不解析 '§'）；
    //   · sendRichMessage(String) 走 MiniMessage；
    //   · Component 版本保留颜色/加粗/斜体/extra/换行/translate（见 MessageWire）。
    //   · 标题时长只在三个值都 >= 0 时下发 0x71（否则保持客户端默认时长）。
    // ==================================================================

    @Override
    public void sendMessage(java.lang.String p0) {
        if (p0 == null) {
            return;
        }
        if (com.mcchajian.rt.chat.MessageBridge.hasLegacyFormatting(p0)) {
            sendToSelf(PACKET_SYSTEM_CHAT,
                    com.mcchajian.rt.chat.MessageWire.systemChat(
                            com.mcchajian.rt.chat.MessageBridge.legacyComponent(p0), false));
        } else {
            // 快路径：裸 TAG_String，无 Component 对象/样式遍历。
            sendToSelf(PACKET_SYSTEM_CHAT, com.mcchajian.rt.chat.MessageWire.systemChatPlain(p0, false));
        }
    }

    @Override
    public void sendMessage(java.lang.String[] p0) {
        if (p0 == null) {
            return;
        }
        for (final String line : p0) {
            sendMessage(line);
        }
    }

    @Override
    public void sendMessage(java.util.UUID p0, java.lang.String p1) {
        // 本运行时不发签名聊天（System Chat 无签名语义）；sender UUID 无线上表示。
        sendMessage(p1);
    }

    @Override
    public void sendMessage(java.util.UUID p0, java.lang.String[] p1) {
        sendMessage(p1);
    }

    @Override
    public void sendMessage(net.kyori.adventure.text.Component p0) {
        if (p0 == null) {
            return;
        }
        sendToSelf(PACKET_SYSTEM_CHAT, com.mcchajian.rt.chat.MessageWire.systemChat(p0, false));
    }

    @Override
    public void sendMessage(net.kyori.adventure.text.Component p0,
                            net.kyori.adventure.audience.MessageType p1) {
        // MessageType（SYSTEM/CHAT）只影响客户端聊天栏的排版来源；System Chat 包本身
        // 就表达 SYSTEM，故两种类型同等处理。
        sendMessage(p0);
    }

    @Override
    public void sendMessage(net.kyori.adventure.text.Component p0,
                            net.kyori.adventure.chat.ChatType.Bound p1) {
        // 无 ChatType 装饰（disguised_chat 0x21 未实现）；组件内容按 System Chat 送达。
        sendMessage(p0);
    }

    @Override
    public void sendMessage(net.kyori.adventure.text.ComponentLike p0) {
        sendMessage((p0 == null) ? null : p0.asComponent());
    }

    @Override
    public void sendMessage(net.kyori.adventure.text.ComponentLike p0,
                            net.kyori.adventure.audience.MessageType p1) {
        sendMessage((p0 == null) ? null : p0.asComponent());
    }

    @Override
    public void sendMessage(net.kyori.adventure.text.ComponentLike p0,
                            net.kyori.adventure.chat.ChatType.Bound p1) {
        sendMessage((p0 == null) ? null : p0.asComponent());
    }

    @Override
    public void sendMessage(net.kyori.adventure.identity.Identified p0,
                            net.kyori.adventure.text.Component p1) {
        sendMessage(p1);
    }

    @Override
    public void sendMessage(net.kyori.adventure.identity.Identified p0,
                            net.kyori.adventure.text.Component p1,
                            net.kyori.adventure.audience.MessageType p2) {
        sendMessage(p1);
    }

    @Override
    public void sendMessage(net.kyori.adventure.identity.Identified p0,
                            net.kyori.adventure.text.ComponentLike p1) {
        sendMessage((p1 == null) ? null : p1.asComponent());
    }

    @Override
    public void sendMessage(net.kyori.adventure.identity.Identified p0,
                            net.kyori.adventure.text.ComponentLike p1,
                            net.kyori.adventure.audience.MessageType p2) {
        sendMessage((p1 == null) ? null : p1.asComponent());
    }

    @Override
    public void sendMessage(net.kyori.adventure.identity.Identity p0,
                            net.kyori.adventure.text.Component p1) {
        sendMessage(p1);
    }

    @Override
    public void sendMessage(net.kyori.adventure.identity.Identity p0,
                            net.kyori.adventure.text.Component p1,
                            net.kyori.adventure.audience.MessageType p2) {
        sendMessage(p1);
    }

    @Override
    public void sendMessage(net.kyori.adventure.identity.Identity p0,
                            net.kyori.adventure.text.ComponentLike p1) {
        sendMessage((p1 == null) ? null : p1.asComponent());
    }

    @Override
    public void sendMessage(net.kyori.adventure.identity.Identity p0,
                            net.kyori.adventure.text.ComponentLike p1,
                            net.kyori.adventure.audience.MessageType p2) {
        sendMessage((p1 == null) ? null : p1.asComponent());
    }

    @Override
    public void sendMessage(net.kyori.adventure.chat.SignedMessage p0,
                            net.kyori.adventure.chat.ChatType.Bound p1) {
        // 本运行时不校验/不转发签名聊天（无会话密钥链路）；发送其组件内容。
        if (p0 == null) {
            return;
        }
        final net.kyori.adventure.text.Component content = p0.unsignedContent();
        sendMessage(content != null ? content
                : net.kyori.adventure.text.Component.text(p0.message()));
    }

    @Override
    public void sendMessage(net.md_5.bungee.api.chat.BaseComponent p0) {
        if (p0 == null) {
            return;
        }
        sendMessage(p0.toLegacyText());
    }

    @Override
    public void sendMessage(net.md_5.bungee.api.chat.BaseComponent[] p0) {
        if (p0 == null || p0.length == 0) {
            return;
        }
        final StringBuilder sb = new StringBuilder();
        for (final net.md_5.bungee.api.chat.BaseComponent component : p0) {
            if (component != null) {
                sb.append(component.toLegacyText());
            }
        }
        sendMessage(sb.toString());
    }

    @Override
    public void sendMessage(net.md_5.bungee.api.ChatMessageType p0,
                            net.md_5.bungee.api.chat.BaseComponent[] p1) {
        if (p1 == null || p1.length == 0) {
            return;
        }
        final String legacy = net.md_5.bungee.api.chat.TextComponent.toLegacyText(p1);
        if (p0 == net.md_5.bungee.api.ChatMessageType.ACTION_BAR) {
            sendActionBar(legacy);
        } else {
            sendMessage(legacy);
        }
    }

    @Override
    public void sendPlainMessage(java.lang.String p0) {
        if (p0 == null) {
            return;
        }
        // 按字面发送：不解析 '§'（与 Paper sendPlainMessage 语义一致）。
        sendToSelf(PACKET_SYSTEM_CHAT, com.mcchajian.rt.chat.MessageWire.systemChatPlain(p0, false));
    }

    @Override
    public void sendRichMessage(java.lang.String p0) {
        if (p0 == null) {
            return;
        }
        sendToSelf(PACKET_SYSTEM_CHAT,
                com.mcchajian.rt.chat.MessageWire.systemChat(
                        com.mcchajian.rt.chat.MessageBridge.miniMessage(p0), false));
    }

    @Override
    public void sendRichMessage(java.lang.String p0,
                                net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[] p1) {
        if (p0 == null) {
            return;
        }
        sendToSelf(PACKET_SYSTEM_CHAT,
                com.mcchajian.rt.chat.MessageWire.systemChat(
                        com.mcchajian.rt.chat.MessageBridge.miniMessage(p0,
                                p1 == null
                                        ? new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[0]
                                        : p1), false));
    }

    @Override
    public void sendRawMessage(java.lang.String p0) {
        // Bukkit deprecated 别名：与 sendMessage(String) 同义（真实投递，不再 UOE）。
        sendMessage(p0);
    }

    @Override
    public void sendRawMessage(java.util.UUID p0, java.lang.String p1) {
        sendMessage(p1);
    }

    // ---------------------------------------------------------------- 标题

    @Override
    public void sendTitle(java.lang.String p0, java.lang.String p1) {
        sendTitle(p0, p1, -1, -1, -1);
    }

    @Override
    public void sendTitle(com.destroystokyo.paper.Title p0) {
        if (p0 == null) {
            return;
        }
        sendTitle(p0.getTitle() == null
                        ? null : net.md_5.bungee.api.chat.TextComponent.toLegacyText(p0.getTitle()),
                p0.getSubtitle() == null
                        ? null : net.md_5.bungee.api.chat.TextComponent.toLegacyText(p0.getSubtitle()),
                p0.getFadeIn(), p0.getStay(), p0.getFadeOut());
    }

    @Override
    public void sendTitle(java.lang.String p0, java.lang.String p1, int p2, int p3, int p4) {
        // 时长：三者都 >= 0 才下发 Set Titles Animation(0x71)；否则保持客户端默认时长
        // （Bukkit 用 -1 表示"用默认"）。
        if (p2 >= 0 && p3 >= 0 && p4 >= 0) {
            sendToSelf(PACKET_SET_TITLES_ANIMATION, com.mcchajian.rt.chat.MessageWire.titlesAnimation(p2, p3, p4));
        }
        if (p0 != null) {
            sendToSelf(PACKET_SET_TITLE_TEXT,
                    com.mcchajian.rt.chat.MessageWire.componentNbt(
                            com.mcchajian.rt.chat.MessageBridge.legacyComponent(p0)));
        }
        if (p1 != null) {
            sendToSelf(PACKET_SET_SUBTITLE_TEXT,
                    com.mcchajian.rt.chat.MessageWire.componentNbt(
                            com.mcchajian.rt.chat.MessageBridge.legacyComponent(p1)));
        }
    }

    @Override
    public <T> void sendTitlePart(net.kyori.adventure.title.TitlePart<T> p0, T p1) {
        if (p0 == null) {
            throw new IllegalArgumentException("sendTitlePart: part 不能为 null");
        }
        if (p0 == net.kyori.adventure.title.TitlePart.TITLE) {
            sendToSelf(PACKET_SET_TITLE_TEXT, com.mcchajian.rt.chat.MessageWire.componentNbt(
                    (p1 == null) ? net.kyori.adventure.text.Component.empty()
                            : ((net.kyori.adventure.text.Component) p1)));
            return;
        }
        if (p0 == net.kyori.adventure.title.TitlePart.SUBTITLE) {
            sendToSelf(PACKET_SET_SUBTITLE_TEXT, com.mcchajian.rt.chat.MessageWire.componentNbt(
                    (p1 == null) ? net.kyori.adventure.text.Component.empty()
                            : ((net.kyori.adventure.text.Component) p1)));
            return;
        }
        if (p0 == net.kyori.adventure.title.TitlePart.TIMES) {
            final net.kyori.adventure.title.Title.Times times =
                    (net.kyori.adventure.title.Title.Times) p1;
            if (times == null
                    || times.fadeIn() == null || times.stay() == null || times.fadeOut() == null) {
                return; // 缺省时长 = 保持客户端默认，不发 0x71
            }
            sendToSelf(PACKET_SET_TITLES_ANIMATION, com.mcchajian.rt.chat.MessageWire.titlesAnimation(
                    durationToTicks(times.fadeIn()), durationToTicks(times.stay()),
                    durationToTicks(times.fadeOut())));
            return;
        }
        throw new IllegalArgumentException(
                "sendTitlePart: 未知 TitlePart（只支持 TITLE/SUBTITLE/TIMES）");
    }

    @Override
    public void showTitle(net.kyori.adventure.title.Title p0) {
        if (p0 == null) {
            return;
        }
        // 与 Adventure Audience#showTitle 的默认序列一致：TIMES → SUBTITLE → TITLE
        // （McEntity 把 showTitle(Title) 覆盖成空实现，故这里必须显式接通）。
        if (p0.times() != null) {
            sendTitlePart(net.kyori.adventure.title.TitlePart.TIMES, p0.times());
        }
        sendTitlePart(net.kyori.adventure.title.TitlePart.SUBTITLE, p0.subtitle());
        sendTitlePart(net.kyori.adventure.title.TitlePart.TITLE, p0.title());
    }

    @Override
    public void resetTitle() {
        // vanilla ServerPlayer#resetTitle → Clear Titles(0x0E) resetTimes=true。
        sendToSelf(PACKET_CLEAR_TITLES, com.mcchajian.rt.chat.MessageWire.clearTitles(true));
    }

    @Override
    public void clearTitle() {
        // Adventure Audience#clearTitle → 清标题/副标题，保留自定义时长。
        sendToSelf(PACKET_CLEAR_TITLES, com.mcchajian.rt.chat.MessageWire.clearTitles(false));
    }

    /** Adventure {@link java.time.Duration}（毫秒）→ tick（1 tick = 50 ms，向下取整）。 */
    private static int durationToTicks(final java.time.Duration duration) {
        final long millis = duration.toMillis();
        if (millis <= 0L) {
            return 0;
        }
        final long ticks = millis / 50L;
        return (ticks > Integer.MAX_VALUE) ? Integer.MAX_VALUE : (int) ticks;
    }

    // ---------------------------------------------------------------- 动作栏

    @Override
    public void sendActionBar(net.kyori.adventure.text.Component p0) {
        if (p0 == null) {
            return;
        }
        sendToSelf(PACKET_SET_ACTION_BAR_TEXT, com.mcchajian.rt.chat.MessageWire.componentNbt(p0));
    }

    @Override
    public void sendActionBar(net.kyori.adventure.text.ComponentLike p0) {
        sendActionBar((p0 == null) ? null : p0.asComponent());
    }

    @Override
    public void sendActionBar(java.lang.String p0) {
        if (p0 == null) {
            return;
        }
        sendToSelf(PACKET_SET_ACTION_BAR_TEXT, com.mcchajian.rt.chat.MessageWire.componentNbt(
                com.mcchajian.rt.chat.MessageBridge.legacyComponent(p0)));
    }

    @Override
    public void sendActionBar(char p0, java.lang.String p1) {
        if (p1 == null) {
            return;
        }
        // Bukkit 语义：alternateChar 作为格式码前缀（如 '&' → "&a"）。
        sendToSelf(PACKET_SET_ACTION_BAR_TEXT, com.mcchajian.rt.chat.MessageWire.componentNbt(
                com.mcchajian.rt.chat.MessageBridge.legacyComponent(p0, p1)));
    }

    @Override
    public void sendActionBar(net.md_5.bungee.api.chat.BaseComponent[] p0) {
        if (p0 == null || p0.length == 0) {
            return;
        }
        sendActionBar(net.md_5.bungee.api.chat.TextComponent.toLegacyText(p0));
    }

    // ---------------------------------------------------------------- Tab 头尾

    @Override
    public void sendPlayerListHeader(net.kyori.adventure.text.Component p0) {
        sendPlayerListHeaderAndFooter(p0, playerListFooter());
    }

    @Override
    public void sendPlayerListHeader(net.kyori.adventure.text.ComponentLike p0) {
        sendPlayerListHeader((p0 == null) ? null : p0.asComponent());
    }

    @Override
    public void sendPlayerListFooter(net.kyori.adventure.text.Component p0) {
        sendPlayerListHeaderAndFooter(playerListHeader(), p0);
    }

    @Override
    public void sendPlayerListFooter(net.kyori.adventure.text.ComponentLike p0) {
        sendPlayerListFooter((p0 == null) ? null : p0.asComponent());
    }

    @Override
    public void sendPlayerListHeaderAndFooter(net.kyori.adventure.text.Component p0,
                                              net.kyori.adventure.text.Component p1) {
        this.playerListHeaderComponent = p0;
        this.playerListFooterComponent = p1;
        sendToSelf(PACKET_TAB_LIST, com.mcchajian.rt.chat.MessageWire.tabList(p0, p1));
    }

    @Override
    public void sendPlayerListHeaderAndFooter(net.kyori.adventure.text.ComponentLike p0,
                                              net.kyori.adventure.text.ComponentLike p1) {
        sendPlayerListHeaderAndFooter(
                (p0 == null) ? null : p0.asComponent(),
                (p1 == null) ? null : p1.asComponent());
    }

    @Override
    public void showPlayer(org.bukkit.entity.Player p0) {
        if (p0 != null) {
            this.hiddenPlayers.remove(p0.getUniqueId());
        }
    }

    @Override
    public void showPlayer(org.bukkit.plugin.Plugin p0, org.bukkit.entity.Player p1) {
        if (p1 != null) {
            this.hiddenPlayers.remove(p1.getUniqueId());
        }
    }

    @Override
    public boolean canSee(org.bukkit.entity.Entity p0) {
        // 真实实现：hidePlayer/showPlayer 维护的隐藏集合（按 UUID 判定）。
        return p0 == null || !this.hiddenPlayers.contains(p0.getUniqueId());
    }

    @Override
    public boolean canSee(org.bukkit.entity.Player p0) {
        // 真实实现：hidePlayer/showPlayer 维护的隐藏集合（按 UUID 判定）。
        return p0 == null || !this.hiddenPlayers.contains(p0.getUniqueId());
    }

    @Override
    public void sendBlockDamage(org.bukkit.Location p0, float p1, org.bukkit.entity.Entity p2) {
        throw new UnsupportedOperationException("not implemented: sendBlockDamage（缺网络发包通道：无连接客户端）");
    }

    @Override
    public void sendBlockDamage(org.bukkit.Location p0, float p1, int p2) {
        throw new UnsupportedOperationException("not implemented: sendBlockDamage（缺网络发包通道：无连接客户端）");
    }

    @Override
    public void sendBlockDamage(org.bukkit.Location p0, float p1) {
        throw new UnsupportedOperationException("not implemented: sendBlockDamage（缺网络发包通道：无连接客户端）");
    }

    @Override
    public boolean hasSeenWinScreen() {
        return this.seenWinScreen;
    }

    @Override
    public void sendHurtAnimation(float p0) {
        throw new UnsupportedOperationException("not implemented: sendHurtAnimation（缺网络动画通道：无连接客户端）");
    }

    @Override
    public void updateTitle(com.destroystokyo.paper.Title p0) {
        // Paper 旧 API：更新标题 = 立即下发一次标题（含时长）。
        sendTitle(p0);
    }

    @Override
    public void updateInventory() {
        // no-op
    }

    @Override
    public void setExpCooldown(int p0) {
        this.expCooldown = Math.max(0, p0);
    }

    @Override
    public void showWinScreen() {
        throw new UnsupportedOperationException("not implemented: showWinScreen（缺客户端界面/网络通道：无连接客户端）");
    }

    @Override
    public org.bukkit.BanEntry banPlayerFull(java.lang.String p0, java.util.Date p1) {
        // L-P1-04：真实封禁（banned-players.json，立即原子落盘）
        return ((com.mcchajian.rt.playerdata.McBanList) org.bukkit.Bukkit
                .getServer().getBanList(org.bukkit.BanList.Type.NAME))
                .addBan(p0, null, p1, getName());
    }

    @Override
    public org.bukkit.BanEntry banPlayerFull(java.lang.String p0, java.lang.String p1) {
        // L-P1-04：真实封禁（banned-players.json，立即原子落盘）
        return ((com.mcchajian.rt.playerdata.McBanList) org.bukkit.Bukkit
                .getServer().getBanList(org.bukkit.BanList.Type.NAME))
                .addBan(p0, p1, (java.util.Date) null, getName());
    }

    @Override
    public org.bukkit.BanEntry banPlayerFull(java.lang.String p0) {
        // L-P1-04：真实封禁（banned-players.json，立即原子落盘）
        return ((com.mcchajian.rt.playerdata.McBanList) org.bukkit.Bukkit
                .getServer().getBanList(org.bukkit.BanList.Type.NAME))
                .addBan(p0, (String) null, (java.util.Date) null, getName());
    }

    @Override
    public org.bukkit.BanEntry banPlayerFull(java.lang.String p0, java.util.Date p1, java.lang.String p2) {
        // L-P1-04：真实封禁（banned-players.json，立即原子落盘）
        return ((com.mcchajian.rt.playerdata.McBanList) org.bukkit.Bukkit
                .getServer().getBanList(org.bukkit.BanList.Type.NAME))
                .addBan(p0, p2, p1, getName());
    }

    @Override
    public void setPlayerTime(long p0, boolean p1) {
        this.playerTime = p0;
        this.playerTimeRelative = p1;
    }

    @Override
    public void resetPlayerTime() {
        this.playerTime = 0L;
        this.playerTimeOffset = 0L;
        this.playerTimeRelative = true;
    }

    @Override
    public void setTitleTimes(int p0, int p1, int p2) {
        // Bukkit 旧 API：立即下发标题动画时长（0x71）；与 sendTitle 的时长参数同语义。
        sendToSelf(PACKET_SET_TITLES_ANIMATION, com.mcchajian.rt.chat.MessageWire.titlesAnimation(p0, p1, p2));
    }

    @Override
    public void setPlayerWeather(org.bukkit.WeatherType p0) {
        this.playerWeather = p0;
    }

    @Override
    public void resetPlayerWeather() {
        this.playerWeather = null;
    }

    @Override
    public int getExpCooldown() {
        return this.expCooldown;
    }

    @Override
    public int applyMending(int p0) {
        throw new UnsupportedOperationException("not implemented: applyMending（缺经验修补链路：需要按耐久挑选物品并扣经验，物品修复子系统未实现）");
    }

    @Override
    public void giveExpLevels(int p0) {
        // 真实实现：等级偏移后按当前进度重算总经验。
        this.level = Math.max(0, this.level + p0);
        this.totalExperience = calculateTotalExperiencePoints();
        // A1：等级变更 → 下发 0x65（与 setLevel/setExp 同一条同步通道）。
        syncExperience("giveExpLevels");
    }

    @Override
    public void sendSignChange(org.bukkit.Location p0, java.util.List p1, boolean p2) {
        throw new UnsupportedOperationException("not implemented: sendSignChange（缺网络发包通道：无连接客户端）");
    }

    @Override
    public void sendSignChange(org.bukkit.Location p0, java.util.List p1, org.bukkit.DyeColor p2, boolean p3) {
        throw new UnsupportedOperationException("not implemented: sendSignChange（缺网络发包通道：无连接客户端）");
    }

    @Override
    public void sendSignChange(org.bukkit.Location p0, java.lang.String[] p1) {
        throw new UnsupportedOperationException("not implemented: sendSignChange（缺网络发包通道：无连接客户端）");
    }

    @Override
    public void sendSignChange(org.bukkit.Location p0, java.lang.String[] p1, org.bukkit.DyeColor p2) {
        throw new UnsupportedOperationException("not implemented: sendSignChange（缺网络发包通道：无连接客户端）");
    }

    @Override
    public void sendSignChange(org.bukkit.Location p0, java.lang.String[] p1, org.bukkit.DyeColor p2, boolean p3) {
        throw new UnsupportedOperationException("not implemented: sendSignChange（缺网络发包通道：无连接客户端）");
    }

    @Override
    public void sendSignChange(org.bukkit.Location p0, java.util.List p1, org.bukkit.DyeColor p2) {
        throw new UnsupportedOperationException("not implemented: sendSignChange（缺网络发包通道：无连接客户端）");
    }

    @Override
    public void sendSignChange(org.bukkit.Location p0, java.util.List p1) {
        throw new UnsupportedOperationException("not implemented: sendSignChange（缺网络发包通道：无连接客户端）");
    }

    @Override
    public void sendBlockUpdate(org.bukkit.Location p0, org.bukkit.block.TileState p1) {
        throw new UnsupportedOperationException("not implemented: sendBlockUpdate（缺网络发包通道：无连接客户端）");
    }

    @Override
    public void setTotalExperience(int p0) {
        this.totalExperience = Math.max(0, p0);
        setExperienceLevelAndProgress(this.totalExperience);
    }

    @Override
    public boolean getAllowFlight() {
        return this.allowFlight;
    }

    @Override
    public int getTotalExperience() {
        return this.totalExperience;
    }

    @Override
    public long getPlayerTime() {
        return this.playerTime;
    }

    @Override
    public void sendBlockChanges(java.util.Collection p0) {
        throw new UnsupportedOperationException("not implemented: sendBlockChanges（缺网络发包通道：无连接客户端）");
    }

    @Override
    public void sendBlockChanges(java.util.Collection p0, boolean p1) {
        throw new UnsupportedOperationException("not implemented: sendBlockChanges（缺网络发包通道：无连接客户端）");
    }

    @Override
    public void setAllowFlight(boolean p0) {
        this.allowFlight = p0;
    }

    @Override
    public boolean unlistPlayer(org.bukkit.entity.Player p0) {
        throw new UnsupportedOperationException("not implemented: unlistPlayer（缺 per-viewer Tab 列表状态与网络会话）");
    }

    @Override
    public org.bukkit.WeatherType getPlayerWeather() {
        return this.playerWeather;
    }

    @Override
    public org.bukkit.BanEntry banPlayerIP(java.lang.String p0, java.lang.String p1) {
        // L-P1-04：真实 IP 封禁（banned-ips.json，立即原子落盘）
        return ((com.mcchajian.rt.playerdata.McBanList) org.bukkit.Bukkit
                .getServer().getBanList(org.bukkit.BanList.Type.IP))
                .addBan(p0, p1, (java.util.Date) null, getName());
    }

    @Override
    public org.bukkit.BanEntry banPlayerIP(java.lang.String p0, java.util.Date p1) {
        // L-P1-04：真实 IP 封禁（banned-ips.json，立即原子落盘）
        return ((com.mcchajian.rt.playerdata.McBanList) org.bukkit.Bukkit
                .getServer().getBanList(org.bukkit.BanList.Type.IP))
                .addBan(p0, null, p1, getName());
    }

    @Override
    public org.bukkit.BanEntry banPlayerIP(java.lang.String p0, java.util.Date p1, java.lang.String p2) {
        // L-P1-04：真实 IP 封禁（banned-ips.json，立即原子落盘）
        return ((com.mcchajian.rt.playerdata.McBanList) org.bukkit.Bukkit
                .getServer().getBanList(org.bukkit.BanList.Type.IP))
                .addBan(p0, null, p1, getName());
    }

    @Override
    public org.bukkit.BanEntry banPlayerIP(java.lang.String p0, java.util.Date p1, java.lang.String p2, boolean p3) {
        // L-P1-04：真实 IP 封禁（banned-ips.json，立即原子落盘）
        return ((com.mcchajian.rt.playerdata.McBanList) org.bukkit.Bukkit
                .getServer().getBanList(org.bukkit.BanList.Type.IP))
                .addBan(p0, null, p1, getName());
    }

    @Override
    public org.bukkit.BanEntry banPlayerIP(java.lang.String p0, java.lang.String p1, boolean p2) {
        // L-P1-04：真实 IP 封禁（banned-ips.json，立即原子落盘）
        return ((com.mcchajian.rt.playerdata.McBanList) org.bukkit.Bukkit
                .getServer().getBanList(org.bukkit.BanList.Type.IP))
                .addBan(p0, p1, (java.util.Date) null, getName());
    }

    @Override
    public org.bukkit.BanEntry banPlayerIP(java.lang.String p0, boolean p1) {
        // L-P1-04：真实 IP 封禁（banned-ips.json，立即原子落盘）
        return ((com.mcchajian.rt.playerdata.McBanList) org.bukkit.Bukkit
                .getServer().getBanList(org.bukkit.BanList.Type.IP))
                .addBan(p0, (String) null, (java.util.Date) null, getName());
    }

    @Override
    public org.bukkit.BanEntry banPlayerIP(java.lang.String p0, java.util.Date p1, boolean p2) {
        // L-P1-04：真实 IP 封禁（banned-ips.json，立即原子落盘）
        return ((com.mcchajian.rt.playerdata.McBanList) org.bukkit.Bukkit
                .getServer().getBanList(org.bukkit.BanList.Type.IP))
                .addBan(p0, null, p1, getName());
    }

    @Override
    public org.bukkit.BanEntry banPlayerIP(java.lang.String p0) {
        // L-P1-04：真实 IP 封禁（banned-ips.json，立即原子落盘）
        return ((com.mcchajian.rt.playerdata.McBanList) org.bukkit.Bukkit
                .getServer().getBanList(org.bukkit.BanList.Type.IP))
                .addBan(p0, (String) null, (java.util.Date) null, getName());
    }

    @Override
    public void setSubtitle(net.md_5.bungee.api.chat.BaseComponent[] p0) {
        // Bukkit 旧 API：立即下发副标题（0x6E）。
        if (p0 != null) {
            sendToSelf(PACKET_SET_SUBTITLE_TEXT, com.mcchajian.rt.chat.MessageWire.componentNbt(
                    com.mcchajian.rt.chat.MessageBridge.legacyComponent(
                            net.md_5.bungee.api.chat.TextComponent.toLegacyText(p0))));
        }
    }

    @Override
    public void setSubtitle(net.md_5.bungee.api.chat.BaseComponent p0) {
        if (p0 != null) {
            sendToSelf(PACKET_SET_SUBTITLE_TEXT, com.mcchajian.rt.chat.MessageWire.componentNbt(
                    com.mcchajian.rt.chat.MessageBridge.legacyComponent(p0.toLegacyText())));
        }
    }

    @Override
    public boolean isTransferred() {
        // 真实状态：/transfer 成功发出 Transfer(0x7F) 后为 true（连接随后断开）。
        return this.transferred;
    }

    @Override
    public boolean isSprinting() {
        return this.sprinting;
    }

    @Override
    public void setSprinting(boolean p0) {
        this.sprinting = p0;
    }

    @Override
    public void setCompassTarget(org.bukkit.Location p0) {
        this.compassTarget = p0 == null ? null : p0.clone();
    }

    @Override
    public java.net.InetSocketAddress getHAProxyAddress() {
        throw new UnsupportedOperationException("not implemented: getHAProxyAddress（缺网络连接层：本实现玩家为合成句柄，无 HAProxy 头）");
    }

    @Override
    public org.bukkit.Location getRespawnLocation() {
        return this.respawnLocation == null ? null : this.respawnLocation.clone();
    }

    @Override
    public void setRespawnLocation(org.bukkit.Location p0, boolean p1) {
        this.respawnLocation = p0 == null ? null : p0.clone();
    }

    @Override
    public void setRespawnLocation(org.bukkit.Location p0) {
        this.respawnLocation = p0 == null ? null : p0.clone();
    }

    @Override
    public boolean performCommand(java.lang.String p0) {
        throw new UnsupportedOperationException("not implemented: performCommand（缺命令映射/调度器：Brigadier 命令系统未接入）");
    }

    @Override
    public net.kyori.adventure.text.Component playerListFooter() {
        // P1-05：Adventure 视图 = 真实发送值（未发送过 → empty，Bukkit 语义）。
        return this.playerListFooterComponent == null
                ? net.kyori.adventure.text.Component.empty()
                : this.playerListFooterComponent;
    }

    @Override
    public java.util.concurrent.CompletableFuture retrieveCookie(org.bukkit.NamespacedKey p0) {
        throw new UnsupportedOperationException("not implemented: retrieveCookie（缺网络 cookie 通道：无连接客户端）");
    }

    @Override
    public java.util.Collection getEnderPearls() {
        // 合理空集合：末影珍珠在投掷后被跟踪；本实现无投掷/网络会话，故列表确实为空。
        return java.util.Collections.emptyList();
    }

    @Override
    public org.bukkit.Input getCurrentInput() {
        throw new UnsupportedOperationException("not implemented: getCurrentInput（缺客户端输入通道：无连接客户端）");
    }

    @Override
    public void stopAllSounds() {
        throw new UnsupportedOperationException("not implemented: stopAllSounds（缺音效播放/网络发包通道：无连接客户端）");
    }

    @Override
    public void sendBlockChange(org.bukkit.Location p0, org.bukkit.Material p1, byte p2) {
        throw new UnsupportedOperationException("not implemented: sendBlockChange（缺网络连接层/发包通道：无真实会话与连接客户端）");
    }

    @Override
    public void sendBlockChange(org.bukkit.Location p0, org.bukkit.block.data.BlockData p1) {
        throw new UnsupportedOperationException("not implemented: sendBlockChange（缺网络连接层/发包通道：无真实会话与连接客户端）");
    }

    @Override
    public java.lang.Iterable activeBossBars() {
        // P1-08：真实实现——返回该玩家所在的 BossBar（Java 侧玩家集合的真源，弱引用表
        // 遍历；见 com.mcchajian.rt.boss.BossRegistry#activeBossBars）。
        return com.mcchajian.rt.boss.BossRegistry.instance().activeBossBars(this);
    }

    @Override
    public net.kyori.adventure.text.Component playerListName() {
        // 真实实现：Tab 名的 Adventure 视图 = 最近一次 provider 的真实值
        // （未设置时回落纯文本名字，与 getPlayerListName 同源）。
        return (this.playerListNameComponent != null)
                ? this.playerListNameComponent
                : net.kyori.adventure.text.Component.text(getPlayerListName());
    }

    @Override
    public void playerListName(net.kyori.adventure.text.Component p0) {
        // P1-08：Adventure 入口 → 真实 0x44 player_info_update / UPDATE_DISPLAY_NAME。
        this.playerListNameComponent = p0;
        this.playerListName = (p0 == null) ? null
                : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
                        .plainText().serialize(p0);
        sendPlayerListNamePacket(p0);
    }

    @Override
    public void setPlayerListOrder(int p0) {
        this.playerListOrder = p0;
    }

    @Override
    public int getPlayerListOrder() {
        return this.playerListOrder;
    }

    @Override
    public void setDisplayName(java.lang.String p0) {
        this.displayName = p0;
    }

    @Override
    public org.bukkit.Location getCompassTarget() {
        // 真实实现：罗盘目标字段（构造时 = 世界出生点，之后由 setCompassTarget 维护）。
        return this.compassTarget != null ? this.compassTarget.clone() : null;
    }

    @Override
    public net.kyori.adventure.text.Component playerListHeader() {
        // P1-05：Adventure 视图 = 真实发送值（未发送过 → empty，Bukkit 语义）。
        return this.playerListHeaderComponent == null
                ? net.kyori.adventure.text.Component.empty()
                : this.playerListHeaderComponent;
    }

    @Override
    public void storeCookie(org.bukkit.NamespacedKey p0, byte[] p1) {
        throw new UnsupportedOperationException("not implemented: storeCookie（缺网络 cookie 通道：无连接客户端）");
    }

    @Override
    public java.lang.String getPlayerListName() {
        // 真实实现：Tab 名，未设置时回落到 getName()。
        return this.playerListName != null ? this.playerListName : getName();
    }

    @Override
    public void setSleepingIgnored(boolean p0) {
        this.sleepingIgnored = p0;
    }

    @Override
    public void setPlayerListName(java.lang.String p0) {
        // P1-08：Bukkit 语义入口 —— Tab 名（null = 清除自定义名，回落真实名字）。
        // 真实下发走 0x44 player_info_update / UPDATE_DISPLAY_NAME（见 sendPlayerListNamePacket）。
        this.playerListName = p0;
        this.playerListNameComponent = (p0 == null)
                ? null
                : com.mcchajian.rt.chat.MessageBridge.legacyComponent(p0);
        sendPlayerListNamePacket(this.playerListNameComponent);
    }

    /**
     * 0x44 {@code player_info_update} 的 {@code UPDATE_DISPLAY_NAME}（Tab 列表显示名）。
     *
     * <p><b>UUID 选取（关键）</b>：C++ 侧 ADD_PLAYER 条目的 UUID = 登录名的离线 UUID
     * （{@code native/src/net/login.cpp mc_net_offline_uuid}，算法
     * {@code UUID.nameUUIDFromBytes("OfflinePlayer:"+name)}）。因此本方法用<b>同一个算法</b>
     * 由 {@link #getName()} 算 entry UUID（{@link com.mcchajian.rt.scoreboard.PlayerInfoWire#offlineUuid}），
     * 保证命中客户端真实的 Tab 条目。
     *
     * <p><b>L-P2-04 定向</b>：Tab 显示名是<b>这个玩家自己的</b>客户端状态 —— 只发给该玩家
     * 自己的连接（{@code target = networkEntityId}）。合成回退玩家（{@code entityId=0}）
     * 保持旧的广播语义，默认运行行为逐字不变。
     */
    private void sendPlayerListNamePacket(final net.kyori.adventure.text.Component displayName) {
        final java.util.UUID entryId = com.mcchajian.rt.scoreboard.PlayerInfoWire
                .offlineUuid(getName());
        com.mcchajian.rt.scoreboard.ScoreboardBridge.sendTo(
                this.networkEntityId,
                com.mcchajian.rt.scoreboard.PlayerInfoWire.PACKET_PLAYER_INFO_UPDATE,
                com.mcchajian.rt.scoreboard.PlayerInfoWire.updateDisplayName(entryId, displayName));
    }

    @Override
    public boolean isSleepingIgnored() {
        return this.sleepingIgnored;
    }

    /** P1-08：legacy/Bungee Tab 头尾 setter 的统一下发（0x78 tab_list，头尾各一次）。 */
    private void sendTabListUpdate() {
        sendToSelf(PACKET_TAB_LIST, com.mcchajian.rt.chat.MessageWire.tabList(
                this.playerListHeaderComponent, this.playerListFooterComponent));
    }

    @Override
    public void setPlayerListHeaderFooter(net.md_5.bungee.api.chat.BaseComponent[] p0, net.md_5.bungee.api.chat.BaseComponent[] p1) {
        // P1-08：legacy/Bungee 入口 → 同时维护本地视图与真实下发（0x78 Tab List）。
        this.playerListHeader = p0 == null ? null : net.md_5.bungee.api.chat.TextComponent.toPlainText(p0);
        this.playerListFooter = p1 == null ? null : net.md_5.bungee.api.chat.TextComponent.toPlainText(p1);
        this.playerListHeaderComponent = p0 == null
                ? null : com.mcchajian.rt.chat.MessageBridge.legacyComponent(
                        net.md_5.bungee.api.chat.TextComponent.toLegacyText(p0));
        this.playerListFooterComponent = p1 == null
                ? null : com.mcchajian.rt.chat.MessageBridge.legacyComponent(
                        net.md_5.bungee.api.chat.TextComponent.toLegacyText(p1));
        sendTabListUpdate();
    }

    @Override
    public void setPlayerListHeaderFooter(java.lang.String p0, java.lang.String p1) {
        // P1-08：legacy 入口 → 同时维护本地视图与真实下发（0x78 Tab List）。
        this.playerListHeader = p0;
        this.playerListFooter = p1;
        this.playerListHeaderComponent = p0 == null
                ? null : com.mcchajian.rt.chat.MessageBridge.legacyComponent(p0);
        this.playerListFooterComponent = p1 == null
                ? null : com.mcchajian.rt.chat.MessageBridge.legacyComponent(p1);
        sendTabListUpdate();
    }

    @Override
    public void setPlayerListHeaderFooter(net.md_5.bungee.api.chat.BaseComponent p0, net.md_5.bungee.api.chat.BaseComponent p1) {
        this.playerListHeader = p0 == null ? null : p0.toPlainText();
        this.playerListFooter = p1 == null ? null : p1.toPlainText();
        this.playerListHeaderComponent = p0 == null
                ? null : com.mcchajian.rt.chat.MessageBridge.legacyComponent(p0.toLegacyText());
        this.playerListFooterComponent = p1 == null
                ? null : com.mcchajian.rt.chat.MessageBridge.legacyComponent(p1.toLegacyText());
        sendTabListUpdate();
    }

    @Override
    public void sendMultiBlockChange(java.util.Map p0) {
        throw new UnsupportedOperationException("not implemented: sendMultiBlockChange（缺网络连接层/发包通道：无真实会话与连接客户端）");
    }

    @Override
    public void sendMultiBlockChange(java.util.Map p0, boolean p1) {
        throw new UnsupportedOperationException("not implemented: sendMultiBlockChange（缺网络连接层/发包通道：无真实会话与连接客户端）");
    }

    @Override
    public void setHasSeenWinScreen(boolean p0) {
        this.seenWinScreen = p0;
    }

    @Override
    public void setPlayerListHeader(java.lang.String p0) {
        this.playerListHeader = p0;
        this.playerListHeaderComponent = p0 == null
                ? null : com.mcchajian.rt.chat.MessageBridge.legacyComponent(p0);
        sendTabListUpdate();
    }

    @Override
    public void setBedSpawnLocation(org.bukkit.Location p0, boolean p1) {
        this.bedSpawnLocation = p0 == null ? null : p0.clone();
    }

    @Override
    public void setBedSpawnLocation(org.bukkit.Location p0) {
        this.bedSpawnLocation = p0 == null ? null : p0.clone();
    }

    @Override
    public void setFlyingFallDamage(net.kyori.adventure.util.TriState p0) {
        this.flyingFallDamage = (p0 == null) ? net.kyori.adventure.util.TriState.NOT_SET : p0;
    }

    @Override
    public org.bukkit.event.player.PlayerResourcePackStatusEvent.Status getResourcePackStatus() {
        // P1-09 结论：资源包**推送**已真实下发（0x4F），但客户端回执无法观测。
        // 缺的链路只有一处：native 连接层尚未解析 serverbound resource_pack
        // （客户端状态/回执包），而 native/** 不在本任务写域（本任务只改 Java）。
        // 不返回编造状态（Bukkit 允许 null，但 null 会被 hasResourcePack 默认实现
        // 误读为"未加载"；这里明确抛 UOE 让调用方知道"本运行时无法观测"）。
        throw new UnsupportedOperationException(
                "getResourcePackStatus: 本运行时无法观测资源包回执"
                        + "（native 连接层未转发 serverbound resource_pack 状态包；"
                        + "native/** 不在 Java 任务写域）——不伪造客户端状态");
    }

    @Override
    public org.bukkit.advancement.AdvancementProgress getAdvancementProgress(org.bukkit.advancement.Advancement advancement) {
        return com.mcchajian.rt.player.PlayerRegistry.getAdvancementProgress(this, advancement);
    }

    @Override
    public void setPlayerListFooter(java.lang.String p0) {
        this.playerListFooter = p0;
        this.playerListFooterComponent = p0 == null
                ? null : com.mcchajian.rt.chat.MessageBridge.legacyComponent(p0);
        sendTabListUpdate();
    }

    @Override
    public void setCustomChatCompletions(java.util.Collection p0) {
        // no-op
    }

    @Override
    public boolean isPlayerTimeRelative() {
        return this.playerTimeRelative;
    }

    @Override
    public org.bukkit.GameMode getPreviousGameMode() {
        return this.previousGameMode;
    }

    @Override
    public int getClientViewDistance() {
        throw new UnsupportedOperationException("not implemented: getClientViewDistance（缺客户端/服务器配置源：view distance 未解析）");
    }

    @Override
    public java.lang.String getPlayerListHeader() {
        return this.playerListHeader;
    }

    @Override
    public void setSimulationDistance(int p0) {
        throw new UnsupportedOperationException("not implemented: setSimulationDistance（缺服务器配置源：simulation distance 未解析）");
    }

    @Override
    public int getNoTickViewDistance() {
        throw new UnsupportedOperationException("not implemented: getNoTickViewDistance（缺服务器配置源：view distance 未解析）");
    }

    @Override
    public java.lang.String getPlayerListFooter() {
        return this.playerListFooter;
    }

    @Override
    public void setNoTickViewDistance(int p0) {
        throw new UnsupportedOperationException("not implemented: setNoTickViewDistance（缺服务器配置源：view distance 未解析）");
    }

    @Override
    public void sendExperienceChange(float p0) {
        throw new UnsupportedOperationException("not implemented: sendExperienceChange（缺网络连接层/发包通道：无真实会话与连接客户端）");
    }

    @Override
    public void sendExperienceChange(float p0, int p1) {
        throw new UnsupportedOperationException("not implemented: sendExperienceChange（缺网络连接层/发包通道：无真实会话与连接客户端）");
    }

    @Override
    public void removeResourcePacks() {
        // vanillla ClientboundResourcePackPopPacket(Optional.empty()) = 移除客户端全部资源包。
        popResourcePacks(null);
    }

    @Override
    public void removeResourcePacks(java.lang.Iterable<java.util.UUID> p0) {
        // Adventure 的按 id 批量移除（Player 继承 Entity；McEntity 是空操作 → 覆盖为真实
        // 0x4E pop，每个 id 一个 pop 包，与 CraftPlayer 的 bundle 语义等价）。
        if (p0 == null) {
            return;
        }
        for (final java.util.UUID id : p0) {
            if (id != null) {
                popResourcePacks(id);
            }
        }
    }

    @Override
    public void removeResourcePacks(java.util.UUID p0, java.util.UUID[] p1) {
        if (p0 != null) {
            popResourcePacks(p0);
        }
        if (p1 != null) {
            for (final java.util.UUID id : p1) {
                if (id != null) {
                    popResourcePacks(id);
                }
            }
        }
    }

    @Override
    public void clearResourcePacks() {
        // Adventure 的“清空资源包”入口（Player 继承自 Entity；McEntity 的实现是空操作，
        // 对玩家来说等于静默丢调用——这里覆盖为真实 pop-all，0x4E payload=00）。
        popResourcePacks(null);
    }



    @Override
    public int getSimulationDistance() {
        throw new UnsupportedOperationException("not implemented: getSimulationDistance（缺服务器配置源：simulation distance 未解析）");
    }

    @Override
    public net.kyori.adventure.util.TriState hasFlyingFallDamage() {
        return this.flyingFallDamage;
    }

    @Override
    public int getSendViewDistance() {
        throw new UnsupportedOperationException("not implemented: getSendViewDistance（缺服务器配置源：view distance 未解析）");
    }

    @Override
    public void setSendViewDistance(int p0) {
        throw new UnsupportedOperationException("not implemented: setSendViewDistance（缺服务器配置源：view distance 未解析）");
    }

    @Override
    public boolean isAllowingServerListings() {
        throw new UnsupportedOperationException("not implemented: isAllowingServerListings（缺网络/服务器列表配置源）");
    }

    @Override
    public void addCustomChatCompletions(java.util.Collection p0) {
        // no-op
    }

    @Override
    public float getCooledAttackStrength(float p0) {
        throw new UnsupportedOperationException("not implemented: getCooledAttackStrength（缺攻击冷却计时子系统：无攻击/命中流程）");
    }

    @Override
    public void sendPotionEffectChange(org.bukkit.entity.LivingEntity p0, org.bukkit.potion.PotionEffect p1) {
        throw new UnsupportedOperationException("not implemented: sendPotionEffectChange（缺网络发包/药水子系统）");
    }

    @Override
    public int getWardenWarningCooldown() {
        return this.wardenWarningCooldown;
    }

    @Override
    public void setWardenWarningCooldown(int p0) {
        this.wardenWarningCooldown = Math.max(0, p0);
    }

    @Override
    public int getWardenWarningLevel() {
        return this.wardenWarningLevel;
    }

    @Override
    public void setWardenWarningLevel(int p0) {
        this.wardenWarningLevel = Math.max(0, p0);
    }

    @Override
    public void sendEquipmentChange(org.bukkit.entity.LivingEntity p0, java.util.Map p1) {
        throw new UnsupportedOperationException("not implemented: sendEquipmentChange（缺网络发包通道：无连接客户端）");
    }

    @Override
    public void sendEquipmentChange(org.bukkit.entity.LivingEntity p0, org.bukkit.inventory.EquipmentSlot p1, org.bukkit.inventory.ItemStack p2) {
        throw new UnsupportedOperationException("not implemented: sendEquipmentChange（缺网络发包通道：无连接客户端）");
    }

    @Override
    public long getPlayerTimeOffset() {
        return this.playerTimeOffset;
    }

    @Override
    public java.lang.String getResourcePackHash() {
        // Paper 的 Player 默认实现返回 null（Unknown）；本运行时返回"最近一次已下发
        // push 的真实 hash hex"（空串 = 客户端不校验），比 null 更有信息量且不是编造值。
        return (this.resourcePackId == null) ? null : this.resourcePackHash;
    }

    @Override
    public int getDeathScreenScore() {
        throw new UnsupportedOperationException("not implemented: getDeathScreenScore（缺计分板子系统：死亡界面分数来自记分板）");
    }

    @Override
    public void increaseWardenWarningLevel() {
        this.wardenWarningLevel = Math.min(4, this.wardenWarningLevel + 1);
    }

    @Override
    public void setDeathScreenScore(int p0) {
        throw new UnsupportedOperationException("not implemented: setDeathScreenScore（缺计分板子系统：死亡界面分数来自记分板）");
    }

    @Override
    public org.bukkit.BanEntry ban(java.lang.String p0, java.util.Date p1, java.lang.String p2, boolean p3) {
        // L-P1-04：真实封禁（按本玩家 UUID 写入 banned-players.json）
        return ((com.mcchajian.rt.playerdata.McBanList) org.bukkit.Bukkit
                .getServer().getBanList(org.bukkit.BanList.Type.NAME))
                .addBan(getUniqueId().toString(), p0, p1, p2);
    }

    @Override
    public org.bukkit.BanEntry ban(java.lang.String p0, java.time.Instant p1, java.lang.String p2, boolean p3) {
        // L-P1-04：真实封禁（按本玩家 UUID 写入 banned-players.json）
        return ((com.mcchajian.rt.playerdata.McBanList) org.bukkit.Bukkit
                .getServer().getBanList(org.bukkit.BanList.Type.NAME))
                .addBan(getUniqueId().toString(), p0, p1, p2);
    }

    @Override
    public org.bukkit.BanEntry ban(java.lang.String p0, java.time.Duration p1, java.lang.String p2, boolean p3) {
        // L-P1-04：真实封禁（按本玩家 UUID 写入 banned-players.json）
        return ((com.mcchajian.rt.playerdata.McBanList) org.bukkit.Bukkit
                .getServer().getBanList(org.bukkit.BanList.Type.NAME))
                .addBan(getUniqueId().toString(), p0, p1, p2);
    }

    @Override
    public org.bukkit.BanEntry banIp(java.lang.String p0, java.time.Duration p1, java.lang.String p2, boolean p3) {
        throw new UnsupportedOperationException("not implemented: banIp（缺 IP 封禁数据源：McServer.getIPBans/banIP 同为 UOE）");
    }

    @Override
    public org.bukkit.BanEntry banIp(java.lang.String p0, java.time.Instant p1, java.lang.String p2, boolean p3) {
        throw new UnsupportedOperationException("not implemented: banIp（缺 IP 封禁数据源：McServer.getIPBans/banIP 同为 UOE）");
    }

    @Override
    public org.bukkit.BanEntry banIp(java.lang.String p0, java.util.Date p1, java.lang.String p2, boolean p3) {
        throw new UnsupportedOperationException("not implemented: banIp（缺 IP 封禁数据源：McServer.getIPBans/banIP 同为 UOE）");
    }

    /**
     * 真实踢出：向该玩家的 PLAY 连接发送 Clientbound Disconnect(0x20)。
     *
     * <p>仅对该玩家的网络连接定向发送（{@code target = networkEntityId}）；客户端收到后
     * 断开 TCP，宿主 acceptor 在 socket EOF 时完成既有断线清理。返回是否确有连接被写出：
     * 合成玩家（{@code networkEntityId == 0}）/ 该玩家已断线 / native 未绑定 → false
     * （不伪造"已踢出"）。
     *
     * @param reason 断开原因组件（null → 空组件）
     * @return true = 断开包已写出到该玩家的连接
     */
    public boolean sendDisconnect(final net.kyori.adventure.text.Component reason) {
        if (this.networkEntityId <= 0) {
            return false;
        }
        try {
            final net.kyori.adventure.text.Component text = (reason == null)
                    ? net.kyori.adventure.text.Component.empty() : reason;
            final byte[] payload = com.mcchajian.rt.chat.MessageWire.componentNbt(text);
            final int written = sendToSelf(PACKET_DISCONNECT, payload);
            return written > 0;
        } catch (UnsatisfiedLinkError unbound) {
            return false; // 纯 JVM（无宿主）：无网络通道可写，不假装已踢出
        }
    }

    @Override
    public void kickPlayer(java.lang.String p0) {
        final String reason = (p0 == null) ? "Kicked by an operator" : p0;
        sendDisconnect(com.mcchajian.rt.chat.MessageBridge.legacyComponent(reason));
    }

    @Override
    public org.bukkit.entity.Player.Spigot spigot() {
        throw new UnsupportedOperationException("not implemented: spigot（缺 Player.Spigot 实现：接口方法依赖未实现子系统）");
    }

    @Override
    public void kick(net.kyori.adventure.text.Component p0, org.bukkit.event.player.PlayerKickEvent.Cause p1) {
        sendDisconnect(p0 == null ? net.kyori.adventure.text.Component.text("Kicked by an operator") : p0);
    }

    @Override
    public void kick(net.kyori.adventure.text.Component p0) {
        sendDisconnect(p0 == null ? net.kyori.adventure.text.Component.text("Kicked by an operator") : p0);
    }

    @Override
    public void kick() {
        sendDisconnect(net.kyori.adventure.text.Component.text("Kicked by an operator"));
    }

    @Override
    public void chat(java.lang.String p0) {
        throw new UnsupportedOperationException("not implemented: chat（缺聊天/网络收发子系统：无连接客户端）");
    }

    @Override
    public boolean isListed(org.bukkit.entity.Player p0) {
        // 真实实现：Tab 可见性按全局 listed 状态（本实现无 per-viewer 列表状态）。
        return this.listed;
    }

    @Override
    public void setFlying(boolean p0) {
        this.flying = p0;
    }

    @Override
    public int getPing() {
        throw new UnsupportedOperationException("not implemented: getPing（缺网络连接层：本实现玩家为合成句柄，无真实连接/RTT 统计）");
    }

    @Override
    public void openBook(org.bukkit.inventory.ItemStack p0) {
        throw new UnsupportedOperationException("not implemented: openBook（缺网络连接层/发包通道：无真实会话与连接客户端）");
    }

    @Override
    public boolean listPlayer(org.bukkit.entity.Player p0) {
        throw new UnsupportedOperationException("not implemented: listPlayer（缺 per-viewer Tab 列表状态与网络会话）");
    }

    @Override
    public void openSign(org.bukkit.block.Sign p0) {
        // no-op
    }

    @Override
    public void openSign(org.bukkit.block.Sign p0, org.bukkit.block.sign.Side p1) {
        // no-op
    }

    @Override
    public void showEntity(org.bukkit.plugin.Plugin p0, org.bukkit.entity.Entity p1) {
        // no-op
    }

    @Override
    public void hideEntity(org.bukkit.plugin.Plugin p0, org.bukkit.entity.Entity p1) {
        // no-op
    }

    @Override
    public void lookAt(org.bukkit.entity.Entity p0, io.papermc.paper.entity.LookAnchor p1, io.papermc.paper.entity.LookAnchor p2) {
        // no-op
    }

    @Override
    public io.papermc.paper.entity.PlayerGiveResult give(java.util.Collection p0, boolean p1) {
        throw new UnsupportedOperationException("not implemented: give（缺 PlayerGiveResult/物品发放子系统：生成壳无真实实现）");
    }

    @Override
    public io.papermc.paper.entity.PlayerGiveResult give(org.bukkit.inventory.ItemStack[] p0) {
        throw new UnsupportedOperationException("not implemented: give（缺 PlayerGiveResult/物品发放子系统：生成壳无真实实现）");
    }

    @Override
    public io.papermc.paper.entity.PlayerGiveResult give(java.util.Collection p0) {
        throw new UnsupportedOperationException("not implemented: give（缺 PlayerGiveResult/物品发放子系统：生成壳无真实实现）");
    }

    @Override
    public boolean isFlying() {
        return this.flying;
    }

    @Override
    public void setWorldBorder(org.bukkit.WorldBorder p0) {
        throw new UnsupportedOperationException("not implemented: setWorldBorder（缺世界边界子系统：McWorld.getWorldBorder 同为 UOE）");
    }

    @Override
    public org.bukkit.scoreboard.Scoreboard getScoreboard() {
        // P1-08：真实实现——默认主计分板（McScoreboardManager 进程级单例），
        // setScoreboard 后返回该玩家的独立计分板（Bukkit 语义）。
        org.bukkit.scoreboard.Scoreboard board = this.scoreboard;
        if (board == null) {
            board = com.mcchajian.rt.scoreboard.McScoreboardManager.instance().getMainScoreboard();
            this.scoreboard = board;
        }
        return board;
    }

    @Override
    public void setFlySpeed(float p0) {
        this.flySpeed = p0;
    }

    @Override
    public void setScoreboard(org.bukkit.scoreboard.Scoreboard p0) {
        // P1-08：真实实现。null → IllegalArgumentException（Bukkit 契约）。
        //
        // H2（真实 1.21.11 客户端实测复现）：换板必须按「先 REMOVE 旧板 → 再 ADD 新板」的
        // 客户端状态机下发。774 的 0x68 set_objective mode=0(ADD) 在客户端已有同名
        // objective 时会抛 IllegalArgumentException（An objective with the name '...'
        // already exists!）→ 客户端以 Network Protocol Error 断开。所以：
        //   1) 先对旧板发 0x60 清槽 + 0x68(mode=1 REMOVE) + 0x6B(mode=1 REMOVE)；
        //   2) 再对新板全量下发（resendToClient 内部同样对每个 objective/team 先 REMOVE
        //      再 ADD，保证客户端残留同名状态时也不会重复 ADD）。
        // 顺序/字段由 jar 反汇编确认：mode 1 只写 objectiveName，后续字段不写。
        if (p0 == null) {
            throw new IllegalArgumentException("Cannot set a new scoreboard to null");
        }
        final org.bukkit.scoreboard.Scoreboard previous = getScoreboard();
        if (p0 == previous) {
            return;
        }
        // 非本运行时实现（插件自定义 Scoreboard 实现）：无法枚举其内部状态下发 774 包
        // （Craft 同样只接受自己的 CraftScoreboard，强转失败即 CCE）→ 先明确拒绝，
        // 不改 Java 视图、也不发半套包（旧实现先赋字段再抛会留下不一致状态）。
        if (!(p0 instanceof com.mcchajian.rt.scoreboard.McScoreboard)) {
            throw new UnsupportedOperationException(
                    "not implemented: setScoreboard(" + p0.getClass().getName() + ")：只支持本运行时"
                    + " McScoreboard（其它实现无法枚举 objectives/slots 下发 0x68/0x60；"
                    + "不静默只切 Java 视图）");
        }
        // C2（数据泄漏修复）：换板是「只对该玩家」的客户端状态迁移——CraftScoreboardManager
        // .setPlayerBoard 对 objective/team/display/score 逐条走 ServerPlayer.connection.send，
        // 不广播。target = 本连接的 PlaySlot::entity_id（>0 定向；0 = 合成回退玩家 → 广播）。
        final int clientTarget = getNetworkEntityId();
        if (previous instanceof com.mcchajian.rt.scoreboard.McScoreboard) {
            // 差分撤回：新板仍存在的同名 objective/team 交给 resend 的 REMOVE→ADD 重建。
            ((com.mcchajian.rt.scoreboard.McScoreboard) previous)
                    .retractFromClient(clientTarget,
                            (com.mcchajian.rt.scoreboard.McScoreboard) p0);
        }
        this.scoreboard = p0;
        // 新板挂接该连接（后续 objective/score/team 变更只发给这个玩家；主计分板豁免）。
        ((com.mcchajian.rt.scoreboard.McScoreboard) p0).attachToClient(clientTarget);
        ((com.mcchajian.rt.scoreboard.McScoreboard) p0).resendToClient(clientTarget);
    }

    @Override
    public void updateCommands() {
        // no-op
    }

    @Override
    public com.destroystokyo.paper.profile.PlayerProfile getPlayerProfile() {
        throw new UnsupportedOperationException("not implemented: getPlayerProfile（缺玩家档案 Profile 子系统：无 profile 数据源/构造）");
    }

    @Override
    public void setAffectsSpawning(boolean p0) {
        this.affectsSpawning = p0;
    }

    @Override
    public void setSpectatorTarget(org.bukkit.entity.Entity p0) {
        // 真实实现：发送 774 ClientboundSetCamera(0x5B)（VarInt camera entity id）到本玩家连接。
        // target == null 时把镜头重置回自己（camera id = 本玩家网络实体 id）。
        if (this.networkEntityId <= 0) {
            throw new IllegalStateException("Player is not connected (no network entity id;"
                    + " cannot send Set Camera)");
        }
        final int cameraId;
        if (p0 == null) {
            cameraId = this.networkEntityId;
        } else {
            if (p0 == this) {
                throw new IllegalArgumentException("You cannot spectate yourself");
            }
            cameraId = p0.getEntityId();
            if (cameraId <= 0) {
                throw new IllegalArgumentException("Target entity has no network entity id: "
                        + p0);
            }
        }
        final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(8);
        writeVarInt(out, cameraId);
        final int sent;
        try {
            sent = com.mcchajian.rt.chat.MessageBridge.sendTo(this.networkEntityId,
                    PACKET_SET_CAMERA, out.toByteArray());
        } catch (final UnsatisfiedLinkError unbound) {
            throw new IllegalStateException("Set Camera packet channel is not available"
                    + " (NativeBridge.sendPlayPacket unbound)");
        }
        if (sent <= 0) {
            throw new IllegalStateException("Player is not connected (Set Camera packet was not"
                    + " written to any PLAY connection)");
        }
        this.spectatorCameraEntityId = cameraId;
        this.spectatorTarget = (p0 == this) ? null : p0;
    }

    @Override
    public void setWalkSpeed(float p0) {
        this.walkSpeed = p0;
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7, double p8, java.lang.Object p9, boolean p10) {
        // no-op
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, java.lang.Object p5) {
        // no-op
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5) {
        // no-op
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7) {
        // no-op
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5, java.lang.Object p6) {
        // no-op
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, java.lang.Object p3) {
        // no-op
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4) {
        // no-op
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2) {
        // no-op
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5, double p6, java.lang.Object p7) {
        // no-op
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7, double p8, java.lang.Object p9) {
        // no-op
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5, double p6) {
        // no-op
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5, double p6, java.lang.Object p7, boolean p8) {
        // no-op
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7, java.lang.Object p8) {
        // no-op
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7, double p8) {
        // no-op
    }

    @Override
    public void removeResourcePack(java.util.UUID p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("Resource pack id cannot be null");
        }
        popResourcePacks(p0);
    }

    @Override
    public float getWalkSpeed() {
        return this.walkSpeed;
    }

    @Override
    public void setTexturePack(java.lang.String p0) {
        // Bukkit 的 setTexturePack 是 setResourcePack(String) 的废弃别名（接口默认实现同此）。
        setResourcePack(p0);
    }

    @Override
    public boolean hasResourcePack() {
        // 同上：本运行时观测的是"本端最近一次成功写入网络通道的 push"，
        // 不是客户端回执（回执不可观测，见 getResourcePackStatus 注释）。
        return this.resourcePackId != null;
    }

    @Override
    public void addResourcePack(java.util.UUID p0, java.lang.String p1, byte[] p2, java.lang.String p3, boolean p4) {
        if (p1 == null) {
            throw new IllegalArgumentException("Resource pack URL cannot be null");
        }
        // 与 CraftPlayer 一致：hash 字节若非 null 必须恰好 20 字节（SHA-1），编成小写 hex。
        final String hash = resourcePackHashHex(p2);
        pushResourcePack(p0, p1, hash, resourcePackPrompt(p3), p4);
    }

    @Override
    public org.bukkit.WorldBorder getWorldBorder() {
        throw new UnsupportedOperationException("not implemented: getWorldBorder（缺世界边界子系统：McWorld.getWorldBorder 同为 UOE）");
    }

    @Override
    public org.bukkit.entity.Entity getSpectatorTarget() {
        // 真实状态：最近一次 Set Camera 的目标；目标玩家已离线时返回 null（镜头不再跟随）。
        final org.bukkit.entity.Entity target = this.spectatorTarget;
        if (target == null) {
            return null;
        }
        if (target instanceof org.bukkit.entity.Player
                && !((org.bukkit.entity.Player) target).isOnline()) {
            return null;
        }
        return target;
    }

    @Override
    public void sendHealthUpdate(double p0, int p1, float p2) {
        throw new UnsupportedOperationException("not implemented: sendHealthUpdate（缺网络连接层/发包通道：无真实会话与连接客户端）");
    }

    @Override
    public void sendHealthUpdate() {
        throw new UnsupportedOperationException("not implemented: sendHealthUpdate（缺网络连接层/发包通道：无真实会话与连接客户端）");
    }

    @Override
    public boolean isHealthScaled() {
        return this.healthScaled;
    }

    @Override
    public double getHealthScale() {
        return this.healthScale;
    }

    @Override
    public void setHealthScaled(boolean p0) {
        this.healthScaled = p0;
    }

    @Override
    public boolean getAffectsSpawning() {
        return this.affectsSpawning;
    }

    @Override
    public void setViewDistance(int p0) {
        throw new UnsupportedOperationException("not implemented: setViewDistance（缺服务器配置源：view distance 未解析）");
    }

    @Override
    public void openVirtualSign(io.papermc.paper.math.Position p0, org.bukkit.block.sign.Side p1) {
        throw new UnsupportedOperationException("not implemented: openVirtualSign（缺网络连接层/发包通道：无真实会话与连接客户端）");
    }

    @Override
    public void showDemoScreen() {
        throw new UnsupportedOperationException("not implemented: showDemoScreen（缺客户端界面/网络通道：无连接客户端）");
    }

    @Override
    public void setResourcePack(java.lang.String p0, byte[] p1, net.kyori.adventure.text.Component p2) {
        // paper-api 默认实现：setResourcePack(url, hash, prompt, false)
        setResourcePack(p0, p1, p2, false);
    }

    @Override
    public void setResourcePack(java.lang.String p0, byte[] p1, java.lang.String p2, boolean p3) {
        // 抽象方法（CraftPlayer 真实实现点）：UUID = nameUUIDFromBytes(url)；hash 编 hex。
        setResourcePack(resourcePackIdFor(p0), p0, p1, p2, p3);
    }

    @Override
    public void setResourcePack(java.lang.String p0, byte[] p1, boolean p2) {
        setResourcePack(p0, p1, (java.lang.String) null, p2);
    }

    @Override
    public void setResourcePack(java.lang.String p0, byte[] p1, java.lang.String p2) {
        setResourcePack(p0, p1, p2, false);
    }

    @Override
    public void setResourcePack(java.lang.String p0, byte[] p1) {
        setResourcePack(p0, p1, false);
    }

    @Override
    public void setResourcePack(java.util.UUID p0, java.lang.String p1, java.lang.String p2, net.kyori.adventure.text.Component p3, boolean p4) {
        // 抽象方法（hash 已是 hex 字符串）；null/空 = 客户端不校验。
        pushResourcePack(p0, p1, (p2 == null) ? "" : p2, p3, p4);
    }

    @Override
    public void setResourcePack(java.lang.String p0) {
        // paper-api 默认实现：setResourcePack(url, (byte[]) null)
        setResourcePack(p0, (byte[]) null);
    }

    @Override
    public void setResourcePack(java.util.UUID p0, java.lang.String p1, byte[] p2, net.kyori.adventure.text.Component p3, boolean p4) {
        // 抽象方法（Component prompt 版）：hash 字节 → 小写 hex（20 字节校验同 CraftPlayer）。
        pushResourcePack(p0, p1, resourcePackHashHex(p2), p3, p4);
    }

    @Override
    public void setResourcePack(java.lang.String p0, java.lang.String p1) {
        setResourcePack(p0, p1, false);
    }

    @Override
    public void setResourcePack(java.lang.String p0, java.lang.String p1, boolean p2) {
        setResourcePack(p0, p1, p2, (net.kyori.adventure.text.Component) null);
    }

    @Override
    public void setResourcePack(java.lang.String p0, java.lang.String p1, boolean p2, net.kyori.adventure.text.Component p3) {
        // hex hash 字符串重载：paper-api 默认实现走 UUID.nameUUIDFromBytes(url) 派生 id。
        if (p0 == null) {
            throw new IllegalArgumentException("Resource pack URL cannot be null");
        }
        pushResourcePack(resourcePackIdFor(p0), p0, (p1 == null) ? "" : p1, p3, p2);
    }

    @Override
    public void setResourcePack(java.util.UUID p0, java.lang.String p1, byte[] p2, java.lang.String p3, boolean p4) {
        // 抽象方法（String prompt 版）：§ legacy → Component（同 CraftChatMessage）。
        pushResourcePack(p0, p1, resourcePackHashHex(p2), resourcePackPrompt(p3), p4);
    }

    @Override
    public void setResourcePack(java.lang.String p0, byte[] p1, net.kyori.adventure.text.Component p2, boolean p3) {
        // paper-api 默认实现：id = nameUUIDFromBytes(url)；抽象 UUID + Component 版。
        if (p0 == null) {
            throw new IllegalArgumentException("Resource pack URL cannot be null");
        }
        pushResourcePack(resourcePackIdFor(p0), p0, resourcePackHashHex(p1), p2, p3);
    }

    @Override
    public int getViewDistance() {
        throw new UnsupportedOperationException("not implemented: getViewDistance（缺服务器配置源：view distance 未解析，McServer.getViewDistance 同缺口）");
    }

    @Override
    public float getFlySpeed() {
        return this.flySpeed;
    }

    @Override
    public void setHealthScale(double p0) {
        if (p0 <= 0.0d) {
            throw new IllegalArgumentException("setHealthScale: 必须 > 0");
        }
        this.healthScale = p0;
    }

    @Override
    public void showElderGuardian() {
        // no-op
    }

    @Override
    public void showElderGuardian(boolean p0) {
        throw new UnsupportedOperationException("not implemented: showElderGuardian（缺网络发包通道：无连接客户端）");
    }

    @Override
    public void resetIdleDuration() {
        throw new UnsupportedOperationException("not implemented: resetIdleDuration（缺网络连接层：无客户端交互时间戳）");
    }

    @Override
    public float getCooldownPeriod() {
        throw new UnsupportedOperationException("not implemented: getCooldownPeriod（缺配置源：Player 冷却周期是 server 配置项）");
    }

    @Override
    public void resetCooldown() {
        throw new UnsupportedOperationException("not implemented: resetCooldown（缺物品冷却子系统：native/Java 均无 cooldown 表）");
    }

    @Override
    public java.util.Set getSentChunks() {
        throw new UnsupportedOperationException("not implemented: getSentChunks（缺网络 chunk 发送跟踪：无连接客户端）");
    }

    @Override
    public void setPlayerProfile(com.destroystokyo.paper.profile.PlayerProfile p0) {
        throw new UnsupportedOperationException("not implemented: setPlayerProfile（缺玩家档案 Profile 子系统：无 profile 数据源/构造）");
    }

    @Override
    public io.papermc.paper.connection.PlayerGameConnection getConnection() {
        throw new UnsupportedOperationException("not implemented: getConnection（缺网络连接层：PlayerGameConnection 需要真实会话）");
    }

    @Override
    public java.util.Set getSentChunkKeys() {
        throw new UnsupportedOperationException("not implemented: getSentChunkKeys（缺网络 chunk 发送跟踪：无连接客户端）");
    }

    @Override
    public java.time.Duration getIdleDuration() {
        throw new UnsupportedOperationException("not implemented: getIdleDuration（缺网络连接层：无客户端交互时间戳）");
    }

    @Override
    public java.lang.Object getClientOption(com.destroystokyo.paper.ClientOption p0) {
        throw new UnsupportedOperationException("not implemented: getClientOption（缺网络连接层：无客户端设置上报）");
    }

    @Override
    public org.bukkit.entity.Firework boostElytra(org.bukkit.inventory.ItemStack p0) {
        throw new UnsupportedOperationException("not implemented: boostElytra（缺烟花/鞘翅推进子系统：无烟花实体与推进逻辑）");
    }

    @Override
    public boolean isChunkSent(long p0) {
        throw new UnsupportedOperationException("not implemented: isChunkSent（缺网络 chunk 发送跟踪：无连接客户端）");
    }

    @Override
    public boolean isChunkSent(org.bukkit.Chunk p0) {
        throw new UnsupportedOperationException("not implemented: isChunkSent（缺网络 chunk 发送跟踪：无连接客户端）");
    }

    @Override
    public java.lang.String getClientBrandName() {
        throw new UnsupportedOperationException("not implemented: getClientBrandName（缺网络连接层：无客户端 brand 上报）");
    }

    @Override
    public void sendEntityEffect(org.bukkit.EntityEffect p0, org.bukkit.entity.Entity p1) {
        // no-op
    }

    @Override
    public void sendOpLevel(byte p0) {
        // no-op
    }

    @Override
    public boolean sleep(org.bukkit.Location p0, boolean p1) {
        throw new UnsupportedOperationException("not implemented: sleep（缺睡觉/时间跳过子系统：需要床方块校验、事件与整夜时间推进）");
    }

    @Override
    public org.bukkit.Location getPotentialRespawnLocation() {
        // 真实实现：已设置的 respawn 点优先，否则用世界的真实出生点（McWorld.getSpawnLocation）。
        return this.respawnLocation != null
                ? this.respawnLocation.clone()
                : (getWorld() == null ? null : getWorld().getSpawnLocation());
    }

    @Override
    public org.bukkit.inventory.InventoryView openGrindstone(org.bukkit.Location p0, boolean p1) {
        throw new UnsupportedOperationException("not implemented: openGrindstone（缺 GUI/容器界面子系统：无 InventoryView 实现）");
    }

    @Override
    public void setUnsaturatedRegenRate(int p0) {
        throw new UnsupportedOperationException("not implemented: setUnsaturatedRegenRate（缺 Paper 配置源：非饱和回血速率是 server 配置项）");
    }

    @Override
    public org.bukkit.entity.Entity getShoulderEntityLeft() {
        throw new UnsupportedOperationException("not implemented: getShoulderEntityLeft（缺鹦鹉/肩部实体子系统：native 无肩部实体状态）");
    }

    @Override
    public void setShoulderEntityLeft(org.bukkit.entity.Entity p0) {
        // no-op
    }

    @Override
    public boolean hasDiscoveredRecipe(org.bukkit.NamespacedKey p0) {
        throw new UnsupportedOperationException("not implemented: hasDiscoveredRecipe（缺配方子系统：native 只解析不持久，Java 无配方表）");
    }

    @Override
    public void setShoulderEntityRight(org.bukkit.entity.Entity p0) {
        // no-op
    }

    @Override
    public void setLastDeathLocation(org.bukkit.Location p0) {
        this.lastDeathLocation = p0 == null ? null : p0.clone();
    }

    @Override
    public org.bukkit.inventory.InventoryView openCartographyTable(org.bukkit.Location p0, boolean p1) {
        throw new UnsupportedOperationException("not implemented: openCartographyTable（缺 GUI/容器界面子系统：无 InventoryView 实现）");
    }

    @Override
    public org.bukkit.entity.Entity releaseLeftShoulderEntity() {
        throw new UnsupportedOperationException("not implemented: releaseLeftShoulderEntity（缺鹦鹉/肩部实体子系统：native 无肩部实体状态）");
    }

    @Override
    public org.bukkit.entity.Entity getShoulderEntityRight() {
        throw new UnsupportedOperationException("not implemented: getShoulderEntityRight（缺鹦鹉/肩部实体子系统：native 无肩部实体状态）");
    }

    @Override
    public void setSaturatedRegenRate(int p0) {
        throw new UnsupportedOperationException("not implemented: setSaturatedRegenRate（缺 Paper 配置源：饱和回血速率是 server 配置项）");
    }

    @Override
    public int getUnsaturatedRegenRate() {
        throw new UnsupportedOperationException("not implemented: getUnsaturatedRegenRate（缺 Paper 配置源：非饱和回血速率是 server 配置项，全仓无配置解析）");
    }

    @Override
    public org.bukkit.entity.Entity releaseRightShoulderEntity() {
        throw new UnsupportedOperationException("not implemented: releaseRightShoulderEntity（缺鹦鹉/肩部实体子系统：native 无肩部实体状态）");
    }

    @Override
    public org.bukkit.Location getPotentialBedLocation() {
        return this.bedSpawnLocation == null ? null : this.bedSpawnLocation.clone();
    }

    @Override
    public java.util.Set getDiscoveredRecipes() {
        throw new UnsupportedOperationException("not implemented: getDiscoveredRecipes（缺配方子系统：native 只解析不持久，Java 无配方表）");
    }

    @Override
    public int getSaturatedRegenRate() {
        throw new UnsupportedOperationException("not implemented: getSaturatedRegenRate（缺 Paper 配置源：饱和回血速率是 server 配置项，全仓无配置解析）");
    }

    @Override
    public org.bukkit.Location getLastDeathLocation() {
        return this.lastDeathLocation == null ? null : this.lastDeathLocation.clone();
    }

    @Override
    public org.bukkit.inventory.InventoryView openAnvil(org.bukkit.Location p0, boolean p1) {
        throw new UnsupportedOperationException("not implemented: openAnvil（缺 GUI/容器界面子系统：无 InventoryView 实现）");
    }

    @Override
    public org.bukkit.inventory.InventoryView openLoom(org.bukkit.Location p0, boolean p1) {
        throw new UnsupportedOperationException("not implemented: openLoom（缺 GUI/容器界面子系统：无 InventoryView 实现）");
    }

    @Override
    public int getEnchantmentSeed() {
        throw new UnsupportedOperationException("not implemented: getEnchantmentSeed（缺附魔/随机种子子系统：无附魔台状态）");
    }

    @Override
    public org.bukkit.inventory.InventoryView getOpenInventory() {
        throw new UnsupportedOperationException("not implemented: getOpenInventory（缺 GUI/容器界面子系统：无 InventoryView 实现）");
    }

    @Override
    public org.bukkit.inventory.InventoryView openMerchant(org.bukkit.inventory.Merchant p0, boolean p1) {
        throw new UnsupportedOperationException("not implemented: openMerchant（缺交易/GUI 子系统：无 Merchant 实现与 InventoryView）");
    }

    @Override
    public org.bukkit.inventory.InventoryView openMerchant(org.bukkit.entity.Villager p0, boolean p1) {
        throw new UnsupportedOperationException("not implemented: openMerchant（缺交易/GUI 子系统：无 Merchant 实现与 InventoryView）");
    }

    @Override
    public org.bukkit.inventory.MainHand getMainHand() {
        return this.mainHand;
    }

    @Override
    public void setEnchantmentSeed(int p0) {
        throw new UnsupportedOperationException("not implemented: setEnchantmentSeed（缺附魔/随机种子子系统：无附魔台状态）");
    }

    @Override
    public org.bukkit.inventory.Inventory getEnderChest() {
        throw new UnsupportedOperationException("not implemented: getEnderChest（缺末影箱存储子系统：native/Java 均无末影箱数据）");
    }

    @Override
    public void openInventory(org.bukkit.inventory.InventoryView p0) {
        // no-op
    }

    @Override
    public org.bukkit.inventory.InventoryView openInventory(org.bukkit.inventory.Inventory p0) {
        throw new UnsupportedOperationException("not implemented: openInventory（缺 GUI/容器界面子系统：无 InventoryView 实现）");
    }

    @Override
    public org.bukkit.inventory.InventoryView openWorkbench(org.bukkit.Location p0, boolean p1) {
        throw new UnsupportedOperationException("not implemented: openWorkbench（缺 GUI/容器界面子系统：无 InventoryView 实现）");
    }

    @Override
    public org.bukkit.inventory.EntityEquipment getEquipment() {
        throw new UnsupportedOperationException("not implemented: getEquipment（缺 EntityEquipment 实现：生成壳无真实实现，装备写路径未接线）");
    }

    @Override
    public org.bukkit.inventory.InventoryView openEnchanting(org.bukkit.Location p0, boolean p1) {
        throw new UnsupportedOperationException("not implemented: openEnchanting（缺 GUI/容器界面子系统：无 InventoryView 实现）");
    }

    @Override
    public org.bukkit.inventory.PlayerInventory getInventory() {
        // implemented: 真实 41 槽玩家背包（0..8 热键栏 / 9..35 主背包 / 36 靴 / 37 腿 /
        // 38 胸甲 / 39 头盔 / 40 副手），实现类 com.mcchajian.rt.inventory.PlayerInventoryImpl；
        // getItemInMainHand() 等读写的是同一份真实存储，网络放块也从这里取物品。
        return inventory;
    }

    @Override
    public boolean setWindowProperty(org.bukkit.inventory.InventoryView.Property p0, int p1) {
        throw new UnsupportedOperationException("not implemented: setWindowProperty（缺 GUI/容器界面子系统：无 InventoryView 实现）");
    }

    @Override
    public float getExhaustion() {
        return this.exhaustion;
    }

    @Override
    public void setItemInHand(org.bukkit.inventory.ItemStack p0) {
        // 真实实现：写本玩家真实背包的 held slot。
        getInventory().setItemInMainHand(p0);
    }

    @Override
    public void setExhaustion(float p0) {
        this.exhaustion = Math.max(0.0f, p0);
    }

    @Override
    public org.bukkit.inventory.ItemStack getItemOnCursor() {
        throw new UnsupportedOperationException("not implemented: getItemOnCursor（缺鼠标光标物品状态：无客户端界面会话）");
    }

    @Override
    public float getSaturation() {
        return this.saturation;
    }

    @Override
    public int discoverRecipes(java.util.Collection p0) {
        throw new UnsupportedOperationException("not implemented: discoverRecipes（缺配方子系统：native 只解析不持久，Java 无配方表）");
    }

    @Override
    public boolean hasCooldown(org.bukkit.Material p0) {
        throw new UnsupportedOperationException("not implemented: hasCooldown（缺物品冷却子系统：native/Java 均无 cooldown 表）");
    }

    @Override
    public boolean hasCooldown(org.bukkit.inventory.ItemStack p0) {
        throw new UnsupportedOperationException("not implemented: hasCooldown（缺物品冷却子系统：native/Java 均无 cooldown 表）");
    }

    @Override
    public boolean isDeeplySleeping() {
        // 真实实现：深度睡眠 = 已入睡且睡眠 tick 超过 100（vanilla 判定）。
        return this.sleeping && this.sleepTicks > 100;
    }

    @Override
    public void setSaturation(float p0) {
        this.saturation = Math.max(0.0f, p0);
    }

    @Override
    public org.bukkit.inventory.ItemStack getItemInHand() {
        // 真实实现：直接读本玩家真实背包（PlayerInventoryImpl 的 held slot，与
        // getInventory().getItemInMainHand() 同一份存储）。
        return getInventory().getItemInMainHand();
    }

    @Override
    public int getFoodLevel() {
        return this.foodLevel;
    }

    // ==================================================================
    //  P1-13：/tp 的 0-JNI 坐标写路径
    //
    //  实体池 48 B 槽（entity-pool-v1 §2.1 冻结）:
    //    +0 id(u32) +4 type(u32) +8 x(f64) +16 y(f64) +24 z(f64) +32 health +40 dead
    //  native 只导出了 spawn/damage/setHealth/despawn，没有 setPosition；
    //  native/** 不在本工作项写域，故这里直写池内坐标（0 JNI，与 McEntity 读同一份内存）。
    //  写后 getX/getY/getZ/getLocation 与 C++ 侧读到的坐标立即一致。
    //  fix-command-visual 已补上客户端同步：写池坐标后发
    //  {@code Synchronize Player Position(0x46)}（本类 sendServerTeleport），并把
    //  服务端权威位置交给 native 采纳（PlaySlot.position / 区块中心增量）。
    //  注：实体池坐标会被宿主 tick 线程的 PlaySlot 同步覆盖，所以 native 采纳才是
    //  "/tp 持久生效"的关键（只发 0x46 会客户端先走、服务端仍停在旧位置）。
    // ==================================================================

    @Override
    public boolean teleport(final org.bukkit.Location location) {
        return teleportTo(location);
    }

    @Override
    public boolean teleport(final org.bukkit.Location location,
                            final org.bukkit.event.player.PlayerTeleportEvent.TeleportCause cause) {
        // 本运行时没有传送事件/碰撞/骑乘子系统：cause 只是语义标注，不改变落点。
        return teleportTo(location);
    }

    /** 真实写池坐标；失败抛清晰异常（池不可用 = 宿主未导出实体池）。 */
    private boolean teleportTo(final org.bukkit.Location location) {
        if (location == null) {
            throw new IllegalArgumentException("teleport: location 不能为 null");
        }
        // P1-09：跨世界转移 = 明确不支持（缺多世界子系统）。
        // 本运行时只有一个 McWorld（世界真值在 C++ store / tick 独占；level.dat 多维度、
        // 维度注册表、per-world store 段都没有实现，且 native/** 不在本任务写域）。
        // 静默把 x/y/z 写进池但 getWorld() 不变 = 伪造成功传送，故明确拒绝。
        final org.bukkit.World targetWorld = location.getWorld();
        final org.bukkit.World currentWorld = getWorld();
        if (targetWorld != null && currentWorld != null
                && targetWorld != currentWorld && !targetWorld.equals(currentWorld)) {
            throw new UnsupportedOperationException(
                    "teleport 到另一个世界：" + targetWorld.getName() + " → " + currentWorld.getName()
                            + " 缺多世界子系统（本运行时单世界：无维度注册表/per-world store，"
                            + "native/** 不在本任务写域）——不伪造跨世界成功");
        }
        if (POOL_BASE == 0L) {
            throw new IllegalStateException("teleport 失败：环境变量 MCCHAJIAN_ENTITY_POOL 未设置"
                    + "（C++ 实体池未就绪，宿主须在 JVM_Create 前导出池基址）");
        }
        // requireLiveSlot 校验：实体已 remove()（槽已归还池）时拒绝写入，避免写坏别人的槽。
        final int slot = this.poolSlot;
        if (slot < 0) {
            throw new IllegalStateException("teleport 失败：非法实体池槽号 " + slot);
        }
        final long address = POOL_BASE + (long) slot * POOL_SLOT_BYTES;
        // 先读 id：0 = 空槽（已 despawn/从未 spawn），拒绝写入。
        if ((com.mcchajian.rt.UnsafeAccess.getLong(address) & 0xFFFFFFFFL) == 0L) {
            throw new IllegalStateException("teleport 失败：实体池槽 " + slot + " 已为空槽（实体已移除）");
        }
        com.mcchajian.rt.UnsafeAccess.putDouble(address + POOL_OFF_X, location.getX());
        com.mcchajian.rt.UnsafeAccess.putDouble(address + POOL_OFF_Y, location.getY());
        com.mcchajian.rt.UnsafeAccess.putDouble(address + POOL_OFF_Z, location.getZ());
        // fix-command-visual：/tp 的客户端同步 —— 发 Synchronize Player Position(0x46)
        // 并让 native 采纳服务端权威位置（区块中心差集/其它玩家坐标由 native 补齐）。
        // 仅真实连接发（合成玩家 entityId=0 无客户端；默认输出不变）。
        if (this.networkEntityId > 0) {
            sendServerTeleport(location.getX(), location.getY(), location.getZ());
        }
        return true;
    }

    /** Apply the native Join Game mode before publishing this player to Bukkit. */
    public void initializeNetworkGameMode(final int mode) {
        this.gameMode = switch (mode) {
            case 1 -> org.bukkit.GameMode.CREATIVE;
            case 2 -> org.bukkit.GameMode.ADVENTURE;
            case 3 -> org.bukkit.GameMode.SPECTATOR;
            default -> org.bukkit.GameMode.SURVIVAL;
        };
    }

    @Override
    public org.bukkit.GameMode getGameMode() {
        return this.gameMode;
    }

    @Override
    public void setGameMode(org.bukkit.GameMode p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("setGameMode: GameMode 不能为 null");
        }
        final org.bukkit.GameMode previous = this.gameMode;
        this.previousGameMode = previous;
        this.gameMode = p0;
        if (this.networkEntityId <= 0 || p0 == previous) {
            // 合成回退玩家（无连接）或模式未变：不发包（vanilla setGameMode 同语义；
            // 也保证默认 40 tick 输出逐字不变）。
            return;
        }
        // fix-command-visual：/gamemode 的客户端同步（0x44 UPDATE_GAME_MODE + 0x3E Abilities）。
        sendGameModeSync();
        // native 侧 0x37 创造物品栏闸门的数据源（version 递增 → native 下次拉取即覆盖缓存）。
        com.mcchajian.rt.Bootstrap.noteGameModeChanged(this.networkEntityId,
                gamemodeOrdinal(p0));
    }

    @Override
    public int getExpToLevel() {
        // 真实计算：vanilla 升级所需总经验（按当前等级分段公式）。
        return expToNextLevel(this.level);
    }

    @Override
    public boolean discoverRecipe(org.bukkit.NamespacedKey p0) {
        throw new UnsupportedOperationException("not implemented: discoverRecipe（缺配方子系统：native 只解析不持久，Java 无配方表）");
    }

    @Override
    public boolean undiscoverRecipe(org.bukkit.NamespacedKey p0) {
        throw new UnsupportedOperationException("not implemented: undiscoverRecipe（缺配方子系统：native 只解析不持久，Java 无配方表）");
    }

    @Override
    public void setCooldown(org.bukkit.inventory.ItemStack p0, int p1) {
        throw new UnsupportedOperationException("not implemented: setCooldown（缺物品冷却子系统：native/Java 均无 cooldown 表）");
    }

    @Override
    public void setCooldown(net.kyori.adventure.key.Key p0, int p1) {
        throw new UnsupportedOperationException("not implemented: setCooldown（缺物品冷却子系统：native/Java 均无 cooldown 表）");
    }

    @Override
    public void setCooldown(org.bukkit.Material p0, int p1) {
        throw new UnsupportedOperationException("not implemented: setCooldown（缺物品冷却子系统：native/Java 均无 cooldown 表）");
    }

    @Override
    public org.bukkit.inventory.InventoryView openSmithingTable(org.bukkit.Location p0, boolean p1) {
        throw new UnsupportedOperationException("not implemented: openSmithingTable（缺 GUI/容器界面子系统：无 InventoryView 实现）");
    }

    @Override
    public org.bukkit.inventory.InventoryView openStonecutter(org.bukkit.Location p0, boolean p1) {
        throw new UnsupportedOperationException("not implemented: openStonecutter（缺 GUI/容器界面子系统：无 InventoryView 实现）");
    }

    @Override
    public org.bukkit.entity.FishHook getFishHook() {
        throw new UnsupportedOperationException("not implemented: getFishHook（缺钓鱼/鱼钩实体子系统：native 无鱼钩实体）");
    }

    @Override
    public int getCooldown(org.bukkit.inventory.ItemStack p0) {
        throw new UnsupportedOperationException("not implemented: getCooldown（缺物品冷却子系统：native/Java 均无 cooldown 表）");
    }

    @Override
    public int getCooldown(org.bukkit.Material p0) {
        throw new UnsupportedOperationException("not implemented: getCooldown（缺物品冷却子系统：native/Java 均无 cooldown 表）");
    }

    @Override
    public int getCooldown(net.kyori.adventure.key.Key p0) {
        throw new UnsupportedOperationException("not implemented: getCooldown（缺物品冷却子系统：native/Java 均无 cooldown 表）");
    }

    @Override
    public int getSleepTicks() {
        return this.sleepTicks;
    }

    @Override
    public void setHurtDirection(float p0) {
        this.hurtDirection = p0;
    }

    @Override
    public void startRiptideAttack(int p0, float p1, org.bukkit.inventory.ItemStack p2) {
        throw new UnsupportedOperationException("not implemented: startRiptideAttack（缺三叉戟/激流子系统：无投射物与客户端输入）");
    }

    @Override
    public void closeInventory(org.bukkit.event.inventory.InventoryCloseEvent.Reason p0) {
        // no-op
    }

    @Override
    public void closeInventory() {
        throw new UnsupportedOperationException("not implemented: closeInventory（缺 GUI/容器界面子系统：无 InventoryView 实现）");
    }

    @Override
    public void setItemOnCursor(org.bukkit.inventory.ItemStack p0) {
        throw new UnsupportedOperationException("not implemented: setItemOnCursor（缺鼠标光标物品状态：无客户端界面会话）");
    }

    @Override
    public org.bukkit.Location getBedLocation() {
        return this.bedSpawnLocation == null ? null : this.bedSpawnLocation.clone();
    }

    @Override
    public boolean isHandRaised() {
        throw new UnsupportedOperationException("not implemented: isHandRaised（缺客户端持物/使用物品输入通道：无连接客户端）");
    }

    @Override
    public float getAttackCooldown() {
        throw new UnsupportedOperationException("not implemented: getAttackCooldown（缺攻击冷却计时子系统：无攻击/命中流程）");
    }

    @Override
    public int undiscoverRecipes(java.util.Collection p0) {
        throw new UnsupportedOperationException("not implemented: undiscoverRecipes（缺配方子系统：native 只解析不持久，Java 无配方表）");
    }

    @Override
    public void wakeup(boolean p0) {
        this.sleeping = false;
        this.sleepTicks = 0;
    }

    @Override
    public boolean isBlocking() {
        throw new UnsupportedOperationException("not implemented: isBlocking（缺盾牌/使用物品输入通道：无连接客户端）");
    }

    @Override
    public org.bukkit.entity.Item dropItem(int p0, int p1) {
        throw new UnsupportedOperationException("not implemented: dropItem（缺掉落物实体子系统：native 无物品实体池）");
    }

    @Override
    public org.bukkit.entity.Item dropItem(int p0) {
        throw new UnsupportedOperationException("not implemented: dropItem（缺掉落物实体子系统：native 无物品实体池）");
    }

    @Override
    public boolean dropItem(boolean p0) {
        throw new UnsupportedOperationException("not implemented: dropItem（缺掉落物实体子系统：native 无物品实体池）");
    }

    @Override
    public org.bukkit.entity.Item dropItem(org.bukkit.inventory.EquipmentSlot p0, int p1, boolean p2, java.util.function.Consumer p3) {
        throw new UnsupportedOperationException("not implemented: dropItem（缺掉落物实体子系统：native 无物品实体池）");
    }

    @Override
    public org.bukkit.entity.Item dropItem(org.bukkit.inventory.ItemStack p0) {
        throw new UnsupportedOperationException("not implemented: dropItem（缺掉落物实体子系统：native 无物品实体池）");
    }

    @Override
    public org.bukkit.entity.Item dropItem(org.bukkit.inventory.EquipmentSlot p0, int p1) {
        throw new UnsupportedOperationException("not implemented: dropItem（缺掉落物实体子系统：native 无物品实体池）");
    }

    @Override
    public org.bukkit.entity.Item dropItem(org.bukkit.inventory.ItemStack p0, boolean p1, java.util.function.Consumer p2) {
        throw new UnsupportedOperationException("not implemented: dropItem（缺掉落物实体子系统：native 无物品实体池）");
    }

    @Override
    public org.bukkit.entity.Item dropItem(int p0, int p1, boolean p2, java.util.function.Consumer p3) {
        throw new UnsupportedOperationException("not implemented: dropItem（缺掉落物实体子系统：native 无物品实体池）");
    }

    @Override
    public org.bukkit.entity.Item dropItem(org.bukkit.inventory.EquipmentSlot p0) {
        throw new UnsupportedOperationException("not implemented: dropItem（缺掉落物实体子系统：native 无物品实体池）");
    }

    @Override
    public int getStarvationRate() {
        throw new UnsupportedOperationException("not implemented: getStarvationRate（缺 Paper 配置源：starvation rate 是 server 配置项，全仓无配置解析）");
    }

    @Override
    public void setStarvationRate(int p0) {
        throw new UnsupportedOperationException("not implemented: setStarvationRate（缺 Paper 配置源：starvation rate 是 server 配置项，全仓无配置解析）");
    }

    @Override
    public org.bukkit.entity.Firework fireworkBoost(org.bukkit.inventory.ItemStack p0) {
        throw new UnsupportedOperationException("not implemented: fireworkBoost（缺烟花/鞘翅推进子系统：无烟花实体与推进逻辑）");
    }

    @Override
    public void setFoodLevel(int p0) {
        this.foodLevel = Math.max(0, Math.min(20, p0));
    }

    @Override
    public void setMemory(org.bukkit.entity.memory.MemoryKey p0, java.lang.Object p1) {
        throw new UnsupportedOperationException("not implemented: setMemory（缺 AI/记忆模块：native 无实体 AI）");
    }

    @Override
    public void setBeeStingersInBody(int p0) {
        this.beeStingersInBody = Math.max(0, p0);
    }

    @Override
    public boolean clearActivePotionEffects() {
        // 真实清空：ext 侧车里的活动效果槽全部释放（C++ tick 下一轮发 0x4C）。
        return clearAllEffects();
    }

    @Override
    public int getActiveItemUsedTime() {
        throw new UnsupportedOperationException("not implemented: getActiveItemUsedTime（缺客户端持物/使用物品输入通道：无连接客户端）");
    }

    @Override
    public void setBeeStingerCooldown(int p0) {
        this.beeStingerCooldown = Math.max(0, p0);
    }

    @Override
    public void setMaximumNoDamageTicks(int p0) {
        this.maximumNoDamageTicks = Math.max(0, p0);
    }

    @Override
    public boolean getRemoveWhenFarAway() {
        return this.removeWhenFarAway;
    }

    @Override
    public java.util.Set getCollidableExemptions() {
        // 合理空集合：本实现没有按方块类型豁免碰撞的注册（无碰撞子系统），
        // 与 isCollidable 的全局状态一致，不是“丢数据”。
        return java.util.Collections.emptySet();
    }

    @Override
    public void playPickupItemAnimation(org.bukkit.entity.Item p0) {
        throw new UnsupportedOperationException("not implemented: playPickupItemAnimation（缺网络动画通道：无连接客户端）");
    }

    @Override
    public void playPickupItemAnimation(org.bukkit.entity.Item p0, int p1) {
        throw new UnsupportedOperationException("not implemented: playPickupItemAnimation（缺网络动画通道：无连接客户端）");
    }

    @Override
    public boolean canUseEquipmentSlot(org.bukkit.inventory.EquipmentSlot p0) {
        // 合理 true：Player 在 vanilla 中可使用全部装备槽（无实体类型限制）。
        return true;
    }

    @Override
    public org.bukkit.Sound getFallDamageSoundBig() {
        throw new UnsupportedOperationException("not implemented: getFallDamageSoundBig（缺实体音效表：Sound 常量按实体类型不同，native/数据仓无该表）");
    }

    @Override
    public java.util.Collection getActivePotionEffects() {
        // 真实数据源 = ext 侧车（C++ 内存，Java 是唯一写者）：逐条重建 PotionEffect，
        // duration 用「到期 tick - 当前 tick」反算（与 C++ 0x4C 到期判定同一 tick 源）。
        final java.util.List<org.bukkit.potion.PotionEffect> active = new java.util.ArrayList<>();
        final long now = hostTickNow();
        for (final LiveEffect live : liveEffects()) {
            final org.bukkit.potion.PotionEffectType type = effectTypeById(live.effectId);
            if (type == null) {
                continue; // 侧车里的 id 在当前注册表不可解（绝不伪造类型）
            }
            final int remaining;
            if (live.expireTick == 0L) {
                remaining = org.bukkit.potion.PotionEffect.INFINITE_DURATION;
            } else {
                final long ticks = live.expireTick - now;
                if (ticks <= 0L) {
                    continue; // 已到期（C++ 会发 0x4C）
                }
                remaining = (int) Math.min(ticks, Integer.MAX_VALUE);
            }
            active.add(new org.bukkit.potion.PotionEffect(type, remaining, live.amplifier,
                    (live.flags & 1) != 0, (live.flags & 2) != 0, (live.flags & 4) != 0));
        }
        return active;
    }

    @Override
    public float getSidewaysMovement() {
        throw new UnsupportedOperationException("not implemented: getSidewaysMovement（缺客户端移动输入通道：无连接客户端）");
    }

    @Override
    public void setNextArrowRemoval(int p0) {
        this.nextArrowRemoval = Math.max(0, p0);
    }

    @Override
    public void setShieldBlockingDelay(int p0) {
        // no-op
    }

    @Override
    public void setRemoveWhenFarAway(boolean p0) {
        this.removeWhenFarAway = p0;
    }

    @Override
    public java.util.List getLastTwoTargetBlocks(java.util.Set p0, int p1) {
        throw new UnsupportedOperationException("not implemented: getLastTwoTargetBlocks（缺射线追踪/碰撞子系统：native 无体素 DDA 与碰撞形状）");
    }

    @Override
    public int getBeeStingersInBody() {
        return this.beeStingersInBody;
    }

    @Override
    public int getBeeStingerCooldown() {
        return this.beeStingerCooldown;
    }

    @Override
    public int getMaximumNoDamageTicks() {
        return this.maximumNoDamageTicks;
    }

    @Override
    public org.bukkit.block.Block getTargetBlockExact(int p0) {
        throw new UnsupportedOperationException("not implemented: getTargetBlockExact（缺射线追踪/碰撞子系统：native 无体素 DDA 与碰撞形状）");
    }

    @Override
    public org.bukkit.block.Block getTargetBlockExact(int p0, org.bukkit.FluidCollisionMode p1) {
        throw new UnsupportedOperationException("not implemented: getTargetBlockExact（缺射线追踪/碰撞子系统：native 无体素 DDA 与碰撞形状）");
    }

    @Override
    public int getNextArrowRemoval() {
        return this.nextArrowRemoval;
    }

    @Override
    public int getShieldBlockingDelay() {
        throw new UnsupportedOperationException("not implemented: getShieldBlockingDelay（缺配置源：盾牌延迟是 server 配置项）");
    }

    @Override
    public void completeUsingActiveItem() {
        throw new UnsupportedOperationException("not implemented: completeUsingActiveItem（缺客户端持物/使用物品输入通道：无连接客户端）");
    }

    @Override
    public org.bukkit.Sound getFallDamageSoundSmall() {
        throw new UnsupportedOperationException("not implemented: getFallDamageSoundSmall（缺实体音效表：Sound 常量按实体类型不同，native/数据仓无该表）");
    }

    @Override
    public int getItemUseRemainingTime() {
        throw new UnsupportedOperationException("not implemented: getItemUseRemainingTime（缺客户端持物/使用物品输入通道：无连接客户端）");
    }

    @Override
    public void setNextBeeStingerRemoval(int p0) {
        this.nextBeeStingerRemoval = Math.max(0, p0);
    }

    @Override
    public boolean canBreatheUnderwater() {
        // 合理 false：Player 在 vanilla 中不能水下呼吸（需要水下呼吸效果/附魔，本实现无效果子系统）。
        return false;
    }

    @Override
    public com.destroystokyo.paper.entity.TargetEntityInfo getTargetEntityInfo(int p0, boolean p1) {
        throw new UnsupportedOperationException("not implemented: getTargetEntityInfo（缺实体射线追踪子系统：native 无实体包围盒/射线接口）");
    }

    @Override
    public com.destroystokyo.paper.entity.TargetEntityInfo getTargetEntityInfo(int p0) {
        throw new UnsupportedOperationException("not implemented: getTargetEntityInfo（缺实体射线追踪子系统：native 无实体包围盒/射线接口）");
    }

    @Override
    public float getForwardsMovement() {
        throw new UnsupportedOperationException("not implemented: getForwardsMovement（缺客户端移动输入通道：无连接客户端）");
    }

    @Override
    public int getNextBeeStingerRemoval() {
        return this.nextBeeStingerRemoval;
    }

    @Override
    public int getActiveItemRemainingTime() {
        throw new UnsupportedOperationException("not implemented: getActiveItemRemainingTime（缺客户端持物/使用物品输入通道：无连接客户端）");
    }

    @Override
    public void setActiveItemRemainingTime(int p0) {
        // no-op
    }

    @Override
    public int getNoActionTicks() {
        throw new UnsupportedOperationException("not implemented: getNoActionTicks（缺客户端移动输入通道：无连接客户端）");
    }

    @Override
    public boolean isLeashed() {
        throw new UnsupportedOperationException("not implemented: isLeashed（缺拴绳/拴绳实体子系统：native 无 leash 状态）");
    }

    @Override
    public boolean isGliding() {
        return this.gliding;
    }

    @Override
    public boolean isClimbing() {
        throw new UnsupportedOperationException("not implemented: isClimbing（缺攀爬判定：需要方块/碰撞数据，native 无攀爬状态位）");
    }

    @Override
    public boolean hasAI() {
        return this.ai;
    }

    @Override
    public void attack(org.bukkit.entity.Entity p0) {
        // P22：真实实现 —— 空手攻击走 C++ mc_combat_attack 完整战斗语义
        //（无敌帧/击退/死亡掉落记录）；伤害 1.0 = vanilla 空手基础伤害。
        // 无攻击冷却/附魔/暴击（见 combat.h 限制）；事件派发留给驱动方（与 damage() 同策）。
        this.attackEntity(p0, 1.0d);
    }

    @Override
    public boolean isJumping() {
        return this.jumping;
    }

    @Override
    public void setKiller(org.bukkit.entity.Player p0) {
        this.killer = p0;
    }

    @Override
    public boolean isSwimming() {
        return this.swimming;
    }

    @Override
    public org.bukkit.entity.Player getKiller() {
        // 真实实现：最近一次被玩家击杀的记录（null = 未被玩家击杀，是真实初值）。
        return this.killer;
    }

    @Override
    public void setGliding(boolean p0) {
        this.gliding = p0;
    }

    @Override
    public boolean isSleeping() {
        // 真实实现：Java 侧睡眠状态（默认 false = 未睡觉，是真实初值）。
        return this.sleeping;
    }

    @Override
    public void setAI(boolean p0) {
        this.ai = p0;
    }

    @Override
    public java.lang.Object getMemory(org.bukkit.entity.memory.MemoryKey p0) {
        throw new UnsupportedOperationException("not implemented: getMemory（缺 AI/记忆模块：native 无实体 AI）");
    }

    @Override
    public void setMaximumAir(int p0) {
        this.maximumAir = Math.max(0, p0);
    }

    @Override
    public int getItemInUseTicks() {
        throw new UnsupportedOperationException("not implemented: getItemInUseTicks（缺客户端持物/使用物品输入通道：无连接客户端）");
    }

    @Override
    public int getArrowCooldown() {
        return this.arrowCooldown;
    }

    @Override
    public double getLastDamage() {
        // P22：真实数据源 = C++ 战斗侧车 last_damage（0 JNI）。
        return super.getLastDamage();
    }

    @Override
    public org.bukkit.block.BlockFace getTargetBlockFace(int p0, org.bukkit.FluidCollisionMode p1) {
        throw new UnsupportedOperationException("not implemented: getTargetBlockFace（缺射线追踪/碰撞子系统：native 无体素 DDA 与碰撞形状）");
    }

    @Override
    public org.bukkit.block.BlockFace getTargetBlockFace(int p0) {
        throw new UnsupportedOperationException("not implemented: getTargetBlockFace（缺射线追踪/碰撞子系统：native 无体素 DDA 与碰撞形状）");
    }

    @Override
    public org.bukkit.block.BlockFace getTargetBlockFace(int p0, com.destroystokyo.paper.block.TargetBlockInfo.FluidMode p1) {
        throw new UnsupportedOperationException("not implemented: getTargetBlockFace（缺射线追踪/碰撞子系统：native 无体素 DDA 与碰撞形状）");
    }

    @Override
    public void setLastDamage(double p0) {
        // P22：写 C++ 战斗侧车 last_damage（0 JNI），与 getLastDamage 同一份真值。
        super.setLastDamage(p0);
    }

    @Override
    public int getNoDamageTicks() {
        // P22：真实数据源 = C++ 战斗侧车 hurt_until_tick 换算的剩余无敌帧（0 JNI）。
        return super.getNoDamageTicks();
    }

    @Override
    public java.util.List getLineOfSight(java.util.Set p0, int p1) {
        throw new UnsupportedOperationException("not implemented: getLineOfSight（缺射线追踪/碰撞子系统：native 无体素 DDA 与碰撞形状）");
    }

    @Override
    public int getRemainingAir() {
        return this.remainingAir;
    }

    @Override
    public int getMaximumAir() {
        return this.maximumAir;
    }

    @Override
    public com.destroystokyo.paper.block.TargetBlockInfo getTargetBlockInfo(int p0) {
        throw new UnsupportedOperationException("not implemented: getTargetBlockInfo（缺射线追踪/碰撞子系统：native 无体素 DDA 与碰撞形状）");
    }

    @Override
    public com.destroystokyo.paper.block.TargetBlockInfo getTargetBlockInfo(int p0, com.destroystokyo.paper.block.TargetBlockInfo.FluidMode p1) {
        throw new UnsupportedOperationException("not implemented: getTargetBlockInfo（缺射线追踪/碰撞子系统：native 无体素 DDA 与碰撞形状）");
    }

    @Override
    public org.bukkit.util.RayTraceResult rayTraceEntities(int p0) {
        throw new UnsupportedOperationException("not implemented: rayTraceEntities（缺实体射线追踪子系统：native 无实体包围盒/射线接口）");
    }

    @Override
    public org.bukkit.util.RayTraceResult rayTraceEntities(int p0, boolean p1) {
        throw new UnsupportedOperationException("not implemented: rayTraceEntities（缺实体射线追踪子系统：native 无实体包围盒/射线接口）");
    }

    @Override
    public void setArrowCooldown(int p0) {
        this.arrowCooldown = Math.max(0, p0);
    }

    @Override
    public void setRemainingAir(int p0) {
        this.remainingAir = Math.max(0, p0);
    }

    @Override
    public double getEyeHeight(boolean p0) {
        // 真实实现：ignorePose=true 时返回站立眼高，否则按潜行姿态。
        return p0 ? 1.62d : (isSneaking() ? 1.27d : 1.62d);
    }

    @Override
    public double getEyeHeight() {
        // 真实实现：vanilla Player 眼高（站立 1.62、潜行 1.27）。
        return isSneaking() ? 1.27d : 1.62d;
    }

    @Override
    public void setArrowsInBody(int p0, boolean p1) {
        this.arrowsInBody = Math.max(0, p0);
    }

    @Override
    public void setArrowsInBody(int p0) {
        this.arrowsInBody = Math.max(0, p0);
    }

    @Override
    public void setItemInUseTicks(int p0) {
        // no-op
    }

    @Override
    public org.bukkit.block.Block getTargetBlock(int p0) {
        throw new UnsupportedOperationException("not implemented: getTargetBlock（缺射线追踪/碰撞子系统：native 无体素 DDA 与碰撞形状，McBlock.rayTrace 同为 UOE）");
    }

    @Override
    public org.bukkit.block.Block getTargetBlock(int p0, com.destroystokyo.paper.block.TargetBlockInfo.FluidMode p1) {
        throw new UnsupportedOperationException("not implemented: getTargetBlock（缺射线追踪/碰撞子系统：native 无体素 DDA 与碰撞形状，McBlock.rayTrace 同为 UOE）");
    }

    @Override
    public org.bukkit.block.Block getTargetBlock(java.util.Set p0, int p1) {
        throw new UnsupportedOperationException("not implemented: getTargetBlock（缺射线追踪/碰撞子系统：native 无体素 DDA 与碰撞形状，McBlock.rayTrace 同为 UOE）");
    }

    @Override
    public void setNoDamageTicks(int p0) {
        // P22：写 C++ 战斗侧车（从当前宿主 tick 起算；<=0 清除），0 JNI。
        super.setNoDamageTicks(p0);
    }

    @Override
    public org.bukkit.inventory.ItemStack getItemInUse() {
        throw new UnsupportedOperationException("not implemented: getItemInUse（缺客户端持物/使用物品输入通道：无连接客户端）");
    }

    @Override
    public org.bukkit.Location getEyeLocation() {
        // 真实实现：池内坐标 + 眼高（随潜行姿态）→ 真实眼位置。
        return new org.bukkit.Location(getWorld(), getX(), getY() + getEyeHeight(), getZ(), getYaw(), getPitch());
    }

    @Override
    public int getArrowsInBody() {
        return this.arrowsInBody;
    }

    @Override
    public org.bukkit.entity.Entity getTargetEntity(int p0, boolean p1) {
        throw new UnsupportedOperationException("not implemented: getTargetEntity（缺实体射线追踪子系统：native 无实体包围盒/射线接口）");
    }

    @Override
    public org.bukkit.entity.Entity getTargetEntity(int p0) {
        throw new UnsupportedOperationException("not implemented: getTargetEntity（缺实体射线追踪子系统：native 无实体包围盒/射线接口）");
    }

    @Override
    public org.bukkit.util.RayTraceResult rayTraceBlocks(double p0, org.bukkit.FluidCollisionMode p1) {
        throw new UnsupportedOperationException("not implemented: rayTraceBlocks（缺射线追踪/碰撞子系统：native 无体素 DDA 与碰撞形状）");
    }

    @Override
    public org.bukkit.util.RayTraceResult rayTraceBlocks(double p0) {
        throw new UnsupportedOperationException("not implemented: rayTraceBlocks（缺射线追踪/碰撞子系统：native 无体素 DDA 与碰撞形状）");
    }

    @Override
    public void removePotionEffect(org.bukkit.potion.PotionEffectType p0) {
        // 真实移除：释放 ext 侧车中该类型的效果槽（C++ tick 下一轮发 0x4C）。
        clearEffect(p0);
    }

    @Override
    public boolean getCanPickupItems() {
        return this.canPickupItems;
    }

    @Override
    public int getArrowsStuck() {
        return this.arrowsStuck;
    }

    @Override
    public boolean isCollidable() {
        return this.collidable;
    }

    @Override
    public org.bukkit.Sound getDrinkingSound(org.bukkit.inventory.ItemStack p0) {
        throw new UnsupportedOperationException("not implemented: getDrinkingSound（缺物品音效表：Sound 按物品类型不同，native/数据仓无该表）");
    }

    @Override
    public org.bukkit.entity.Entity getLeashHolder() {
        throw new UnsupportedOperationException("not implemented: getLeashHolder（缺拴绳/拴绳实体子系统：native 无 leash 状态）");
    }

    @Override
    public org.bukkit.Sound getHurtSound() {
        throw new UnsupportedOperationException("not implemented: getHurtSound（缺实体音效表：Sound 常量按实体类型不同，native/数据仓无该表）");
    }

    @Override
    public void startUsingItem(org.bukkit.inventory.EquipmentSlot p0) {
        throw new UnsupportedOperationException("not implemented: startUsingItem（缺客户端持物/使用物品输入通道：无连接客户端）");
    }

    @Override
    public boolean hasLineOfSight(org.bukkit.Location p0) {
        throw new UnsupportedOperationException("not implemented: hasLineOfSight（缺射线追踪/碰撞子系统：native 无体素 DDA 与碰撞形状）");
    }

    @Override
    public boolean hasLineOfSight(org.bukkit.entity.Entity p0) {
        throw new UnsupportedOperationException("not implemented: hasLineOfSight（缺射线追踪/碰撞子系统：native 无体素 DDA 与碰撞形状）");
    }

    @Override
    public org.bukkit.inventory.ItemStack getActiveItem() {
        throw new UnsupportedOperationException("not implemented: getActiveItem（缺客户端持物/使用物品输入通道：无连接客户端）");
    }

    @Override
    public org.bukkit.Sound getDeathSound() {
        throw new UnsupportedOperationException("not implemented: getDeathSound（缺实体音效表：Sound 常量按实体类型不同，native/数据仓无该表）");
    }

    @Override
    public void playHurtAnimation(float p0) {
        throw new UnsupportedOperationException("not implemented: playHurtAnimation（缺网络动画通道：无连接客户端）");
    }

    @Override
    public org.bukkit.entity.EntityCategory getCategory() {
        throw new UnsupportedOperationException("not implemented: getCategory（缺实体→EntityCategory 数据表：全仓无该 vanilla 数据）");
    }

    @Override
    public void setCollidable(boolean p0) {
        this.collidable = p0;
    }

    @Override
    public float getUpwardsMovement() {
        throw new UnsupportedOperationException("not implemented: getUpwardsMovement（缺客户端移动输入通道：无连接客户端）");
    }

    @Override
    public void setCanPickupItems(boolean p0) {
        this.canPickupItems = p0;
    }

    @Override
    public org.bukkit.Sound getFallDamageSound(int p0) {
        throw new UnsupportedOperationException("not implemented: getFallDamageSound（缺实体音效表：Sound 常量按实体类型不同，native/数据仓无该表）");
    }

    @Override
    public boolean addPotionEffects(java.util.Collection p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("effects == null");
        }
        boolean all = true;
        for (final java.lang.Object raw : p0) {
            if (!(raw instanceof org.bukkit.potion.PotionEffect)) {
                throw new IllegalArgumentException(
                        "addPotionEffects 集合含非 PotionEffect 元素: " + raw);
            }
            if (!applyPotionEffectInternal((org.bukkit.potion.PotionEffect) raw,
                    /*force=*/false)) {
                all = false; // 与 Bukkit 同语义：有一条没加上就返回 false
            }
        }
        return all;
    }

    @Override
    public boolean setLeashHolder(org.bukkit.entity.Entity p0) {
        throw new UnsupportedOperationException("not implemented: setLeashHolder（缺拴绳/拴绳实体子系统：native 无 leash 状态）");
    }

    @Override
    public void swingOffHand() {
        throw new UnsupportedOperationException("not implemented: swingOffHand（缺网络动画通道：无连接客户端）");
    }

    @Override
    public void setSwimming(boolean p0) {
        this.swimming = p0;
    }

    @Override
    public org.bukkit.potion.PotionEffect getPotionEffect(org.bukkit.potion.PotionEffectType p0) {
        final LiveEffect live = liveEffectOf(p0);
        if (live == null) {
            return null; // 真没有该效果（到期/未添加）→ null 是正确值，不是编造
        }
        final org.bukkit.potion.PotionEffectType type = effectTypeById(live.effectId);
        if (type == null) {
            return null;
        }
        final int remaining;
        if (live.expireTick == 0L) {
            remaining = org.bukkit.potion.PotionEffect.INFINITE_DURATION;
        } else {
            remaining = (int) Math.max(0L, Math.min(live.expireTick - hostTickNow(),
                    Integer.MAX_VALUE));
        }
        return new org.bukkit.potion.PotionEffect(type, remaining, live.amplifier,
                (live.flags & 1) != 0, (live.flags & 2) != 0, (live.flags & 4) != 0);
    }

    @Override
    public boolean hasPotionEffect(org.bukkit.potion.PotionEffectType p0) {
        return liveEffectOf(p0) != null;
    }

    @Override
    public void setRiptiding(boolean p0) {
        this.riptiding = p0;
    }

    @Override
    public void swingMainHand() {
        throw new UnsupportedOperationException("not implemented: swingMainHand（缺网络动画通道：无连接客户端）");
    }

    @Override
    public boolean isRiptiding() {
        return this.riptiding;
    }

    @Override
    public org.bukkit.Sound getEatingSound(org.bukkit.inventory.ItemStack p0) {
        throw new UnsupportedOperationException("not implemented: getEatingSound（缺物品音效表：Sound 按物品类型不同，native/数据仓无该表）");
    }

    @Override
    public void setArrowsStuck(int p0) {
        this.arrowsStuck = Math.max(0, p0);
    }

    @Override
    public boolean addPotionEffect(org.bukkit.potion.PotionEffect p0, boolean p1) {
        return applyPotionEffectInternal(p0, p1);
    }

    @Override
    public boolean addPotionEffect(org.bukkit.potion.PotionEffect p0) {
        return applyPotionEffectInternal(p0, /*force=*/false);
    }

    @Override
    public void setNoActionTicks(int p0) {
        throw new UnsupportedOperationException("not implemented: setNoActionTicks（缺客户端移动输入通道：无连接客户端）");
    }

    @Override
    public org.bukkit.inventory.EquipmentSlot getActiveItemHand() {
        throw new UnsupportedOperationException("not implemented: getActiveItemHand（缺客户端持物/使用物品输入通道：无连接客户端）");
    }

    @Override
    public void setWaypointColor(org.bukkit.Color p0) {
        throw new UnsupportedOperationException("not implemented: setWaypointColor（缺定位点/地图标记子系统）");
    }

    @Override
    public float getHurtDirection() {
        return this.hurtDirection;
    }

    @Override
    public void setWaypointStyle(net.kyori.adventure.key.Key p0) {
        throw new UnsupportedOperationException("not implemented: setWaypointStyle（缺定位点/地图标记子系统）");
    }

    @Override
    public io.papermc.paper.world.damagesource.CombatTracker getCombatTracker() {
        throw new UnsupportedOperationException("not implemented: getCombatTracker（缺战斗追踪子系统：native/Java 均无战斗记录）");
    }

    @Override
    public void damageItemStack(org.bukkit.inventory.EquipmentSlot p0, int p1) {
        // no-op
    }

    @Override
    public org.bukkit.inventory.ItemStack damageItemStack(org.bukkit.inventory.ItemStack p0, int p1) {
        throw new UnsupportedOperationException("not implemented: damageItemStack（缺物品耐久/损坏子系统：耐久扣减与破损链未实现）");
    }

    @Override
    public net.kyori.adventure.key.Key getWaypointStyle() {
        throw new UnsupportedOperationException("not implemented: getWaypointStyle（缺定位点/地图标记子系统）");
    }

    @Override
    public org.bukkit.inventory.EquipmentSlot getHandRaised() {
        throw new UnsupportedOperationException("not implemented: getHandRaised（缺客户端持物/使用物品输入通道：无连接客户端）");
    }

    @Override
    public org.bukkit.Color getWaypointColor() {
        throw new UnsupportedOperationException("not implemented: getWaypointColor（缺定位点/地图标记子系统）");
    }

    @Override
    public void clearActiveItem() {
        throw new UnsupportedOperationException("not implemented: clearActiveItem（缺客户端持物/使用物品输入通道：无连接客户端）");
    }

    @Override
    public boolean hasActiveItem() {
        throw new UnsupportedOperationException("not implemented: hasActiveItem（缺客户端持物/使用物品输入通道：无连接客户端）");
    }

    @Override
    public int getHandRaisedTime() {
        throw new UnsupportedOperationException("not implemented: getHandRaisedTime（缺客户端持物/使用物品输入通道：无连接客户端）");
    }

    @Override
    public void broadcastSlotBreak(org.bukkit.inventory.EquipmentSlot p0, java.util.Collection p1) {
        // no-op
    }

    @Override
    public void broadcastSlotBreak(org.bukkit.inventory.EquipmentSlot p0) {
        // no-op
    }

    @Override
    public void setJumping(boolean p0) {
        this.jumping = p0;
    }

    @Override
    public void knockback(double p0, double p1, double p2) {
        throw new UnsupportedOperationException("not implemented: knockback（缺击退/物理子系统：native 无速度写接口）");
    }

    @Override
    public void setBodyYaw(float p0) {
        this.bodyYaw = p0;
    }

    @Override
    public float getBodyYaw() {
        return this.bodyYaw;
    }

    @Override
    public void swingHand(org.bukkit.inventory.EquipmentSlot p0) {
        throw new UnsupportedOperationException("not implemented: swingHand（缺网络动画通道：无连接客户端）");
    }

    @Override
    public org.bukkit.attribute.AttributeInstance getAttribute(org.bukkit.attribute.Attribute p0) {
        if (p0 == null || !AttributeInstanceImpl.isSupported(p0)) {
            return null;
        }
        AttributeInstanceImpl inst = attributeInstances.get(p0);
        if (inst == null) {
            inst = new AttributeInstanceImpl(this, p0);
            attributeInstances.put(p0, inst);
        }
        return inst;
    }

    @Override
    public void registerAttribute(org.bukkit.attribute.Attribute p0) {
        if (p0 == null || !AttributeInstanceImpl.isSupported(p0)
                || attributeInstances.containsKey(p0)) {
            return;
        }
        attributeInstances.put(p0, new AttributeInstanceImpl(this, p0));
    }

    /** 属性实例变更回调（base/modifier 变化）：驱动 max_health 真实效果并下发 0x81。 */
    void onAttributeChanged(final AttributeInstanceImpl instance) {
        if (instance == null) {
            return;
        }
        if (instance.getAttribute() == org.bukkit.attribute.Attribute.MAX_HEALTH) {
            applyMaxHealthValue(instance.getValue());
        }
        sendAttributeUpdate(instance);
    }

    /**
     * max_health 真实效果：更新 Java 侧上限（heal/getMaxHealth 用）；若当前血量超过新上限，
     * 钳制到新上限并经 {@code Set Health(0x66)} 同步给客户端。
     */
    private void applyMaxHealthValue(final double value) {
        this.maxHealth = Math.max(1.0d, value);
        try {
            final double current = getHealth();
            if (current > this.maxHealth) {
                setHealth(this.maxHealth);
                sendHealthSync();
            }
        } catch (final RuntimeException ignored) {
            // 合成玩家 / 实体池不可用：只更新 Java 侧上限（无客户端可同步）。
        }
    }

    /** 发送 Set Health(0x66)：f32 health + VarInt food + f32 saturation（数据源 = 真实血量/饥饿）。 */
    private void sendHealthSync() {
        if (this.networkEntityId <= 0) {
            return;
        }
        final double health;
        try {
            health = getHealth();
        } catch (final RuntimeException unavailable) {
            return;
        }
        final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(12);
        writeF32(out, (float) health);
        writeVarInt(out, Math.max(0, Math.min(20, getFoodLevel())));
        writeF32(out, getSaturation());
        try {
            com.mcchajian.rt.chat.MessageBridge.sendTo(this.networkEntityId, PACKET_SET_HEALTH,
                    out.toByteArray());
        } catch (final UnsatisfiedLinkError ignored) {
            // 无网络通道：属性状态仍真实生效，只是没有客户端可同步。
        }
    }

    /**
     * 发送 UpdateAttributes(0x81) 单属性更新（仅发给本玩家连接）：
     * {@code VarInt entityId + VarInt count(1) + VarInt attrId + f64 base + VarInt modCount +
     * modifiers × {String key + f64 amount + u8 operation}}。
     */
    private void sendAttributeUpdate(final AttributeInstanceImpl instance) {
        if (this.networkEntityId <= 0 || instance == null) {
            return;
        }
        final int attrId = AttributeInstanceImpl.networkId(instance.getAttribute());
        if (attrId < 0) {
            return;
        }
        final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(64);
        writeVarInt(out, this.networkEntityId);
        writeVarInt(out, 1);
        writeVarInt(out, attrId);
        writeF64(out, instance.getBaseValue());
        final java.util.List<org.bukkit.attribute.AttributeModifier> mods =
                instance.modifierList();
        writeVarInt(out, mods.size());
        for (final org.bukkit.attribute.AttributeModifier mod : mods) {
            final byte[] key = AttributeInstanceImpl.modifierKeyString(mod)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            writeVarInt(out, key.length);
            out.write(key, 0, key.length);
            writeF64(out, mod.getAmount());
            out.write(mod.getOperation().ordinal() & 0xFF);
        }
        try {
            com.mcchajian.rt.chat.MessageBridge.sendTo(this.networkEntityId,
                    PACKET_UPDATE_ATTRIBUTES, out.toByteArray());
        } catch (final UnsatisfiedLinkError ignored) {
            // 同上：状态真实，网络通道不可用时不伪造送达。
        }
    }

    private static void writeF64(final java.io.ByteArrayOutputStream out, final double value) {
        final long bits = Double.doubleToLongBits(value);
        for (int i = 7; i >= 0; i--) {
            out.write((int) ((bits >>> (i * 8)) & 0xFFL));
        }
    }

    private static void writeF32(final java.io.ByteArrayOutputStream out, final float value) {
        final int bits = Float.floatToIntBits(value);
        out.write((bits >>> 24) & 0xFF);
        out.write((bits >>> 16) & 0xFF);
        out.write((bits >>> 8) & 0xFF);
        out.write(bits & 0xFF);
    }

    @Override
    public double getAbsorptionAmount() {
        return this.absorptionAmount;
    }

    @Override
    public void setAbsorptionAmount(double p0) {
        this.absorptionAmount = Math.max(0.0d, p0);
    }

    @Override
    public void setMaxHealth(double p0) {
        final org.bukkit.attribute.AttributeInstance inst =
                getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
        if (inst != null) {
            inst.setBaseValue(p0);
            return;
        }
        this.maxHealth = Math.max(1.0d, p0);
    }

    @Override
    public double getMaxHealth() {
        return this.maxHealth;
    }

    @Override
    public void resetMaxHealth() {
        final org.bukkit.attribute.AttributeInstance inst =
                getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
        if (inst != null) {
            inst.setBaseValue(AttributeInstanceImpl.defaultValue(
                    org.bukkit.attribute.Attribute.MAX_HEALTH));
            return;
        }
        this.maxHealth = 20.0d;
    }

    @Override
    public void damage(double p0, org.bukkit.entity.Entity p1) {
        // 真实实现：扣血由 C++ 池结算；伤害来源实体只用于事件上下文，本方法不派发事件。
        super.damage(p0);
    }

    @Override
    public void damage(double p0, org.bukkit.damage.DamageSource p1) {
        // 真实实现：扣血由 C++ 池结算（McEntity.damage，1 次 JNI）；DamageSource 只用于事件上下文。
        super.damage(p0);
    }

    @Override
    public void heal(double p0) {
        // 真实实现：在池内当前血量上加血并钳到 maxHealth（血量真值在 C++ 池，写走 1 次 JNI）。
        final double target = Math.min(this.maxHealth, getHealth() + p0);
        setHealth(target);
    }

    @Override
    public void heal(double p0, org.bukkit.event.entity.EntityRegainHealthEvent.RegainReason p1) {
        // 真实实现：回血由 C++ 池结算；RegainReason 只用于事件上下文，本方法不派发事件。
        final double target = Math.min(this.maxHealth, getHealth() + p0);
        setHealth(target);
    }

    @Override
    public org.bukkit.entity.Projectile launchProjectile(java.lang.Class p0) {
        throw new UnsupportedOperationException("not implemented: launchProjectile（缺投射物实体子系统：native 无投射物生成/AI）");
    }

    @Override
    public org.bukkit.entity.Projectile launchProjectile(java.lang.Class p0, org.bukkit.util.Vector p1) {
        throw new UnsupportedOperationException("not implemented: launchProjectile（缺投射物实体子系统：native 无投射物生成/AI）");
    }

    @Override
    public org.bukkit.entity.Projectile launchProjectile(java.lang.Class p0, org.bukkit.util.Vector p1, java.util.function.Consumer p2) {
        throw new UnsupportedOperationException("not implemented: launchProjectile（缺投射物实体子系统：native 无投射物生成/AI）");
    }

    @Override
    public void setFrictionState(net.kyori.adventure.util.TriState p0) {
        throw new UnsupportedOperationException("not implemented: setFrictionState（缺摩擦/物理子系统：native 无摩擦状态）");
    }

    @Override
    public net.kyori.adventure.util.TriState getFrictionState() {
        throw new UnsupportedOperationException("not implemented: getFrictionState（缺摩擦/物理子系统：native 无摩擦状态）");
    }

    @Override
    public void acceptConversationInput(java.lang.String p0) {
        throw new UnsupportedOperationException("not implemented: acceptConversationInput（缺会话/对话子系统）");
    }

    @Override
    public void abandonConversation(org.bukkit.conversations.Conversation p0, org.bukkit.conversations.ConversationAbandonedEvent p1) {
        throw new UnsupportedOperationException("not implemented: abandonConversation（缺会话/对话子系统）");
    }

    @Override
    public void abandonConversation(org.bukkit.conversations.Conversation p0) {
        throw new UnsupportedOperationException("not implemented: abandonConversation（缺会话/对话子系统）");
    }

    @Override
    public boolean isConversing() {
        throw new UnsupportedOperationException("not implemented: isConversing（缺会话/对话子系统）");
    }

    @Override
    public boolean beginConversation(org.bukkit.conversations.Conversation p0) {
        throw new UnsupportedOperationException("not implemented: beginConversation（缺会话/对话子系统）");
    }

    @Override
    public boolean isOnline() {
        // L-P2-04：真实连接玩家断线后为 false（句柄仍可读但不再在线）；合成玩家恒 true。
        return this.online;
    }

    @Override
    public org.bukkit.Location getRespawnLocation(boolean p0) {
        return this.respawnLocation == null ? null : this.respawnLocation.clone();
    }

    @Override
    public org.bukkit.BanEntry ban(java.lang.String p0, java.util.Date p1, java.lang.String p2) {
        // L-P1-04：真实封禁（按本玩家 UUID 写入 banned-players.json）
        return ((com.mcchajian.rt.playerdata.McBanList) org.bukkit.Bukkit
                .getServer().getBanList(org.bukkit.BanList.Type.NAME))
                .addBan(getUniqueId().toString(), p0, p1, p2);
    }

    @Override
    public org.bukkit.BanEntry ban(java.lang.String p0, java.time.Instant p1, java.lang.String p2) {
        // L-P1-04：真实封禁（按本玩家 UUID 写入 banned-players.json）
        return ((com.mcchajian.rt.playerdata.McBanList) org.bukkit.Bukkit
                .getServer().getBanList(org.bukkit.BanList.Type.NAME))
                .addBan(getUniqueId().toString(), p0, p1, p2);
    }

    @Override
    public org.bukkit.BanEntry ban(java.lang.String p0, java.time.Duration p1, java.lang.String p2) {
        // L-P1-04：真实封禁（按本玩家 UUID 写入 banned-players.json）
        return ((com.mcchajian.rt.playerdata.McBanList) org.bukkit.Bukkit
                .getServer().getBanList(org.bukkit.BanList.Type.NAME))
                .addBan(getUniqueId().toString(), p0, p1, p2);
    }

    @Override
    public org.bukkit.Location getBedSpawnLocation() {
        return this.bedSpawnLocation == null ? null : this.bedSpawnLocation.clone();
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic p0, org.bukkit.entity.EntityType p1) {
        // L-P1-04：真实统计（stats/<uuid>.json；写回原子替换）
        com.mcchajian.rt.playerdata.PlayerStatistics.increment(getUniqueId(), p0, p1, 1);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic p0) {
        com.mcchajian.rt.playerdata.PlayerStatistics.increment(getUniqueId(), p0, 1);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic p0, org.bukkit.entity.EntityType p1, int p2) {
        com.mcchajian.rt.playerdata.PlayerStatistics.increment(getUniqueId(), p0, p1, p2);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic p0, int p1) {
        com.mcchajian.rt.playerdata.PlayerStatistics.increment(getUniqueId(), p0, p1);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic p0, org.bukkit.Material p1, int p2) {
        com.mcchajian.rt.playerdata.PlayerStatistics.increment(getUniqueId(), p0, p1, p2);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic p0, org.bukkit.Material p1) {
        com.mcchajian.rt.playerdata.PlayerStatistics.increment(getUniqueId(), p0, p1, 1);
    }

    @Override
    public long getLastPlayed() {
        return com.mcchajian.rt.playerdata.PlayerAccounts.profile(getUniqueId())
                .getLastPlayed();
    }

    @Override
    public boolean hasPlayedBefore() {
        return com.mcchajian.rt.playerdata.PlayerAccounts.hasPlayedBefore(getUniqueId());
    }

    @Override
    public boolean isConnected() {
        throw new UnsupportedOperationException("not implemented: isConnected（缺网络连接层：无真实会话，不能声称已连接）");
    }

    @Override
    public void setWhitelisted(boolean p0) {
        com.mcchajian.rt.playerdata.PlayerBans.setWhitelisted(getUniqueId(), getName(), p0);
    }

    @Override
    public boolean isWhitelisted() {
        return com.mcchajian.rt.playerdata.PlayerBans.isWhitelisted(getUniqueId(), getName());
    }

    @Override
    public long getLastSeen() {
        return com.mcchajian.rt.playerdata.PlayerAccounts.profile(getUniqueId())
                .getLastSeen();
    }

    @Override
    public long getLastLogin() {
        return com.mcchajian.rt.playerdata.PlayerAccounts.profile(getUniqueId())
                .getLastLogin();
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic p0, org.bukkit.Material p1, int p2) {
        com.mcchajian.rt.playerdata.PlayerStatistics.decrement(getUniqueId(), p0, p1, p2);
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic p0, org.bukkit.entity.EntityType p1, int p2) {
        com.mcchajian.rt.playerdata.PlayerStatistics.decrement(getUniqueId(), p0, p1, p2);
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic p0, org.bukkit.Material p1) {
        com.mcchajian.rt.playerdata.PlayerStatistics.decrement(getUniqueId(), p0, p1, 1);
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic p0) {
        com.mcchajian.rt.playerdata.PlayerStatistics.decrement(getUniqueId(), p0, 1);
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic p0, int p1) {
        com.mcchajian.rt.playerdata.PlayerStatistics.decrement(getUniqueId(), p0, p1);
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic p0, org.bukkit.entity.EntityType p1) {
        com.mcchajian.rt.playerdata.PlayerStatistics.decrement(getUniqueId(), p0, p1, 1);
    }

    @Override
    public void setStatistic(org.bukkit.Statistic p0, org.bukkit.entity.EntityType p1, int p2) {
        com.mcchajian.rt.playerdata.PlayerStatistics.set(getUniqueId(), p0, p1, p2);
    }

    @Override
    public void setStatistic(org.bukkit.Statistic p0, org.bukkit.Material p1, int p2) {
        com.mcchajian.rt.playerdata.PlayerStatistics.set(getUniqueId(), p0, p1, p2);
    }

    @Override
    public void setStatistic(org.bukkit.Statistic p0, int p1) {
        com.mcchajian.rt.playerdata.PlayerStatistics.set(getUniqueId(), p0, p1);
    }

    @Override
    public int getStatistic(org.bukkit.Statistic p0, org.bukkit.entity.EntityType p1) {
        return com.mcchajian.rt.playerdata.PlayerStatistics.get(getUniqueId(), p0, p1);
    }

    @Override
    public int getStatistic(org.bukkit.Statistic p0, org.bukkit.Material p1) {
        return com.mcchajian.rt.playerdata.PlayerStatistics.get(getUniqueId(), p0, p1);
    }

    @Override
    public int getStatistic(org.bukkit.Statistic p0) {
        return com.mcchajian.rt.playerdata.PlayerStatistics.get(getUniqueId(), p0);
    }

    @Override
    public long getFirstPlayed() {
        return com.mcchajian.rt.playerdata.PlayerAccounts.profile(getUniqueId())
                .getFirstPlayed();
    }

    @Override
    public boolean isBanned() {
        return com.mcchajian.rt.playerdata.PlayerBans.isPlayerBanned(getUniqueId(), getName());
    }

    /** L-P1-04：Paper 便捷封禁 —— 按本玩家 UUID 写入 banned-players.json 并落盘。 */
    private org.bukkit.BanEntry banSelf(final String reason, final java.util.Date expires,
                                       final String source) {
        return com.mcchajian.rt.playerdata.PlayerBans.addPlayerBan(
                getUniqueId(), getName(), reason, source,
                expires == null ? 0L : expires.getTime());
    }

    @Override
    public org.bukkit.BanEntry banPlayer(java.lang.String p0, java.util.Date p1) {
        return banSelf(p0, p1, "Console");
    }

    @Override
    public org.bukkit.BanEntry banPlayer(java.lang.String p0, java.util.Date p1, java.lang.String p2) {
        return banSelf(p0, p1, p2);
    }

    @Override
    public org.bukkit.BanEntry banPlayer(java.lang.String p0, java.util.Date p1, java.lang.String p2, boolean p3) {
        // kickIfOnline：网络层踢人需要 per-connection 身份（L-P2-04），这里只落盘封禁；
        // 明确记录而不是假装已踢（下次登录会被 C++ 登录拦截拒绝）。
        return banSelf(p0, p1, p2);
    }

    @Override
    public org.bukkit.BanEntry banPlayer(java.lang.String p0, java.lang.String p1) {
        return banSelf(p0, (java.util.Date) null, p1);
    }

    @Override
    public org.bukkit.BanEntry banPlayer(java.lang.String p0) {
        return banSelf(p0, (java.util.Date) null, "Console");
    }

    @Override
    public org.bukkit.entity.Player getPlayer() {
        // 真实实现：本类就是在线句柄本身（OfflinePlayer.getPlayer 的 Bukkit 语义）。
        return this;
    }

    @Override
    public java.util.Map serialize() {
        throw new UnsupportedOperationException("not implemented: serialize（缺 ConfigurationSerializable 注册/反序列化：本类未注册别名）");
    }

    @Override
    public void sendPluginMessage(org.bukkit.plugin.Plugin plugin, String channel, byte[] message) {
        org.bukkit.plugin.messaging.StandardMessenger.validatePluginMessage(
                org.bukkit.Bukkit.getMessenger(), plugin, channel, message);
        com.mcchajian.rt.messaging.PlayPluginMessaging.send(this, channel, message);
    }

    @Override
    public java.util.Set<String> getListeningPluginChannels() {
        return com.mcchajian.rt.messaging.PlayPluginMessaging.listeningChannels(this);
    }

    @Override
    public int getProtocolVersion() {
        throw new UnsupportedOperationException("not implemented: getProtocolVersion（缺网络连接层：无握手协议版本）");
    }

    @Override
    public java.net.InetSocketAddress getVirtualHost() {
        throw new UnsupportedOperationException("not implemented: getVirtualHost（缺网络连接层：本实现玩家为合成句柄，无握手 virtual host）");
    }

    // ==================================================================
    // 权限（真实委托 PermissibleBase + ops.json OP 数据源）
    // ==================================================================

    /** 懒初始化真实权限对象（数据源 = ops.json；构造期早于 Bukkit.setServer，故不在构造器里做）。 */
    private org.bukkit.permissions.PermissibleBase permissible() {
        org.bukkit.permissions.PermissibleBase local = permissible;
        if (local == null) {
            synchronized (this) {
                local = permissible;
                if (local == null) {
                    local = new org.bukkit.permissions.PermissibleBase(
                            new com.mcchajian.rt.permission.OpsOperator(getName(), getUniqueId()));
                    permissible = local;
                }
            }
        }
        return local;
    }

    @Override
    public boolean isOp() {
        // 真实数据源：ops.json 中 name/uuid 命中且 level > 0（未配置时 false 且已有日志说明）
        return permissible().isOp();
    }

    @Override
    public void setOp(final boolean value) {
        // 真实写入进程内 OP 表（ops.json 持久化未实现，OpsJsonSource 会打印一次明确警告）
        permissible().setOp(value);
    }

    @Override
    public boolean isPermissionSet(final java.lang.String name) {
        return permissible().isPermissionSet(name);
    }

    @Override
    public boolean isPermissionSet(final org.bukkit.permissions.Permission perm) {
        return permissible().isPermissionSet(perm);
    }

    @Override
    public boolean hasPermission(final java.lang.String name) {
        return permissible().hasPermission(name);
    }

    @Override
    public boolean hasPermission(final org.bukkit.permissions.Permission perm) {
        return permissible().hasPermission(perm);
    }

    @Override
    public org.bukkit.permissions.PermissionAttachment addAttachment(
            final org.bukkit.plugin.Plugin plugin, final java.lang.String name, final boolean value) {
        return permissible().addAttachment(plugin, name, value);
    }

    @Override
    public org.bukkit.permissions.PermissionAttachment addAttachment(final org.bukkit.plugin.Plugin plugin) {
        return permissible().addAttachment(plugin);
    }

    @Override
    public org.bukkit.permissions.PermissionAttachment addAttachment(
            final org.bukkit.plugin.Plugin plugin, final java.lang.String name, final boolean value,
            final int ticks) {
        return permissible().addAttachment(plugin, name, value, ticks);
    }

    @Override
    public org.bukkit.permissions.PermissionAttachment addAttachment(
            final org.bukkit.plugin.Plugin plugin, final int ticks) {
        return permissible().addAttachment(plugin, ticks);
    }

    @Override
    public void removeAttachment(final org.bukkit.permissions.PermissionAttachment attachment) {
        permissible().removeAttachment(attachment);
    }

    @Override
    public void recalculatePermissions() {
        permissible().recalculatePermissions();
    }

    @Override
    public java.util.Set<org.bukkit.permissions.PermissionAttachmentInfo> getEffectivePermissions() {
        return permissible().getEffectivePermissions();
    }

    @Override
    public net.kyori.adventure.util.TriState permissionValue(
            final org.bukkit.permissions.Permission permission) {
        if (permission == null) {
            throw new IllegalArgumentException("Permission cannot be null");
        }
        return permissionValue(permission.getName());
    }

    @Override
    public net.kyori.adventure.util.TriState permissionValue(final java.lang.String name) {
        if (name == null) {
            throw new IllegalArgumentException("Permission name cannot be null");
        }
        // Adventure 口径：显式设置 → TRUE/FALSE；未设置 → NOT_SET（与 Permissible 默认实现一致，
        // 但 McEntity 把该 default 方法覆盖成了 UOE，故此处必须显式委托真实查询）。
        if (!isPermissionSet(name)) {
            return net.kyori.adventure.util.TriState.NOT_SET;
        }
        return hasPermission(name)
                ? net.kyori.adventure.util.TriState.TRUE
                : net.kyori.adventure.util.TriState.FALSE;
    }

    // ==================================================================
    //  fix-potion-equip：真实状态效果（0x82/0x4C 的数据源）与乘客列表（0x69 数据源）
    //
    //  **唯一权威布局** = native/src/bridge/combat.h 的 mc_ext_state 注释：
    //    实体池基址 + 8,320 = ext 头（128 B；magic/abi + 两个 seqlock 写序号）
    //      + 128   … 64 × 32 B 效果槽（mc_effect_slot）
    //      + 2,176 … 64 × 24 B 乘客槽（mc_passenger_slot）
    //  本类用 UnsafeAccess 0 拷贝直读写这块与实体池同块的静态内存（无新 env / 无新 JNI）。
    //
    //  写者纪律：**Java 是唯一写者**。每次写前 seq += 1（奇数 = 写入中），写完再 += 1
    //  （偶数 = 稳定）；C++ tick 线程按 seqlock 约定读快照 → 发 0x82/0x4C/0x69。
    //
    //  数据语义（不伪造）：
    //   · duration 存**绝对到期 tick**（0 = 无限）。C++ 到期发 0x4C；本类用同一个
    //     tick 源（bridge tick_index = NativeBridge.unsafeTicks()）反算剩余 → 两侧
    //     不各写一份倒计时，也不会出现"API 说还有 3 秒、客户端说没了"。
    //   · 瞬时效果（instant_health/instant_damage 等，isInstant）本运行时没有玩法
    //     结算（没有加血/扣血的效果语义）→ **明确 UOE**，不伪造"成功"。
    //   · 效果网络 id = PotionEffectType.values() 的下标（= MobEffects.java 的静态
    //     注册顺序 = reference/mcdata/mob_effects.json 的数组顺序；铁律第四条）——
    //     全仓唯一可信映射，绝不按 1.8 legacy id 猜。
    //   · 乘客只有"网络可见的玩家实体"（networkEntityId > 0）能编码：非玩家实体没有
    //     网络 id / AddEntity 追踪，客户端也画不出来 → 明确跳过（0x69 只表达玩家→玩家）。
    // ==================================================================

    /** ext 侧车相对实体池基址偏移（combat.h MC_EXT_SIDECAR_OFFSET；实体池 512 槽）。 */
    private static final long EXT_SIDECAR_OFFSET =
            com.mcchajian.rt.Layout.COMBAT_EXT_SIDECAR_OFFSET;
    /** 头 = 128 B（magic/seq…）+ 128 B（1,024 位活跃位图）= 256 B（combat.h）。 */
    private static final int EXT_HEADER_BYTES = 256;
    private static final int EXT_EFFECT_CAPACITY = 1024;
    private static final int EXT_EFFECT_STRIDE = 32;
    private static final int EXT_PASSENGER_CAPACITY = 64;
    private static final int EXT_PASSENGER_STRIDE = 24;
    private static final int EXT_PASSENGER_MAX = 4;
    private static final int EXT_PASSENGERS_OFFSET =
            EXT_HEADER_BYTES + EXT_EFFECT_CAPACITY * EXT_EFFECT_STRIDE; // 33,024
    /** magic：小端字节 "CMSEXTS1"（与 combat.h MC_EXT_MAGIC 一致）。 */
    private static final long EXT_MAGIC = 0x3153545845534D43L;
    private static final long EXT_ABI = com.mcchajian.rt.Layout.COMBAT_EXT_ABI;

    // ext 头内偏移
    private static final int EH_MAGIC = 0;
    private static final int EH_ABI = 8;
    private static final int EH_EFFECT_CAPACITY = 16;
    private static final int EH_EFFECT_STRIDE = 24;
    private static final int EH_EFFECT_SEQ = 32;
    private static final int EH_PASSENGER_CAPACITY = 40;
    private static final int EH_PASSENGER_STRIDE = 48;
    private static final int EH_PASSENGER_SEQ = 56;
    private static final int EH_PASSENGER_MAX = 64;
    private static final int EH_ACTIVE_EFFECT_COUNT = 68;
    /** 1,024 位活跃位图起始偏移（128 B）。 */
    private static final int EH_ACTIVE_BITMAP = 128;

    // 效果槽内偏移（mc_effect_slot）
    private static final int ES_ENTITY = 0;
    private static final int ES_EFFECT = 4;
    private static final int ES_AMPLIFIER = 8;
    private static final int ES_DURATION = 12;
    private static final int ES_EXPIRE = 16;
    private static final int ES_FLAGS_ACTIVE = 24;

    // 乘客槽内偏移（mc_passenger_slot）
    private static final int PS_VEHICLE = 0;
    private static final int PS_COUNT = 4;
    private static final int PS_IDS = 8;

    /** ext 头地址（POOL_BASE 未挂载/布局版本不符 → 抛清晰异常，绝不按旧布局读）。 */
    private static long extHeaderAddress() {
        if (POOL_BASE == 0L) {
            throw new IllegalStateException(
                    "MCCHAJIAN_ENTITY_POOL 未设置：C++ 实体池/ext 侧车未就绪"
                    + "（宿主须在 JVM_Create 前导出池基址）");
        }
        final long addr = POOL_BASE + EXT_SIDECAR_OFFSET;
        final long magic = com.mcchajian.rt.UnsafeAccess.getLong(addr + EH_MAGIC);
        final long abi = com.mcchajian.rt.UnsafeAccess.getLong(addr + EH_ABI);
        final long effectCapacity = com.mcchajian.rt.UnsafeAccess.getLong(addr + EH_EFFECT_CAPACITY);
        final long effectStride = com.mcchajian.rt.UnsafeAccess.getLong(addr + EH_EFFECT_STRIDE);
        final long passengerCapacity = com.mcchajian.rt.UnsafeAccess.getLong(
                addr + EH_PASSENGER_CAPACITY);
        final long passengerStride = com.mcchajian.rt.UnsafeAccess.getLong(
                addr + EH_PASSENGER_STRIDE);
        if (magic != EXT_MAGIC || abi != EXT_ABI || effectCapacity != EXT_EFFECT_CAPACITY
                || effectStride != EXT_EFFECT_STRIDE
                || passengerCapacity != EXT_PASSENGER_CAPACITY
                || passengerStride != EXT_PASSENGER_STRIDE) {
            throw new IllegalStateException("ext 侧车布局版本不匹配: magic=0x"
                    + Long.toHexString(magic) + "（期望 0x" + Long.toHexString(EXT_MAGIC)
                    + "） abi=" + abi + "（期望 " + EXT_ABI + "） effectCap=" + effectCapacity
                    + " effectStride=" + effectStride + " passengerCap=" + passengerCapacity
                    + " passengerStride=" + passengerStride
                    + "；C++/Java 两侧布局常量必须同步（combat.h / McPlayer.java）");
        }
        return addr;
    }

    private static long effectSlotAddress(final long header, final int index) {
        return header + EXT_HEADER_BYTES + (long) index * EXT_EFFECT_STRIDE;
    }

    private static long passengerSlotAddress(final long header, final int index) {
        return header + EXT_PASSENGERS_OFFSET + (long) index * EXT_PASSENGER_STRIDE;
    }

    /** seqlock：进入写区（seq 变奇数）。 */
    private static void extWriteEnter(final long header, final int seqOffset) {
        final long seq = com.mcchajian.rt.UnsafeAccess.getLong(header + seqOffset);
        com.mcchajian.rt.UnsafeAccess.putLong(header + seqOffset, seq + 1L);
    }

    /** seqlock：离开写区（seq 变偶数 = 稳定）。 */
    private static void extWriteLeave(final long header, final int seqOffset) {
        final long seq = com.mcchajian.rt.UnsafeAccess.getLong(header + seqOffset);
        com.mcchajian.rt.UnsafeAccess.putLong(header + seqOffset, seq + 1L);
    }

    /** 1,024 位效果活跃位图：第 index 位（= 该槽是否在用）。 */
    private static boolean effectActiveBit(final long header, final int index) {
        final long word = com.mcchajian.rt.UnsafeAccess.getLong(
                header + EH_ACTIVE_BITMAP + (long) (index >>> 6) * 8L);
        return ((word >>> (index & 63)) & 1L) != 0L;
    }

    private static void setEffectActiveBit(final long header, final int index,
                                           final boolean active) {
        final long address = header + EH_ACTIVE_BITMAP + (long) (index >>> 6) * 8L;
        final long word = com.mcchajian.rt.UnsafeAccess.getLong(address);
        final long bit = 1L << (index & 63);
        com.mcchajian.rt.UnsafeAccess.putLong(address,
                active ? (word | bit) : (word & ~bit));
    }

    private static void addActiveEffectCount(final long header, final int delta) {
        final int current = com.mcchajian.rt.UnsafeAccess.getInt(
                header + EH_ACTIVE_EFFECT_COUNT);
        com.mcchajian.rt.UnsafeAccess.putInt(header + EH_ACTIVE_EFFECT_COUNT,
                Math.max(0, current + delta));
    }

    /** 宿主 tick（bridge tick_index；无宿主/纯 JVM 自检回退 0 —— 不伪造时间）。 */
    private static long hostTickNow() {
        try {
            return com.mcchajian.rt.NativeBridge.unsafeTicks();
        } catch (Throwable noBridge) {
            return 0L;
        }
    }

    /**
     * 效果类型的**网络注册表 id** = {@code PotionEffectType.values()} 下标。
     *
     * <p>权威：MobEffects.java 的静态注册顺序（speed=0、slowness=1 …）；
     * {@code PotionEffectType.Effect} 构造器把同一 ordinal 写进 {@code VALUES[ordinal]}。
     * 找不到（非本运行时的效果实现）→ -1，调用方明确拒绝。
     */
    private static int networkEffectId(final org.bukkit.potion.PotionEffectType type) {
        if (type == null) {
            return -1;
        }
        final org.bukkit.potion.PotionEffectType[] all =
                org.bukkit.potion.PotionEffectType.values();
        for (int i = 0; i < all.length; i++) {
            if (all[i] == type) {
                return i;
            }
        }
        return -1;
    }

    private static org.bukkit.potion.PotionEffectType effectTypeById(final int id) {
        final org.bukkit.potion.PotionEffectType[] all =
                org.bukkit.potion.PotionEffectType.values();
        return (id >= 0 && id < all.length) ? all[id] : null;
    }

    /** 本玩家一条活动效果的只读快照。 */
    private static final class LiveEffect {
        final int effectId;
        final int amplifier;
        final long expireTick; // 0 = 无限
        final int flags;       // 1 ambient / 2 visible / 4 showIcon

        LiveEffect(final int effectId, final int amplifier, final long expireTick,
                   final int flags) {
            this.effectId = effectId;
            this.amplifier = amplifier;
            this.expireTick = expireTick;
            this.flags = flags;
        }
    }

    /**
     * 无网络身份（合成玩家 entityId=0）时的本地效果表。
     *
     * <p>为什么需要：合成玩家没有 PLAY 连接、没有网络 entity id，C++ 侧车无法以它
     * 为键（entity_id==0 是"空槽"标记）。此时状态真实保存在 Java 侧，API 语义正确，
     * 但不产生网络包（没有客户端可发）—— 这是真实边界，不是伪造。
     */
    private final java.util.LinkedHashMap<org.bukkit.potion.PotionEffectType, LiveEffect>
            localEffects = new java.util.LinkedHashMap<>();

    /** 该效果当前是否活动（含"已到期"过滤：到期后与 C++ 0x4C 一致地视为消失）。 */
    private LiveEffect liveEffectOf(final org.bukkit.potion.PotionEffectType type) {
        if (type == null) {
            return null;
        }
        if (this.networkEntityId <= 0) {
            final LiveEffect local = this.localEffects.get(type);
            if (local == null) {
                return null;
            }
            if (local.expireTick != 0L && local.expireTick <= hostTickNow()) {
                this.localEffects.remove(type);
                return null;
            }
            return local;
        }
        final long header = extHeaderAddress();
        final int wanted = networkEffectId(type);
        if (wanted < 0) {
            return null;
        }
        for (int i = 0; i < EXT_EFFECT_CAPACITY; i++) {
            if (!effectActiveBit(header, i)) {
                continue; // 只遍历活跃位图置位项（幕后 C++ tick 同样只走活跃项）
            }
            final long slot = effectSlotAddress(header, i);
            if (com.mcchajian.rt.UnsafeAccess.getInt(slot + ES_ENTITY) != this.networkEntityId) {
                continue;
            }
            final int packedFlags = com.mcchajian.rt.UnsafeAccess.getInt(slot + ES_FLAGS_ACTIVE);
            if (((packedFlags >>> 8) & 0xFF) == 0) {
                continue; // 非活动（已移除/已到期）
            }
            if (com.mcchajian.rt.UnsafeAccess.getInt(slot + ES_EFFECT) != wanted) {
                continue;
            }
            final long expire = com.mcchajian.rt.UnsafeAccess.getLong(slot + ES_EXPIRE);
            if (expire != 0L && expire <= hostTickNow()) {
                return null; // 到期（C++ tick 会发 0x4C）
            }
            return new LiveEffect(wanted,
                    com.mcchajian.rt.UnsafeAccess.getInt(slot + ES_AMPLIFIER), expire,
                    packedFlags & 0xFF);
        }
        return null;
    }

    /** 本玩家全部活动效果（顺序 = 侧车槽序，确定性）。 */
    private java.util.List<LiveEffect> liveEffects() {
        final java.util.List<LiveEffect> out = new java.util.ArrayList<>();
        final long now = hostTickNow();
        if (this.networkEntityId <= 0) {
            final java.util.Iterator<java.util.Map.Entry<
                    org.bukkit.potion.PotionEffectType, LiveEffect>> it =
                    this.localEffects.entrySet().iterator();
            while (it.hasNext()) {
                final LiveEffect local = it.next().getValue();
                if (local.expireTick != 0L && local.expireTick <= now) {
                    it.remove();
                    continue;
                }
                out.add(local);
            }
            return out;
        }
        final long header = extHeaderAddress();
        // 只遍历**活跃位图置位项**（O(活跃)），绝不每 tick 全量扫 1,024 槽。
        for (int i = 0; i < EXT_EFFECT_CAPACITY; i++) {
            if (!effectActiveBit(header, i)) {
                continue;
            }
            final long slot = effectSlotAddress(header, i);
            if (com.mcchajian.rt.UnsafeAccess.getInt(slot + ES_ENTITY) != this.networkEntityId) {
                continue;
            }
            final int packedFlags = com.mcchajian.rt.UnsafeAccess.getInt(slot + ES_FLAGS_ACTIVE);
            if (((packedFlags >>> 8) & 0xFF) == 0) {
                continue;
            }
            final long expire = com.mcchajian.rt.UnsafeAccess.getLong(slot + ES_EXPIRE);
            if (expire != 0L && expire <= now) {
                // 到期：释放该槽（Java 是唯一写者；C++ 已按 expire 判定发 0x4C）。
                extWriteEnter(header, EH_EFFECT_SEQ);
                com.mcchajian.rt.UnsafeAccess.putInt(slot + ES_FLAGS_ACTIVE, 0);
                com.mcchajian.rt.UnsafeAccess.putInt(slot + ES_ENTITY, 0);
                com.mcchajian.rt.UnsafeAccess.putLong(slot + ES_EXPIRE, 0L);
                setEffectActiveBit(header, i, false);
                addActiveEffectCount(header, -1);
                extWriteLeave(header, EH_EFFECT_SEQ);
                continue;
            }
            out.add(new LiveEffect(com.mcchajian.rt.UnsafeAccess.getInt(slot + ES_EFFECT),
                    com.mcchajian.rt.UnsafeAccess.getInt(slot + ES_AMPLIFIER), expire,
                    packedFlags & 0xFF));
        }
        return out;
    }

    /** 写一条效果（add/更新）。返回 false = 没有可用的效果槽（已达容量上限）。 */
    private boolean writeEffect(final org.bukkit.potion.PotionEffectType type,
                                final LiveEffect desired) {
        if (this.networkEntityId <= 0) {
            this.localEffects.put(type, desired);
            return true;
        }
        final long header = extHeaderAddress();
        final long now = hostTickNow();
        int targetIndex = -1;
        int freeIndex = -1;
        int staleIndex = -1;
        for (int i = 0; i < EXT_EFFECT_CAPACITY; i++) {
            if (!effectActiveBit(header, i)) {
                if (freeIndex < 0) {
                    freeIndex = i;
                }
                continue;
            }
            final long slot = effectSlotAddress(header, i);
            final int entity = com.mcchajian.rt.UnsafeAccess.getInt(slot + ES_ENTITY);
            if (entity == this.networkEntityId
                    && com.mcchajian.rt.UnsafeAccess.getInt(slot + ES_EFFECT)
                            == desired.effectId) {
                targetIndex = i;
                break; // 命中原槽（更新 duration/amplifier）
            }
            final long expire = com.mcchajian.rt.UnsafeAccess.getLong(slot + ES_EXPIRE);
            if (staleIndex < 0 && expire != 0L && expire <= now) {
                staleIndex = i; // 到期未回收的旧槽：可直接复用（不动位图/计数）
            }
        }
        if (targetIndex < 0) {
            targetIndex = (freeIndex >= 0) ? freeIndex : staleIndex;
        }
        if (targetIndex < 0) {
            // 与 1,024 槽容量一致；满了就是满了（绝不覆盖仍在生效的别人的效果）。
            return false;
        }
        final boolean newlyActive = !effectActiveBit(header, targetIndex);
        final long target = effectSlotAddress(header, targetIndex);
        extWriteEnter(header, EH_EFFECT_SEQ);
        com.mcchajian.rt.UnsafeAccess.putInt(target + ES_ENTITY, this.networkEntityId);
        com.mcchajian.rt.UnsafeAccess.putInt(target + ES_EFFECT, desired.effectId);
        com.mcchajian.rt.UnsafeAccess.putInt(target + ES_AMPLIFIER, desired.amplifier);
        com.mcchajian.rt.UnsafeAccess.putInt(target + ES_DURATION,
                (desired.expireTick == 0L)
                        ? -1
                        : (int) Math.max(0L, desired.expireTick - now));
        com.mcchajian.rt.UnsafeAccess.putLong(target + ES_EXPIRE, desired.expireTick);
        com.mcchajian.rt.UnsafeAccess.putInt(target + ES_FLAGS_ACTIVE,
                (desired.flags & 0xFF) | (1 << 8));
        setEffectActiveBit(header, targetIndex, true);
        if (newlyActive) {
            addActiveEffectCount(header, 1);
        }
        extWriteLeave(header, EH_EFFECT_SEQ);
        return true;
    }

    /** 删除该类型效果（活动槽 → 空闲）。返回是否删掉了东西。 */
    private boolean clearEffect(final org.bukkit.potion.PotionEffectType type) {
        if (type == null) {
            return false;
        }
        if (this.networkEntityId <= 0) {
            return this.localEffects.remove(type) != null;
        }
        final int wanted = networkEffectId(type);
        if (wanted < 0) {
            return false;
        }
        final long header = extHeaderAddress();
        for (int i = 0; i < EXT_EFFECT_CAPACITY; i++) {
            if (!effectActiveBit(header, i)) {
                continue;
            }
            final long slot = effectSlotAddress(header, i);
            if (com.mcchajian.rt.UnsafeAccess.getInt(slot + ES_ENTITY) != this.networkEntityId
                    || ((com.mcchajian.rt.UnsafeAccess.getInt(slot + ES_FLAGS_ACTIVE)
                            >>> 8) & 0xFF) == 0
                    || com.mcchajian.rt.UnsafeAccess.getInt(slot + ES_EFFECT) != wanted) {
                continue;
            }
            extWriteEnter(header, EH_EFFECT_SEQ);
            com.mcchajian.rt.UnsafeAccess.putInt(slot + ES_FLAGS_ACTIVE, 0); // active=0
            com.mcchajian.rt.UnsafeAccess.putInt(slot + ES_ENTITY, 0);        // 槽可复用
            com.mcchajian.rt.UnsafeAccess.putLong(slot + ES_EXPIRE, 0L);
            setEffectActiveBit(header, i, false);
            addActiveEffectCount(header, -1);
            extWriteLeave(header, EH_EFFECT_SEQ);
            return true;
        }
        return false;
    }

    /** 清空本玩家全部效果。返回是否清掉了至少一条。 */
    private boolean clearAllEffects() {
        if (this.networkEntityId <= 0) {
            final boolean had = !this.localEffects.isEmpty();
            this.localEffects.clear();
            return had;
        }
        final long header = extHeaderAddress();
        boolean touched = false;
        for (int i = 0; i < EXT_EFFECT_CAPACITY; i++) {
            if (!effectActiveBit(header, i)) {
                continue;
            }
            final long slot = effectSlotAddress(header, i);
            if (com.mcchajian.rt.UnsafeAccess.getInt(slot + ES_ENTITY) != this.networkEntityId
                    || ((com.mcchajian.rt.UnsafeAccess.getInt(slot + ES_FLAGS_ACTIVE)
                            >>> 8) & 0xFF) == 0) {
                continue;
            }
            extWriteEnter(header, EH_EFFECT_SEQ);
            com.mcchajian.rt.UnsafeAccess.putInt(slot + ES_FLAGS_ACTIVE, 0);
            com.mcchajian.rt.UnsafeAccess.putInt(slot + ES_ENTITY, 0);
            com.mcchajian.rt.UnsafeAccess.putLong(slot + ES_EXPIRE, 0L);
            setEffectActiveBit(header, i, false);
            addActiveEffectCount(header, -1);
            extWriteLeave(header, EH_EFFECT_SEQ);
            touched = true;
        }
        return touched;
    }

    /** addPotionEffect 的唯一实现（force 语义 = CraftBukkit：已有效果且 !force → false）。 */
    private boolean applyPotionEffectInternal(final org.bukkit.potion.PotionEffect effect,
                                              final boolean force) {
        if (effect == null) {
            throw new IllegalArgumentException("PotionEffect == null");
        }
        final org.bukkit.potion.PotionEffectType type = effect.getType();
        if (type == null) {
            throw new IllegalArgumentException("PotionEffect.getType() == null");
        }
        if (type.isInstant()) {
            throw new UnsupportedOperationException(
                    "not implemented: addPotionEffect(" + type.getName()
                    + ") —— 瞬时效果没有玩法结算（本运行时无加血/扣血的效果语义；"
                    + "不伪造“已生效”，故明确拒绝）");
        }
        final int effectId = networkEffectId(type);
        if (effectId < 0) {
            throw new IllegalStateException("效果类型不在网络注册表（PotionEffectType.values()）: "
                    + type.getName() + " —— 无法得到 MOB_EFFECT 注册表 id");
        }
        final LiveEffect existing = liveEffectOf(type);
        if (existing != null && !force) {
            return false; // CraftBukkit：已有效果且未强制 → 不覆盖
        }
        if (existing != null) {
            // force=true：先移除旧效果（与 CraftBukkit addPotionEffect(effect, true) 同序）
            clearEffect(type);
        }
        final int duration = effect.getDuration();
        final long expireTick = (duration < 0)
                ? 0L                                       // 无限（PotionEffect.INFINITE_DURATION）
                : (hostTickNow() + Math.max(0, duration));
        final int flags = (effect.isAmbient() ? 1 : 0)
                | (effect.hasParticles() ? 2 : 0)
                | (effect.hasIcon() ? 4 : 0);
        final boolean written = writeEffect(type,
                new LiveEffect(effectId, Math.max(0, effect.getAmplifier()), expireTick, flags));
        if (!written) {
            throw new IllegalStateException(
                    "not implemented: addPotionEffect(" + type.getName()
                    + ") —— ext 侧车 64 条效果槽已满（其它玩家的活动效果占满；"
                    + "清除效果后重试）");
        }
        return true;
    }

    /** 玩家断线/移除时释放其在 ext 侧车的效果与乘客槽（不发包：连接已关闭）。 */
    private void releaseExtState() {
        if (this.networkEntityId <= 0 || POOL_BASE == 0L) {
            return;
        }
        try {
            clearAllEffects();
        } catch (IllegalStateException layout) {
            return; // 无宿主/布局不符：没有侧车可释放
        }
        try {
            final long header = extHeaderAddress();
            for (int i = 0; i < EXT_PASSENGER_CAPACITY; i++) {
                final long slot = passengerSlotAddress(header, i);
                if (com.mcchajian.rt.UnsafeAccess.getInt(slot + PS_VEHICLE)
                        != this.networkEntityId) {
                    continue;
                }
                extWriteEnter(header, EH_PASSENGER_SEQ);
                com.mcchajian.rt.UnsafeAccess.putInt(slot + PS_VEHICLE, 0);
                com.mcchajian.rt.UnsafeAccess.putInt(slot + PS_COUNT, 0);
                for (int j = 0; j < EXT_PASSENGER_MAX; j++) {
                    com.mcchajian.rt.UnsafeAccess.putInt(slot + PS_IDS + j * 4, 0);
                }
                extWriteLeave(header, EH_PASSENGER_SEQ);
                break;
            }
        } catch (IllegalStateException layout) {
            // 已在上面的 clearAllEffects 处理
        }
    }

    /**
     * 把本玩家（作为载体）的乘客列表写入 ext 侧车（0x69 数据源）。
     *
     * <p>只写**可编码**的乘客（网络可见玩家实体，networkEntityId > 0）；非玩家实体
     * 没有网络 id，客户端无法渲染 → 跳过并在 count 中不体现（真实边界）。
     */
    private void publishPassengerState() {
        if (this.networkEntityId <= 0 || POOL_BASE == 0L) {
            return;
        }
        final long header;
        try {
            header = extHeaderAddress();
        } catch (IllegalStateException layout) {
            return; // 无宿主（纯 JVM 自检）：没有网络侧车可写
        }
        final int[] passengerIds = new int[EXT_PASSENGER_MAX];
        int count = 0;
        for (final org.bukkit.entity.Entity passenger : getPassengers()) {
            if (passenger instanceof McPlayer) {
                final McPlayer player = (McPlayer) passenger;
                if (player.networkEntityId > 0 && count < EXT_PASSENGER_MAX) {
                    passengerIds[count++] = player.networkEntityId;
                }
            }
        }
        long target = -1L;
        long free = -1L;
        for (int i = 0; i < EXT_PASSENGER_CAPACITY; i++) {
            final long slot = passengerSlotAddress(header, i);
            final int vehicle = com.mcchajian.rt.UnsafeAccess.getInt(slot + PS_VEHICLE);
            if (vehicle == this.networkEntityId) {
                target = slot;
                break;
            }
            if (free < 0L && vehicle == 0) {
                free = slot;
            }
        }
        if (target < 0L) {
            target = free;
        }
        if (target < 0L) {
            return; // 64 载体槽已满（在线玩家不可能超过 64；明确不覆盖别人的列表）
        }
        extWriteEnter(header, EH_PASSENGER_SEQ);
        com.mcchajian.rt.UnsafeAccess.putInt(target + PS_VEHICLE, this.networkEntityId);
        com.mcchajian.rt.UnsafeAccess.putInt(target + PS_COUNT, count);
        for (int j = 0; j < EXT_PASSENGER_MAX; j++) {
            com.mcchajian.rt.UnsafeAccess.putInt(target + PS_IDS + j * 4,
                    (j < count) ? passengerIds[j] : 0);
        }
        extWriteLeave(header, EH_PASSENGER_SEQ);
    }

    // ---- 乘客 API 覆写：真实状态变化后刷新侧车（0x69 的唯一数据源）----

    @Override
    public boolean addPassenger(final org.bukkit.entity.Entity passenger) {
        final boolean changed = super.addPassenger(passenger);
        if (changed) {
            publishPassengerState();
        }
        return changed;
    }

    @Override
    public boolean removePassenger(final org.bukkit.entity.Entity passenger) {
        final boolean changed = super.removePassenger(passenger);
        if (changed) {
            publishPassengerState();
        }
        return changed;
    }

    @Override
    public boolean setPassenger(final org.bukkit.entity.Entity passenger) {
        final boolean changed = super.setPassenger(passenger);
        if (changed) {
            publishPassengerState();
        }
        return changed;
    }

    @Override
    public boolean eject() {
        final boolean had = !getPassengers().isEmpty();
        final boolean changed = super.eject();
        if (had || changed) {
            publishPassengerState();
        }
        return changed;
    }

    @Override
    public boolean leaveVehicle() {
        final org.bukkit.entity.Entity vehicle = getVehicle();
        final boolean changed = super.leaveVehicle();
        if (changed && vehicle != null
                && vehicle instanceof com.mcchajian.rt.entity.McEntity) {
            // 基类 leaveVehicle 只清自己的 vehicle 指针，不把"我"从载体乘客列表移除 →
            // 这里补上真实移除（载体若是在线玩家，其覆写会刷新 0x69 侧车）。
            ((com.mcchajian.rt.entity.McEntity) vehicle).removePassenger(this);
        }
        return changed;
    }

}
