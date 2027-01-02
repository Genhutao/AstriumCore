package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.command.CommandResults;
import com.mcchajian.rt.command.CommandStorage;
import com.mcchajian.rt.command.Snbt;
import com.mcchajian.rt.inventory.InventoryLayout;
import com.mcchajian.rt.inventory.Nbt;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;

/**
 * {@code /data <get|merge|modify|remove> <block|entity|storage> ...} —— NBT 数据命令（原版 1.21.11
 * {@code DataCommands} 语义对齐；本运行时可用数据面见下）。
 *
 * <p><b>真实可用</b>：
 * <ul>
 *   <li>{@code storage <namespace:path>}：完整命令存储（{@code get}/{{@code merge}}/{{@code remove}}/
 *       {@code modify} 的 append/insert/merge/prepend/set + value/from/string 源；SNBT + NBT 路径；
 *       落盘 {@code <world>/data/command_storage_<ns>.dat}，重启保持）；</li>
 *   <li>{@code entity <target>}：玩家、生物、掉落物与经验球 NBT 只读子集（真实数据源：{@code Health}（实体池真实血量）、
 *       {@code Pos}、{@code Rotation}（真实位置/朝向）、{@code UUID}、{@code Dimension}
 *       （来自 native 玩家当前维度）、背包 id/count/Slot、末影箱 EnderItems、选中物品、食物和经验字段；
 *       支持 {@code get [path] [scale]} 全套文案/错误
 *       （{@code %s has the following entity data: %s}、{@code %s on %s after scale factor of %.2f is %d}、
 *       {@code Can't get %s; tag doesn't exist}、{@code Can't get %s; only numeric tags are allowed}、
 *       {@code This argument accepts a single NBT value}）；{@code merge/modify/remove entity} 按原版
 *       对玩家报 {@code Unable to modify player data}。</li>
 * </ul>
 *
 * <p><b>block 视图与写入（round 134 / 139）</b>：{@code /data get block <x> <y> <z> [path]
 * [scale]} 读取容器方块实体（箱子/陷阱箱/木桶/潜影盒/熔炉族/漏斗/发射器/投掷器/酿造台）
 * 的权威 native 快照，SNBT 形如 {@code {id:"minecraft:chest",x:..,y:..,z:..,Items:[
 * {Slot:0b,id:"minecraft:stone",count:6},...]}}，并附容器计时字段（hopper
 * TransferCooldown/dispenser Triggered/熔炉 BurnTime+CookTime+CookTimeTotal/酿造台
 * BrewTime+Fuel）；物品只输出 Slot/id/count。
 * {@code merge/modify/remove block} 可写容器 {@code Items}（读-改-写：快照 → 现有
 * Snbt 操作 → 校验 → native 版本检查和整批提交；回复 {@code Modified block data of x, y, z}），
 * 也支持 {@code modify ... from block <x> <y> <z> [path]} 作为读源；只允许改 {@code Items}，
 * 其它字段（id/x/y/z/计时等）任何变更都明确拒绝且不写任何槽；Items 条目必须恰为
 * {@code {Slot,id,count}}（slot 在容器范围内且不重复、id 合法、count 1..64；组件/额外 tag
 * 不支持）；非容器方块实体（告示牌等）与普通方块分别明确报错。</li>
 * </ul>
 *
 * <p><b>明确不支持（如实报错，不伪造）</b>：
 * <ul>
 *   <li>玩家 NBT 仅上述子集（不含物品组件/属性/PDC 等）；非玩家实体选择器（{@code @e}/生物）不在
 *       玩家选择器层内，报找不到实体；</li>
 *   <li>{@code modify string} 仅转换字符串与数值。路径支持引号键、负下标、列表通配符和
 *       列表复合过滤，类型数组下标只读。</li>
 * </ul>
 *
 * <p>权限：{@code minecraft.command.data}（默认 OP；vanilla 权限等级 2）。
 */
public final class DataCommand implements BuiltinCommand {

    private static String readOnlyError(Target target) {
        return target.entity instanceof Player ? "Unable to modify player data" : "Unable to modify entity data";
    }

    public DataCommand() {
    }

    private static final class Target {
        String kind;
        Entity entity;
        String storageId;
        int next;
        int blockDimension;
        int blockX;
        int blockY;
        int blockZ;
    }

    private static String joinFrom(final String[] args, final int from) {
        final StringBuilder sb = new StringBuilder();
        for (int i = from; i < args.length; i++) {
            if (i > from) {
                sb.append(' ');
            }
            sb.append(args[i]);
        }
        return sb.toString();
    }

    private static String fmt2(final double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }

    // A positioned execution source is a Player proxy. Entity queries still read the real
    // player's coordinates and metadata, never the command cursor.
    static McPlayer entityPlayer(final Player selected) {
        final McPlayer actual = CommandSupport.networkPlayer(selected);
        if (actual != null) return actual;
        final Player live = CommandSupport.onlinePlayer(selected, selected.getName());
        return live instanceof McPlayer player && player.getUniqueId().equals(selected.getUniqueId())
                ? player : null;
    }

