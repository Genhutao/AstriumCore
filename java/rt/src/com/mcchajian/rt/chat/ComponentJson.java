package com.mcchajian.rt.chat;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/**
 * Adventure {@link Component} ↔ JSON 文本（<b>完整保真</b>的规范表示）。
 *
 * <p><b>用途</b>：
 * <ul>
 *   <li>诊断/日志：{@code MCCHAJIAN_CHAT_DEBUG=1} 时 {@link MessageBridge} 用它打印
 *       真正要发送的组件（hover/click/translate 等全部保留）；</li>
 *   <li>自测/对拍：{@link MessageSelfTest} 用它验证 JSON ↔ Component 往返；</li>
 *   <li>契约文档：线缆 NBT 编码（{@link MessageWire}）与 JSON 表示是同一棵组件树的
 *       两种写法；JSON 用于人类可读的中间表示，NBT 用于 774 线缆。</li>
 * </ul>
 *
 * <p><b>为什么不用 JSON 当中转</b>：{@code native} 侧没有 JSON→NBT 的组件转换器；
 * 而 JSON 文本组件与 NBT 组件在 1.21+ 已不是逐字段同构（{@code hover_event} 等结构
 * 改版、{@code shadow_color} 等新字段），经 JSON 往返会引入第二份协议知识。因此
 * Java 直接编码 NBT（实测冻结值见 {@link MessageWire} 类注释），JSON 只承担
 * "可读表示"角色。
 *
 * <p><b>注意</b>：JSON 序列化是<b>完整</b>的（不丢 hover/click/translate），而线缆
 * 编码 v1 只支持 {@link MessageWire} 类注释列出的子集；两者能力差异是刻意的，便于
 * 在日志里如实看到"插件到底想发什么"。
 */
public final class ComponentJson {

    private ComponentJson() {
    }

    /**
     * Component → Adventure 规范 JSON（{@code GsonComponentSerializer}）。
     *
     * @param component 组件（null → {@code ""} 的 JSON，即 {@code "\"\""}）
     * @return JSON 文本（UTF-8 可直接写日志）
     */
    public static String toJson(final Component component) {
        return GsonComponentSerializer.gson().serialize(
                (component != null) ? component : Component.empty());
    }

    /**
     * JSON → Component（{@link #toJson} 的逆；自测/诊断用）。
     *
     * @param json JSON 文本（null / 空串 → {@link Component#empty()}）
     * @throws RuntimeException JSON 非法（由 Adventure 序列化器抛出，不吞错）
     */
    public static Component fromJson(final String json) {
        if (json == null || json.isEmpty()) {
            return Component.empty();
        }
        return GsonComponentSerializer.gson().deserialize(json);
    }

    /** Component → 纯文本（客户端最终可见字符；用于控制台与断言）。 */
    public static String plain(final Component component) {
        return PlainTextComponentSerializer.plainText().serialize(
                (component != null) ? component : Component.empty());
    }
}
