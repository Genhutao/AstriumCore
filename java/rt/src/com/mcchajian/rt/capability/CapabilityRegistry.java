package com.mcchajian.rt.capability;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 能力注册表：按"是否被请求"懒激活，激活顺序由依赖关系决定。
 *
 * <p>硬约束（默认输出逐字不变）：</p>
 * <ul>
 *   <li>没有能力被请求、也没有显式要求诊断时，本类<b>一行日志都不打</b>
 *       （{@code [cap]} 行数 = 0）。</li>
 *   <li>激活失败或依赖未激活时记录一条 {@code [cap] ERROR ...}；继续处理独立能力。</li>
 *   <li>激活顺序 = 依赖拓扑序（被依赖者先激活），同层按注册顺序稳定。</li>
 *   <li>卸载顺序 = 激活顺序的逆序。</li>
 * </ul>
 *
 * <p>诊断：{@link #report()} 返回一行 {@code [cap] requested=... active=...}。宿主只有在
 * {@link #anyRequested()} 为真或显式要求诊断（{@code MCCHAJIAN_CAP_REPORT=1} /
 * {@code -Dmcchajian.cap.report=1}）时才打印它。设置 {@code MCCHAJIAN_CAP_TRACE=1} 可额外
 * 看到每次 activate/deactivate 的 {@code [cap] activate ...} 行。</p>
 */
public final class CapabilityRegistry {

    /** 显式要求打印诊断行（即使没有能力被请求）。 */
    public static final String ENV_CAP_REPORT = "MCCHAJIAN_CAP_REPORT";
    /** 系统属性形式的诊断开关（单测/调试用）。 */
    public static final String PROP_CAP_REPORT = "mcchajian.cap.report";
    /** 激活/卸载追踪开关（只影响日志，不影响行为）。 */
    public static final String ENV_CAP_TRACE = "MCCHAJIAN_CAP_TRACE";

    /** 一条注册项：能力 + 依赖的能力 id + 激活结果。 */
    private static final class Entry {
        final Capability capability;
        final String[] requires;
        boolean active;
        String error;

        Entry(final Capability capability, final String[] requires) {
            this.capability = capability;
            this.requires = requires;
        }

        String id() {
            return capability.id();
        }
    }

    private final List<Entry> entries = new ArrayList<Entry>();
    private final List<String> requestedIds = new ArrayList<String>();
    private final List<Entry> activatedOrder = new ArrayList<Entry>();
    private boolean activated;

    /** 注册无依赖的能力。 */
    public void register(final Capability capability) {
        register(capability, new String[0]);
    }

    /**
     * 注册能力并声明它依赖的能力（依赖先激活）。
     *
     * @param capability 能力实例
     * @param requires   必须先激活的能力 id；未知 id 视为配置错误直接拒绝
     */
    public void register(final Capability capability, final String... requires) {
        if (capability == null) {
            throw new IllegalArgumentException("capability == null");
        }
        final String id = capability.id();
        if (id == null || id.trim().isEmpty()) {
            throw new IllegalArgumentException("capability id 为空");
        }
        if (find(id) != null) {
            throw new IllegalArgumentException("能力重复注册: " + id);
        }
        final String[] deps = (requires == null) ? new String[0] : requires.clone();
        for (final String dep : deps) {
            if (dep == null || find(dep) == null) {
                throw new IllegalArgumentException("能力 " + id + " 依赖未注册的能力: " + dep);
            }
        }
        entries.add(new Entry(capability, deps));
    }

    /**
     * 只激活 {@code isRequested()==true} 的能力以及它们的依赖闭包。
     *
     * <p>未被请求且不是任何被请求能力依赖的能力，连 {@code activate()} 都不会被调用。</p>
     */
    public void activateRequested() {
        if (activated) {
            return;
        }
        activated = true;
        requestedIds.clear();
        final Set<String> needed = new LinkedHashSet<String>();
        for (final Entry e : entries) {
            if (e.capability.isRequested()) {
                requestedIds.add(e.id());
                collect(e, needed);
            }
        }
        // 依赖拓扑序：被依赖者在前，同层保持注册顺序。
        final List<Entry> order = new ArrayList<Entry>();
        final Set<String> visiting = new HashSet<String>();
        final Set<String> done = new HashSet<String>();
        for (final Entry e : entries) {
            if (needed.contains(e.id())) {
                visit(e, needed, visiting, done, order);
            }
        }
        for (final Entry e : order) {
            final String blockedBy = inactiveDependency(e);
            if (blockedBy != null) {
                e.error = "required capability " + blockedBy + " is inactive";
                System.out.println("[cap] ERROR " + e.id() + " activate skipped: " + e.error);
                continue;
            }
            try {
                e.capability.activate();
            } catch (final Throwable t) {
                e.error = describe(t);
                System.out.println("[cap] ERROR " + e.id() + " activate failed: " + e.error);
                continue;
            }
            e.active = true;
            activatedOrder.add(e);
            if (traceEnabled()) {
                try {
                    System.out.println("[cap] " + e.id() + " activate ok status=" + e.capability.status());
                } catch (final Throwable t) {
                    System.out.println("[cap] ERROR " + e.id() + " status failed: " + describe(t));
                }
            }
        }
    }

    /** 逆序卸载已激活的能力；单个卸载失败只记日志并继续。 */
    public void deactivateAll() {
        for (int i = activatedOrder.size() - 1; i >= 0; i--) {
            final Entry e = activatedOrder.get(i);
            try {
                e.capability.deactivate();
                trace(e.id() + " deactivate ok");
            } catch (final Throwable t) {
                System.out.println("[cap] ERROR " + e.id() + " deactivate failed: " + describe(t));
            }
            e.active = false;
        }
        activatedOrder.clear();
    }

    /** 是否至少有一个能力被显式请求（诊断行打印条件之一）。 */
    public boolean anyRequested() {
        return !requestedIds.isEmpty();
    }

    /** 一行诊断：{@code [cap] requested=<ids|none> active=<ids|none>}（顺序 = 激活顺序）。 */
    public String report() {
        final StringBuilder sb = new StringBuilder("[cap] requested=");
        appendIds(sb, requestedIds);
        sb.append(" active=");
        final List<String> activeIds = new ArrayList<String>(activatedOrder.size());
        for (final Entry e : activatedOrder) {
            activeIds.add(e.id());
        }
        appendIds(sb, activeIds);
        return sb.toString();
    }

    /** 诊断行是否被显式要求（不看是否有能力被请求）。 */
    public static boolean reportWanted() {
        return nonEmpty(System.getenv(ENV_CAP_REPORT)) || nonEmpty(System.getProperty(PROP_CAP_REPORT));
    }

    // ------------------------------------------------------------------

    private String inactiveDependency(final Entry entry) {
        for (final String id : entry.requires) {
            final Entry dependency = find(id);
            if (dependency == null || !dependency.active) {
                return id;
            }
        }
        return null;
    }

    private Entry find(final String id) {
        for (final Entry e : entries) {
            if (e.id().equals(id)) {
                return e;
            }
        }
        return null;
    }

    private void collect(final Entry e, final Set<String> needed) {
        if (!needed.add(e.id())) {
            return;
        }
        for (final String dep : e.requires) {
            final Entry d = find(dep);
            if (d != null) {
                collect(d, needed);
            }
        }
    }

    private void visit(final Entry e, final Set<String> needed, final Set<String> visiting,
                       final Set<String> done, final List<Entry> order) {
        if (!needed.contains(e.id()) || done.contains(e.id())) {
            return;
        }
        if (!visiting.add(e.id())) {
            // 依赖成环：记一行诊断（只有在能力被请求时才会走到这里），不崩宿主。
            System.out.println("[cap] ERROR " + e.id() + " dependency cycle");
            return;
        }
        for (final String dep : e.requires) {
            final Entry d = find(dep);
            if (d != null) {
                visit(d, needed, visiting, done, order);
            }
        }
        visiting.remove(e.id());
        if (done.add(e.id())) {
            order.add(e);
        }
    }

    private static void appendIds(final StringBuilder sb, final List<String> ids) {
        if (ids.isEmpty()) {
            sb.append("none");
            return;
        }
        for (int i = 0; i < ids.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(ids.get(i));
        }
    }

    private static boolean traceEnabled() {
        return nonEmpty(System.getenv(ENV_CAP_TRACE));
    }

    private static void trace(final String message) {
        if (traceEnabled()) {
            System.out.println("[cap] " + message);
        }
    }

    /** 取异常链最内层消息，避免 null。 */
    private static String describe(final Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        final String msg = cur.getMessage();
        return (msg != null && !msg.isEmpty()) ? msg : cur.getClass().getName();
    }

    private static boolean nonEmpty(final String value) {
        return value != null && !value.trim().isEmpty();
    }
}