    /** 解析目标；失败返回 null 并在 err[0] 写入错误文本。 */
    private static Target parseTarget(final CommandSender sender, final String[] args,
                                      final String[] err) {
        final Target t = new Target();
        t.kind = CommandSupport.lower(args[1]);
        final int idx = 2;
        switch (t.kind) {
            case "entity": {
                if (idx >= args.length) {
                    err[0] = "Usage: /data <get|merge|modify|remove> <block|entity|storage> ...";
                    return null;
                }
                try {
                    t.entity = EntityQueries.single(sender, args[idx], "/data entity");
                } catch (final IllegalArgumentException ex) {
                    err[0] = ex.getMessage();
                    return null;
                }
                t.next = idx + 1;
                return t;
            }
            case "block": {
                if (idx + 2 >= args.length) {
                    err[0] = "Usage: /data <get|merge|modify|remove> block <x> <y> <z> ...";
                    return null;
                }
                try {
                    final Location pos = ExecuteCommand.containerPosition(sender, args, idx);
                    t.blockDimension = ExecuteCommand.commandDimension(sender);
                    t.blockX = pos.getBlockX();
                    t.blockY = pos.getBlockY();
                    t.blockZ = pos.getBlockZ();
                } catch (final IllegalArgumentException ex) {
                    err[0] = ex.getMessage();
                    return null;
                }
                t.next = idx + 3;
                return t;
            }
            case "storage": {
                if (idx >= args.length) {
                    err[0] = "Usage: /data <get|merge|modify|remove> storage <namespace:path> ...";
                    return null;
                }
                try {
                    t.storageId = CommandStorage.normalizeId(args[idx]);
                } catch (final IllegalArgumentException ex) {
                    err[0] = ex.getMessage();
                    return null;
                }
                t.next = idx + 1;
                return t;
            }
            default:
                err[0] = "Unknown data target: " + args[1]
                        + " (expected block, entity, or storage)";
                return null;
        }
    }

    /** 玩家实体 NBT 只读子集（全部字段来自真实运行时状态）。 */
    static Nbt.CompoundTag playerNbt(final McPlayer player, final String key) {
        return playerNbt(player, key, InventoryMode.AVAILABLE);
    }

    enum InventoryMode { COUNTS, AVAILABLE, REQUIRE_COMPONENTS }

    // Selectors request only the keys used by their predicates. /data keeps its full view.
    static Nbt.CompoundTag playerNbt(final Player player, final String key, final InventoryMode mode) {
        final Nbt.CompoundTag root = new Nbt.CompoundTag();
        if (key == null || "id".equals(key)) root.putString("id", "minecraft:player");
        EntityQueries.putEffects(root, player, key);
        if (key == null || "playerGameType".equals(key)) {
            root.putInt("playerGameType", player.getGameMode().getValue());
        }
        if (key == null || "Tags".equals(key)) {
            var values = player.getScoreboardTags();
            if (!values.isEmpty()) {
                List<Nbt.Tag> tags = new ArrayList<>(values.size());
                for (String value : values) tags.add(new Nbt.StringTag(value));
                root.put("Tags", new Nbt.ListTag(Nbt.TAG_STRING, tags));
            }
        }
        if (key == null || "OnGround".equals(key)) root.putByte("OnGround", (byte) (player.isOnGround() ? 1 : 0));
        if (key == null || "Invulnerable".equals(key))
            root.putByte("Invulnerable", (byte) (player.isInvulnerable() ? 1 : 0));
        if (key == null || "Air".equals(key)) root.put("Air", new Nbt.ShortTag((short) player.getRemainingAir()));
        if (key == null || "Motion".equals(key) || "Fire".equals(key)) {
            try {
                if (key == null || "Motion".equals(key)) {
                    var v = player.getVelocity();
                    root.put("Motion", new Nbt.ListTag(Nbt.TAG_DOUBLE, List.of(new Nbt.DoubleTag(v.getX()),
                            new Nbt.DoubleTag(v.getY()), new Nbt.DoubleTag(v.getZ()))));
                }
                if (key == null || "Fire".equals(key)) root.put("Fire", new Nbt.ShortTag((short) player.getFireTicks()));
            } catch (IllegalStateException | UnsupportedOperationException unavailable) {
                if (key != null) throw new IllegalArgumentException("Player combat data unavailable", unavailable);
            }
        }
        if (key == null || "Health".equals(key)) {
            try {
                root.put("Health", new Nbt.FloatTag((float) player.getHealth()));
            } catch (final RuntimeException ignored) {
                // 实体池不可用（合成玩家）：该字段无真实数据源，不编造。
            }
        }
        if (key == null || "Pos".equals(key) || "Rotation".equals(key)) {
            try {
                final Location loc = player.getLocation();
                if (key == null || "Pos".equals(key)) {
                    final List<Nbt.Tag> pos = new ArrayList<>(3);
                    pos.add(new Nbt.DoubleTag(loc.getX()));
                    pos.add(new Nbt.DoubleTag(loc.getY()));
                    pos.add(new Nbt.DoubleTag(loc.getZ()));
                    root.put("Pos", new Nbt.ListTag(Nbt.TAG_DOUBLE, pos));
                }
                if (key == null || "Rotation".equals(key)) {
                    final List<Nbt.Tag> rot = new ArrayList<>(2);
                    rot.add(new Nbt.FloatTag(loc.getYaw()));
                    rot.add(new Nbt.FloatTag(loc.getPitch()));
                    root.put("Rotation", new Nbt.ListTag(Nbt.TAG_FLOAT, rot));
                }
            } catch (final RuntimeException ignored) {
                // 同上：无位置数据源则不输出 Pos/Rotation。
            }
        }
        if (key == null || "UUID".equals(key)) {
            try {
                final UUID u = player.getUniqueId();
                if (u != null) {
                    root.put("UUID", new Nbt.IntArrayTag(new int[] {
                            (int) (u.getMostSignificantBits() >>> 32), (int) u.getMostSignificantBits(),
                            (int) (u.getLeastSignificantBits() >>> 32),
                            (int) u.getLeastSignificantBits()}));
                }
            } catch (final RuntimeException ignored) {
                // 无 UUID 数据源则不输出。
            }
        }
        if (key == null || "Dimension".equals(key)) {
            try {
                final int dim = com.mcchajian.rt.NativeBridge.playerDimension(player.getEntityId());
                if (dim >= 0 && dim <= 2) {
                    root.putString("Dimension", ExecuteCommand.dimensionName(dim));
                }
            } catch (final LinkageError | RuntimeException ignored) {
                // 未绑定 native 时玩家维度不可查询。
            }
        }
        if (key == null || "foodLevel".equals(key)) root.put("foodLevel", new Nbt.IntTag(player.getFoodLevel()));
        if (key == null || "foodSaturationLevel".equals(key)) {
            root.put("foodSaturationLevel", new Nbt.FloatTag(player.getSaturation()));
        }
        if (key == null || "foodExhaustionLevel".equals(key)) {
            root.put("foodExhaustionLevel", new Nbt.FloatTag(player.getExhaustion()));
        }
        if (key == null || "XpLevel".equals(key)) root.put("XpLevel", new Nbt.IntTag(player.getLevel()));
        if (key == null || "XpP".equals(key)) root.put("XpP", new Nbt.FloatTag(player.getExp()));
        if (key == null || "XpTotal".equals(key)) root.put("XpTotal", new Nbt.IntTag(player.getTotalExperience()));
        if (key == null || "Inventory".equals(key) || "SelectedItem".equals(key)
                || "SelectedItemSlot".equals(key)) {
            readInventory(player, root, key, mode);
        }
        if (key == null || "EnderItems".equals(key)) root.put("EnderItems", EnderSlots.entries(player));
        return root;
    }

