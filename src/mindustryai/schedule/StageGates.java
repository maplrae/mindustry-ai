package mindustryai.schedule;

import java.util.function.Predicate;

/**
 * 工单 06：旧 61 阶段表（阶段名 + 所属建造组件）的单一事实来源（纯 Java，可离线测试）。
 *
 * 阶段名与组件归属写在同一张表里：改阶段表必须同步改这里（两张表分处两文件曾错位过：
 * 票 06 评审抓到 stage 47/48 被误归 UNIT_FACTORY、注释写成 26 个军事阶段）。
 * 用途：关闭某个组件时，阶段表跳过对应阶段（等同返回 IDLE 让位），继续跑其余阶段；
 * 24 个军事阶段按 DEFENSE / UNIT_FACTORY 细分（旧 stage 10..60 的 24 个军事阶段已核对无遗漏）。
 * 票 07 会把非军事旧阶段包进 LegacyStageAdapter；票 24 删除整个阶段表。
 */
public final class StageGates {

    /** 阶段名表（索引 = stage）。改这里必须同步改下面的 componentFor。 */
    public static final String[] NAMES = {
            "铜矿线", "铅矿线", "石墨压机", "压机煤线",
            "硅熔炉", "熔炉沙线", "熔炉煤线", "燃烧发电机",
            "发电机煤线", "电网节点", "地面工厂", "工厂铅线", "工厂硅线",
            "散射炮+双管", "炮塔弹药线",
            "第二发电机", "电网扩展", "维修器", "分矿", "扩建核心", "分矿矿线",
            "电力扩容", "空军工厂", "空军硅线",
            "T2 重构器", "重构器硅线", "重构器石墨线", "电弧炮",
            "第二铜线", "第二铅线", "第二石墨压机", "压机煤线2",
            "第二硅熔炉", "熔炉沙线2", "熔炉煤线2",
            "玻璃窑炉", "窑炉沙线", "窑炉铅线", "窑炉出料",
            "水泵", "蒸汽发电机", "蒸汽发电机煤线", "水管",
            "电池组", "前推电网", "前线电弧炮群", "钛矿线",
            "双管炮", "双管弹药线", "第二地面工厂", "地面工厂补给",
            "第二空军工厂", "空军工厂补给", "多钻头（铜铅）", "多钻头（煤沙）",
            "气动钻机", "第二 T2 重构器", "第二重构器补给",
            "太阳能", "Lancer 炮塔", "前线防御墙"
    };

    /** 阶段数（从 NAMES 派生，避免两处数字漂移）。 */
    public static final int STAGE_COUNT = NAMES.length;

    private StageGates() {
    }

    /** 阶段名（越界返回「维护」，与 SimpleBrain.stageName 一致）。 */
    public static String name(int stage) {
        return stage >= 0 && stage < NAMES.length ? NAMES[stage] : "维护";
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

    /**
     * 工单 07：旧分矿阶段（18/20/28/29）已由基础采矿组件接管，适配器必须跳过（spec:122）。
     * 与 {@link #componentFor} 放在同一张表文件里（规则 9：编号↔语义单一存放）。
     */
    public static boolean isMigratedMiningStage(int stage) {
        return stage == 18 || stage == 20 || stage == 28 || stage == 29;
    }

    /**
     * 工单 10：旧加工阶段（30~34：第二压机/压机煤线2/第二硅熔炉/熔炉沙线2/熔炉煤线2）
     * 已由基础加工组件接管（spec:96「硅熔炉目标 1→2 台，收编旧阶段 32」），适配器必须跳过。
     * 与 {@link #componentFor} 放在同一张表文件里（规则 9）。
     */
    public static boolean isMigratedProcessingStage(int stage) {
        return stage >= 30 && stage <= 34;
    }

    /**
     * 工单 07/10：LegacyStageAdapter 是否跳过该阶段：军事阶段（24 个，工单 16-18 的新组件接管）、
     * 已迁移的旧分矿阶段（18/20/28/29）与已迁移的旧加工阶段（30~34）。
     */
    public static boolean adapterSkips(int stage) {
        return isMigratedMiningStage(stage) || isMigratedProcessingStage(stage) || isMilitary(stage);
    }

    /** 工单 07：重阶段（18/20/46，扫描重，需要 60 tick 节流）。18/20 适配器不跑，实际只剩 46。 */
    public static boolean isHeavyStage(int stage) {
        return stage == 18 || stage == 20 || stage == 46;
    }
}
