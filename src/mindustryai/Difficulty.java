package mindustryai;

/**
 * AI 难度倍率：只放大/缩小 AI 自己的节奏，不改游戏规则，也不给免费资源。
 *
 * <ul>
 *   <li>建造：并发工程单位数量、一次批量下单的规模</li>
 *   <li>军队：进攻所需的最小兵力优势</li>
 * </ul>
 */
public enum Difficulty {

    EASY("简单", 0.7f, 0.7f),
    NORMAL("标准", 1f, 1f),
    HARD("困难", 1.35f, 1.25f),
    BRUTAL("残酷", 1.7f, 1.5f);

    public final String title;
    /** 经济/建造节奏倍率。 */
    public final float economy;
    /** 军队规模/进攻积极性倍率。 */
    public final float military;

    Difficulty(String title, float economy, float military) {
        this.title = title;
        this.economy = economy;
        this.military = military;
    }

    public static Difficulty current() {
        return values()[Math.max(0, Math.min(values().length - 1, ModSettings.difficulty()))];
    }

    public static Difficulty next() {
        Difficulty[] all = values();
        return all[(current().ordinal() + 1) % all.length];
    }

    /** 按倍率放大数量，最少为 1。 */
    public int scaleCount(int base) {
        return Math.max(1, Math.round(base * economy));
    }
}
