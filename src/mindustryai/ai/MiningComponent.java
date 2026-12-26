package mindustryai.ai;

import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.type.Item;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.ModSettings;
import mindustryai.schedule.BuildPreset;
import mindustryai.schedule.BuildState;
import mindustryai.schedule.ComponentPriority;

/**
 * 挖矿组件：只负责“钻机 + 传送带把矿送回核心”（工单 08 接入三态契约与焦点批次）。
 *
 * 一次只排一条矿线：排上一条就收工，等它彻底建完再排下一条。
 * 同时排几条（Fork 上排到 99 格铜线 + 三条别的线）会把核心铜一次花光，
 * 线铺到一半没钱、铜也运不回来，整局直接卡死。
 *
 * 远端矿（60–130 格）与近矿走同一套选点评分、{@code joinBelt} 并线、
 * {@code affordableLine} 预算与回本判断——没有远矿特设参数（spec:95）。
 *
 * 下游组件（发电/加工/窑炉）都用 {@link #satisfied} 判断“矿够了没有”。
 */
public final class MiningComponent implements EconomyComponent {

    /** 某种矿连续这么多轮放不下钻机，就不再等它（矿点太远/被挡）。 */
    private static final int STALL_GATE = 20;

    @Override
    public String name() {
        return "挖矿";
    }

    @Override
    public ComponentPriority.Kind kind() {
        return ComponentPriority.Kind.MINING;
    }

    @Override
    public boolean enabled() {
        return ModSettings.buildComponentEnabled(BuildPreset.ComponentId.BASIC_MINING);
    }

    @Override
    public BuildState update(Team team, CoreBuild core) {
        SimpleBrain.Box coreBox = SimpleBrain.box(core.tile.x, core.tile.y, core.block);
        // QUEUED 只看**自己本轮新排的计划数**（spec:103）："队列非空"可能是别的组件排的，
        // 拿它冒充 QUEUED 会让管线在本组件提前收工、后面的组件永远轮不到。
        int before = team.data().plans.size;
        for(Item item : new Item[]{Items.copper, Items.lead, Items.coal, Items.sand}){
            if(!SimpleBrain.hasOreNearCore(team, item)){
                continue;
            }
            SimpleBrain.ensureMining(team, item, SimpleBrain.miningNeed(team, item), coreBox);
            if(team.data().plans.size > before){
                return BuildState.QUEUED;
            }
        }
        return BuildState.IDLE;
    }

    /**
     * 四种矿都补到目标数量（或长时间放不下钻机）时返回 true。
     *
     * 下游组件靠这个判断能不能开工：挖矿线还在排队时插进一台压机，
     * 派工是“先建筑、后传送带”，工程单位会先去搬压机，矿线停在半路、
     * 铜钱花光，结果连铜钻都建不出来（Maze 实测核心铜一路 0）。
     */
    public static boolean satisfied(Team team) {
        for(Item item : new Item[]{Items.copper, Items.lead, Items.coal, Items.sand}){
            if(!SimpleBrain.hasOreNearCore(team, item)){
                continue;
            }
            if(SimpleBrain.countDrills(team, item, null) >= SimpleBrain.miningNeed(team, item)){
                continue;
            }
            if(SimpleBrain.miningStallRounds(item) > STALL_GATE){
                continue;
            }
            return false;
        }
        return true;
    }
}