    private static final class InventoryReader {
        private final InventoryMode mode;
        private Nbt.BoundedReader reader;
        private int remaining = 4 * 1024 * 1024;

        InventoryReader(InventoryMode mode) {
            this.mode = mode;
        }

        void components(PlayerInventoryImpl inv, int slot, Nbt.CompoundTag entry) {
            if (mode == InventoryMode.COUNTS) return;
            byte[] payload = inv.getSavedItem(slot).payload();
            if (payload == null) {
                // Its original native bytes are retained on disk, not available to the JVM.
                // In particular, a negative component filter must not match by accident.
                if (mode == InventoryMode.REQUIRE_COMPONENTS) {
                    throw new IllegalArgumentException("Cannot query opaque item components in slot " + slot);
                }
                return;
            }
            if (payload.length == 0) return;
            if (payload.length > remaining) throw new IllegalArgumentException("Player item NBT limit exceeded");
            remaining -= payload.length;
            if (reader == null) reader = new Nbt.BoundedReader(2 * 1024 * 1024, 128, 131072, 262144);
            if (!(reader.read(payload, true) instanceof Nbt.CompoundTag root)
                    || !(root.get("components") instanceof Nbt.CompoundTag patch)) {
                throw new IllegalArgumentException("Invalid player item components in slot " + slot);
            }
            entry.put("components", patch);
        }
    }

    private static Nbt.CompoundTag itemTag(final PlayerInventoryImpl.CommandItem item, final int index) {
        final Nbt.CompoundTag entry = new Nbt.CompoundTag();
        if (index >= 0) {
            // Same disk numbering as native/src/world/playerdata.cpp (pd_inventory_nbt_slot).
            final int slot = index == InventoryLayout.SLOT_OFFHAND ? -106
                    : index >= InventoryLayout.SLOT_BOOTS ? index - InventoryLayout.SLOT_BOOTS + 100 : index;
            entry.put("Slot", new Nbt.ByteTag((byte) slot));
        }
        entry.put("id", new Nbt.StringTag(item.id()));
        entry.put("count", new Nbt.IntTag(item.count()));
        return entry;
    }

    private static void readInventory(final Player player, final Nbt.CompoundTag root, final String key,
                                      final InventoryMode mode) {
        if (!(player.getInventory() instanceof PlayerInventoryImpl inventory)) {
            if (key != null) throw new IllegalArgumentException("Player inventory unavailable");
            return;
        }
        synchronized (inventory) {
            final var reader = new InventoryReader(mode);
            final int held = inventory.getHeldItemSlot();
            if (key == null || "SelectedItemSlot".equals(key)) {
                root.put("SelectedItemSlot", new Nbt.IntTag(held));
            }
            if (key == null || "SelectedItem".equals(key)) {
                final var selected = inventory.commandItem(held);
                if (selected != null) {
                    var entry = itemTag(selected, -1);
                    reader.components(inventory, held, entry);
                    root.put("SelectedItem", entry);
                }
            }
            if (key == null || "Inventory".equals(key)) {
                final List<Nbt.Tag> contents = new ArrayList<>();
                for (int i = 0; i < InventoryLayout.SIZE; ++i) {
                    final var item = inventory.commandItem(i);
                    if (item != null) {
                        var entry = itemTag(item, i);
                        reader.components(inventory, i, entry);
                        contents.add(entry);
                    }
                }
                root.put("Inventory", new Nbt.ListTag(Nbt.TAG_COMPOUND, contents));
            }
        }
    }

    static Nbt.CompoundTag storageRoot(final String id, final boolean forWrite) {
        return forWrite ? CommandStorage.open(id) : CommandStorage.peek(id);
    }

    // ==================================================================
    //  get
    // ==================================================================

    /** Shared read projection for /data get and /function ... with. No live NBT escapes dispatch. */
    private static Nbt.CompoundTag readRoot(final Target target, final List<Snbt.PathNode> path) {
        if ("block".equals(target.kind)) {
            final String[] error = new String[1];
            final Nbt.CompoundTag root = blockNbt(target, error);
            if (root == null) throw new IllegalArgumentException(error[0]);
            return root;
        }
        if ("entity".equals(target.kind)) {
            return EntityQueries.nbt(target.entity, path == null ? null : path.getFirst().key);
        }
        try {
            return storageRoot(target.storageId, false);
        } catch (final RuntimeException ex) {
            throw new IllegalArgumentException("Failed to read command storage: " + ex.getMessage(), ex);
        }
    }

