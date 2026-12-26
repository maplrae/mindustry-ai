package mindustryai.schedule;

import java.util.function.Predicate;

/**
 * 工单 06：旧 61 阶段表（SimpleBrain.STAGE_NAMES）→ 建造组件的映射（纯 Java，可离线测试）。
 *
 * 用途：关闭某个组件时，阶段表跳过对应阶段（等同返回 IDLE 让位），继续跑其余阶段；
 * 24 个军事阶段按 DEFENSE / UNIT_FACTORY 细分（旧 stage 10..60 的 24 个军事阶段已核对无遗漏）。
 * 票 07 会把非军事旧阶段包进 LegacyStageAdapter；票 24 删除整个阶段表。
 */
public final class StageGates {

    /** STAGE_NAMES 的长度（61）。 */
    public static final int STAGE_COUNT = 61;

    private StageGates() {
    }

    /**
     * 阶段编号 → 所属组件；无组件归属（如「扩建核心」）返回 null（始终允许）。
     */
    public static BuildPreset.ComponentId componentFor(int stage) {
        return switch (stage) {
            // 基础采矿：铜/铅矿线、分矿、第二铜铅线、多钻头、气动钻机
            case 0, 1, 18, 20, 28, 29, 53, 54, 55 -> BuildPreset.ComponentId.BASIC_MINING;
            // 基础加工：压机/熔炉及其煤/沙线（含第二台）
            case 2, 3, 4, 5, 6, 30, 31, 32, 33, 34 -> BuildPreset.ComponentId.BASIC_PROCESSING;
            // 电力：燃烧机/电网/电力扩容/泵/蒸汽机/水管/电池/太阳能
            case 7, 8, 9, 15, 16, 21, 39, 40, 41, 42, 43, 58 -> BuildPreset.ComponentId.POWER;
            // 高级加工：玻璃窑炉及沙/铅/出料线
            case 35, 36, 37, 38 -> BuildPreset.ComponentId.ADVANCED_PROCESSING;
            // 高级挖矿：钛矿线
            case 46 -> BuildPreset.ComponentId.ADVANCED_MINING;
            // 单位工厂：地面/空军工厂、重构器、补给
            case 10, 11, 12, 22, 23, 24, 25, 26, 49, 50, 51, 52, 56, 57 -> BuildPreset.ComponentId.UNIT_FACTORY;
            // 防御维修：炮塔/弹药线/维修器/电弧/前推电网/Lancer/前线墙
            case 13, 14, 17, 27, 44, 45, 47, 48, 59, 60 -> BuildPreset.ComponentId.DEFENSE;
            // 扩建核心等不属于任何组件：始终允许
            default -> null;
        };
    }

    /** 该阶段是否允许运行（无归属阶段始终允许；有归属按组件开关）。 */
    public static boolean allowed(int stage, Predicate<BuildPreset.ComponentId> enabled) {
        BuildPreset.ComponentId id = componentFor(stage);
        return id == null || enabled.test(id);
    }

    /** 该阶段是否属于军事（工厂/防御）阶段。 */
    public static boolean isMilitary(int stage) {
        BuildPreset.ComponentId id = componentFor(stage);
        return id == BuildPreset.ComponentId.UNIT_FACTORY || id == BuildPreset.ComponentId.DEFENSE;
    }
}
