package mindustryai.role;

/**
 * 五种 AI 角色。角色可以同时开启，由 RoleManager 统一调度。
 */
public enum Role {

    ENEMY("敌人", "完整经济 + 自由建造 + 军队"),
    DUEL("双方托管", "玩家队与敌方队同时交给 AI：自动建造、出兵、进攻"),
    ALLY("队友", "跟随、护卫、自动攻击"),
    PILOT("代打", "接管玩家单位，自主作战与辅助建造"),
    ASSIST("辅助", "情报面板、建造与威胁提示");

    public final String title;
    public final String description;

    Role(String title, String description){
        this.title = title;
        this.description = description;
    }
}
