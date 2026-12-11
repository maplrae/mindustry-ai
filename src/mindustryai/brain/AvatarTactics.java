package mindustryai.brain;

/**
 * 代打的行为规则：被打还击、空闲集结、带兵进攻。
 *
 * 纯 Java，不依赖游戏对象；AvatarAI 直接调用这些规则，离线模拟也复用同一份逻辑，
 * 保证“模拟出来的行为”和游戏里跑的是同一套判断。
 */
public final class AvatarTactics {

    /** 至少这么多友军战斗单位才主动进攻。 */
    public static final int ATTACK_SQUAD_MIN = 5;

    public enum Idle {
        ATTACK("带兵进攻"),
        RALLY("回核心集结"),
        GUARD("原地驻守");

        public final String title;

        Idle(String title) {
            this.title = title;
        }
    }

    private AvatarTactics() {
    }

    /**
     * 被打时优先还击：必须有武器、刚受过伤、且敌人在还击半径内。
     * 建造中被打也会走这条规则，先还手再继续施工。
     */
    public static boolean retaliate(boolean hasWeapons, boolean underAttack, boolean enemyInRange) {
        return hasWeapons && underAttack && enemyInRange;
    }

    /**
     * 没有敌人也没有建造任务时的调度：
     * 友军够多、有敌方核心、核心附近没威胁 -> 带兵进攻；
     * 否则离核心太远就回撤集结，已经在核心旁就驻守。
     */
    public static Idle idleOrder(int squad, boolean hasEnemyCore, boolean threatNearCore,
                                 boolean coreFar) {
        if (hasEnemyCore && squad >= ATTACK_SQUAD_MIN && !threatNearCore) {
            return Idle.ATTACK;
        }
        return coreFar ? Idle.RALLY : Idle.GUARD;
    }
}
