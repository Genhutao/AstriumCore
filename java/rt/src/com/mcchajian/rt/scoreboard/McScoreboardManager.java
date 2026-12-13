package com.mcchajian.rt.scoreboard;

import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.ScoreboardManager;

/**
 * {@link ScoreboardManager} 的<b>真实实现</b>（进程级单例）。
 *
 * <p>语义对齐 Bukkit/Paper：
 * <ul>
 *   <li>{@link #getMainScoreboard()} = 服务端主计分板（<b>同一实例</b>，懒创建）；</li>
 *   <li>{@link #getNewScoreboard()} = 每次都新建一个独立计分板（供
 *       {@code Player#setScoreboard} 使用）。</li>
 * </ul>
 *
 * <p><b>为什么没有"主计分板持久化"</b>：vanilla 主计分板随世界存档
 * （{@code ScoreboardSaveData}）落盘。本运行时还没有计分板存档读写接线（属未实现的
 * 存档子系统），因此主计分板是<b>进程内</b>状态，重启不保留——这是明确的范围外行为，
 * 不是"看起来保存了其实没保存"（本类不写任何假存档文件）。
 */
public final class McScoreboardManager implements ScoreboardManager {

    private static final McScoreboardManager INSTANCE = new McScoreboardManager();

    /** 主计分板（懒创建后固定不变）。 */
    private volatile McScoreboard main;

    private McScoreboardManager() {
    }

    /** 进程级单例（{@code Server#getScoreboardManager()} 返回它）。 */
    public static McScoreboardManager instance() {
        return INSTANCE;
    }

    @Override
    public Scoreboard getMainScoreboard() {
        McScoreboard board = main;
        if (board == null) {
            synchronized (this) {
                board = main;
                if (board == null) {
                    board = new McScoreboard();
                    main = board;
                    // C2：主计分板 = Server 级广播（ServerScoreboard.broadcastAll 语义）；
                    // getNewScoreboard() 的板默认未挂接玩家，Player#setScoreboard 才定向下发。
                    board.markMainScoreboard();
                }
            }
        }
        return board;
    }

    @Override
    public Scoreboard getNewScoreboard() {
        return new McScoreboard();
    }

    /** 主计分板是否已创建（诊断/自测用；避免测试时无谓创建）。 */
    boolean mainCreated() {
        return main != null;
    }

    @Override
    public String toString() {
        return "McScoreboardManager{main=" + main + "}";
    }
}