    /** The first argument is the literal "with". Resolve exactly one compound before running. */
    static Nbt.CompoundTag functionArguments(final CommandSender sender, final String[] args) {
        if (args.length < 3) throw new IllegalArgumentException("Expected a data target after 'with'");
        final String[] error = new String[1];
        final Target target = parseTarget(sender, args, error);
        if (target == null) throw new IllegalArgumentException(error[0]);
        if (args.length > target.next + 1) throw new IllegalArgumentException("Expected a single NBT path");
        final String raw = args.length == target.next ? null : args[target.next];
        final List<Snbt.PathNode> path = raw == null ? null : Snbt.parsePath(raw);
        final Nbt.CompoundTag root = readRoot(target, path);
        if (path == null) return root;
        final List<Nbt.Tag> values = Snbt.get(root, path);
        if (values.isEmpty()) throw new IllegalArgumentException("Can't get " + raw + "; tag doesn't exist");
        if (values.size() > 1) throw new IllegalArgumentException("This argument accepts a single NBT value");
        if (values.getFirst() instanceof Nbt.CompoundTag compound) return compound;
        throw new IllegalArgumentException("Expected a compound tag, got " + Snbt.typeName(values.getFirst()));
    }

    private boolean get(final CommandSender sender, final String[] args) {
        final String[] perr = new String[1];
        final Target t = parseTarget(sender, args, perr);
        if (t == null) {
            return CommandSupport.error(sender, perr[0]);
        }
        final int rem = args.length - t.next;
        if (rem > 2) {
            return CommandSupport.usage(sender, this);
        }
        String pathRaw = null;
        List<Snbt.PathNode> path = null;
        if (rem >= 1) {
            pathRaw = args[t.next];
            try {
                path = Snbt.parsePath(pathRaw);
            } catch (final IllegalArgumentException ex) {
                return CommandSupport.error(sender, "Invalid NBT path: " + ex.getMessage());
            }
        }
        Double scale = null;
        if (rem == 2) {
            final Double parsed = CommandSupport.parseDouble(args[t.next + 1]);
            if (parsed == null || !Double.isFinite(parsed.doubleValue())) {
                return CommandSupport.error(sender, "Invalid scale: " + args[t.next + 1]);
            }
            scale = parsed;
        }
        final Nbt.CompoundTag root;
        try {
            root = readRoot(t, path);
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        final String label = switch (t.kind) {
            case "block" -> t.blockX + ", " + t.blockY + ", " + t.blockZ;
            case "entity" -> t.entity.getName();
            default -> t.storageId;
        };
        if (path == null) {
            return query(sender, t.kind, label, root);
        }
        final List<Nbt.Tag> tags;
        try {
            tags = Snbt.get(root, path);
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, "Invalid NBT path: " + ex.getMessage());
        }
        if (tags.isEmpty()) {
            return CommandSupport.error(sender, "Can't get " + pathRaw + "; tag doesn't exist");
        }
        if (tags.size() > 1) {
            return CommandSupport.error(sender, "This argument accepts a single NBT value");
        }
        final Nbt.Tag tag = tags.get(0);
        if (scale != null) {
            final Double num = Snbt.numericValue(tag);
            if (num == null) {
                return CommandSupport.error(sender, "Can't get " + pathRaw
                        + "; only numeric tags are allowed");
            }
            final int result = (int) Math.floor(num.doubleValue() * scale.doubleValue());
            final String msg;
            if ("block".equals(t.kind)) {
                msg = pathRaw + " on block " + label + " after scale factor of "
                        + fmt2(scale) + " is " + result;
            } else if ("entity".equals(t.kind)) {
                msg = pathRaw + " on " + label + " after scale factor of " + fmt2(scale)
                        + " is " + result;
            } else {
                msg = pathRaw + " in storage " + label + " after scale factor of "
                        + fmt2(scale) + " is " + result;
            }
            CommandSupport.send(sender, msg);
            CommandResults.report(result);
            return true;
        }
        CommandResults.report(queryResult(tag));
        return query(sender, t.kind, label, tag);
    }

    /** /data get <target> <path> 的数值结果。省略路径时根数据查询仍返回 1。 */
    private static int queryResult(final Nbt.Tag tag) {
        final Double number = Snbt.numericValue(tag);
        if (number != null) return (int) Math.floor(number);
        if (tag instanceof Nbt.StringTag s) return s.value().length();
        if (tag instanceof Nbt.ListTag l) return l.values().size();
        if (tag instanceof Nbt.CompoundTag c) return c.entries().size();
        if (tag instanceof Nbt.IntArrayTag a) return a.value().length;
        if (tag instanceof Nbt.LongArrayTag a) return a.value().length;
        if (tag instanceof Nbt.ByteArrayTag a) return a.value().length;
        throw new IllegalArgumentException("Unsupported NBT result type: " + Snbt.typeName(tag));
    }

    /** 供 /execute if data block 复用：读取容器 BE 根 NBT（失败写 err[0]，不发送消息）。 */
    static Nbt.CompoundTag readBlockNbt(final int dimension, final int x, final int y, final int z,
                                        final String[] err) {
        return blockNbtAt(dimension, x, y, z, err, null);
    }

    private static Nbt.CompoundTag blockNbt(final Target t, final String[] err) {
        return readBlockNbt(t.blockDimension, t.blockX, t.blockY, t.blockZ, err);
    }

    // ==================================================================
    //  block 写入（round 139）：仅容器 Items，读-改-写
    // ==================================================================

