package mindustryai.observe;

import mindustry.Vars;
import mindustry.ai.types.BuilderAI;
import mindustry.entities.Units;
import mindustry.game.Team;
import mindustry.game.Teams.TeamData;
import mindustry.type.Item;
import mindustry.world.Block;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustry.world.meta.BlockGroup;
import mindustry.world.meta.BlockFlag;

/**
 * 只读观察器：把队伍状态压缩成一个快照，供 HUD 和规则 AI 使用。
 */
public final class Observer {

    private Observer(){
    }

    public static TeamSnapshot snapshot(Team team){
        TeamData data = team.data();
        CoreBuild core = data.core();

        int[] itemCounts = new int[Vars.content.items().size];
        if(core != null){
            for(Item item : Vars.content.items()){
                itemCounts[item.id] = core.items.get(item);
            }
        }

        int builders = 0;
        for(var unit : data.units){
            if(unit.controller() instanceof BuilderAI || unit.type.buildSpeed > 0f){
                builders++;
            }
        }

        int drills = 0, logistics = 0, turrets = 0;
        for(var building : data.buildings){
            Block block = building.block;
            if(block.group == BlockGroup.drills){
                drills++;
            }
            if(block.group == BlockGroup.transportation){
                logistics++;
            }
            if(block.flags.contains(BlockFlag.turret)){
                turrets++;
            }
        }

        float threat = 0f;
        if(core != null){
            int[] count = {0};
            Units.nearbyEnemies(team, core.x, core.y, 480f, unit -> count[0]++);
            threat = count[0];
        }

        return new TeamSnapshot(team, core, itemCounts, data.cores.size, data.unitCount,
                builders, drills, logistics, turrets, threat);
    }
}
