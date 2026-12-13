package net.minecraftforge.event;

import net.minecraftforge.eventbus.api.Event;

/**
 * 命令注册事件（真实 Forge 类名 {@code net.minecraftforge.event.RegisterCommandsEvent}）。
 *
 * <p>真实形态：{@code getDispatcher()} 返回 Brigadier 的
 * {@code CommandDispatcher<CommandSourceStack>}，模组在监听器里
 * {@code event.getDispatcher().register(...)} 注册命令。本实现没有 Brigadier 影子类，
 * 因此这里如实以 {@code Object} 承载宿主命令表句柄，并暴露
 * {@link #getBuiltinCommandCount()} / {@link #getCommandSelection()}；
 * <b>不伪造</b>一个无法注册命令的假 dispatcher。</p>
 *
 * <p>触发时机：宿主命令表就绪（内置命令 + 插件命令已注册）、Forge 订阅者已登记之后，
 * 每次进程启动派发一次；无订阅者时零成本跳过。</p>
 */
public class RegisterCommandsEvent extends Event {

    /** 命令选择集名（与真实 Forge {@code Commands.CommandSelection} 取值一致）。 */
    public static final String SELECTION_ALL = "ALL";
    public static final String SELECTION_DEDICATED = "DEDICATED";
    public static final String SELECTION_INTEGRATED = "INTEGRATED";

    private final Object dispatcher;
    private final String commandSelection;
    private final int builtinCommandCount;

    public RegisterCommandsEvent(final Object dispatcher, final String commandSelection,
                                 final int builtinCommandCount) {
        this.dispatcher = dispatcher;
        this.commandSelection = (commandSelection != null) ? commandSelection : SELECTION_ALL;
        this.builtinCommandCount = builtinCommandCount;
    }

    /** 宿主命令表句柄（见类注释的诚实边界）。 */
    public Object getDispatcher() {
        return dispatcher;
    }

    /** 命令选择集（{@link #SELECTION_ALL} / {@link #SELECTION_DEDICATED} / ...）。 */
    public String getCommandSelection() {
        return commandSelection;
    }

    /** 当前命令表条目数（内置 + 插件；真实数据，不是猜值）。 */
    public int getBuiltinCommandCount() {
        return builtinCommandCount;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "{selection=" + commandSelection
                + ", commands=" + builtinCommandCount + "}";
    }
}
