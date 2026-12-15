package com.mcchajian.rt.command.builtin;

import java.util.List;

import net.kyori.adventure.text.Component;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.chat.ComponentJson;

/**
 * {@code /tellraw <targets> <json text component>} —— 向玩家发送真实富文本组件。
 *
 * <p><b>真实路径</b>：JSON 文本组件经 {@link ComponentJson#fromJson(String)}
 * （Adventure {@code GsonComponentSerializer}）解析成真实 {@link Component}，再由
 * {@link Player#sendMessage(Component)} 编码成 774 System Chat(0x77) 下发（与
 * {@code /say}、聊天同一 {@code MessageWire} 通道）。JSON 非法/组件不受线缆 v1 支持时
 * 明确报错，不降级成假消息。
 *
 * <p>目标支持在线玩家名、UUID 与 {@code @a/@p/@r/@s} 选择器（需 selector 权限；
 * 与 vanilla 一致，发送者不在目标中时不回显）。
 *
 * <p>权限：{@code minecraft.command.tellraw}（默认 OP；vanilla 权限等级 2）。
 */
public final class TellrawCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "tellraw";
    }

    @Override
    public String permission() {
        return "minecraft.command.tellraw";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/tellraw <player> <json text component>";
    }

    @Override
    public String description() {
        return "向玩家发送 JSON 文本组件（真实 0x77 System Chat）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length < 2) {
            return CommandSupport.usage(sender, this);
        }
        final List<Player> targets;
        try {
            targets = CommandSupport.playerTargets(sender, args[0]);
        } catch (IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        if (targets.isEmpty()) {
            return CommandSupport.error(sender, "No player was found");
        }
        final String json = AdminSupport.joinFrom(args, 1);
        final Component component;
        try {
            component = ComponentJson.fromJson(json);
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Invalid JSON text component: " + ex.getMessage());
        }
        int sent = 0;
        String failure = null;
        for (final Player target : targets) {
            try {
                target.sendMessage(component);
                sent++;
            } catch (RuntimeException ex) {
                failure = ex.getMessage();
            }
        }
        if (sent == 0) {
            return CommandSupport.error(sender, "Could not send tellraw: "
                    + (failure == null ? "no player received the message" : failure));
        }
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        return List.of();
    }
}
