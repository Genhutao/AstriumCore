package org.bukkit.permissions;

/**
 * 表示一个"可能是管理员（OP）"的服务器操作者。
 *
 * <p>本接口是 {@link Permissible} 的父接口：{@link PermissibleBase} 通过它读取
 * {@link #isOp()} 的<b>真实值</b>（数据源见 {@code com.mcchajian.rt.permission.OpsJsonSource}，
 * 即服务器的 {@code ops.json}），因此 {@code PermissionDefault.OP/NOT_OP} 的判定不是编造值。
 *
 * <p>本类为 P<em>权限系统</em>手写真实实现（替代 codegen 生成壳），已登记在
 * {@code tools/codegen/skip-runtime.txt}。
 */
public interface ServerOperator {

    /**
     * 该操作者是否为管理员（OP）。
     *
     * @return {@code true} 表示在 {@code ops.json} 中被列为 OP（level &gt; 0）
     */
    boolean isOp();

    /**
     * 设置管理员状态（真实写入进程内的 OP 表；持久化边界见实现说明）。
     *
     * @param value 新的 OP 状态
     */
    void setOp(boolean value);
}