    private boolean mergeBlock(final CommandSender sender, final Target t,
                               final Nbt.CompoundTag value) {
        try {
            final ContainerItems block = ContainerItems.open(t.blockDimension, t.blockX, t.blockY, t.blockZ);
            if (!mergeCompound(block.root, value)) {
                return CommandSupport.error(sender,
                        "Nothing changed. The specified properties already have these values");
            }
            block.commitNbt();
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        CommandSupport.send(sender, "Modified block data of " + t.blockX + ", " + t.blockY
                + ", " + t.blockZ);
        return true;
    }

    private boolean removeBlock(final CommandSender sender, final Target t,
                                final String pathRaw, final List<Snbt.PathNode> path) {
        try {
            final ContainerItems block = ContainerItems.open(t.blockDimension, t.blockX, t.blockY, t.blockZ);
            final int removed = Snbt.remove(block.root, path);
            if (removed == 0) {
                return CommandSupport.error(sender, "Can't get " + pathRaw
                        + "; tag doesn't exist");
            }
            block.commitNbt();
            CommandResults.report(removed);
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        CommandSupport.send(sender, "Modified block data of " + t.blockX + ", " + t.blockY
                + ", " + t.blockZ);
        return true;
    }

    /** 读取容器方块实体的真实 NBT 视图（native 快照 SNBT → Nbt；失败写 err[0]）。 */
    static Nbt.CompoundTag blockNbtAt(final int dimension, final int x, final int y, final int z,
                                      final String[] err, final long[] version) {
        if (dimension < 0 || dimension > 2 || x < -30_000_000 || x >= 30_000_000
                || z < -30_000_000 || z >= 30_000_000 || y < (dimension == 0 ? -64 : 0)
                || y >= (dimension == 0 ? 320 : 256)) {
            err[0] = "That position is out of this world!";
            return null;
        }
        final String pos = x + ", " + y + ", " + z;
        final String raw;
        try {
            raw = com.mcchajian.rt.NativeBridge.worldContainerReadInDimension(dimension, x, y, z, version);
        } catch (final LinkageError | RuntimeException unbound) {
            err[0] = "Block-entity NBT data source unavailable (requires a running host;"
                    + " no block data was read)";
            return null;
        }
        if (raw == null) {
            err[0] = "Block-entity NBT data source unavailable at " + pos
                    + " (running host has no store data for this call; no block data was read)";
            return null;
        }
        if (raw.startsWith("OK:")) {
            try {
                return Snbt.parseCompound(raw.substring(3));
            } catch (final IllegalArgumentException ex) {
                err[0] = "Failed to parse block-entity NBT at " + pos + ": " + ex.getMessage();
                return null;
            }
        }
        if ("NOT_BE".equals(raw)) {
            err[0] = "The target block is not a block entity";
            return null;
        }
        if (raw.startsWith("UNSUPPORTED:")) {
            err[0] = "Block entity " + raw.substring("UNSUPPORTED:".length()) + " at " + pos
                    + " has no NBT view in this runtime (only container block entities are"
                    + " exposed)";
            return null;
        }
        if ("ERROR:chunk not loaded".equals(raw)) {
            err[0] = "That position is not loaded";
            return null;
        }
        if (raw.startsWith("ERROR:")) {
            err[0] = "Failed to read block entity data at " + pos + ": "
                    + raw.substring("ERROR:".length());
            return null;
        }
        err[0] = "Failed to read block entity data at " + pos + " (unexpected native reply)";
        return null;
    }

    private static boolean query(final CommandSender sender, final String kind, final String label,
                                 final Nbt.Tag tag) {
        final String text = Snbt.stringify(tag);
        if ("block".equals(kind)) {
            CommandSupport.send(sender, label + " has the following block data: " + text);
        } else if ("entity".equals(kind)) {
            CommandSupport.send(sender, label + " has the following entity data: " + text);
        } else {
            CommandSupport.send(sender, "Storage " + label + " has the following contents: " + text);
        }
        return true;
    }

    // ==================================================================
    //  merge
    // ==================================================================

    private static boolean mergeCompound(final Nbt.CompoundTag dst, final Nbt.CompoundTag src) {
        boolean changed = false;
        for (final java.util.Map.Entry<String, Nbt.Tag> e : src.entries().entrySet()) {
            final Nbt.Tag cur = dst.get(e.getKey());
            if (cur instanceof Nbt.CompoundTag && e.getValue() instanceof Nbt.CompoundTag) {
                if (mergeCompound((Nbt.CompoundTag) cur, (Nbt.CompoundTag) e.getValue())) {
                    changed = true;
                }
                continue;
            }
            if (cur != null && Snbt.stringify(cur).equals(Snbt.stringify(e.getValue()))) {
                continue;
            }
            dst.put(e.getKey(), e.getValue());
            changed = true;
        }
        return changed;
    }

    private boolean merge(final CommandSender sender, final String[] args) {
        final String[] perr = new String[1];
        final Target t = parseTarget(sender, args, perr);
        if (t == null) {
            return CommandSupport.error(sender, perr[0]);
        }
        if (t.next >= args.length) {
            return CommandSupport.usage(sender, this);
        }
        final String text = joinFrom(args, t.next);
        final Nbt.CompoundTag value;
        try {
            value = Snbt.parseCompound(text);
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, "Invalid NBT: " + ex.getMessage());
        }
        if ("block".equals(t.kind)) {
            return mergeBlock(sender, t, value);
        }
        if ("entity".equals(t.kind)) {
            return CommandSupport.error(sender, readOnlyError(t));
        }
        try {
            final Nbt.CompoundTag root = storageRoot(t.storageId, true);
            final boolean changed = mergeCompound(root, value);
            if (!changed) {
                return CommandSupport.error(sender,
                        "Nothing changed. The specified properties already have these values");
            }
            CommandStorage.save(t.storageId);
        } catch (final RuntimeException ex) {
            CommandStorage.reload(t.storageId);
            return CommandSupport.error(sender, "Failed to modify command storage: "
                    + ex.getMessage());
        }
        CommandSupport.send(sender, "Modified storage " + t.storageId);
        return true;
    }

    // ==================================================================
    //  remove
    // ==================================================================

    private boolean remove(final CommandSender sender, final String[] args) {
        final String[] perr = new String[1];
        final Target t = parseTarget(sender, args, perr);
        if (t == null) {
            return CommandSupport.error(sender, perr[0]);
        }
        if (t.next + 1 != args.length) {
            return CommandSupport.usage(sender, this);
        }
        final String pathRaw = args[t.next];
        final List<Snbt.PathNode> path;
        try {
            path = Snbt.parsePath(pathRaw);
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, "Invalid NBT path: " + ex.getMessage());
        }
        if ("block".equals(t.kind)) {
            return removeBlock(sender, t, pathRaw, path);
        }
        if ("entity".equals(t.kind)) {
            return CommandSupport.error(sender, readOnlyError(t));
        }
        try {
            final Nbt.CompoundTag root = storageRoot(t.storageId, true);
            final int removed = Snbt.remove(root, path);
            if (removed == 0) {
                return CommandSupport.error(sender, "Can't get " + pathRaw
                        + "; tag doesn't exist");
            }
            CommandStorage.save(t.storageId);
            CommandResults.report(removed);
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        } catch (final RuntimeException ex) {
            CommandStorage.reload(t.storageId);
            return CommandSupport.error(sender, "Failed to modify command storage: "
                    + ex.getMessage());
        }
        CommandSupport.send(sender, "Modified storage " + t.storageId);
        return true;
    }

