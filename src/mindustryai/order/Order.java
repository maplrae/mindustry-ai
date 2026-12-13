package mindustryai.order;

/**
 * 一条高层指令（0.4.29 操控层）。
 *
 * 纯数据类，不引用任何游戏类型，方便离线测试。坐标使用世界坐标（像素），
 * 没有目标位置时用 {@link #NO_POSITION}。
 *
 * 设计原则：指令只描述“要做什么”，不直接改单位状态；
 * 具体移动、寻路、开火仍由原生 CommandAI / 建造由 Actuator 执行。
 */
public final class Order {

    public enum Type {
        MOVE("移动"),
        ATTACK_MOVE("攻击移动"),
        ATTACK_TARGET("攻击目标"),
        HOLD("坚守"),
        FOLLOW("跟随"),
        RETREAT("撤退"),
        MINE("采矿"),
        REPAIR("维修"),
        BUILD("建造"),
        RALLY("集结"),
        STANCE("姿态"),
        CANCEL("取消");

        public final String title;

        Type(String title) {
            this.title = title;
        }
    }

    /** 指令来源；数字越大优先级越高，人类指令覆盖一切。 */
    public enum Source {
        PLAYER(3),
        LLM(2),
        AI(1);

        public final int priority;

        Source(int priority) {
            this.priority = priority;
        }
    }

    /** 军队姿态，影响自动决策的保守程度。 */
    public enum Stance {
        AGGRESSIVE("激进"),
        BALANCED("均衡"),
        DEFENSIVE("保守"),
        ECONOMY("纯经济");

        public final String title;

        Stance(String title) {
            this.title = title;
        }
    }

    public static final float NO_POSITION = Float.NaN;
    public static final int NO_UNIT = -1;
    /** 全队指令的编队号。 */
    public static final int ALL_SQUADS = 0;

    public final Type type;
    /** 编队号：1~4 指定编队，0 表示整支军队。 */
    public final int squad;
    public final float x, y;
    /** FOLLOW / ATTACK_TARGET 的目标单位 id；-1 表示没有。 */
    public final int targetUnitId;
    public final Stance stance;
    public final Source source;
    /** 存活时间（秒）；<= 0 表示永久（人类指令通常永久）。 */
    public final float ttl;
    public final float createdAt;

    public Order(Type type, int squad, float x, float y, int targetUnitId,
                 Stance stance, Source source, float ttl, float createdAt) {
        this.type = type == null ? Type.CANCEL : type;
        this.squad = Math.max(ALL_SQUADS, Math.min(4, squad));
        this.x = x;
        this.y = y;
        this.targetUnitId = targetUnitId;
        this.stance = stance == null ? Stance.BALANCED : stance;
        this.source = source == null ? Source.AI : source;
        this.ttl = ttl;
        this.createdAt = createdAt;
    }

    /** 人类指令：默认永久。 */
    public static Order player(Type type, int squad, float x, float y, float now) {
        return new Order(type, squad, x, y, NO_UNIT, Stance.BALANCED, Source.PLAYER, 0f, now);
    }

    public static Order playerTarget(Type type, int squad, int unitId, float now) {
        return new Order(type, squad, NO_POSITION, NO_POSITION, unitId,
                Stance.BALANCED, Source.PLAYER, 0f, now);
    }

    public static Order playerStance(Stance stance, float now) {
        return new Order(Type.STANCE, ALL_SQUADS, NO_POSITION, NO_POSITION, NO_UNIT,
                stance, Source.PLAYER, 0f, now);
    }

    /** AI 指令：带 TTL，到时自动失效。 */
    public static Order ai(Type type, int squad, float x, float y, float ttl, float now) {
        return new Order(type, squad, x, y, NO_UNIT, Stance.BALANCED, Source.AI, ttl, now);
    }

    public boolean hasPosition() {
        return !Float.isNaN(x) && !Float.isNaN(y);
    }

    public boolean hasTargetUnit() {
        return targetUnitId != NO_UNIT;
    }

    public boolean permanent() {
        return ttl <= 0f;
    }

    public boolean expired(float now) {
        return ttl > 0f && now - createdAt > ttl;
    }

    public int priority() {
        return source.priority;
    }

    /** HUD 用的一行摘要。 */
    public String describe() {
        String who = source == Source.PLAYER ? "玩家" : source == Source.LLM ? "LLM" : "AI";
        String scope = squad == ALL_SQUADS ? "全队" : "编队 " + squad;
        if (type == Type.STANCE) {
            return "姿态：" + stance.title + "（" + who + "）";
        }
        return type.title + "（" + scope + "，" + who + "）";
    }
}
