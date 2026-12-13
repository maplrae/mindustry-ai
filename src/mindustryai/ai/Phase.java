package mindustryai.ai;

/**
 * 经济状态机的大阶段。
 *
 * 原来的 61 个建造阶段仍然是一个线性表，这里在它上面加一层显式状态：
 * 每个阶段号都归属一个 {@link Phase}，HUD 和日志按状态显示，切换时记事件。
 * 阶段内部的行为不变，仍然是真实的钻机、传送带、冶炼和施工。
 */
public enum Phase {

    BOOTSTRAP("启动", 0, 3),
    ECONOMY("经济", 4, 12),
    INDUSTRY("工业", 13, 27),
    MILITARY("军事", 28, 44),
    EXPAND("扩张", 45, 60),
    SUSTAIN("维持", Integer.MAX_VALUE, Integer.MAX_VALUE);

    public final String title;
    private final int from;
    private final int to;

    Phase(String title, int from, int to) {
        this.title = title;
        this.from = from;
        this.to = to;
    }

    public static Phase of(int stage, int total) {
        if (stage >= total) {
            return SUSTAIN;
        }
        for (Phase phase : values()) {
            if (phase != SUSTAIN && stage >= phase.from && stage <= phase.to) {
                return phase;
            }
        }
        return EXPAND;
    }
}