    // ==================================================================
    //  modify
    // ==================================================================

    private boolean modify(final CommandSender sender, final String[] args) {
        final String[] perr = new String[1];
        final Target t = parseTarget(sender, args, perr);
        if (t == null) {
            return CommandSupport.error(sender, perr[0]);
        }
        int idx = t.next;
        if (idx + 1 >= args.length) {
            return CommandSupport.usage(sender, this);
        }
        final String pathRaw = args[idx++];
        final List<Snbt.PathNode> path;
        try {
            path = Snbt.parsePath(pathRaw);
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, "Invalid NBT path: " + ex.getMessage());
        }
        final String op = CommandSupport.lower(args[idx++]);
        if (!"set".equals(op) && !"merge".equals(op) && !"append".equals(op)
                && !"prepend".equals(op) && !"insert".equals(op)) {
            return CommandSupport.error(sender, "Unknown modify operation: " + op
                    + " (expected append, insert, merge, prepend, or set)");
        }
        int insertIndex = -1;
        if ("insert".equals(op)) {
            if (idx >= args.length) {
                return CommandSupport.usage(sender, this);
            }
            final Integer parsed = CommandSupport.parseInt(args[idx++]);
            if (parsed == null) {
                return CommandSupport.error(sender, "Invalid list index: "
                        + args[idx - 1]);
            }
            insertIndex = parsed.intValue();
        }
        if (idx >= args.length) {
            return CommandSupport.usage(sender, this);
        }
        final String sourceKind = CommandSupport.lower(args[idx++]);
        final List<Nbt.Tag> sourceTags = new ArrayList<Nbt.Tag>();
        if ("value".equals(sourceKind)) {
            if (idx >= args.length) {
                return CommandSupport.usage(sender, this);
            }
            final String text = joinFrom(args, idx);
            final Nbt.Tag tag;
            try {
                tag = Snbt.parse(text);
            } catch (final IllegalArgumentException ex) {
                return CommandSupport.error(sender, "Invalid NBT: " + ex.getMessage());
            }
            sourceTags.add(tag);
        } else if ("from".equals(sourceKind) || "string".equals(sourceKind)) {
            final boolean stringSource = "string".equals(sourceKind);
            if (idx + 1 >= args.length) {
                return CommandSupport.usage(sender, this);
            }
            final String fromKind = CommandSupport.lower(args[idx++]);
            final Nbt.CompoundTag fromRoot;
            if ("block".equals(fromKind)) {
                if (idx + 2 >= args.length) {
                    return CommandSupport.error(sender,
                            "Invalid block coordinates: expected integer x y z.");
                }
                final Location pos;
                try {
                    pos = ExecuteCommand.containerPosition(sender, args, idx);
                } catch (final IllegalArgumentException ex) {
                    return CommandSupport.error(sender, ex.getMessage());
                }
                idx += 3;
                final String[] fberr = new String[1];
                fromRoot = readBlockNbt(ExecuteCommand.commandDimension(sender),
                        pos.getBlockX(), pos.getBlockY(), pos.getBlockZ(), fberr);
                if (fromRoot == null) {
                    return CommandSupport.error(sender, fberr[0]);
                }
            } else if ("entity".equals(fromKind)) {
                final String token = args[idx++];
                try {
                    final Entity source = EntityQueries.single(sender, token, "/data source");
                    fromRoot = EntityQueries.nbt(source, idx < args.length ? Snbt.parsePath(args[idx]).getFirst().key : null);
                } catch (final IllegalArgumentException ex) {
                    return CommandSupport.error(sender, ex.getMessage());
                }
            } else if ("storage".equals(fromKind)) {
                if (idx >= args.length) {
                    return CommandSupport.usage(sender, this);
                }
                final String fromId;
                try {
                    fromId = CommandStorage.normalizeId(args[idx++]);
                } catch (final IllegalArgumentException ex) {
                    return CommandSupport.error(sender, ex.getMessage());
                }
                try {
                    fromRoot = storageRoot(fromId, false);
                } catch (final RuntimeException ex) {
                    return CommandSupport.error(sender, "Failed to read command storage: "
                            + ex.getMessage());
                }
            } else {
                return CommandSupport.error(sender, "Unknown source target: " + fromKind
                        + " (expected block, entity, or storage)");
            }
            final int rem = args.length - idx;
            if (rem > (stringSource ? 3 : 1)) return CommandSupport.usage(sender, this);
            if (rem > 0) {
                final String fromPathRaw = args[idx++];
                final List<Snbt.PathNode> fromPath;
                try {
                    fromPath = Snbt.parsePath(fromPathRaw);
                } catch (final IllegalArgumentException ex) {
                    return CommandSupport.error(sender, "Invalid NBT path: " + ex.getMessage());
                }
                final List<Nbt.Tag> got = Snbt.get(fromRoot, fromPath);
                if (got.isEmpty()) {
                    return CommandSupport.error(sender, "Can't get " + fromPathRaw
                            + "; tag doesn't exist");
                }
                if (stringSource) {
                    final Integer start = rem >= 2 ? CommandSupport.parseInt(args[idx++]) : Integer.valueOf(0);
                    final Integer end = rem >= 3 ? CommandSupport.parseInt(args[idx]) : null;
                    if (start == null || (rem >= 3 && end == null)) {
                        return CommandSupport.error(sender, "Invalid substring index");
                    }
                    for (final Nbt.Tag tag : got) {
                        final String text;
                        if (tag instanceof Nbt.StringTag str) text = str.value();
                        else if (Snbt.numericValue(tag) != null) text = Snbt.stringify(tag);
                        else return CommandSupport.error(sender, "Expected a string or numeric value");
                        final int from = start < 0 ? text.length() + start : start;
                        final int to = end == null ? text.length() : end < 0 ? text.length() + end : end;
                        if (from < 0 || from > to || to > text.length()) {
                            return CommandSupport.error(sender, "Invalid substring range: "
                                    + from + ".." + to + " for length " + text.length());
                        }
                        sourceTags.add(new Nbt.StringTag(text.substring(from, to)));
                    }
                } else {
                    for (final Nbt.Tag tag : got) sourceTags.add(copyValue(tag));
                }
            } else if (stringSource) {
                return CommandSupport.error(sender, "Expected a string or numeric value");
            } else {
                sourceTags.add(copyValue(fromRoot));
            }
        } else {
            return CommandSupport.error(sender, "Unknown modify source: " + sourceKind
                    + " (expected value, from, or string)");
        }

