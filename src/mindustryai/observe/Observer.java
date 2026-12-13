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

    /** 每队一份快照缓存：双方托管时两队会交替查询，单槽缓存会一直失效。 */
    private static final TeamSnapshot[] cached = new TeamSnapshot[256];
    private static final float[] cachedAt = new float[256];

    static{
        java.util.Arrays.fill(cachedAt, Float.NEGATIVE_INFINITY);
    }

    public static TeamSnapshot snapshot(Team team){
        // HUD、建造 AI、军队 AI 每帧都会问一遍；0.25 秒内复用同一份快照，少建很多数组。
        if(team.id >= 0 && team.id < cached.length
                && arc.util.Time.time - cachedAt[team.id] < 0.25f
                && cached[team.id] != null
                && cached[team.id].team == team){
            return cached[team.id];
        }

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
            // 核心周围 90 格：远程炮火和空军经常在更远的位置就开火。
            Units.nearbyEnemies(team, core.x, core.y, 720f, unit -> count[0]++);

            // 敌人绕开核心先拆矿线/工厂时，被打建筑周围也算威胁。
            int scanned = 0;
            for(var building : data.buildings){
                if(building == core || scanned >= 8){
                    continue;
                }
                if(building.wasRecentlyDamaged()){
                    scanned++;
                    Units.nearbyEnemies(team, building.x, building.y, 320f, unit -> count[0]++);
                }
            }

            threat = count[0];
            // 核心在最近 5 秒内确实挨过打但附近扫不到单位（远程炮台/投射物）：至少记为 1。
            // 这里只看“最近受伤”，不看 damaged()：核心掉过一次血就一直 damaged，
            // 用它会让人永远停在“受威胁”状态。
            if(threat == 0f && core.wasRecentlyDamaged()){
                threat = 1f;
            }
        }

        TeamSnapshot out = new TeamSnapshot(team, core, itemCounts, data.cores.size, data.unitCount,
                builders, drills, logistics, turrets, threat);

        if(team.id >= 0 && team.id < cached.length){
            cached[team.id] = out;
            cachedAt[team.id] = arc.util.Time.time;
        }
        return out;
    }
}
