// ============================================================================
//  tools/codegen/lootgen/probe/ItemComponentsProbe.java
//
//  构建期探针：从 Paper/Mojang 1.21.11 服务端 jar 的 NMS 真实对象导出
//  **每个物品的原型默认 DataComponent 表**（Item.components() / ItemStack 原型）。
//
//  为什么必须跑 NMS 而不是读客户端 JSON：
//    * 1.21.11 的 `ItemStack#getData/hasData/getDataTypes` 语义 = “原型默认组件 +
//      DataComponentPatch”。原型组件（max_stack_size/max_damage/damage/item_name/
//      rarity/food/attribute_modifiers/tooltip_display/...）是 Item.Properties 的
//      代码字段，客户端 jar 不导出，只有 NMS 自己知道；
//    * 组件 id 同样只能来自 `BuiltInRegistries.DATA_COMPONENT_TYPE` 注册序
//      （手写数字 id 会漂移）；
//    * 值的权威序列化 = 该组件的 DataComponentType.codec()（vanilla 自己的 JSON
//      codec），本探针直接用它编码，绝不手写猜测字段。
//
//  输出 A（items.tsv）：
//    # schema=... version=1.21.11 items=<n> types=<m>
//    itemIdx \t itemName \t typeId \t componentKeyPath \t valueJson
//    valueJson = 该组件 codec 的 JSON 编码；不可编码值时以 '!' 前缀给出 toString。
//
//  输出 B（types.tsv）：
//    # types=<n>
//    typeId \t keyPath \t valueClass(观测) \t persistent(0/1)
//
//  输出 C（defaults.tsv）：codec 的 `{}` 默认值在 JSON 里省略，运行期需要真实默认；
//  这里直接读 NMS 的 DEFAULT 常量（不猜）：
//    use_effects.canSprint / interactVibrations / speedMultiplier
//    swing_animation.type / duration
//
//  用法：
//    ItemComponentsProbe <items.tsv> <types.tsv> <defaults.tsv>
//
//  注意：Paper 的 log4j 会把 System.out 重定向并逐行加前缀，因此结果写文件。
// ============================================================================
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.TypedDataComponent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.item.component.UseEffects;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.enchantment.ItemEnchantments;

import com.google.gson.JsonElement;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

@SuppressWarnings("deprecation")
public final class ItemComponentsProbe {

