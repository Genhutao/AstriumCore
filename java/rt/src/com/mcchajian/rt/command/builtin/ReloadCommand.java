package com.mcchajian.rt.command.builtin;

import java.util.List;

import com.mcchajian.rt.command.CommandFunctions;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;

/**
 * {@code /reload} —— 真实重载插件与配置（Bukkit 语义）。
 *
 * <p>数据源/行为：{@link Server#reload()}（{@code McServer.reload()}）—— 逆序
 * disable 已加载插件 → 从磁盘重新 classload/onLoad/onEnable（覆盖更新的同名 jar 内容
 * 生效）→ 重读 {@code server.properties} 与资源包配置；<b>不重载</b>世界/区块/实体/
 * 连接/玩家数据（与 {@code McServer.reload()} 的既有诚实边界一致）。注意本运行时的
 * {@code /reload} 同时使数据包的 load/tick 函数标签与命令缓存失效，下一刻重新读取。
 *
 * <p>消息对齐 Bukkit：{@code Reloading!} → 成功 {@code Reload complete.}；异常时
 * {@code Reload failed; keeping old data (<原因>)}。
 *
 * <p>权限：{@code minecraft.command.reload}（默认 OP）。
 */
public final class ReloadCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "reload";
    }

    @Override
    public String permission() {
        return "minecraft.command.reload";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/reload";
    }

    @Override
    public String description() {
        return "重载插件与配置（McServer.reload；不重载世界/连接）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length != 0) {
            return CommandSupport.usage(sender, this);
        }
        final Server server = CommandSupport.server(sender);
        if (server == null) {
            return CommandSupport.error(sender, "No server is available.");
        }
        CommandSupport.send(sender, "Reloading!");
        try {
            server.reload();
            CommandFunctions.invalidateTagCache();
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Reload failed; keeping old data ("
                    + ex.getMessage() + ")");
        }
        CommandSupport.send(sender, "Reload complete.");
        return true;
    }
}
