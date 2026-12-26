package mindustryai.ai;

import mindustry.game.Team;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.ModSettings;
import mindustryai.schedule.BuildPreset;
import mindustryai.schedule.BuildState;
import mindustryai.schedule.ComponentPriority;
import mindustryai.schedule.FocusBatch;

/**
 * 经济组件注册表：组件按 {@link ComponentPriority} 的静态基准序排列（旧的硬编码数组顺序
 * 由它派生，工单 08 起不再手写顺序），旧阶段适配器恒排最末位。
 *
 * 工单 06：每个组件对应一个 {@link BuildPreset.ComponentId}；关闭的组件直接跳过（等同返回 IDLE），
 * 让位给后续组件继续跑。{@code /ai build off} 仍是建造急停（在 SimpleBrain 入口统一拦）。
 *
 * 工单 08：废除"`team.data().plans` 非空即整轮 return"的全局硬闸。每队一个
 * {@link FocusBatch}，由 {@link #update} 在调用每个组件前用 {@link FocusBatch#mayQueue}
 * 判断它能否开新批次：
 * - 没有在途计划 → 任何组件都可以开批；
 * - 在途计划 ≤6（或焦点批次完成度 ≥70%）→ 放行，任何组件可以开批；
 * - 否则只有焦点批次归属组件（继续补齐自己的计划）与紧急组件可以开批。
 */
public final class EconomyModules {

    /** 注册的组件（顺序由 {@link #orderByPriority} 按纯 Java 静态基准序排好）。 */
    private static final EconomyComponent[] COMPONENTS = orderByPriority(
            new MiningComponent(),
            new ProcessingComponent(),
            new PowerComponent(),
            new KilnComponent(),
            new LegacyStageAdapter()
    );

    private EconomyModules() {
    }

    /**
     * 按 {@link ComponentPriority} 的静态基准序排列组件（升序 = 优先）；
     * 没有类别的组件（旧阶段适配器）恒排最后。
     */
    private static EconomyComponent[] orderByPriority(EconomyComponent... components) {
        EconomyComponent[] ordered = components.clone();
        java.util.Arrays.sort(ordered, (a, b) -> {
            ComponentPriority.Kind ka = a.kind();
            ComponentPriority.Kind kb = b.kind();
            if (ka == null && kb == null) {
                return 0;
            }
            if (ka == null) {
                return 1;
            }
            if (kb == null) {
                return -1;
            }
            return ComponentPriority.compare(ka, kb, ComponentPriority.Dynamics.none());
        });
        return ordered;
    }

    /**
     * 按优先级推进组件（工单 08 新调度器）：焦点批次闸门决定谁可以开新批次，
     * 组件返回三态。
     *
     * @return 本轮管线结果：{@link BuildState#QUEUED} 有组件排上计划/推进了阶段；
     *         {@link BuildState#BUSY} 焦点批次仍在施工且没有新进展；{@link BuildState#IDLE}
     *         没有任何组件有动作（调用方可以继续走维护/兜底）
     */
    public static BuildState update(Team team, CoreBuild core) {
        boolean legacy = ModSettings.legacyPipeline();
        FocusBatch focus = SimpleBrain.focusBatch();
        int pending = team.data().plans.size;
        // 工单 08：焦点批次的剩余量 = **它自己**还没建完的计划数（不是整个队列长度：
        // 别人的计划算进来会让 remaining 虚高，永远到不了放行阈值，闸门形同虚设）。
        focus.syncPending(focus.countPending(key -> SimpleBrain.planStillQueued(team, key)));
        // 有组件被焦点闸门挡下 = 焦点批次仍在施工（spec:104）：本轮以 BUSY 收尾，
        // 不能返回 IDLE——那会让调用方掉进维护/物流兜底，绕过焦点批次护栏。
        boolean gated = false;

        for(EconomyComponent component : COMPONENTS){
            // legacy-0.6 是迁移期旧路径对照档：只跑最末位的旧阶段适配器
            // （新经济组件不参与），保持 A/B 对照语义；Contract 阶段整个丢弃。
            if(legacy && !(component instanceof LegacyStageAdapter)){
                continue;
            }
            if(!component.enabled()){
                continue;
            }

            ComponentPriority.Kind kind = component.kind();
            if(kind == null){
                // 旧阶段适配器（票 07 约束）：只有完全没在途计划时才推进。
                if(pending > 0){
                    continue;
                }
            }else if(!focus.mayQueue(kind, pending, false)){
                // 焦点批次未放行，也不是焦点组件：本轮不让它开新批次。
                gated = true;
                continue;
            }

            int before = team.data().plans.size;
            BuildState state = component.update(team, core);
            int after = team.data().plans.size;
            if(after > before){
                // 单批规模上限按**建筑数**算，不是计划数：一条 40 格矿线 = 1 台钻机 + 40 个
                // 传送带计划，按计划数算会被整条截断（矿线断一半 = 钻机变孤岛）。
                int buildings = SimpleBrain.countNewBuildings(team, before);
                if(kind != null && !focus.batchSizeAllowed(kind, buildings, false)){
                    // 超上限：整批回滚（建筑和它的供料带一起撤，不留孤带）。
                    // 什么都没排上：返回 BUSY 结束本轮（QUEUED 会被当成"本轮有推进"，
                    // stuckTicks 被清空，物流兜底永远不跑）。
                    SimpleBrain.rollbackPlansFrom(team, before);
                    return BuildState.BUSY;
                } else {
                    focus.noteQueued(kind, before, after);
                    SimpleBrain.noteFocusPlans(team, focus, before);
                }
                return BuildState.QUEUED;
            }
            if(state == BuildState.QUEUED){
                return BuildState.QUEUED;
            }
            if(state == BuildState.BUSY){
                return BuildState.BUSY;
            }
        }
        return gated ? BuildState.BUSY : BuildState.IDLE;
    }
}