    public static void main(final String[] args) throws Exception {
        if (args.length != 3) {
            throw new IllegalArgumentException(
                    "用法：ItemComponentsProbe <items.tsv> <types.tsv> <defaults.tsv>");
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        final StringBuilder items = new StringBuilder(1 << 20);
        final StringBuilder types = new StringBuilder(1 << 16);

        final int itemCount = BuiltInRegistries.ITEM.size();
        final int typeCount = BuiltInRegistries.DATA_COMPONENT_TYPE.size();
        items.append("# schema=mcchajian-item-components-tsv")
             .append(" version=").append(SharedConstants.getCurrentVersion().name())
             .append(" items=").append(itemCount)
             .append(" types=").append(typeCount)
             .append('\n');

        // 观测到的组件值实现类（用于类型表；同 typeId 多次观测取第一个非 null）。
        final Map<Integer, String> observedClass = new LinkedHashMap<>();
        int totalComponents = 0;

        int expectedIndex = 0;
        for (final Item item : BuiltInRegistries.ITEM) {
            final int itemId = BuiltInRegistries.ITEM.getId(item);
            if (itemId != expectedIndex) {
                throw new IllegalStateException(
                        "item id 与注册序不一致 @" + expectedIndex + " -> " + itemId);
            }
            expectedIndex++;
            final Identifier itemKey = BuiltInRegistries.ITEM.getKey(item);
            final String itemName = itemKey == null ? "<null>" : itemKey.getPath();

            // 该物品的原型默认组件表（= Item.components()，含 0 个补丁）。
            final DataComponentMap components = new ItemStack(item).getComponents();
            if (components.isEmpty()) {
                // 0 组件物品也要占位（否则调用方无法区分“没有该物品”与“空原型”）。
                items.append(itemId).append('\t')
                     .append(itemName).append('\t')
                     .append("-1").append('\t')
                     .append("-").append('\t')
                     .append("0").append('\n');
            }
            for (final TypedDataComponent<?> typed : components) {
                final DataComponentType<?> type = typed.type();
                final Object value = typed.value();
                final int typeId = BuiltInRegistries.DATA_COMPONENT_TYPE.getId(type);
                final Identifier typeKey = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(type);
                if (typeId < 0 || typeKey == null) {
                    throw new IllegalStateException(
                            "组件类型未注册：" + type + "（item " + itemName + "）");
                }
                String valueText = encode(type, value);
                if (valueText == null) {
                    valueText = "!" + oneLine(String.valueOf(value));
                }
                if (value != null) {
                    observedClass.putIfAbsent(typeId, value.getClass().getName());
                }
                items.append(itemId).append('\t')
                     .append(itemName).append('\t')
                     .append(typeId).append('\t')
                     .append(typeKey.getPath()).append('\t')
                     .append(valueText).append('\n');
                totalComponents++;
            }
        }
        if (expectedIndex != itemCount) {
            throw new IllegalStateException(
                    "item 游标未走完：" + expectedIndex + "/" + itemCount);
        }

        types.append("# types=").append(typeCount).append('\n');
        for (final DataComponentType<?> type : BuiltInRegistries.DATA_COMPONENT_TYPE) {
            final int typeId = BuiltInRegistries.DATA_COMPONENT_TYPE.getId(type);
            final Identifier key = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(type);
            if (typeId < 0 || key == null) {
                throw new IllegalStateException("组件类型未注册：" + type);
            }
            types.append(typeId).append('\t')
                 .append(key.getPath()).append('\t')
                 .append(observedClass.getOrDefault(typeId, "-")).append('\t')
                 .append(type.isTransient() ? 0 : 1).append('\n');
        }

        final StringBuilder defaults = new StringBuilder(1 << 8);
        defaults.append("# defaults=2\n");
        final UseEffects useEffects = UseEffects.DEFAULT;
        defaults.append("use_effects\t")
                .append(useEffects.canSprint() ? 1 : 0).append('\t')
                .append(useEffects.interactVibrations() ? 1 : 0).append('\t')
                .append(useEffects.speedMultiplier()).append('\n');
        final SwingAnimation swing = SwingAnimation.DEFAULT;
        defaults.append("swing_animation\t")
                .append(swing.type().getSerializedName()).append('\t')
                .append(swing.duration()).append('\n');
        // 空值组件常量（供运行期构造空对象时断言默认语义与 NMS 一致）。
        defaults.append("tooltip_display\t")
                .append(TooltipDisplay.DEFAULT.hideTooltip() ? 1 : 0).append('\t')
                .append(TooltipDisplay.DEFAULT.hiddenComponents().size()).append('\n');
        defaults.append("item_lore\t")
                .append(ItemLore.EMPTY.lines().size()).append('\n');
        defaults.append("item_enchantments\t")
                .append(ItemEnchantments.EMPTY.size()).append('\n');

        filesWrite(args[0], items);
        filesWrite(args[1], types);
        filesWrite(args[2], defaults);
        System.out.println("[ItemComponentsProbe] items=" + itemCount
                + " types=" + typeCount
                + " componentEntries=" + totalComponents);
    }

    /** 用组件自己的 codec 编码值；失败返回 null（调用方回退 toString 并标记 '!'）。 */
    @SuppressWarnings("unchecked")
    private static String encode(final DataComponentType<?> type, final Object value) {
        if (value == null) {
            return null;
        }
        try {
            final DataResult<JsonElement> result =
                    ((DataComponentType<Object>) type).codec()
                            .encodeStart(JsonOps.INSTANCE, value);
            return result.result().map(JsonElement::toString).orElse(null);
        } catch (final RuntimeException e) {
            return null;
        }
    }

    /**
     * codec 编码失败时的回退文本（{@code !<toString>}）：压成单行，并剥离
     * {@code Class@<identityHash>} 里的对象身份哈希。
     *
     * <p>为什么必须剥离：{@code Object.toString()} 的 {@code @xxxxxxxx} 是
     * {@link System#identityHashCode}，每次 JVM 启动都可能不同（实测同一 jar
     * 连跑两次 honey_bottle 的 consumable 回退文本变了）。留着会让整个导出
     * 非确定性（{@code --check} 随机失败、生成表不可复现）。身份哈希是内存
     * 地址语义、不含任何数据集信息，剥离不损失诚实性。
     *
     * <p>只剥「{@code @} + 1–8 位十六进制」，不碰 {@code ResourceKey[...]} 等
     * 结构里的 {@code namespace:path}（那里没有 {@code @}）。
     */
    private static String oneLine(final String text) {
        final String single = text.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
        final java.util.regex.Matcher identity =
                IDENTITY_HASH.matcher(single);
        return identity.replaceAll("");
    }

    /** {@code @<identityHash>}（1–8 位十六进制，紧邻 token 边界）。 */
    private static final java.util.regex.Pattern IDENTITY_HASH =
            java.util.regex.Pattern.compile("@[0-9a-fA-F]{1,8}(?=[\\],})\\s]|$)");

    private static void filesWrite(final String path, final CharSequence text)
            throws IOException {
        // 写文件而不是 stdout：Paper 的 log4j 会逐行加 `[时间 INFO]: [STDOUT]: `。
        Files.writeString(Path.of(path), text, StandardCharsets.UTF_8);
    }
}
