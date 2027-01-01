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
        implements org.bukkit.entity.Player, com.mcchajian.rt.permission.PermissionService.Revisioned {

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
    private static final int PACKET_GAME_EVENT = 0x26;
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
    private final com.mcchajian.rt.inventory.PlayerMenus menus =
            new com.mcchajian.rt.inventory.PlayerMenus(this);
    private final com.mcchajian.rt.inventory.EnderChestInventory enderChest =
            new com.mcchajian.rt.inventory.EnderChestInventory(this);
    private volatile long lastMeleeTick = Long.MIN_VALUE;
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
    private final PlayerSaveGate saveGate = new PlayerSaveGate();

    @Override
    public org.bukkit.World getWorld() {
        if (networkEntityId > 0) {
            final McWorld active = BukkitBridge.world(currentDimension());
            if (active != null) return active;
        }
        return super.getWorld();
    }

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
    //   foodLevel=20、gameMode=SURVIVAL、flySpeed=0.1 …），不是占位假值。
    // ==================================================================

    /** 经验进度（0.0–1.0，指向下一级）。 */
    private volatile float exp;
    /** 经验等级。 */
    private volatile int level;
    /** 历史总经验点，与当前经验条独立。 */
    private volatile int totalExperience;
    /** 经验变化冷却 tick。 */
    private volatile long expCooldownUntil;
    /** 饥饿值（0–20；vanilla 满饥饿 20）。 */
    private volatile int foodLevel = 20;
    /** 饱和度。 */
    private volatile float saturation = 5.0f;
    /** 消耗度。 */
    private volatile float exhaustion;
    private final PlayerFood foodData = new PlayerFood();
    final PlayerItemUse itemUse = new PlayerItemUse(this);
    private final PlayerHands hands = new PlayerHands(this);

    public boolean dropMenuStack(int local, org.bukkit.inventory.ItemStack expected, int amount,
                                 java.util.function.BooleanSupplier debit) {
        return hands.menuDrop(local, expected, amount, debit);
    }

    public String applyHandAction(int action, long expires) {
        return hands.network(action, expires);
    }

    /** Checked on the primary thread. Release never starts consumption. */
    public String beginUsingHand(boolean offhand) {
        return itemUse.beginNetwork(offhand ? org.bukkit.inventory.EquipmentSlot.OFF_HAND :
                org.bukkit.inventory.EquipmentSlot.HAND);
    }

    public String beginUsingHand(boolean offhand, float yaw, float pitch) {
        return itemUse.beginNetwork(offhand ? org.bukkit.inventory.EquipmentSlot.OFF_HAND :
                org.bukkit.inventory.EquipmentSlot.HAND, yaw, pitch);
    }

    public void releaseUsingItem() { itemUse.release(); }

    /** Called on the connection thread. No plugin callbacks or packet writes here. */
    public void invalidateActiveHand() { itemUse.invalidate(); }

    private final PlayerEffectTicks effectTicks = new PlayerEffectTicks();
    private int survivalAge;

    public int tickFood(int difficulty, int hunger, int flags, float distance, double health) {
        if (absorptionExpiry > 0 && hostTickNow() >= absorptionExpiry) clearPotionAbsorption();
        int result = itemUse.tick(health, (flags & 0x40) != 0);
        if (movement.gliding() && health > 0 && gliding.tick()) result |= 0x20;
        // Consumption may have just added a one-tick effect or removed all
        // effects with milk. Decide this turn from the committed Java state.
        result |= effectTicks.tick(this, foodData, hostTickNow(), ++survivalAge);
        result |= foodData.tick(this, difficulty, flags, distance, getHealth());
        // Bits 9..14 carry an item slot. The next two describe airborne motion
        // and Paper's separate fall-damage policy for players allowed to fly.
        final var flight = abilities.state();
        if (flight.flying()) result |= 0x8000;
        if (water.needsTick()) result |= 0x20000;
        if (flight.allow() && flyingFallDamage != net.kyori.adventure.util.TriState.TRUE) result |= 0x10000;
        if (requestedInventorySync) {
            requestedInventorySync = false;
            result |= 0x20;
        }
        // The host requests this only near powder snow, keeping ordinary ticks lock-free.
        return (flags & 0x10) != 0 && inventory instanceof com.mcchajian.rt.inventory.PlayerInventoryImpl live
                && live.hasFreezeProtection() ? result | 0x08 : result;
    }

    public long tickWater(int dimension, int feet, int head, int flags, double eyeY) {
        return water.tick(dimension, feet, head, flags, eyeY);
    }

    public void resetFood() {
        foodData.reset(this);
        water.reset();
    }
    public int foodTickTimer() { return foodData.timer; }
    public void loadFoodTimer(int timer) { foodData.timer = Math.clamp(timer, 0, Integer.MAX_VALUE - 1); }

    public void eatFood(int nutrition, float saturation, org.bukkit.inventory.ItemStack item) {
        foodData.changeFood(this, getFoodLevel() + nutrition, saturation, item);
    }

    public void exhaust(float amount, org.bukkit.event.entity.EntityExhaustionEvent.ExhaustionReason reason) {
        foodData.exhaust(this, amount, reason);
    }

    private final PlayerAbilities abilities = new PlayerAbilities(this);
    final PlayerMovement movement = new PlayerMovement(this);
    private final PlayerWater water = new PlayerWater(this);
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
    private volatile double absorptionAmount;
    private double potionAbsorption;
    private long absorptionExpiry;
    private volatile boolean requestedInventorySync;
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
    /** Immutable snapshot shared with the disconnect writer. */
    public record PersonalSpawn(org.bukkit.Location location, int dimension, boolean forced) {
        public PersonalSpawn {
            if (dimension < 0 || dimension > 2 || location == null || location.getWorld() == null
                    || !(location.getX() >= -30000000 && location.getX() < 30000000
                        && location.getZ() >= -30000000 && location.getZ() < 30000000
                        && Math.abs(location.getY()) <= 2048) || !Float.isFinite(location.getYaw())
                    || !Float.isFinite(location.getPitch())) throw new IllegalArgumentException("Invalid respawn point");
            location = location.clone();
        }
        @Override public org.bukkit.Location location() { return location.clone(); }
    }
    private volatile PersonalSpawn personalSpawn;
    /** 最近死亡点（null = 从未死亡，是真实初值）。 */
    private volatile PersonalSpawn lastDeathPoint;
    private int changedPoints;
    /** 被 hidePlayer 隐藏的玩家 UUID（canSee 的数据源）。 */
    private final java.util.Map<java.util.UUID, java.util.Set<org.bukkit.plugin.Plugin>> hiddenPlayers =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 是否可拾取物品。 */
    private boolean canPickupItems = true;
    /** 远离后是否移除。 */
    private boolean removeWhenFarAway = true;
    /** 是否影响刷怪。 */
    private boolean affectsSpawning = true;
    /** 是否可碰撞。 */
    private boolean collidable = true;
    final PlayerSleep sleep = new PlayerSleep(this);
    private volatile boolean sleepingIgnored;
    /** 是否看过胜利界面。 */
    private boolean seenWinScreen;
    /** 滑翔/游泳/激流/跳跃/AI 状态。 */
    final PlayerGliding gliding = new PlayerGliding(this);
    private volatile boolean riptiding;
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
                        PLAYER_X, PLAYER_Y, PLAYER_Z, FULL_HEALTH), false);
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
        this(world, networkEntityId, name, uuid, x, y, z, false);
    }

    /** Resolve the initial kit before publishing the inventory to a connection. */
    public McPlayer(final McWorld world, final int networkEntityId, final String name,
                    final java.util.UUID uuid, final double x, final double y, final double z,
                    final boolean survivalStart) {
        // 每玩家各自占一个 C++ 实体池槽（位置/血量/死亡独立，0 JNI 读）。
        this(world, networkEntityId, (name != null && !name.isEmpty()) ? name : "McPlayer",
                uuid, x, y, z,
                com.mcchajian.rt.entity.McEntity.spawn(
                        org.bukkit.entity.EntityType.PLAYER, x, y, z, FULL_HEALTH), survivalStart);
    }

    /** 池槽已由 {@link com.mcchajian.rt.entity.McEntity#spawn} 占好的构造器。 */
    private McPlayer(final McWorld world, final int networkEntityId, final String name,
                     final java.util.UUID uuid, final double x, final double y,
                     final double z, final int slot, final boolean survivalStart) {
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
        com.mcchajian.rt.inventory.InventoryDefaults.apply(realInventory, survivalStart);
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
        synchronized (PASSENGER_LOCK) {
            detachPassengers();
            releaseExtState();
        }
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

    // The native session owns the countdown. A retained handle must not access its replacement
    // after logout, even if a network entity ID has been reused.
    private int livePortalCooldown(int ticks) {
        int wire = this.networkEntityId;
        if (wire <= 0 || !online || com.mcchajian.rt.player.PlayerRegistry.get(wire) != this) return -1;
        try {
            return com.mcchajian.rt.NativeBridge.playerPortalCooldown(wire, ticks);
        } catch (UnsatisfiedLinkError legacy) {
            return -1;
        }
    }

    @Override public int getPortalCooldown() {
        int current = livePortalCooldown(-1);
        return current >= 0 ? current : super.getPortalCooldown();
    }

    @Override public void setPortalCooldown(int ticks) {
        // A non-positive Bukkit cooldown permits immediate travel. Never send a negative query
        // sentinel as a setter. Synthetic test players and detached handles retain local state.
        int applied = livePortalCooldown(Math.max(0, ticks));
        super.setPortalCooldown(applied >= 0 ? applied : ticks);
    }

    /** 断线标记（{@link com.mcchajian.rt.player.PlayerRegistry#onLeave(int)} 调用）：{@code isOnline()=false}。 */
    public void markOffline() {
        invalidateActiveHand();
        synchronized (PASSENGER_LOCK) {
            this.online = false;
            detachPassengers();
        }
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

    /** Tab updates are global across levels, except for viewers hiding this UUID. */
    private int sendProfileUpdate(final byte[] payload) {
        int sent = 0;
        for (final var viewer : com.mcchajian.rt.player.PlayerRegistry.online()) {
            final int target = viewer.getNetworkEntityId();
            if (target <= 0) continue;
            synchronized (viewer.hiddenPlayers) {
                if (!viewer.canSee(this)) continue;
                int result = com.mcchajian.rt.chat.MessageBridge.sendTo(target, PACKET_PLAYER_INFO_UPDATE, payload);
                if (result > 0) sent += result;
            }
        }
        return sent;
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

    void sendPlayerAbilities(PlayerAbilities.State value) {
        if (networkEntityId > 0) sendToSelf(PACKET_PLAYER_ABILITIES, value.payload(false));
    }

    public byte[] abilitySnapshot() { return abilities.state().payload(true); }

    /** Called before the registry publishes this player, never from a plugin callback. */
    public void restoreSavedAbilities(byte[] data) {
        abilities.restore(data);
        final float speed = abilities.state().walkSpeed();
        if (speed != .2f) {
            var movementSpeed = getAttribute(org.bukkit.attribute.Attribute.MOVEMENT_SPEED);
            if (movementSpeed != null) movementSpeed.setBaseValue(speed * .5f);
        }
    }

    public byte[] savedAbilities() { return abilities.saved(); }

    public void requestAbilities(int action, long expires) {
        requirePlayerActionThread();
        abilities.request(action, expires);
    }

    /**
     * 0x46 {@code synchronize_player_position} payload（<b>774 新格式</b>）。
     *
     * <pre>
     *   VarInt(teleportId)
     *   Vec3 position      f64 x, y, z
     *   Vec3 deltaMovement f64 dx, dy, dz   （绝对传送 = 0）
     *   f32 yaw, f32 pitch
     *   i32BE relatives    bit 5..8 retain the requested velocity components
     * </pre>
     *
     * <p>格式出处：{@code native/src/net/join_game.cpp mc_net_encode_sync_position}
     * （反汇编 774 {@code ClientboundPlayerPositionPacket} 后的结论，fix-update-tags 已对拍）。
     */
    private static byte[] syncPlayerPosition(final int teleportId, final double x,
                                             final double y, final double z,
                                             final float yaw, final float pitch, final int relatives) {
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
        out[pos] = (byte) (relatives >>> 24);
        out[pos + 1] = (byte) (relatives >>> 16);
        out[pos + 2] = (byte) (relatives >>> 8);
        out[pos + 3] = (byte) relatives;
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
    void sendGameModeSync(PlayerAbilities.State updated) {
        final int ordinal = updated.mode().getValue();
        final int flags = updated.flags();
        final long t_encode = System.nanoTime();
        final byte[] info = playerInfoUpdateGameMode(getUniqueId(), ordinal);
        final byte[] abilities = updated.payload(false);
        // ClientboundGameEvent CHANGE_GAME_MODE drives the local game renderer.
        final byte[] modeEvent = new byte[5];
        modeEvent[0] = 3;
        writeFloatBE(modeEvent, 1, ordinal);
        final long encode_ns = System.nanoTime() - t_encode;
        final long t_send = System.nanoTime();
        final int sentMode = sendToSelf(PACKET_GAME_EVENT, modeEvent);
        final int sentInfo = sendProfileUpdate(info);
        final int sentAbilities = sendToSelf(PACKET_PLAYER_ABILITIES, abilities);
        final long send_ns = System.nanoTime() - t_send;
        System.out.println("[player] gamemode sync entity_id=" + this.networkEntityId
                + " mode=" + updated.mode() + " ordinal=" + ordinal
                + " flags=0x" + Integer.toHexString(flags)
                + " packet44=[" + hex(info) + "]"
                + " packet3E=[" + hex(abilities) + "]"
                + " written=" + sentInfo + "/" + sentAbilities + " game_event=" + sentMode
                + " encode_ns=" + encode_ns
                + " send_3packets_ns=" + send_ns);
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
    private void sendServerTeleport(final double x, final double y, final double z, int relatives) {
        final float yaw = getYaw();
        final float pitch = getPitch();
        final int teleportId = NEXT_TELEPORT_ID.updateAndGet(
                value -> (value >= 0x7FFFFF00) ? 1 : value + 1);
        final long t_encode = System.nanoTime();
        final byte[] payload = syncPlayerPosition(teleportId, x, y, z, yaw, pitch, relatives);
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
        return ExperiencePoints.next(level);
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
    static void writeVarInt(final java.io.ByteArrayOutputStream out, int value) {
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
        final int previous = this.level;
        if (p0 < 0) throw new IllegalArgumentException("Experience level must not be negative");
        this.level = p0;
        syncExperience("setLevel");
        notifyLevelChange(previous);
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
    public void setExperienceLevelAndProgress(final int points) {
        if (points < 0) throw new IllegalArgumentException("Experience points must not be negative");
        final ExperiencePoints bar = ExperiencePoints.fromPoints(points);
        setExperienceState(new ExperiencePoints(bar.level(), bar.progress(), this.totalExperience),
                "setExperienceLevelAndProgress");
    }

    @Override
    public int calculateTotalExperiencePoints() {
        return ExperiencePoints.total(this.level, this.exp);
    }

    /** Saved XP level, progress and total are three independent playerdata values. */
    public void loadExperience(final int level, final float progress, final int total) {
        this.level = Math.max(0, level);
        this.exp = Float.isFinite(progress) ? Math.max(0f, Math.min(1f, progress)) : 0f;
        this.totalExperience = Math.max(0, total);
    }

    /** Apply all three post-death fields with one Set Experience frame. */
    public void resetDeathExperience(final int level, final int total, final int added) {
        setExperienceState(ExperiencePoints.add(level, 0f, total, added), "death");
    }

    private void setExperienceState(final ExperiencePoints state, final String reason) {
        final int previous = this.level;
        loadExperience(state.level(), state.progress(), state.total());
        syncExperience(reason);
        notifyLevelChange(previous);
    }

    private void notifyLevelChange(final int previous) {
        if (previous == this.level) return;
        final var plugins = BukkitBridge.pluginManager();
        if (plugins != null && org.bukkit.event.player.PlayerLevelChangeEvent.getHandlerList()
                .getRegisteredListeners().length != 0) {
            plugins.call(new org.bukkit.event.player.PlayerLevelChangeEvent(this, previous, this.level));
        }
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
    public void playNote(org.bukkit.Location position, org.bukkit.Instrument instrument, org.bukkit.Note note) {
        WorldEffects.note(getWorld(), this, position, instrument, note);
    }

    @Override
    public void playNote(org.bukkit.Location position, byte instrument, byte note) {
        playNote(position, org.bukkit.Instrument.getByType(instrument), new org.bukkit.Note(note));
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

    /** Called only by PlayerRegistry's connection-worker save notification. */
    public void recordDisconnectSave(boolean completed, int result) {
        saveGate.disconnect(completed, result);
    }

    void saveForServer(long deadlineNanos) {
        final int result = saveGate.checkpoint(this::saveData,
                () -> Thread.holdsLock(this) || Thread.holdsLock(inventory)
                        || Thread.holdsLock(enderChest) || Thread.holdsLock(abilities), deadlineNanos);
        if (result != 0) throw profileError("save", result);
    }

    @Override
    public void saveData() {
        requireLiveProfile();
        final var at = getLocation();
        final int result = com.mcchajian.rt.NativeBridge.playerSaveData(networkEntityId,
                currentDimension(), at.getX(), at.getY(), at.getZ(), at.getYaw(), at.getPitch(),
                getGameMode().getValue(), getInventory().getHeldItemSlot());
        if (result < 0) throw profileError("save", result);
    }

    @Override
    public void playEffect(org.bukkit.Location p0, org.bukkit.Effect p1, java.lang.Object p2) {
        WorldEffects.level(getWorld(), this, p0, p1, WorldEffects.levelData(p1, p2), 0);
    }

    @Override
    public void playEffect(org.bukkit.Location p0, org.bukkit.Effect p1, int p2) {
        WorldEffects.level(getWorld(), this, p0, p1, p2, 0);
    }

    @Override
    public void stopSound(org.bukkit.SoundCategory p0) {
        if (p0 != null) WorldEffects.stop(this, null, p0);
    }

    @Override
    public void stopSound(java.lang.String p0, org.bukkit.SoundCategory p1) {
        if (p0 != null) WorldEffects.stop(this, p0, p1);
    }

    @Override
    public void stopSound(java.lang.String p0) {
        if (p0 != null) WorldEffects.stop(this, p0, null);
    }

    @Override
    public void stopSound(org.bukkit.Sound p0) {
        if (p0 != null) WorldEffects.stop(this, p0.getKey().toString(), null);
    }

    @Override
    public void stopSound(org.bukkit.Sound p0, org.bukkit.SoundCategory p1) {
        if (p0 != null) WorldEffects.stop(this, p0.getKey().toString(), p1);
    }

    @Override
    public void loadData() {
        requireLiveProfile();
        final int result = com.mcchajian.rt.NativeBridge.playerLoadData(networkEntityId);
        if (result < 0) throw profileError("load", result);
    }

    @Override
    public void giveExp(final int points, final boolean applyMending) {
        final int remaining = applyMending && points > 0 ? applyMending(points) : points;
        if (remaining == 0) return;
        setExperienceState(ExperiencePoints.add(this.level, this.exp, this.totalExperience,
                remaining), "giveExp");
    }

    @Override
    public void giveExp(int p0) {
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
        if (!(p0 >= 0f && p0 <= 1f)) throw new IllegalArgumentException("Experience progress must be in [0, 1]");
        this.exp = p0;
        // A1：Paper 在变更后下发 Set Experience(0x65)；这里变更即下发。
        syncExperience("setExp");
    }

    // PlayerJoinEvent can run while the initial chunks are still in flight.
    // The network slot becomes addressable later. Reconcile under the same
    // lock as hide/show so a concurrent show cannot be lost during startup.
    public void publishHiddenPlayers() {
        synchronized (hiddenPlayers) {
            final int viewer = getNetworkEntityId();
            if (viewer <= 0 || !isOnline()) return;
            for (final var uuid : hiddenPlayers.keySet()) {
                publishVisibility(viewer, uuid, false);
            }
        }
    }

    private static void publishVisibility(int viewer, java.util.UUID uuid, boolean show) {
        try {
            com.mcchajian.rt.NativeBridge.playerVisibility(viewer, uuid.getMostSignificantBits(),
                    uuid.getLeastSignificantBits(), show);
        } catch (UnsatisfiedLinkError olderHost) {
            // Keep Bukkit visibility even on hosts without the profile bridge.
        }
    }

    private static void requirePlayerActionThread() {
        if (BukkitBridge.pluginManager() != null && !org.bukkit.Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Player actions must run on the primary thread");
        }
    }

    private void playerVisibility(org.bukkit.plugin.Plugin source, org.bukkit.entity.Player subject, boolean show) {
        if (subject == null) throw new IllegalArgumentException("Missing player");
        if (subject == this || getUniqueId().equals(subject.getUniqueId())) return;
        requirePlayerActionThread();
        if (!show && source != null && !source.isEnabled()) {
            throw new IllegalArgumentException("Cannot hide entities for a disabled plugin");
        }
        changeVisibility(source, subject.getUniqueId(), subject, show);
    }

    private void changeVisibility(org.bukkit.plugin.Plugin source, java.util.UUID uuid,
                                  org.bukkit.entity.Player subject, boolean show) {
        synchronized (hiddenPlayers) {
            var owners = hiddenPlayers.get(uuid);
            if (show) {
                if (owners == null || !owners.remove(source) || !owners.isEmpty()) return;
                hiddenPlayers.remove(uuid);
            } else {
                if (owners != null) {
                    owners.add(source);
                    return;
                }
                owners = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
                owners.add(source);
                hiddenPlayers.put(uuid, owners);
            }
            int viewer = getNetworkEntityId();
            if (viewer <= 0 || !isOnline()) return;
            publishVisibility(viewer, uuid, show);
        }
        // A listener is allowed to alter the mask again. Run it after commit,
        // outside the viewer lock and only for an effective state transition.
        final var manager = BukkitBridge.pluginManager();
        if (subject != null && manager != null && org.bukkit.Bukkit.isPrimaryThread()) {
            manager.call(show ? new org.bukkit.event.player.PlayerShowEntityEvent(this, subject)
                    : new org.bukkit.event.player.PlayerHideEntityEvent(this, subject));
        }
    }

    /** Remove only this plugin's ownership, including targets currently offline. */
    public static void releaseVisibility(org.bukkit.plugin.Plugin source) {
        if (source == null) return;
        for (final var viewer : com.mcchajian.rt.player.PlayerRegistry.online()) {
            if (viewer.hiddenPlayers.isEmpty()) continue;
            for (final var target : java.util.List.copyOf(viewer.hiddenPlayers.keySet())) {
                viewer.changeVisibility(source, target, com.mcchajian.rt.player.PlayerRegistry.byUuid(target), true);
            }
        }
    }

    @Override public void hidePlayer(org.bukkit.plugin.Plugin plugin, org.bukkit.entity.Player player) {
        if (plugin == null) throw new IllegalArgumentException("Missing plugin");
        playerVisibility(plugin, player, false);
    }

    @Override public void hidePlayer(org.bukkit.entity.Player player) {
        playerVisibility(null, player, false);
    }

    @Override
    public void playSound(net.kyori.adventure.sound.Sound sound) {
        WorldEffects.adventure(getWorld(), this, sound, null, null);
    }

    @Override
    public void playSound(net.kyori.adventure.sound.Sound sound, double x, double y, double z) {
        WorldEffects.adventure(getWorld(), this, sound, new org.bukkit.Location(getWorld(), x, y, z), null);
    }

    @Override
    public void playSound(net.kyori.adventure.sound.Sound sound, net.kyori.adventure.sound.Sound.Emitter emitter) {
        WorldEffects.adventure(getWorld(), this, sound, null, emitter);
    }

    @Override
    public void stopSound(net.kyori.adventure.sound.Sound sound) {
        stopSound(sound.asStop());
    }

    @Override
    public void stopSound(net.kyori.adventure.sound.SoundStop request) {
        WorldEffects.stop(getWorld(), this, request);
    }

    @Override
    public void playSound(org.bukkit.Location p0, org.bukkit.Sound p1, org.bukkit.SoundCategory p2, float p3, float p4, long p5) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(getWorld(), this, p0, null, p1.getKey().toString(),
                p2, p3, p4, p5);
    }

    @Override
    public void playSound(org.bukkit.Location p0, java.lang.String p1, org.bukkit.SoundCategory p2, float p3, float p4, long p5) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(getWorld(), this, p0, null, p1,
                p2, p3, p4, p5);
    }

    @Override
    public void playSound(org.bukkit.entity.Entity p0, org.bukkit.Sound p1, float p2, float p3) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(getWorld(), this, p0.getLocation(), p0, p1.getKey().toString(),
                org.bukkit.SoundCategory.MASTER, p2, p3, WorldEffects.seed());
    }

    @Override
    public void playSound(org.bukkit.entity.Entity p0, java.lang.String p1, float p2, float p3) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(getWorld(), this, p0.getLocation(), p0, p1,
                org.bukkit.SoundCategory.MASTER, p2, p3, WorldEffects.seed());
    }

    @Override
    public void playSound(org.bukkit.Location p0, java.lang.String p1, float p2, float p3) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(getWorld(), this, p0, null, p1,
                org.bukkit.SoundCategory.MASTER, p2, p3, WorldEffects.seed());
    }

    @Override
    public void playSound(org.bukkit.Location p0, org.bukkit.Sound p1, float p2, float p3) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(getWorld(), this, p0, null, p1.getKey().toString(),
                org.bukkit.SoundCategory.MASTER, p2, p3, WorldEffects.seed());
    }

    @Override
    public void playSound(org.bukkit.Location p0, org.bukkit.Sound p1, org.bukkit.SoundCategory p2, float p3, float p4) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(getWorld(), this, p0, null, p1.getKey().toString(),
                p2, p3, p4, WorldEffects.seed());
    }

    @Override
    public void playSound(org.bukkit.Location p0, java.lang.String p1, org.bukkit.SoundCategory p2, float p3, float p4) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(getWorld(), this, p0, null, p1,
                p2, p3, p4, WorldEffects.seed());
    }

    @Override
    public void playSound(org.bukkit.entity.Entity p0, java.lang.String p1, org.bukkit.SoundCategory p2, float p3, float p4, long p5) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(getWorld(), this, p0.getLocation(), p0, p1,
                p2, p3, p4, p5);
    }

    @Override
    public void playSound(org.bukkit.entity.Entity p0, org.bukkit.Sound p1, org.bukkit.SoundCategory p2, float p3, float p4, long p5) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(getWorld(), this, p0.getLocation(), p0, p1.getKey().toString(),
                p2, p3, p4, p5);
    }

    @Override
    public void playSound(org.bukkit.entity.Entity p0, java.lang.String p1, org.bukkit.SoundCategory p2, float p3, float p4) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(getWorld(), this, p0.getLocation(), p0, p1,
                p2, p3, p4, WorldEffects.seed());
    }

    @Override
    public void playSound(org.bukkit.entity.Entity p0, org.bukkit.Sound p1, org.bukkit.SoundCategory p2, float p3, float p4) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(getWorld(), this, p0.getLocation(), p0, p1.getKey().toString(),
                p2, p3, p4, WorldEffects.seed());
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
        if (p0 == null || com.mcchajian.rt.command.CapturingCommandSender.captureReply(this, p0)) {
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
        if (p0 == null || com.mcchajian.rt.command.CapturingCommandSender.captureReply(this, p0)) {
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

    @Override public void showPlayer(org.bukkit.entity.Player player) {
        playerVisibility(null, player, true);
    }

    @Override public void showPlayer(org.bukkit.plugin.Plugin plugin, org.bukkit.entity.Player player) {
        if (plugin == null) throw new IllegalArgumentException("Missing plugin");
        playerVisibility(plugin, player, true);
    }

    @Override public boolean canSee(org.bukkit.entity.Entity target) {
        return target == null || !hiddenPlayers.containsKey(target.getUniqueId());
    }

    @Override public boolean canSee(org.bukkit.entity.Player target) {
        return canSee((org.bukkit.entity.Entity) target);
    }

    @Override public java.util.Set<org.bukkit.entity.Player> getTrackedBy() {
        int id = getNetworkEntityId();
        if (id <= 0 || !isOnline() || com.mcchajian.rt.player.PlayerRegistry.get(id) != this) {
            return java.util.Set.of();
        }
        final int[] ids;
        try {
            ids = com.mcchajian.rt.NativeBridge.playerTrackers(id);
        } catch (UnsatisfiedLinkError olderHost) {
            return java.util.Set.of();
        }
        if (ids == null || ids.length == 0) return java.util.Set.of();
        var tracked = new java.util.LinkedHashSet<org.bukkit.entity.Player>();
        for (int viewer : ids) {
            var player = com.mcchajian.rt.player.PlayerRegistry.get(viewer);
            if (player != null && player != this && player.isOnline() && player.canSee(this)) tracked.add(player);
        }
        return java.util.Collections.unmodifiableSet(tracked);
    }

    @Override public java.util.Set<org.bukkit.entity.Player> getTrackedPlayers() {
        return getTrackedBy();
    }

    @Override public boolean isTrackedBy(org.bukkit.entity.Player player) {
        if (player == null || !player.isOnline()) return false;
        for (var viewer : getTrackedBy()) if (viewer == player) return true;
        return false;
    }

    @Override
    public void sendBlockDamage(org.bukkit.Location p0, float p1, org.bukkit.entity.Entity p2) {
        BlockPreview.damage(this, p0, p1, p2);
    }

    @Override
    public void sendBlockDamage(org.bukkit.Location p0, float p1, int p2) {
        BlockPreview.damage(this, p0, p1, p2);
    }

    @Override
    public void sendBlockDamage(org.bukkit.Location p0, float p1) {
        BlockPreview.damage(this, p0, p1, this);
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
        // Main tick sends the existing inventory codec's authoritative contents.
        requestedInventorySync = true;
    }

    @Override
    public void setExpCooldown(int p0) {
        changeExpCooldown(p0, org.bukkit.event.player.PlayerExpCooldownChangeEvent.ChangeReason.PLUGIN);
    }

    public void changeExpCooldown(int ticks, org.bukkit.event.player.PlayerExpCooldownChangeEvent.ChangeReason reason) {
        final var plugins = BukkitBridge.pluginManager();
        if (plugins != null && org.bukkit.event.player.PlayerExpCooldownChangeEvent.getHandlerList()
                .getRegisteredListeners().length != 0) {
            final var event = new org.bukkit.event.player.PlayerExpCooldownChangeEvent(this, ticks, reason);
            plugins.call(event);
            ticks = event.getNewCooldown();
        }
        this.expCooldownUntil = com.mcchajian.rt.Bootstrap.playerTick() + Math.max(0, ticks);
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
        return (int) Math.max(0L, expCooldownUntil - com.mcchajian.rt.Bootstrap.playerTick());
    }

    @Override
    public int applyMending(int p0) {
        return com.mcchajian.rt.player.PlayerExperience.applyMending(this, p0);
    }

    @Override
    public void giveExpLevels(int p0) {
        final int previous = this.level;
        final long next = (long) this.level + p0;
        this.level = (int) Math.clamp(next, 0L, Integer.MAX_VALUE);
        if (next < 0L) {
            this.exp = 0f;
            this.totalExperience = 0;
        }
        // A1：等级变更 → 下发 0x65（与 setLevel/setExp 同一条同步通道）。
        syncExperience("giveExpLevels");
        notifyLevelChange(previous);
    }

    @Override
    public void sendSignChange(org.bukkit.Location p0, java.util.List<? extends net.kyori.adventure.text.Component> p1, boolean p2) {
        BlockPreview.sign(this, p0, p1, org.bukkit.DyeColor.BLACK, p2);
    }

    @Override
    public void sendSignChange(org.bukkit.Location p0, java.util.List<? extends net.kyori.adventure.text.Component> p1, org.bukkit.DyeColor p2, boolean p3) {
        BlockPreview.sign(this, p0, p1, p2, p3);
    }

    @Override
    public void sendSignChange(org.bukkit.Location p0, java.lang.String[] p1) {
        BlockPreview.sign(this, p0, p1, org.bukkit.DyeColor.BLACK, false);
    }

    @Override
    public void sendSignChange(org.bukkit.Location p0, java.lang.String[] p1, org.bukkit.DyeColor p2) {
        BlockPreview.sign(this, p0, p1, p2, false);
    }

    @Override
    public void sendSignChange(org.bukkit.Location p0, java.lang.String[] p1, org.bukkit.DyeColor p2, boolean p3) {
        BlockPreview.sign(this, p0, p1, p2, p3);
    }

    @Override
    public void sendSignChange(org.bukkit.Location p0, java.util.List<? extends net.kyori.adventure.text.Component> p1, org.bukkit.DyeColor p2) {
        BlockPreview.sign(this, p0, p1, p2, false);
    }

    @Override
    public void sendSignChange(org.bukkit.Location p0, java.util.List<? extends net.kyori.adventure.text.Component> p1) {
        BlockPreview.sign(this, p0, p1, org.bukkit.DyeColor.BLACK, false);
    }

    @Override
    public void sendBlockUpdate(org.bukkit.Location p0, org.bukkit.block.TileState p1) {
        throw new UnsupportedOperationException("not implemented: sendBlockUpdate（缺网络发包通道：无连接客户端）");
    }

    @Override
    public void setTotalExperience(int p0) {
        if (p0 < 0) throw new IllegalArgumentException("Total experience must not be negative");
        this.totalExperience = p0;
        syncExperience("setTotalExperience");
    }

    @Override
    public boolean getAllowFlight() {
        return abilities.state().allow();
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
    public void sendBlockChanges(java.util.Collection<org.bukkit.block.BlockState> p0) {
        BlockPreview.blocks(this, p0);
    }

    @Override
    public void sendBlockChanges(java.util.Collection<org.bukkit.block.BlockState> p0, boolean p1) {
        BlockPreview.blocks(this, p0);
    }

    @Override
    public void setAllowFlight(boolean p0) {
        requirePlayerActionThread();
        abilities.allow(p0);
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

    @Override public boolean isSprinting() { return movement.sprinting(); }
    @Override public boolean isSneaking() { return movement.sneaking(); }

    @Override public void setSprinting(boolean enabled) {
        requirePlayerActionThread();
        movement.change(PlayerMovement.SPRINT, enabled, true);
    }

    @Override public boolean isGlowing() {
        return super.isGlowing() || hasPotionEffect(org.bukkit.potion.PotionEffectType.GLOWING);
    }

    @Override public void setGlowing(boolean enabled) {
        super.setGlowing(enabled);
        movement.change(PlayerMovement.GLOW, enabled, true);
    }

    @Override public void setSneaking(boolean enabled) {
        requirePlayerActionThread();
        movement.change(PlayerMovement.SNEAK, enabled, true);
    }

    public boolean needsInputEvent(int action) { return movement.needsEvent(action); }
    public void applyInput(int action, boolean dispatch, long expires) { movement.accept(action, dispatch, expires); }

    @Override
    public void setCompassTarget(org.bukkit.Location p0) {
        this.compassTarget = p0 == null ? null : p0.clone();
    }

    @Override
    public java.net.InetSocketAddress getHAProxyAddress() {
        throw new UnsupportedOperationException("not implemented: getHAProxyAddress（缺网络连接层：本实现玩家为合成句柄，无 HAProxy 头）");
    }

    public PersonalSpawn personalSpawn() { return personalSpawn; }

    synchronized void applyPersonalRespawn(org.bukkit.Location location, boolean forced, int dimension) {
        this.personalSpawn = location == null ? null : new PersonalSpawn(location, dimension, forced);
        changedPoints |= 1;
    }

    /** Called before registration, so join listeners see an initialized player. */
    private void requireLiveProfile() {
        requirePlayerActionThread();
        if (networkEntityId <= 0 || !isOnline() ||
                com.mcchajian.rt.player.PlayerRegistry.get(networkEntityId) != this) {
            throw new IllegalStateException("No live profile for " + getName());
        }
        if (PlayerTeleports.transferring(this)) {
            throw new IllegalStateException("Cannot access playerdata during a transfer");
        }
    }

    private IllegalStateException profileError(String operation, int code) {
        final String reason = switch (code) {
            case -2 -> "file I/O failed";
            case -3, -4 -> "invalid compressed data or NBT";
            case -5 -> "verification failed";
            case -6 -> "player session unavailable";
            case -8 -> "profile size limit exceeded";
            case -9 -> "playerdata changed since it was loaded";
            default -> "invalid profile";
        };
        return new IllegalStateException("Could not " + operation + " " + getName() + " (" + code + ") " + reason);
    }

    public boolean restoreCheckpoint(int dimension, double x, double y, double z,
                                     float yaw, float pitch, int mode, int[] points,
                                     byte[] values, byte[] abilityData) {
        requireLiveProfile();
        final var targetMode = mode == -1 ? getGameMode() : org.bukkit.GameMode.getByValue(mode);
        if (targetMode == null || dimension < -1 || dimension > 2 || !Float.isFinite(yaw)
                || !Float.isFinite(pitch)) return false;
        final var restored = SavedPlayerAbilities.read(abilityData,
                new PlayerAbilities.State(targetMode, false, false, .1f, .2f).forMode(targetMode));
        if (restored == null) throw new IllegalArgumentException("Invalid saved abilities");
        final var document = values.length == 0 ? new com.mcchajian.rt.inventory.Nbt.CompoundTag()
                : com.mcchajian.rt.inventory.McPersistentDataContainer.decode(values);
        if (dimension >= 0) {
            final var world = BukkitBridge.world(dimension);
            if (world == null) return false;
            final var to = new org.bukkit.Location(world, x, y, z, yaw, pitch);
            if (!getLocation().equals(to) && !teleport(to)) return false;
        }
        if (!isOnline() || com.mcchajian.rt.player.PlayerRegistry.get(networkEntityId) != this) return false;
        abilities.reload(restored);
        reloadEntityValues(document);
        synchronized (this) {
            personalSpawn = null;
            lastDeathPoint = null;
            changedPoints = 0;
            restorePoints(points);
        }
        return true;
    }

    public void syncLoadedState() {
        sendHealthSync();
        syncExperience("loadData");
        sendToSelf(0x67, new byte[] {(byte) getInventory().getHeldItemSlot()});
        updateInventory();
    }

    public void restorePersistentData(byte[] data) {
        restoreEntityValues(data);
    }

    public byte[] savedPersistentData() {
        return savedEntityValues();
    }

    public synchronized void restorePoints(int[] data) {
        if (data == null || data.length != 12 || data[0] != 0 || changedPoints != 0) return;
        if (data[1] >= 0) {
            final var at = new org.bukkit.Location(PlayerRespawnPoints.worldFor(this, data[1]), data[2], data[3], data[4],
                    Float.intBitsToFloat(data[5]), Float.intBitsToFloat(data[6]));
            personalSpawn = new PersonalSpawn(at, data[1], data[7] != 0);
        }
        if (data[8] >= 0) {
            final var at = new org.bukkit.Location(PlayerRespawnPoints.worldFor(this, data[8]), data[9], data[10], data[11]);
            lastDeathPoint = new PersonalSpawn(at, data[8], false);
        }
    }

    /** A null snapshot leaves the original playerdata tags byte-for-byte intact. */
    public synchronized int[] savedPoints() {
        if (changedPoints == 0) return null;
        final int[] data = {changedPoints, -1, 0, 0, 0, 0, 0, 0, -1, 0, 0, 0};
        if (personalSpawn != null) {
            final var at = personalSpawn.location();
            data[1] = personalSpawn.dimension();
            data[2] = at.getBlockX();
            data[3] = at.getBlockY();
            data[4] = at.getBlockZ();
            data[5] = Float.floatToIntBits(at.getYaw());
            data[6] = Float.floatToIntBits(at.getPitch());
            data[7] = personalSpawn.forced() ? 1 : 0;
        }
        if (lastDeathPoint != null) {
            final var at = lastDeathPoint.location();
            data[8] = lastDeathPoint.dimension();
            data[9] = at.getBlockX();
            data[10] = at.getBlockY();
            data[11] = at.getBlockZ();
        }
        return data;
    }

    @Override
    public org.bukkit.Location getRespawnLocation() {
        final var saved = personalSpawn;
        return saved == null ? null : saved.location();
    }

    private int currentDimension() {
        if (networkEntityId > 0) {
            try {
                return Math.max(0, com.mcchajian.rt.NativeBridge.playerDimension(networkEntityId));
            } catch (LinkageError unavailable) {
                // Pure Java API tests do not attach a world store.
            }
        }
        return 0;
    }

    @Override
    public void setRespawnLocation(org.bukkit.Location location, boolean forced) {
        PlayerRespawnPoints.change(this, location, forced, PlayerRespawnPoints.dimensionOf(this, location),
                org.bukkit.event.player.PlayerSpawnChangeEvent.Cause.PLUGIN);
    }

    @Override
    public void setRespawnLocation(org.bukkit.Location location) {
        setRespawnLocation(location, false);
    }

    @Override
    public boolean performCommand(java.lang.String p0) {
        if (p0 == null) throw new IllegalArgumentException("command cannot be null");
        requirePlayerActionThread();
        return org.bukkit.Bukkit.dispatchCommand(this, p0);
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
        return PlayerPearls.owned(this);
    }

    @Override
    public org.bukkit.Input getCurrentInput() { return movement.input(); }

    @Override
    public void stopAllSounds() {
        WorldEffects.stop(this, null, null);
    }

    @Override
    public void sendBlockChange(org.bukkit.Location p0, org.bukkit.Material p1, byte p2) {
        BlockPreview.change(this, p0, p1, p2);
    }

    @Override
    public void sendBlockChange(org.bukkit.Location p0, org.bukkit.block.data.BlockData p1) {
        BlockPreview.change(this, p0, BlockPreview.state(p1));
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
    public void sendMultiBlockChange(java.util.Map<? extends io.papermc.paper.math.Position, org.bukkit.block.data.BlockData> p0) {
        BlockPreview.blocks(this, p0);
    }

    @Override
    public void sendMultiBlockChange(java.util.Map<? extends io.papermc.paper.math.Position, org.bukkit.block.data.BlockData> p0, boolean p1) {
        BlockPreview.blocks(this, p0);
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
        setRespawnLocation(p0, p1);
    }

    @Override
    public void setBedSpawnLocation(org.bukkit.Location p0) {
        setRespawnLocation(p0);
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
        return abilities.previous();
    }

    @Override
    public int getClientViewDistance() {
        if (networkEntityId > 0) {
            final int requested = com.mcchajian.rt.NativeBridge.playerViewDistance(networkEntityId, true);
            if (requested > 0) return requested;
        }
        return getViewDistance();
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
        return getViewDistance();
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
        sendExperienceChange(p0, getLevel());
    }

    @Override
    public void sendExperienceChange(float p0, int p1) {
        if (!Float.isFinite(p0) || p0 < 0 || p0 > 1 || p1 < 0) {
            throw new IllegalArgumentException("Expected progress in [0, 1] and non-negative level");
        }
        if (networkEntityId > 0 && isOnline()) {
            sendToSelf(PACKET_SET_EXPERIENCE, experiencePayload(p0, p1, getTotalExperience()));
        }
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
        return getWorld().getSimulationDistance();
    }

    @Override
    public net.kyori.adventure.util.TriState hasFlyingFallDamage() {
        return this.flyingFallDamage;
    }

    @Override
    public int getSendViewDistance() {
        return getViewDistance();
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
        long start = lastMeleeTick;
        if (start == Long.MIN_VALUE) return 1.0f;
        long elapsed = Math.max(0L, hostTickNow() - start);
        return (float) Math.clamp((elapsed + (double) p0) / getCooldownPeriod(), 0, 1);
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
        requirePlayerActionThread();
        abilities.fly(p0);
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
        if (p0 == null || p1 == null) throw new IllegalArgumentException("Missing plugin or entity");
        if (p1 instanceof org.bukkit.entity.Player player) showPlayer(p0, player);
    }

    @Override
    public void hideEntity(org.bukkit.plugin.Plugin p0, org.bukkit.entity.Entity p1) {
        if (p0 == null || p1 == null) throw new IllegalArgumentException("Missing plugin or entity");
        if (p1 instanceof org.bukkit.entity.Player player) hidePlayer(p0, player);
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
        return abilities.state().flying();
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
        requirePlayerActionThread();
        abilities.speed(p0, true);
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
        requirePlayerActionThread();
        abilities.speed(p0, false);
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7, double p8, java.lang.Object p9, boolean p10) {
        WorldEffects.spawn(getWorld(), this, null, null, p0, new org.bukkit.Location(getWorld(), p1, p2, p3),
                p4, p5, p6, p7, p8, p9, p10);
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, java.lang.Object p5) {
        WorldEffects.spawn(getWorld(), this, null, null, p0, new org.bukkit.Location(getWorld(), p1, p2, p3),
                p4, 0.0, 0.0, 0.0, 1.0, p5, false);
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5) {
        WorldEffects.spawn(getWorld(), this, null, null, p0, p1,
                p2, p3, p4, p5, 1.0, null, false);
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7) {
        WorldEffects.spawn(getWorld(), this, null, null, p0, new org.bukkit.Location(getWorld(), p1, p2, p3),
                p4, p5, p6, p7, 1.0, null, false);
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5, java.lang.Object p6) {
        WorldEffects.spawn(getWorld(), this, null, null, p0, p1,
                p2, p3, p4, p5, 1.0, p6, false);
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, java.lang.Object p3) {
        WorldEffects.spawn(getWorld(), this, null, null, p0, p1,
                p2, 0.0, 0.0, 0.0, 1.0, p3, false);
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4) {
        WorldEffects.spawn(getWorld(), this, null, null, p0, new org.bukkit.Location(getWorld(), p1, p2, p3),
                p4, 0.0, 0.0, 0.0, 1.0, null, false);
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2) {
        WorldEffects.spawn(getWorld(), this, null, null, p0, p1,
                p2, 0.0, 0.0, 0.0, 1.0, null, false);
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5, double p6, java.lang.Object p7) {
        WorldEffects.spawn(getWorld(), this, null, null, p0, p1,
                p2, p3, p4, p5, p6, p7, false);
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7, double p8, java.lang.Object p9) {
        WorldEffects.spawn(getWorld(), this, null, null, p0, new org.bukkit.Location(getWorld(), p1, p2, p3),
                p4, p5, p6, p7, p8, p9, false);
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5, double p6) {
        WorldEffects.spawn(getWorld(), this, null, null, p0, p1,
                p2, p3, p4, p5, p6, null, false);
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5, double p6, java.lang.Object p7, boolean p8) {
        WorldEffects.spawn(getWorld(), this, null, null, p0, p1,
                p2, p3, p4, p5, p6, p7, p8);
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7, java.lang.Object p8) {
        WorldEffects.spawn(getWorld(), this, null, null, p0, new org.bukkit.Location(getWorld(), p1, p2, p3),
                p4, p5, p6, p7, 1.0, p8, false);
    }

    @Override
    public void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7, double p8) {
        WorldEffects.spawn(getWorld(), this, null, null, p0, new org.bukkit.Location(getWorld(), p1, p2, p3),
                p4, p5, p6, p7, p8, null, false);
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
        return abilities.state().walkSpeed();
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
    public void sendHealthUpdate(double health, int food, float saturation) {
        if (!Double.isFinite(health) || !Float.isFinite(saturation)) {
            throw new IllegalArgumentException("Health and saturation must be finite");
        }
        sendHealthSync(health, food, saturation);
    }

    @Override
    public void sendHealthUpdate() {
        sendHealthSync();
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
        if (networkEntityId > 0) {
            final int actual = com.mcchajian.rt.NativeBridge.playerViewDistance(networkEntityId, false);
            if (actual > 0) return actual;
        }
        return getWorld().getViewDistance();
    }

    @Override
    public float getFlySpeed() {
        return abilities.state().flySpeed();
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
        var speed = getAttribute(org.bukkit.attribute.Attribute.ATTACK_SPEED);
        double rate = speed == null ? 4 : speed.getValue();
        if (inventory instanceof com.mcchajian.rt.inventory.PlayerInventoryImpl actual) {
            rate += actual.heldCombatData().attackSpeed();
        }
        return (float) (20.0 / Math.clamp(rate, 0, 1024));
    }

    @Override
    public void resetCooldown() {
        lastMeleeTick = hostTickNow();
    }

    @Override
    public java.util.Set<org.bukkit.Chunk> getSentChunks() {
        if (networkEntityId <= 0 || !isOnline() || !(getWorld() instanceof McWorld active)) {
            return java.util.Set.of();
        }
        final long[] keys = com.mcchajian.rt.NativeBridge.playerSentChunks(
                networkEntityId, active.dimensionId());
        final var chunks = new java.util.LinkedHashSet<org.bukkit.Chunk>(keys.length);
        for (long key : keys) chunks.add(active.chunkHandle((int) key, (int) (key >>> 32)));
        return java.util.Collections.unmodifiableSet(chunks);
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
    public java.util.Set<Long> getSentChunkKeys() {
        if (networkEntityId <= 0 || !isOnline()) return java.util.Set.of();
        final long[] keys = com.mcchajian.rt.NativeBridge.playerSentChunks(networkEntityId, -1);
        final var result = new java.util.LinkedHashSet<Long>(keys.length);
        for (long key : keys) result.add(key);
        return java.util.Collections.unmodifiableSet(result);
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
    public boolean isChunkSent(long key) {
        return networkEntityId > 0 && isOnline() && com.mcchajian.rt.NativeBridge.playerSeesChunk(
                networkEntityId, -1, (int) key, (int) (key >>> 32));
    }

    @Override
    public boolean isChunkSent(org.bukkit.Chunk chunk) {
        return chunk != null && chunk.getWorld() instanceof McWorld source
                && BukkitBridge.world(source.dimensionId()) == source
                && seesChunk(source, chunk.getX(), chunk.getZ());
    }

    boolean seesChunk(McWorld source, int x, int z) {
        return networkEntityId > 0 && isOnline() && com.mcchajian.rt.NativeBridge.playerSeesChunk(
                networkEntityId, source.dimensionId(), x, z);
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
        requirePlayerActionThread();
        return sleep.apiSleep(p0, p1);
    }

    @Override
    public org.bukkit.Location getPotentialRespawnLocation() {
        // 真实实现：已设置的 respawn 点优先，否则用世界的真实出生点（McWorld.getSpawnLocation）。
        final var location = getRespawnLocation();
        if (location != null) return location;
        final var world = PlayerRespawnPoints.worldFor(this, 0);
        return world == null ? null : world.getSpawnLocation();
    }

    @Override
    public org.bukkit.inventory.InventoryView openGrindstone(org.bukkit.Location p0, boolean p1) {
        throw new UnsupportedOperationException("not implemented: openGrindstone（缺 GUI/容器界面子系统：无 InventoryView 实现）");
    }

    @Override
    public void setUnsaturatedRegenRate(int p0) {
        foodData.unsaturatedRate = p0;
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
        return com.mcchajian.rt.player.PlayerProgression.knowsRecipe(this, p0);
    }

    @Override
    public void setShoulderEntityRight(org.bukkit.entity.Entity p0) {
        // no-op
    }

    @Override
    public synchronized void setLastDeathLocation(org.bukkit.Location location) {
        lastDeathPoint = location == null ? null :
                new PersonalSpawn(location, PlayerRespawnPoints.dimensionOf(this, location), false);
        changedPoints |= 2;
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
        foodData.saturatedRate = p0;
    }

    @Override
    public int getUnsaturatedRegenRate() {
        return foodData.unsaturatedRate;
    }

    @Override
    public org.bukkit.entity.Entity releaseRightShoulderEntity() {
        throw new UnsupportedOperationException("not implemented: releaseRightShoulderEntity（缺鹦鹉/肩部实体子系统：native 无肩部实体状态）");
    }

    @Override
    public org.bukkit.Location getPotentialBedLocation() {
        var proposed = sleep.proposed();
        return proposed == null ? getRespawnLocation() : proposed;
    }

    @Override
    public java.util.Set<org.bukkit.NamespacedKey> getDiscoveredRecipes() {
        return com.mcchajian.rt.player.PlayerProgression.knownRecipes(this);
    }

    @Override
    public int getSaturatedRegenRate() {
        return foodData.saturatedRate;
    }

    @Override
    public org.bukkit.Location getLastDeathLocation() {
        final var point = lastDeathPoint;
        return point == null ? null : point.location();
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
        return menus.current();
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
        return enderChest;
    }

    public com.mcchajian.rt.inventory.PlayerMenus menuController() { return menus; }

    public com.mcchajian.rt.inventory.EnderChestInventory personalStorage() {
        return enderChest;
    }

    @Override
    public void openInventory(org.bukkit.inventory.InventoryView p0) {
        menus.open(p0);
    }

    @Override
    public org.bukkit.inventory.InventoryView openInventory(org.bukkit.inventory.Inventory p0) {
        return menus.open(p0);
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
        return menus.current().setProperty(p0, p1);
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
        this.exhaustion = Float.isFinite(p0) ? Math.clamp(p0, 0f, 40f) : 0f;
    }

    @Override
    public org.bukkit.inventory.ItemStack getItemOnCursor() {
        return menus.current().getCursor();
    }

    @Override
    public float getSaturation() {
        return this.saturation;
    }

    @Override
    public int discoverRecipes(java.util.Collection p0) {
        requirePlayerActionThread();
        return com.mcchajian.rt.player.PlayerProgression.changeRecipes(this, p0, true);
    }

    @Override
    public boolean hasCooldown(org.bukkit.Material p0) {
        return getCooldown(p0) > 0;
    }

    @Override
    public boolean hasCooldown(org.bukkit.inventory.ItemStack p0) {
        return getCooldown(p0) > 0;
    }

    @Override
    public boolean isDeeplySleeping() {
        return sleep.deep();
    }

    @Override
    public void setSaturation(float p0) {
        this.saturation = Float.isFinite(p0) ? Math.clamp(p0, 0f, 20f) : 0f;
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

    boolean teleporting;
    private static final org.bukkit.event.player.PlayerTeleportEvent.TeleportCause PLUGIN_TELEPORT =
            org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN;

    @Override public boolean teleport(org.bukkit.Location to) {
        return PlayerTeleports.move(this, to, PLUGIN_TELEPORT, null);
    }

    @Override public boolean teleport(org.bukkit.Location to,
                                      org.bukkit.event.player.PlayerTeleportEvent.TeleportCause cause) {
        return PlayerTeleports.move(this, to, cause, null);
    }

    @Override public boolean teleport(org.bukkit.Location to, io.papermc.paper.entity.TeleportFlag... flags) {
        return PlayerTeleports.move(this, to, PLUGIN_TELEPORT, flags);
    }

    @Override public boolean teleport(org.bukkit.Location to,
                                      org.bukkit.event.player.PlayerTeleportEvent.TeleportCause cause,
                                      io.papermc.paper.entity.TeleportFlag... flags) {
        return PlayerTeleports.move(this, to, cause, flags);
    }

    @Override public boolean teleport(org.bukkit.entity.Entity target) {
        return teleport(target.getLocation());
    }

    @Override public boolean teleport(org.bukkit.entity.Entity target,
                                      org.bukkit.event.player.PlayerTeleportEvent.TeleportCause cause) {
        return teleport(target.getLocation(), cause);
    }

    @Override public java.util.concurrent.CompletableFuture<Boolean> teleportAsync(org.bukkit.Location to) {
        return PlayerTeleports.async(this, to, PLUGIN_TELEPORT, null);
    }

    @Override public java.util.concurrent.CompletableFuture<Boolean> teleportAsync(
            org.bukkit.Location to, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause cause) {
        return PlayerTeleports.async(this, to, cause, null);
    }

    @Override public java.util.concurrent.CompletableFuture<Boolean> teleportAsync(
            org.bukkit.Location to, io.papermc.paper.entity.TeleportFlag... flags) {
        return PlayerTeleports.async(this, to, PLUGIN_TELEPORT, flags);
    }

    @Override public java.util.concurrent.CompletableFuture<Boolean> teleportAsync(
            org.bukkit.Location to, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause cause,
            io.papermc.paper.entity.TeleportFlag... flags) {
        return PlayerTeleports.async(this, to, cause, flags);
    }

    /** Same-world commit, after all listeners. The slot cannot be retired during the write. */
    boolean commitTeleport(org.bukkit.Location to, int relatives) {
        synchronized (PASSENGER_LOCK) {
            if (!online || POOL_BASE == 0 || poolSlot < 0 || to.getWorld() != getWorld()) return false;
            long address = POOL_BASE + (long) poolSlot * POOL_SLOT_BYTES;
            if ((com.mcchajian.rt.UnsafeAccess.getLong(address) & 0xFFFFFFFFL) == 0L) return false;
            applyNetworkPosition(to.getX(), to.getY(), to.getZ(), to.getYaw(), to.getPitch());
        }
        water.relocated();
        if (networkEntityId > 0) sendServerTeleport(to.getX(), to.getY(), to.getZ(), relatives);
        return true;
    }

    /** Apply the native Join Game mode before publishing this player to Bukkit. */
    public void initializeNetworkGameMode(final int mode) {
        abilities.initialize(PlayerAbilities.gameMode(mode));
    }

    @Override public org.bukkit.GameMode getGameMode() { return abilities.state().mode(); }

    @Override
    public void setGameMode(org.bukkit.GameMode mode) {
        requirePlayerActionThread();
        abilities.mode(mode, org.bukkit.event.player.PlayerGameModeChangeEvent.Cause.PLUGIN, null, 0);
    }

    public boolean setCommandGameMode(org.bukkit.GameMode mode, org.bukkit.command.CommandSender sender) {
        requirePlayerActionThread();
        return abilities.mode(mode, org.bukkit.event.player.PlayerGameModeChangeEvent.Cause.COMMAND, sender, 0);
    }

    @Override
    public int getExpToLevel() {
        // 真实计算：vanilla 升级所需总经验（按当前等级分段公式）。
        return expToNextLevel(this.level);
    }

    @Override
    public boolean discoverRecipe(org.bukkit.NamespacedKey p0) {
        if (p0 == null) throw new IllegalArgumentException("recipe cannot be null");
        return discoverRecipes(java.util.List.of(p0)) > 0;
    }

    @Override
    public boolean undiscoverRecipe(org.bukkit.NamespacedKey p0) {
        if (p0 == null) throw new IllegalArgumentException("recipe cannot be null");
        return undiscoverRecipes(java.util.List.of(p0)) > 0;
    }

    @Override
    public void setCooldown(org.bukkit.inventory.ItemStack p0, int p1) {
        var group = PlayerItemUse.group(p0);
        itemUse.setCooldown(p0.getType(), group, p1);
    }

    @Override
    public void setCooldown(net.kyori.adventure.key.Key p0, int p1) {
        itemUse.setCooldown(null, p0, p1);
    }

    @Override
    public void setCooldown(org.bukkit.Material p0, int p1) {
        itemUse.setCooldown(p0, PlayerItemUse.group(p0), p1);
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
        return itemUse.cooldown(PlayerItemUse.group(p0));
    }

    @Override
    public int getCooldown(org.bukkit.Material p0) {
        return itemUse.cooldown(PlayerItemUse.group(p0));
    }

    @Override
    public int getCooldown(net.kyori.adventure.key.Key p0) {
        return itemUse.cooldown(p0);
    }

    @Override
    public int getSleepTicks() {
        return sleep.ticks();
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
        menus.close(p0);
    }

    @Override
    public void closeInventory() {
        menus.close(org.bukkit.event.inventory.InventoryCloseEvent.Reason.PLUGIN);
    }

    @Override
    public void setItemOnCursor(org.bukkit.inventory.ItemStack p0) {
        menus.current().setCursor(p0);
    }

    @Override
    public org.bukkit.Location getBedLocation() {
        return sleep.position();
    }

    @Override
    public boolean isHandRaised() {
        return itemUse.raised();
    }

    @Override
    public float getAttackCooldown() {
        return getCooledAttackStrength(0.5f);
    }

    @Override
    public int undiscoverRecipes(java.util.Collection p0) {
        requirePlayerActionThread();
        return com.mcchajian.rt.player.PlayerProgression.changeRecipes(this, p0, false);
    }

    @Override
    public void wakeup(boolean p0) {
        requirePlayerActionThread();
        sleep.wakeup(p0);
    }

    @Override
    public boolean isBlocking() {
        return itemUse.blocking();
    }

    @Override
    public org.bukkit.entity.Item dropItem(int index, int amount) {
        return dropItem(index, amount, false, null);
    }

    @Override
    public org.bukkit.entity.Item dropItem(int index) {
        return dropItem(index, Integer.MAX_VALUE);
    }

    @Override
    public boolean dropItem(boolean all) {
        return hands.fromSlot(-1, org.bukkit.inventory.EquipmentSlot.HAND,
                all ? Integer.MAX_VALUE : 1, false, null) != null;
    }

    @Override
    public org.bukkit.entity.Item dropItem(org.bukkit.inventory.EquipmentSlot slot, int amount,
            boolean around, java.util.function.Consumer<org.bukkit.entity.Item> before) {
        if (slot == null) throw new IllegalArgumentException("Missing equipment slot");
        return hands.fromSlot(-1, slot, amount, around, before);
    }

    @Override
    public org.bukkit.entity.Item dropItem(org.bukkit.inventory.ItemStack item) {
        return dropItem(item, false, null);
    }

    @Override
    public org.bukkit.entity.Item dropItem(org.bukkit.inventory.EquipmentSlot slot, int amount) {
        return dropItem(slot, amount, false, null);
    }

    @Override
    public org.bukkit.entity.Item dropItem(org.bukkit.inventory.ItemStack item, boolean around,
            java.util.function.Consumer<org.bukkit.entity.Item> before) {
        return hands.stack(item, around, before);
    }

    @Override
    public org.bukkit.entity.Item dropItem(int index, int amount, boolean around,
            java.util.function.Consumer<org.bukkit.entity.Item> before) {
        if (index < 0) throw new IllegalArgumentException("Invalid inventory slot " + index);
        return hands.fromSlot(index, null, amount, around, before);
    }

    @Override
    public org.bukkit.entity.Item dropItem(org.bukkit.inventory.EquipmentSlot slot) {
        return dropItem(slot, Integer.MAX_VALUE);
    }

    @Override
    public int getStarvationRate() {
        return foodData.starvationRate;
    }

    @Override
    public void setStarvationRate(int p0) {
        foodData.starvationRate = p0;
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
        clearPotionAbsorption();
        return clearAllEffects();
    }

    @Override
    public int getActiveItemUsedTime() {
        return itemUse.elapsed();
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
        itemUse.delay(p0);
    }

    @Override
    public void setRemoveWhenFarAway(boolean p0) {
        this.removeWhenFarAway = p0;
    }

    @Override
    public java.util.List getLastTwoTargetBlocks(java.util.Set p0, int p1) {
        return PlayerSight.line(this, p0, p1, 2);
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
        return getTargetBlockExact(p0, org.bukkit.FluidCollisionMode.NEVER);
    }

    @Override
    public org.bukkit.block.Block getTargetBlockExact(int p0, org.bukkit.FluidCollisionMode p1) {
        var hit = rayTraceBlocks(p0, p1);
        return hit == null ? null : hit.getHitBlock();
    }

    @Override
    public int getNextArrowRemoval() {
        return this.nextArrowRemoval;
    }

    @Override
    public int getShieldBlockingDelay() {
        return itemUse.delay();
    }

    @Override
    public void completeUsingActiveItem() {
        itemUse.complete();
    }

    @Override
    public org.bukkit.Sound getFallDamageSoundSmall() {
        throw new UnsupportedOperationException("not implemented: getFallDamageSoundSmall（缺实体音效表：Sound 常量按实体类型不同，native/数据仓无该表）");
    }

    @Override
    public int getItemUseRemainingTime() {
        return itemUse.remaining();
    }

    @Override
    public void setNextBeeStingerRemoval(int p0) {
        this.nextBeeStingerRemoval = Math.max(0, p0);
    }

    @Override
    public boolean canBreatheUnderwater() {
        // This reports an intrinsic entity trait. Effects are evaluated during breathing.
        return false;
    }

    @Override
    public com.destroystokyo.paper.entity.TargetEntityInfo getTargetEntityInfo(int p0, boolean p1) {
        var hit = rayTraceEntities(p0, p1);
        return hit == null ? null : new com.destroystokyo.paper.entity.TargetEntityInfo(
                hit.getHitEntity(), hit.getHitPosition());
    }

    @Override
    public com.destroystokyo.paper.entity.TargetEntityInfo getTargetEntityInfo(int p0) {
        return getTargetEntityInfo(p0, false);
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
        return itemUse.remaining();
    }

    @Override
    public void setActiveItemRemainingTime(int p0) {
        itemUse.remaining(p0);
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
        return movement.gliding();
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
        return movement.swimming();
    }

    @Override
    public org.bukkit.entity.Player getKiller() {
        // 真实实现：最近一次被玩家击杀的记录（null = 未被玩家击杀，是真实初值）。
        return this.killer;
    }

    @Override
    public void setGliding(boolean p0) {
        requirePlayerActionThread();
        movement.change(PlayerMovement.GLIDE, p0, true);
    }

    @Override
    public boolean isSleeping() {
        return sleep.sleeping();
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
        requirePlayerActionThread();
        water.maximum = Math.max(0, p0);
    }

    @Override
    public int getItemInUseTicks() {
        return itemUse.remaining();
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
        var hit = rayTraceBlocks(p0, p1);
        return hit == null ? null : hit.getHitBlockFace();
    }

    @Override
    public org.bukkit.block.BlockFace getTargetBlockFace(int p0) {
        return getTargetBlockFace(p0, org.bukkit.FluidCollisionMode.NEVER);
    }

    @Override
    public org.bukkit.block.BlockFace getTargetBlockFace(int p0, com.destroystokyo.paper.block.TargetBlockInfo.FluidMode p1) {
        return getTargetBlockFace(p0, p1.bukkit);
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
        return PlayerSight.line(this, p0, p1, 0);
    }

    @Override
    public int getRemainingAir() {
        return water.remaining;
    }

    @Override
    public int getMaximumAir() {
        return water.maximum;
    }

    @Override
    public com.destroystokyo.paper.block.TargetBlockInfo getTargetBlockInfo(int p0) {
        return getTargetBlockInfo(p0, com.destroystokyo.paper.block.TargetBlockInfo.FluidMode.NEVER);
    }

    @Override
    public com.destroystokyo.paper.block.TargetBlockInfo getTargetBlockInfo(int p0, com.destroystokyo.paper.block.TargetBlockInfo.FluidMode p1) {
        var hit = rayTraceBlocks(p0, p1.bukkit);
        return hit == null ? null : new com.destroystokyo.paper.block.TargetBlockInfo(
                hit.getHitBlock(), hit.getHitBlockFace());
    }

    @Override
    public org.bukkit.util.RayTraceResult rayTraceEntities(int p0) {
        return rayTraceEntities(p0, false);
    }

    @Override
    public org.bukkit.util.RayTraceResult rayTraceEntities(int p0, boolean p1) {
        return PlayerSight.target(this, p0, p1);
    }

    @Override
    public void setArrowCooldown(int p0) {
        this.arrowCooldown = Math.max(0, p0);
    }

    @Override
    public void setRemainingAir(int p0) {
        requirePlayerActionThread();
        water.air(p0);
    }

    @Override
    public double getEyeHeight(boolean ignorePose) {
        return ignorePose ? 1.62d : getEyeHeight();
    }

    private volatile float publishedScale = 1.0f;

    private float currentScale() {
        return publishedScale;
    }

    @Override public org.bukkit.entity.Pose getPose() {
        var pose = super.getPose();
        if (hasFixedPose() || pose != org.bukkit.entity.Pose.STANDING) return pose;
        if (isSleeping()) return org.bukkit.entity.Pose.SLEEPING;
        if (isGliding()) return org.bukkit.entity.Pose.FALL_FLYING;
        if (isSwimming()) return org.bukkit.entity.Pose.SWIMMING;
        if (isRiptiding()) return org.bukkit.entity.Pose.SPIN_ATTACK;
        return isSneaking() ? org.bukkit.entity.Pose.SNEAKING : pose;
    }

    @Override public double getEyeHeight() {
        return switch (getPose()) {
            case SLEEPING -> 0.2f;
            case DYING -> 1.62f;
            case SWIMMING, SPIN_ATTACK, FALL_FLYING -> 0.4f * currentScale();
            case SNEAKING -> 1.27f * currentScale();
            default -> (float) defaultEyeHeight() * currentScale();
        };
    }

    @Override public double getHeight() {
        return switch (getPose()) {
            case SLEEPING, DYING -> 0.2f;
            case SWIMMING, SPIN_ATTACK, FALL_FLYING -> 0.6f * currentScale();
            case SNEAKING -> 1.5f * currentScale();
            default -> (float) super.getHeight() * currentScale();
        };
    }

    @Override public double getWidth() {
        return switch (getPose()) {
            case SLEEPING, DYING -> 0.2f;
            default -> (float) super.getWidth() * currentScale();
        };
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
        itemUse.remaining(p0);
    }

    @Override
    public org.bukkit.block.Block getTargetBlock(int p0) {
        return getTargetBlockExact(p0);
    }

    @Override
    public org.bukkit.block.Block getTargetBlock(int p0, com.destroystokyo.paper.block.TargetBlockInfo.FluidMode p1) {
        return getTargetBlockExact(p0, p1.bukkit);
    }

    @Override
    public org.bukkit.block.Block getTargetBlock(java.util.Set p0, int p1) {
        return PlayerSight.line(this, p0, p1, 1).getFirst();
    }

    @Override
    public void setNoDamageTicks(int p0) {
        // P22：写 C++ 战斗侧车（从当前宿主 tick 起算；<=0 清除），0 JNI。
        super.setNoDamageTicks(p0);
    }

    @Override
    public org.bukkit.inventory.ItemStack getItemInUse() {
        return itemUse.item();
    }

    @Override
    public boolean isOnGround() {
        int id = getNetworkEntityId();
        return id > 0 && com.mcchajian.rt.NativeBridge.playerOnGround(id);
    }

    @Override public boolean isUnderWater() { return water.submerged(); }
    @Override public boolean isInWater() { return water.intersects(1); }
    @Override public boolean isInLava() { return water.intersects(2); }
    @Override public boolean isInBubbleColumn() { return water.at(org.bukkit.Material.BUBBLE_COLUMN); }
    @Override public boolean isInPowderedSnow() { return water.at(org.bukkit.Material.POWDER_SNOW); }
    @Override public boolean isInWaterOrBubbleColumn() { return isInWater() || isInBubbleColumn(); }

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
        var hit = rayTraceEntities(p0, p1);
        return hit == null ? null : hit.getHitEntity();
    }

    @Override
    public org.bukkit.entity.Entity getTargetEntity(int p0) {
        return getTargetEntity(p0, false);
    }

    @Override
    public org.bukkit.util.RayTraceResult rayTraceBlocks(double p0, org.bukkit.FluidCollisionMode p1) {
        var eye = getEyeLocation();
        return getWorld().rayTraceBlocks(eye, eye.getDirection(), p0, p1);
    }

    @Override
    public org.bukkit.util.RayTraceResult rayTraceBlocks(double p0) {
        return rayTraceBlocks(p0, org.bukkit.FluidCollisionMode.NEVER);
    }

    @Override
    public void removePotionEffect(org.bukkit.potion.PotionEffectType p0) {
        // 真实移除：释放 ext 侧车中该类型的效果槽（C++ tick 下一轮发 0x4C）。
        clearEffect(p0);
        if (p0 == org.bukkit.potion.PotionEffectType.ABSORPTION) clearPotionAbsorption();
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
        itemUse.begin(p0);
    }

    @Override
    public boolean hasLineOfSight(org.bukkit.Location p0) {
        return PlayerSight.sees(this, p0);
    }

    @Override
    public boolean hasLineOfSight(org.bukkit.entity.Entity p0) {
        return PlayerSight.sees(this, p0);
    }

    @Override
    public org.bukkit.inventory.ItemStack getActiveItem() {
        var current = itemUse.item();
        return current != null ? current : new org.bukkit.inventory.ItemStack(org.bukkit.Material.AIR);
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

    private void swingHand(boolean offHand) {
        requirePlayerActionThread();
        final int id = getNetworkEntityId();
        if (id <= 0 || !isOnline() || com.mcchajian.rt.player.PlayerRegistry.get(id) != this) return;
        try {
            com.mcchajian.rt.NativeBridge.publishPlayerSwing(id, offHand);
        } catch (UnsatisfiedLinkError olderHost) {
            var data = new java.io.ByteArrayOutputStream(6);
            writeVarInt(data, id);
            data.write(offHand ? 3 : 0);
            final byte[] packet = data.toByteArray();
            sendToSelf(0x02, packet);
            for (final var peer : getTrackedBy()) {
                com.mcchajian.rt.chat.MessageBridge.sendTo(peer.getEntityId(), 0x02, packet);
            }
        }
    }

    @Override public void swingOffHand() { swingHand(true); }

    @Override
    public void setSwimming(boolean p0) {
        requirePlayerActionThread();
        water.swimming(p0, false);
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

    @Override public void swingMainHand() { swingHand(false); }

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
        return itemUse.hand();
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
        return itemUse.hand();
    }

    @Override
    public org.bukkit.Color getWaypointColor() {
        throw new UnsupportedOperationException("not implemented: getWaypointColor（缺定位点/地图标记子系统）");
    }

    @Override
    public void clearActiveItem() {
        itemUse.clear(false);
    }

    @Override
    public boolean hasActiveItem() {
        return itemUse.raised();
    }

    @Override
    public int getHandRaisedTime() {
        return itemUse.elapsed();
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

    // Dig START is received on the connection thread. Publish final values instead
    // of creating or iterating mutable AttributeInstance maps from that thread.
    private volatile double miningEfficiency;
    private volatile double blockBreakSpeed = 1.0;
    private volatile double submergedMiningSpeed = 0.2;

    double miningAttribute(org.bukkit.attribute.Attribute type) {
        if (type == org.bukkit.attribute.Attribute.MINING_EFFICIENCY) return miningEfficiency;
        if (type == org.bukkit.attribute.Attribute.BLOCK_BREAK_SPEED) return blockBreakSpeed;
        if (type == org.bukkit.attribute.Attribute.SUBMERGED_MINING_SPEED) return submergedMiningSpeed;
        throw new IllegalArgumentException("Not a mining attribute");
    }

    /** 属性实例变更回调（base/modifier 变化）：驱动 max_health 真实效果并下发 0x81。 */
    void onAttributeChanged(final AttributeInstanceImpl instance) {
        if (instance == null) {
            return;
        }
        if (instance.getAttribute() == org.bukkit.attribute.Attribute.MAX_HEALTH) {
            applyMaxHealthValue(instance.getValue());
        } else if (instance.getAttribute() == org.bukkit.attribute.Attribute.SCALE) {
            publishedScale = (float) Math.clamp(instance.getValue(), 0.0625d, 16.0d);
        } else if (instance.getAttribute() == org.bukkit.attribute.Attribute.MINING_EFFICIENCY) {
            miningEfficiency = instance.getValue();
        } else if (instance.getAttribute() == org.bukkit.attribute.Attribute.BLOCK_BREAK_SPEED) {
            blockBreakSpeed = instance.getValue();
        } else if (instance.getAttribute() == org.bukkit.attribute.Attribute.SUBMERGED_MINING_SPEED) {
            submergedMiningSpeed = instance.getValue();
        }
        // Restoring a saved walk speed happens before Join Game and before
        // this player's slot is published. The initial 0x3E carries that value.
        if (instance.getAttribute() != org.bukkit.attribute.Attribute.MOVEMENT_SPEED ||
                com.mcchajian.rt.player.PlayerRegistry.get(networkEntityId) == this) {
            sendAttributeUpdate(instance);
        }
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
        sendHealthSync(health, getFoodLevel(), getSaturation());
    }

    private void sendHealthSync(double health, int food, float saturation) {
        if (this.networkEntityId <= 0) return;
        final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(12);
        writeF32(out, (float) health);
        writeVarInt(out, Math.max(0, Math.min(20, food)));
        writeF32(out, saturation);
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
    public void setAbsorptionAmount(double value) {
        if (!(value >= 0) || !Float.isFinite((float) value)) {
            throw new IllegalArgumentException("Absorption must be finite and nonnegative");
        }
        potionAbsorption = Math.min(potionAbsorption, value);
        publishAbsorption(value);
    }

    void consumeAbsorption(double points) {
        potionAbsorption = Math.max(0, potionAbsorption - points);
        publishAbsorption(Math.max(0, absorptionAmount - points));
    }

    private void clearPotionAbsorption() {
        absorptionExpiry = 0;
        if (potionAbsorption <= 0) return;
        double left = Math.max(0, absorptionAmount - potionAbsorption);
        potionAbsorption = 0;
        publishAbsorption(left);
    }

    private void publishAbsorption(double value) {
        if (absorptionAmount == value) return;
        absorptionAmount = value;
        if (networkEntityId <= 0) return;
        var out = new java.io.ByteArrayOutputStream(12);
        writeVarInt(out, networkEntityId);
        out.write(17); // Player.DATA_PLAYER_ABSORPTION_ID after Entity/LivingEntity/Avatar
        out.write(3);  // EntityDataSerializers.FLOAT
        writeF32(out, (float) value);
        out.write(255);
        try {
            com.mcchajian.rt.chat.MessageBridge.sendTo(networkEntityId, 0x61, out.toByteArray());
        } catch (UnsatisfiedLinkError standalone) {
            // No connection when running the standalone Bukkit adapter.
        }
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
    public void setHealth(double health) {
        // A direct health write is not a damage event. Do not attribute a later
        // plugin-induced death to an unrelated hit earlier in this life.
        final boolean directDeath = health <= 0 && getHealth() > 0;
        super.setHealth(health);
        if (directDeath) setLastDamageCause(null);
    }

    @Override
    public void damage(double amount) {
        damage(amount, org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.GENERIC).build());
    }

    @Override
    public void damage(double amount, org.bukkit.entity.Entity source) {
        if (source == null) {
            damage(amount);
            return;
        }
        final var type = source instanceof org.bukkit.entity.Player
                ? org.bukkit.damage.DamageType.PLAYER_ATTACK : org.bukkit.damage.DamageType.MOB_ATTACK;
        damage(amount, org.bukkit.damage.DamageSource.builder(type)
                .withCausingEntity(source).withDirectEntity(source).build());
    }

    @Override
    public void damage(double amount, org.bukkit.damage.DamageSource source) {
        damageFromSource(amount, java.util.Objects.requireNonNull(source, "source"), false);
    }

    /** One cancellable pre-damage event. Use the raw pool write only after listeners return. */
    public boolean damageFromSource(double amount, org.bukkit.damage.DamageSource source, boolean kill) {
        final var hit = com.mcchajian.rt.player.PlayerDamage.preparePlayer(this, source, amount);
        if (hit == null) return false;
        final double before = getHealth();
        if (!(before > 0)) return false;
        final double damage = hit.event().getFinalDamage();
        if (damage > 0) {
            if (kill) super.setHealth(Math.max(0, before - damage));
            else super.damage(damage);
            if (!(getHealth() < before)) return false;
        }
        if (hit.applied()) updateInventory();
        return !kill || getHealth() <= 0;
    }

    @Override
    public void heal(double amount) {
        heal(amount, org.bukkit.event.entity.EntityRegainHealthEvent.RegainReason.CUSTOM);
    }

    @Override
    public void heal(double amount, org.bukkit.event.entity.EntityRegainHealthEvent.RegainReason reason) {
        final double before = getHealth();
        foodData.heal(this, amount, reason, false);
        if (getHealth() != before) sendHealthSync();
    }

    @Override
    public org.bukkit.entity.Projectile launchProjectile(java.lang.Class p0) {
        return PlayerArrows.launch(this, p0, null, null);
    }

    @Override
    public org.bukkit.entity.Projectile launchProjectile(java.lang.Class p0, org.bukkit.util.Vector p1) {
        return PlayerArrows.launch(this, p0, p1, null);
    }

    @Override
    public org.bukkit.entity.Projectile launchProjectile(java.lang.Class p0, org.bukkit.util.Vector p1, java.util.function.Consumer p2) {
        return PlayerArrows.launch(this, p0, p1, p2);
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
        return getRespawnLocation();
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
        return getRespawnLocation();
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

    /** Command tree and completions share the same permission snapshot. */
    @Override
    public long commandPermissionRevision() {
        return permissible().permissionRevision();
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
    private static final class EffectTypes {
        static final org.bukkit.potion.PotionEffectType[] VALUES = org.bukkit.potion.PotionEffectType.values();
    }

    private static int networkEffectId(final org.bukkit.potion.PotionEffectType type) {
        if (type == null) {
            return -1;
        }
        final var all = EffectTypes.VALUES;
        for (int i = 0; i < all.length; i++) {
            if (all[i] == type) {
                return i;
            }
        }
        return -1;
    }

    private static org.bukkit.potion.PotionEffectType effectTypeById(final int id) {
        final var all = EffectTypes.VALUES;
        return (id >= 0 && id < all.length) ? all[id] : null;
    }

    /** 本玩家一条活动效果的只读快照。 */
    static final class LiveEffect {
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
        effectTicks.update(type, null);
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
        effectTicks.clear();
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
        final long expireTick = effectTicks.expiry(hostTickNow(), duration);
        final int flags = (effect.isAmbient() ? 1 : 0)
                | (effect.hasParticles() ? 2 : 0)
                | (effect.hasIcon() ? 4 : 0);
        final var live = new LiveEffect(effectId, Math.clamp(effect.getAmplifier(), 0, 255), expireTick, flags);
        if (!writeEffect(type, live)) {
            throw new IllegalStateException(
                    "not implemented: addPotionEffect(" + type.getName()
                    + ") —— ext 侧车效果槽已满（其它玩家的活动效果占满；"
                    + "清除效果后重试）");
        }
        effectTicks.update(type, live);
        if (type == org.bukkit.potion.PotionEffectType.ABSORPTION) {
            final double manual = Math.max(0, absorptionAmount - potionAbsorption);
            final double grant = 4.0 * (Math.clamp(effect.getAmplifier(), 0, 255) + 1);
            potionAbsorption = Math.max(0, grant - manual);
            absorptionExpiry = expireTick;
            publishAbsorption(manual + potionAbsorption);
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
    @Override
    protected void publishPassengerState() {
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
            if (count == 0) return;
            target = free;
        }
        if (target < 0L) {
            return; // 64 载体槽已满（在线玩家不可能超过 64；明确不覆盖别人的列表）
        }
        extWriteEnter(header, EH_PASSENGER_SEQ);
        com.mcchajian.rt.UnsafeAccess.putInt(target + PS_VEHICLE, count == 0 ? 0 : this.networkEntityId);
        com.mcchajian.rt.UnsafeAccess.putInt(target + PS_COUNT, count);
        for (int j = 0; j < EXT_PASSENGER_MAX; j++) {
            com.mcchajian.rt.UnsafeAccess.putInt(target + PS_IDS + j * 4,
                    (j < count) ? passengerIds[j] : 0);
        }
        extWriteLeave(header, EH_PASSENGER_SEQ);
    }

    @Override
    protected int passengerLimit() {
        return networkEntityId > 0 ? EXT_PASSENGER_MAX : Integer.MAX_VALUE;
    }

    @Override
    protected boolean canRide() {
        return online;
    }

}
