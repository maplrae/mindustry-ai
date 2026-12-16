package mindustryai.observe;

import mindustry.content.Items;
import mindustry.Vars;
import mindustry.game.Team;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.Difficulty;
import mindustryai.brain.WorldView;

/**
 * 从队伍快照构建 {@link WorldView}（16 维，全部归一到 0~1）。
 *
 * 只读观察数据；不在实时控制环里，也不触发任何建造。
 */
public final class WorldViewBuilder {

    private WorldViewBuilder() {
    }

    /**
     * @param army    我方作战单位数
     * @param enemies 敌方作战单位数
     * @param phase   阶段进度 0~1（军队状态序号 / 2）
     */
    public static WorldView build(Team team, TeamSnapshot snapshot,
                                  int army, int enemies, float phase) {
        CoreBuild core = snapshot.core;
        float health = core == null ? 0f : core.health / core.maxHealth;

        return WorldView.of(
                army / 20f,
                enemies / 20f,
                WorldView.ratio(army, enemies),
                snapshot.threat / 20f,
                health,
                Vars.state == null ? 0f : (float)(Vars.state.tick / 60.0 / 1200.0),
                snapshot.item(Items.copper) / 5000f,
                snapshot.item(Items.lead) / 3000f,
                snapshot.item(Items.silicon) / 2000f,
                snapshot.item(Items.graphite) / 500f,
                snapshot.drills / 20f,
                snapshot.turrets / 10f,
                snapshot.builders / 10f,
                snapshot.logistics / 40f,
                phase,
                Difficulty.current().ordinal() / 3f
        );
    }
}
