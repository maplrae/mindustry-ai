package mindustryai.sim;

/**
 * 离线对战中的一方状态：真实成本/配方下的小型经济 + 军队 + 防御 + 编队。
 *
 * 纯数据类，不依赖 Mindustry；生产和战斗由 {@link NnBattleArena} 推进。
 */
public final class ArenaSide {

    /** 编队：影响防御、进攻与行军速度（对应布局头的输出）。 */
    public enum Formation {
        LINE("横线", 1.08f, 1.0f, 1.0f),
        WEDGE("楔形", 0.98f, 1.12f, 1.0f),
        COLUMN("纵队", 0.96f, 1.0f, 1.20f),
        TURTLE("龟缩", 1.14f, 0.94f, 0.95f);

        public final String title;
        public final float defense;
        public final float attack;
        public final float travel;

        Formation(String title, float defense, float attack, float travel) {
            this.title = title;
            this.defense = defense;
            this.attack = attack;
            this.travel = travel;
        }
    }

    public final String name;
    public final SimRules.MapSeed map;

    // 资源（与游戏物品对应）
    public float copper;
    public float lead;
    public float coal;
    public float sand;
    public float silicon;
    public float graphite;
    public float metaglass;

    // 建筑/钻机数量
    public int copperDrills = 1;
    public int leadDrills = 1;
    public int coalDrills;
    public int sandDrills;
    public int presses;
    public int smelters;
    public int generators = 1;
    public int kilns;
    public int factories = 1;
    public int duo = 1;

    // 军队
    public int army = 2;
    public int expedition;
    public int travelLeft;
    public int siege;
    public int attacksSent;
    public int retreats;

    // 状态
    public float coreHp = SimRules.CORE_HP;
    public float minCore = 1f;
    public float powerSat = 1f;
    public float powerDemand;
    public float unitProgress;
    public boolean recentlyDamaged;
    public Formation formation = Formation.LINE;
    public int targetAction;
    public int decisions;

    public ArenaSide(String name, SimRules.MapSeed map) {
        this.name = name;
        this.map = map;
        this.copper = 180f;
        this.lead = 70f;
        this.coal = 90f;
        this.sand = 60f;
        this.silicon = 0f;
        this.graphite = 20f;
        this.metaglass = 0f;
    }

    public float corePercent() {
        return Math.max(0f, coreHp / SimRules.CORE_HP);
    }

    public float totalArmy() {
        return army + expedition;
    }

    public int buildings() {
        return copperDrills + leadDrills + coalDrills + sandDrills
                + presses + smelters + generators + kilns + factories + duo;
    }
}
