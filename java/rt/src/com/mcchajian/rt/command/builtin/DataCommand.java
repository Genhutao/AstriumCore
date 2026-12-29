package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.command.CommandStorage;
import com.mcchajian.rt.command.Snbt;
import com.mcchajian.rt.inventory.Nbt;

/**
 * {@code /data <get|merge|modify|remove> <block|entity|storage> ...} —— NBT 数据命令（原版 1.21.11
 * {@code DataCommands} 语义对齐；本运行时可用数据面见下）。
 *
 * <p><b>真实可用</b>：
 * <ul>
 *   <li>{@code storage <namespace:path>}：完整命令存储（{@code get}/{{@code merge}}/{{@code remove}}/
 *       {@code modify} 的 append/insert/merge/prepend/set + value/from 源；SNBT + NBT 路径；
 *       落盘 {@code <world>/data/command_storage_<ns>.dat}，重启保持）；</li>
 *   <li>{@code entity <player>}：玩家实体 NBT 只读子集（真实数据源：{@code Health}（实体池真实血量）、
 *       {@code Pos}、{@code Rotation}（真实位置/朝向）、{@code UUID}、{@code Dimension}
 *       = {@code "minecraft:overworld"}）；支持 {@code get [path] [scale]} 全套文案/错误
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
 * Snbt 操作 → 校验 → native 槽位写回；回复 {@code Modified block data of x, y, z}），
 * 也支持 {@code modify ... from block <x> <y> <z> [path]} 作为读源；只允许改 {@code Items}，
 * 其它字段（id/x/y/z/计时等）任何变更都明确拒绝且不写任何槽；Items 条目必须恰为
 * {@code {Slot,id,count}}（slot 在容器范围内且不重复、id 合法、count 1..64；组件/额外 tag
 * 不支持）；非容器方块实体（告示牌等）与普通方块分别明确报错。</li>
 * </ul>
 *
 * <p><b>明确不支持（如实报错，不伪造）</b>：
 * <ul>
 *   <li>玩家 NBT 仅上述子集（不含 Inventory/属性/PDC 等）；非玩家实体选择器（{@code @e}/生物）不在
 *       玩家选择器层内，报找不到实体；</li>
 *   <li>{@code modify} 的 {@code string} 源与路径复合过滤 {@code [{...}]}/引号键未实现；
 *       路径 {@code []} 仅用于 get/from 读取（写入/删除明确拒绝）。</li>
 * </ul>
 *
 * <p>权限：{@code minecraft.command.data}（默认 OP；vanilla 权限等级 2）。
 */
public final class DataCommand implements BuiltinCommand {

    private static final Pattern ITEM_ID_PATTERN =
            Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final String BLOCK_WRITE_FIELD_UNSUPPORTED =
            "Block-entity NBT writes other than Items are not supported by this runtime";
    private static final String PLAYER_READONLY = "Unable to modify player data";

    public DataCommand() {
    }

    private static final class Target {
        String kind;
        McPlayer player;
        String storageId;
        int next;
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

