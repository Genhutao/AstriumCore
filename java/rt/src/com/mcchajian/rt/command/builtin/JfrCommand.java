package com.mcchajian.rt.command.builtin;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import org.bukkit.command.CommandSender;

import com.mcchajian.rt.command.JfrRecordings;

/**
 * {@code /jfr <start|stop|dump|list> [name] [filename]} —— JDK Flight Recorder 真实录制。
 *
 * <p><b>真实实现</b>：{@link JfrRecordings} 使用 {@link jdk.jfr.Recording} 抓取本 JVM 运行数据，
 * 落盘为真实 {@code .jfr} 二进制（文件头 {@code FLR\0}）。相对文件名写到 {@code debug/}；
 * 绝对路径原样。没有 JFR 或写盘失败时如实报错，不伪造成功。
 *
 * <p>权限：{@code minecraft.command.jfr}（默认 OP）。
 */
public final class JfrCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "jfr";
    }

    @Override
    public String permission() {
        return "minecraft.command.jfr";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/jfr <start|stop|dump|list> [name] [filename]";
    }

    @Override
    public String description() {
        return "JDK Flight Recorder 录制（真实 .jfr 文件）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0) {
            return CommandSupport.usage(sender, this);
        }
        final String action = args[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "start": {
                if (args.length > 3) {
                    return CommandSupport.usage(sender, this);
                }
                final String name = args.length >= 2 ? args[1] : "default";
                final String filename = args.length == 3 ? args[2] : null;
                try {
                    final Path file = JfrRecordings.start(name, filename);
                    CommandSupport.send(sender, "Started JFR recording '" + name + "'"
                            + (file != null
                                    ? " (will save to " + file.toAbsolutePath() + ")"
                                    : " (no file configured; use /jfr dump " + name + " <file>)"));
                    return true;
                } catch (IllegalStateException ex) {
                    if ("already running".equals(ex.getMessage())) {
                        return CommandSupport.error(sender,
                                "A JFR recording named '" + name + "' is already running.");
                    }
                    return CommandSupport.error(sender,
                            "Failed to start JFR recording: " + describe(ex));
                } catch (IOException | RuntimeException | LinkageError ex) {
                    return CommandSupport.error(sender,
                            "Failed to start JFR recording: " + describe(ex));
                }
            }
            case "stop": {
                if (args.length > 2) {
                    return CommandSupport.usage(sender, this);
                }
                final String name = args.length == 2 ? args[1] : "default";
                try {
                    final JfrRecordings.Written written = JfrRecordings.stop(name, null);
                    if (written.file() != null) {
                        CommandSupport.send(sender, "Stopped JFR recording '" + name
                                + "' (saved " + written.file().toAbsolutePath() + ", "
                                + written.bytes() + " bytes)");
                    } else {
                        CommandSupport.send(sender, "Stopped JFR recording '" + name
                                + "' (no file configured; use /jfr dump " + name + " <file>)");
                    }
                    return true;
                } catch (IllegalStateException ex) {
                    return CommandSupport.error(sender,
                            "No JFR recording named '" + name + "' is running.");
                } catch (IOException | RuntimeException | LinkageError ex) {
                    return CommandSupport.error(sender,
                            "Failed to stop JFR recording '" + name + "': " + describe(ex));
                }
            }
            case "dump": {
                if (args.length > 3) {
                    return CommandSupport.usage(sender, this);
                }
                final String name = args.length >= 2 ? args[1] : "default";
                final String filename = args.length == 3 ? args[2] : null;
                try {
                    final JfrRecordings.Written written = JfrRecordings.dump(name, filename);
                    CommandSupport.send(sender, "Dumped JFR recording '" + name + "' to "
                            + written.file().toAbsolutePath() + " (" + written.bytes() + " bytes)");
                    return true;
                } catch (IllegalStateException ex) {
                    return CommandSupport.error(sender,
                            "No JFR recording named '" + name + "' is running.");
                } catch (IOException | RuntimeException | LinkageError ex) {
                    return CommandSupport.error(sender,
                            "Failed to dump JFR recording '" + name + "': " + describe(ex));
                }
            }
            case "list": {
                if (args.length != 1) {
                    return CommandSupport.usage(sender, this);
                }
                final List<String> names = JfrRecordings.activeNames();
                if (names.isEmpty()) {
                    CommandSupport.send(sender, "Active JFR recordings (0)");
                } else {
                    CommandSupport.send(sender, "Active JFR recordings (" + names.size() + "): "
                            + String.join(", ", names));
                }
                return true;
            }
            default:
                return CommandSupport.error(sender, "Unknown JFR action: " + args[0]
                        + " (expected start, stop, dump, or list).");
        }
    }

    private static String describe(final Throwable t) {
        if (t == null) {
            return "unknown error";
        }
        final String message = t.getMessage();
        return t.getClass().getSimpleName() + (message == null || message.isEmpty()
                ? "" : ": " + message);
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length != 1) {
            return List.of();
        }
        return List.of("start", "stop", "dump", "list");
    }
}
