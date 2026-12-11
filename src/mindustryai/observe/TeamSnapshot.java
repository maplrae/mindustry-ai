package mindustryai.observe;

import arc.util.Nullable;
import mindustry.Vars;
import mindustry.game.Team;
import mindustry.type.Item;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

/**
 * 某一时刻的队伍快照。只读数据，不持有可变游戏对象集合。
 */
public final class TeamSnapshot {

    public final Team team;
    public final @Nullable CoreBuild core;
    public final int[] itemCounts;

    public final int cores;
    public final int units;
    public final int builders;
    public final int drills;
    public final int logistics;
    public final int turrets;
    public final float threat;

    public TeamSnapshot(Team team, @Nullable CoreBuild core, int[] itemCounts,
                        int cores, int units, int builders, int drills,
                        int logistics, int turrets, float threat){
        this.team = team;
        this.core = core;
        this.itemCounts = itemCounts;
        this.cores = cores;
        this.units = units;
        this.builders = builders;
        this.drills = drills;
        this.logistics = logistics;
        this.turrets = turrets;
        this.threat = threat;
    }

    public boolean hasCore(){
        return core != null;
    }

    public int item(Item item){
        return item == null || item.id >= itemCounts.length ? 0 : itemCounts[item.id];
    }

    public int totalItems(){
        int total = 0;
        for(int amount : itemCounts){
            total += amount;
        }
        return total;
    }

    public int itemCapacity(){
        if(core == null){
            return 0;
        }
        return core.storageCapacity;
    }

    /** 给 HUD 用的一行资源摘要。 */
    public String itemSummary(){
        if(core == null){
            return "核心：无";
        }
        return "铜 " + item(mindustry.content.Items.copper)
                + " · 铅 " + item(mindustry.content.Items.lead)
                + " · 硅 " + item(mindustry.content.Items.silicon)
                + " · 石墨 " + item(mindustry.content.Items.graphite)
                + "  (" + totalItems() + "/" + itemCapacity() + ")";
    }

    public String shortStatus(){
        if(core == null){
            return "无核心";
        }
        return "单位 " + units + "（工程 " + builders + "） · 建筑 "
                + (drills + logistics + turrets) + " · 威胁 " + (int)threat;
    }
}