    private static String pathString(final List<Snbt.PathNode> nodes) {
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < nodes.size(); i++) {
            final Snbt.PathNode n = nodes.get(i);
            if (n.key != null) {
                if (i > 0) {
                    sb.append('.');
                }
                sb.append(n.key);
            } else if (n.all) {
                sb.append("[]");
            } else {
                sb.append('[').append(n.index).append(']');
            }
        }
        return sb.toString();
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
                final String token = args[idx];
                final List<Player> found;
                try {
                    found = CommandSupport.playerTargets(sender, token);
                } catch (final IllegalArgumentException ex) {
                    err[0] = ex.getMessage();
                    return null;
                }
                if (found.isEmpty()) {
                    err[0] = token.startsWith("@")
                            ? "No entity was found: " + token + " (this runtime's selector layer"
                                    + " resolves players only; mobs/other entities are not exposed)"
                            : "No entity was found: " + token;
                    return null;
                }
                if (found.size() > 1) {
                    err[0] = "No entity was found: " + token + " (matched " + found.size()
                            + " players; /data entity requires exactly one target)";
                    return null;
                }
                final Player p = found.get(0);
                if (!(p instanceof McPlayer)) {
                    err[0] = "No entity was found: " + token + " (unsupported player implementation)";
                    return null;
                }
                t.player = (McPlayer) p;
                t.next = idx + 1;
                return t;
            }
            case "block": {
                if (idx + 2 >= args.length) {
                    err[0] = "Usage: /data <get|merge|modify|remove> block <x> <y> <z> ...";
                    return null;
                }
                for (int i = 0; i < 3; i++) {
                    if (CommandSupport.parseInt(args[idx + i]) == null) {
                        err[0] = "Invalid coordinate: " + args[idx + i];
                        return null;
                    }
                }
                t.blockX = CommandSupport.parseInt(args[idx]);
                t.blockY = CommandSupport.parseInt(args[idx + 1]);
                t.blockZ = CommandSupport.parseInt(args[idx + 2]);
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
    static Nbt.CompoundTag playerNbt(final McPlayer player) {
        final Nbt.CompoundTag root = new Nbt.CompoundTag();
        try {
            root.put("Health", new Nbt.FloatTag((float) player.getHealth()));
        } catch (final RuntimeException ignored) {
            // 实体池不可用（合成玩家）：该字段无真实数据源，不编造。
        }
        try {
            final Location loc = player.getLocation();
            final List<Nbt.Tag> pos = new ArrayList<Nbt.Tag>(3);
            pos.add(new Nbt.DoubleTag(loc.getX()));
            pos.add(new Nbt.DoubleTag(loc.getY()));
            pos.add(new Nbt.DoubleTag(loc.getZ()));
            root.put("Pos", new Nbt.ListTag(Nbt.TAG_DOUBLE, pos));
            final List<Nbt.Tag> rot = new ArrayList<Nbt.Tag>(2);
            rot.add(new Nbt.FloatTag(loc.getYaw()));
            rot.add(new Nbt.FloatTag(loc.getPitch()));
            root.put("Rotation", new Nbt.ListTag(Nbt.TAG_FLOAT, rot));
        } catch (final RuntimeException ignored) {
            // 同上：无位置数据源则不输出 Pos/Rotation。
        }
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
        root.put("Dimension", new Nbt.StringTag("minecraft:overworld"));
        return root;
    }

    static Nbt.CompoundTag storageRoot(final String id, final boolean forWrite) {
        return forWrite ? CommandStorage.open(id) : CommandStorage.peek(id);
    }

    // ==================================================================
    //  get
    // ==================================================================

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
        final String label;
        if ("block".equals(t.kind)) {
            final String[] berr = new String[1];
            root = blockNbt(t, berr);
            if (root == null) {
                return CommandSupport.error(sender, berr[0]);
            }
            label = t.blockX + ", " + t.blockY + ", " + t.blockZ;
        } else if ("entity".equals(t.kind)) {
            root = playerNbt(t.player);
            label = t.player.getName();
        } else {
            label = t.storageId;
            try {
                root = storageRoot(t.storageId, false);
            } catch (final RuntimeException ex) {
                return CommandSupport.error(sender, "Failed to read command storage: "
                        + ex.getMessage());
            }
        }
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
            return true;
        }
        return query(sender, t.kind, label, tag);
    }

    /** 供 /execute if data block 复用：读取容器 BE 根 NBT（失败写 err[0]，不发送消息）。 */
    static Nbt.CompoundTag readBlockNbt(final int x, final int y, final int z,
                                        final String[] err) {
        return blockNbtAt(x, y, z, err);
    }

    private static Nbt.CompoundTag blockNbt(final Target t, final String[] err) {
        return blockNbtAt(t.blockX, t.blockY, t.blockZ, err);
    }

    // ==================================================================
    //  block 写入（round 139）：仅容器 Items，读-改-写
    // ==================================================================

    private static final class BlockSnapshot {
        String err;
        int slotCount;
        final Map<String, String> nonItems = new LinkedHashMap<String, String>();
        String[] ids;
        int[] counts;
    }

    private static int containerSlotCount(final String kindId) {
        if (kindId == null) {
            return -1;
        }
        if ("minecraft:hopper".equals(kindId)) {
            return 5;
        }
        if ("minecraft:dispenser".equals(kindId) || "minecraft:dropper".equals(kindId)) {
            return 9;
        }
        if ("minecraft:furnace".equals(kindId) || "minecraft:blast_furnace".equals(kindId)
                || "minecraft:smoker".equals(kindId)) {
            return 3;
        }
        if ("minecraft:brewing_stand".equals(kindId)) {
            return 4;
        }
        if ("minecraft:chest".equals(kindId) || "minecraft:trapped_chest".equals(kindId)
                || "minecraft:barrel".equals(kindId) || "minecraft:shulker_box".equals(kindId)
                || kindId.endsWith("_shulker_box")) {
            return 27;
        }
        return -1;
    }

    private static Integer intTagValue(final Nbt.Tag tag) {
        if (tag instanceof Nbt.ByteTag) {
            return Integer.valueOf(((Nbt.ByteTag) tag).value());
        }
        if (tag instanceof Nbt.ShortTag) {
            return Integer.valueOf(((Nbt.ShortTag) tag).value());
        }
        if (tag instanceof Nbt.IntTag) {
            return Integer.valueOf(((Nbt.IntTag) tag).value());
        }
        if (tag instanceof Nbt.LongTag) {
            final long v = ((Nbt.LongTag) tag).value();
            return (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE)
                    ? null : Integer.valueOf((int) v);
        }
        return null;
    }

    private static String normalizeItemId(final String raw) {
        final String t = raw.toLowerCase(Locale.ROOT);
        return t.indexOf(':') >= 0 ? t : "minecraft:" + t;
    }

    /** 校验并解析 Items 列表到按槽位索引的数组；空槽为 null/0。失败返回错误文本。 */
    private static String parseItemsInto(final Nbt.Tag itemsTag, final int slotCount,
                                         final String[] ids, final int[] counts) {
        if (itemsTag == null) {
            return null;
        }
        if (!(itemsTag instanceof Nbt.ListTag)) {
            return "Block-entity Items must be a list of {Slot,id,count} compounds";
        }
        final Set<Integer> seen = new HashSet<Integer>();
        for (final Nbt.Tag raw : ((Nbt.ListTag) itemsTag).values()) {
            if (!(raw instanceof Nbt.CompoundTag)) {
                return "Block-entity Items must be a list of {Slot,id,count} compounds";
            }
            final Nbt.CompoundTag entry = (Nbt.CompoundTag) raw;
            if (entry.entries().size() != 3 || entry.get("Slot") == null
                    || entry.get("id") == null || entry.get("count") == null) {
                return "Block-entity Items entries must contain exactly Slot, id, and count"
                        + " (item components/extra tags are not supported)";
            }
            final Integer slot = intTagValue(entry.get("Slot"));
            if (slot == null || slot.intValue() < 0 || slot.intValue() >= slotCount) {
                return "Invalid slot in block Items: " + Snbt.stringify(entry.get("Slot"))
                        + " (container has " + slotCount + " slots)";
            }
            if (!seen.add(slot)) {
                return "Duplicate slot in block Items: " + slot;
            }
            if (!(entry.get("id") instanceof Nbt.StringTag)) {
                return "Block-entity Items entry id must be a string";
            }
            final String rawId = ((Nbt.StringTag) entry.get("id")).value();
            final String id = normalizeItemId(rawId);
            if (!ITEM_ID_PATTERN.matcher(id).matches()) {
                return "Invalid item id in block Items: " + rawId;
            }
            final Integer count = intTagValue(entry.get("count"));
            if (count == null || count.intValue() < 1 || count.intValue() > 64) {
                return "Invalid count in block Items: " + Snbt.stringify(entry.get("count"))
                        + " (expected 1..64; omit empty slots)";
            }
            ids[slot.intValue()] = id;
            counts[slot.intValue()] = count.intValue();
        }
        return null;
    }

    /** 读快照：容器类型/槽数、非 Items 字段指纹、当前槽位内容。 */
    private static BlockSnapshot snapshotBlock(final Nbt.CompoundTag root) {
        final BlockSnapshot snap = new BlockSnapshot();
        final String kindId = root.get("id") instanceof Nbt.StringTag
                ? ((Nbt.StringTag) root.get("id")).value() : "";
        snap.slotCount = containerSlotCount(kindId);
        if (snap.slotCount < 0) {
            snap.err = "Block entity " + kindId + " has no writable container Items in this"
                    + " runtime";
            return snap;
        }
        for (final Map.Entry<String, Nbt.Tag> e : root.entries().entrySet()) {
            if (!"Items".equals(e.getKey())) {
                snap.nonItems.put(e.getKey(), Snbt.stringify(e.getValue()));
            }
        }
        snap.ids = new String[snap.slotCount];
        snap.counts = new int[snap.slotCount];
        final String perr = parseItemsInto(root.get("Items"), snap.slotCount, snap.ids,
                snap.counts);
        if (perr != null) {
            snap.err = "Current block Items are not writable: " + perr;
        }
        return snap;
    }

    /** 把修改后的 Items 写回容器槽位；成功返回 null；校验失败时不写任何槽。 */
    private static String applyBlockItems(final Target t, final Nbt.CompoundTag root,
                                          final BlockSnapshot snap) {
        final Map<String, String> after = new LinkedHashMap<String, String>();
        for (final Map.Entry<String, Nbt.Tag> e : root.entries().entrySet()) {
            if (!"Items".equals(e.getKey())) {
                after.put(e.getKey(), Snbt.stringify(e.getValue()));
            }
        }
        if (!after.equals(snap.nonItems)) {
            String changedKey = null;
            for (final String key : snap.nonItems.keySet()) {
                if (!Objects.equals(snap.nonItems.get(key), after.get(key))) {
                    changedKey = key;
                    break;
                }
            }
            if (changedKey == null) {
                for (final String key : after.keySet()) {
                    if (!snap.nonItems.containsKey(key)) {
                        changedKey = key;
                        break;
                    }
                }
            }
            return BLOCK_WRITE_FIELD_UNSUPPORTED + " (cannot change '" + changedKey
                    + "'; nothing was modified)";
        }
        final String[] ids = new String[snap.slotCount];
        final int[] counts = new int[snap.slotCount];
        final String perr = parseItemsInto(root.get("Items"), snap.slotCount, ids, counts);
        if (perr != null) {
            return perr + "; nothing was modified";
        }
        int written = 0;
        for (int slot = 0; slot < snap.slotCount; slot++) {
            if (Objects.equals(snap.ids[slot], ids[slot])
                    && snap.counts[slot] == counts[slot]) {
                continue;
            }
            final int count = counts[slot];
            int rc;
            try {
                rc = com.mcchajian.rt.NativeBridge.worldContainerSetSlot(
                        t.blockX, t.blockY, t.blockZ, slot, count > 0 ? ids[slot] : "", count);
            } catch (final LinkageError | RuntimeException unbound) {
                rc = -1;
            }
            if (rc != 0) {
                return "Failed to write container slot " + slot + " (native rc=" + rc + "); "
                        + written + " slot(s) were already written";
            }
            written++;
        }
        return null;
    }

    private boolean mergeBlock(final CommandSender sender, final Target t,
                               final Nbt.CompoundTag value) {
        final String[] berr = new String[1];
        final Nbt.CompoundTag root = readBlockNbt(t.blockX, t.blockY, t.blockZ, berr);
        if (root == null) {
            return CommandSupport.error(sender, berr[0]);
        }
        final BlockSnapshot snap = snapshotBlock(root);
        if (snap.err != null) {
            return CommandSupport.error(sender, snap.err);
        }
        if (!mergeCompound(root, value)) {
            return CommandSupport.error(sender,
                    "Nothing changed. The specified properties already have these values");
        }
        final String werr = applyBlockItems(t, root, snap);
        if (werr != null) {
            return CommandSupport.error(sender, werr);
        }
        CommandSupport.send(sender, "Modified block data of " + t.blockX + ", " + t.blockY
                + ", " + t.blockZ);
        return true;
    }

    private boolean removeBlock(final CommandSender sender, final Target t,
                                final String pathRaw, final List<Snbt.PathNode> path) {
        final String[] berr = new String[1];
        final Nbt.CompoundTag root = readBlockNbt(t.blockX, t.blockY, t.blockZ, berr);
        if (root == null) {
            return CommandSupport.error(sender, berr[0]);
        }
        final BlockSnapshot snap = snapshotBlock(root);
        if (snap.err != null) {
            return CommandSupport.error(sender, snap.err);
        }
        int removed;
        try {
            removed = Snbt.remove(root, path);
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        if (removed == 0) {
            return CommandSupport.error(sender, "Can't get " + pathRaw
                    + "; tag doesn't exist");
        }
        final String werr = applyBlockItems(t, root, snap);
        if (werr != null) {
            return CommandSupport.error(sender, werr);
        }
        CommandSupport.send(sender, "Modified block data of " + t.blockX + ", " + t.blockY
                + ", " + t.blockZ);
        return true;
    }

    /** 读取容器方块实体的真实 NBT 视图（native 快照 SNBT → Nbt；失败写 err[0]）。 */
    private static Nbt.CompoundTag blockNbtAt(final int x, final int y, final int z,
                                              final String[] err) {
        final String pos = x + ", " + y + ", " + z;
        final String raw;
        try {
            raw = com.mcchajian.rt.NativeBridge.worldBlockData(x, y, z);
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
            return CommandSupport.error(sender, PLAYER_READONLY);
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
            return CommandSupport.error(sender, PLAYER_READONLY);
        }
        try {
            final Nbt.CompoundTag root = storageRoot(t.storageId, true);
            final int removed = Snbt.remove(root, path);
            if (removed == 0) {
                return CommandSupport.error(sender, "Can't get " + pathRaw
                        + "; tag doesn't exist");
            }
            CommandStorage.save(t.storageId);
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        } catch (final RuntimeException ex) {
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
            if (parsed == null || parsed.intValue() < 0) {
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
        } else if ("string".equals(sourceKind)) {
            return CommandSupport.error(sender, "The 'string' source of /data modify is not"
                    + " implemented by this runtime (no substring string processor); nothing"
                    + " was modified.");
        } else if ("from".equals(sourceKind)) {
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
                final Integer fx = CommandSupport.parseInt(args[idx++]);
                final Integer fy = CommandSupport.parseInt(args[idx++]);
                final Integer fz = CommandSupport.parseInt(args[idx++]);
                if (fx == null || fy == null || fz == null) {
                    return CommandSupport.error(sender,
                            "Invalid block coordinates: expected integer x y z.");
                }
                final String[] fberr = new String[1];
                fromRoot = readBlockNbt(fx.intValue(), fy.intValue(), fz.intValue(), fberr);
                if (fromRoot == null) {
                    return CommandSupport.error(sender, fberr[0]);
                }
            } else if ("entity".equals(fromKind)) {
                final String token = args[idx++];
                final List<Player> found;
                try {
                    found = CommandSupport.playerTargets(sender, token);
                } catch (final IllegalArgumentException ex) {
                    return CommandSupport.error(sender, ex.getMessage());
                }
                if (found.isEmpty()) {
                    return CommandSupport.error(sender, "No entity was found: " + token);
                }
                if (found.size() > 1) {
                    return CommandSupport.error(sender, "No entity was found: " + token
                            + " (matched " + found.size() + " players; /data source requires"
                            + " exactly one target)");
                }
                if (!(found.get(0) instanceof McPlayer)) {
                    return CommandSupport.error(sender, "No entity was found: " + token);
                }
                fromRoot = playerNbt((McPlayer) found.get(0));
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
            if (rem > 1) {
                return CommandSupport.usage(sender, this);
            }
            if (rem == 1) {
                final String fromPathRaw = args[idx];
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
                sourceTags.addAll(got);
            } else {
                sourceTags.add(fromRoot);
            }
        } else {
            return CommandSupport.error(sender, "Unknown modify source: " + sourceKind
                    + " (expected value, from, or string)");
        }

        // 目标可写性：block 仅容器 Items；玩家只读（原版）；storage 全可写。
        if ("entity".equals(t.kind)) {
            return CommandSupport.error(sender, PLAYER_READONLY);
        }
        try {
            final boolean blockTarget = "block".equals(t.kind);
            final Nbt.CompoundTag root;
            BlockSnapshot blockSnap = null;
            if (blockTarget) {
                final String[] berr = new String[1];
                root = readBlockNbt(t.blockX, t.blockY, t.blockZ, berr);
                if (root == null) {
                    return CommandSupport.error(sender, berr[0]);
                }
                blockSnap = snapshotBlock(root);
                if (blockSnap.err != null) {
                    return CommandSupport.error(sender, blockSnap.err);
                }
            } else {
                root = storageRoot(t.storageId, true);
            }
            switch (op) {
                case "set": {
                    if (sourceTags.size() != 1) {
                        return CommandSupport.error(sender,
                                "This argument accepts a single NBT value");
                    }
                    setAt(root, path, sourceTags.get(0), pathRaw);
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
                    if (target.values().isEmpty()) {
                        final Nbt.ListTag fresh = new Nbt.ListTag(elemId,
                                new ArrayList<Nbt.Tag>(sourceTags));
                        setAt(root, path, fresh, pathRaw);
                    } else if ("append".equals(op)) {
                        target.values().addAll(sourceTags);
                    } else if ("prepend".equals(op)) {
                        target.values().addAll(0, sourceTags);
                    } else {
                        if (insertIndex < 0 || insertIndex > target.values().size()) {
                            return CommandSupport.error(sender, "Invalid list index: "
                                    + insertIndex);
                        }
                        target.values().addAll(insertIndex, sourceTags);
                    }
                    break;
                }
                default:
                    return CommandSupport.error(sender, "Unknown modify operation: " + op);
            }
            if (blockTarget) {
                final String werr = applyBlockItems(t, root, blockSnap);
                if (werr != null) {
                    return CommandSupport.error(sender, werr);
                }
                CommandSupport.send(sender, "Modified block data of " + t.blockX + ", "
                        + t.blockY + ", " + t.blockZ);
                return true;
            }
            CommandStorage.save(t.storageId);
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        } catch (final RuntimeException ex) {
            return CommandSupport.error(sender, "Failed to modify command storage: "
                    + ex.getMessage());
        }
        CommandSupport.send(sender, "Modified storage " + t.storageId);
        return true;
    }

    /** 写入/替换路径上的值；缺失的中间 compound 自动创建，列表下标必须存在。 */
    private static void setAt(final Nbt.Tag root, final List<Snbt.PathNode> nodes,
                              final Nbt.Tag value, final String pathRaw) {
        Nbt.Tag current = root;
        for (int i = 0; i < nodes.size(); i++) {
            final Snbt.PathNode node = nodes.get(i);
            final boolean last = i == nodes.size() - 1;
            if (node.all) {
                throw new IllegalArgumentException("写入/替换路径不支持 []（需指定键或下标）: "
                        + pathRaw);
            }
            if (node.key != null) {
                if (!(current instanceof Nbt.CompoundTag)) {
                    throw new IllegalArgumentException("路径 " + pathRaw + " 的父节点不是 compound（"
                            + Snbt.typeName(current) + "）");
                }
                final Nbt.CompoundTag c = (Nbt.CompoundTag) current;
                if (last) {
                    c.put(node.key, value);
                    return;
                }
                Nbt.Tag child = c.get(node.key);
                if (child == null) {
                    child = new Nbt.CompoundTag();
                    c.put(node.key, child);
                }
                if (!(child instanceof Nbt.CompoundTag) && !(child instanceof Nbt.ListTag)) {
                    throw new IllegalArgumentException("路径 " + pathRaw + " 的中间节点类型"
                            + "无法继续下钻（" + Snbt.typeName(child) + "）");
                }
                current = child;
            } else {
                if (!(current instanceof Nbt.ListTag)) {
                    throw new IllegalArgumentException("路径 " + pathRaw + " 期望 list，实际 "
                            + Snbt.typeName(current));
                }
                final Nbt.ListTag list = (Nbt.ListTag) current;
                if (node.index.intValue() >= list.values().size()) {
                    throw new IllegalArgumentException("列表下标越界: [" + node.index
                            + "]（size=" + list.values().size() + "）");
                }
                if (last) {
                    if (!list.values().isEmpty() && list.elementId() != value.id()) {
                        throw new IllegalArgumentException("List element type mismatch: expected "
                                + list.elementId() + ", got " + value.id());
                    }
                    list.values().set(node.index.intValue(), value);
                    return;
                }
                current = list.values().get(node.index.intValue());
            }
        }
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
