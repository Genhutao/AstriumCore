package {{PACKAGE}};

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * {{PLUGIN_NAME}} 主类。
 *
 * <p>说明：
 * <ul>
 *   <li>Paper 1.21.x / 1.20.x 通用，编译目标由 Maven profile 或 Gradle -PjavaRelease 决定。</li>
 *   <li>若目标是 Folia，请勿使用 BukkitScheduler，改用：
 *       {@code getServer().getGlobalRegionScheduler()}（全局任务）
 *       或 {@code Bukkit.getRegionScheduler().run(plugin, location, task)}（区域任务）。</li>
 * </ul>
 */
public final class {{PLUGIN_CLASS}} extends JavaPlugin {

    private static {{PLUGIN_CLASS}} instance;

    public static {{PLUGIN_CLASS}} getInstance() {
        return instance;
    }

    @Override
    public void onEnable() {
        instance = this;
        saveDefaultConfig();

        // 注册命令
        var cmd = getCommand("{{CMD}}");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }

        getLogger().info("{{PLUGIN_NAME}} v" + getDescription().getVersion() + " 已启用");
    }

    @Override
    public void onDisable() {
        getLogger().info("{{PLUGIN_NAME}} 已卸载");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("{{CMD}}.admin")) {
                sender.sendMessage("§c你没有权限执行该命令。");
                return true;
            }
            reloadConfig();
            sender.sendMessage("§a配置已重载。");
            return true;
        }

        sender.sendMessage("§e{{PLUGIN_NAME}} §7v" + getDescription().getVersion());
        sender.sendMessage("§7/{{CMD}} reload §8- 重载配置");
        return true;
    }
}