        // 目标可写性：block 仅容器 Items；玩家只读（原版）；storage 全可写。
        if ("entity".equals(t.kind)) {
            return CommandSupport.error(sender, readOnlyError(t));
        }
        try {
            final ContainerItems block = "block".equals(t.kind)
                    ? ContainerItems.open(t.blockDimension, t.blockX, t.blockY, t.blockZ) : null;
            final Nbt.CompoundTag root = block != null ? block.root : storageRoot(t.storageId, true);
            switch (op) {
                case "set": {
                    if (sourceTags.size() != 1) {
                        return CommandSupport.error(sender,
                                "This argument accepts a single NBT value");
                    }
                    CommandResults.report(setAt(root, path, sourceTags.get(0), pathRaw));
                    break;
                }
                case "merge": {
                    if (sourceTags.size() != 1) {
                        return CommandSupport.error(sender,
                                "This argument accepts a single NBT value");
                    }
                    if (!(sourceTags.get(0) instanceof Nbt.CompoundTag)) {
                        return CommandSupport.error(sender, "Expected an object: got "
                                + Snbt.stringify(sourceTags.get(0)));
                    }
                    final List<Nbt.Tag> targets = Snbt.get(root, path);
                    if (targets.isEmpty()) {
                        return CommandSupport.error(sender, "Can't get " + pathRaw
                                + "; tag doesn't exist");
                    }
                    if (targets.size() > 1) {
                        return CommandSupport.error(sender,
                                "This argument accepts a single NBT value");
                    }
                    if (!(targets.get(0) instanceof Nbt.CompoundTag)) {
                        return CommandSupport.error(sender, "Expected an object: got "
                                + Snbt.stringify(targets.get(0)));
                    }
                    if (!mergeCompound((Nbt.CompoundTag) targets.get(0),
                            (Nbt.CompoundTag) sourceTags.get(0))) {
                        return CommandSupport.error(sender, "Nothing changed. The specified"
                                + " properties already have these values");
                    }
                    break;
                }
                case "append":
                case "prepend":
                case "insert": {
                    final List<Nbt.Tag> targets = Snbt.get(root, path);
                    if (targets.isEmpty()) {
                        return CommandSupport.error(sender, "Can't get " + pathRaw
                                + "; tag doesn't exist");
                    }
                    if (targets.size() > 1) {
                        return CommandSupport.error(sender,
                                "This argument accepts a single NBT value");
                    }
                    if (!(targets.get(0) instanceof Nbt.ListTag)) {
                        return CommandSupport.error(sender, "Expected a list: got "
                                + Snbt.stringify(targets.get(0)));
                    }
                    final Nbt.ListTag target = (Nbt.ListTag) targets.get(0);
                    if (sourceTags.isEmpty()) {
                        return CommandSupport.error(sender, "Expected a value: got nothing");
                    }
                    final byte elemId = target.values().isEmpty() ? sourceTags.get(0).id()
                            : target.elementId();
                    for (final Nbt.Tag s : sourceTags) {
                        if (s.id() != elemId) {
                            return CommandSupport.error(sender, "List element type mismatch:"
                                    + " expected " + elemId + ", got " + s.id());
                        }
                    }
                    if ("insert".equals(op) && insertIndex < 0) {
                        insertIndex += target.values().size() + 1;
                    }
                    if ("insert".equals(op) && (insertIndex < 0 || insertIndex > target.values().size())) {
                        return CommandSupport.error(sender, "Invalid list index: " + insertIndex);
                    }
                    if (target.values().isEmpty()) {
                        final Nbt.ListTag fresh = new Nbt.ListTag(elemId,
                                new ArrayList<Nbt.Tag>(sourceTags));
                        setAt(root, path, fresh, pathRaw);
                    } else if ("append".equals(op)) {
                        target.values().addAll(sourceTags);
                    } else if ("prepend".equals(op)) {
                        target.values().addAll(0, sourceTags);
                    } else {
                        target.values().addAll(insertIndex, sourceTags);
                    }
                    break;
                }
                default:
                    return CommandSupport.error(sender, "Unknown modify operation: " + op);
            }
            if (block != null) {
                block.commitNbt();
                CommandSupport.send(sender, "Modified block data of " + t.blockX + ", "
                        + t.blockY + ", " + t.blockZ);
                return true;
            }
            CommandStorage.save(t.storageId);
        } catch (final IllegalArgumentException ex) {
            if (t.storageId != null) CommandStorage.reload(t.storageId);
            return CommandSupport.error(sender, ex.getMessage());
        } catch (final RuntimeException ex) {
            if (t.storageId != null) CommandStorage.reload(t.storageId);
            return CommandSupport.error(sender, "Failed to modify data: " + ex.getMessage());
        }
        CommandSupport.send(sender, "Modified storage " + t.storageId);
        return true;
    }

    // /data modify ... from ... copies data even if the source and destination share a root.
    // In particular, writing a parent under one of its own children must not create cycles.
    private static Nbt.Tag copyValue(final Nbt.Tag value) {
        return value instanceof Nbt.CompoundTag || value instanceof Nbt.ListTag
                ? Nbt.fromBytes(Nbt.toBytes(value)) : value;
    }

    /** Writes are staged in a temporary container view or rolled back by the storage caller. */
    static int setAt(final Nbt.Tag root, final List<Snbt.PathNode> nodes,
                     final Nbt.Tag value, final String pathRaw) {
        final int changed = setAt(root, nodes, 0, value, pathRaw);
        if (changed == 0) {
            throw new IllegalArgumentException("Can't get " + pathRaw + "; tag doesn't exist");
        }
        return changed;
    }

    private static int setAt(Nbt.Tag current, final List<Snbt.PathNode> nodes, final int start,
                             final Nbt.Tag value, final String pathRaw) {
        for (int i = start; i < nodes.size(); i++) {
            final Snbt.PathNode node = nodes.get(i);
            final boolean last = i == nodes.size() - 1;
            if (node.key != null) {
                if (!(current instanceof Nbt.CompoundTag c)) {
                    throw new IllegalArgumentException("路径 " + pathRaw + " 的父节点不是 compound（"
                            + Snbt.typeName(current) + "）");
                }
                if (last) {
                    c.put(node.key, value);
                    return 1;
                }
                Nbt.Tag child = c.get(node.key);
                if (child == null) {
                    if (nodes.get(i + 1).key == null) {
                        throw new IllegalArgumentException("Can't get " + pathRaw + "; list doesn't exist");
                    }
                    child = new Nbt.CompoundTag();
                    c.put(node.key, child);
                }
                if (!(child instanceof Nbt.CompoundTag) && !(child instanceof Nbt.ListTag)) {
                    throw new IllegalArgumentException("路径 " + pathRaw + " 的中间节点类型"
                            + "无法继续下钻（" + Snbt.typeName(child) + "）");
                }
                current = child;
                continue;
            }
            if (!(current instanceof Nbt.ListTag list)) {
                throw new IllegalArgumentException("路径 " + pathRaw + " 期望 list，实际 "
                        + Snbt.typeName(current));
            }
            final List<Nbt.Tag> values = list.values();
            if (last && !values.isEmpty() && list.elementId() != value.id()) {
                throw new IllegalArgumentException("List element type mismatch: expected "
                        + list.elementId() + ", got " + value.id());
            }
            if (node.all) {
                int changed = 0;
                for (int j = 0; j < values.size(); j++) {
                    final Nbt.Tag item = values.get(j);
                    if (!node.accepts(item)) continue;
                    if (last) {
                        values.set(j, copyValue(value));
                        changed++;
                    } else {
                        changed += setAt(item, nodes, i + 1, copyValue(value), pathRaw);
                    }
                }
                return changed;
            }
            final int index = node.resolveIndex(values.size());
            if (index < 0 || index >= values.size()) {
                throw new IllegalArgumentException("列表下标越界: [" + node.index
                        + "]（size=" + values.size() + "）");
            }
            if (last) {
                values.set(index, value);
                return 1;
            }
            current = values.get(index);
        }
        return 0;
    }

    // ==================================================================
    //  入口 / 补全
    // ==================================================================

    @Override
    public String name() {
        return "data";
    }

    @Override
    public String permission() {
        return "minecraft.command.data";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/data <get|merge|modify|remove> <block|entity|storage> ...";
    }

    @Override
    public String description() {
        return "NBT 数据：命令存储（get/merge/modify/remove 全量 + 落盘）+ 玩家实体 NBT 只读子集";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length < 2) {
            return CommandSupport.usage(sender, this);
        }
        switch (CommandSupport.lower(args[0])) {
            case "get":
                return get(sender, args);
            case "merge":
                return merge(sender, args);
            case "remove":
                return remove(sender, args);
            case "modify":
                return modify(sender, args);
            default:
                return CommandSupport.error(sender, "Unknown data action: " + args[0]
                        + " (expected get, merge, modify, or remove).");
        }
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length <= 1) {
            return List.of("get", "merge", "modify", "remove");
        }
        if (args.length == 2) {
            return List.of("block", "entity", "storage");
        }
        return List.of();
    }
}
