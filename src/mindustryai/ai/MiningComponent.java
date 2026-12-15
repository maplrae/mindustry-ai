package mindustryai.ai;

import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.type.Item;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

/**
 * 挖矿组件：只负责“钻机 + 传送带把矿送回核心”。
 *
 * 和其他组件分开：
 * - 挖矿（本类）：铜/铅/煤/沙的钻机、传送带、并线；
 * - 加工（{@link ProcessingComponent}）：压机/熔炉把矿变成石墨/硅；
 * - 发电、工厂、炮塔、第二核心都不在这里。
 *
 * 一次只排一条矿线：排上一条就收工，等它彻底建完再排下一条。
 * 同时排几条（Fork 上排到 99 格铜线 + 三条别的线）会把核心铜一次花光，
 * 线铺到一半没钱、铜也运不回来，整局直接卡死。
 */
public final class MiningComponent {

    private MiningComponent() {
    }

    public static void update(Team team, CoreBuild core) {
        SimpleBrain.Box coreBox = SimpleBrain.box(core.tile.x, core.tile.y, core.block);
        for(Item item : new Item[]{Items.copper, Items.lead, Items.coal, Items.sand}){
            if(!SimpleBrain.hasOreNearCore(team, item)){
                continue;
            }
            SimpleBrain.ensureMining(team, item, SimpleBrain.miningNeed(team, item), coreBox);
            if(!team.data().plans.isEmpty()){
                return;
            }
        }
    }
}
